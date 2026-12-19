package dev.mikoto2000.rei.storage;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/** Isolated cross-version process probe. Run via grant-writers.py, never on a user DB. */
public final class GrantWriterProbe {
  private static final String PAYLOAD = "a".repeat(64);
  private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

  private static SqliteDelegationLedger.Lease lease(SqliteDelegationLedger ledger, String id) {
    var scope = "plan-" + id.repeat(64);
    var owner = new SqliteDelegationLedger.Scope("project", "session", "local-shell");
    ledger.registerExposureLimit(scope, 1);
    var attempt = ledger.prepare(owner, new SqliteDelegationLedger.Plan(
        id, "plan", PAYLOAD, "snapshot", "revision", "registration", scope, "model",
        NOW.plusSeconds(120), List.of(PAYLOAD)));
    ledger.approve(owner, attempt.id(), attempt.digest(), "approval-" + id, NOW);
    return ledger.acquire(owner, attempt.id(), "old-worker", NOW, Duration.ofSeconds(60));
  }

  private static void denied(Runnable action) {
    try {
      action.run();
      throw new AssertionError("Unexpected legacy write");
    } catch (IllegalStateException expected) {
      if (!(expected.getCause() instanceof SQLException sql)
          || !sql.getMessage().contains("supported schema")) throw expected;
    }
  }

  private static void await(String step) throws IOException {
    System.out.println("PROBE " + step);
    if (System.in.read() != '1') throw new IOException("Missing barrier");
  }

  public static void main(String[] args) throws Exception {
    Path root = Path.of(args[0]);
    if (!root.getFileName().toString().startsWith("rei-grant-probe-")) throw new AssertionError();
    if (args[1].equals("prepare")) {
      try (var gate = new StorageMigrationCoordinator(root)) {
        System.out.println("PROBE ready-" + gate.prepare().schemaVersion());
      } catch (StorageInUseException locked) {
        System.out.println("PROBE locked");
      } catch (IOException newer) {
        if (!newer.getMessage().contains("newer than this application")) throw newer;
        denied(() -> new StorageDatabase(root));
        System.out.println("PROBE future");
      }
      return;
    }
    try (var gate = new StorageMigrationCoordinator(root)) {
      int original = gate.prepare().schemaVersion();
      var db = new StorageDatabase(root);
      try (var wal = db.keepWalOpen();
          var raw = DriverManager.getConnection("jdbc:sqlite:" + root.resolve("storage.db"));
          var old = raw.prepareStatement("UPDATE delegation_exposure SET denied=1 WHERE denied=0")) {
        var ledger = new SqliteDelegationLedger(db);
        var sent = lease(ledger, "a");
        var op = ledger.claim(sent, 1, PAYLOAD, NOW);
        var pending = lease(ledger, "b");
        await("holding-" + original);
        // Deliberately violate the normal lifetime order for the second half of the probe.
        gate.close();
        await("detached");
        denied(() -> ledger.claim(pending, 1, PAYLOAD, NOW));
        denied(() -> ledger.observeTerminal(sent, op.id(), "late", 11L, NOW));
        denied(() -> ledger.registerExposureLimit("plan-" + "c".repeat(64), 1));
        try {
          if (old.executeUpdate() != 2) throw new AssertionError();
          System.out.println("PROBE raw-accepted");
        } catch (SQLException e) {
          if (!e.getMessage().contains("rei_grant_writer")) throw e;
          System.out.println("PROBE raw-rejected");
        }
      }
    }
  }
}
