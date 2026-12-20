package dev.mikoto2000.rei.storage;

import dev.mikoto2000.rei.checkpoint.*;
import dev.mikoto2000.rei.externalagent.*;
import java.io.*;
import java.nio.file.*;
import java.time.*;
import java.sql.*;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** One process, one generation. Only the synthetic rehearsal launcher calls this peer. */
public final class StoragePeer {
  static final Clock CLOCK = Clock.fixed(Instant.ofEpochSecond(1700000000), ZoneOffset.UTC);

  public static Path installation(String arg) throws Exception {
    Path root = Path.of(arg).toRealPath();
    var area = Path.of(System.getenv("REI_LAB")).toRealPath();
    if (!area.getFileName().toString().startsWith("rei-9b-")
        || !root.getParent().equals(area)
        || !Files.readString(area.resolve("owner")).equals(System.getenv("REI_LAB_OWNER"))
        || !Files.readString(root.resolve("installation")).equals("synthetic-A")) {
      throw new IOException("Unowned installation");
    }
    return root;
  }

  static void business(Path root, int version) throws Exception {
    var c = source(root, "memory-consolidation.db");
    var m = source(root, "memory.db");
    var history = new ImplementationRequestRepository(c, CLOCK);
    new ExternalReviewRepository(c, CLOCK);
    new dev.mikoto2000.rei.core.policy.ToolApprovalRepository(c, CLOCK);
    new dev.mikoto2000.rei.goal.GoalRepository(c, CLOCK);
    new dev.mikoto2000.rei.temporal.PersistentAgentScheduler(c, CLOCK);
    new dev.mikoto2000.rei.core.TextChangeSetRepository(c);
    new dev.mikoto2000.rei.subagent.DurableSubAgentRepository(m, CLOCK);
    var repo = new PersistentCheckpointRepository(c, new CheckpointProperties());
    if (version >= 36 && Files.notExists(root.resolve("site/.parent-owner"))) {
      try (var boot = new ParentBoot(new StorageDatabase(root.resolve("site")), repo.parentOrigin(),
          Files.createDirectories(root.resolve("independent")))) {
        if (version >= 40) {
          history.implementationEvents(boot::uses);
          dev.mikoto2000.rei.fixedreview.ReviewFixture.prepareReviewSchema(c, boot);
        }
      }
    }
  }

  static DriverManagerDataSource source(Path dir, String name) {
    return new DriverManagerDataSource("jdbc:sqlite:" + dir.resolve(name));
  }

  static void legacy(Path root) throws Exception {
    var workspace = Files.createDirectory(root.resolve("project"));
    var owner = new dev.mikoto2000.rei.core.chat.AgentRunContext("run", "session", workspace, "project");
    var source = source(root, "memory-consolidation.db");
    var reviews = new ExternalReviewRepository(source, CLOCK);
    reviews.start(owner, "old-review", workspace, "document", null);
    reviews.finish("project", "old-review", new ExternalAgentResult(ExternalAgentResult.Status.SUCCESS,
        "synthetic", java.util.List.of(new ExternalAgentFinding(ExternalAgentFinding.Severity.medium,
        "prior", "old reason", "old advice", "fixed.txt:1")), java.util.List.of(), 5, 0, "fixed"));
    var approvals = new dev.mikoto2000.rei.core.policy.ToolApprovalRepository(source, CLOCK);
    approvals.requestSecretaryAction("project", "DRAFT", "fixed");
    var children = new dev.mikoto2000.rei.subagent.DurableSubAgentRepository(source(root, "memory.db"), CLOCK);
    var child = children.create(owner, "reader", "inspect", "fixed", 2, 100, "base");
    children.claim(owner, child.id(), child.revision(), "child-run");
    children.complete(child.id(), "child-run", "CANCELLED", null);
  }

