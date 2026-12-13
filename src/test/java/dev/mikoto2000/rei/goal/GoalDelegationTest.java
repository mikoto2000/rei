package dev.mikoto2000.rei.goal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.mikoto2000.rei.checkpoint.CheckpointProperties;
import dev.mikoto2000.rei.checkpoint.PersistentCheckpoint;
import dev.mikoto2000.rei.checkpoint.PersistentCheckpointRepository;
import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.storage.ParentBoot;
import dev.mikoto2000.rei.storage.StorageDatabase;
import dev.mikoto2000.rei.storage.StorageMigrationCoordinator;
import dev.mikoto2000.rei.toolcontract.ParentCommands;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

@Tag("integration")
class GoalDelegationTest {
  @TempDir Path dir;
  private static final String LOCAL =
      """
      {"agent":"inspect","backendId":"rei-local","task":"review"}
      """;
  private final AtomicBoolean valid = new AtomicBoolean(true);
  private GoalRepository goals;
  private GoalRepository.Goal goal;
  private GoalRepository.Claim claim;
  private DriverManagerDataSource data;
  private PersistentCheckpointRepository checkpoints;
  private ParentBoot boot;
  private StorageDatabase storage;
  private String run;
  private AgentRunContext owner;

  @BeforeEach
  void start() throws Exception {
    var root = dir.resolve("data");
    try (var migration = new StorageMigrationCoordinator(root)) {
      migration.prepare();
    }
    storage = new StorageDatabase(root);
    data = new DriverManagerDataSource("jdbc:sqlite:" + dir.resolve("memory.db"));
    checkpoints = new PersistentCheckpointRepository(data, new CheckpointProperties());
    goals = new GoalRepository(data, Clock.systemUTC());
    goal = goals.create(context("creator"), "Review", "out.txt", "a".repeat(64), 3, 5);
    boot =
        new ParentBoot(
            storage,
            checkpoints.parentOrigin(),
            java.nio.file.Files.createDirectory(dir.resolve("proof")));
  }

  @AfterEach
  void close() throws Exception {
    boot.close();
  }

  private AgentRunContext context(String id) {
    return new AgentRunContext(id, "session", dir, "project", AgentRunContext.RequestSource.WEB);
  }

  private void select() {
    goals
        .delegations()
        .select(
            goal,
            "local-shell",
            "policy-v1",
            Instant.now().plusSeconds(300),
            List.of(LOCAL, LOCAL),
            boot,
            () -> {
              if (!valid.get()) throw new IllegalStateException("revoked");
            });
  }

  private ParentCommands.Host dispatch() {
    claim = goals.claim("project", goal.id());
    run = goals.beginAttempt(claim);
    owner = context(run);
    checkpoints.save(
        PersistentCheckpoint.initial("task", "project", "session", run, dir, "review"), 0, "start");
    assertThat(checkpoints.acquire("project", "task", run)).isTrue();
    return goals.delegations().host(claim, run);
  }

  @Test
  void selectedOnceAndBoundToOriginalOwner() {
    select();
    assertThatThrownBy(this::select).isInstanceOf(RuntimeException.class);
    var host = dispatch();
    assertThatThrownBy(() -> host.open(context("other"), "task", () -> {}))
        .isInstanceOf(IllegalStateException.class);
    var commands = host.open(owner, "task", () -> {});
    assertThatThrownBy(() -> host.open(owner, "task", () -> {}))
        .isInstanceOf(IllegalStateException.class);
    commands.beforeModel();
    assertThatThrownBy(() ->
            commands.accept(
                "ref",
                List.of(
                    new ParentCommands.Call(
                        "one", "delegateTask", LOCAL.replace("review", "change"))),
                List.of()))
        .isInstanceOf(IllegalStateException.class);
    assertThat(count("checkpoint_parent_commands")).isZero();
    commands.accept(
        "ref", List.of(new ParentCommands.Call("one", "delegateTask", LOCAL)), List.of());
    valid.set(false);
    assertThatThrownBy(() ->
            commands.invoke(
                0,
                () -> {
                  throw new AssertionError();
                }))
        .isInstanceOf(IllegalStateException.class);
    commands.stop();
    assertThat(count("checkpoint_parent_origins")).isOne();
    assertThat(count("checkpoint_parent_commands")).isOne();
    assertThat(count("goal_delegation_reservations")).isZero();
  }

