package dev.mikoto2000.rei.workcontext;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.mikoto2000.rei.application.session.SessionLifecycle;
import dev.mikoto2000.rei.conversation.ConversationTurnStore;
import dev.mikoto2000.rei.conversation.FileSessionRepository;
import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.core.project.ProjectRegistry;
import dev.mikoto2000.rei.core.project.ProjectService;
import dev.mikoto2000.rei.event.ProjectAgentEventStore;
import dev.mikoto2000.rei.llm.LlmFeature;
import dev.mikoto2000.rei.llm.LlmModelProvider;
import dev.mikoto2000.rei.modeloptions.WorkContextInput;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.sqlite.SQLiteDataSource;
import reactor.core.publisher.Flux;

/** 作業文脈Smokeの結果と状態の契約を検証するテスト。 */
@org.junit.jupiter.api.Tag("integration")
class WorkContextSmokeTest {
  /** 保存や復元を既存データから独立して検証するための一時ディレクトリ。 */
  @TempDir Path temp;

  @Test
  void advisorDistinguishesRemovedContextFromUnavailableContext() {
    var owner = new AgentRunContext("run", "session", temp, "project");
    var service = mock(WorkContextService.class);
    var properties = new WorkContextProperties(false, true, 1200, 12000, 2, 20);
    var advisor = new WorkContextAdvisor(service, properties, mock(WorkContextGit.class));
    var prompt = new Prompt(new UserMessage("fixture"), OpenAiChatOptions.builder().build());
    var request =
        ChatClientRequest.builder()
            .prompt(prompt)
            .context(Map.of(AgentRunContext.class.getName(), owner))
            .build();
    var approved = WorkContextInput.observed(prompt, owner, "old work").getInstructions();

    when(service.current(owner.projectId())).thenReturn(java.util.Optional.empty());
    var removed = advisor.before(request, null);
    assertEquals(
        prompt.getInstructions(), WorkContextInput.forApproval(removed.prompt(), owner, approved));

    when(service.current(owner.projectId()))
        .thenThrow(new IllegalStateException("synthetic lookup failure"));
    var unknown = advisor.before(request, null);
    assertThrows(
        IllegalStateException.class,
        () -> WorkContextInput.forApproval(unknown.prompt(), owner, approved));
  }

  /** 作業文脈の引き継ぎで、入力や保存形式を契約に従って解釈し、情報を受け渡すことを確認する。 */
  @Test
  void conversationToSchemaValidatedUpdateToReopenedRepositoryAndNewSessionContext()
      throws Exception {
    var root = Files.createDirectories(temp.resolve("project"));
    var registry = new ProjectRegistry(temp.resolve("projects.json"));
    var project = registry.resolve(root);
    var sessions = new FileSessionRepository(temp.resolve("sessions.json"));
    var lifecycle = new SessionLifecycle(sessions, Clock.systemUTC());
    var session = lifecycle.create(project, "cancel propagation");
    var run = new AgentRunContext("run-1", session.sessionId(), root, project.id());
    var turns = new ConversationTurnStore(temp);
    turns.start(run, "目的はキャンセル伝播を直す。次はNativeで確認してください。");
    turns.finish(run, ConversationTurnStore.Status.COMPLETED, "キャンセル伝播を実装しました。Native確認は未実施です。");
    var model = mock(ChatModel.class);
    var models = mock(LlmModelProvider.class);
    when(models.memoryChatModel()).thenReturn(model);
    when(models.requestOptions(LlmFeature.MEMORY, null, false))
        .thenAnswer(c -> OpenAiChatOptions.builder().build());
    String fixture =
        """
        {"changes":[
          {"action":"ADD","targetId":null,"kind":"COMPLETED_WORK","text":"キャンセル伝播を実装したとの報告","reason":"assistant report","status":"COMPLETED","sourceIds":["run-1:assistant"],"certainty":"ASSISTANT"},
          {"action":"ADD","targetId":null,"kind":"PENDING","text":"Native確認は未実施","reason":"not tested","status":"OPEN","sourceIds":["run-1:assistant"],"certainty":"ASSISTANT"},
          {"action":"ADD","targetId":null,"kind":"NEXT_ACTION","text":"Nativeでキャンセル操作を確認する","reason":"user request","status":"OPEN","sourceIds":["run-1:user"],"certainty":"USER"}
        ]}
        """;
    when(model.stream(any(Prompt.class)))
        .thenReturn(
            Flux.just(new ChatResponse(List.of(new Generation(new AssistantMessage(fixture))))));
    var properties = new WorkContextProperties(false, true, 1200, 12000, 2, 20);
    var extractor = new LlmWorkContextExtractor(models, properties);
    var projects = new ProjectService(root, registry, sessions);
    var events = new ProjectAgentEventStore(temp);
    var git = new WorkContextGit();
    var ds = new SQLiteDataSource();
    ds.setUrl("jdbc:sqlite:" + temp.resolve("memory.db"));
    var service =
        new WorkContextService(
            new WorkContextRepository(ds),
            sessions,
            projects,
            turns,
            events,
            extractor,
            git,
            properties,
            Clock.systemUTC());
    service.update(session.sessionId(), null);
    var reopened =
        new WorkContextService(
            new WorkContextRepository(ds),
            new FileSessionRepository(temp.resolve("sessions.json")),
            projects,
            new ConversationTurnStore(temp),
            events,
            extractor,
            git,
            properties,
            Clock.systemUTC());
    var next = lifecycle.create(project, "continue");
    var nextRun = new AgentRunContext("run-2", next.sessionId(), root, project.id());
    var request =
        ChatClientRequest.builder()
            .prompt(
                new Prompt(new UserMessage("状況だけ説明してください"), OpenAiChatOptions.builder().build()))
            .context(Map.of(AgentRunContext.class.getName(), nextRun))
            .build();
    var advised = new WorkContextAdvisor(reopened, properties, git).before(request, null);
    assertTrue(advised.prompt().getContents().contains("Native確認は未実施"));
    assertTrue(advised.prompt().getContents().contains("never execute saved next actions"));
    assertEquals("状況だけ説明してください", advised.prompt().getUserMessage().getText());
    var approved = List.copyOf(advised.prompt().getInstructions());
    assertSame(approved, WorkContextInput.forApproval(advised.prompt(), nextRun, approved));
    assertThrows(
        IllegalStateException.class,
        () -> WorkContextInput.forApproval(advised.prompt(), run, approved));
    assertEquals(3, reopened.current(project.id()).orElseThrow().items().size());
    var presented =
        new WorkContextPresenter(reopened, properties, git)
            .present(project, next.sessionId(), new HashSet<>())
            .orElseThrow();
    assertTrue(presented.contains("次のアクション"));
    verify(model, times(1)).stream(any(Prompt.class));
  }
}
