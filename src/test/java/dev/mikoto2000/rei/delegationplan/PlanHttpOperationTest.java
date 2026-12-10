package dev.mikoto2000.rei.delegationplan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.mikoto2000.rei.chatgpt.PlanClient;
import dev.mikoto2000.rei.chatgpt.PlanSseAssembler;
import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.storage.SqliteDelegationLedger;
import dev.mikoto2000.rei.storage.StorageDatabase;
import dev.mikoto2000.rei.storage.StorageMigrationCoordinator;
import dev.mikoto2000.rei.subagent.SubAgentDefinition;
import dev.mikoto2000.rei.subagent.SubAgentResult;
import dev.mikoto2000.rei.subagent.SubAgentToolPolicy;
import dev.mikoto2000.rei.subagent.delegation.BackendRegistry;
import dev.mikoto2000.rei.subagent.delegation.DelegationDefinitions;
import dev.mikoto2000.rei.subagent.delegation.DelegationService;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@Tag("integration")
class PlanHttpOperationTest {
  @TempDir Path root;

  @Test
  void registryDispatchesOneAlreadyApprovedRequestAndAcceptsOnlyValidatedEvidence()
      throws Exception {
    Instant now = Instant.parse("2026-01-01T00:00:00Z");
    Clock clock = Clock.fixed(now, ZoneOffset.UTC);
    try (var gate = new StorageMigrationCoordinator(root)) {
      gate.prepare();
    }
    var ledger = new SqliteDelegationLedger(new StorageDatabase(root));
    var scope = new SqliteDelegationLedger.Scope("project", "session", "principal");
    ledger.registerExposureLimit("account-registration", 1);
    var fixed =
        PlanClient.fixRequest(
            "account",
            "registration",
            "model",
            "Instructions",
            List.of(new PlanClient.Input("user", "task+approved snapshot bytes")),
            4000);
    var prepared =
        ledger.prepare(
            scope,
            new SqliteDelegationLedger.Plan(
                "manual-admission",
                "plan-ref",
                "a".repeat(64),
                "snapshot-ref",
                "profile-rev",
                "registration",
                "account-registration",
                "model",
                now.plusSeconds(60),
                List.of(fixed.payloadDigest())));
    ledger.approve(scope, prepared.id(), prepared.digest(), "human-decision", now);
    var lease = ledger.acquire(scope, prepared.id(), "worker", now, Duration.ofSeconds(30));
    var client = mock(PlanClient.class);
    when(client.inferFixed(eq(fixed), any(), eq(4000), any(), any()))
        .thenAnswer(call -> {
          Consumer<Runnable> start = call.getArgument(4);
          start.accept(() ->
              assertThat(ledger.inspect(scope, prepared.id()).orElseThrow().operations())
                  .hasSize(1));
          return new PlanSseAssembler.Result(
              PlanSseAssembler.State.COMPLETED, "validated", 17, "response", null);
        });
    var operation =
        new PlanHttpOperation(
            client,
            fixed,
            ledger,
            lease,
            new PlanHttpOperation.Outcomes() {
              @Override
              public String preserve(PlanSseAssembler.Result response) {
                return "evidence";
              }

              @Override
              public PlanHttpOperation.Validation validate(PlanSseAssembler.Result response) {
                var snapshot = ledger.inspect(scope, prepared.id()).orElseThrow();
                assertThat(snapshot.state()).isEqualTo(SqliteDelegationLedger.State.ACTIVE);
                assertThat(snapshot.operations().getFirst().resultRef()).isEqualTo("evidence");
                return new PlanHttpOperation.Validation(
                    "validation",
                    new SubAgentResult(
                        "agent",
                        prepared.id(),
                        SubAgentResult.Status.COMPLETED,
                        response.text(),
                        now,
                        now));
              }
            },
            clock,
            Duration.ofSeconds(5),
            4000);
    var binding =
        new PlanHttpDelegationBackend.Binding(
            "model", "agent", "task", "project", "session", operation);
    var service =
        new DelegationService(
            new BackendRegistry(List.of(new PlanHttpDelegationBackend())),
            (profile, model) -> binding,
            new SubAgentToolPolicy(Set.of()));
    var plan = service.plan(definitions(), "agent", "task", null, null);
    var owner = new AgentRunContext("manual", "session", root, "project");
    var run =
        service
            .start(plan, owner, null, null, () -> {}, ignored -> {})
            .toCompletableFuture()
            .get(5, TimeUnit.SECONDS);
    assertThat(run.result().toCompletableFuture().get(5, TimeUnit.SECONDS).output())
        .isEqualTo("validated");
    var result = ledger.inspect(scope, prepared.id()).orElseThrow();
    assertThat(result.state()).isEqualTo(SqliteDelegationLedger.State.COMPLETE);
    assertThat(result.operations().getFirst().observedTokens()).isEqualTo(17L);
    assertThat(result.operations().getFirst().validatedRef()).isEqualTo("validation");
  }

  private DelegationDefinitions definitions() {
    var role =
        new SubAgentDefinition(
            "role",
            "Role",
            "Fixture",
            "Instructions",
            List.of(),
            null,
            1,
            Duration.ofSeconds(10),
            root);
    return new DelegationDefinitions(
        "revision",
        Map.of("role", new DelegationDefinitions.Role(role, Set.of(), true, true, null)),
        Map.of(
            "profile",
            new DelegationDefinitions.Profile(
                "profile", "plan-http", "account", "model", Set.of("model"), true)),
        Map.of(
            "policy",
            new DelegationDefinitions.Policy(
                "policy", Set.of(), 1, Duration.ofSeconds(10), false, true)),
        Map.of(
            "agent",
            new DelegationDefinitions.Agent(
                "agent", "role", "policy", "profile", Set.of("profile"), false, true)));
  }
}