  private int count(String table) {
    return goals.jdbc().sql("SELECT count(*) FROM " + table).query(Integer.class).single();
  }

  @Test
  void parentAndGoalShareOnePhysicalReservationAndOneCheckpointReceipt() {
    select();
    var commands = dispatch().open(owner, "task", () -> {});
    var budget =
        new dev.mikoto2000.rei.llm.OutputLimitRunBudget(
            0, 4, goals.modelBudget(claim, run), 0, 2, true);
    var calls = List.of(new ParentCommands.Call("one", "delegateTask", LOCAL));
    commands.beforeModel();
    commands.accept("protected", calls, List.of());
    assertThat(
            commands.invoke(
                0,
                () -> {
                  var child = commands.childCommand();
                  child.local("inspect", "local", "usage-v2/pinned");
                  assertThat(child.reserveLocal(budget::tryConsumeLlmCall)).isTrue();
                  child.startLocal(() -> {});
                  child.usage(3);
                  child.usage(9);
                  child.confirmUsage(9);
                  child.requireProjection(() -> {});
                  child.adopt();
                  return "reviewed";
                }))
        .isEqualTo("reviewed");
    commands.accept("protected", calls, List.of());
    assertThat(
            commands.invoke(
                0,
                () -> {
                  throw new AssertionError();
                }))
        .isEqualTo("reviewed");
    assertThat(goals.get("project", goal.id()).llmCallsUsed()).isOne();
    assertThat(budget.snapshot().llmCalls()).isOne();
    assertThat(count("goal_delegation_reservations WHERE state='COMMITTED' AND observed_tokens=9"))
        .isOne();
    assertThat(count("goal_delegation_receipts")).isZero();
    var state = checkpoints.get("project", "task");
    commands.checkpoint(
        List.of("reviewed"), () -> checkpoints.save(state, state.revision(), "raw-results:1"));
    assertThat(count("goal_delegation_receipts")).isOne();
    assertThat(count("checkpoint_parent_commands WHERE state='ACK'")).isOne();
    commands.stop();
  }

  private ParentCommands accepted() {
    select();
    var commands = dispatch().open(owner, "task", () -> {});
    next(commands, "one");
    return commands;
  }

  private void next(ParentCommands commands, String id) {
    commands.beforeModel();
    commands.accept(
        "ref-" + id, List.of(new ParentCommands.Call(id, "delegateTask", LOCAL)), List.of());
  }

  private void save(ParentCommands commands) {
    var state = checkpoints.get("project", "task");
    commands.checkpoint(
        List.of("reviewed"),
        () -> checkpoints.save(state, state.revision(), "raw-results:" + state.revision()));
  }

  private final java.util.concurrent.atomic.AtomicInteger issued =
      new java.util.concurrent.atomic.AtomicInteger();
  private ParentCommands.Child last;

  private String issue(ParentCommands commands) {
    return commands.invoke(
        0,
        () -> {
          var child = commands.childCommand();
          last = child;
          child.local("inspect", "local", "usage-v2/pinned");
          if (!child.reserveLocal(goals.modelBudget(claim, run)::tryReserve))
            throw new IllegalStateException("No budget");
          child.startLocal(issued::incrementAndGet);
          child.requireProjection(() -> {});
          child.adopt();
          return "reviewed";
        });
  }

