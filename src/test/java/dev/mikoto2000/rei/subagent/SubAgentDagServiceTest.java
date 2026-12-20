package dev.mikoto2000.rei.subagent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.core.chat.AgentRunScope;
import dev.mikoto2000.rei.core.service.CommandCancellationService;
import dev.mikoto2000.rei.core.stagnation.RunExecutionContext;
import dev.mikoto2000.rei.event.AgentEventFactory;
import dev.mikoto2000.rei.llm.OutputLimitRunBudget;
import dev.mikoto2000.rei.llm.OutputLimitRunBudget.LlmCallReservation;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.sqlite.SQLiteDataSource;
import reactor.core.publisher.Flux;

/** 補助エージェント依存関係サービスの結果と状態の契約を検証するテスト。 */
@Tag("integration")
class SubAgentDagServiceTest {
  /** 保存や復元を既存データから独立して検証するための一時ディレクトリ。 */
  @TempDir Path temporary;

  /** 検証に使う保存と検索の窓口。 */
  DurableSubAgentRepository repository;

  /** 検証に使う実行の担当。 */
  SubAgentRunner runner;

  /** 検証に使う登録台帳。 */
  SubAgentRegistry registry;

  /** 検証に使うこの機能の動作設定。 */
  SubAgentProperties properties;

  /** 検証に使う並列。 */
  ParallelSubAgentDelegator parallel;

  /** 親 Run の停止を実行中の子に伝える。 */
  CommandCancellationService cancellation;

  /** 検証に使うサービス。 */
  SubAgentDagService service;

  /** 検証に使う実行。 */
  RunExecutionContext run;

  /** 検証に使う親。 */
  AgentRunContext parent;

  /** 検証に使うプロンプト一覧。 */
  final List<String> prompts = new CopyOnWriteArrayList<>();

  /** 保持中の子がモデルを購読したことを、検証側に通知する。 */
  volatile CountDownLatch heldChildren;

  /** 検証に使うキャンセル通知時応答。 */
  volatile boolean cancelOnResponse;

  /** 検証に使う取得元。 */
  SQLiteDataSource source;

  /** 検証ごとに状態を分離し、対象を操作できる環境を用意する。 */
  void setup(boolean failA) throws Exception {
    Path root = Files.createDirectory(temporary.resolve("project")),
        config = Files.createDirectory(temporary.resolve("config"));
    source = new SQLiteDataSource();
    source.setUrl("jdbc:sqlite:" + temporary.resolve("children.db"));
    repository = new DurableSubAgentRepository(source, Clock.systemUTC());
    properties = new SubAgentProperties();
    properties.setDurableEnabled(true);
    properties.setDagEnabled(true);
    var policy = new SubAgentToolPolicy(Set.of());
    Files.writeString(
        config.resolve("reviewer.yaml"),
        SubAgentConfigurationTest.yaml("reviewer").replace("tools: [readMultiFile]", "tools: []"));
    registry = new SubAgentRegistry(config, new SubAgentDefinitionLoader(policy, model -> true));
    assertTrue(registry.reload().isEmpty());
    ChatModel model =
        new ChatModel() {
          /** 検証用に、補助エージェントへの委譲の要求を実行し、呼び出し元へ結果を返す。 */
          public ChatResponse call(Prompt prompt) {
            throw new AssertionError("stream required");
          }

          /** {@code stream} の条件を再現するための補助情報を返す。 */
          public Flux<ChatResponse> stream(Prompt prompt) {
            String input = prompt.getUserMessage().getText();
            prompts.add(input);
            String status = failA && input.startsWith("inspect a") ? "FAILURE" : "SUCCESS";
            var subscriptions = heldChildren;
            if (subscriptions != null)
              return Flux.<ChatResponse>never().doOnSubscribe(ignored -> subscriptions.countDown());
            if (cancelOnResponse) run.cancel();
            String output =
                "{\"status\":\""
                    + status
                    + "\",\"summary\":\"observed\",\"result\":{\"answer\":\"evidence\"},\"warnings\":[]}";
            return Flux.just(
                new ChatResponse(List.of(new Generation(new AssistantMessage(output)))));
          }
        };
    cancellation = new CommandCancellationService();
    var events = new AgentEventFactory(Clock.systemUTC());
    runner =
        new SubAgentRunner(
            registry,
            policy,
            id -> model,
            id -> ToolCallingChatOptions.builder().build(),
            List::of,
            cancellation,
            events,
            event -> {},
            Clock.systemUTC());
    runner.configureDurable(properties, repository);
    parallel = new ParallelSubAgentDelegator(runner, registry, cancellation);
    service =
        new SubAgentDagService(
            properties, repository, runner, registry, parallel, Clock.systemUTC());
    parent = new AgentRunContext("parent", "session", root, "project");
    run =
        new RunExecutionContext(
            "parent", new OutputLimitRunBudget(0, 8), null, events, event -> {});
    run.setRunContext(parent);
    run.setUserRequest("delegate a bounded child graph");
  }

