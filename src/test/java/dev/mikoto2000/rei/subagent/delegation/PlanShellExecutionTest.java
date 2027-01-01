package dev.mikoto2000.rei.subagent.delegation;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import dev.mikoto2000.rei.chatgpt.ManagedPlanClientFixture;
import dev.mikoto2000.rei.core.policy.ActionCapability;
import dev.mikoto2000.rei.core.policy.ApprovalCommand;
import dev.mikoto2000.rei.core.policy.ToolApprovalRepository;
import dev.mikoto2000.rei.core.policy.ToolPermissionGuard;
import dev.mikoto2000.rei.core.policy.ToolPermissionPolicy;
import dev.mikoto2000.rei.core.policy.ToolPermissionProperties;
import dev.mikoto2000.rei.core.project.ProjectRegistry;
import dev.mikoto2000.rei.core.project.ProjectService;
import dev.mikoto2000.rei.delegationplan.PlanAttemptAdministration;
import dev.mikoto2000.rei.delegationplan.PlanDelegationNotices;
import dev.mikoto2000.rei.delegationplan.PlanHttpDelegationBackend;
import dev.mikoto2000.rei.delegationplan.PlanShellExecution;
import dev.mikoto2000.rei.delegationplan.VerifiedPlanRoutes;
import dev.mikoto2000.rei.event.AgentEventFactory;
import dev.mikoto2000.rei.storage.PlanShellActivations;
import dev.mikoto2000.rei.storage.SqliteDelegationLedger;
import dev.mikoto2000.rei.storage.SqlitePlanDispatchOwnership;
import dev.mikoto2000.rei.storage.StorageDatabase;
import dev.mikoto2000.rei.storage.StorageMigrationCoordinator;
import dev.mikoto2000.rei.storage.StorageObjectRegistry;
import dev.mikoto2000.rei.subagent.SubAgentCommand;
import dev.mikoto2000.rei.subagent.SubAgentToolPolicy;
import dev.mikoto2000.rei.testsupport.AdjustableClock;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import picocli.CommandLine;
import tools.jackson.databind.json.JsonMapper;

@Tag("integration")
public class PlanShellExecutionTest {
  @TempDir Path root;
  private String wizardMode;
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String YAML =
      """
      api-version: rei.delegation/v1
      roles: [{id: inspect, name: Inspect, system-prompt: Review sources}]
      profiles:
        - id: personal
          type: plan-http
          auth: {method: plan-registration, ref: default}
          billing-route: fixture-plan
          model: {mode: explicit, id: allowed}
      policies:
        - id: docs
          access: {data-mode: fixed-snapshot, paths: [docs/**]}
          approval: {external: per-run}
      agents: [{id: inspect, role: inspect, policy: docs, backend: {default: personal}}]
      """;

  @org.junit.jupiter.api.Test
  void claudeProfileBindsCredentialAndRefusesPlanRegistration() throws Exception {
    String configured =
        YAML.replace(
                "type: plan-http", "type: claude-code\n    settings: {environment-ref: fixture}")
            .replace("plan-registration", "credential-ref");
    var file = root.resolve("claude.yaml");
    Files.writeString(file, configured);
    var loader =
        new DelegationConfigLoader(root, new SubAgentToolPolicy(Set.of()), ignored -> false);
    assertThat(loader.load().profiles().get("personal").spawned()).isTrue();
    Files.writeString(file, configured.replace("credential-ref", "plan-registration"));
    org.assertj.core.api.Assertions.assertThatThrownBy(loader::load)
        .isInstanceOf(DelegationConfigLoader.Diagnostic.class);
  }

  @ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(strings = {"codex-app-server", "codex-cli"})
  void spawnedCodexProfileRequiresAnEnvironmentAndFixedSnapshot(String type) throws Exception {
    String configured =
        YAML.replace(
            "type: plan-http", "type: " + type + "\n    settings: {environment-ref: fixture}");
    Path file = root.resolve("profile.yaml");
    Files.writeString(file, configured);
    var loader =
        new DelegationConfigLoader(root, new SubAgentToolPolicy(Set.of()), ignored -> false);
    assertThat(loader.load().profiles().get("personal").type()).isEqualTo(type);
    for (String invalid :
        List.of(
            configured.replace("environment-ref: fixture", "executable: fixture"),
            configured.replace("environment-ref: fixture", "environment-ref: ../other"),
            configured.replace(
                "data-mode: fixed-snapshot, paths: [docs/**]", "data-mode: local-only"),
            configured.replace(
                "approval: {external: per-run}",
                "approval: {external: per-run}\n    budget: {units: {llm-calls: {mode: strict, limit: 1}}}"))) {
      Files.writeString(file, invalid);
      org.assertj.core.api.Assertions.assertThatThrownBy(loader::load)
          .isInstanceOf(DelegationConfigLoader.Diagnostic.class);
    }
  }

  @ParameterizedTest
  @org.junit.jupiter.params.provider.CsvSource({
    "false,false,false",
    "true,false,false",
    "false,true,false",
    "true,true,false",
    "false,false,true"
  })
  void approvedShellPlanUsesClaimedTransportAndNeverReissues(
      boolean disconnect, boolean grouped, boolean stopped) throws Exception {
    scenario(disconnect, grouped, stopped, null);
  }

  @ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(
      strings = {
        "ready",
        "denied",
        "cancel-before",
        "cancel-after",
        "changed",
        "expires",
        "unready",
        "no-catalog",
        "disconnect",
        "disconnect-cancel",
        "queued-stop",
        "eof",
        "ctrl-c",
        "session",
        "reload",
        "reload-cancel",
        "reload-eof",
        "reload-ctrl-c",
        "disabled-profile",
        "standing",
        "additional"
      })
  void fixedWizardUsesOwnedApprovalAndAttempt(String mode) throws Exception {
    wizardMode = mode;
    try {
      scenario(
          mode.startsWith("disconnect"),
          false,
          false,
          "additional".equals(mode) ? "source-complete" : null);
    } finally {
      if (sourceHost != null) sourceHost.close();
    }
  }

  private void wizard(
      SubAgentCommand command,
      CommandLine shell,
      StringWriter output,
      List<String> wire,
      Path source,
      ProjectService projects,
      ToolApprovalRepository approvals,
      AdjustableClock clock,
      DelegationAdministration administration,
      Path configDir)
      throws Exception {
    String mode = wizardMode;
    boolean cancelAfterRejection =
        Set.of("reload-cancel", "reload-eof", "reload-ctrl-c").contains(mode);
    if ("standing".equals(mode)) {
      Files.writeString(
          configDir.resolve("plan.yaml"),
          YAML.replace("external: per-run", "external: standing")
              .replace(
                  "agents:",
                  """
                      standing-grants:
                        - id: docs-review
                          scope:
                            subjects: [local-shell]
                            projects: [%s]
                            roles: [inspect]
                            agents: [inspect]
                            profiles: [personal]
                            auth-refs: [default]
                            model-modes: [explicit]
                            billing-routes: [fixture-plan]
                            purposes: [review]
                          paths: [docs/**]
                          operations: [dispatch, snapshot-send]
                          expires-at: "%s"
                          limits: {per-activation-attempts: 1, lifetime-attempts: 2}
                  agents:\
                  """
                      .formatted(
                          projects.currentContext().id(), clock.instant().plusSeconds(600))));
    }
    assertThat(shell.execute("config", "reload")).as(output.toString()).isZero();
    if ("disabled-profile".equals(mode))
      assertThat(shell.execute("config", "disable-profile", "personal")).isZero();
    if (Set.of(
                "ready",
                "denied",
                "cancel-before",
                "cancel-after",
                "changed",
                "expires",
                "no-catalog",
                "disconnect",
                "disconnect-cancel",
                "queued-stop",
                "eof",
                "ctrl-c",
                "session",
                "reload")
            .contains(mode)
        || cancelAfterRejection) {
      assertThat(shell.execute("backend", "route", "activate", "personal"))
          .as(output.toString())
          .isZero();
      if (!"no-catalog".equals(mode))
        assertThat(shell.execute("backend", "models", "personal", "--refresh")).isZero();
    }
    output.getBuffer().setLength(0);
    var answers = new java.util.ArrayDeque<String>();
    boolean unavailable =
        Set.of("unready", "no-catalog", "disabled-profile", "standing", "additional")
            .contains(mode);
    if (unavailable) {
      answers.addAll(List.of("1", "1", "c"));
    } else {
      answers.addAll(
          List.of(
              "1",
              "1",
              "1",
              "t",
              "固定資料の確認",
              "二行目",
              ".",
              "a",
              "../bad",
              "a",
              "docs/a.md",
              "e",
              "[]",
              ".",
              "e",
              "{\"checked\":true}",
              ".",
              "p"));
      answers.addAll(
          switch (mode) {
            case "ready" -> List.of("d", "r", "a", "", "r", "u", "d", "b");
            case "denied" -> List.of("d", "n");
            case "cancel-before" -> List.of("d", "c");
            case "cancel-after" -> List.of("d", "a", "c");
            case "changed" ->
                List.of("d", "a", "b", "t", "修正済み", ".", "p", "d", "r", "a", "r", "b");
            case "expires" -> List.of("d", "<expire>", "a", "r", "b", "c");
            case "disconnect", "queued-stop" -> List.of("d", "a", "r", "u", "b");
            case "disconnect-cancel" -> List.of("d", "a", "r", "u", "c");
            case "eof" -> List.of("d", "<eof>");
            case "ctrl-c" -> List.of("d", "a", "<interrupt>");
            case "session" -> List.of("d", "a", "<session>", "r");
            case "reload" -> List.of("d", "a", "<reload>", "r", "u", "b");
            case "reload-cancel" -> List.of("d", "a", "<reload>", "r", "c");
            case "reload-eof" -> List.of("d", "a", "<reload>", "r", "<eof>");
            case "reload-ctrl-c" -> List.of("d", "a", "<reload>", "r", "<interrupt>");
            default -> throw new AssertionError(mode);
          });
    }
    var dispatches = new java.util.concurrent.atomic.AtomicInteger();
    var selectedClient = projects.currentClient();
    long selectionEpoch = selectedClient.selectionEpoch();
    org.junit.jupiter.api.function.Executable open =
        () ->
            dev.mikoto2000.rei.DelegationWizardShellFixture.open(
                command,
                new PrintWriter(output, true),
                prompt -> {
                  if (dispatches.get() == 0) assertThat(wire).isEmpty();
                  String next = answers.removeFirst();
                  if (cancelAfterRejection && Set.of("c", "<eof>", "<interrupt>").contains(next))
                    assertThat(prompt).contains("c: 取り消す");
                  switch (next) {
                    case "<expire>" -> clock.advance(Duration.ofMinutes(5));
                    case "<session>" -> projects.selectSession("other");
                    case "<reload>" -> {
                      try {
                        var yaml = configDir.resolve("plan.yaml");
                        Files.writeString(
                            yaml, Files.readString(yaml).replace("Review sources", "Read sources"));
                      } catch (java.io.IOException error) {
                        throw new java.io.UncheckedIOException(error);
                      }
                      assertThat(administration.reload().valid()).isTrue();
                    }
                    case "<eof>" -> throw new org.jline.reader.EndOfFileException();
                    case "<interrupt>" -> throw new org.jline.reader.UserInterruptException("");
                    default -> {
                      return next;
                    }
                  }
                  return answers.removeFirst();
                },
                () -> selectedClient.selectionEpoch() == selectionEpoch,
                (work, stop) -> {
                  dispatches.incrementAndGet();
                  assertThat(wire).isEmpty();
                  if ("queued-stop".equals(mode)) assertThat(stop.getAsBoolean()).isTrue();
                  if ("ready".equals(mode)) {
                    try {
                      Files.writeString(source, "changed after approval");
                    } catch (java.io.IOException closed) {
                      throw new java.io.UncheckedIOException(closed);
                    }
                  }
                  work.run();
                });
    switch (mode) {
      case "eof", "reload-eof" ->
          org.junit.jupiter.api.Assertions.assertThrows(
              org.jline.reader.EndOfFileException.class, open);
      case "ctrl-c", "reload-ctrl-c" ->
          org.junit.jupiter.api.Assertions.assertThrows(
              org.jline.reader.UserInterruptException.class, open);
      default -> {
        try {
          open.execute();
        } catch (Exception failure) {
          throw failure;
        } catch (Throwable failure) {
          throw new AssertionError(failure);
        }
      }
    }
    String transcript = output.toString();
    assertThat(answers).as(transcript).isEmpty();
    if (unavailable) {
      assertThat(transcript)
          .contains(
              switch (mode) {
                case "no-catalog" -> "MODEL_UNAVAILABLE";
                case "disabled-profile" -> "PROFILE_REVOKED";
                case "standing" -> "WIZARD_STANDING_GRANT";
                case "additional" -> "WIZARD_ADDITIONAL_DISCLOSURE";
                default -> "CAPABILITY_UNVERIFIED";
              });
      assertThat(dispatches).hasValue(0);
      assertThat(wire).isEmpty();
      return;
    }
    assertThat(transcript)
        .contains(
            "固定資料の確認\n二行目",
            "計画プレビュー",
            "docs/a.md [",
            "結果条件 {\"checked\":true}",
            "プロジェクト内の相対パス",
            "空でない JSON オブジェクト",
            "開示予定の固定資料");
    var ids =
        java.util.regex.Pattern.compile("計画 ID / Attempt ID ([a-f0-9-]+) / 承認 ID ([a-f0-9-]+)")
            .matcher(transcript)
            .results()
            .toList();
    assertThat(ids).isNotEmpty();
    if ("session".equals(mode)) {
      assertThat(transcript).contains("EXECUTION_OWNER_DENIED");
      projects.selectSession("test-shell");
    }
    String old = ids.getFirst().group(1);
    output.getBuffer().setLength(0);
    assertThat(shell.execute("attempt", "show", old, "--format", "json")).isZero();
    String state = JSON.readTree(output.toString()).path("data").path("state").asString();
    switch (mode) {
      case "ready" -> {
        assertThat(state).isEqualTo("COMPLETE");
        assertThat(wire)
            .hasSize(1)
            .first()
            .asString()
            .contains("original")
            .doesNotContain("changed after approval");
        assertThat(transcript).contains("承認状態 PENDING", "承認状態 APPROVED", "Attempt 状態 COMPLETE");
      }
      case "changed" -> {
        assertThat(ids).hasSize(2);
        assertThat(ids.getLast().group(1)).isNotEqualTo(old);
        assertThat(ids.getLast().group(2)).isNotEqualTo(ids.getFirst().group(2));
        assertThat(state).isEqualTo("STOPPED");
        assertThat(wire).hasSize(1).first().asString().contains("修正済み");
      }
      case "disconnect", "disconnect-cancel" -> {
        assertThat(state).isEqualTo("UNKNOWN");
        assertThat(transcript).contains("Attempt 状態 UNKNOWN");
        assertThat(wire).hasSize(1);
        if ("disconnect-cancel".equals(mode))
          assertThat(approvals.shellDelegations(projects.currentContext().id(), "test-shell"))
              .anySatisfy(row -> {
                assertThat(row.id()).isEqualTo(ids.getFirst().group(2));
                assertThat(row.status()).isEqualTo("DELEGATION_PREPARED");
              });
      }
      case "reload" -> {
        assertThat(state).isEqualTo("PREPARED");
        assertThat(transcript).contains("PROFILE_REVOKED");
        assertThat(wire).isEmpty();
      }
      case "reload-cancel", "reload-eof", "reload-ctrl-c" -> {
        assertThat(transcript).contains("PROFILE_REVOKED", "承認状態 APPROVED");
        assertThat(dispatches).hasValue(1);
        assertThat(wire).isEmpty();
        assertThat(state).isEqualTo("STOPPED");
        assertThat(transcript).contains("承認状態 DENIED");
        output.getBuffer().setLength(0);
        var approval = new ApprovalCommand(approvals, projects);
        approval.setShellOutput(new PrintWriter(output, true));
        assertThat(new CommandLine(approval).execute("show", ids.getFirst().group(2))).isZero();
        assertThat(output.toString()).contains("[DENIED]");
        Files.writeString(configDir.resolve("plan.yaml"), YAML);
        assertThat(administration.reload().valid()).isTrue();
      }
      default -> {
        assertThat(state).isEqualTo("STOPPED");
        assertThat(wire).isEmpty();
      }
    }
    if ("expires".equals(mode)) assertThat(transcript).contains("承認状態 EXPIRED");
    if (Set.of("denied", "cancel-before", "cancel-after", "changed", "eof", "ctrl-c", "session")
        .contains(mode)) assertThat(transcript).contains("承認状態 DENIED");
    int sent = wire.size();
    assertThat(shell.execute("run", "--plan", old, "--format", "json")).isNotZero();
    assertThat(wire).hasSize(sent);
  }

  @ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(
      strings = {
        "complete",
        "disconnect",
        "denied",
        "host-timeout",
        "stop",
        "tool",
        "lost-turn-receipt",
        "thread-save",
        "foreign-account",
        "hidden-model",
        "launch-failure",
        "limited-tool",
        "version",
        "handshake",
        "reactivate"
      })
  void approvedAppServerTurnUsesOnlyItsOwnedChannel(String mode) throws Exception {
    scenario(!Set.of("complete", "stop").contains(mode), false, mode.equals("stop"), mode);
  }

  @ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(
      strings = {
        "cli-success",
        "cli-tool",
        "cli-nonzero",
        "cli-duplicate",
        "cli-incomplete",
        "cli-no-usage",
        "cli-extra",
        "cli-broken",
        "cli-limit",
        "cli-revoke-before-input",
        "cli-pressure-stop",
        "cli-pressure-revoke",
        "cli-pressure-auth",
        "cli-pressure-expiry",
        "cli-pressure-policy",
        "cli-pressure-unread",
        "cli-issue-fault",
        "cli-expiry",
        "cli-revoke",
        "cli-missing",
        "cli-stderr",
        "cli-denied-model",
        "cli-wrong-payer",
        "cli-version",
        "cli-unverified",
        "cli-drift",
        "cli-stop"
      })
  void codexCliUsesOnlyItsApprovedProcess(String mode) throws Exception {
    scenario(
        !Set.of("cli-success", "cli-duplicate", "cli-no-usage").contains(mode), false, false, mode);
  }

  /** Hold a correlated reply until the Shell returns from its independent host wait. */
  private static final class BlockedTurn {
    private final java.util.concurrent.CountDownLatch received =
        new java.util.concurrent.CountDownLatch(1);
    private final java.util.concurrent.CountDownLatch release =
        new java.util.concurrent.CountDownLatch(1);
    private java.util.concurrent.CompletableFuture<?> worker;

    DelegationAdministration delayHost(DelegationAdministration real, AdjustableClock clock) {
      var proxy = org.mockito.Mockito.spy(real);
      org.mockito.Mockito.doAnswer(
              call -> {
                var run = (AgentBackend.Run) call.callRealMethod();
                worker = run.result().toCompletableFuture();
                await(received);
                clock.advance(Duration.ofMinutes(2));
                return run;
              })
          .when(proxy)
          .startExternal(
              org.mockito.ArgumentMatchers.any(),
              org.mockito.ArgumentMatchers.anyString(),
              org.mockito.ArgumentMatchers.any(),
              org.mockito.ArgumentMatchers.any(),
              org.mockito.ArgumentMatchers.isNull());
      return proxy;
    }

    void holdResponse() {
      received.countDown();
      await(release);
    }

    void releaseResponse() throws Exception {
      release.countDown();
      if (worker != null)
        worker.handle((value, failure) -> null).get(10, java.util.concurrent.TimeUnit.SECONDS);
    }

    private static void await(java.util.concurrent.CountDownLatch latch) {
      try {
        assertThat(latch.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
      } catch (InterruptedException failure) {
        Thread.currentThread().interrupt();
        throw new AssertionError(failure);
      }
    }
  }

  private record Window(int admin, int role, int policy, int planAge, int elapsed, int effective) {}

  @ParameterizedTest
  @org.junit.jupiter.params.provider.CsvSource({
    "0,0,0,0,75,120,true",
    "60,90,80,0,60,60,false",
    "100,55,90,0,55,55,false",
    "100,90,45,0,45,45,false",
    "600,600,600,260,40,40,false"
  })
  void anApprovedTurnUsesTheShortestRemainingDeadline(
      int admin, int role, int policy, int planAge, int elapsed, int effective, boolean completes)
      throws Exception {
    scenario(
        !completes,
        false,
        false,
        "elapsed",
        new Window(admin, role, policy, planAge, elapsed, effective));
  }

