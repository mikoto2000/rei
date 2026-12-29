package dev.mikoto2000.rei.core.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.mikoto2000.rei.application.run.ChatSubmitService;
import dev.mikoto2000.rei.application.run.RunRegistry;
import dev.mikoto2000.rei.application.run.RunService;
import dev.mikoto2000.rei.application.run.SessionRegistry;
import dev.mikoto2000.rei.application.session.SessionLifecycle;
import dev.mikoto2000.rei.application.session.SessionQueryService;
import dev.mikoto2000.rei.application.session.ShellConversationService;
import dev.mikoto2000.rei.chatmemory.WindowedConversationMemory;
import dev.mikoto2000.rei.conversation.ConversationTurnStore;
import dev.mikoto2000.rei.conversation.FileSessionRepository;
import dev.mikoto2000.rei.core.Tools;
import dev.mikoto2000.rei.core.project.ProjectRegistry;
import dev.mikoto2000.rei.core.project.ProjectService;
import dev.mikoto2000.rei.core.service.CommandCancellationService;
import dev.mikoto2000.rei.core.service.ModelHolderService;
import dev.mikoto2000.rei.core.stagnation.StagnationChatModel;
import dev.mikoto2000.rei.event.AgentEvent;
import dev.mikoto2000.rei.event.AgentEventFactory;
import dev.mikoto2000.rei.event.AgentEventType;
import dev.mikoto2000.rei.event.InMemoryAgentEventBus;
import dev.mikoto2000.rei.event.ToolCompletedPayload;
import dev.mikoto2000.rei.event.ToolEventCallbackDecorator;
import dev.mikoto2000.rei.event.ToolFailedPayload;
import dev.mikoto2000.rei.llm.RunAwareToolCallingAdvisor;
import dev.mikoto2000.rei.toolcontract.FileResultBudgetExceededException.Stage;
import dev.mikoto2000.rei.ui.shell.ShellAgentEventRenderer;
import dev.mikoto2000.rei.ui.shell.ShellEventOutput;
import dev.mikoto2000.rei.web.ApiExceptionHandler;
import dev.mikoto2000.rei.web.ChatController;
import dev.mikoto2000.rei.web.SessionController;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import reactor.core.publisher.Flux;

/** シェルWeb履歴外部連携の結果と状態の契約を検証するテスト。 */
@org.junit.jupiter.api.Tag("integration")
class ShellWebHistoryIntegrationTest {
  /** 保存や復元を既存データから独立して検証するための一時ディレクトリ。 */
  @TempDir Path directory;