  /** {@code spec} の条件を再現するための補助情報を返す。 */
  SubAgentDagSpec spec(SubAgentDagSpec.FailurePolicy policy) {
    return new SubAgentDagSpec(
        List.of(
            new SubAgentDagSpec.Node("a", "reviewer", "inspect a", null, List.of()),
            new SubAgentDagSpec.Node("b", "reviewer", "inspect b", null, List.of()),
            new SubAgentDagSpec.Node(
                "compare", "reviewer", "compare evidence", null, List.of("a", "b"))),
        policy,
        2);
  }

  /** 次の検証へ状態を持ち越さないよう、利用した資源と保存先を片付ける。 */
  @AfterEach
  void close() {
    if (parallel != null) parallel.close();
  }

  /** 補助エージェントへの委譲で、使用量と受付量が、設定された予算・上限に従うことを確認する。 */
  @Test
  void dependencyResultsReachFanInWithHashesAndSharedDurableBudget() throws Exception {
    setup(false);
    var outcome = service.submit(run, spec(SubAgentDagSpec.FailurePolicy.FAIL_FAST));
    assertEquals("COMPLETED", outcome.status());
    assertEquals(3, prompts.size());
    String compare =
        prompts.stream()
            .filter(value -> value.startsWith("compare evidence"))
            .findFirst()
            .orElseThrow();
    assertTrue(compare.contains("resultHash"));
    assertTrue(compare.contains("childId"));
    var graph = repository.get(parent, outcome.graphId());
    assertEquals(3, graph.consumedCalls());
    assertEquals(5, run.sharedLlmReservation().remaining());
    assertEquals(3, outcome.nodes().size());
    assertTrue(
        outcome.nodes().stream()
            .allMatch(node -> node.resultHash() != null && node.resultHash().length() == 64));
    var restored =
        new SubAgentDagService(
            properties, repository, runner, registry, parallel, Clock.systemUTC());
    assertEquals(outcome, restored.get(parent, outcome.graphId()));
    assertEquals(3, prompts.size());
  }

  /** 補助エージェントへの委譲で、指定した条件に対する結果と状態の変化を確認する。 */
  @Test
  void partialContinuationRunsIndependentBranchAndBlocksDependentFanIn() throws Exception {
    setup(true);
    var outcome = service.submit(run, spec(SubAgentDagSpec.FailurePolicy.CONTINUE_INDEPENDENT));
    assertEquals("PARTIAL", outcome.status());
    assertEquals(2, prompts.size());
    assertTrue(prompts.stream().noneMatch(value -> value.startsWith("compare evidence")));
    assertEquals(
        "BLOCKED",
        outcome.nodes().stream()
            .filter(node -> node.id().equals("compare"))
            .findFirst()
            .orElseThrow()
            .status());
    assertEquals(2, repository.get(parent, outcome.graphId()).consumedCalls());
  }

  /** 補助エージェントへの委譲で、使用量と受付量が、設定された予算・上限に従うことを確認する。 */
  @Test
  void timeoutCanResumeRemainingChildrenWithoutResettingOriginalBudget() throws Exception {
    setup(false);
    var subscribed = new CountDownLatch(2);
    heldChildren = subscribed;
    service =
        new SubAgentDagService(
            properties,
            repository,
            runner,
            registry,
            expireFirstWaveAfterSubscription(subscribed),
            Clock.systemUTC());
    var outcome = service.submit(run, spec(SubAgentDagSpec.FailurePolicy.CONTINUE_INDEPENDENT));
    assertTrue(Set.of("TIMEOUT", "UNKNOWN").contains(outcome.status()));
    int consumed = repository.get(parent, outcome.graphId()).consumedCalls();
    assertEquals(2, consumed);
    heldChildren = null;
    var saved = repository.get(parent, outcome.graphId());
    repository = new DurableSubAgentRepository(source, Clock.systemUTC());
    runner.configureDurable(properties, repository);
    service =
        new SubAgentDagService(
            properties, repository, runner, registry, parallel, Clock.systemUTC());
    run.setUserRequest("subagent graph resume " + saved.id() + " " + saved.revision());
    var resumed = service.resume(run, saved.id(), saved.revision());
    assertEquals("COMPLETED", resumed.status());
    assertEquals(5, repository.get(parent, saved.id()).consumedCalls());
    assertEquals(3, run.sharedLlmReservation().remaining());
    assertThrows(
        IllegalArgumentException.class, () -> service.resume(run, saved.id(), saved.revision()));
  }