  @Test
  void distinctStepsCanRequestTheSamePurposeButAThirdCannotBeInvented() {
    var commands = accepted();
    for (int index = 0; index < 2; index++) {
      if (index == 1) next(commands, "two");
      assertThat(issue(commands)).isEqualTo("reviewed");
      assertThat(issue(commands)).isEqualTo("reviewed");
      save(commands);
    }
    assertThat(issued).hasValue(2);
    assertThat(goals.get("project", goal.id()).llmCallsUsed()).isEqualTo(2);
    assertThat(count("goal_delegation_receipts")).isEqualTo(2);
    assertThatThrownBy(() -> next(commands, "regenerated"))
        .isInstanceOf(IllegalStateException.class);
    commands.stop();
    assertThat(count("checkpoint_parent_commands")).isEqualTo(2);
    assertThat(count("goal_delegation_origins")).isOne();
  }

  @Test
  void destinationFailureRollsBackTheCheckpointAckAndRedeliveryOnlyReadsTheSavedVersion() {
    var commands = accepted();
    issue(commands);
    goals
        .jdbc()
        .sql(
            "CREATE TRIGGER fail_ack BEFORE INSERT ON goal_delegation_receipts BEGIN SELECT RAISE(ABORT,'fault'); END")
        .update();
    assertThatThrownBy(() -> save(commands)).isInstanceOf(RuntimeException.class);
    assertThat(count("checkpoint_parent_commands WHERE state='SAVED'")).isOne();
    assertThat(count("goal_delegation_receipts")).isZero();
    goals.jdbc().sql("DROP TRIGGER fail_ack").update();
    assertThat(issue(commands)).isEqualTo("reviewed");
    save(commands);
    assertThat(issued).hasValue(1);
    assertThat(count("goal_delegation_receipts")).isOne();
    assertThat(count("goal_delegation_reservations")).isOne();
    commands.stop();
  }