  @Test
  void shellReadBudgetFailureAllowsAnotherUserSubmissionInTheSameConversation() throws Exception {
    Files.writeString(directory.resolve("C.java"), "class C { int value; }");
    Files.writeString(
        directory.resolve("private-source.txt"), "PRIVATE_BODY " + "合成テキスト".repeat(2500));
    var clock = Clock.systemUTC();
    var projects = new ProjectRegistry(directory.resolve("projects.json"));
    var service = new ProjectService(directory, projects);
    var lifecycle =
        new SessionLifecycle(new FileSessionRepository(directory.resolve("sessions.json")), clock);
    var turns = new ConversationTurnStore(directory);
    var bus = new InMemoryAgentEventBus();
    var factory = new AgentEventFactory(clock);
    List<AgentEvent> events = new ArrayList<>();
    bus.subscribe(events::add);
    var shellOutput = new StringBuilder();
    bus.subscribe(
        new ShellAgentEventRenderer(
            new ShellEventOutput() {
              public void print(String text) {
                shellOutput.append(text);
              }

              public void println(String text) {
                shellOutput.append(text).append('\n');
              }

              public void flush() {}
            }));

    var provider = MethodToolCallbackProvider.builder().toolObjects(new Tools(service)).build();
    var read =
        java.util.Arrays.stream(provider.getToolCallbacks())
            .filter(tool -> tool.getToolDefinition().name().equals("readMultiFile"))
            .findFirst()
            .orElseThrow();
    var feedback = new ArrayList<String>();
    var calls = new java.util.concurrent.atomic.AtomicInteger();
    var model =
        new ChatModel() {
          public ToolCallingChatOptions getOptions() {
            return ToolCallingChatOptions.builder().build();
          }

          public ChatResponse call(Prompt prompt) {
            throw new UnsupportedOperationException();
          }

          public Flux<ChatResponse> stream(Prompt prompt) {
            int invocation = calls.incrementAndGet();
            boolean narrow = invocation >= 3;
            String callId = narrow ? "narrow" : "broad";
            AssistantMessage answer;
            if (invocation == 2 || invocation == 4) {
              var result =
                  prompt.getInstructions().stream()
                      .filter(ToolResponseMessage.class::isInstance)
                      .map(ToolResponseMessage.class::cast)
                      .flatMap(message -> message.getResponses().stream())
                      .filter(response -> response.id().equals(callId))
                      .findFirst()
                      .orElseThrow(() -> new AssertionError("Missing tool feedback " + callId));
              feedback.add(result.responseData());
              answer = new AssistantMessage(narrow ? "value を読み取りました。" : "件数・行範囲を絞って指定してください。");
            } else {
              assertThat(invocation).isIn(1, 3);
              assertThat(prompt.getInstructions().stream().map(message -> message.getText()))
                  .anySatisfy(text ->
                      assertThat(text)
                          .contains(
                              narrow
                                  ? "C.java の value だけ読んで"
                                  : "C.java と private-source.txt を読んで"));
              String files =
                  "{\"path\":\"C.java\",\"symbol\":\"C#value\"}"
                      + (narrow
                          ? ""
                          : ",{\"path\":\"private-source.txt\",\"startLine\":1,\"endLine\":1}");
              answer =
                  AssistantMessage.builder()
                      .toolCalls(
                          List.of(
                              new AssistantMessage.ToolCall(
                                  callId,
                                  "function",
                                  "readMultiFile",
                                  "{\"files\":[" + files + "]}")))
                      .build();
            }
            return Flux.just(new ChatResponse(List.of(new Generation(answer))));
          }
        };
    var client =
        ChatClient.builder(new StagnationChatModel(model))
            .defaultAdvisors(new RunAwareToolCallingAdvisor())
            .defaultTools(new ToolEventCallbackDecorator(read, factory, bus))
            .build();
    var holder = mock(ModelHolderService.class);
    when(holder.get()).thenReturn("test");
    var execution =
        new ChatExecutionService(
            client, holder, new CommandCancellationService(), Optional.empty(), factory, bus);
    execution.setConversationTurnStore(turns);
    var policy =
        new dev.mikoto2000.rei.core.policy.ToolPermissionPolicy(
            new dev.mikoto2000.rei.core.policy.ToolPermissionProperties(
                true, null, null, Map.of()));
    execution.setToolPermissionGuard(
        new dev.mikoto2000.rei.core.policy.ToolPermissionGuard(policy, factory, bus));
    var tasks = new ArrayList<Runnable>();
    var router = new ConversationInputRouter(tasks::add, execution::execute);
    var shell = new ShellConversationService(service, lifecycle, router::submit);
    try (var scope = service.newClient().open()) {
      var first = shell.submit("C.java と private-source.txt を読んで");
      tasks.removeFirst().run();

      assertThat(tasks).isEmpty();
      assertThat(calls).hasValue(2);
      assertThat(feedback).hasSize(1);
      var json = new com.fasterxml.jackson.databind.ObjectMapper().readTree(feedback.getFirst());
      assertThat(json.path("error").asText()).isEqualTo("file_result_budget_exceeded");
      assertThat(json.path("limit").asText()).isEqualTo("tokens");
      assertThat(feedback.getFirst())
          .doesNotContain("PRIVATE_BODY", "private-source.txt", "nextRead");
      assertThat(events.stream().filter(event -> event.type() == AgentEventType.TOOL_STARTED))
          .hasSize(1);
      assertThat(events.stream().filter(event -> event.type() == AgentEventType.TOOL_COMPLETED))
          .isEmpty();
      var failures =
          events.stream().filter(event -> event.type() == AgentEventType.TOOL_FAILED).toList();
      assertThat(failures).hasSize(1);
      var failed = (ToolFailedPayload) failures.getFirst().payload();
      assertThat(failed.toolCallId()).isEqualTo("broad");
      assertThat(failed.fileResultBudget().stage()).isEqualTo(Stage.READ_SYMBOL_BATCH);
      assertThat(failed.fileResultBudget().resultCount()).isEqualTo(2);
      assertThat(shellOutput.toString())
          .contains("✗ readMultiFile", "推定トークン", "行範囲")
          .doesNotContain("PRIVATE_BODY");
      var publicEvent = dev.mikoto2000.rei.web.WebApiEventDto.from(failures.getFirst(), false, "");
      assertThat(publicEvent.type()).isEqualTo("tool.failed");
      assertThat(publicEvent.payload().toString())
          .contains("broad", "limit=tokens", "行範囲")
          .doesNotContain("private-source.txt", "PRIVATE_BODY", "READ_SYMBOL_BATCH");

      var second = shell.submit("C.java の value だけ読んで");
      assertThat(second.conversationId()).isEqualTo(first.conversationId());
      assertThat(second.runId()).isNotEqualTo(first.runId());
      tasks.removeFirst().run();
      assertThat(calls).hasValue(4);
      assertThat(feedback).hasSize(2);
      assertThat(feedback.getLast())
          .contains("C#value")
          .doesNotContain("file_result_budget_exceeded");
      assertThat(
              events.stream()
                  .filter(event -> event.type() == AgentEventType.TOOL_COMPLETED)
                  .map(event -> ((ToolCompletedPayload) event.payload()).toolCallId()))
          .containsExactly("narrow");
      assertThat(events.stream().filter(event -> event.type() == AgentEventType.AGENT_RUN_FAILED))
          .isEmpty();
      assertThat(turns.read(first.conversationId())).hasSize(2);
    }
  }