  private ParallelSubAgentDelegator expireFirstWaveAfterSubscription(CountDownLatch subscribed) {
    var firstWave = mock(ParallelSubAgentDelegator.class);
    when(firstWave.delegate(anyList(), any(), any(), any(), anyBoolean()))
        .thenAnswer(invocation -> {
          List<ParallelSubAgentDelegator.Request> requests = invocation.getArgument(0);
          LlmCallReservation budget = invocation.getArgument(1);
          BiFunction<ParallelSubAgentDelegator.Request, LlmCallReservation, SubAgentResult>
              dispatch = invocation.getArgument(2);
          assertEquals(
              Set.of("a", "b"),
              Set.copyOf(requests.stream().map(ParallelSubAgentDelegator.Request::id).toList()));
          var workers = Executors.newVirtualThreadPerTaskExecutor();
          try {
            for (var request : requests) {
              workers.submit(() -> {
                try (var scope = AgentRunScope.open(parent)) {
                  return dispatch.apply(request, budget);
                }
              });
            }
            assertTrue(subscribed.await(15, TimeUnit.SECONDS), "Both children must subscribe");
          } finally {
            // Deliver the same interruption as a real wave timeout, after both calls are charged.
            workers.shutdownNow();
            assertTrue(
                workers.awaitTermination(15, TimeUnit.SECONDS),
                "Children must persist their terminal state");
          }
          return new ParallelSubAgentDelegator.Batch(
              ParallelSubAgentDelegator.Status.TIMEOUT, List.of());
        });
    return firstWave;
  }

