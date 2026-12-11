package dev.mikoto2000.rei.delegationplan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.mikoto2000.rei.chatgpt.ManagedPlanClientFixture;
import dev.mikoto2000.rei.chatgpt.PlanSseAssembler;
import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.core.policy.ApprovalCommand;
import dev.mikoto2000.rei.core.policy.ToolApprovalRepository;
import dev.mikoto2000.rei.core.project.ProjectRegistry;
import dev.mikoto2000.rei.core.project.ProjectService;
import dev.mikoto2000.rei.goal.GoalDelegationReservations;
import dev.mikoto2000.rei.goal.GoalRepository;
import dev.mikoto2000.rei.llm.LlmProperties;
import dev.mikoto2000.rei.storage.ManagedPlanOwnershipFixture;
import dev.mikoto2000.rei.storage.ProtectedDelegationSnapshots;
import dev.mikoto2000.rei.storage.SqliteDelegationLedger;
import dev.mikoto2000.rei.storage.SqlitePlanDispatchOwnership;
import dev.mikoto2000.rei.storage.StorageDatabase;
import dev.mikoto2000.rei.storage.StorageMigrationCoordinator;
import dev.mikoto2000.rei.subagent.SubAgentResult;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import picocli.CommandLine;

@Tag("integration")
class ManagedPlanPreparationTest {
  @TempDir Path root;

  enum Action {
    EXECUTE,
    REVOKE_AFTER_CLAIM,
    RESTART_CANCEL_BEFORE_CLAIM
  }

