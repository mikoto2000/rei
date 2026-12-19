package dev.mikoto2000.rei.core.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** 会話入力入力の振り分けの結果と状態の契約を検証するテスト。 */
class ConversationInputRouterTest {
  /** 会話の実行で、指定した条件に対する結果と状態の変化を確認する。 */
  @Test
  void explicitGuidanceIsDeliveredOnlyToTheNamedRunAndOwner() {
    var scheduled = new ArrayList<Runnable>();
    var inputs = new LinkedHashMap<String, List<String>>();
    var router =
        new ConversationInputRouter(
            scheduled::add, (owner, prompt, queue) -> inputs.put(owner.runId(), queue.drain()));
    var first = new AgentRunContext("first", "session", Path.of("."), "A");
    var second =
        new AgentRunContext(
            "second",
            "session",
            Path.of("."),
            "A",
            AgentRunContext.RequestSource.WEB,
            AgentRunContext.Mode.CONVERSATION);
    router.submit(first, "task");
    router.submit(second, "question");
    assertThat(router.offerIntervention("A", "session", "first", "guidance")).isTrue();
    assertThat(router.offerIntervention("B", "session", "first", "wrong project")).isFalse();
    assertThat(router.offerIntervention("A", "other", "first", "wrong session")).isFalse();
    assertThat(scheduled).hasSize(2);
    scheduled.forEach(Runnable::run);
    assertThat(inputs.get("first")).containsExactly("guidance");
    assertThat(inputs.get("second")).isEmpty();
    assertThat(router.offerIntervention("A", "session", "first", "late")).isFalse();
  }

  @Test
  void interactiveTargetsExcludeReservedAndClosedMailboxesAndNeverReassign() {
    var scheduled = new ArrayList<Runnable>();
    var project = "A";
    var session = "session";
    var first = new AgentRunContext("first", session, Path.of("."), project);
    ConversationInputRouter[] holder = new ConversationInputRouter[1];
    var router =
        new ConversationInputRouter(
            scheduled::add,
            (owner, prompt, input) -> {
              var running = holder[0];
              assertThat(running.interventionTargets(project, session)).containsExactly("first");
              assertThat(running.interventionTargets(project, "other")).isEmpty();
              assertThat(running.interventionTargets("other", session)).isEmpty();
              for (int i = 0; i < 32; i++)
                assertThat(running.offerRunningIntervention(project, session, "first", "guidance"))
                    .isEqualTo(ConversationInputRouter.GuidanceResult.ACCEPTED);
              assertThat(running.interventionTargets(project, session)).containsExactly("first");
              assertThat(running.offerRunningIntervention(project, session, "first", "full"))
                  .isEqualTo(ConversationInputRouter.GuidanceResult.FULL);
              assertThat(input.drain()).hasSize(32);
              assertThat(input.finishIfEmpty()).isTrue();
              assertThat(running.interventionTargets(project, session)).isEmpty();
              assertThat(running.offerRunningIntervention(project, session, "first", "late"))
                  .isEqualTo(ConversationInputRouter.GuidanceResult.UNAVAILABLE);
            });
    holder[0] = router;
    router.submit(first, "task");
    assertThat(router.interventionTargets(project, session)).isEmpty();
    scheduled.getFirst().run();
    assertThat(router.interventionTargets(project, session)).isEmpty();
  }

