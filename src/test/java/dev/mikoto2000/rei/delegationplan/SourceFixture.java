package dev.mikoto2000.rei.delegationplan;

import static org.assertj.core.api.Assertions.assertThat;

import dev.mikoto2000.rei.chatgpt.PlanAppServerClient;
import dev.mikoto2000.rei.checkpoint.CheckpointProperties;
import dev.mikoto2000.rei.checkpoint.PersistentCheckpointRepository;
import dev.mikoto2000.rei.storage.ParentActivation;
import dev.mikoto2000.rei.storage.ParentBoot;
import dev.mikoto2000.rei.storage.StorageDatabase;
import dev.mikoto2000.rei.tooldelivery.ReadingRun;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

public final class SourceFixture implements SourceDisclosure.Authority, AutoCloseable {
  private final StorageDatabase db;
  private final JdbcClient approvals;
  private String decision;
  private String expected;
  private java.util.concurrent.Callable<String> human;
  private final java.util.concurrent.CompletableFuture<Void> checked =
      new java.util.concurrent.CompletableFuture<>();

  public void onHuman(java.util.concurrent.Callable<String> command) {
    human = command;
  }

  public void received(String frame, String approval) {
    expected = frame;
    decision = approval;
  }

  public void checkHuman() throws Exception {
    if (checked.isDone() || "source-human".equals(mode))
      checked.get(2, java.util.concurrent.TimeUnit.SECONDS);
    if ("source-human".equals(mode)) {
      String saved =
          db.read(c -> {
            try (var q = c.createStatement();
                var r =
                    q.executeQuery(
                        "SELECT body FROM delegation_snapshots s JOIN delegation_host_calls h ON h.frame=s.id||':'||s.digest")) {
              r.next();
              return new String(r.getBytes(1), java.nio.charset.StandardCharsets.UTF_8);
            }
          });
      assertThat(saved).isEqualTo(expected);
    }
  }

  private Runnable stop;
  private Runnable advance;
  private String original;
  private volatile long time;
  private final dev.mikoto2000.rei.testsupport.AdjustableClock adjustable;
  private volatile boolean currentActor = true;
  private volatile boolean shrink;
  private volatile boolean issue = true;
  private volatile long policyMillis = 30000;
  private volatile Instant policyEnd;
  private final java.util.List<String> points = new java.util.concurrent.CopyOnWriteArrayList<>();

  public long nanos() {
    return time;
  }

  public void stopWith(Runnable action, Runnable elapsed, String approval) {
    stop = action;
    advance = elapsed;
    original = approval;
  }

  public void verifyStop() {
    if (mode.equals("source-claim-stop"))
      assertThat(points).contains("claimed").doesNotContain("written");
    if (mode.equals("source-after-stop")) assertThat(points).contains("written");
    if (java.util.Set.of(
            "source-pre-stop", "source-revoke-p", "source-shrink", "source-denied-issue")
        .contains(mode)) assertThat(points).contains("approved").doesNotContain("claimed");
  }