  @ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(
      strings = {
        "product-success",
        "product-disconnect",
        "product-no-usage",
        "product-late-usage",
        "product-late-extra",
        "product-late-model",
        "product-late-turn",
        "product-other-session",
        "product-checkpoint",
        "product-old-sample",
        "product-summary-extra",
        "product-model-lifecycle",
        "product-post-idle-start",
        "product-fusion",
        "product-message-call-mismatch",
        "product-shutdown",
        "product-expiry",
        "product-cancel-approval",
        "product-foreign-accounting",
        "product-duplicate",
        "product-foreign",
        "product-foreign-user-turn",
        "product-fallback",
        "product-tool-usage",
        "product-denied-model",
        "product-unbound-route",
        "product-permission",
        "product-stop",
        "product-revoked"
      })
  void copilotUsesApprovedSnapshotAndRetainsUncertainCharges(String mode) throws Exception {
    scenario(
        mode.endsWith("disconnect")
            || mode.endsWith("foreign")
            || mode.endsWith("foreign-user-turn")
            || mode.endsWith("foreign-accounting")
            || mode.endsWith("late-extra")
            || mode.endsWith("post-idle-start")
            || mode.endsWith("summary-extra")
            || mode.endsWith("fusion")
            || mode.endsWith("message-call-mismatch")
            || mode.endsWith("late-model")
            || mode.endsWith("late-turn")
            || mode.endsWith("shutdown")
            || mode.endsWith("expiry")
            || mode.endsWith("cancel-approval")
            || mode.endsWith("fallback")
            || mode.endsWith("tool-usage")
            || mode.endsWith("permission")
            || mode.endsWith("stop")
            || mode.endsWith("revoked"),
        false,
        false,
        mode);
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(
      strings = {
        "human",
        "invalid",
        "revoke",
        "claim-stop",
        "denied-issue",
        "missing-proof",
        "foreign",
        "duplicate",
        "lost",
        "after-stop",
        "timed",
        "restore",
        "only-p",
        "only-d",
        "unauthorized",
        "no-disclosure",
        "initial-tool",
        "second-tool",
        "wait-before",
        "p-proof",
        "generation-lost"
      })
  void copilotDisclosure(String mode) throws Exception {
    try {
      scenario(!mode.equals("human"), false, false, "product-source-" + mode);
    } finally {
      if (sourceHost != null) sourceHost.close();
    }
  }

  @org.junit.jupiter.api.Test
  void copilotDisconnectAfterIdleKeepsEvidenceAndExposure() throws Exception {
    scenario(true, false, false, "product-tail-eof");
  }

  @ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(
      strings = {
        "claude-success",
        "claude-cost-only",
        "claude-no-tokens",
        "claude-extra-request",
        "claude-extra-iteration",
        "claude-collision",
        "claude-init-auth",
        "claude-init-version",
        "claude-keyref",
        "claude-bad-result-id",
        "claude-error-result",
        "claude-no-usage",
        "claude-duplicate",
        "claude-tool",
        "claude-extra",
        "claude-foreign",
        "claude-model",
        "claude-broken",
        "claude-incomplete",
        "claude-nonzero",
        "claude-stderr",
        "claude-version",
        "claude-drift",
        "claude-before",
        "claude-unverified",
        "claude-legacy-owner",
        "claude-billing-alias",
        "claude-pressure-stop",
        "claude-pressure-revoke",
        "claude-pressure-auth",
        "claude-pressure-expiry"
      })
  void claudeCodeUsesApprovedSessionAndRetainsUncertainUsage(String mode) throws Exception {
    scenario(
        !Set.of(
                "claude-success",
                "claude-cost-only",
                "claude-no-tokens",
                "claude-collision",
                "claude-no-usage",
                "claude-duplicate")
            .contains(mode),
        false,
        false,
        mode);
  }

  @ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(
      strings = {
        "pre",
        "repeat",
        "unauthorized",
        "invalid",
        "limit",
        "disconnect",
        "human",
        "refuse",
        "revoke",
        "no-disclosure",
        "oversize",
        "changed-frame",
        "wrong-viewer"
      })
  void oneFixedSource(String mode) throws Exception {
    try {
      scenario(false, false, false, "source-" + mode);
    } finally {
      if (sourceHost != null) sourceHost.close();
    }
  }

  @ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(
      strings = {
        "parent-stop",
        "claim-stop",
        "after-stop",
        "pre-stop",
        "shrink",
        "revoke-p",
        "rpc-gone",
        "timed",
        "rollback-clock",
        "lease",
        "lost",
        "swapped",
        "foreign-turn",
        "channel",
        "same-id",
        "turn-end",
        "expired",
        "denied-issue",
        "no-wait"
      })
  void sourceStops(String mode) throws Exception {
    oneFixedSource(mode);
  }

  @ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(
      strings = {
        "only-p",
        "only-d",
        "neither",
        "no-tokens",
        "rollback",
        "store-fail",
        "approval-lost",
        "claim-lost",
        "proof-missing",
        "restore",
        "receipt-fail",
        "frame-fail",
        "usage-fail",
        "terminal-fail",
        "written-lost",
        "new-boot",
        "bad-subtotal",
        "receive-again",
        "tool-after",
        "denied-request",
        "clock-edge",
        "pending-exit",
        "pre-missing",
        "no-request",
        "strict",
        "while-waiting",
        "late",
        "no-slot",
        "lease-drift",
        "duplicate-key",
        "new-model",
        "new-actor"
      })
  void sourceAccounting(String mode) throws Exception {
    oneFixedSource(mode);
  }

  @ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(
      strings = {
        "forge",
        "audit-result",
        "audit-validated",
        "audit-usage",
        "audit-prefix",
        "audit-pending",
        "audit-done",
        "audit-display",
        "audit-binding",
        "audit-disguise",
        "audit-tables",
        "audit-all",
        "peek-zero",
        "peek-absent",
        "audit-managed",
        "audit-loose",
        "peek-expired",
        "peek-wall",
        "audit-state",
        "audit-history",
        "audit-coverage",
        "audit-witness",
        "audit-replace",
        "audit-frame",
        "audit-approval",
        "audit-root",
        "audit-closed",
        "audit-state-tail",
        "audit-raw-frame",
        "audit-missing-op",
        "audit-digest",
        "audit-stop",
        "audit-payer",
        "rollback-effect",
        "rollback-adopt",
        "prior-adopt",
        "prior-write",
        "time-again",
        "time-edge",
        "time-many",
        "time-write",
        "time-wall",
        "time-response",
        "effect-lost",
        "effect-owner",
        "p-proof",
        "p-issued",
        "rpc-bind",
        "rpc-proof",
        "rpc-recycle",
        "rpc-vanish",
        "rpc-throw",
        "rpc-cut",
        "rpc-call",
        "rpc-thread"
      })
  void sourceReview(String mode) throws Exception {
    oneFixedSource(mode);
  }

  private dev.mikoto2000.rei.delegationplan.SourceFixture sourceHost;

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(
      strings = {
        "ok",
        "missing",
        "repeat",
        "other",
        "revoke",
        "cut",
        "cancel",
        "restore",
        "usage-id",
        "sequence",
        "provider",
        "counts",
        "reason",
        "no-generation",
        "unused-expired",
        "waiting-expired",
        "origin-window",
        "short-window",
        "claim-window",
        "witness"
      })
  void copilotContinue(String mode) throws Exception {
    scenario(false, false, false, "product-resume-" + mode);
  }

  @ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(
      strings = {
        "ok",
        "clock",
        "clock-no-counters",
        "reservation",
        "missing",
        "validated",
        "session",
        "witness",
        "accounting",
        "usage-malformed-clock",
        "usage-before-adoption-clock",
        "usage-subtotal-clock",
        "usage-rewritten-reservation",
        "usage-confirmed-clock",
        "stop",
        "revoked",
        "expiry",
        "cancel-approval",
        "disconnect"
      })
  void copilotContinueRetentionFailure(String mode) throws Exception {
    scenario(false, false, false, "product-resume-retention-" + mode);
  }

  @ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(strings = {"ok", "disconnect", "mismatch", "stop"})
  void copilotParent(String mode) throws Exception {
    scenario(false, false, false, "product-parent-" + mode);
  }

  private String proposalMode;

  @ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(
      strings = {
        "ok",
        "invalid",
        "disconnect",
        "revoke",
        "interrupted",
        "reject",
        "no-approval",
        "stop",
        "origin-race",
        "lost-managed",
        "changed-managed",
        "evaluator-race",
        "launch-loss"
      })
  void copilotImplementation(String mode) throws Exception {
    proposalMode = "product-implementation-" + mode;
    reviewFixture =
        new dev.mikoto2000.rei.fixedreview.ReviewFixture(
            mode.equals("interrupted") ? "proposal-audit-interrupted" : "proposal-audit-merge",
            mode);
    scenario(false, false, false, null, null, false);
  }

  private void scenario(boolean disconnect, boolean grouped, boolean stopped, String appMode)
      throws Exception {
    scenario(disconnect, grouped, stopped, appMode, null);
  }

  private void scenario(
      boolean disconnect, boolean grouped, boolean stopped, String appMode, Window window)
      throws Exception {
    scenario(disconnect, grouped, stopped, appMode, window, false);
  }

  private dev.mikoto2000.rei.dot.DotPerformanceFixture dotPerformance;

  public void performance(Path app, dev.mikoto2000.rei.dot.DotPerformanceFixture load)
      throws Exception {
    root = app;
    dotPerformance = load;
    dotMode = "ok";
    multi = true;
    scenario(false, false, false, null, null, true);
  }

  private String dotMode;

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(
      strings = {"ok", "wrong", "policy", "sent", "disconnect", "restored", "submittedLoss"})
  void dotFixedReview(String mode) throws Exception {
    dotMode = mode;
    multi = true;
    scenario(false, false, false, null, null, true);
  }

  private String scheduleMode;
  private dev.mikoto2000.rei.temporal.SchedulePerformance schedulePerformance;

  void measurePlanScheduler() throws Exception {
    schedulePerformance =
        new dev.mikoto2000.rei.temporal.SchedulePerformance(
            System.getProperty("rei.perf701.route"));
    root = schedulePerformance.fixtureRoot();
    scheduleMode = "performance";
    multi = true;
    scenario(false, false, false, null, null, true);
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(
      strings = {
        "ok",
        "policy",
        "wrong",
        "disconnect",
        "stop",
        "lifetime",
        "revoke",
        "priorSeal",
        "priorParentUsage",
        "priorStop"
      })
  void scheduledPlanPinsApprovedContentAndGrant(String mode) throws Exception {
    scheduleMode = mode;
    multi = true;
    scenario(false, false, false, null, null, true);
  }

  private String dagMode;

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(
      strings = {
        "last",
        "policy",
        "parent-only",
        "disconnect",
        "lifetime",
        "activation",
        "mixed",
        "mixed-order",
        "mixed-lost",
        "stop"
      })
  void dagUsesOneManagedGrantAndNoExtraExposure(String mode) throws Exception {
    dagMode = mode;
    multi = true;
    scenario(false, false, false, null, null, true);
  }

  private String goalMode;

  @org.junit.jupiter.api.Test
  void goalAndDotShareTheLastSlot() throws Exception {
    goalNeedsExplicitSubjectAndOneDebit("dot");
  }

  @org.junit.jupiter.api.Test
  void goalAndTimerShareTheLastSlot() throws Exception {
    goalNeedsExplicitSubjectAndOneDebit("timer");
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(
      strings = {
        "ok",
        "parent-only",
        "policy",
        "disconnect",
        "stop",
        "last",
        "PREPARED",
        "ACTIVE",
        "POSSIBLE",
        "TERMINAL",
        "COMPLETE",
        "SAVED"
      })
  void goalNeedsExplicitSubjectAndOneDebit(String mode) throws Exception {
    goalMode = mode;
    multi = true;
    scenario(false, false, false, null, null, true);
  }

  @org.junit.jupiter.api.Test
  void unmetGoalCanVerifyLaterWithoutAnotherDebit() throws Exception {
    goalNeedsExplicitSubjectAndOneDebit("unmet");
  }

  @org.junit.jupiter.api.Test
  void goalReservesOneOrdinalPerGroupAndRepair() throws Exception {
    goalNeedsExplicitSubjectAndOneDebit("groups");
  }

  private boolean multi;
  private boolean renewPurpose;

  @org.junit.jupiter.api.Test
  void changingProfileAndRecreatingGrantRetainsConsumption() throws Exception {
    renewPurpose = true;
    multi = true;
    scenario(false, false, false, null, null, true);
  }

  @org.junit.jupiter.api.Test
  void twoReviewedPurposesShareManualAndParentCapacity() throws Exception {
    multi = true;
    scenario(false, false, false, null, null, true);
  }

  private static tools.jackson.databind.JsonNode json(
      CommandLine shell, StringWriter output, int expected, String... parts) throws Exception {
    var args = new java.util.ArrayList<>(List.of(parts));
    args.add("--format");
    args.add("json");
    output.getBuffer().setLength(0);
    int code = shell.execute(args.toArray(String[]::new));
    assertThat(code).as(output.toString()).isEqualTo(expected);
    return JSON.readTree(output.toString()).path("data");
  }

  private static void authorizePurpose(
      CommandLine shell, StringWriter output, ApprovalCommand approval, String name)
      throws Exception {
    var compare = json(shell, output, 0, "grant", "compare", name);
    String config = compare.path("config").asString();
    var review =
        json(
            shell,
            output,
            0,
            "grant",
            "review",
            name,
            "--expect",
            config,
            "--serial",
            compare.path("serial").asString(),
            "--kind",
            "independent",
            "--reason",
            "checked-ticket-" + name);
    String receipt = review.path("receipt").asString();
    json(shell, output, 3, "grant", "apply", name);
    json(shell, output, 6, "grant", "apply", name, "--expect", config, "--review", "forged");
    String[] apply = {"grant", "apply", name, "--expect", config, "--review", receipt};
    var pending = json(shell, output, 0, apply);
    assertThat(pending.path("state").asString()).isEqualTo("APPROVAL_REQUIRED");
    assertThat(new CommandLine(approval).execute("approve", pending.path("approval").asString()))
        .isZero();
    assertThat(json(shell, output, 0, apply).path("state").asString()).isEqualTo("ACTIVE");
    assertThat(json(shell, output, 0, apply).path("approval").asString())
        .isEqualTo(pending.path("approval").asString());
  }

  private static void appendSchedulerGrantHistory(CommandLine shell, StringWriter output, int rows)
      throws Exception {
    var comparison = json(shell, output, 0, "grant", "compare", "docs-review");
    var config = comparison.path("config").asString();
    var ceiling = comparison.path("ceiling").asString();
    long serial = comparison.path("serial").asLong();
    for (int i = 0; i < rows; i++) {
      var changed =
          json(
              shell,
              output,
              0,
              "grant",
              "limit",
              "docs-review",
              "--expect",
              config,
              "--serial",
              Long.toString(serial),
              "--limit",
              ceiling,
              "--reason",
              "synthetic Scheduler history");
      assertThat(changed.path("serial").asLong()).isEqualTo(++serial);
    }
  }

  private boolean useParentModel;
  private boolean cancelAfterSend;
  private String lostAt;

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(
      strings = {"PREPARED", "ACTIVE", "POSSIBLE", "TERMINAL", "COMPLETE", "SAVED"})
  void expiredParentRetainsExactlyTheCommittedPrefix(String point) throws Exception {
    lostAt = point;
    scenario(false, false, false, null, null, true);
  }

  private static String persistedStage(StorageDatabase database) {
    return database.read(c -> {
      try (var s = c.createStatement();
          var r =
              s.executeQuery(
                  """
                  SELECT CASE WHEN a.version=1 THEN 'SAVED' WHEN t.state='COMPLETE' THEN t.state
                  ELSE coalesce(o.state,t.state) END
                  FROM delegation_parent_admissions a JOIN delegation_attempts t ON a.attempt=t.id
                  LEFT JOIN delegation_operations o ON o.attempt_id=t.id
                  """)) {
        return r.next() ? r.getString(1) : "NONE";
      }
    });
  }

  private void recoverStopped(Path root, StorageDatabase db) throws Exception {
    var data = new DriverManagerDataSource("jdbc:sqlite:" + root.resolve("parent.db"));
    var repo =
        new dev.mikoto2000.rei.checkpoint.PersistentCheckpointRepository(
            data, new dev.mikoto2000.rei.checkpoint.CheckpointProperties());
    try (var boot =
        new dev.mikoto2000.rei.storage.ParentBoot(
            db, repo.parentOrigin(), root.resolve("independent"))) {
      assertThat(boot.installed()).isTrue();
      int issued = java.util.Set.of("PREPARED", "ACTIVE").contains(lostAt) ? 0 : 1;
      db.read(c -> {
        try (var s = c.createStatement();
            var r =
                s.executeQuery(
                    """
                    SELECT r.state,t.state,a.version,o.state,o.validated_ref,o.observed_tokens,d.activation=a.root
                    FROM delegation_parent_roots r JOIN delegation_parent_admissions a USING(root)
                    JOIN delegation_attempts t ON t.id=a.attempt LEFT JOIN delegation_operations o ON o.attempt_id=t.id
                    LEFT JOIN delegation_grant_debits d ON d.attempt_id=t.id
                    """)) {
          assertThat(r.next()).isTrue();
          assertThat(r.getString(1)).isEqualTo("CLOSED");
          assertThat(r.getInt(3)).isEqualTo("SAVED".equals(lostAt) ? 1 : 0);
          assertThat(r.getInt(7)).isEqualTo(issued);
          if (issued == 0) {
            assertThat(r.getString(4)).isNull();
          } else if ("POSSIBLE".equals(lostAt)) {
            assertThat(r.getString(2)).isEqualTo("UNKNOWN");
            assertThat(r.getString(4)).isEqualTo("POSSIBLE");
            assertThat(r.getObject(6)).isNull();
          } else {
            assertThat(r.getString(4)).isEqualTo("TERMINAL");
            assertThat(r.getLong(6)).isPositive();
            assertThat(r.getString(5) != null).isEqualTo(!"TERMINAL".equals(lostAt));
          }
          assertThat(r.next()).isFalse();
          return null;
        }
      });
      assertThat(
              org.springframework.jdbc.core.simple.JdbcClient.create(data)
                  .sql("SELECT count(*) FROM checkpoint_parent_commands WHERE state='ACK'")
                  .query(Integer.class)
                  .single())
          .isZero();
    }
  }

  @org.junit.jupiter.api.Test
  void parentModelCommitsOrderedCommandsBeforePlanTransport() throws Exception {
    useParentModel = true;
    scenario(false, false, false, null, null, true);
  }

  @org.junit.jupiter.api.Test
  void parentStopAfterHandoffKeepsDebitAndDoesNotDispatchSibling() throws Exception {
    cancelAfterSend = true;
    scenario(false, false, false, null, null, true);
  }

  @org.junit.jupiter.api.Test
  void durableParentUsesOriginalOrdinalsAndSingleGrant() throws Exception {
    scenario(false, false, false, null, null, true);
  }

  private dev.mikoto2000.rei.fixedreview.ReviewFixture reviewFixture;

  @ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(
      strings = {
        "root-gap",
        "stop-gap",
        "restore-backup",
        "tutorial-reordered",
        "approval-withdrawn",
        "disabled",
        "different-database",
        "claim",
        "wrong-input",
        "wrong-batch",
        "wrong-route",
        "approval-aged",
        "adopt-stop",
        "missing-result",
        "concurrent",
        "large",
        "document",
        "repository",
        "tutorial",
        "rerun",
        "evaluation",
        "proposal",
        "bad-fix",
        "invalid-reference",
        "disconnect",
        "stop",
        "late-stop",
        "race",
        "lost-projection",
        "lost-proof",
        "rewind-c",
        "rewind-s",
        "receipt",
        "revoked",
        "expiry",
        "epoch",
        "authority",
        "reopen",
        "unselected",
        "wrong-owner",
        "abort-save",
        "old-audit",
        "stopped-audit",
        "audit-digest",
        "audit-target",
        "proposal-audit",
        "audit-reopen",
        "audit-s",
        "audit-c",
        "audit-boot-gap",
        "repo-evidence",
        "multi-evidence",
        "lifecycle",
        "legacy-record",
        "repo-rerun",
        "old-stop",
        "past-permit",
        "audit-stop-child",
        "proposal-audit-stop",
        "writer-guard",
        "blank-repo",
        "rewind-successor"
      })
  void fixedReview(String mode) throws Exception {
    reviewFixture = new dev.mikoto2000.rei.fixedreview.ReviewFixture(mode);
    scenario(false, false, false, null, null, false);
  }

  @org.junit.jupiter.api.Test
  void acceptedReviewProceedsToIndependentImplementationAndMerge() throws Exception {
    fixedReview("proposal-audit-merge");
  }

  @org.junit.jupiter.api.Test
  void stoppingReviewFencesItsApprovedImplementation() throws Exception {
    fixedReview("proposal-audit-interrupted");
  }

  private void scenario(
      boolean disconnect,
      boolean grouped,
      boolean stopped,
      String appMode,
      Window window,
      boolean durable)
      throws Exception {
    var onReceipt = new java.util.concurrent.atomic.AtomicReference<Runnable>(() -> {});
    var wire = new CopyOnWriteArrayList<String>();
    var perfBody = new java.util.concurrent.atomic.AtomicReference<byte[]>();
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/v1/models",
        exchange -> {
          byte[] bytes =
              "{\"models\":[{\"slug\":\"allowed\",\"display_name\":\"Allowed\",\"visibility\":\"list\"}]}"
                  .getBytes(StandardCharsets.UTF_8);
          exchange.getResponseHeaders().add("Content-Type", "application/json");
          exchange.sendResponseHeaders(200, bytes.length);
          try (var stream = exchange.getResponseBody()) {
            stream.write(bytes);
          }
        });
    server.createContext(
        "/v1/responses",
        exchange -> {
          try (exchange) {
            var body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            wire.add(body);
            boolean timed = schedulePerformance != null && wire.size() > 2;
            if (timed) schedulePerformance.httpResponseStart();
            onReceipt.get().run();
            if (("disconnect".equals(dotMode)
                    || "disconnect".equals(scheduleMode)
                    || "disconnect".equals(goalMode)
                    || "disconnect".equals(dagMode)
                    || "mixed-lost".equals(dagMode))
                && wire.size() == 3) return;
            if (reviewFixture != null && reviewFixture.disconnect()) return;
            if (disconnect && (!grouped || wire.size() > 1)) return;
            var input =
                JSON.readTree(JSON.readTree(body).path("input").get(0).path("content").asString());
            var source = input.path("sources").get(0);

            var result = review(source);
            if (dotPerformance != null && wire.size() == 3) {
              dotPerformance.fakePlanWait();
              result = new java.util.LinkedHashMap<>(result);
              result.put("conclusion", dotPerformance.fakeText("checked"));
            }
            if (reviewFixture != null) result = reviewFixture.response(input, result);
            byte[] bytes =
                ManagedPlanClientFixture.stream(
                        (grouped && !disconnect && wire.size() == 1)
                                || ("groups".equals(goalMode) && wire.size() == 3)
                            ? "{}"
                            : JSON.writeValueAsString(result))
                    .getBytes(StandardCharsets.UTF_8);
            if ("mixed-order".equals(dagMode) && wire.size() == 3)
              bytes =
                  new String(bytes, StandardCharsets.UTF_8)
                      .replace(",\"usage\":{\"total_tokens\":34}", "")
                      .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            if (schedulePerformance != null) perfBody.set(bytes);
            if (timed) schedulePerformance.httpResponseEnd();
          }
        });
    if (schedulePerformance != null
        && "ordinary-http".equals(System.getProperty("rei.perf701.route"))) {
      server.createContext(
          "/perf701-control",
          exchange -> {
            try (exchange) {
              byte[] bytes = java.util.Objects.requireNonNull(perfBody.get());
              schedulePerformance.httpResponseStart();
              exchange.sendResponseHeaders(200, bytes.length);
              exchange.getResponseBody().write(bytes);
              schedulePerformance.httpResponseEnd();
            }
          });
    }
    server.start();
    try (var gate = new StorageMigrationCoordinator(root.resolve("data"))) {
      gate.prepare();
      var db = new StorageDatabase(root.resolve("data"));
      var retentionMode =
          appMode != null && appMode.startsWith("product-resume-retention-")
              ? appMode.substring("product-resume-retention-".length())
              : null;
      var retentionFault =
          retentionMode == null
              ? null
              : new dev.mikoto2000.rei.delegationplan.RetentionFaultFixture(retentionMode);
      var ledger =
          retentionFault == null ? new SqliteDelegationLedger(db) : retentionFault.ledger(db, root);
      var clock = new AdjustableClock(Instant.ofEpochMilli(System.currentTimeMillis()));
      var ownership = new SqlitePlanDispatchOwnership(db);
      var client =
          ManagedPlanClientFixture.loopback(
              root.resolve("credentials"), clock, ownership, server.getAddress().getPort());
      var account = client.delegationBinding("default");
      var configDir = Files.createDirectory(root.resolve("config"));
      Files.writeString(
          configDir.resolve("plan.yaml"),
          grouped
              ? YAML.replace(
                  "system-prompt: Review sources",
                  "system-prompt: Review sources, limits: {max-repairs: 1}")
              : appMode == null
                  ? reviewFixture == null
                      ? YAML
                      : YAML.replace(
                              "roles: [{id: inspect",
                              "roles: [{id: audit, name: Audit, system-prompt: Audit sources}, {id: inspect")
                          .replace(
                              "agents: [{id: inspect",
                              "agents: [{id: audit, role: audit, policy: docs, backend: {default: personal}}, {id: inspect")
                  : YAML.replace(
                      "type: plan-http",
                      "type: codex-app-server\n    settings: {environment-ref: fixture}"));
      boolean cliMode = appMode != null && appMode.startsWith("cli-");
      boolean claudeMode = appMode != null && appMode.startsWith("claude-");
      if (claudeMode) {
        var yaml = configDir.resolve("plan.yaml");
        Files.writeString(
            yaml,
            Files.readString(yaml)
                .replace("codex-app-server", "claude-code")
                .replace("plan-registration", "credential-ref"));
      }
      if (cliMode) {
        var yaml = configDir.resolve("plan.yaml");
        Files.writeString(yaml, Files.readString(yaml).replace("codex-app-server", "codex-cli"));
      }
      boolean copilotMode = appMode != null && appMode.startsWith("product-");
      if (copilotMode) {
        var yaml = configDir.resolve("plan.yaml");
        Files.writeString(
            yaml,
            Files.readString(yaml)
                .replace("codex-app-server", "copilot")
                .replace("plan-registration", "credential-ref")
                .replace("id: allowed", "id: fixture-model"));
      }
      if (window != null && window.role() > 0) {
        var yaml = configDir.resolve("plan.yaml");
        Files.writeString(
            yaml,
            Files.readString(yaml)
                .replace(
                    "system-prompt: Review sources",
                    "system-prompt: Review sources, limits: {timeout: " + window.role() + "s}")
                .replace(
                    "approval: {external: per-run}",
                    "limits: {timeout: "
                        + window.policy()
                        + "s}\n    approval: {external: per-run}"));
      }
      if (proposalMode != null) {
        var yaml = configDir.resolve("plan.yaml");
        Files.writeString(
            yaml,
            Files.readString(yaml)
                .replace(
                    "profiles:\n",
                    "profiles:\n  - {id: maker, type: copilot, settings: {environment-ref: fixture}, auth: {method: credential-ref, ref: default}, billing-route: fixture-plan, model: {mode: explicit, id: fixture-model}}\n")
                .replace(
                    "agents: [{id: audit",
                    "agents: [{id: maker, role: inspect, policy: docs, backend: {default: maker}}, {id: audit"));
      }
      var policy = new SubAgentToolPolicy(Set.of("readMultiFile"));
      boolean mixed = dagMode != null && dagMode.startsWith("mixed");
      var local = mixed ? DagFixture.local(root, policy, clock) : null;
      var config =
          new DelegationConfiguration(
              new DelegationConfigLoader(
                  configDir,
                  policy,
                  name -> mixed && "loopback".equals(name),
                  copilotMode && appMode.startsWith("product-parent-")));
      var backends =
          new BackendRegistry(
              java.util.stream.Stream.<AgentBackend<?>>of(
                      local,
                      new PlanHttpDelegationBackend(),
                      new dev.mikoto2000.rei.delegationplan.CodexAppServerBackend(),
                      new dev.mikoto2000.rei.delegationplan.CodexCliBackend(),
                      new dev.mikoto2000.rei.delegationplan.ClaudeCodeBackend(),
                      new dev.mikoto2000.rei.delegationplan.CopilotBackend())
                  .filter(java.util.Objects::nonNull)
                  .toList());
      var service =
          new DelegationService(
              backends,
              (p, m) -> {
                if (local != null) return local.resolve(p, m);
                throw new AssertionError();
              },
              policy);
      var administration =
          new DelegationAdministration(
              config,
              service,
              backends,
              (c, m) -> {
                if (local != null) return local.connection(c, m);
                throw new AssertionError();
              },
              clock,
              client);
      var waitRace = "host-timeout".equals(appMode) ? new BlockedTurn() : null;
      if (waitRace != null) administration = waitRace.delayHost(administration, clock);
      var approvalData = new DriverManagerDataSource("jdbc:sqlite:" + root.resolve("approvals.db"));
      var approvals =
          ("cli-revoke-before-input".equals(appMode) || "claude-before".equals(appMode))
              ? CodexCliFixture.revokeBeforeInput(approvalData, clock, root)
              : new ToolApprovalRepository(approvalData, clock);
      var permissions =
          new ToolPermissionGuard(
              new ToolPermissionPolicy(
                  new ToolPermissionProperties(
                      true, Set.of(ActionCapability.READ), Set.of(), Map.of())),
              new AgentEventFactory(clock),
              event -> {});
      var expireAtOrigin = new java.util.concurrent.atomic.AtomicBoolean();
      if ("product-resume-origin-window".equals(appMode)) {
        permissions = org.mockito.Mockito.spy(permissions);
        org.mockito.Mockito.doAnswer(
                call -> {
                  var result = call.callRealMethod();
                  if (expireAtOrigin.getAndSet(false)) clock.advance(Duration.ofMinutes(5));
                  return result;
                })
            .when(permissions)
            .recheckPlan(
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.any());
      }
      var beforeOpen = new java.util.concurrent.atomic.AtomicReference<Runnable>(() -> {});
      var project = Files.createDirectory(root.resolve("project"));
      Files.createDirectory(project.resolve("docs"));
      var source =
          Files.writeString(
              project.resolve("docs/a.md"), grouped ? "original" + "a ".repeat(17000) : "original");
      if ("source-human".equals(appMode))
        Files.writeString(source, "original sk-fixtureexample123456789");
      if ("source-oversize".equals(appMode))
        Files.writeString(source, "original " + "a ".repeat(33000));
      boolean pressure =
          cliMode && appMode.startsWith("cli-pressure-")
              || claudeMode && appMode.startsWith("claude-pressure-");
      if (pressure) Files.writeString(source, "original " + "a ".repeat(72000));
      if (grouped) Files.writeString(project.resolve("docs/b.md"), "original" + "b ".repeat(17000));
      var projects =
          new ProjectService(project, new ProjectRegistry(root.resolve("projects.yaml")));
      try (var selected = projects.newClient().open()) {
        projects.selectSession("test-shell");
        var command = new SubAgentCommand();
        command.configureExecution(null, projects);
        command.configureDelegation(administration);
        command.configureAttempts(new PlanAttemptAdministration(ledger, clock));
        var copilotBackend =
            proposalMode != null
                ? dev.mikoto2000.rei.copilot.CopilotFixture.provider(root, clock, proposalMode)
                : copilotMode
                    ? dev.mikoto2000.rei.copilot.CopilotFixture.provider(
                        root, clock, appMode, () -> beforeOpen.get().run())
                    : null;
        var fixedPlans =
            dev.mikoto2000.rei.delegationplan.RetentionFaultFixture.execution(
                retentionFault,
                administration,
                copilotMode || claudeMode ? null : client,
                java.util.Optional.ofNullable(copilotBackend),
                ledger,
                new StorageObjectRegistry(root.resolve("data")),
                approvals,
                permissions,
                clock,
                new dev.mikoto2000.rei.subagent.SubAgentProperties(),
                new dev.mikoto2000.rei.chatgpt.PlanProperties(
                    !copilotMode && !claudeMode,
                    root.resolve("credentials"),
                    (multi || reviewFixture != null)
                        ? Set.of("inspect", "audit")
                        : Set.of("inspect")),
                new VerifiedPlanRoutes(
                    List.of(
                        new VerifiedPlanRoutes.Route(
                            "default",
                            account.registration(),
                            account.billingScope(),
                            "fixture-plan",
                            "a".repeat(64)))),
                new dev.mikoto2000.rei.chatgpt.PlanExecutionProperties(
                    true,
                    4,
                    1,
                    1,
                    null,
                    null,
                    window == null || window.admin() == 0
                        ? null
                        : Duration.ofSeconds(window.admin()),
                    true),
                new dev.mikoto2000.rei.chatgpt.PlanDelegationProperties(
                    true, Set.of("default"), Set.of(copilotMode ? "fixture-model" : "allowed")));
        if (appMode != null
            && (appMode.startsWith("source-") || appMode.startsWith("product-source-")))
          sourceHost =
              new dev.mikoto2000.rei.delegationplan.SourceFixture(
                  root,
                  db,
                  clock,
                  copilotMode
                      ? appMode
                          .replace("product-source-", "source-")
                          .replace("source-invalid", "source-bad-args")
                      : appMode);
        if (cliMode || claudeMode) {
          var sourceMeta = JSON.createObjectNode();
          sourceMeta.put("path", "docs/a.md");
          sourceMeta.put("referenceId", "source-1");
          sourceMeta.put(
              "sha256",
              java.util.HexFormat.of()
                  .formatHex(
                      java.security.MessageDigest.getInstance("SHA-256")
                          .digest(Files.readAllBytes(source))));
          if (claudeMode)
            ClaudeCodeFixture.install(
                fixedPlans, root, appMode, JSON.writeValueAsString(review(sourceMeta)));
          else
            CodexCliFixture.install(
                fixedPlans, root, appMode, account, JSON.writeValueAsString(review(sourceMeta)));
        } else if (copilotMode) {
          administration.configureCopilotCatalog(copilotBackend);
          if (sourceHost != null) sourceHost.install(fixedPlans, null);
        } else if (appMode != null) {
          var launcher =
              dev.mikoto2000.rei.chatgpt.AppServerTurnFixture.launcher(
                  appMode,
                  body -> {
                    wire.add(body);
                    var text =
                        JSON.readTree(body)
                            .path("params")
                            .path("input")
                            .get(0)
                            .path("text")
                            .asString();
                    var input =
                        JSON.readTree(JSON.readTree(text).get(0).path("content").asString());
                    return JSON.writeValueAsString(review(input.path("sources").get(0)));
                  },
                  () -> onReceipt.get().run());
          fixedPlans.configureAppServer(
              new dev.mikoto2000.rei.delegationplan.VerifiedAppServerEnvironments(
                  List.of(
                      new dev.mikoto2000.rei.delegationplan.VerifiedAppServerEnvironments
                          .Environment(
                          "fixture",
                          "fixture-install",
                          launcher.authority(),
                          launcher.platform(),
                          launcher.version(),
                          "default",
                          account.registration(),
                          account.billingScope(),
                          "fixture-plan",
                          "allowed",
                          "b".repeat(64)))),
              java.util.Optional.of(launcher));
          if (sourceHost != null) sourceHost.install(fixedPlans, launcher);
          if (appMode.startsWith("source-p-")) onReceipt.set(sourceHost::loseInitialProof);
        }
        if (proposalMode != null) administration.configureCopilotCatalog(copilotBackend);
        command.configureFixedPlans(fixedPlans);
        var output = new StringWriter();
        var shell = new CommandLine(command).setOut(new PrintWriter(output, true));
        if (wizardMode != null) {
          command.setShellOutput(new PrintWriter(output, true));
          wizard(
              command,
              shell,
              output,
              wire,
              source,
              projects,
              approvals,
              clock,
              administration,
              configDir);
          return;
        }
        if ("limited-tool".equals(appMode)) {
          Path selectedFile = configDir.resolve("plan.yaml");
          Files.writeString(
              selectedFile,
              Files.readString(selectedFile)
                  .replace(
                      "system-prompt: Review sources",
                      "system-prompt: Review sources, tools: [readMultiFile]"));
          assertThat(shell.execute("config", "validate", "--format", "json")).isEqualTo(2);
          assertThat(output.toString()).contains("APP_SERVER_TOOLS_UNSUPPORTED");
          assertThat(wire).isEmpty();
          return;
        }
        assertThat(shell.execute("config", "reload")).isZero();
        if (appMode == null) {
          assertThat(
                  shell.execute(
                      "backend",
                      "models",
                      "--type",
                      "plan-http",
                      "--account",
                      "default",
                      "--refresh"))
              .isZero();
        } else if (claudeMode) {
          assertThat(
                  shell.execute("backend", "models", "personal", "--offline", "--format", "json"))
              .isEqualTo(4);
          assertThat(output.toString()).contains("CONFIGURED_MODEL", "allowed");
          assertThat(shell.execute("backend", "models", "personal", "--refresh")).isNotZero();
          if (appMode.equals("claude-billing-alias")) {
            Path yaml = configDir.resolve("plan.yaml");
            Files.writeString(
                yaml,
                Files.readString(yaml)
                    .replace("billing-route: fixture-plan", "billing-route: changed"));
            assertThat(shell.execute("config", "reload")).isZero();
          }
          if (appMode.equals("claude-legacy-owner")) {
            db.transaction(c -> {
              try (var q = c.createStatement()) {
                q.executeUpdate(
                    "UPDATE delegation_rollout_origin SET pristine=0 WHERE singleton=1");
              }
              return null;
            });
          }
          if (Set.of("claude-unverified", "claude-legacy-owner", "claude-billing-alias")
              .contains(appMode)) {
            assertThat(shell.execute("backend", "route", "activate", "personal")).isNotZero();
            assertThat(root.resolve("issued")).doesNotExist();
            return;
          }
        } else if (cliMode) {
          assertThat(
                  shell.execute("backend", "models", "personal", "--offline", "--format", "json"))
              .as(output.toString())
              .isEqualTo(4);
          assertThat(output.toString()).contains("CONFIGURED_MODEL", "allowed");
          assertThat(
                  shell.execute("backend", "models", "personal", "--refresh", "--format", "json"))
              .isZero();
          assertThat(output.toString()).contains("PLAN_PROVIDER_");
          if (Set.of("cli-unverified", "cli-denied-model", "cli-wrong-payer").contains(appMode)) {
            if (!appMode.equals("cli-unverified")) {
              var yaml = configDir.resolve("plan.yaml");
              var value = Files.readString(yaml);
              Files.writeString(
                  yaml,
                  appMode.equals("cli-denied-model")
                      ? value.replace("id: allowed", "id: other")
                      : value.replace("billing-route: fixture-plan", "billing-route: alias"));
              assertThat(shell.execute("config", "reload")).isZero();
            }
            assertThat(shell.execute("backend", "route", "activate", "personal")).isNotZero();
            assertThat(root.resolve("issued")).doesNotExist();
            return;
          }
        } else if (copilotMode) {
          assertThat(
                  shell.execute(
                      "backend",
                      "models",
                      "--type",
                      "copilot",
                      "--environment",
                      "fixture",
                      "--account",
                      "default",
                      "--refresh",
                      "--format",
                      "json"))
              .as(output.toString())
              .isZero();
          assertThat(output.toString()).contains("COPILOT_SDK", "fixture-model");
          assertThat(
                  shell.execute("backend", "models", "personal", "--offline", "--format", "json"))
              .isZero();
          assertThat(output.toString()).contains("CACHE");
        } else {
          output.getBuffer().setLength(0);
          assertThat(
                  shell.execute("backend", "models", "personal", "--refresh", "--format", "json"))
              .isZero();
          assertThat(output.toString()).contains("PLAN_PROVIDER_", "allowed");
          output.getBuffer().setLength(0);
          assertThat(
                  shell.execute(
                      "backend",
                      "models",
                      "--type",
                      "codex-app-server",
                      "--environment",
                      "fixture",
                      "--account",
                      "default",
                      "--offline",
                      "--format",
                      "json"))
              .isZero();
          assertThat(output.toString()).contains("PLAN_PROVIDER_", "allowed");
        }
        if ("product-denied-model".equals(appMode) || "product-unbound-route".equals(appMode)) {
          var file = configDir.resolve("plan.yaml");
          String yaml = Files.readString(file);
          Files.writeString(
              file,
              appMode.endsWith("model")
                  ? yaml.replace("id: fixture-model", "id: missing-model")
                  : yaml.replace("billing-route: fixture-plan", "billing-route: different-payer"));
          assertThat(shell.execute("config", "reload")).isZero();
          assertThat(shell.execute("backend", "route", "activate", "personal")).isNotZero();
          assertThat(shell.execute("plan", "inspect", "--task", "review", "--source", "docs/a.md"))
              .isNotZero();
          assertThat(wire).isEmpty();
          return;
        }
        String[] plan = {
          "plan",
          "inspect",
          "--task",
          "review",
          "--source",
          "docs/a.md",
          "--expected-result",
          "{\"checked\":true}",
          "--format",
          "json"
        };
        if (grouped)
          plan =
              new String[] {
                "plan",
                "inspect",
                "--task",
                "review",
                "--source",
                "docs/a.md",
                "--source",
                "docs/b.md",
                "--format",
                "json"
              };
        assertThat(shell.execute(plan)).isEqualTo(4);
        assertThat(shell.execute("backend", "route", "activate", "personal"))
            .as(output.toString())
            .isZero();
        output.getBuffer().setLength(0);
        if (copilotMode && appMode.startsWith("product-parent-")) {
          var projectId = projects.currentContext().id();
          var approval = new ApprovalCommand(approvals, projects);
          approval.setShellOutput(new PrintWriter(new StringWriter()));
          String standing =
              Files.readString(configDir.resolve("plan.yaml"))
                  .replace("external: per-run", "external: standing")
                  .replace(
                      "agents: [{id: inspect",
                      """
                          standing-grants:
                            - id: docs-review
                              scope:
                                subjects: [parent-run]
                                projects: [%s]
                                roles: [inspect]
                                agents: [inspect]
                                profiles: [personal]
                                auth-refs: [default]
                                model-modes: [explicit]
                                billing-routes: [fixture-plan]
                                purposes: [review]
                              paths: [docs/**]
                              operations: [dispatch, snapshot-send]
                              expires-at: "%s"
                              limits: {per-activation-attempts: 1, lifetime-attempts: 2}
                      agents: [{id: inspect\
                      """
                          .formatted(projectId, clock.instant().plusSeconds(600)));
          Files.writeString(
              configDir.resolve("plan.yaml"),
              standing.replace(
                  "role: inspect, policy: docs", "role: inspect, auto-select: true, policy: docs"));
          assertThat(shell.execute("config", "reload")).as(output.toString()).isZero();

          org.assertj.core.api.Assertions.assertThatThrownBy(
                  () -> new DelegationConfigLoader(configDir, policy, ignored -> false).load())
              .isInstanceOf(DelegationConfigLoader.Diagnostic.class);
          var grants = json(shell, output, 0, "grant", "apply", "docs-review");
          assertThat(
                  new CommandLine(approval).execute("approve", grants.path("approval").asString()))
              .isZero();
          json(shell, output, 0, "grant", "apply", "docs-review");
          assertThat(shell.execute(plan)).isNotZero();
          var parent =
              new dev.mikoto2000.rei.core.chat.AgentRunContext(
                  "parent", "test-shell", project, projectId);
          var run =
              new dev.mikoto2000.rei.core.stagnation.RunExecutionContext(
                  "parent",
                  new dev.mikoto2000.rei.llm.OutputLimitRunBudget(0, 2),
                  new dev.mikoto2000.rei.core.stagnation.ProgressEvaluator(project),
                  new AgentEventFactory(clock),
                  event -> {});
          run.setRunContext(parent);
          try (var mounted = dev.mikoto2000.rei.core.chat.AgentRunScope.open(parent)) {
            ParentFixture.copilot(root, db, fixedPlans, run, appMode);
          }
          return;
        }
        if (reviewFixture != null) {
          if (proposalMode != null) {
            assertThat(
                    shell.execute(
                        "backend",
                        "models",
                        "--type",
                        "copilot",
                        "--environment",
                        "fixture",
                        "--account",
                        "default",
                        "--refresh"))
                .as(output.toString())
                .isZero();
            assertThat(shell.execute("backend", "route", "activate", "maker"))
                .as(output.toString())
                .isZero();
          }
          reviewFixture.exercise(
              root,
              db,
              fixedPlans,
              clock,
              dev.mikoto2000.rei.subagent.SubAgentRunner.shellDelegationOwner(
                  "review-command", "test-shell", project, projects.currentContext().id()),
              approvalData,
              new ApprovalCommand(approvals, projects),
              wire,
              onReceipt,
              shell);
          return;
        }
        if ("source-no-wait".equals(appMode) || "source-strict".equals(appMode)) {
          assertThat(shell.execute(plan)).as(output.toString()).isEqualTo(4);
          assertThat(wire).isEmpty();
          return;
        }
        if ("source-limit".equals(appMode) || "source-no-request".equals(appMode)) {
          assertThat(shell.execute(plan)).as(output.toString()).isEqualTo(3);
          assertThat(wire).isEmpty();
          return;
        }
        assertThat(shell.execute(plan)).as(output.toString()).isZero();
        var data = JSON.readTree(output.toString()).path("data");
        var id = data.path("plan").asString();
        output.getBuffer().setLength(0);
        assertThat(
                shell.execute(
                    "attempt", "disclosure", id, "--source", "source-1", "--format", "json"))
            .isZero();
        assertThat(JSON.readTree(output.toString()).path("data").path("content").asString())
            .startsWith("original");
        String[] run = {"run", "--plan", id, "--format", "json"};
        assertThat(shell.execute(run)).isEqualTo(3);
        assertThat(wire).isEmpty();
        if (cliMode || claudeMode) assertThat(root.resolve("issued")).doesNotExist();
        var approval = new ApprovalCommand(approvals, projects);
        approval.setShellOutput(new PrintWriter(new StringWriter()));
        assertThat(new CommandLine(approval).execute("approve", data.path("approval").asString()))
            .isZero();
        if ("source-pre-missing".equals(appMode)) {
          assertThat(shell.execute(run)).isEqualTo(3);
          assertThat(wire).isEmpty();
        }
        if (sourceHost != null && sourceHost.preapproved()) {
          output.getBuffer().setLength(0);
          assertThat(
                  shell.execute(
                      "attempt", "disclosure", id, "--source", "response", "--format", "json"))
              .as(output.toString())
              .isZero();
          var response = JSON.readTree(output.toString()).path("data");
          assertThat(response.path("content").asString()).contains("original");
          assertThat(
                  new CommandLine(approval)
                      .execute("approve", response.path("approval").asString()))
              .isZero();
        }
        var restoredRoot = root.resolve("restored");
        if (!grouped && disconnect) {
          Files.createDirectories(restoredRoot);
          backup(dbFile(root.resolve("data")), dbFile(restoredRoot));
          backup(root.resolve("approvals.db"), restoredRoot.resolve("approvals.db"));
        }
        var stoppingOwner =
            dev.mikoto2000.rei.subagent.SubAgentRunner.shellDelegationOwner(
                "stop", "test-shell", project, projects.currentContext().id());
        if (sourceHost != null) {
          var clientMode = appMode;
          sourceHost.stopWith(
              () ->
                  ledger.stop(
                      new SqliteDelegationLedger.Scope(
                          stoppingOwner.projectId(), "test-shell", "local-shell"),
                      id),
              () -> clock.advance(Duration.ofSeconds(30)),
              data.path("approval").asString());
          sourceHost.onHuman(() -> {
            try (var human = projects.newClient().open()) {
              projects.selectSession("test-shell");
              var view = fixedPlans.disclosure(stoppingOwner, id, "response");
              var selectedFrame = JSON.valueToTree(view);
              String more = selectedFrame.path("approval").asString();
              assertThat(selectedFrame.path("kind").asString()).isEqualTo("final-frame");
              assertThat(more).isNotEqualTo(data.path("approval").asString());
              var frame = selectedFrame.path("content").asString();
              assertThat(selectedFrame.path("sha256").asString())
                  .isEqualTo(
                      java.util.HexFormat.of()
                          .formatHex(
                              java.security.MessageDigest.getInstance("SHA-256")
                                  .digest(frame.getBytes(StandardCharsets.UTF_8))));
              assertThat(frame)
                  .contains("original")
                  .doesNotContain("replacement", "fixtureexample");
              if (clientMode.equals("source-human")) assertThat(frame).contains("[REDACTED]");
              if (clientMode.equals("source-parent-stop")) return "";
              if (clientMode.equals("source-wrong-viewer")) {
                var stranger =
                    dev.mikoto2000.rei.subagent.SubAgentRunner.shellDelegationOwner(
                        "stop", "another-session", project, projects.currentContext().id());
                org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> fixedPlans.disclosure(stranger, id, "response"))
                    .isInstanceOf(RuntimeException.class);
                return "";
              }
              if (clientMode.equals("source-while-waiting")) {
                var status =
                    JSON.valueToTree(
                        fixedPlans.budget(stoppingOwner, "usage", id, null, null, null, null));
                assertThat(status.path("host").path("reservedResponse").asInt()).isOne();
                assertThat(status.path("unconfirmedExternal").asInt()).isOne();
                assertThat(status.path("host").path("writes").asInt()).isZero();
                assertThat(status.path("host").path("phase").asString()).isEqualTo("WAITING");
              }
              if (clientMode.equals("source-late")) sourceHost.stopParent();
              var decision = new ApprovalCommand(approvals, projects);
              decision.setShellOutput(new PrintWriter(new StringWriter()));
              assertThat(
                      new CommandLine(decision)
                          .execute(clientMode.equals("source-refuse") ? "deny" : "approve", more))
                  .isZero();
              sourceHost.expiredPreview(() -> fixedPlans.disclosure(stoppingOwner, id, "response"));
              sourceHost.received(frame, more);
              return more;
            }
          });
        }
        if (window != null) {
          clock.advance(Duration.ofSeconds(window.planAge()));
          if (window.planAge() > 0)
            assertThat(
                    shell.execute("backend", "models", "personal", "--refresh", "--format", "json"))
                .isZero();
          onReceipt.set(() -> {
            var activeReport =
                new PlanAttemptAdministration(ledger, clock)
                    .apply(
                        stoppingOwner,
                        id,
                        dev.mikoto2000.rei.toolcontract.DelegationAttemptControl.Action.SHOW);
            assertThat(Instant.parse(activeReport.runtime().get("hostDeadline")))
                .isEqualTo(clock.instant().plusSeconds(window.effective()));
            clock.advance(Duration.ofSeconds(window.elapsed()));
          });
        }
        if ("denied".equals(appMode)
            || "product-cancel-approval".equals(appMode)
            || "product-resume-retention-cancel-approval".equals(appMode)) {
          var authoritative =
              new org.springframework.jdbc.core.JdbcTemplate(
                  new DriverManagerDataSource("jdbc:sqlite:" + root.resolve("approvals.db")));
          onReceipt.set(() ->
              assertThat(
                      authoritative.update(
                          "UPDATE tool_approvals SET status='DENIED' WHERE id=? AND status='DELEGATION_PREPARED'",
                          data.path("approval").asString()))
                  .isOne());
        }
        if (waitRace != null) onReceipt.set(waitRace::holdResponse);
        var concurrent = new java.util.concurrent.atomic.AtomicReference<Throwable>();
        if (stopped) {
          var second =
              fixedPlans.prepare(
                  stoppingOwner, "inspect", "review", null, List.of("docs/a.md"), null);
          assertThat(new CommandLine(approval).execute("approve", second.approval())).isZero();
          onReceipt.set(() -> {
            concurrent.set(
                org.assertj.core.api.Assertions.catchThrowable(
                    () -> fixedPlans.execute(stoppingOwner, second.plan())));
            var state =
                (Map<?, ?>) fixedPlans.safety(stoppingOwner, "disable", "account", "default", null);
            assertThat(
                    ledger
                        .inspect(
                            new SqliteDelegationLedger.Scope(
                                stoppingOwner.projectId(), "test-shell", "local-shell"),
                            id)
                        .orElseThrow()
                        .state())
                .isEqualTo(SqliteDelegationLedger.State.UNKNOWN);
            fixedPlans.safety(
                stoppingOwner, "enable", "account", "default", (String) state.get("revision"));
            new PlanAttemptAdministration(ledger, clock)
                .apply(
                    stoppingOwner,
                    id,
                    dev.mikoto2000.rei.toolcontract.DelegationAttemptControl.Action.STOP);
          });
        }
        if ("reactivate".equals(appMode)) {
          assertThat(shell.execute("backend", "route", "suspend", "personal")).isZero();
          assertThat(shell.execute("backend", "route", "activate", "personal")).isZero();
          var refused =
              org.assertj.core.api.Assertions.catchThrowable(
                  () -> fixedPlans.execute(stoppingOwner, id));
          assertThat(dev.mikoto2000.rei.toolcontract.DelegationProblem.find(refused).code())
              .isEqualTo(dev.mikoto2000.rei.toolcontract.DelegationProblem.Code.PROFILE_REVOKED);
          assertThat(wire).isEmpty();
          return;
        }
        if ("thread-save".equals(appMode)) {
          db.transaction(connection -> {
            try (var sql = connection.createStatement()) {
              sql.execute(
                  "CREATE TRIGGER fail_thread_receipt BEFORE UPDATE OF thread ON delegation_app_sessions BEGIN SELECT RAISE(ABORT,'injected receipt failure'); END");
            }
            return null;
          });
        }
        if ("cli-issue-fault".equals(appMode))
          db.transaction(c -> {
            try (var sql = c.createStatement()) {
              sql.execute(
                  "CREATE TRIGGER fail_cli BEFORE INSERT ON delegation_cli_processes BEGIN SELECT RAISE(ABORT,'issue fault'); END");
            }
            return null;
          });
        if ("cli-missing".equals(appMode))
          Files.delete(
              root.resolve("install")
                  .resolve(
                      System.getProperty("os.name").startsWith("Windows") ? "codex.exe" : "codex"));
        if ("cli-drift".equals(appMode) || "claude-drift".equals(appMode))
          Files.writeString(root.resolve("install/added-dependency"), "changed");
        Files.writeString(source, "replacement");
        output.getBuffer().setLength(0);
        var changing = new java.util.concurrent.CompletableFuture<Void>();
        if (pressure
            || cliMode && Set.of("cli-stop", "cli-expiry", "cli-revoke").contains(appMode)) {
          Thread.startVirtualThread(() -> {
            try {
              var scope =
                  new SqliteDelegationLedger.Scope(
                      stoppingOwner.projectId(), "test-shell", "local-shell");
              org.awaitility.Awaitility.await()
                  .atMost(Duration.ofSeconds(15))
                  .until(() -> "completed".equals(ledger.cliProcess(scope, id).get("terminal")));
              if (appMode.endsWith("-expiry")) clock.advance(Duration.ofMinutes(8));
              else if (appMode.equals("claude-pressure-auth")) {
                Files.writeString(root.resolve("claude-test-key"), "expired-fixture-key");
              } else if (appMode.equals("cli-pressure-auth")) {
                ManagedPlanClientFixture.clearFixtureTokens(root.resolve("credentials"));
              } else if (appMode.equals("cli-pressure-policy")) {
                var file = configDir.resolve("plan.yaml");
                Files.writeString(file, Files.readString(file).replace("docs/**", "private/**"));
                config.reload();
              } else if (appMode.endsWith("-revoke")) {
                var jdbc =
                    new org.springframework.jdbc.core.JdbcTemplate(
                        new DriverManagerDataSource("jdbc:sqlite:" + root.resolve("approvals.db")));
                assertThat(
                        jdbc.update(
                            "UPDATE tool_approvals SET status='DENIED' WHERE id=? AND status='DELEGATION_PREPARED'",
                            data.path("approval").asString()))
                    .isOne();
              } else ledger.stop(scope, id);
              Files.writeString(root.resolve("release"), "stop");
              changing.complete(null);
            } catch (Throwable problem) {
              changing.completeExceptionally(problem);
            }
          });
        } else if (copilotMode
            && (Set.of(
                        "product-stop",
                        "product-revoked",
                        "product-expiry",
                        "product-cancel-approval")
                    .contains(appMode)
                || Set.of(
                        "product-resume-retention-stop",
                        "product-resume-retention-revoked",
                        "product-resume-retention-expiry",
                        "product-resume-retention-cancel-approval")
                    .contains(appMode))) {
          Thread.ofVirtual()
              .start(() -> {
                try {
                  var scope =
                      new SqliteDelegationLedger.Scope(
                          stoppingOwner.projectId(), stoppingOwner.conversationId(), "local-shell");
                  org.awaitility.Awaitility.await()
                      .atMost(Duration.ofSeconds(10))
                      .until(
                          () -> "RECEIVED".equals(ledger.copilotSession(scope, id).get("stage")));
                  if (appMode.endsWith("stop")) ledger.stop(scope, id);
                  else if (appMode.endsWith("expiry")) clock.advance(Duration.ofHours(1));
                  else if (appMode.endsWith("cancel-approval")) onReceipt.get().run();
                  else
                    Files.writeString(root.resolve("copilot-test-token"), "revoked-fixture-token");
                  changing.complete(null);
                } catch (Throwable problem) {
                  changing.completeExceptionally(problem);
                }
              });
        } else changing.complete(null);
        if (retentionFault != null) beforeOpen.set(retentionFault::waitingForOptionalSave);
        int exit;
        try {
          exit = shell.execute(run);
        } finally {
          if (waitRace != null) waitRace.releaseResponse();
        }
        changing.get(12, java.util.concurrent.TimeUnit.SECONDS);
        if (retentionFault != null) {
          var mode = java.util.Objects.requireNonNull(retentionMode);
          var scope =
              new SqliteDelegationLedger.Scope(
                  stoppingOwner.projectId(), "test-shell", "local-shell");
          boolean healthy =
              Set.of("ok", "clock", "clock-no-counters", "reservation").contains(mode);
          if (healthy) {
            assertThat(exit).as(output.toString()).isZero();
            assertThat(retentionFault.attempts()).isEqualTo("ok".equals(mode) ? 0 : 1);
            var runData = JSON.readTree(output.toString()).path("data");
            assertThat(runData.path("attempt").asString()).isEqualTo(id);
            assertThat(runData.path("state").asString()).isEqualTo("COMPLETED");
            assertThat(runData.path("summary").asString()).isEqualTo("checked");
            var expected = "ok".equals(mode) ? "CANDIDATE" : "NOT_RETAINED";
            assertThat(runData.path("continuationRetention").asString()).isEqualTo(expected);
            assertThat(runData.path("continuationLimit").asInt()).isEqualTo(64);
            var saved = ledger.inspect(scope, id).orElseThrow();
            assertThat(saved.state()).isEqualTo(SqliteDelegationLedger.State.COMPLETE);
            assertThat(saved.operations()).hasSize(1);
            var op = saved.operations().getFirst();
            assertThat(op.terminal()).isTrue();
            assertThat(op.validatedRef()).isNotBlank();
            var journal = ledger.copilotSession(scope, id);
            assertThat(journal)
                .containsEntry("operation", op.id())
                .containsEntry("stage", "RECEIVED");
            ledger.requireCopilotIssue(scope, id, op.id());
            var usage = json(shell, output, 0, "budget", "usage", id);
            assertThat(usage.path("continuationRetention").asString()).isEqualTo(expected);
            assertThat(usage.path("continuationLimit").asInt()).isEqualTo(64);
            assertThat(usage.path("runtimeOperationsClaimed").asInt()).isOne();
            assertThat(usage.path("unknownUsage").asInt()).isOne();
            assertThat(usage.path("observedTokens").isNull()).isTrue();
            assertThat(usage.path("unconfirmedExternal").asInt()).isZero();
            if ("clock-no-counters".equals(mode)) {
              assertThat(journal).doesNotContainKey("observed_tokens");
              assertThat(usage.path("observedTokenSubtotal").isNull()).isTrue();
            } else {
              assertThat(usage.path("observedTokenSubtotal").asLong())
                  .isEqualTo(Long.parseLong(journal.get("observed_tokens")));
            }
            assertThat(json(shell, output, 0, "attempt", "show", id).path("state").asString())
                .isEqualTo("COMPLETE");
            assertThat(json(shell, output, 0, "attempt", "reconcile", id).path("state").asString())
                .isEqualTo("COMPLETE");
            if (!"ok".equals(mode))
              org.assertj.core.api.Assertions.assertThatThrownBy(
                      () -> fixedPlans.continueCopilot(stoppingOwner, id, "unavailable"))
                  .isInstanceOf(dev.mikoto2000.rei.toolcontract.DelegationProblem.class);
          } else {
            assertThat(exit).as(output.toString()).isNotZero();
            var failure = JSON.readTree(output.toString());
            assertThat(failure.path("data").path("state").asString()).isNotEqualTo("COMPLETED");
            assertThat(retentionFault.attempts()).isZero();
            retentionFault.disarm();
            if (mode.startsWith("usage-")) {
              assertThat(retentionFault.mutations()).isOne();
              assertThat(failure.path("code").asString()).isEqualTo("CONFLICT");
              assertThat(exit).isEqualTo(6);
              assertThat(ledger.inspect(scope, id).orElseThrow().state())
                  .isEqualTo(SqliteDelegationLedger.State.COMPLETE);
            }
            if (Set.of("stop", "revoked", "expiry", "cancel-approval", "disconnect")
                .contains(mode)) {
              assertThat(failure.path("code").asString()).isEqualTo("OUTCOME_UNKNOWN");
              assertThat(exit).isEqualTo(6);
              var saved = ledger.inspect(scope, id).orElseThrow();
              assertThat(saved.state()).isEqualTo(SqliteDelegationLedger.State.UNKNOWN);
              assertThat(saved.operations()).hasSize(1);
              ledger.requireCopilotIssue(scope, id, saved.operations().getFirst().id());
              var usage = json(shell, output, 0, "budget", "usage", id);
              assertThat(usage.path("runtimeOperationsClaimed").asInt()).isOne();
              assertThat(usage.path("unconfirmedExternal").asInt()).isOne();
              assertThat(usage.path("unknownUsage").asInt()).isOne();
              assertThat(usage.path("continuationRetention").asString()).isEqualTo("NOT_RETAINED");
            }
          }
          retentionFault.disarm();
          assertThat(shell.execute(run)).isNotZero();
          assertThat(Files.readAllLines(root.resolve("retention-send-count"))).hasSize(1);
          return;
        }
        if (copilotMode && appMode.startsWith("product-resume-")) {
          assertThat(exit).as(output.toString()).isZero();
          var scope =
              new SqliteDelegationLedger.Scope(
                  stoppingOwner.projectId(), "test-shell", "local-shell");
          var first = ledger.copilotSession(scope, id);
          var stranger =
              dev.mikoto2000.rei.subagent.SubAgentRunner.shellDelegationOwner(
                  "another", "foreign", project, projects.currentContext().id());
          org.assertj.core.api.Assertions.assertThatThrownBy(
                  () -> fixedPlans.continueCopilot(stranger, id, "more"))
              .isInstanceOf(RuntimeException.class);
          java.util.function.Function<String, String> retention =
              key ->
                  JSON.valueToTree(
                          fixedPlans.budget(stoppingOwner, "usage", key, null, null, null, null))
                      .path("continuationRetention")
                      .asString();
          assertThat(retention.apply(id)).isEqualTo("CANDIDATE");
          if (appMode.endsWith("-unused-expired") || appMode.endsWith("-origin-window")) {
            if (appMode.endsWith("-origin-window")) expireAtOrigin.set(true);
            else clock.advance(Duration.ofMinutes(5));
            org.assertj.core.api.Assertions.assertThatThrownBy(
                    () -> fixedPlans.continueCopilot(stoppingOwner, id, "expired"))
                .isInstanceOf(RuntimeException.class);
            assertThat(expireAtOrigin).isFalse();
            clock.advance(Duration.ofMinutes(-5));
            org.assertj.core.api.Assertions.assertThatThrownBy(
                    () -> fixedPlans.continueCopilot(stoppingOwner, id, "rewound"))
                .isInstanceOf(RuntimeException.class);
            assertThat(ledger.copilotSession(scope, id)).isEqualTo(first);
            return;
          }
          boolean shorter = appMode.endsWith("-short-window");
          if (shorter) clock.advance(Duration.ofMinutes(-4));
          var next = fixedPlans.continueCopilot(stoppingOwner, id, "more");
          assertThat(retention.apply(id)).isEqualTo("NOT_RETAINED");
          assertThat(retention.apply(next.plan())).isEqualTo("BOUND");
          org.assertj.core.api.Assertions.assertThatThrownBy(
                  () -> fixedPlans.continueCopilot(stoppingOwner, id, "dup"))
              .isInstanceOf(RuntimeException.class);
          String[] send = {"run", "--plan", next.plan(), "--format", "json"};
          assertThat(shell.execute(send)).isNotZero();
          assertThat(ledger.copilotSession(scope, next.plan())).isEmpty();
          assertThat(new CommandLine(approval).execute("approve", next.approval())).isZero();
          if (appMode.endsWith("-waiting-expired") || shorter) {
            clock.advance(Duration.ofMinutes(5));
            assertThat(retention.apply(next.plan())).isEqualTo("NOT_RETAINED");
            clock.advance(Duration.ofMinutes(-5));
            assertThat(shell.execute(send)).isNotZero();
            assertThat(shell.execute(send)).isNotZero();
            assertThat(ledger.copilotSession(scope, next.plan())).isEmpty();
            assertThat(ledger.inspect(scope, next.plan()).orElseThrow().operations()).isEmpty();
            assertThat(ledger.copilotSession(scope, id)).isEqualTo(first);
            return;
          }
          if (appMode.endsWith("-claim-window")) {
            var crossed = new java.util.concurrent.atomic.AtomicBoolean();
            beforeOpen.set(() -> {
              clock.advance(Duration.ofMinutes(5));
              assertThat(retention.apply(next.plan())).isEqualTo("NOT_RETAINED");
              clock.advance(Duration.ofMinutes(-5));
              crossed.set(true);
            });
            assertThat(shell.execute(send)).isNotZero();
            assertThat(crossed).isTrue();
            assertThat(shell.execute(send)).isNotZero();
            assertThat(ledger.inspect(scope, next.plan()).orElseThrow().operations()).isEmpty();
            assertThat(ledger.copilotSession(scope, next.plan())).isEmpty();
            assertThat(ledger.copilotSession(scope, id)).isEqualTo(first);
            return;
          }
          if (appMode.endsWith("-revoke"))
            Files.writeString(root.resolve("copilot-test-token"), "revoked-fixture-token");
          if (appMode.endsWith("-witness")) {
            try (var paths = Files.walk(root.resolve("credentials/delegation-witnesses"))) {
              var mark =
                  paths
                      .filter(
                          x -> x.getFileName().toString().equals("op-" + first.get("operation")))
                      .findFirst()
                      .orElseThrow();
              Files.move(mark, root.resolve("missing-origin"));
            }
          }
          if (appMode.endsWith("-restore"))
            db.transaction(con -> {
              try (var st =
                  con.prepareStatement("UPDATE delegation_copilot_sessions SET turn='altered'")) {
                assertThat(st.executeUpdate()).isOne();
              }
              return null;
            });
          var stopReceived = new java.util.concurrent.CompletableFuture<Void>();
          if (appMode.endsWith("-cancel"))
            Thread.ofVirtual()
                .start(() -> {
                  try {
                    org.awaitility.Awaitility.await()
                        .atMost(Duration.ofSeconds(12))
                        .until(() ->
                            "RECEIVED"
                                .equals(ledger.copilotSession(scope, next.plan()).get("stage")));
                    ledger.stop(scope, next.plan());
                    stopReceived.complete(null);
                  } catch (Throwable failure) {
                    stopReceived.completeExceptionally(failure);
                  }
                });
          else stopReceived.complete(null);
          int resumed = shell.execute(send);
          stopReceived.get(14, java.util.concurrent.TimeUnit.SECONDS);
          var second = ledger.copilotSession(scope, next.plan());
          var state = ledger.inspect(scope, next.plan()).orElseThrow();
          if (appMode.endsWith("-ok")) {
            assertThat(resumed).as(output + " " + second).isZero();
            assertThat(state.state().name()).isEqualTo("COMPLETE");
          } else {
            assertThat(resumed).isNotZero();
            assertThat(state.state().name()).isNotEqualTo("COMPLETE");
          }
          if (appMode.endsWith("-restore")
              || appMode.endsWith("-revoke")
              || appMode.endsWith("-witness")) {
            assertThat(second).isEmpty();
            return;
          }
          assertThat(retention.apply(next.plan())).isEqualTo("NOT_RETAINED");
          assertThat(second).containsEntry("session", first.get("session"));
          for (var field : List.of("operation", "instance", "client_turn"))
            assertThat(second.get(field)).isNotNull().isNotEqualTo(first.get(field));
          assertThat(second.get("usage_samples")).contains(id, first.get("instance"));
          if (appMode.endsWith("-ok") || appMode.endsWith("-cancel")) {
            assertThat(second)
                .containsEntry("observed_tokens", "14")
                .containsEntry("turn", "turn-next");
            assertThat(second.get("usage_samples")).contains("resume-generation");
            if (appMode.endsWith("-cancel"))
              assertThat(second).containsEntry("abort_requested", "1");
          } else if (appMode.endsWith("-counts") || appMode.endsWith("-reason")) {
            assertThat(second).containsEntry("observed_tokens", "14");
          } else if (appMode.matches(".*-(repeat|usage-id|sequence|provider|no-generation)"))
            assertThat(second).doesNotContainKey("observed_tokens");
          else {
            assertThat(state.state().name()).isEqualTo("UNKNOWN");
            assertThat(second).doesNotContainKey("message");
          }
          assertThat(shell.execute(send)).isNotZero();
          assertThat(ledger.copilotSession(scope, id)).isEqualTo(first);
          assertThat(ledger.copilotSession(scope, next.plan())).isEqualTo(second);
          return;
        }
        if (copilotMode && sourceHost != null) {
          var scope =
              new SqliteDelegationLedger.Scope(
                  stoppingOwner.projectId(), "test-shell", "local-shell");
          var result = ledger.inspect(scope, id).orElseThrow();
          var status = ledger.hostStatus(scope, id);
          assertThat(exit == 0)
              .as(appMode + " " + status + " " + ledger.copilotSession(scope, id) + " " + output)
              .isEqualTo(!disconnect);
          assertThat(result.operations()).hasSize(sourceHost.claimed() ? 2 : 1);
          var sdk = ledger.copilotSession(scope, id);
          if (appMode.endsWith("-p-proof")) {
            assertThat(sdk.get("stage")).isEqualTo("SEND_INTENT");
            assertThat(status).containsEntry("evidence", "INCONSISTENT");
            assertThat(sdk).doesNotContainKeys("message", "turn");
            return;
          }
          if (appMode.endsWith("-wait-before") || appMode.endsWith("-initial-tool"))
            assertThat(sourceHost.claimed()).isFalse();
          if (appMode.endsWith("-second-tool"))
            assertThat(sdk).containsEntry("observed_tokens", "19");
          if (appMode.endsWith("-generation-lost")) {
            assertThat(status).containsEntry("writes", "0");
            // The peer emits an independent late sample on abort even without a reply.
            assertThat(sdk)
                .containsEntry("abort_requested", "1")
                .containsEntry("observed_tokens", "19");
          }
          assertThat(sdk.get("turn")).isEqualTo("turn-fixture");
          assertThat(sdk.get("observed_tokens")).isIn("5", "19");
          if (appMode.endsWith("-invalid") || appMode.endsWith("-foreign"))
            assertThat(sourceHost.claimed()).isFalse();
          if (appMode.endsWith("-claim-stop") || appMode.endsWith("-lost"))
            assertThat(sourceHost.claimed()).isTrue();
          if (appMode.endsWith("-after-stop") || appMode.endsWith("-missing-proof")) {
            assertThat(sdk.get("observed_tokens")).isEqualTo("19");
            assertThat(sdk.get("idle_event")).isNotBlank();
          }
          if (appMode.endsWith("-only-d") || appMode.endsWith("-only-p")) {
            assertThat(sdk.get("usage_samples")).contains("partialEffects");
            assertThat(result.operations().getFirst().terminal())
                .isEqualTo(appMode.endsWith("-only-p"));
            assertThat(result.operations().stream().filter(op -> !op.terminal()).count()).isOne();
            assertThat(result.operations().getLast().terminal())
                .isEqualTo(appMode.endsWith("-only-d"));
          }
          if (!disconnect) {
            assertThat(sdk.get("usage_samples")).contains("effects", "initial", "api-fixture");
            assertThat(status)
                .containsEntry("phase", "ADOPTED")
                .containsEntry("evidence", "MATCHED");
            sourceHost.checkHuman();
            var usage =
                JSON.valueToTree(
                    fixedPlans.budget(stoppingOwner, "usage", id, null, null, null, null));
            assertThat(usage.path("observedTokenSubtotal").asInt()).isEqualTo(19);
            long epoch =
                db.read(c -> {
                  try (var query = c.createStatement();
                      var row =
                          query.executeQuery(
                              "SELECT epoch FROM delegation_operations WHERE ordinal=1")) {
                    row.next();
                    return row.getLong(1);
                  }
                });
            org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                    ledger.quarantineCopilotCallback(
                        new SqliteDelegationLedger.Lease(scope, id, "retired", epoch),
                        sdk.get("instance"),
                        "session.error",
                        "late"))
                .isInstanceOf(IllegalStateException.class);
            assertThat(ledger.hostStatus(scope, id)).isEqualTo(status);
            assertThat(usage.path("unknownUsage").asInt()).isPositive();
            db.transaction(connection -> {
              try (var statement = connection.createStatement()) {
                assertThat(
                        statement.executeUpdate(
                            "UPDATE delegation_copilot_sessions SET observed_tokens=1"))
                    .isOne();
                return null;
              }
            });
            assertThat(ledger.hostStatus(scope, id))
                .containsEntry("evidence", "INCONSISTENT")
                .containsEntry("preservedTokens", "19");
          } else assertThat(result.state()).isNotEqualTo(SqliteDelegationLedger.State.COMPLETE);
          assertThat(shell.execute(run)).isNotZero();
          return;
        }
        if (appMode != null && appMode.startsWith("source-")) {
          assertThat(wire).allSatisfy(frame -> assertThat(frame).doesNotContain("original"));
          sourceHost.checkHuman();
          if (appMode.startsWith("source-p-")) {
            assertThat(wire).isEmpty();
            assertThat(exit).isNotZero();
            var status =
                JSON.valueToTree(
                    fixedPlans.budget(stoppingOwner, "usage", id, null, null, null, null));
            sourceHost.verifyInitial(status.toString(), id);
            assertThat(shell.execute(run)).isNotZero();
            assertThat(wire).isEmpty();
            return;
          }
          boolean success =
              appMode.startsWith("source-audit-")
                  || Set.of("source-time-edge", "source-time-response").contains(appMode)
                  || Set.of(
                          "source-pre",
                          "source-repeat",
                          "source-human",
                          "source-no-tokens",
                          "source-new-boot",
                          "source-receive-again",
                          "source-clock-edge",
                          "source-pre-missing",
                          "source-while-waiting")
                      .contains(appMode);
          assertThat(exit == 0).as(output.toString()).isEqualTo(success);
          assertThat(wire).hasSize(appMode.equals("source-limit") ? 0 : 1);
          assertThat(
                  ledger
                      .inspect(
                          new SqliteDelegationLedger.Scope(
                              stoppingOwner.projectId(), "test-shell", "local-shell"),
                          id)
                      .orElseThrow()
                      .operations())
              .hasSize(success || sourceHost.claimed() ? 2 : 1);
          sourceHost.verifyStop();
          var after =
              JSON.valueToTree(
                  fixedPlans.budget(stoppingOwner, "usage", id, null, null, null, null));
          sourceHost.verifyAccounting(after.toString(), id, success);
          if ("source-while-waiting".equals(appMode)) {
            output.getBuffer().setLength(0);
            assertThat(shell.execute("attempt", "show", id, "--format", "json"))
                .as(output.toString())
                .isZero();
            assertThat(output.toString()).contains("ADOPTED").doesNotContain("fixtureexample");
            output.getBuffer().setLength(0);
            assertThat(shell.execute("budget", "usage", id, "--format", "json"))
                .as(output.toString())
                .isZero();
            assertThat(output.toString()).contains("includedInTurn", "observedTokenSubtotal");
          }
          assertThat(shell.execute(run)).isNotZero();
          assertThat(wire).hasSize(1);
          assertThat(
                  JSON.valueToTree(
                          fixedPlans.budget(stoppingOwner, "exposure", id, null, null, null, null))
                      .toString())
              .isEqualTo(after.toString());
          if ("source-refuse".equals(appMode)) assertThat(exit).isEqualTo(3);
          if (Set.of("source-expired", "source-timed", "source-rollback-clock").contains(appMode))
            assertThat(exit).isEqualTo(5);
          var scope =
              new SqliteDelegationLedger.Scope(
                  stoppingOwner.projectId(), "test-shell", "local-shell");
          var seen = ledger.appSession(scope, id).orElseThrow();
          if (Set.of(
                  "source-claim-stop",
                  "source-pre-stop",
                  "source-parent-stop",
                  "source-timed",
                  "source-after-stop")
              .contains(appMode)) {
            assertThat(seen.interruptRequested()).isTrue();
            assertThat(seen.observedTokens())
                .isEqualTo(appMode.equals("source-after-stop") ? 70 : 17);
          }
          org.assertj.core.api.Assertions.assertThatThrownBy(
                  () -> fixedPlans.disclosure(stoppingOwner, id, "response"))
              .isInstanceOf(RuntimeException.class);
          sourceHost.verifyRecovery(id);
          sourceHost.review(
              ledger,
              stoppingOwner,
              id,
              () -> fixedPlans.budget(stoppingOwner, "usage", id, null, null, null, null),
              () -> shell.execute("backend", "route", "rollback", "personal"));
          return;
        }
        if (claudeMode) {
          var scope =
              new SqliteDelegationLedger.Scope(
                  stoppingOwner.projectId(), "test-shell", "local-shell");
          var reopened = new SqliteDelegationLedger(new StorageDatabase(root.resolve("data")));
          if (disconnect) assertThat(exit).as(output.toString()).isNotZero();
          else assertThat(exit).as(output.toString()).isZero();
          if (Set.of("claude-version", "claude-drift").contains(appMode)) {
            assertThat(root.resolve("issued")).doesNotExist();
            return;
          }
          var attempt = reopened.inspect(scope, id).orElseThrow();
          assertThat(attempt.operations()).hasSize(1);
          assertThat(attempt.state().name()).isEqualTo(disconnect ? "UNKNOWN" : "COMPLETE");
          var info = reopened.cliProcess(scope, id);
          assertThat(info).containsEntry("backend", "claude-code").containsKey("instance");
          assertThat(info.toString()).doesNotContain("synthetic-claude-key");
          if (appMode.equals("claude-before")) {
            assertThat(root.resolve("read-input")).doesNotExist();
            assertThat(info).containsEntry("anomaly", "STDIN_INCOMPLETE");
          } else if (!appMode.equals("claude-stderr")) {
            assertThat(info).containsKeys("session", "message");
            if (Set.of("claude-foreign", "claude-no-usage", "claude-no-tokens", "claude-incomplete")
                .contains(appMode)) assertThat(info).doesNotContainKey("subtotal");
            else
              assertThat(info)
                  .containsEntry("subtotal", "7")
                  .containsEntry(
                      "terminal", appMode.equals("claude-error-result") ? "failed" : "completed");
          }
          for (var foreign :
              List.of(
                  new SqliteDelegationLedger.Scope(
                      scope.project(), scope.session(), "different-principal"),
                  new SqliteDelegationLedger.Scope(
                      scope.project(), "different-session", scope.principal()),
                  new SqliteDelegationLedger.Scope(
                      "different-project", scope.session(), scope.principal()))) {
            org.assertj.core.api.Assertions.assertThatThrownBy(
                    () -> reopened.cliProcess(foreign, id))
                .hasRootCauseMessage("Attempt unavailable");
          }
          if (pressure)
            assertThat(info)
                .containsEntry("drained", "0")
                .containsEntry("anomaly", "STDIN_INCOMPLETE");
          assertThat(attempt.operations().getFirst().observedTokens()).isNull();
          assertThat(shell.execute(run)).isNotZero();
          assertThat(Files.readAllLines(root.resolve("issued"))).hasSize(1);
          output.getBuffer().setLength(0);
          assertThat(shell.execute("budget", "usage", id, "--format", "json")).isZero();
          assertThat(JSON.readTree(output.toString()).path("data").path("unknownUsage").asLong())
              .isOne();
          if (Set.of("claude-cost-only", "claude-no-tokens", "claude-extra-request")
              .contains(appMode)) {
            var evidence = JSON.readTree(info.get("usage"));
            assertThat(evidence.path("reported_cost_usd").asDouble()).isEqualTo(0.002);
            assertThat(evidence.path("result_uuid").asString()).startsWith("e6865127");
            assertThat(evidence.at("/messages/0/request_id").asString()).isEqualTo("req_fixture");
            assertThat(evidence.at("/model_usage/inputTokens").asLong()).isEqualTo(2);
            if (appMode.equals("claude-extra-request")) {
              assertThat(evidence.path("messages").size()).isEqualTo(2);
              assertThat(evidence.at("/messages/1/usage/output_tokens").asLong()).isOne();
              assertThat(info).containsEntry("anomaly", "ADDITIONAL_REQUEST");
            }
            var budget = JSON.readTree(output.toString()).path("data");
            assertThat(budget.path("reportedCostUsd").asDouble()).isEqualTo(0.002);
            assertThat(budget.path("confirmedCostUsd").isNull()).isTrue();
            output.getBuffer().setLength(0);
            assertThat(shell.execute("attempt", "show", id, "--format", "json")).isZero();
            assertThat(output.toString()).contains("reported_cost_usd", "req_fixture");
            output.getBuffer().setLength(0);
            assertThat(shell.execute("attempt", "reconcile", id, "--format", "json")).isZero();
            assertThat(output.toString()).contains("reported_cost_usd", "req_fixture");
            if (appMode.equals("claude-extra-request")) {
              output.getBuffer().setLength(0);
              assertThat(shell.execute("budget", "exposure", id, "--format", "json")).isZero();
              assertThat(JSON.readTree(output.toString()).at("/data/unconfirmedExternal").asLong())
                  .isOne();
            }
            if (appMode.equals("claude-cost-only")) {
              // A pre-review schema-35 row has a flat usage object and no format version.
              db.transaction(c -> {
                try (var q =
                    c.prepareStatement(
                        "UPDATE delegation_claude_processes SET usage=? WHERE operation=?")) {
                  q.setString(
                      1, "{\"input_tokens\":4,\"output_tokens\":3,\"reported_cost_usd\":0.004}");
                  q.setString(2, info.get("operation"));
                  assertThat(q.executeUpdate()).isOne();
                }
                return null;
              });
              output.getBuffer().setLength(0);
              assertThat(shell.execute("budget", "usage", id, "--format", "json")).isZero();
              var legacy = JSON.readTree(output.toString()).path("data");
              assertThat(legacy.path("reportedCostUsd").asDouble()).isEqualTo(0.004);
              assertThat(legacy.path("observedTokenSubtotal").asLong()).isEqualTo(7L);
              assertThat(legacy.path("unknownUsage").asLong()).isOne();
            }
          }
          if (appMode.equals("claude-extra-iteration")) {
            assertThat(info).containsEntry("anomaly", "UNEXPECTED_ITERATION");
            assertThat(
                    JSON.readTree(info.get("usage"))
                        .at("/result_iterations/samples/1/input_tokens")
                        .asInt())
                .isEqualTo(5);
          }
          if (appMode.equals("claude-tool")) {
            Path yaml = configDir.resolve("plan.yaml");
            Files.writeString(yaml, Files.readString(yaml).replace("personal", "alias-profile"));
            assertThat(shell.execute("config", "reload")).isZero();
            assertThat(shell.execute("backend", "route", "activate", "alias-profile")).isZero();
            output.getBuffer().setLength(0);
            assertThat(shell.execute("budget", "exposure", id, "--format", "json")).isZero();
            assertThat(
                    JSON.readTree(output.toString())
                        .path("data")
                        .path("unconfirmedExternal")
                        .asLong())
                .isOne();
            assertThat(reopened.cliProcess(scope, id)).isEqualTo(info);
            assertThat(shell.execute("backend", "route", "suspend", "alias-profile")).isZero();
            assertThat(Files.readAllLines(root.resolve("issued"))).hasSize(1);
            return;
          }
          if (appMode.equals("claude-collision")) {
            Files.writeString(source, "original");
            var next =
                fixedPlans.prepare(
                    stoppingOwner, "inspect", "second", null, List.of("docs/a.md"), null);
            assertThat(new CommandLine(approval).execute("approve", next.approval())).isZero();
            assertThat(shell.execute("run", "--plan", next.plan(), "--format", "json")).isNotZero();
            assertThat(reopened.inspect(scope, next.plan()).orElseThrow().state().name())
                .isEqualTo("UNKNOWN");
            assertThat(reopened.cliProcess(scope, next.plan()))
                .doesNotContainKeys("session", "subtotal");
            assertThat(reopened.cliProcess(scope, id)).isEqualTo(info);
          }
          for (String action : List.of("show", "reconcile", "stop"))
            assertThat(shell.execute("attempt", action, id)).isZero();
          assertThat(shell.execute("budget", "exposure", id)).isZero();
          assertThat(shell.execute("backend", "route", "suspend", "personal")).isZero();
          assertThat(wire).isEmpty();
          return;
        }
        if (cliMode) {
          if (disconnect) assertThat(exit).as(output.toString()).isNotZero();
          else assertThat(exit).as(output.toString()).isZero();
          var scope =
              new SqliteDelegationLedger.Scope(
                  stoppingOwner.projectId(), "test-shell", "local-shell");
          var reopened = new SqliteDelegationLedger(new StorageDatabase(root.resolve("data")));
          if (Set.of("cli-drift", "cli-version", "cli-missing", "cli-issue-fault")
              .contains(appMode)) {
            if (appMode.equals("cli-issue-fault")) {
              var attempt = reopened.inspect(scope, id).orElseThrow();
              assertThat(attempt.state().name()).isEqualTo("UNKNOWN");
              assertThat(attempt.operations()).hasSize(1);
              assertThat(shell.execute(run)).isNotZero();
            }
            assertThat(root.resolve("issued")).doesNotExist();
          } else {
            var attempt = reopened.inspect(scope, id).orElseThrow();
            assertThat(attempt.operations()).hasSize(1);
            assertThat(attempt.state().name()).isEqualTo(disconnect ? "UNKNOWN" : "COMPLETE");
            var evidence = reopened.cliProcess(scope, id);
            assertThat(evidence).containsEntry("backend", "codex-cli").containsKey("instance");
            if (Set.of(
                    "cli-success",
                    "cli-duplicate",
                    "cli-tool",
                    "cli-stop",
                    "cli-nonzero",
                    "cli-extra")
                .contains(appMode))
              assertThat(evidence)
                  .containsEntry("subtotal", "7")
                  .containsEntry("terminal", "completed");
            if (appMode.equals("cli-revoke-before-input")) {
              assertThat(evidence)
                  .containsEntry("drained", "0")
                  .containsEntry("anomaly", "STDIN_INCOMPLETE");
              assertThat(root.resolve("read-input")).doesNotExist();
            }
            if (pressure) {
              assertThat(evidence)
                  .containsEntry("subtotal", "7")
                  .containsEntry("terminal", "completed")
                  .containsEntry("drained", "0")
                  .containsEntry("anomaly", "STDIN_INCOMPLETE");
              // The fixture exits with 15 if it reaches its own safety timeout.
              assertThat(evidence.get("exit_code")).isNotNull().isNotIn("0", "15");
              assertThat(attempt.operations().getFirst().observedTokens()).isNull();
            }
            if (appMode.equals("cli-no-usage")) assertThat(evidence).doesNotContainKey("subtotal");
            assertThat(shell.execute(run)).isNotZero();
            assertThat(Files.readAllLines(root.resolve("issued"))).hasSize(1);
            output.getBuffer().setLength(0);
            assertThat(shell.execute("budget", "usage", id, "--format", "json")).isZero();
            assertThat(JSON.readTree(output.toString()).path("data").path("unknownUsage").asLong())
                .isOne();
            for (String view : List.of("show", "reconcile", "stop"))
              assertThat(shell.execute("attempt", view, id)).isZero();
            assertThat(shell.execute("budget", "exposure", id)).isZero();
            assertThat(Files.exists(Path.of(Files.readString(root.resolve("issued")).strip())))
                .isFalse();
          }
          if (!appMode.equals("cli-pressure-auth"))
            assertThat(shell.execute("backend", "route", "suspend", "personal")).isZero();
          assertThat(wire).isEmpty();
          return;
        }
        assertThat(exit).as(output.toString()).isEqualTo(disconnect || stopped ? 6 : 0);
        if (copilotMode) {
          var scope =
              new SqliteDelegationLedger.Scope(
                  stoppingOwner.projectId(), stoppingOwner.conversationId(), "local-shell");
          var attempt = ledger.inspect(scope, id).orElseThrow();
          assertThat(attempt.operations()).hasSize(1);
          assertThat(attempt.state().name()).isEqualTo(disconnect ? "UNKNOWN" : "COMPLETE");
          assertThat(attempt.operations().getFirst().observedTokens()).isNull();
          var journal = ledger.copilotSession(scope, id);
          if (Set.of(
                  "product-late-usage",
                  "product-duplicate",
                  "product-success",
                  "product-permission",
                  "product-stop",
                  "product-revoked",
                  "product-expiry",
                  "product-cancel-approval",
                  "product-tool-usage")
              .contains(appMode))
            assertThat(journal).containsEntry("observed_tokens", "14").containsKey("idle_event");
          if (appMode.endsWith("tail-eof"))
            assertThat(journal).containsEntry("observed_tokens", "14").containsKey("idle_event");
          if (appMode.endsWith("late-extra"))
            assertThat(journal).containsEntry("observed_tokens", "28").containsKey("idle_event");
          if (appMode.endsWith("foreign-accounting")
              || appMode.endsWith("other-session")
              || appMode.endsWith("late-turn")
              || appMode.endsWith("no-usage"))
            assertThat(journal).doesNotContainKey("observed_tokens");
          assertThat(journal)
              .containsEntry("stage", appMode.endsWith("disconnect") ? "SEND_INTENT" : "RECEIVED");
          if (!disconnect) {
            assertThat(journal)
                .containsKeys("idle_event", "turn", "final_message")
                .containsEntry("abort_requested", "0");
            if (!appMode.endsWith("no-usage") && !appMode.endsWith("other-session"))
              assertThat(journal).containsKey("usage_samples");
          }
          var reopened = new SqliteDelegationLedger(new StorageDatabase(root.resolve("data")));
          assertThat(reopened.copilotSession(scope, id)).isEqualTo(journal);
          if (appMode.endsWith("old-sample")) {
            var sample = JSON.readTree(journal.get("usage_samples")).path("calls").get(0);
            assertThat(sample.path("sequence").asLong()).isEqualTo(3L);
            assertThat(sample.path("modelMultiplier").asDouble()).isEqualTo(3.0);
            assertThat(journal).containsEntry("observed_tokens", "14");
          }
          if (appMode.endsWith("checkpoint"))
            assertThat(
                    JSON.readTree(journal.get("usage_samples"))
                        .path("checkpoint")
                        .path("watermark")
                        .asLong())
                .isEqualTo(3L);
          if (appMode.endsWith("shutdown"))
            assertThat(
                    JSON.readTree(journal.get("usage_samples"))
                        .path("shutdown")
                        .path("nanoAiu")
                        .asDouble())
                .isEqualTo(5.0);
          if (Set.of(
                  "product-stop",
                  "product-permission",
                  "product-revoked",
                  "product-expiry",
                  "product-cancel-approval")
              .contains(appMode))
            assertThat(journal)
                .containsEntry("abort_requested", "1")
                .containsEntry("abort_accepted", "1");
          command.configureAttempts(new PlanAttemptAdministration(reopened, clock));
          output.getBuffer().setLength(0);
          assertThat(shell.execute("attempt", "show", id, "--format", "json")).isZero();
          assertThat(output.toString())
              .contains(journal.get("operation"), journal.get("session"), attempt.state().name());
          assertThat(shell.execute("attempt", "reconcile", id)).isZero();
          output.getBuffer().setLength(0);
          assertThat(shell.execute("budget", "usage", id, "--format", "json")).isZero();
          var accounting = JSON.readTree(output.toString()).path("data");
          assertThat(accounting.path("unknownUsage").asInt()).isOne();
          assertThat(accounting.path("observedTokens").isNull()).isTrue();
          if (appMode.equals("product-no-usage") || appMode.equals("product-success")) {
            assertThat(accounting.path("continuationRetention").asString())
                .isEqualTo("NOT_RETAINED");
            assertThat(accounting.path("continuationLimit").asInt()).isEqualTo(64);
          }
          if (journal.containsKey("observed_tokens"))
            assertThat(accounting.path("observedTokenSubtotal").asLong())
                .isEqualTo(Long.parseLong(journal.get("observed_tokens")));
          else assertThat(accounting.path("observedTokenSubtotal").isNull()).isTrue();
          for (String view : List.of("exposure", "holds"))
            assertThat(shell.execute("budget", view, id)).isZero();
          if (appMode.equals("product-late-usage")) {
            // Use the original issue epoch. The worker has no remaining adoption authority.
            long issuedEpoch =
                db.read(c -> {
                  try (var q =
                      c.prepareStatement("SELECT epoch FROM delegation_operations WHERE id=?")) {
                    q.setString(1, journal.get("operation"));
                    try (var rows = q.executeQuery()) {
                      assertThat(rows.next()).isTrue();
                      return rows.getLong(1);
                    }
                  }
                });
            var ownerLease = new SqliteDelegationLedger.Lease(scope, id, "retired", issuedEpoch);
            org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                    reopened.quarantineCopilotCallback(
                        ownerLease, "wrong-instance", "session.error", "late"))
                .isInstanceOf(IllegalStateException.class);
            reopened.quarantineCopilotCallback(
                ownerLease, journal.get("instance"), "session.error", "late");
            assertThat(reopened.copilotSession(scope, id))
                .containsEntry("observationAfterClose", "true");
            assertThat(reopened.inspect(scope, id).orElseThrow().operations())
                .isEqualTo(attempt.operations());
            output.getBuffer().setLength(0);
            assertThat(shell.execute("budget", "exposure", id, "--format", "json")).isZero();
            assertThat(
                    JSON.readTree(output.toString())
                        .path("data")
                        .path("unconfirmedExternal")
                        .asLong())
                .isOne();
          }
          assertThat(shell.execute("backend", "route", "suspend", "personal")).isZero();
          assertThat(shell.execute(run)).isNotZero();
          assertThat(wire).isEmpty();
          return;
        }
        if (stopped)
          assertThat(
                  dev.mikoto2000.rei.toolcontract.DelegationProblem.find(concurrent.get()).code())
              .isEqualTo(dev.mikoto2000.rei.toolcontract.DelegationProblem.Code.POLICY_BUSY);
        var reasons =
            Map.of(
                "launch-failure", "RUNTIME_UNAVAILABLE",
                "version", "RUNTIME_VERSION_MISMATCH",
                "handshake", "HANDSHAKE_FAILED",
                "foreign-account", "AUTHENTICATION_UNVERIFIED",
                "hidden-model", "MODEL_UNAVAILABLE");
        if (appMode != null && reasons.containsKey(appMode)) {
          var failure = JSON.readTree(output.toString());
          assertThat(failure.path("code").asString()).isEqualTo("OUTCOME_UNKNOWN");
          assertThat(failure.path("data").path("reason").asString())
              .isEqualTo(reasons.get(appMode));
        }
        int sent = grouped ? (disconnect ? 2 : 3) : 1;
        int turns =
            appMode != null
                    && Set.of(
                            "thread-save",
                            "foreign-account",
                            "hidden-model",
                            "launch-failure",
                            "version",
                            "handshake")
                        .contains(appMode)
                ? 0
                : sent;
        assertThat(wire)
            .hasSize(turns)
            .allSatisfy(
                body -> assertThat(body).contains("original").doesNotContain("replacement"));
        output.getBuffer().setLength(0);
        assertThat(shell.execute("attempt", "reconcile", id, "--format", "json")).isZero();
        var report = JSON.readTree(output.toString()).path("data");
        assertThat(report.path("state").asString())
            .isEqualTo(disconnect || stopped ? "UNKNOWN" : "COMPLETE");
        var op = report.path("operations").get(sent - 1);
        if (disconnect || stopped && appMode != null)
          assertThat(op.path("observedTokens").isNull()).isTrue();
        else assertThat(op.path("observedTokens").asInt()).isEqualTo(34);
        assertThat(op.path("adopted").asBoolean()).isEqualTo(!disconnect && !stopped);
        assertThat(shell.execute(run)).isEqualTo(6);
        assertThat(wire).hasSize(turns);
        if (appMode != null) {
          var observed = report.path("runtime");
          if (turns == 0) {
            assertThat(observed.path("stage").asString())
                .isEqualTo("thread-save".equals(appMode) ? "THREAD_INTENT" : "LAUNCH");
            assertThat(observed.has("turn")).isFalse();
            return;
          }
          if ("lost-turn-receipt".equals(appMode)) {
            assertThat(observed.path("stage").asString()).isEqualTo("TURN_INTENT");
            assertThat(observed.has("turn")).isFalse();
            return;
          }
          if ("complete".equals(appMode)) {
            assertThat(observed.path("finalItem").asString()).isEqualTo("message-1");
            assertThat(observed.path("observedTokens").asString()).isEqualTo("34");
          }
          if ("disconnect".equals(appMode))
            assertThat(observed.path("observedTokens").asString()).isEqualTo("17");
          if ("denied".equals(appMode) || waitRace != null || (window != null && disconnect)) {
            assertThat(observed.path("interruptRequested").asBoolean()).isTrue();
            assertThat(observed.path("observedTokens").asString()).isEqualTo("34");
          }
          if ("stop".equals(appMode) || "denied".equals(appMode) || (window != null && disconnect))
            assertThat(observed.path("terminalStatus").asString()).isEqualTo("completed");

          assertThat(report.path("runtime").path("thread").asString()).isEqualTo("thread-1");
          assertThat(report.path("runtime").path("turn").asString()).isEqualTo("turn-1");
          var reopened =
              new PlanAttemptAdministration(
                  new SqliteDelegationLedger(new StorageDatabase(root.resolve("data"))), clock);
          var observation =
              reopened.apply(
                  stoppingOwner,
                  id,
                  dev.mikoto2000.rei.toolcontract.DelegationAttemptControl.Action.RECONCILE);
          assertThat(observation.state()).isEqualTo(report.path("state").asString());
          assertThat(observation.remoteLookup()).isEqualTo("UNSUPPORTED");
          var foreign =
              dev.mikoto2000.rei.subagent.SubAgentRunner.shellDelegationOwner(
                  "foreign", "other-session", project, stoppingOwner.projectId());
          org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                  reopened.apply(
                      foreign,
                      id,
                      dev.mikoto2000.rei.toolcontract.DelegationAttemptControl.Action.SHOW))
              .isInstanceOf(dev.mikoto2000.rei.toolcontract.DelegationProblem.class);
          var legacy =
              new dev.mikoto2000.rei.chatgpt.PlanAppServerClient(
                  client,
                  (auth, deadline, cancel) -> {
                    throw new AssertionError("Legacy runtime started on managed account");
                  },
                  permissions);
          try (var ownerScope =
              dev.mikoto2000.rei.core.chat.AgentRunScope.open(
                  new dev.mikoto2000.rei.core.chat.AgentRunContext(
                      "legacy", "test-shell", project, stoppingOwner.projectId()))) {
            org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                    legacy.inferHistory(
                        "default",
                        "allowed",
                        "instructions",
                        List.of(
                            new dev.mikoto2000.rei.chatgpt.PlanClient.Input(
                                "user", "{\"sources\":[]}")),
                        java.time.Duration.ofSeconds(3),
                        4096,
                        4096,
                        () -> false,
                        () -> {}))
                .isInstanceOf(IllegalStateException.class);
          }
          org.assertj.core.api.Assertions.assertThatThrownBy(
                  () -> ownership.requireLegacy(account.billingScope()))
              .isInstanceOf(IllegalStateException.class);
          return;
        }
        var notices = new CopyOnWriteArrayList<String>();
        var storage = new StorageObjectRegistry(root.resolve("data"));
        var firstDelivery =
            new PlanDelegationNotices(
                storage,
                event -> {
                  notices.add(event.id());
                  throw new IllegalStateException("simulated delivery interruption");
                },
                clock);
        org.assertj.core.api.Assertions.assertThatThrownBy(firstDelivery::deliver)
            .hasMessage("simulated delivery interruption");
        var recovered = new PlanDelegationNotices(storage, event -> notices.add(event.id()), clock);
        recovered.deliver();
        recovered.deliver();
        assertThat(notices).hasSize(stopped ? 3 : 2);
        assertThat(notices.get(1)).isEqualTo(notices.get(0));
        if (!grouped && !disconnect && !stopped) {
          plan =
              new String[] {
                "plan", "inspect", "--task", "review", "--source", "docs/a.md", "--format", "json"
              };
          var projectId = projects.currentContext().id();
          String standing =
              YAML.replace("external: per-run", "external: standing")
                  .replace(
                      "agents: [{id: inspect",
                      """
                          standing-grants:
                            - id: docs-review
                              scope:
                                subjects: [local-shell, parent-run]
                                projects: [%s]
                                roles: [inspect]
                                agents: [inspect]
                                profiles: [personal]
                                auth-refs: [default]
                                model-modes: [explicit]
                                billing-routes: [fixture-plan]
                                purposes: [review]
                              paths: [docs/**]
                              operations: [dispatch, snapshot-send]
                              expires-at: "%s"
                              limits: {per-activation-attempts: 1, lifetime-attempts: 2}
                      agents: [{id: inspect\
                      """
                          .formatted(projectId, clock.instant().plusSeconds(600)));
          if (durable)
            standing =
                standing.replace(
                    "per-activation-attempts: 1, lifetime-attempts: 2",
                    "per-activation-attempts: 2, lifetime-attempts: 3");
          if (dotMode != null)
            standing =
                standing.replace(
                    "[local-shell, parent-run]",
                    dotMode.equals("wrong") ? "[local-shell, scheduler]" : "[local-shell, dot]");
          if (scheduleMode != null) {
            standing =
                standing.replace(
                    "[local-shell, parent-run]",
                    scheduleMode.equals("wrong")
                        ? "[local-shell, dag]"
                        : "[local-shell, scheduler]");
            if (scheduleMode.equals("lifetime"))
              standing = standing.replace("lifetime-attempts: 3", "lifetime-attempts: 2");
            if (schedulePerformance != null)
              standing =
                  standing.replace(
                      "lifetime-attempts: 3",
                      "lifetime-attempts: " + schedulePerformance.requiredPlanSlots());
          }
          if (goalMode != null && !"parent-only".equals(goalMode))
            standing = standing.replace("[local-shell, parent-run]", "[local-shell, goal]");
          if ("dot".equals(goalMode))
            standing = standing.replace("[local-shell, goal]", "[local-shell, goal, dot]");
          if ("timer".equals(goalMode))
            standing = standing.replace("[local-shell, goal]", "[local-shell, goal, scheduler]");
          if (dagMode != null && !"parent-only".equals(dagMode)) {
            standing = standing.replace("[local-shell, parent-run]", "[local-shell, dag]");
            if (dagMode.equals("activation"))
              standing =
                  standing.replace("per-activation-attempts: 2", "per-activation-attempts: 1");
            if (dagMode.equals("lifetime"))
              standing = standing.replace("lifetime-attempts: 3", "lifetime-attempts: 2");
          }
          Path secondProject = root.resolve("second");
          if (multi) {
            Files.createDirectories(secondProject.resolve("docs"));
            Files.writeString(secondProject.resolve("docs/b.md"), "only-project-B");
            projects.add(secondProject.toString());
            projects.cd(secondProject.toString());
            String secondId = projects.currentContext().id();
            assertThat(secondId).isNotEqualTo(projectId);
            projects.cd(project.toString());
            projects.selectSession("test-shell");
            String block =
                standing.substring(
                    standing.indexOf("      - id: docs-review"),
                    standing.indexOf("agents: [{id: inspect"));
            standing =
                standing
                    .replace("paths: [docs/**]}", "paths: [docs/a.md, docs/b.md]}")
                    .replace(
                        block,
                        block.replace("docs/**", "docs/a.md")
                            + block
                                .replace("docs-review", "other-grant")
                                .replace(projectId, secondId)
                                .replace("[review]", "[audit]")
                                .replace("[inspect]", "[audit]")
                                .replace("docs/**", "docs/b.md"))
                    .replace(
                        "roles: [{id: inspect",
                        "roles: [{id: audit, name: Audit, system-prompt: Audit sources}, {id: inspect")
                    .replace(
                        "agents: [{id: inspect",
                        "agents: [{id: audit, role: audit, policy: docs, backend: {default: personal}}, {id: inspect");
          }
          if (mixed) {
            standing =
                standing
                    .replace(
                        "roles: [{id: audit",
                        "roles: [{id: local-role, name: Local, system-prompt: Review}, {id: audit")
                    .replace(
                        "profiles:\n",
                        "profiles:\n  - {id: nearby, type: rei, settings: {connection-ref: loopback}, model: {mode: backend-default}}\n")
                    .replace(
                        "policies:\n",
                        "policies:\n  - {id: nearby, access: {data-mode: local-only, tool-allow: []}}\n");
          }
          if (mixed)
            standing =
                standing.replace(
                    "agents: [{id: audit",
                    "agents: [{id: near, role: local-role, policy: nearby, backend: {default: nearby}}, {id: audit");
          if ("groups".equals(goalMode)) {
            standing =
                standing
                    .replace(
                        "system-prompt: Review sources",
                        "system-prompt: Review sources, limits: {max-repairs: 1}")
                    .replace(
                        "paths: [docs/a.md, docs/b.md]", "paths: [docs/a.md, docs/b.md, docs/c.md]")
                    .replace("paths: [docs/a.md]", "paths: [docs/a.md, docs/c.md]");
          }
          Files.writeString(
              configDir.resolve("plan.yaml"),
              standing.replace(
                  "role: inspect, policy: docs", "role: inspect, auto-select: true, policy: docs"));
          assertThat(shell.execute("config", "reload")).as(output.toString()).isZero();
          assertThat(shell.execute(plan)).isEqualTo(3);
          if (multi) {
            json(shell, output, 4, "grant", "compare", "docs-review");
            json(shell, output, 4, "grant", "apply", "docs-review");
            int fixtureCeiling =
                schedulePerformance == null
                    ? 5
                    : Math.max(5, schedulePerformance.requiredPlanSlots());
            int fixtureExecutionLimit = Math.max(9, fixtureCeiling);
            var manager =
                new java.util.concurrent.atomic.AtomicReference<>(
                    new PlanShellExecution.GrantManager("separate-admin", fixtureCeiling));
            fixedPlans.installGrantReviewer((owner, scope) -> manager.get());
            json(
                shell,
                output,
                5,
                "grant",
                "review",
                "docs-review",
                "--expect",
                json(shell, output, 0, "grant", "compare", "docs-review").path("config").asString(),
                "--serial",
                "0",
                "--kind",
                "independent",
                "--reason",
                "missing-policy");
            fixedPlans.publishGrantPolicy(account.billingScope(), 1, fixtureExecutionLimit);
            authorizePurpose(shell, output, approval, "docs-review");
            if (schedulePerformance != null) {
              schedulePerformance.seedHistory(
                  db,
                  account.billingScope(),
                  account.registration(),
                  clock,
                  rows -> appendSchedulerGrantHistory(shell, output, rows));
            }
            projects.cd(secondProject.toString());
            projects.selectSession("second-shell");
            authorizePurpose(shell, output, approval, "other-grant");
            var limits = json(shell, output, 0, "grant", "compare", "other-grant");
            assertThat(limits.path("maximum").asInt()).isEqualTo(fixtureCeiling);
            assertThat(limits.path("executionLimit").asInt()).isEqualTo(fixtureExecutionLimit);
            assertThat(limits.path("effectiveCeiling").asInt()).isEqualTo(fixtureCeiling);
            if (!renewPurpose) {
              manager.set(null);
              json(shell, output, 3, "grant", "compare", "other-grant");
            }
            json(shell, output, 0, "grant", "list");
            assertThat(output.toString())
                .contains("other-grant", "multi")
                .doesNotContain("docs-review", "docs/a.md");
            projects.cd(project.toString());
            projects.selectSession("test-shell");
            Files.writeString(project.resolve("docs/b.md"), "wrong");
            assertThat(
                    shell.execute("plan", "inspect", "--task", "review", "--source", "docs/b.md"))
                .isNotZero();
            assertThat(wire).hasSize(1);
          } else {
            output.getBuffer().setLength(0);
            assertThat(shell.execute("grant", "apply", "docs-review", "--format", "json"))
                .as(output.toString())
                .isZero();
            String grantApproval =
                JSON.readTree(output.toString()).path("data").path("approval").asString();
            assertThat(new CommandLine(approval).execute("approve", grantApproval)).isZero();
            assertThat(shell.execute("grant", "apply", "docs-review")).isZero();
          }
          Files.writeString(source, "original");
          output.getBuffer().setLength(0);
          assertThat(shell.execute(plan)).as(output.toString()).isZero();
          String grantedId = JSON.readTree(output.toString()).path("data").path("plan").asString();
          assertThat(shell.execute("run", "--plan", grantedId)).as(output.toString()).isZero();
          assertThat(wire).hasSize(2);
          var parent =
              new dev.mikoto2000.rei.core.chat.AgentRunContext(
                  "parent", "test-shell", project, projectId);
          var expired = new java.util.concurrent.atomic.AtomicBoolean();
          var parentRun =
              new dev.mikoto2000.rei.core.stagnation.RunExecutionContext(
                  "parent",
                  new dev.mikoto2000.rei.llm.OutputLimitRunBudget(0, useParentModel ? 4 : 2),
                  new dev.mikoto2000.rei.core.stagnation.ProgressEvaluator(project),
                  new AgentEventFactory(clock),
                  event -> {}) {
                @Override
                public void checkActive() {
                  super.checkActive();
                  // Read only committed stages. Never wait for a stop inside the handoff lock.
                  if (lostAt != null && (expired.get() || lostAt.equals(persistedStage(db)))) {
                    expired.set(true);
                    throw new java.util.concurrent.CancellationException("parent expired");
                  }
                }
              };
          parentRun.setRunContext(parent);
          var parentQuota = parentRun.sharedLlmReservation();
          var input =
              new dev.mikoto2000.rei.toolcontract.StandingPlanDispatch.Input(
                  "inspect",
                  "review",
                  "default",
                  "allowed",
                  List.of("docs/a.md"),
                  "{\"checked\":true}");
          org.assertj.core.api.Assertions.assertThatThrownBy(
                  () -> fixedPlans.dispatch(parent, parentQuota, parentRun::checkActive, input))
              .isInstanceOf(IllegalArgumentException.class);
          if (dotPerformance != null) {
            dotPerformance.host(
                root,
                db,
                parent,
                boot -> fixedPlans.dot(parent, boot, input),
                () -> wire.size() - 2,
                true);
            return;
          }
          if (dotMode != null) {
            dev.mikoto2000.rei.dot.DotJobFixture.exercise(
                root,
                db,
                parent,
                boot -> fixedPlans.dot(parent, boot, input),
                () -> wire.size() - 2,
                dotMode,
                true,
                onReceipt,
                () -> fixedPlans.publishGrantPolicy(account.billingScope(), 2, 1));
            return;
          }
          if (schedulePerformance != null) {
            try (var fixtureHttp =
                java.net.http.HttpClient.newBuilder()
                    .proxy(java.net.ProxySelector.of(null))
                    .connectTimeout(java.time.Duration.ofSeconds(2))
                    .build()) {
              var request =
                  java.net.http.HttpRequest.newBuilder(
                          java.net.URI.create(
                              "http://127.0.0.1:"
                                  + server.getAddress().getPort()
                                  + "/perf701-control"))
                      .timeout(java.time.Duration.ofSeconds(3))
                      .build();
              schedulePerformance.ordinaryStimulus(() -> {
                try {
                  var response =
                      fixtureHttp.send(
                          request, java.net.http.HttpResponse.BodyHandlers.ofByteArray());
                  assertThat(response.statusCode()).isEqualTo(200);
                  assertThat(response.body()).isEqualTo(perfBody.get());
                } catch (java.io.IOException failure) {
                  throw new java.io.UncheckedIOException(failure);
                } catch (InterruptedException failure) {
                  Thread.currentThread().interrupt();
                  throw new IllegalStateException(failure);
                }
              });
              schedulePerformance.run(
                  root,
                  db,
                  parent,
                  (reviewOwner, boot) -> fixedPlans.scheduled(reviewOwner, boot, input),
                  wire::size);
            }
            return;
          }
          if (scheduleMode != null) {
            try (var timers = new dev.mikoto2000.rei.temporal.ScheduleFixture(root, db, parent)) {
              timers.http(
                  fixedPlans,
                  input,
                  source,
                  wire,
                  onReceipt,
                  scheduleMode,
                  () -> fixedPlans.publishGrantPolicy(account.billingScope(), 2, 1),
                  () ->
                      json(
                          shell,
                          output,
                          0,
                          "grant",
                          "revoke",
                          "docs-review",
                          "--expect",
                          json(shell, output, 0, "grant", "list").get(0).path("config").asString(),
                          "--grant-revision",
                          "1"));
            }
            return;
          }
          if (dagMode != null) {
            if (dagMode.equals("policy"))
              fixedPlans.publishGrantPolicy(account.billingScope(), 2, 1);
            if (dagMode.equals("last")) fixedPlans.publishGrantPolicy(account.billingScope(), 2, 3);
            try (var fixture = new DagFixture(root, db, parentRun)) {
              var spec =
                  new dev.mikoto2000.rei.subagent.SubAgentDagSpec(
                      List.of(
                          dagMode.equals("mixed-order")
                              ? DagFixture.node("a", "inspect", "review", "b")
                              : DagFixture.node("a", "inspect", "review"),
                          DagFixture.node("b", mixed ? "near" : "inspect", "review")),
                      dev.mikoto2000.rei.subagent.SubAgentDagSpec.FailurePolicy
                          .CONTINUE_INDEPENDENT,
                      2);
              var graph =
                  fixture.graphs.select(
                      parentRun,
                      spec,
                      "task",
                      fixture.boot,
                      administration,
                      fixedPlans,
                      mixed ? Map.of("a", input) : Map.of("a", input, "b", input),
                      () -> {});
              if (dagMode.equals("stop")) onReceipt.set(parentRun::cancel);
              var result = graph.execute();
              int issued = java.util.Set.of("policy", "parent-only").contains(dagMode) ? 0 : 1;
              int accepted =
                  java.util.Set.of("disconnect", "mixed-lost", "stop").contains(dagMode)
                      ? 0
                      : issued;
              if (mixed) accepted++;
              assertThat(wire).as(dagMode).hasSize(2 + issued);
              if (dagMode.equals("mixed-order")) {
                assertThat(result.progress().nodes().get("a").required())
                    .containsEntry("b", result.progress().nodes().get("b").digest());
                assertThat(wire.get(2))
                    .doesNotContain(
                        "LOCAL-ONLY-716",
                        "Dependency digests",
                        result.progress().nodes().get("b").digest());
              }
              assertThat(graph.execute()).isEqualTo(result);
              assertThat(wire).hasSize(2 + issued);
              assertThat(
                      fixture.count(
                          "SELECT count(*) FROM delegation_grant_debits d JOIN delegation_parent_admissions p ON d.attempt_id=p.attempt AND d.activation=p.root WHERE p.path='dag'"))
                  .isEqualTo(issued);
              assertThat(
                      fixture.count(
                          "SELECT count(*) FROM delegation_operations o JOIN delegation_parent_admissions p ON o.attempt_id=p.attempt WHERE p.path='dag'"))
                  .isEqualTo(issued);
              assertThat(
                      fixture.count(
                          "SELECT count(*) FROM delegation_parent_admissions WHERE path='dag' AND adopted=1 AND version=1"))
                  .isEqualTo(accepted);
              assertThat(
                      result.nodes().stream().filter(n -> n.status().equals("COMPLETED")).count())
                  .isEqualTo(accepted);
              assertThat(fixture.memory.get(parent, result.graphId()).consumedCalls())
                  .isEqualTo(issued + (mixed ? 1 : 0));
              if (mixed)
                assertThat(
                        fixture.count(
                            "SELECT count(*) FROM delegation_parent_admissions WHERE local_calls=1 AND adopted=1"))
                    .isOne();
              if (dagMode.equals("mixed-order")) {
                assertThat(result.integrity()).isEqualTo("MATCHED");
                var observation =
                    fixture.db.read(c -> {
                      try (var st = c.createStatement();
                          var row =
                              st.executeQuery(
                                  """
                                  SELECT o.id,o.attempt_id,o.epoch,o.result_ref,a.project,a.session,a.principal,a.worker
                                  FROM delegation_operations o JOIN delegation_attempts a ON a.id=o.attempt_id
                                  JOIN delegation_parent_admissions p ON p.attempt=a.id
                                  WHERE p.path='dag' AND p.adopted=1 AND o.observed_tokens IS NULL
                                  """)) {
                        assertThat(row.next()).isTrue();
                        var lease =
                            new SqliteDelegationLedger.Lease(
                                new SqliteDelegationLedger.Scope(
                                    row.getString(5), row.getString(6), row.getString(7)),
                                row.getString(2),
                                row.getString(8),
                                row.getLong(3));
                        String operation = row.getString(1);
                        String reference = row.getString(4);
                        return (Runnable)
                            () ->
                                new SqliteDelegationLedger(fixture.db)
                                    .observeTerminal(
                                        lease, operation, reference, 23L, java.time.Instant.now());
                      }
                    });
                observation.run();
                observation.run();
                assertThat(
                        fixture.count(
                            "SELECT sum(observed_tokens) FROM delegation_operations WHERE attempt_id IN (SELECT attempt FROM delegation_parent_admissions WHERE path='dag')"))
                    .isEqualTo(23);
                assertThat(graph.execute().integrity()).as("late usage").isEqualTo("MATCHED");
                fixture
                    .c
                    .sql("UPDATE checkpoint_parent_commands SET slot='foreign' WHERE call_id='a'")
                    .update();
                assertThat(graph.execute().integrity()).isEqualTo("INCONSISTENT");
                output.getBuffer().setLength(0);
                assertThat(
                        shell.execute(
                            "activation", "show", result.progress().root(), "--format", "json"))
                    .as(output.toString())
                    .isZero();
                assertThat(
                        JSON.readTree(output.toString())
                            .path("data")
                            .path("admissionIntegrity")
                            .asString())
                    .isEqualTo("INCONSISTENT");
                assertThat(wire).hasSize(2 + issued);
                fixture
                    .c
                    .sql(
                        "UPDATE checkpoint_parent_commands SET slot='dag/v1/0/a' WHERE call_id='a'")
                    .update();
                assertThat(graph.execute().integrity()).isEqualTo("MATCHED");
                fixture.db.transaction(c -> {
                  try (var st = c.createStatement()) {
                    assertThat(
                            st.executeUpdate(
                                """
                                UPDATE delegation_operations SET validated_ref=NULL WHERE attempt_id IN
                                (SELECT attempt FROM delegation_parent_admissions WHERE path='dag' AND adopted=1)
                                """))
                        .isOne();
                    return null;
                  }
                });
                assertThat(graph.execute().integrity()).isEqualTo("INCONSISTENT");
                assertThat(wire).hasSize(2 + issued);
              }
              if (dagMode.equals("disconnect"))
                assertThat(
                        fixture.count(
                            "SELECT count(*) FROM delegation_operations WHERE state='POSSIBLE'"))
                    .isOne();
            }
            return;
          }
          if (goalMode != null) {
            var beans = new org.springframework.beans.factory.support.DefaultListableBeanFactory();
            beans.registerSingleton("standingPlanDispatch", fixedPlans);
            var tools = new dev.mikoto2000.rei.subagent.SubAgentTools(null, null);
            tools.standingPlanDispatch(
                beans.getBeanProvider(dev.mikoto2000.rei.toolcontract.StandingPlanDispatch.class));
            boolean groups = goalMode.equals("groups");
            if (groups) {
              Files.writeString(project.resolve("docs/a.md"), "original" + "a ".repeat(17000));
              Files.writeString(project.resolve("docs/c.md"), "original" + "c ".repeat(17000));
            }
            String arguments =
                JSON.writeValueAsString(
                    Map.of(
                        "agent",
                        "inspect",
                        "task",
                        "review",
                        "backendId",
                        "chatgpt-plan",
                        "sourceRefs",
                        groups ? List.of("docs/a.md", "docs/c.md") : input.sources(),
                        "accountRef",
                        "default",
                        "modelId",
                        "allowed",
                        "expectedOutput",
                        input.expected()));
            if (goalMode.equals("policy"))
              fixedPlans.publishGrantPolicy(account.billingScope(), 2, 1);
            if (goalMode.equals("last") || goalMode.equals("timer") || goalMode.equals("dot"))
              fixedPlans.publishGrantPolicy(account.billingScope(), 2, 3);
            var expiredGoal = new java.util.concurrent.atomic.AtomicBoolean();
            dev.mikoto2000.rei.core.chat.GoalParentFixture.dispatch(
                root,
                db,
                tools,
                parent,
                arguments,
                goalMode,
                onReceipt,
                () -> {
                  if (expiredGoal.get() || goalMode.equals(persistedStage(db))) {
                    expiredGoal.set(true);
                    throw new IllegalStateException("Goal policy expired");
                  }
                },
                (memory, boot) -> {
                  if (goalMode.equals("dot")) {
                    var dot =
                        dev.mikoto2000.rei.dot.DotJobFixture.competitor(
                            root, db, parent, memory, boot, fixedPlans.dot(parent, boot, input));
                    onReceipt.set(() -> {
                      onReceipt.set(() -> {});
                      dot.run();
                    });
                  }
                  if (goalMode.equals("timer")) {
                    var timer =
                        dev.mikoto2000.rei.temporal.ScheduleFixture.competitor(
                            db, parent, memory, boot, fixedPlans.scheduled(parent, boot, input));
                    onReceipt.set(() -> {
                      onReceipt.set(() -> {});
                      timer.run();
                    });
                  }
                });
            boolean goalSent =
                !java.util.Set.of("parent-only", "policy", "PREPARED", "ACTIVE", "POSSIBLE")
                    .contains(goalMode);
            boolean goalClaimed = goalSent || goalMode.equals("POSSIBLE");
            boolean delivered =
                java.util.Set.of("ok", "last", "groups", "unmet", "timer", "dot")
                    .contains(goalMode);
            boolean adopted = delivered || goalMode.equals("SAVED");
            assertThat(expiredGoal.get()).isEqualTo(Character.isUpperCase(goalMode.charAt(0)));
            assertThat(wire).hasSize(groups ? 5 : goalSent ? 3 : 2);
            if (groups) {
              assertThat(wire.get(2)).contains("docs/a.md").doesNotContain("docs/c.md");
              assertThat(wire.get(3)).contains("docs/a.md").doesNotContain("docs/c.md");
              assertThat(wire.get(4)).contains("docs/c.md").doesNotContain("docs/a.md");
            }
            var goalOwner =
                org.springframework.jdbc.core.simple.JdbcClient.create(
                        new DriverManagerDataSource(
                            "jdbc:sqlite:" + root.resolve("goal-memory.db")))
                    .sql("SELECT root FROM goal_delegation_origins ORDER BY rowid LIMIT 1")
                    .query(String.class)
                    .single();
            var diagnostic = json(shell, output, 0, "activation", "show", goalOwner);
            assertThat(diagnostic.path("stopFence").asString()).isEqualTo("COMMITTED");
            if (goalClaimed) {
              var child = diagnostic.path("children").get(0);
              assertThat(child.path("caller").asString()).isEqualTo("goal");
              assertThat(child.path("grantRevision").asString()).isNotBlank();
              if (goalMode.equals("disconnect"))
                assertThat(child.path("unconfirmedExternal").asInt()).isOne();
            }
            db.read(c -> {
              try (var statement = c.createStatement();
                  var rows =
                      statement.executeQuery(
                          """
                          SELECT count(DISTINCT p.receipt),count(DISTINCT d.attempt_id),count(o.id),max(p.adopted),max(p.version),
                          sum(o.state='POSSIBLE'),sum(o.observed_tokens),max(o.id)
                          FROM delegation_parent_admissions p LEFT JOIN delegation_grant_debits d ON p.attempt=d.attempt_id AND d.activation=p.root
                          LEFT JOIN delegation_operations o ON o.attempt_id=p.attempt WHERE p.path='goal'
                          """)) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getInt(1)).isLessThanOrEqualTo(goalMode.equals("last") ? 2 : 1);
                assertThat(rows.getInt(2)).isEqualTo(goalClaimed ? 1 : 0);
                assertThat(rows.getInt(3)).isEqualTo(groups ? 3 : goalClaimed ? 1 : 0);
                if (groups) assertThat(rows.getInt(7)).isEqualTo(102);
                assertThat(rows.getInt(4)).isEqualTo(adopted ? 1 : 0);
                assertThat(rows.getInt(5)).isEqualTo(adopted ? 1 : 0);
                if (goalMode.equals("disconnect")) assertThat(rows.getInt(6)).isOne();
                if (goalMode.equals("ok")) assertThat(rows.getInt(7)).isEqualTo(34);
                if (goalSent)
                  try (var paths = Files.walk(root.resolve("credentials/delegation-witnesses"))) {
                    assertThat(paths.map(p -> p.getFileName().toString()).toList())
                        .contains("op-" + rows.getString(8));
                  }
              }
              return null;
            });
            return;
          }
          String activationId = null;
          try (var runScope = dev.mikoto2000.rei.core.chat.AgentRunScope.open(parent)) {
            org.assertj.core.api.Assertions.assertThatThrownBy(
                    () -> fixedPlans.grants(parent, "apply", "docs-review", null))
                .isInstanceOf(IllegalArgumentException.class);
            var beans = new org.springframework.beans.factory.support.DefaultListableBeanFactory();
            beans.registerSingleton("standingPlanDispatch", fixedPlans);
            var tools = new dev.mikoto2000.rei.subagent.SubAgentTools(null, null);
            tools.standingPlanDispatch(
                beans.getBeanProvider(dev.mikoto2000.rei.toolcontract.StandingPlanDispatch.class));
            if (durable) {
              var args =
                  JSON.writeValueAsString(
                      Map.of(
                          "agent",
                          "inspect",
                          "task",
                          "review",
                          "backendId",
                          "chatgpt-plan",
                          "sourceRefs",
                          input.sources(),
                          "accountRef",
                          "default",
                          "modelId",
                          "allowed",
                          "expectedOutput",
                          input.expected()));
              if (lostAt != null) {
                org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> ParentFixture.dispatch(root, db, tools, parentRun, args))
                    .isInstanceOf(RuntimeException.class);
                assertThat(expired).isTrue();
                recoverStopped(root, db);
                assertThat(wire)
                    .hasSize(
                        java.util.Set.of("TERMINAL", "COMPLETE", "SAVED").contains(lostAt) ? 3 : 2);
                return;
              }
              if (cancelAfterSend) {
                onReceipt.set(parentRun::cancel);
                org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> ParentFixture.dispatch(root, db, tools, parentRun, args))
                    .isInstanceOf(RuntimeException.class);
                assertThat(wire).hasSize(3);
                int held =
                    db.read(c -> {
                      try (var q = c.createStatement();
                          var row =
                              q.executeQuery(
                                  """
                                  SELECT count(*) FROM delegation_parent_roots r JOIN delegation_parent_admissions a USING(root)
                                  JOIN delegation_grant_debits d ON d.attempt_id=a.attempt AND d.activation=a.root
                                  JOIN delegation_operations o ON o.attempt_id=a.attempt
                                  WHERE r.state='CLOSED' AND a.adopted=0 AND a.version=0 AND o.validated_ref IS NULL
                                  """)) {
                        row.next();
                        return row.getInt(1);
                      }
                    });
                assertThat(held).isOne();
                return;
              }
              String parentId =
                  ParentFixture.dispatch(root, db, tools, parentRun, args, useParentModel);
              assertThat(parentQuota.remaining()).isZero();
              assertThat(wire).hasSize(4);
              int debits =
                  db.read(c -> {
                    try (var st =
                        c.prepareStatement(
                            """
                            SELECT count(DISTINCT child),count(*),count(DISTINCT p.attempt),sum(o.observed_tokens),
                              sum(o.state='POSSIBLE'), sum(p.adopted),count(DISTINCT o.id),group_concat(o.id)
                            FROM delegation_parent_admissions p JOIN delegation_grant_debits d ON p.attempt=d.attempt_id
                            JOIN delegation_shell_activations a ON a.run=p.child AND a.attempt=p.attempt
                            JOIN delegation_operations o ON o.attempt_id=p.attempt
                            WHERE p.root=? AND d.activation=p.root AND a.reserved=1 AND p.version=1 AND o.validated_ref IS NOT NULL
                            """)) {
                      st.setString(1, parentId);
                      try (var row = st.executeQuery()) {
                        assertThat(row.next()).isTrue();
                        assertThat(row.getInt(2)).isEqualTo(2);
                        assertThat(row.getInt(3)).isEqualTo(2);
                        assertThat(row.getInt(4)).isEqualTo(68);
                        assertThat(row.getInt(5)).isZero();
                        assertThat(row.getInt(6)).isEqualTo(2);
                        assertThat(row.getInt(7)).isEqualTo(2);
                        try (var paths =
                            Files.walk(root.resolve("credentials/delegation-witnesses"))) {
                          var names =
                              paths
                                  .filter(Files::isRegularFile)
                                  .map(path -> path.getFileName().toString())
                                  .toList();
                          for (var operation : row.getString(8).split(","))
                            assertThat(names).contains("op-" + operation);
                        } catch (java.io.IOException failed) {
                          throw new java.io.UncheckedIOException(failed);
                        }
                        return row.getInt(1);
                      }
                    }
                  });
              assertThat(debits).isEqualTo(2);
              assertThat(
                      (int)
                          db.read(c -> {
                            try (var q = c.createStatement();
                                var r =
                                    q.executeQuery(
                                        """
                                        SELECT count(*) FROM delegation_grant_uses u JOIN delegation_grant_versions v USING(lineage,revision)
                                        JOIN delegation_grant_debits d ON d.attempt_id=u.attempt AND d.activation=u.activation
                                        JOIN delegation_grants g ON g.lineage=v.lineage AND g.decision=v.decision
                                        """)) {
                              return r.getInt(1);
                            }
                          }))
                  .isEqualTo(3);
              activationId = parentId;
            } else {
              var context =
                  new org.springframework.ai.chat.model.ToolContext(
                      Map.of(
                          dev.mikoto2000.rei.core.stagnation.RunExecutionContext.KEY, parentRun));
              tools.delegateTask(
                  input.agent(),
                  input.task(),
                  null,
                  "chatgpt-plan",
                  input.account(),
                  input.model(),
                  input.sources(),
                  List.of(),
                  List.of(),
                  input.expected(),
                  context);
            }
          }
          if (durable) {
            output.getBuffer().setLength(0);
            assertThat(shell.execute("activation", "show", activationId, "--format", "json"))
                .as(output.toString())
                .isZero();
            var diagnostic = JSON.readTree(output.toString()).path("data");
            assertThat(diagnostic.path("state").asString()).isEqualTo("CLOSED");
            assertThat(diagnostic.path("children").size()).isEqualTo(2);
            var first = diagnostic.path("children").get(0);
            assertThat(first.path("version").asInt()).isOne();
            assertThat(first.path("unconfirmedExternal").asInt()).isZero();
            assertThat(shell.execute("activation", "show", first.path("receipt").asString()))
                .isZero();
            assertThat(shell.execute("activation", "show", "missing")).isNotZero();
            assertThat(wire).hasSize(4);
            if (multi) {
              var a = json(shell, output, 0, "grant", "list", "--activation", activationId).get(0);
              assertThat(a.path("activationConsumed").asInt()).isEqualTo(2);
              assertThat(a.path("record").path("consumed").asInt()).isEqualTo(3);
              fixedPlans.publishGrantPolicy(account.billingScope(), 2, 3);
              var reduced = json(shell, output, 0, "grant", "list").get(0);
              assertThat(reduced.path("overLimit").asBoolean()).isTrue();
              fixedPlans.publishGrantPolicy(account.billingScope(), 3, 9);
              assertThat(
                      json(shell, output, 0, "grant", "list")
                          .get(0)
                          .path("effectiveCeiling")
                          .asInt())
                  .isEqualTo(5);
              json(
                  shell,
                  output,
                  6,
                  "grant",
                  "revoke",
                  "docs-review",
                  "--expect",
                  a.path("config").asString(),
                  "--grant-revision",
                  "0");
              json(
                  shell,
                  output,
                  0,
                  "grant",
                  "revoke",
                  "docs-review",
                  "--expect",
                  a.path("config").asString(),
                  "--grant-revision",
                  "1");
              if (renewPurpose) {
                var file = configDir.resolve("plan.yaml");
                String earlier = Files.readString(file);
                Files.writeString(file, YAML);
                assertThat(shell.execute("config", "reload")).isZero();
                assertThat(json(shell, output, 0, "grant", "list").get(0).path("state").asString())
                    .isEqualTo("REVOKED");
                String recreated =
                    earlier
                        .replace("docs-review", "renamed")
                        .replace("personal", "replaced")
                        .replace("purposes: [review]", "purposes: [revision]");
                Files.writeString(file, recreated);
                assertThat(shell.execute("config", "reload")).isZero();
                String[] args = {"plan", "inspect", "--task", "revision", "--source", "docs/a.md"};
                json(shell, output, 3, args);
                var comp = json(shell, output, 0, "grant", "compare", "renamed");
                String configRevision = comp.path("config").asString();
                var change =
                    json(
                        shell,
                        output,
                        0,
                        "grant",
                        "review",
                        "renamed",
                        "--expect",
                        configRevision,
                        "--kind",
                        "continue",
                        "--purpose",
                        a.path("purpose").asString(),
                        "--grant-revision",
                        "1",
                        "--reason",
                        "same-business-new-name",
                        "--serial",
                        comp.path("serial").asString());
                String[] update = {
                  "grant",
                  "apply",
                  "renamed",
                  "--expect",
                  configRevision,
                  "--review",
                  change.path("receipt").asString()
                };
                var pending = json(shell, output, 0, update);
                assertThat(
                        new CommandLine(approval)
                            .execute("approve", pending.path("approval").asString()))
                    .isZero();
                json(shell, output, 0, update);
                var active = json(shell, output, 0, "grant", "list").get(0);
                assertThat(active.path("purpose")).isEqualTo(a.path("purpose"));
                assertThat(active.path("lineage")).isEqualTo(a.path("lineage"));
                assertThat(active.path("revision").asInt()).isEqualTo(2);
                assertThat(active.path("aliases").size()).isEqualTo(2);
                assertThat(active.path("lifetimeRemaining").asInt()).isZero();
                String attempt = json(shell, output, 0, args).path("plan").asString();
                json(shell, output, 3, "run", "--plan", attempt);
                json(shell, output, 4, "grant", "split", "renamed");
                json(shell, output, 4, "grant", "merge", "renamed");
                Files.writeString(file, YAML);
                assertThat(shell.execute("config", "reload")).isZero();
                Files.writeString(file, recreated);
                assertThat(shell.execute("config", "reload")).isZero();
                json(shell, output, 3, args);
                json(shell, output, 6, update);
                assertThat(wire).hasSize(4);
                return;
              }
              projects.cd(secondProject.toString());
              projects.selectSession("second-shell");
              var b = json(shell, output, 0, "grant", "list").get(0);
              assertThat(b.path("record").path("consumed").asInt()).isZero();
              assertThat(b.path("revision").asInt()).isOne();
              String[] audit = {"plan", "audit", "--task", "audit", "--source", "docs/b.md"};
              String bPlan = json(shell, output, 0, audit).path("plan").asString();
              assertThat(shell.execute("run", "--plan", bPlan)).as(output.toString()).isZero();
              String exhausted = json(shell, output, 0, audit).path("plan").asString();
              json(shell, output, 3, "run", "--plan", exhausted);
              assertThat(wire).hasSize(5);
              assertThat(wire.getLast()).contains("only-project-B").doesNotContain("original");
              var status = json(shell, output, 0, "grant", "list").get(0);
              assertThat(status.path("shared").path("spent").asInt()).isEqualTo(5);
              assertThat(status.path("record").path("consumed").asInt()).isEqualTo(1);
            }
            return;
          }
          assertThat(parentQuota.remaining()).isEqualTo(1);
          assertThat(wire).hasSize(3);
          assertThat(wire.get(2)).doesNotContain("Exact expected result conditions");
          output.getBuffer().setLength(0);
          assertThat(shell.execute(plan)).isZero();
          String exhaustedId =
              JSON.readTree(output.toString()).path("data").path("plan").asString();
          assertThat(shell.execute("run", "--plan", exhaustedId)).isNotZero();
          assertThat(wire).hasSize(3);
          Files.writeString(
              configDir.resolve("plan.yaml"), standing.replace("docs-review", "renamed"));
          assertThat(shell.execute("config", "reload")).isZero();
          output.getBuffer().setLength(0);
          assertThat(shell.execute("grant", "apply", "renamed", "--format", "json")).isZero();
          String renewal =
              JSON.readTree(output.toString()).path("data").path("approval").asString();
          assertThat(new CommandLine(approval).execute("approve", renewal)).isZero();
          assertThat(shell.execute("grant", "apply", "renamed")).isZero();
          output.getBuffer().setLength(0);
          assertThat(shell.execute("grant", "list", "--format", "json")).isZero();
          assertThat(
                  JSON.readTree(output.toString())
                      .path("data")
                      .get(0)
                      .path("record")
                      .path("consumed")
                      .asInt())
              .isEqualTo(2);
          output.getBuffer().setLength(0);
          assertThat(shell.execute(plan)).isZero();
          String renamedId = JSON.readTree(output.toString()).path("data").path("plan").asString();
          assertThat(shell.execute("run", "--plan", renamedId)).isNotZero();
          assertThat(wire).hasSize(3);
          var otherOwner =
              dev.mikoto2000.rei.subagent.SubAgentRunner.shellDelegationOwner(
                  "new-run", "other-session", project, projectId);
          org.assertj.core.api.Assertions.assertThatThrownBy(
                  () -> fixedPlans.grants(otherOwner, "apply", "renamed", null))
              .hasStackTraceContaining("Grant revision differs");
          assertThat(shell.execute("safety", "disable", "project", projectId, "--format", "json"))
              .isZero();
          assertThat(shell.execute(plan)).isNotZero();
          output.getBuffer().setLength(0);
          assertThat(shell.execute("safety", "show", "--format", "json")).isZero();
          String safetyRevision =
              JSON.readTree(output.toString()).path("data").path("revision").asString();
          assertThat(shell.execute("safety", "enable", "project", projectId, "--expect", "stale"))
              .isNotZero();
          assertThat(
                  shell.execute(
                      "safety", "enable", "project", projectId, "--expect", safetyRevision))
              .isZero();
          assertThat(shell.execute("run", "--plan", renamedId)).isNotZero();
          assertThat(wire).hasSize(3);
          assertThat(shell.execute("grant", "revoke", "renamed")).isZero();
          assertThat(shell.execute(plan)).isEqualTo(3);
          output.getBuffer().setLength(0);
          assertThat(shell.execute("grant", "apply", "renamed", "--format", "json")).isZero();
          var reopened = JSON.readTree(output.toString()).path("data");
          assertThat(reopened.path("state").asString()).isEqualTo("APPROVAL_REQUIRED");
          assertThat(reopened.path("approval").asString()).isNotEqualTo(renewal);
          assertThat(
                  new CommandLine(approval)
                      .execute("approve", reopened.path("approval").asString()))
              .isZero();
          assertThat(shell.execute("grant", "apply", "renamed")).isZero();
          output.getBuffer().setLength(0);
          assertThat(shell.execute("grant", "list", "--format", "json")).isZero();
          assertThat(
                  JSON.readTree(output.toString())
                      .path("data")
                      .get(0)
                      .path("record")
                      .path("consumed")
                      .asInt())
              .isEqualTo(2);
        }
        if (disconnect) {
          if (!grouped) {
            var witnesses = root.resolve("credentials/delegation-witnesses");
            assertThat(Files.isDirectory(witnesses)).isTrue();
            var restoredDb = new StorageDatabase(restoredRoot);
            assertThat(restoredDb.usePlanCredentialDirectory(root.resolve("credentials"))).isTrue();
            var restoredLedger = new SqliteDelegationLedger(restoredDb);
            var restoredApprovals =
                new ToolApprovalRepository(
                    new DriverManagerDataSource(
                        "jdbc:sqlite:" + restoredRoot.resolve("approvals.db")),
                    clock);
            var scope =
                new SqliteDelegationLedger.Scope(
                    stoppingOwner.projectId(), stoppingOwner.conversationId(), "local-shell");
            var old = restoredLedger.protectedPlan(scope, id);
            var proposal = restoredLedger.inspect(scope, id).orElseThrow();
            var activation = new PlanShellActivations(restoredDb);
            var historical = activation.previous(scope, id);
            var oldOwner =
                dev.mikoto2000.rei.subagent.SubAgentRunner.shellDelegationOwner(
                    stoppingOwner, historical.run());
            assertThat(
                    restoredApprovals
                        .prepareFixed(
                            oldOwner,
                            new dev.mikoto2000.rei.toolcontract.DelegationApprovalPort.Binding(
                                id, proposal.digest(), old.deadline()),
                            historical.approval())
                        .id())
                .isEqualTo(historical.approval());
            assertThat(proposal.operations()).isEmpty();
            var ownerDenied =
                org.assertj.core.api.Assertions.catchThrowable(() -> activation.get(scope, id));
            assertThat(dev.mikoto2000.rei.toolcontract.DelegationProblem.find(ownerDenied).code())
                .isEqualTo(
                    dev.mikoto2000.rei.toolcontract.DelegationProblem.Code.EXECUTION_OWNER_DENIED);
            var routeDenied =
                org.assertj.core.api.Assertions.catchThrowable(() ->
                    activation.activate(
                        account.billingScope(), account.registration(), "fixture-plan"));
            assertThat(dev.mikoto2000.rei.toolcontract.DelegationProblem.find(routeDenied).code())
                .isEqualTo(
                    dev.mikoto2000.rei.toolcontract.DelegationProblem.Code.OWNERSHIP_UNAVAILABLE);
            assertThat(wire).hasSize(sent);
          }
          output.getBuffer().setLength(0);
          assertThat(shell.execute(plan)).isEqualTo(6);
          output.getBuffer().setLength(0);
          assertThat(shell.execute("budget", "usage", id, "--format", "json")).isZero();
          assertThat(JSON.readTree(output.toString()).path("data").path("unknownUsage").asInt())
              .isEqualTo(1);
          String until = clock.instant().plusSeconds(600).toString();
          for (String action : List.of("release-hold", "add-budget", "add-parallel")) {
            var args =
                new java.util.ArrayList<>(
                    List.of(
                        "budget",
                        action,
                        id,
                        "--reason",
                        "operator reconciliation",
                        "--format",
                        "json"));
            if (!action.equals("release-hold"))
              args.addAll(List.of("--limit", "1", "--until", until));
            if (action.equals("add-budget")) args.addAll(List.of("--unit", "llm-calls"));
            output.getBuffer().setLength(0);
            assertThat(shell.execute(args.toArray(String[]::new))).as(output.toString()).isZero();
            var request = JSON.readTree(output.toString()).path("data");
            assertThat(request.path("state").asString()).isEqualTo("APPROVAL_REQUIRED");
            assertThat(
                    new CommandLine(approval)
                        .execute("approve", request.path("approval").asString()))
                .isZero();
            output.getBuffer().setLength(0);
            assertThat(shell.execute(args.toArray(String[]::new))).isZero();
            assertThat(JSON.readTree(output.toString()).path("data").path("state").asString())
                .isEqualTo("APPLIED");
            assertThat(shell.execute(args.toArray(String[]::new))).isZero();
          }
          output.getBuffer().setLength(0);
          assertThat(shell.execute("budget", "holds", id, "--format", "json")).isZero();
          var holds = JSON.readTree(output.toString()).path("data");
          assertThat(holds.path("holdReleased").asBoolean()).isTrue();
          assertThat(shell.execute(plan)).isZero();
          assertThat(wire).hasSize(sent);
          assertThat(holds.path("unconfirmedExternal").asInt()).isEqualTo(1);
          assertThat(holds.path("unknownUsage").asInt()).isEqualTo(1);
          output.getBuffer().setLength(0);
          assertThat(shell.execute("attempt", "run-again", id, "--format", "json"))
              .as(output.toString())
              .isZero();
          var retry = JSON.readTree(output.toString()).path("data");
          var newId = retry.path("plan").asString();
          assertThat(newId).isNotEqualTo(id);
          assertThat(shell.execute("run", "--plan", newId)).isEqualTo(3);
          assertThat(wire).hasSize(sent);
          assertThat(
                  new CommandLine(approval).execute("approve", retry.path("approval").asString()))
              .isZero();
          assertThat(shell.execute("run", "--plan", newId)).as(output.toString()).isEqualTo(6);
          assertThat(wire).hasSize(sent + 1);
          assertThat(wire.get(sent)).isEqualTo(wire.get(sent - 1));
          if (grouped) assertThat(wire.get(sent)).doesNotContain("docs/a.md");
          assertThat(shell.execute("run", "--plan", id)).isEqualTo(6);
          assertThat(shell.execute("run", "--plan", newId)).isEqualTo(6);
          assertThat(wire).hasSize(sent + 1);
          assertThat(shell.execute("backend", "route", "rollback", "personal")).isEqualTo(6);
          assertThat(
                  org.assertj.core.api.Assertions.catchThrowable(
                      () -> ownership.requireLegacy(account.billingScope())))
              .isNotNull();
        } else if (grouped) {
          assertThat(shell.execute("backend", "route", "suspend", "personal")).isZero();
          assertThat(shell.execute(plan)).isNotZero();
          assertThat(shell.execute("backend", "route", "rollback", "personal")).isZero();
          ownership.requireLegacy(account.billingScope());
          assertThat(shell.execute("backend", "route", "activate", "personal")).isNotZero();
        }
      }
    } finally {
      server.stop(0);
    }
  }

  private static Map<String, Object> review(tools.jackson.databind.JsonNode source) {
    return Map.of(
        "conclusion",
        "checked",
        "subagent",
        Map.of(
            "status",
            "SUCCESS",
            "summary",
            "checked",
            "result",
            Map.of("checked", true),
            "warnings",
            List.of()),
        "findings",
        List.of(),
        "proposals",
        List.of(),
        "unverified",
        List.of(),
        "scope",
        List.of(source.path("path").asString()),
        "references",
        List.of(
            Map.of(
                "referenceId",
                source.path("referenceId").asString(),
                "path",
                source.path("path").asString(),
                "quote",
                "docs/b.md".equals(source.path("path").asString())
                        && source.toString().contains("only-project-B")
                    ? "only-project-B"
                    : "original",
                "sha256",
                source.path("sha256").asString())));
  }

  private static Path dbFile(Path directory) {
    return directory.resolve("storage.db");
  }

  private static void backup(Path from, Path to) throws java.sql.SQLException {
    try (var c = java.sql.DriverManager.getConnection("jdbc:sqlite:" + from);
        var sql = c.prepareStatement("VACUUM INTO ?")) {
      sql.setString(1, to.toString());
      sql.execute();
    }
  }
}