  @Test
  void discoveryReturnsAllLiveCandidatesWithoutOfferingInput() throws Exception {
    var started = new java.util.concurrent.CountDownLatch(2);
    var release = new java.util.concurrent.CountDownLatch(1);
    try (var workers = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
      var router =
          new ConversationInputRouter(
              workers,
              (owner, prompt, mailbox) -> {
                started.countDown();
                try {
                  assertThat(release.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                  assertThat(mailbox.drain()).isEmpty();
                } catch (InterruptedException stopped) {
                  Thread.currentThread().interrupt();
                }
              });
      try {
        for (String runId : List.of("two", "one")) {
          router.submit(
              new AgentRunContext(
                  runId,
                  "session",
                  Path.of("."),
                  "project",
                  AgentRunContext.RequestSource.SHELL,
                  AgentRunContext.Mode.CONVERSATION),
              "task");
        }
        assertThat(started.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        assertThat(router.interventionTargets("project", "session")).containsExactly("one", "two");
      } finally {
        release.countDown();
      }
    }
  }

  @Test
  void approvalWaitAndStopExcludeAnOtherwiseOpenMailbox() {
    var run = new AgentRunContext("run", "session", Path.of("."), "A");
    var registry = new dev.mikoto2000.rei.application.run.RunRegistry(java.time.Clock.systemUTC());
    var cancellation = new dev.mikoto2000.rei.core.service.CommandCancellationService();
    ConversationInputRouter[] holder = new ConversationInputRouter[1];
    var router =
        new ConversationInputRouter(
            Runnable::run,
            (owner, prompt, mailbox) -> {
              var running = holder[0];
              assertThat(running.interventionTargets("A", "session")).containsExactly("run");
              registry.transition(
                  "run", dev.mikoto2000.rei.application.run.RunStatus.WAITING_APPROVAL, null);
              assertThat(mailbox.isOpen()).isTrue();
              assertThat(running.interventionTargets("A", "session")).isEmpty();
              assertThat(running.offerRunningIntervention("A", "session", "run", "late"))
                  .isEqualTo(ConversationInputRouter.GuidanceResult.UNAVAILABLE);
              registry.transition(
                  "run", dev.mikoto2000.rei.application.run.RunStatus.RUNNING, null);
              var stop = cancellation.requestRun("run");
              assertThat(stop.accepted()).isTrue();
              assertThat(running.interventionTargets("A", "session")).isEmpty();
              assertThat(running.offerRunningIntervention("A", "session", "run", "stopped"))
                  .isEqualTo(ConversationInputRouter.GuidanceResult.UNAVAILABLE);
              assertThat(mailbox.drain()).isEmpty();
              stop.dispatch().run();
              Thread.interrupted();
            });
    holder[0] = router;
    router.setCancellation(cancellation);
    router.setRunRegistry(registry);
    registry.register(run);
    router.submit(
        run,
        "task",
        work -> {
          registry.transition("run", dev.mikoto2000.rei.application.run.RunStatus.RUNNING, null);
          work.run();
        });
  }

  @Test
  void excludesExternalSessionsAndOperationsWithoutAMailbox() {
    var tasks = new ArrayList<Runnable>();
    ConversationInputRouter[] holder = new ConversationInputRouter[1];
    var router =
        new ConversationInputRouter(
            tasks::add,
            (owner, prompt, input) -> {
              assertThat(holder[0].interventionTargets(owner.projectId(), owner.conversationId()))
                  .isEmpty();
              assertThat(
                      holder[0].offerRunningIntervention(
                          owner.projectId(), owner.conversationId(), owner.runId(), "guidance"))
                  .isEqualTo(ConversationInputRouter.GuidanceResult.UNAVAILABLE);
            });
    holder[0] = router;
    router.setExternalSessionCheck((project, session) -> session.equals("external"));
    router.setGuidancePromptCheck(prompt -> !prompt.equals("structured"));
    router.submit(new AgentRunContext("slack", "external", Path.of("."), "A"), "task");
    tasks.removeFirst().run();
    router.submit(new AgentRunContext("structured", "ordinary", Path.of("."), "A"), "structured");
    tasks.removeFirst().run();
    router.submitOperation(
        new AgentRunContext("operation", "ordinary", Path.of("."), "A"),
        () -> assertThat(router.interventionTargets("A", "ordinary")).isEmpty(),
        Runnable::run);
    tasks.removeFirst().run();
  }

  /** 会話の実行で、保存した情報を、再起動や復元後の処理へ正しく引き継ぐことを確認する。 */
  @Test
  void persistentProjectIdentityOwnsMailboxEvenIfLocationChanges() {
    List<Runnable> tasks = new ArrayList<>();
    String conversation = "project:" + UUID.randomUUID() + ":chat:main";
    var router = new ConversationInputRouter(tasks::add, (context, prompt, queue) -> {});
    router.submit(Path.of("old-location"), conversation, "start");
    assertThat(router.submit(Path.of("new-location"), conversation, "guidance"))
        .isEqualTo(ConversationInputRouter.Disposition.QUEUED);
    assertThat(tasks).hasSize(1);
  }

  /** 会話の実行で、実施してはいけない操作や影響が、指定された条件で発生しないことを確認する。 */
  @Test
  void idleStartsAndRunningInputQueuesWithoutAnotherTask() {
    List<Runnable> tasks = new ArrayList<>();
    List<String> prompts = new ArrayList<>();
    var router =
        new ConversationInputRouter(
            tasks::add,
            (context, prompt, queue) -> {
              prompts.add(prompt);
              assertThat(queue.drain()).containsExactly("guidance");
            });
    var root = Path.of(".");
    assertThat(router.submit(root, "chat:main", "start"))
        .isEqualTo(ConversationInputRouter.Disposition.STARTED);
    assertThat(router.submit(root, "chat:main", "guidance"))
        .isEqualTo(ConversationInputRouter.Disposition.QUEUED);
    assertThat(tasks).hasSize(1);
    tasks.removeFirst().run();
    assertThat(prompts).containsExactly("start");
    assertThat(router.submit(root, "chat:main", "next"))
        .isEqualTo(ConversationInputRouter.Disposition.STARTED);
  }

  /** 会話の実行で、実施してはいけない操作や影響が、指定された条件で発生しないことを確認する。 */
  @Test
  void inputAfterMailboxClosesStartsSuccessorWithoutLoss() {
    List<Runnable> tasks = new ArrayList<>();
    List<String> prompts = new ArrayList<>();
    ConversationInputRouter[] ref = new ConversationInputRouter[1];
    var root = Path.of(".");
    ref[0] =
        new ConversationInputRouter(
            tasks::add,
            (context, prompt, queue) -> {
              prompts.add(prompt);
              assertThat(queue.finishIfEmpty()).isTrue();
              if (prompt.equals("start")) ref[0].submit(root, "chat:main", "late");
            });
    ref[0].submit(root, "chat:main", "start");
    tasks.removeFirst().run();
    tasks.removeFirst().run();
    assertThat(prompts).containsExactly("start", "late");
  }

  /** 実行先の Error でも受付枠を解放し、後続の入力を実行できることを確認する。 */
  @Test
  void executorErrorReleasesAdmissionAndPreservesTheFailure() {
    var scheduled = new ArrayList<Runnable>();
    var reject = new java.util.concurrent.atomic.AtomicBoolean(true);
    var failure = new AssertionError("fixture");
    var router =
        new ConversationInputRouter(
            work -> {
              if (reject.getAndSet(false)) throw failure;
              scheduled.add(work);
            },
            (owner, prompt, inputs) -> {});
    var owner = new AgentRunContext("failed", "session", Path.of("."), "project");
    assertThatThrownBy(() -> router.submit(owner, "first")).isSameAs(failure);
    assertThat(router.containsRun("project", "failed")).isFalse();
    assertThat(router.activeRuns()).isEmpty();
    var next = new AgentRunContext("next", "session", Path.of("."), "project");
    assertThat(router.submit(next, "next")).isEqualTo(ConversationInputRouter.Disposition.STARTED);
    assertThat(scheduled).hasSize(1);
    scheduled.getFirst().run();
    assertThat(router.containsRun("project", "next")).isFalse();
  }
}