  public void review(
      dev.mikoto2000.rei.storage.SqliteDelegationLedger ledger,
      ReadingRun owner,
      String id,
      java.util.function.Supplier<Object> budget,
      java.util.function.IntSupplier rollback)
      throws Exception {
    boolean forged = mode.equals("source-forge");
    boolean audit = mode.startsWith("source-audit-");
    boolean partial =
        java.util.Set.of("source-only-p", "source-only-d", "source-neither").contains(mode);
    if (!forged && !audit && !partial) return;
    var show = new PlanAttemptAdministration(ledger, adjustable);
    var display = dev.mikoto2000.rei.toolcontract.DelegationAttemptControl.Action.SHOW;
    var action = dev.mikoto2000.rei.toolcontract.DelegationAttemptControl.Action.STOP;
    var scope = PlanDisclosure.scope(owner);
    if (mode.equals("source-audit-prefix")) copyState("restore from");
    if (mode.equals("source-audit-managed")) {
      try (var files = java.nio.file.Files.walk(path)) {
        java.nio.file.Files.delete(
            files
                .filter(x -> x.endsWith("managed") && java.nio.file.Files.isRegularFile(x))
                .findFirst()
                .orElseThrow());
      }
    }
    if (mode.equals("source-audit-pending") || mode.equals("source-audit-done")) {
      try (var files = java.nio.file.Files.list(path.resolve("independent"))) {
        var both =
            files
                .filter(x -> x.toString().endsWith(".pending") || x.toString().endsWith(".done"))
                .toList();
        assertThat(both).hasSize(2);
        for (var file : both)
          if (mode.endsWith("pending") || file.toString().endsWith(".done"))
            java.nio.file.Files.delete(file);
      }
    }
    if (java.util.Set.of("source-audit-disguise", "source-audit-tables", "source-audit-all")
        .contains(mode))
      db.transaction(c -> {
        try (var q = c.createStatement()) {
          q.execute("DELETE FROM delegation_host_events");
          q.execute("DELETE FROM delegation_host_calls");
          if (!mode.endsWith("disguise")) q.execute("DELETE FROM delegation_host_limits");
          if (!mode.endsWith("tables"))
            q.execute("UPDATE delegation_attempts SET plan_ref='app-v1:other'");
          return null;
        }
      });
    if (mode.equals("source-audit-loose")) {
      var session = ledger.appSession(scope, id).orElseThrow();
      long epoch =
          db.read(c -> {
            try (var q = c.createStatement();
                var r = q.executeQuery("SELECT epoch FROM delegation_operations WHERE ordinal=1")) {
              r.next();
              return r.getLong(1);
            }
          });
      var lease =
          new dev.mikoto2000.rei.storage.SqliteDelegationLedger.Lease(scope, id, "other", epoch);
      org.assertj.core.api.Assertions.assertThatThrownBy(
              () -> ledger.appObservation(lease, session.instance(), 900, null, null))
          .isInstanceOf(RuntimeException.class);
    }
    String sqlChange =
        switch (mode) {
          case "source-forge" ->
              "UPDATE delegation_operations SET state='TERMINAL' WHERE ordinal=2";
          case "source-audit-display" ->
              "UPDATE delegation_host_calls SET wait_until='sensitive-untrusted-value'";
          case "source-audit-binding" ->
              "UPDATE delegation_decisions SET target='other' WHERE decision=(SELECT approval FROM delegation_attempts)";
          case "source-audit-result" ->
              "UPDATE delegation_operations SET result_ref=validated_ref WHERE ordinal=1";
          case "source-audit-validated" ->
              "UPDATE delegation_operations SET validated_ref=result_ref WHERE ordinal=1";
          case "source-audit-usage" -> "UPDATE delegation_app_sessions SET observed_tokens=40";
          case "source-audit-state" ->
              "UPDATE delegation_attempts SET state='UNKNOWN',epoch=epoch+1 WHERE id IN (SELECT attempt FROM delegation_host_calls)";
          case "source-audit-history" -> "DELETE FROM delegation_host_events WHERE stage='ADOPTED'";
          case "source-audit-coverage" ->
              "DELETE FROM delegation_host_events WHERE stage='COVERAGE'";
          case "source-audit-frame" ->
              "UPDATE delegation_host_calls SET frame=(SELECT result_ref FROM delegation_operations WHERE ordinal=1)";
          case "source-audit-approval" ->
              "UPDATE delegation_shell_activations SET approval='other'";
          case "source-audit-state-tail" ->
              "DELETE FROM delegation_host_events WHERE seq=(SELECT min(seq) FROM delegation_host_events)";
          case "source-audit-raw-frame" ->
              "UPDATE delegation_host_calls SET frame='sensitive-untrusted-value'";
          case "source-audit-missing-op" ->
              "UPDATE delegation_operations SET payload_digest='foreign' WHERE ordinal=2";
          case "source-audit-digest" ->
              "UPDATE delegation_snapshots SET body=zeroblob(size) WHERE id||':'||digest=(SELECT validated_ref FROM delegation_operations WHERE ordinal=1)";
          case "source-audit-stop" -> "UPDATE delegation_parent_roots SET stop_version=0";
          case "source-audit-payer" ->
              "UPDATE delegation_attempts SET registration='different' WHERE id IN (SELECT attempt FROM delegation_host_calls)";
          case "source-audit-root" -> "UPDATE delegation_parent_roots SET boot='old'";
          default -> null;
        };
    if (sqlChange != null)
      db.transaction(c -> {
        try (var q = c.createStatement()) {
          q.execute(sqlChange);
          try (var changed = q.executeQuery("SELECT changes()")) {
            assertThat(changed.next()).isTrue();
            assertThat(changed.getInt(1)).isOne();
          }
          return null;
        }
      });
    if (mode.equals("source-audit-witness") || mode.equals("source-audit-replace")) {
      var file = path.resolve("independent/source-" + activation.root() + ".2");
      if (mode.endsWith("replace")) java.nio.file.Files.writeString(file, "other");
      else java.nio.file.Files.delete(file);
    }
    var status = show.apply(owner, id, display);
    var amounts = StorageDatabase.JSON.valueToTree(budget.get());
    assertThat(status.toString() + amounts)
        .doesNotContain("sensitive-untrusted-value", "original", "fixtureexample");
    boolean consistent =
        partial || mode.equals("source-audit-closed") || mode.equals("source-audit-loose");
    if (!consistent) assertThat(rollback.getAsInt()).isNotZero();
    if (mode.equals("source-audit-loose")) assertThat(rollback.getAsInt()).isZero();
    if (forged) {
      boot.close();
      org.assertj.core.api.Assertions.assertThatThrownBy(this::reopen)
          .isInstanceOf(Exception.class);
    }
    assertThat(status.runtime().get("evidence")).isEqualTo(consistent ? "MATCHED" : "INCONSISTENT");
    assertThat(status.operations()).allMatch(op -> !op.adopted() && op.summary() == null);
    assertThat(amounts.at("/host/evidence").asText()).isEqualTo(status.runtime().get("evidence"));
    if (!consistent) {
      assertThat(amounts.path("unconfirmedExternal").asInt()).isEqualTo(2);
      assertThat(amounts.path("runtimeOperationsClaimed").asInt()).isEqualTo(2);
      if (!mode.endsWith("disguise"))
        assertThat(amounts.path("observedTokenSubtotal").asInt()).isEqualTo(70);
    }
    assertThat(
            ledger.inspect(
                new dev.mikoto2000.rei.storage.SqliteDelegationLedger.Scope(
                    scope.project(), "foreign", scope.principal()),
                id))
        .isEmpty();
    assertThat(
            ledger.inspect(
                new dev.mikoto2000.rei.storage.SqliteDelegationLedger.Scope(
                    scope.project(), scope.session(), "foreign"),
                id))
        .isEmpty();
    if (!forged) {
      show.apply(owner, id, action);
      boot.close();
      assertThat(show.apply(owner, id, display).runtime()).containsEntry("evidence", "UNVERIFIED");
      if (consistent) reopen();
      else
        org.assertj.core.api.Assertions.assertThatThrownBy(this::reopen)
            .isInstanceOf(Exception.class);
    }
  }