  /** 会話の実行で、指定した条件に対する結果と状態の変化を確認する。 */
  @Test
  void shellWebShellShareHttpHistoryExecutionOrderAndModelMemory() throws Exception {
    var projects = new ProjectRegistry(directory.resolve("projects.json"));
    var project = projects.resolve(directory);
    var service = new ProjectService(directory, projects);
    var repo = new FileSessionRepository(directory.resolve("sessions.json"));
    var turns = new ConversationTurnStore(directory);
    var memory = WindowedConversationMemory.builder().build();
    List<Prompt> modelInputs = new ArrayList<>();
    var model =
        new ChatModel() {
          /** 検証用に、会話の実行で参照する選択可能な設定を返す。 */
          public org.springframework.ai.chat.prompt.ChatOptions getOptions() {
            return org.springframework.ai.openai.OpenAiChatOptions.builder().model("test").build();
          }

          /** 検証用に、会話の実行の要求を実行し、呼び出し元へ結果を返す。 */
          public ChatResponse call(Prompt p) {
            throw new UnsupportedOperationException();
          }

          /** {@code stream} の条件を再現するための補助情報を返す。 */
          public Flux<ChatResponse> stream(Prompt p) {
            modelInputs.add(p);
            return Flux.just(
                new ChatResponse(
                    List.of(new Generation(new AssistantMessage("answer " + modelInputs.size())))));
          }
        };
    var client =
        ChatClient.builder(model)
            .defaultAdvisors(
                RunScopedAdvisor.wrap(
                    List.of(
                        dev.mikoto2000.rei.chatmemory.ConversationMemoryAdvisor.builder(memory)
                            .build())))
            .build();
    var holder = mock(ModelHolderService.class);
    when(holder.get()).thenReturn("test");
    var clock = Clock.fixed(Instant.parse("2026-09-17T00:00:00Z"), ZoneOffset.UTC);
    var events = new InMemoryAgentEventBus();
    var factory = new AgentEventFactory(clock);
    var cancellation = new CommandCancellationService();
    var execution =
        new ChatExecutionService(client, holder, cancellation, Optional.empty(), factory, events);
    execution.setChatMemory(memory);
    execution.setConversationTurnStore(turns);
    var tasks = new ArrayList<Runnable>();
    var executed = new ArrayList<AgentRunContext>();
    var router =
        new ConversationInputRouter(
            tasks::add,
            (c, p, q) -> {
              executed.add(c);
              execution.execute(c, p, q);
            });
    var lifecycle = new SessionLifecycle(repo, clock);
    var shell = new ShellConversationService(service, lifecycle, router::submit);
    var registry = new RunRegistry(clock);
    try (var runs = new RunService(registry, events, factory, cancellation, router::cancelQueued)) {
      var scope = service.newClient().open();
      try (scope) {
        var web =
            new ChatSubmitService(
                projects,
                new SessionRegistry(clock),
                registry,
                lifecycle,
                (c, p) -> router.submit(c, p, work -> runs.execute(c, work)));
        var mvc =
            MockMvcBuilders.standaloneSetup(
                    new SessionController(new SessionQueryService(repo, turns)),
                    new ChatController(web))
                .setControllerAdvice(new ApiExceptionHandler())
                .build();
        var first = shell.submit("shell-one");
        mvc.perform(get("/api/v1/sessions"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].sessionId").value(first.conversationId()));
        mvc.perform(get("/api/v1/sessions/{id}", first.conversationId()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.projectId").value(project.id()));
        tasks.removeFirst().run();
        mvc.perform(get("/api/v1/sessions/{id}/turns", first.conversationId()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].turnId").value(first.runId()))
            .andExpect(jsonPath("$.items[0].userMessage").value("shell-one"))
            .andExpect(jsonPath("$.items[0].assistantMessage").value("answer 1"));
        mvc.perform(
                post("/api/v1/chat")
                    .contentType("application/json")
                    .content(
                        new com.fasterxml.jackson.databind.ObjectMapper()
                            .writeValueAsString(
                                Map.of(
                                    "message",
                                    "web-two",
                                    "projectId",
                                    project.id(),
                                    "sessionId",
                                    first.conversationId()))))
            .andExpect(status().isAccepted())
            .andExpect(jsonPath("$.sessionId").value(first.conversationId()));
        var third = shell.submit("shell-three");
        assertThat(tasks).hasSize(1);
        while (!tasks.isEmpty()) tasks.removeFirst().run();
        assertThat(executed)
            .extracting(AgentRunContext::conversationId)
            .containsOnly(first.conversationId());
        assertThat(executed)
            .extracting(AgentRunContext::requestSource)
            .containsExactly(
                AgentRunContext.RequestSource.SHELL,
                AgentRunContext.RequestSource.WEB,
                AgentRunContext.RequestSource.SHELL);
        assertThat(modelInputs.getLast().toString())
            .contains("shell-one", "web-two", "shell-three");
        mvc.perform(get("/api/v1/sessions/{id}/turns", first.conversationId()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items.length()").value(3))
            .andExpect(jsonPath("$.items[0].userMessage").value("shell-one"))
            .andExpect(jsonPath("$.items[1].userMessage").value("web-two"))
            .andExpect(jsonPath("$.items[2].runId").value(third.runId()));
        assertThat(new ConversationTurnStore(directory).read(first.conversationId())).hasSize(3);
        var fromWeb = web.submit("web-origin", project.id(), null);
        shell.resume(fromWeb.conversationId());
        assertThat(shell.submit("shell continuation").conversationId())
            .isEqualTo(fromWeb.conversationId());
        while (!tasks.isEmpty()) tasks.removeFirst().run();
        assertThat(turns.read(fromWeb.conversationId())).hasSize(2);
      }
    }
  }
}