  @Test
  void cancellationAfterAdoptionFencesGoalReceiptButKeepsLateUsage() {
    var commands = accepted();
    issue(commands);
    goals.delegations().close(goal);
    goals.cancel("project", goal.id());
    last.usage(15);
    last.confirmUsage(15);
    assertThatThrownBy(() -> save(commands)).isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> issue(commands)).isInstanceOf(IllegalStateException.class);
    assertThat(count("goal_delegation_receipts")).isZero();
    assertThat(count("goal_delegation_reservations WHERE observed_tokens=15")).isOne();
    assertThat(count("checkpoint_parent_origins WHERE confirmed=intent")).isOne();
    assertThat(issued).hasValue(1);
  }

  @Test
  void interruptedTransferIsNotRetried() {
    var commands = accepted();
    goals
        .jdbc()
        .sql(
            "CREATE TRIGGER fail_transfer BEFORE UPDATE ON goal_delegation_reservations BEGIN SELECT RAISE(ABORT,'fault'); END")
        .update();
    assertThatThrownBy(() -> issue(commands)).isInstanceOf(RuntimeException.class);
    goals.jdbc().sql("DROP TRIGGER fail_transfer").update();
    assertThatThrownBy(() -> issue(commands)).isInstanceOf(RuntimeException.class);
    assertThat(issued).hasValue(0);
    assertThat(count("goal_delegation_reservations WHERE state='PREPARED'")).isOne();
    assertThat(goals.get("project", goal.id()).llmCallsUsed()).isOne();
    commands.stop();
    assertThat(boot.inspectGoal("project", "session", run).toString())
        .contains("reserved=2", "RECONCILE_ONLY");
  }

  @Test
  void concurrentOrdinaryCallAndChildCompeteForTheSameFinalGoalSlot() throws Exception {
    var commands = accepted();
    var other = new GoalRepository(data, Clock.systemUTC());
    for (int i = 0; i < 4; i++) assertThat(other.reserveLlm(claim, run)).isTrue();
    var start = new java.util.concurrent.CyclicBarrier(2);
    try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
      var ordinary =
          pool.submit(() -> {
            start.await(10, java.util.concurrent.TimeUnit.SECONDS);
            return other.reserveLlm(claim, run);
          });
      var child =
          pool.submit(() -> {
            start.await(10, java.util.concurrent.TimeUnit.SECONDS);
            try {
              return issue(commands).equals("reviewed");
            } catch (IllegalStateException denied) {
              return false;
            }
          });
      assertThat(ordinary.get()).isNotEqualTo(child.get());
      assertThat(issued.get()).isEqualTo(child.get() ? 1 : 0);
      assertThat(count("goal_delegation_reservations")).isEqualTo(issued.get());
      assertThat(other.get("project", goal.id()).llmCallsUsed()).isEqualTo(5);
    }
    commands.stop();
  }

  @Test
  void restoredCheckpointCannotBeResealedAroundNewerAdmissions() throws Exception {
    var commands = accepted();
    var copy = dir.resolve("before.db");
    goals.jdbc().sql("VACUUM INTO ?").param(copy.toString()).update();
    issue(commands);
    boot.close();
    var restored =
        new PersistentCheckpointRepository(
            new DriverManagerDataSource("jdbc:sqlite:" + copy), new CheckpointProperties());
    assertThatThrownBy(
            () -> {
              try (var replaced =
                  new ParentBoot(storage, restored.parentOrigin(), dir.resolve("proof"))) {
                assertThat(replaced.installed()).isTrue();
              }
            })
        .isInstanceOf(IllegalStateException.class);
    assertThat(issued).hasValue(1);
  }

  @Test
  void lostOwnerAndNewBootReconcileWithoutRestoringWork() throws Exception {
    var commands = accepted();
    issue(commands);
    boot.close();
    assertThatThrownBy(() -> save(commands)).isInstanceOf(IllegalStateException.class);
    boot = new ParentBoot(storage, checkpoints.parentOrigin(), dir.resolve("proof"));
    assertThat(boot.inspectGoal("project", "session", run)).containsEntry("stopFence", "COMMITTED");
    var reopened = new GoalRepository(data, Clock.systemUTC());
    assertThatThrownBy(() -> reopened.delegations().host(claim, run))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> issue(commands)).isInstanceOf(IllegalStateException.class);
    assertThat(count("goal_delegation_receipts")).isZero();
    assertThat(issued).hasValue(1);
  }

  @Test
  void changedStageRevisionOrLostClaimClosesBeforeTheCallback() {
    var commands = accepted();
    goals
        .jdbc()
        .sql("INSERT INTO agent_goal_stage_plans VALUES(?,1,'[]','now')")
        .param(goal.id())
        .update();
    assertThatThrownBy(() -> issue(commands)).isInstanceOf(IllegalStateException.class);
    goals.jdbc().sql("DELETE FROM agent_goal_stage_plans").update();
    goals.jdbc().sql("UPDATE agent_goals SET token='replaced'").update();
    assertThatThrownBy(() -> issue(commands)).isInstanceOf(IllegalStateException.class);
    assertThat(count("goal_delegation_reservations")).isZero();
    assertThat(issued).hasValue(0);
    commands.stop();
  }

  @Test
  void anotherWriterCannotCancelOrFreezeAnUnfencedGoal() {
    var commands = accepted();
    var other = new GoalRepository(data, Clock.systemUTC());
    assertThatThrownBy(() -> other.delegations().close(goal))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> other.cancel("project", goal.id()))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> other.reconcile("project", goal.id(), run))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> other.stop(claim, "COMPLETED", "premature"))
        .isInstanceOf(IllegalStateException.class);
    assertThat(goals.active(claim, run)).isTrue();
    assertThat(count("goal_delegation_origins WHERE frozen=0")).isOne();
    commands.stop();
    other.delegations().close(goal);
    other.cancel("project", goal.id());
    assertThat(count("goal_delegation_origins WHERE frozen=1")).isOne();
    assertThat(issued).hasValue(0);
  }

  @Test
  void deadlineAndForeignScopeCannotCreateSlots() {
    var now = Instant.now();
    goals = new GoalRepository(data, Clock.fixed(now, java.time.ZoneOffset.UTC));
    assertThatThrownBy(() ->
            goals
                .delegations()
                .select(goal, "local-shell", "v1", now, List.of(LOCAL), boot, () -> {}))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() ->
            goals
                .delegations()
                .select(goal, "other", "v1", now.plusSeconds(30), List.of(LOCAL), boot, () -> {}))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() ->
            goals
                .delegations()
                .select(
                    goal,
                    "local-shell",
                    "v1",
                    now.plusSeconds(30),
                    java.util.Collections.nCopies(17, LOCAL),
                    boot,
                    () -> {}))
        .isInstanceOf(IllegalStateException.class);
    select();
    var host = dispatch();
    for (var bad :
        List.of(
            new AgentRunContext(run, "another", dir, "project", AgentRunContext.RequestSource.WEB),
            new AgentRunContext(run, "session", dir, "other", AgentRunContext.RequestSource.WEB))) {
      assertThatThrownBy(() -> host.open(bad, "task", () -> {}))
          .isInstanceOf(IllegalStateException.class);
    }
    var commands = host.open(owner, "task", () -> {});
    commands.beforeModel();
    for (String fake :
        List.of(
            LOCAL.replace("rei-local", "codex-cli"),
            LOCAL.replace("}", ",\"goalId\":\"other\"}"))) {
      assertThatThrownBy(() ->
              commands.accept(
                  "ref", List.of(new ParentCommands.Call("one", "delegateTask", fake)), List.of()))
          .isInstanceOf(IllegalStateException.class);
    }
    assertThat(count("checkpoint_parent_commands")).isZero();
    assertThat(count("goal_delegation_origins")).isOne();
    commands.stop();
  }

  @Test
  void lostSlotAndStopConfirmationCannotCreateAReplacement() throws Exception {
    select();
    var commands = dispatch().open(owner, "task", () -> {});
    commands.beforeModel();
    goals
        .jdbc()
        .sql(
            "CREATE TRIGGER no_slot BEFORE INSERT ON checkpoint_parent_commands BEGIN SELECT RAISE(ABORT,'slot'); END")
        .update();
    assertThatThrownBy(() ->
            commands.accept(
                "ref", List.of(new ParentCommands.Call("one", "delegateTask", LOCAL)), List.of()))
        .isInstanceOf(RuntimeException.class);
    assertThat(count("checkpoint_parent_commands")).isZero();
    assertThat(count("goal_delegation_reservations")).isZero();
    goals.jdbc().sql("DROP TRIGGER no_slot").update();
    goals
        .jdbc()
        .sql(
            "CREATE TRIGGER no_confirm BEFORE UPDATE OF confirmed ON checkpoint_parent_origins BEGIN SELECT RAISE(ABORT,'stop'); END")
        .update();
    assertThatThrownBy(() -> goals.delegations().close(goal)).isInstanceOf(RuntimeException.class);
    assertThat(count("checkpoint_parent_origins WHERE intent IS NOT NULL AND confirmed IS NULL"))
        .isOne();
    assertThatThrownBy(commands::beforeModel).isInstanceOf(IllegalStateException.class);
    goals.jdbc().sql("DROP TRIGGER no_confirm").update();
    boot.close();
    boot = new ParentBoot(storage, checkpoints.parentOrigin(), dir.resolve("proof"));
    assertThat(count("checkpoint_parent_origins WHERE confirmed=intent")).isOne();
    assertThat(boot.inspectGoal("project", "session", run)).containsEntry("stopFence", "COMMITTED");
    assertThat(count("goal_delegation_receipts")).isZero();
    assertThat(issued).hasValue(0);
  }

  @Test
  void aChangedDefinitionAfterAdoptionCannotReceiveTheOldVersion() {
    var commands = accepted();
    issue(commands);
    goals
        .jdbc()
        .sql("UPDATE agent_goals SET max_calls=max_calls-1 WHERE id=?")
        .param(goal.id())
        .update();
    assertThatThrownBy(() -> save(commands)).isInstanceOf(IllegalStateException.class);
    assertThat(count("checkpoint_parent_commands WHERE state='SAVED'")).isOne();
    assertThat(count("goal_delegation_receipts")).isZero();
    assertThat(issued).hasValue(1);
    commands.stop();
  }
}