  private void reopen() throws Exception {
    try (var fresh = new ParentBoot(db, repo.parentOrigin(), path.resolve("independent"))) {
      assertThat(fresh.installed()).isTrue();
    }
  }

  private final Path path;

  public boolean claimed() {
    return points.contains("claimed");
  }

  /** Report only fixture counters and state names. Do not print owner, frame or result bytes. */
  private void verifyEffects(String id, boolean success) {
    db.read(c -> {
      try (var q =
          c.prepareStatement(
              """
              SELECT r.state,a.state,p.state,d.state,h.frame IS NOT NULL,h.decision IS NOT NULL,
              (SELECT count(*) FROM delegation_host_events WHERE attempt=h.attempt AND stage='WRITING'),
              t.observed_tokens,h.included,p.result_ref IS NOT NULL,d.result_ref IS NOT NULL,
              p.validated_ref IS NOT NULL,r.stop_version,
              (SELECT count(*) FROM delegation_host_events WHERE attempt=h.attempt AND stage='COVERAGE'),
              (SELECT count(*) FROM delegation_host_events WHERE attempt=h.attempt AND seq<0)
              FROM delegation_attempts a JOIN delegation_parent_roots r ON r.parent=a.admission
                  LEFT JOIN delegation_host_calls h ON h.attempt=a.id
              JOIN delegation_operations p ON p.attempt_id=a.id AND p.ordinal=1
              LEFT JOIN delegation_operations d ON d.attempt_id=a.id AND d.ordinal=2
              LEFT JOIN delegation_app_sessions t ON t.operation=p.id WHERE a.id=?
              """)) {
        q.setString(1, id);
        try (var row = q.executeQuery()) {
          assertThat(row.next()).isTrue();
          var fields = new java.util.ArrayList<String>();
          for (int k = 1; k <= 15; k++) fields.add(row.getString(k));
          System.out.println("effects-" + mode + " " + String.join(",", fields));
          assertThat(row.getString(4) != null).isEqualTo(claimed());
          assertThat(row.getInt(7)).isBetween(0, 1);
          assertThat(row.getInt(10) == 1).isEqualTo("TERMINAL".equals(row.getString(3)));
          assertThat(row.getInt(11) == 1).isEqualTo("TERMINAL".equals(row.getString(4)));
          assertThat(row.getInt(12) == 1).isEqualTo(success);
          if (mode.equals("source-effect-owner")) assertThat(row.getInt(15)).isZero();
          else assertThat(row.getInt(15)).isPositive();
          assertThat(row.next()).isFalse();
        }
      }
      return null;
    });
  }