  static void claim(Path root, int version) throws Exception {
    var ledger = new SqliteDelegationLedger(new StorageDatabase(root.resolve("site")));
    var owner = new SqliteDelegationLedger.Scope("project", "session", "local-shell");
    var now = CLOCK.instant();
    String scope = "plan-" + "a".repeat(64);
    String payload = "b".repeat(64);
    String kind = switch (version) {
      case 32 -> "app-v1:";
      case 33 -> "copilot-v1:";
      case 34 -> "cli-v1:";
      case 35 -> "claude-v1:";
      default -> "http:";
    };
    ledger.registerExposureLimit(scope, 3);
    for (String id : java.util.List.of("known", "missing")) {
      var plan = new SqliteDelegationLedger.Plan(id, kind + id, payload, "snapshot",
          "revision", "x1-generation-7", scope, "model", now.plusSeconds(120), java.util.List.of(payload));
      var attempt = ledger.prepare(owner, plan);
      ledger.approve(owner, attempt.id(), attempt.digest(), "approval-" + id, now);
      var lease = ledger.acquire(owner, attempt.id(), "old-worker", now, Duration.ofSeconds(60));
      var op = ledger.claim(lease, 1, payload, now);
      if (id.equals("known")) ledger.stop(owner, attempt.id());
      // The second ACTIVE attempt is deliberately abandoned at the claim boundary.
      System.out.println("OP " + op.id());
    }
  }

  public static void main(String[] args) throws Exception {
    Path root = installation(args[0]);
    String mode = args[1];
    if (mode.equals("archive")) {
      var site = root.resolve("site");
      try (var children = Files.list(site.resolve(".storage/backups"))) {
        var paths = children.toList();
        if (paths.size() != 1) throw new IOException("Unexpected archive count");
        StorageBackup.verify(paths.getFirst());
      }
      System.out.println("READY " + StorageMigrationCoordinator.class.getField("SCHEMA_VERSION").getInt(null) + " verified");
      return;
    }
    if (mode.equals("publication-prefix")) {
      RestoredChecks.replay(root, "git");
      System.out.println("READY 43 refused-publication");
      return;
    }
    try (var gate = new StorageMigrationCoordinator(root.resolve("site"), (stage, backup) -> {
      if (mode.equals(stage.name())) {
        System.out.println("INTERRUPT " + stage);
        System.out.flush();
        Runtime.getRuntime().halt(73);
      }
    })) {
      if (mode.equals("lock")) {
        System.out.println("EXCLUSIVE");
        System.out.flush();
        if (System.in.read() != 49) throw new IOException("Missing release");
        return;
      }
      var result = gate.prepare();
      int version = result.schemaVersion();
      if (result.backup() != null) StorageBackup.verify(result.backup());
      if (mode.equals("business")) business(root, version);
      if (mode.equals("history-seed") || mode.equals("history-check")) {
        var c = source(root, "memory-consolidation.db");
        var origin = new PersistentCheckpointRepository(c, new CheckpointProperties()).parentOrigin();
        var storage = new StorageDatabase(root.resolve("site"));
        boolean seed = mode.equals("history-seed");
        try (var boot = new ParentBoot(storage, origin, root.resolve("independent"))) {
          if (seed) dev.mikoto2000.rei.fixedreview.ReviewSeed.create(c, boot);
          else dev.mikoto2000.rei.fixedreview.ReviewSeed.checkHistory(c, boot);
          dev.mikoto2000.rei.implementation.HistoryProbe.exercise(root, storage, boot, c, CLOCK, seed);
        }
        System.out.println("READY 43 " + mode);
        return;
      }
      if (mode.equals("review")) {
        var c = source(root, "memory-consolidation.db");
        var repo = new PersistentCheckpointRepository(c, new CheckpointProperties());
        try (var boot = new ParentBoot(new StorageDatabase(root.resolve("site")), repo.parentOrigin(),
            root.resolve("independent"))) {
          dev.mikoto2000.rei.fixedreview.ReviewSeed.create(c, boot);
        }
      }
      if (mode.equals("due")) dev.mikoto2000.rei.temporal.DueSeed.create(source(root, "memory-consolidation.db"));
      if (mode.equals("legacy")) legacy(root);
      if (mode.equals("claim")) claim(root, version);
      if (mode.startsWith("replay-")) {
        String scenario = mode.substring(7);
        RestoredChecks.replay(root, scenario);
        System.out.println("READY " + version + " refused-" + scenario);
        return;
      }
      if (mode.equals("verify")) CurrentChecks.verify(root);
      if (mode.equals("seed")) {
        var lines = new BufferedReader(new InputStreamReader(System.in, java.nio.charset.StandardCharsets.UTF_8))
            .lines().toList();
        new StorageDatabase(root.resolve("site")).transaction(db -> {
          try (var st = db.createStatement()) {
            for (String sql : lines) st.executeUpdate(sql);
          }
          return null;
        });
      }
      System.out.println("READY " + version + " " + (result.backup() != null));
    } catch (StorageInUseException locked) {
      System.out.println("LOCKED");
      System.exit(74);
    }
  }
}
