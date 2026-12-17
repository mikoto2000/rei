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

  private final Path path;

  public boolean claimed() {
    return points.contains("claimed");
  }

  public void verifyAccounting(String raw, String id, boolean success) throws Exception {
    System.out.println("usage-" + mode + " " + raw);
    var row = StorageDatabase.JSON.readTree(raw);
    var host = row.path("host");
    assertThat(row.path("unknownUsage").asInt(-1)).isOne();
    assertThat(row.path("observedTokens").isNull()).isTrue();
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
    if (mode.equals("source-new-boot")
        || mode.equals("source-restore")
        || mode.equals("source-proof-missing")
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
        "source-no-wait".equals(mode) ? 0 : 30000,
        end);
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

  public void checkpoint(String point) {
    points.add(point);
    System.out.println(mode + " " + point + " " + System.nanoTime());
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
