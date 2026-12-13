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
}