  public void loseInitialProof() {
    try (var files = java.nio.file.Files.walk(path)) {
      var lost =
          files
              .filter(p ->
                  mode.endsWith("proof")
                      ? p.endsWith("source-" + activation.root() + ".1")
                      : p.getFileName().toString().startsWith("op-"))
              .findFirst()
              .orElseThrow();
      java.nio.file.Files.delete(lost);
      points.add("lost-before-turn");
    } catch (java.io.IOException failure) {
      throw new AssertionError(failure);
    }
  }

  public void verifyInitial(String raw, String id) throws Exception {
    assertThat(points).contains("lost-before-turn").doesNotContain("requested", "claimed");
    verifyEffects(id, false);
    System.out.println("usage-" + mode + " " + raw);
    var budget = StorageDatabase.JSON.readTree(raw);
    assertThat(budget.path("unconfirmedExternal").asInt()).isOne();
    assertThat(budget.path("runtimeOperationsClaimed").asInt()).isOne();
    assertThat(budget.at("/host/evidence").asText()).isEqualTo("INCONSISTENT");
    assertThat(budget.at("/host/writeAttempts").asInt(-1)).isZero();
    assertThat(budget.at("/host/grantDebits").asInt(-1)).isZero();
  }

  public void verifyAccounting(String raw, String id, boolean success) throws Exception {
    verifyEffects(id, success);
    if (mode.startsWith("source-effect-") || mode.equals("source-rpc-proof")) {
      int released =
          db.read(c -> {
            try (var q = c.createStatement();
                var r =
                    q.executeQuery(
                        "SELECT count(*) FROM delegation_operations WHERE state='TERMINAL'")) {
              r.next();
              return r.getInt(1);
            }
          });
      assertThat(released).isZero();
    }
    System.out.println("usage-" + mode + " " + raw);
    var row = StorageDatabase.JSON.readTree(raw);
    var host = row.path("host");
    assertThat(row.path("unknownUsage").asInt(-1)).isOne();
    assertThat(row.path("observedTokens").isNull()).isTrue();
    if (mode.equals("source-effect-owner")) {
      assertThat(host.path("evidence").asText()).isEqualTo("INCONSISTENT");
      assertThat(row.path("unconfirmedExternal").asInt()).isEqualTo(2);
      assertThat(row.path("observedTokenSubtotal").asInt()).isEqualTo(70);
      return;
    }
    if (java.util.Set.of("source-lease", "source-no-slot", "source-lease-drift").contains(mode)) {
      assertThat(row.path("observedTokenSubtotal").asInt()).isEqualTo(17);
      assertThat(host.path("evidence").asText()).isEqualTo("INCONSISTENT");
    }
    assertThat(host.path("slots").asInt(-1)).isEqualTo(mode.equals("source-no-slot") ? 1 : 2);
    if (mode.equals("source-no-slot") || mode.equals("source-lease-drift"))
      assertThat(points).contains("approved").doesNotContain("claimed");
    if (mode.equals("source-while-waiting"))
      assertThat(points).containsSubsequence("pending", "idle", "decided", "claimed", "written");
    if (mode.equals("source-new-actor"))
      assertThat(points).contains("pending", "old-owner").doesNotContain("claimed");
    if (mode.equals("source-human")) {
      int bytes =
          db.read(c -> {
            try (var q = c.createStatement();
                var r =
                    q.executeQuery(
                        "SELECT length(body) FROM delegation_snapshots s JOIN delegation_host_calls h ON h.frame=s.id||':'||s.digest")) {
              r.next();
              return r.getInt(1);
            }
          });
      System.out.println(
          "source-metrics frame="
              + bytes
              + " database="
              + java.nio.file.Files.size(path.resolve("data/storage.db")));
    }
    if (mode.equals("source-rpc-recycle") || mode.equals("source-rpc-vanish")) {
      assertThat(host.path("writeAttempts").asInt()).isOne();
      assertThat(host.path("writeStatus").asText()).isEqualTo("REFUSED");
    }
    if (mode.equals("source-rpc-throw")
        || mode.equals("source-rpc-cut")
        || mode.equals("source-written-lost")) {
      assertThat(host.path("writeAttempts").asInt()).isOne();
      assertThat(host.path("writeStatus").asText()).isEqualTo("UNKNOWN");
    }
    if (mode.equals("source-time-write") || mode.equals("source-claim-stop")) {
      assertThat(host.path("writeAttempts").asInt(-1)).isZero();
      assertThat(points).contains("claimed").doesNotContain("written");
    }
    if (mode.startsWith("source-time-")) {
      assertThat(host.path("waitUntil").asLong())
          .isLessThanOrEqualTo(end.minusSeconds(230).toEpochMilli());
    }
    if (mode.equals("source-rollback-effect")
        || mode.equals("source-rollback-adopt")
        || mode.equals("source-prior-adopt")) {
      assertThat(host.path("evidence").asText()).isEqualTo("INCONSISTENT");
      assertThat(row.path("observedTokenSubtotal").asInt()).isEqualTo(70);
    }
    assertThat(host.path("grantDebits").asInt(-1)).isZero();
    assertThat(host.path("adoptions").asInt(-1)).isEqualTo(success ? 1 : 0);
    assertThat(host.path("writes").asInt(-1)).isEqualTo(points.contains("written") ? 1 : 0);
    assertThat(host.path("claims").asInt(-1)).isEqualTo(claimed() ? 1 : 0);
    assertThat(host.path("fetches").asInt(-1)).isEqualTo(points.contains("stored") ? 1 : 0);
    assertThat(host.path("requests").asInt(-1)).isEqualTo(points.contains("requested") ? 1 : 0);
    assertThat(host.path("executions").asInt(-1)).isEqualTo(points.contains("executing") ? 1 : 0);
    assertThat(host.path("candidates").asInt(-1)).isEqualTo(points.contains("frozen") ? 1 : 0);
    assertThat(row.path("runtimeOperationsClaimed").asInt()).isEqualTo(claimed() ? 2 : 1);
    assertThat(row.path("unconfirmedExternal").asInt(-1))
        .isEqualTo(
            success
                ? 0
                : java.util.Set.of("source-only-p", "source-only-d").contains(mode)
                    ? 1
                    : claimed() ? 2 : 1);
    if (java.util.Set.of(
            "source-pre",
            "source-human",
            "source-new-boot",
            "source-only-p",
            "source-only-d",
            "source-neither",
            "source-receive-again")
        .contains(mode)) {
      assertThat(row.path("observedTokenSubtotal").asInt()).isEqualTo(70);
      assertThat(host.path("includedInTurn").asInt()).isEqualTo(30);
    }
    if (java.util.Set.of("source-no-tokens", "source-usage-fail", "source-disconnect")
        .contains(mode)) assertThat(row.path("observedTokenSubtotal").isNull()).isTrue();
  }

