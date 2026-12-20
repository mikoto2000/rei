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

  static Path installation(String arg) throws Exception {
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
    if (version >= 40) {
      try (var boot = new ParentBoot(new StorageDatabase(root.resolve("site")), repo.parentOrigin(),
          Files.createDirectories(root.resolve("independent")))) {
        history.implementationEvents(boot::uses);
        dev.mikoto2000.rei.fixedreview.ReviewFixture.prepareReviewSchema(c, boot);
      }
    }
  }

  static DriverManagerDataSource source(Path dir, String name) {
    return new DriverManagerDataSource("jdbc:sqlite:" + dir.resolve(name));
  }

  public static void main(String[] args) throws Exception {
    Path root = installation(args[0]);
    String mode = args[1];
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