  /** 補助エージェントへの委譲で、指定した条件に対する結果と状態の変化を確認する。 */
  @Test
  void ownershipAndExactCurrentHumanResumeAreRequired() throws Exception {
    setup(true);
    var outcome = service.submit(run, spec(SubAgentDagSpec.FailurePolicy.CONTINUE_INDEPENDENT));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            service.get(
                new AgentRunContext("other", "another-session", parent.projectRoot(), "project"),
                outcome.graphId()));
    assertThrows(
        IllegalArgumentException.class,
        () -> service.resume(run, outcome.graphId(), outcome.revision()));
    assertEquals(2, prompts.size());
  }

  /** 補助エージェントへの委譲で、実施してはいけない操作や影響が、指定された条件で発生しないことを確認する。 */
  @Test
  void anotherGraphsPlanCannotSubstituteItsChildren() throws Exception {
    setup(false);
    var first = service.submit(run, spec(SubAgentDagSpec.FailurePolicy.CONTINUE_INDEPENDENT));
    var second = service.submit(run, spec(SubAgentDagSpec.FailurePolicy.CONTINUE_INDEPENDENT));
    var db = org.springframework.jdbc.core.simple.JdbcClient.create(source);
    db.sql("UPDATE subagent_checkpoints SET snapshot=json_set(snapshot,'$.context',?) WHERE id=?")
        .params(repository.get(parent, second.graphId()).context(), first.graphId())
        .update();
    assertThrows(IllegalArgumentException.class, () -> service.get(parent, first.graphId()));
  }

  /** 補助エージェントへの委譲の中断時に、実行状態と後続の処理が中断の契約に従うことを確認する。 */
  @Test
  void cancelledParentLeavesInspectableGraphWithoutDispatchingRemainingWaves() throws Exception {
    setup(false);
    var subscribed = new CountDownLatch(1);
    heldChildren = subscribed;
    cancellation.prepare(parent);
    var worker = Executors.newSingleThreadExecutor();
    try {
      var future =
          worker.submit(
              () -> service.submit(run, spec(SubAgentDagSpec.FailurePolicy.CONTINUE_INDEPENDENT)));
      assertTrue(
          subscribed.await(15, TimeUnit.SECONDS), "A child must subscribe before cancellation");
      run.cancel();
      assertTrue(cancellation.cancelRegisteredRun(parent.runId()));
      var outcome = future.get(15, TimeUnit.SECONDS);
      assertTrue(Set.of("CANCELLED", "UNKNOWN", "TIMEOUT").contains(outcome.status()));
      assertTrue(prompts.size() <= 2);
      assertNotNull(service.get(parent, outcome.graphId()));
    } finally {
      worker.shutdownNow();
    }
  }

  /** 補助エージェントへの委譲の中断時に、実行状態と後続の処理が中断の契約に従うことを確認する。 */
  @Test
  void cancellationBetweenWavesReturnsDurableUnknownReceipt() throws Exception {
    setup(false);
    cancelOnResponse = true;
    var outcome = service.submit(run, spec(SubAgentDagSpec.FailurePolicy.CONTINUE_INDEPENDENT));
    assertEquals("UNKNOWN", outcome.status());
    assertTrue(prompts.size() <= 2);
    assertEquals(outcome.graphId(), service.get(parent, outcome.graphId()).graphId());
  }

  @Test
  void lastChildFailureRollsBackTheManifestAndEverySiblingBeforeDispatch() throws Exception {
    setup(false);
    var db = org.springframework.jdbc.core.simple.JdbcClient.create(source);
    db.sql(
            """
            CREATE TRIGGER refuse_fan_in BEFORE INSERT ON subagent_checkpoints
            WHEN json_extract(NEW.snapshot,'$.task')='compare evidence'
            BEGIN SELECT RAISE(ABORT,'fixture'); END
            """)
        .update();
    assertThrows(
        org.springframework.dao.DataAccessException.class,
        () -> service.submit(run, spec(SubAgentDagSpec.FailurePolicy.CONTINUE_INDEPENDENT)));
    assertEquals(
        0, db.sql("SELECT count(*) FROM subagent_checkpoints").query(Integer.class).single());
    assertTrue(prompts.isEmpty());
    assertEquals(8, run.sharedLlmReservation().remaining());
  }

  @Test
  void independentFollowUpKeepsPlanOrderAndSameTaskHasSeparateChildren() throws Exception {
    setup(true);
    var plan =
        new SubAgentDagSpec(
            List.of(
                new SubAgentDagSpec.Node("a", "reviewer", "inspect a", null, List.of()),
                new SubAgentDagSpec.Node("b", "reviewer", "inspect b", null, List.of()),
                new SubAgentDagSpec.Node("c", "reviewer", "follow", null, List.of("a")),
                new SubAgentDagSpec.Node("d", "reviewer", "inspect b", null, List.of("b"))),
            SubAgentDagSpec.FailurePolicy.CONTINUE_INDEPENDENT,
            2);
    var outcome = service.submit(run, plan);
    assertEquals(
        List.of("a", "b", "c", "d"),
        outcome.nodes().stream().map(SubAgentDagService.NodeResult::id).toList());
    assertEquals(
        List.of("FAILED", "COMPLETED", "BLOCKED", "COMPLETED"),
        outcome.nodes().stream().map(SubAgentDagService.NodeResult::status).toList());
    assertEquals(
        4, outcome.nodes().stream().map(SubAgentDagService.NodeResult::childId).distinct().count());
    assertEquals(3, prompts.size());
  }

  @Test
  void managedFanInIsOrderedBoundedAndRejectsSubstitutedContent() {
    var node = new SubAgentDagSpec.Node("c", "review", "merge", null, List.of("b", "a"));
    String large = "x".repeat(2047) + "\uD83D\uDE80" + "discarded";
    var hashes =
        java.util.Map.of(
            "a",
            DurableSubAgentRepository.hash(large),
            "b",
            DurableSubAgentRepository.hash("second"));
    var values = java.util.Map.of("a", large, "b", "second", "foreign", "hidden");
    String input = DagDelegation.localInput(node, hashes, values);
    assertTrue(input.contains("second") && input.contains("x".repeat(2047)));
    assertTrue(
        !input.contains("discarded")
            && !input.contains("hidden")
            && input.contains("\"truncated\":true"));
    assertTrue(input.indexOf("second") < input.indexOf("xxx"));
    assertEquals(input, DagDelegation.localInput(node, hashes, new java.util.TreeMap<>(values)));
    assertThrows(
        IllegalStateException.class,
        () -> DagDelegation.localInput(node, hashes, java.util.Map.of("a", "second", "b", large)));
  }
}