  @ParameterizedTest
  @EnumSource(Action.class)
  void shellApprovalAndGoalReceiptGateTheExactSnapshotAcrossRepositoryReopen(Action action)
      throws Exception {
    var clock = Clock.systemUTC();
    var project = Files.createDirectory(root.resolve("project"));
    var file = Files.writeString(project.resolve("source.md"), "fixed snapshot text");
    var store = root.resolve("storage");
    try (var migration = new StorageMigrationCoordinator(store)) {
      migration.prepare();
    }
    var db = new StorageDatabase(store);
    var ownership = new SqlitePlanDispatchOwnership(db);
    var ledger = new SqliteDelegationLedger(db);
    var wire = new ArrayList<byte[]>();
    var client =
        ManagedPlanClientFixture.create(root.resolve("credentials"), clock, ownership, wire::add);
    var account = client.delegationBinding("default");
    ManagedPlanOwnershipFixture.provision(ownership, account.billingScope());
    ledger.registerExposureLimit(account.billingScope(), 1);

    var projects = new ProjectService(project, new ProjectRegistry(root.resolve("projects.yaml")));
    try (var selection = projects.newClient().open()) {
      projects.selectSession("session");
      var projectId = projects.currentContext().id();
      var seed = new AgentRunContext("seed", "session", project, projectId);
      var goals = goals(clock);
      var goal = goals.create(seed, "Review", "out.txt", "a".repeat(64), 2, 1);
      var claim = goals.claim(projectId, goal.id());
      var run = goals.beginAttempt(claim);
      var owner = new AgentRunContext(run, "session", project, projectId);
      var scope = PlanDisclosure.scope(owner);

      var profile =
          new PlanDisclosure.Profile(
              "default", account.registration(), "allowed", "revision", account.billingScope());
      var original =
          new ManagedPlanPreparation(
              client,
              ownership,
              ledger,
              new ProtectedDelegationSnapshots(db),
              approvals(clock),
              new GoalDelegationReservations(goals),
              clock);
      var review =
          original.request(
              owner,
              claim,
              "click",
              "default",
              "allowed",
              "revision",
              "reviewer",
              "Return the fixture result",
              "Review the file",
              List.of("source.md"),
              clock.instant().plusSeconds(60),
              (tool, input) ->
                  assertThat(input).isEqualTo(project.resolve("source.md").toString()));
      Files.writeString(file, "replacement text");
      var reconnected =
          new ManagedPlanPreparation(
              client,
              new SqlitePlanDispatchOwnership(db),
              new SqliteDelegationLedger(db),
              new ProtectedDelegationSnapshots(db),
              approvals(clock),
              new GoalDelegationReservations(goals(clock), java.util.Optional.of(ledger)),
              clock);
      var outcomes = fixtureOutcomes(review.attempt(), clock);
      assertThatThrownBy(() ->
              reconnected.prepareOperation(
                  owner,
                  claim,
                  review,
                  profile,
                  "worker",
                  () -> {},
                  outcomes,
                  Duration.ofSeconds(5),
                  8192))
          .isInstanceOf(IllegalStateException.class);
      assertThat(goals.get(projectId, goal.id()).llmCallsUsed()).isZero();
      assertThat(wire).isEmpty();

      var output = new StringWriter();
      var approval = new ApprovalCommand(approvals(clock), projects);
      approval.setShellOutput(new PrintWriter(output));
      assertThat(new CommandLine(approval).execute("approve", review.approval())).isZero();
      assertThat(output.toString()).doesNotContain("fixed snapshot text", "replacement text");
      assertThat(wire).isEmpty();

      var ready =
          reconnected.prepareOperation(
              owner,
              claim,
              review,
              profile,
              "worker",
              () -> {},
              outcomes,
              Duration.ofSeconds(5),
              8192);
      assertThat(goals.reserveLlm(claim, run)).isFalse();
      if (action == Action.RESTART_CANCEL_BEFORE_CLAIM) {
        goals.stop(claim, "PAUSED", "cancelled before dispatch");
        assertThat(reconnected.cancelUnissued(owner, claim, review)).isTrue();
        assertThat(reconnected.cancelUnissued(owner, claim, review)).isFalse();
        assertThat(goals.get(projectId, goal.id()).llmCallsUsed()).isZero();
        assertThatThrownBy(() -> ready.execute(() -> {})).isInstanceOf(IllegalStateException.class);
        assertThat(wire).isEmpty();
        return;
      }
      if (action == Action.REVOKE_AFTER_CLAIM) {
        var policyChecks = new java.util.concurrent.atomic.AtomicInteger();
        assertThatThrownBy(() ->
                ready.execute(() -> {
                  if (policyChecks.incrementAndGet() == 2)
                    assertThat(new CommandLine(approval).execute("deny", review.approval()))
                        .isZero();
                }))
            .isInstanceOf(IllegalStateException.class);
        assertThat(wire).isEmpty();
        var fenced = ledger.inspect(scope, review.attempt()).orElseThrow();
        assertThat(fenced.state()).isEqualTo(SqliteDelegationLedger.State.UNKNOWN);
        assertThat(fenced.operations()).hasSize(1);
        var control = new PlanAttemptAdministration(new SqliteDelegationLedger(db), clock);
        var report =
            control.apply(
                owner,
                review.attempt(),
                dev.mikoto2000.rei.toolcontract.DelegationAttemptControl.Action.RECONCILE);
        assertThat(report.state()).isEqualTo("UNKNOWN");
        assertThat(report.operations().getFirst().observedTokens()).isNull();
        assertThat(report.remoteStop()).isEqualTo("UNSUPPORTED");
        var other = new AgentRunContext("test", "other-session", project, projectId);
        assertThatThrownBy(() ->
                control.apply(
                    other,
                    review.attempt(),
                    dev.mikoto2000.rei.toolcontract.DelegationAttemptControl.Action.STOP))
            .hasMessage("EXECUTION_OWNER_DENIED");
        assertThat(goals.get(projectId, goal.id()).llmCallsUsed()).isEqualTo(1);
        assertThatThrownBy(() -> reconnected.cancelUnissued(owner, claim, review))
            .isInstanceOf(IllegalStateException.class);
        return;
      }
      assertThat(ready.execute(() -> {}).output()).isEqualTo("Fixture result");
      var completed = ledger.inspect(scope, review.attempt()).orElseThrow();
      assertThat(completed.state()).isEqualTo(SqliteDelegationLedger.State.COMPLETE);
      assertThat(completed.operations()).hasSize(1);
      assertThat(wire).hasSize(1);
      String sent = new String(wire.getFirst(), StandardCharsets.UTF_8);
      assertThat(sent).contains("fixed snapshot text").doesNotContain("replacement text");
      assertThat(
              HexFormat.of()
                  .formatHex(MessageDigest.getInstance("SHA-256").digest(wire.getFirst())))
          .isEqualTo(ledger.protectedPlan(scope, review.attempt()).payloadDigests().getFirst());
      assertThatThrownBy(() ->
              reconnected.prepareOperation(
                  owner,
                  claim,
                  review,
                  profile,
                  "another-worker",
                  () -> {},
                  outcomes,
                  Duration.ofSeconds(5),
                  8192))
          .isInstanceOf(IllegalStateException.class);
      assertThat(wire).hasSize(1);
    }
  }

  private PlanHttpOperation.Outcomes fixtureOutcomes(String attempt, Clock clock) {
    return new PlanHttpOperation.Outcomes() {
      @Override
      public String preserve(PlanSseAssembler.Result result) {
        return "fixture-evidence";
      }

      @Override
      public PlanHttpOperation.Validation validate(PlanSseAssembler.Result result) {
        return new PlanHttpOperation.Validation(
            "fixture-validation",
            new SubAgentResult(
                "reviewer",
                attempt,
                SubAgentResult.Status.COMPLETED,
                result.text(),
                clock.instant(),
                clock.instant()));
      }
    };
  }

  private GoalRepository goals(Clock clock) {
    return new GoalRepository(
        new DriverManagerDataSource("jdbc:sqlite:" + root.resolve("goal.db")),
        clock,
        new LlmProperties());
  }

  private ToolApprovalRepository approvals(Clock clock) {
    return new ToolApprovalRepository(
        new DriverManagerDataSource("jdbc:sqlite:" + root.resolve("approval.db")), clock);
  }
}