  public void verifyRecovery(String id) throws Exception {
    if (mode.equals("source-new-boot")
        || mode.equals("source-restore")
        || mode.equals("source-proof-missing")
        || mode.equals("source-rollback-effect")
        || mode.equals("source-rollback-adopt")
        || mode.equals("source-prior-adopt")
        || mode.equals("source-rollback")) {
      var owned =
          db.read(c -> {
            try (var q =
                c.prepareStatement(
                    "SELECT project,session,principal FROM delegation_attempts WHERE id=?")) {
              q.setString(1, id);
              try (var r = q.executeQuery()) {
                r.next();
                return new dev.mikoto2000.rei.storage.SqliteDelegationLedger.Scope(
                    r.getString(1), r.getString(2), r.getString(3));
              }
            }
          });
      var reopened =
          new dev.mikoto2000.rei.storage.SqliteDelegationLedger(
              new StorageDatabase(path.resolve("data")));
      var attempt = reopened.inspect(owned, id).orElseThrow();
      assertThat(attempt.operations()).hasSize(claimed() ? 2 : 1);
      boot.close();
      if (mode.equals("source-new-boot")) {
        try (var other = new ParentBoot(db, repo.parentOrigin(), path.resolve("independent"))) {
          assertThat(other.installed()).isTrue();
          assertThat(attempt.state().name()).isEqualTo("COMPLETE");
        }
      } else {
        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> {
                  try (var ignored =
                      new ParentBoot(db, repo.parentOrigin(), path.resolve("independent"))) {
                    assertThat(ignored.installed()).isTrue();
                  }
                })
            .isInstanceOf(Exception.class);
      }
    }
  }

  private final ParentBoot boot;
  private final PersistentCheckpointRepository repo;
  private final JdbcClient sql;
  private final String mode;
  private final Instant end;
  private PlanAppServerClient.Launcher runtime;
  private ParentActivation activation;

  public SourceFixture(Path root, StorageDatabase db, Clock clock, String mode) throws Exception {
    this.mode = mode;
    this.path = root;
    String fault =
        switch (mode) {
          case "source-receipt-fail" -> "EXECUTING";
          case "source-store-fail" -> "STORED";
          case "source-frame-fail" -> "FROZEN";
          case "source-rollback" -> "CLAIMED";
          default -> null;
        };
    if (fault != null)
      db.transaction(c -> {
        try (var st = c.createStatement()) {
          st.execute(
              "CREATE TRIGGER injected BEFORE INSERT ON delegation_host_events WHEN NEW.stage='"
                  + fault
                  + "' BEGIN SELECT RAISE(ABORT,'fixture failure'); END");
          return null;
        }
      });
    if (mode.equals("source-rollback-effect") || mode.equals("source-rollback-adopt")) {
      db.transaction(c -> {
        try (var q = c.createStatement()) {
          if (mode.endsWith("effect"))
            q.execute(
                "CREATE TRIGGER fail_commit BEFORE INSERT ON delegation_host_events WHEN NEW.seq<0 AND EXISTS(SELECT 1 FROM delegation_operations WHERE ordinal=2 AND state='TERMINAL') BEGIN SELECT RAISE(ABORT,'after independent effect witness'); END");
          else
            q.execute(
                "CREATE TRIGGER fail_commit BEFORE INSERT ON delegation_host_events WHEN NEW.seq<0 AND EXISTS(SELECT 1 FROM delegation_attempts WHERE state='COMPLETE') BEGIN SELECT RAISE(ABORT,'after independent adoption witness'); END");
          return null;
        }
      });
    }
    if (mode.startsWith("source-effect-")) {
      db.transaction(c -> {
        try (var q = c.createStatement()) {
          q.execute(
              mode.equals("source-effect-owner")
                  ? "CREATE TRIGGER lose AFTER INSERT ON delegation_host_events WHEN NEW.stage='COVERAGE' BEGIN DELETE FROM delegation_host_events WHERE attempt=NEW.attempt; DELETE FROM delegation_host_calls WHERE attempt=NEW.attempt; END"
                  : "CREATE TRIGGER lose AFTER INSERT ON delegation_host_events WHEN NEW.stage='COVERAGE' BEGIN DELETE FROM delegation_host_events WHERE stage='COVERAGE'; END");
          return null;
        }
      });
    }
    if (mode.equals("source-prior-adopt")) {
      db.transaction(c -> {
        try (var q = c.createStatement()) {
          q.execute(
              "CREATE TRIGGER damage AFTER UPDATE OF state ON delegation_operations WHEN NEW.ordinal=1 AND NEW.state='TERMINAL' BEGIN UPDATE delegation_snapshots SET body=zeroblob(size) WHERE id||':'||digest=NEW.result_ref; END");
          return null;
        }
      });
    }
    if (java.util.Set.of("source-usage-fail", "source-terminal-fail").contains(mode))
      db.transaction(c -> {
        try (var st = c.createStatement()) {
          st.execute(
              "CREATE TRIGGER injected BEFORE UPDATE ON delegation_app_sessions WHEN NEW."
                  + (mode.equals("source-usage-fail") ? "observed_tokens" : "terminal_status")
                  + " IS NOT NULL BEGIN SELECT RAISE(ABORT,'fixture failure'); END");
          return null;
        }
      });

    this.db = db;
    adjustable = (dev.mikoto2000.rei.testsupport.AdjustableClock) clock;
    approvals =
        JdbcClient.create(
            new DriverManagerDataSource("jdbc:sqlite:" + root.resolve("approvals.db")));
    this.end = clock.instant().plusSeconds(240);
    var data = new DriverManagerDataSource("jdbc:sqlite:" + root.resolve("source.db"));
    repo = new PersistentCheckpointRepository(data, new CheckpointProperties());
    sql = JdbcClient.create(data);
    boot =
        new ParentBoot(
            db,
            repo.parentOrigin(),
            java.nio.file.Files.createDirectory(root.resolve("independent")));
  }

  public void install(PlanShellExecution plans, PlanAppServerClient.Launcher launcher) {
    runtime = launcher;
    plans.installSource(this);
  }

  public PlanAppServerClient.Launcher launcher() {
    return runtime;
  }

  public ParentBoot authority() {
    return boot;
  }

  public String profile() {
    return "personal";
  }

  public boolean preapproved() {
    return java.util.Set.of(
            "source-pre",
            "source-pre-missing",
            "source-repeat",
            "source-invalid",
            "source-disconnect")
        .contains(mode);
  }

  public SourceDisclosure.Rights current() {
    return new SourceDisclosure.Rights(
        !"source-no-request".equals(mode),
        !"source-unauthorized".equals(mode),
        !"source-no-disclosure".equals(mode),
        issue,
        !"source-strict".equals(mode),
        "source-limit".equals(mode) || shrink ? 1 : 2,
        "source-no-wait".equals(mode) ? 0 : policyMillis,
        mode.equals("source-peek-absent") && policyMillis == 10000
            ? null
            : policyEnd == null ? end : policyEnd);
  }

  public ParentActivation select(ReadingRun owner, String agent, String plan) {
    assertThat(agent).isEqualTo("inspect");
    String parent = owner.runId(), project = owner.projectId(), session = owner.conversationId();
    assertThat(session).isEqualTo("test-shell");
    sql.sql("INSERT INTO checkpoint_heads(project,task,revision) VALUES(?,'task',1)")
        .param(project)
        .update();
    String snapshot;
    try {
      snapshot =
          StorageDatabase.JSON.writeValueAsString(
              Map.of(
                  "sessionId",
                  session,
                  "runId",
                  parent,
                  "originalRunId",
                  parent,
                  "status",
                  "RUNNING"));
    } catch (java.io.IOException e) {
      throw new AssertionError(e);
    }
    sql.sql(
            "INSERT INTO checkpoint_revisions(project,task,revision,event,snapshot,created) VALUES(?,'task',1,'start',?,'now')")
        .param(project)
        .param(snapshot)
        .update();
    assertThat(repo.acquire(project, "task", parent)).isTrue();
    activation =
        boot.open(
            project,
            session,
            parent,
            "task",
            "source/v1/" + plan,
            () -> {
              if (!currentActor) {
                points.add("old-owner");
                throw new IllegalStateException("parent generation changed");
              }
            });
    return activation;
  }

  public void stopParent() {
    activation.stop();
  }

  private void copyState(String action) {
    try (var c =
            java.sql.DriverManager.getConnection("jdbc:sqlite:" + path.resolve("data/storage.db"));
        var q = c.createStatement()) {
      q.execute(action + " '" + path.resolve("early.db") + "'");
    } catch (java.sql.SQLException failed) {
      throw new AssertionError(failed);
    }
  }

  public void expiredPreview(Runnable inspect) {
    if (!mode.startsWith("source-peek-")) return;
    boolean wall = mode.endsWith("wall");
    var elapsed = java.time.Duration.ofSeconds(wall ? 31 : 9);
    policyMillis = mode.endsWith("zero") ? 0 : 10000;
    time = 11000000000L;
    adjustable.advance(elapsed);
    org.assertj.core.api.Assertions.assertThatThrownBy(inspect::run)
        .isInstanceOf(RuntimeException.class);
    adjustable.advance(elapsed.negated());
    policyMillis = 30000;
  }

  public void checkpoint(String point) {
    if (point.equals("approved") && mode.equals("source-audit-prefix")) copyState("backup to");
    points.add(point);
    if (point.equals("sdk-send") && mode.equals("source-p-proof")) loseInitialProof();
    if (point.equals("sdk-request") && mode.equals("source-wait-before")) time = 30000000001L;
    if (mode.startsWith("source-time-")) {
      if (point.equals("pending")) {
        policyMillis = 10000;
        if (mode.endsWith("wall")) policyEnd = adjustable.instant().plusSeconds(7);
        return;
      }
      if (point.equals("idle")) {
        policyMillis = mode.endsWith("many") ? 5000 : 30000;
        policyEnd = null;
      }
      if (point.equals("approved") && mode.endsWith("many")) policyMillis = 30000;
      if (point.equals("claimed") && mode.endsWith("write")) time = 10000000000L;
      if (point.equals("written") && mode.endsWith("response")) time = 15000000000L;
    }
    System.out.println(mode + " " + point + " " + System.nanoTime());
    if (point.equals("claimed") && mode.equals("source-prior-write")) {
      try {
        java.nio.file.Files.delete(path.resolve("independent/source-" + activation.root() + ".2"));
      } catch (java.io.IOException e) {
        throw new AssertionError(e);
      }
    }
    if (point.equals("requested") && mode.equals("source-denied-request")) shrink = true;
    if (point.equals("approved") && mode.equals("source-lease-drift"))
      db.transaction(c -> {
        try (var q = c.createStatement()) {
          q.executeUpdate("UPDATE delegation_attempts SET lease_until=lease_until+60000");
          return null;
        }
      });
    if (point.equals("approved") && mode.equals("source-no-slot"))
      db.transaction(c -> {
        try (var q = c.createStatement()) {
          q.executeUpdate("UPDATE delegation_shell_activations SET call_slots=1");
          return null;
        }
      });
    if (point.equals("pending") && mode.equals("source-new-actor")) {
      currentActor = false;
      return;
    }
    if (point.equals("pending") && mode.equals("source-pending-exit")) {
      activation.stop();
      return;
    }
    if (point.equals("approved") && mode.equals("source-restore"))
      db.transaction(c -> {
        try (var q = c.createStatement()) {
          assertThat(q.executeUpdate("DELETE FROM delegation_host_events WHERE stage='APPROVED'"))
              .isOne();
          return null;
        }
      });
    if (point.equals("approved") && mode.equals("source-proof-missing")) {
      try {
        java.nio.file.Files.delete(path.resolve("independent/source-" + activation.root() + ".2"));
      } catch (java.io.IOException e) {
        throw new AssertionError(e);
      }
    }
    if (point.equals("claimed") && mode.equals("source-claim-lost")
        || point.equals("decided") && mode.equals("source-approval-lost"))
      throw new IllegalStateException("lost");
    if (point.equals("claimed") && mode.equals("source-claim-stop")) stop.run();
    if (point.equals("written") && mode.equals("source-after-stop")) activation.stop();
    if (point.equals("approved")) {
      switch (mode) {
        case "source-shrink" -> shrink = true;
        case "source-denied-issue" -> issue = false;
        case "source-pre-stop" -> activation.stop();
        case "source-revoke-p" ->
            assertThat(
                    approvals
                        .sql("UPDATE tool_approvals SET status='DENIED' WHERE id=?")
                        .param(original)
                        .update())
                .isOne();
        case "source-lease" ->
            db.transaction(c -> {
              try (var q = c.createStatement()) {
                assertThat(q.executeUpdate("UPDATE delegation_attempts SET epoch=epoch+1")).isOne();
                return null;
              }
            });
        default -> {}
      }
    }
    if (point.equals("pending") && mode.equals("source-while-waiting")) return;
    if (point.equals("idle") || point.equals("pending") && !preapproved()) {
      Thread.startVirtualThread(() -> {
        try {
          if (human.call().isEmpty()) activation.stop();
          checked.complete(null);
        } catch (Throwable e) {
          checked.completeExceptionally(e);
        }
      });
      checked.orTimeout(10, java.util.concurrent.TimeUnit.SECONDS).join();
      if (mode.equals("source-time-edge")) time = 9999999999L;
      if (mode.equals("source-time-again")) time = 10000000001L;
      if (mode.equals("source-time-wall")) {
        adjustable.advance(java.time.Duration.ofMinutes(-5));
        time = 7000000000L;
      }
      if (mode.equals("source-time-many")) time = 5000000000L;
      if (mode.equals("source-clock-edge")) time = 29_999_999_999L;
      if (mode.equals("source-expired")) advance.run();
      if (mode.equals("source-rollback-clock"))
        adjustable.advance(java.time.Duration.ofMinutes(-10));
      if (mode.equals("source-timed") || mode.equals("source-rollback-clock"))
        time = 30_000_000_000L;
    }
    if (point.equals("decided") && "source-revoke".equals(mode))
      assertThat(
              approvals
                  .sql(
                      "UPDATE tool_approvals SET status='DENIED' WHERE id=? AND status='DELEGATION_PREPARED'")
                  .param(decision)
                  .update())
          .isOne();
    if (point.equals("approved") && "source-changed-frame".equals(mode))
      db.transaction(c -> {
        try (var q = c.createStatement()) {
          assertThat(
                  q.executeUpdate(
                      "UPDATE delegation_snapshots SET body=zeroblob(size) WHERE id||':'||digest=(SELECT frame FROM delegation_host_calls)"))
              .isOne();
          return null;
        }
      });
  }

  public void close() throws java.io.IOException {
    if (boot.installed()) boot.close();
  }
}
