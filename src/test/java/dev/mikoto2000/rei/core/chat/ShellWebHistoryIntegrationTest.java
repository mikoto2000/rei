package dev.mikoto2000.rei.core.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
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
import dev.mikoto2000.rei.core.contextbudget.DeliveryToolRegistration;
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
import dev.mikoto2000.rei.event.ToolEventCallbackProvider;
import dev.mikoto2000.rei.event.ToolFailedPayload;
import dev.mikoto2000.rei.llm.RunAwareToolCallingAdvisor;
import dev.mikoto2000.rei.slack.SlackAgentContinuationStore;
import dev.mikoto2000.rei.slack.SlackAgentProperties;
import dev.mikoto2000.rei.slack.SlackAgentRepository;
import dev.mikoto2000.rei.slack.SlackAgentService;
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
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.metadata.ToolMetadata;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import reactor.core.publisher.Flux;

/** シェルWeb履歴外部連携の結果と状態の契約を検証するテスト。 */
@org.junit.jupiter.api.Tag("integration")
class ShellWebHistoryIntegrationTest {
  /** 保存や復元を既存データから独立して検証するための一時ディレクトリ。 */
  @TempDir Path directory;

  @Test
  void shellReadBudgetFailureStopsTheBatchAndModelRetryUntilAnotherUserSubmission()
      throws Exception {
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

    var provider =
        new ToolEventCallbackProvider(
            DeliveryToolRegistration.provider(new Tools(service)), factory, bus);
    var skippedExternal = mock(ToolCallback.class);
    when(skippedExternal.getToolDefinition())
        .thenReturn(
            ToolDefinition.builder()
                .name("askExternalAgent")
                .description("Inert fixture")
                .inputSchema("{}")
                .build());
    when(skippedExternal.getToolMetadata()).thenReturn(ToolMetadata.builder().build());
    var registered =
        java.util.stream.Stream.concat(
                java.util.Arrays.stream(provider.getToolCallbacks())
                    .filter(tool ->
                        List.of("readMultiFile", "countFileLines")
                            .contains(tool.getToolDefinition().name())),
                java.util.stream.Stream.of(skippedExternal))
            .toArray();
    String missingPath = ("合成".repeat(65) + "/").repeat(6) + "absent.txt";
    String missingReads =
        (",{\"path\":\"" + missingPath + "\",\"startLine\":1,\"endLine\":1}").repeat(28);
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
            boolean narrow =
                prompt.getInstructions().stream()
                    .filter(UserMessage.class::isInstance)
                    .anyMatch(message -> message.getText().contains("C.java の value だけ読んで"));
            var narrowResult =
                prompt.getInstructions().stream()
                    .filter(ToolResponseMessage.class::isInstance)
                    .map(ToolResponseMessage.class::cast)
                    .flatMap(message -> message.getResponses().stream())
                    .filter(response -> response.id().equals("narrow"))
                    .findFirst();
            AssistantMessage answer;
            if (narrow && narrowResult.isPresent()) {
              feedback.add(narrowResult.orElseThrow().responseData());
              answer = new AssistantMessage("value を読み取りました。");
            } else if (!narrow && invocation > 2) {
              answer = new AssistantMessage("絞り込んだ範囲を指定してください。");
            } else {
              String callId = narrow ? "narrow" : invocation == 1 ? "broad" : "model-repeat";
              String files =
                  "{\"path\":\"C.java\",\"symbol\":\"C#value\"}"
                      + (narrow
                          ? ""
                          : ",{\"path\":\"private-source.txt\",\"startLine\":1,\"endLine\":1}"
                              + missingReads);
              var batch = new ArrayList<AssistantMessage.ToolCall>();
              if (invocation == 1) {
                batch.add(
                    new AssistantMessage.ToolCall(
                        "before",
                        "function",
                        "readMultiFile",
                        "{\"files\":[{\"path\":\"C.java\",\"startLine\":1,\"endLine\":1}]}"));
              }
              batch.add(
                  new AssistantMessage.ToolCall(
                      callId, "function", "readMultiFile", "{\"files\":[" + files + "]}"));
              if (invocation == 1) {
                batch.add(
                    new AssistantMessage.ToolCall(
                        "batch-repeat",
                        "function",
                        "readMultiFile",
                        "{\"files\":[" + files + "]}"));
                batch.add(
                    new AssistantMessage.ToolCall(
                        "after", "function", "countFileLines", "{\"paths\":[\"C.java\"]}"));
                batch.add(
                    new AssistantMessage.ToolCall(
                        "skipped-external", "function", "askExternalAgent", "{}"));
              }
              answer = AssistantMessage.builder().toolCalls(batch).build();
            }
            return Flux.just(new ChatResponse(List.of(new Generation(answer))));
          }
        };
    var client =
        ChatClient.builder(new StagnationChatModel(model))
            .defaultAdvisors(new RunAwareToolCallingAdvisor())
            .defaultTools(registered)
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
    var externalRequests = mock(SlackAgentRepository.class);
    var waitStore = mock(SlackAgentContinuationStore.class);
    var waitRegistry = mock(RunRegistry.class);
    var externalRuns = mock(RunService.class);
    var continuation =
        new SlackAgentService(
            new SlackAgentProperties(),
            externalRequests,
            waitStore,
            waitRegistry,
            externalRuns,
            router,
            clock);
    var beans = new StaticListableBeanFactory();
    beans.addBean("fixtureContinuation", continuation);
    execution.setContinuations(beans.getBeanProvider(RunContinuation.class));
    var shell = new ShellConversationService(service, lifecycle, router::submit);
    try (var scope = service.newClient().open()) {
      var first = shell.submit("C.java と private-source.txt を読んで");
      tasks.removeFirst().run();

      assertThat(tasks).isEmpty();
      assertThat(calls).hasValue(1);
      assertThat(feedback).isEmpty();
      assertThat(turns.read(first.conversationId()))
          .singleElement()
          .satisfies(turn ->
              assertThat(turn.assistantMessage())
                  .contains("バイト", "行範囲", "新しいメッセージ")
                  .doesNotContain("PRIVATE_BODY", "private-source.txt", "nextRead"));
      assertThat(
              events.stream()
                  .filter(event -> event.type() == AgentEventType.TOOL_STARTED)
                  .map(AgentEvent::correlationId))
          .containsExactly("before", "broad");
      assertThat(
              events.stream()
                  .filter(event -> event.type() == AgentEventType.TOOL_COMPLETED)
                  .map(AgentEvent::correlationId))
          .containsExactly("before");
      var failures =
          events.stream().filter(event -> event.type() == AgentEventType.TOOL_FAILED).toList();
      assertThat(failures).hasSize(1);
      var failed = (ToolFailedPayload) failures.getFirst().payload();
      assertThat(failed.toolCallId()).isEqualTo("broad");
      assertThat(failed.fileResultBudget().stage()).isEqualTo(Stage.READ_PAGE);
      assertThat(failed.fileResultBudget().resultCount()).isEqualTo(30);
      assertThat(shellOutput.toString())
          .contains("✗ readMultiFile", "バイト", "行範囲", "新しいメッセージ")
          .doesNotContain("PRIVATE_BODY");
      var publicEvent = dev.mikoto2000.rei.web.WebApiEventDto.from(failures.getFirst(), false, "");
      assertThat(publicEvent.type()).isEqualTo("tool.failed");
      assertThat(publicEvent.payload().toString())
          .contains("broad", "limit=bytes", "行範囲")
          .doesNotContain("private-source.txt", "PRIVATE_BODY", "READ_PAGE", "absent.txt");

      var second = shell.submit("C.java の value だけ読んで");
      assertThat(second.conversationId()).isEqualTo(first.conversationId());
      assertThat(second.runId()).isNotEqualTo(first.runId());
      tasks.removeFirst().run();
      assertThat(calls).hasValue(3);
      assertThat(feedback).hasSize(1);
      assertThat(feedback.getLast())
          .contains("C#value")
          .doesNotContain("file_result_budget_exceeded");
      assertThat(
              events.stream()
                  .filter(event -> event.type() == AgentEventType.TOOL_STARTED)
                  .map(AgentEvent::correlationId))
          .containsExactly("before", "broad", "narrow");
      assertThat(
              events.stream()
                  .filter(event -> event.type() == AgentEventType.TOOL_COMPLETED)
                  .map(event -> ((ToolCompletedPayload) event.payload()).toolCallId()))
          .containsExactly("before", "narrow");
      assertThat(events.stream().filter(event -> event.type() == AgentEventType.AGENT_RUN_FAILED))
          .isEmpty();
      assertThat(turns.read(first.conversationId())).hasSize(2);
      verify(skippedExternal, never()).call(anyString());
      verify(skippedExternal, never()).call(anyString(), any(ToolContext.class));
      verifyNoInteractions(externalRequests, waitRegistry, externalRuns);
      verify(waitStore, never()).save(any(), anyString(), any(), any(), anyBoolean(), any());
      verify(waitStore, never()).claim(anyString());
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
