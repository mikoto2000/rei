package dev.mikoto2000.rei.storage;

import static dev.mikoto2000.rei.storage.CutoverFiles.C;
import static dev.mikoto2000.rei.storage.CutoverFiles.CONTROL;
import static dev.mikoto2000.rei.storage.CutoverFiles.FENCE;
import static dev.mikoto2000.rei.storage.CutoverFiles.M;
import static dev.mikoto2000.rei.storage.CutoverFiles.S;
import static dev.mikoto2000.rei.storage.CutoverFiles.Snapshot;
import static dev.mikoto2000.rei.storage.CutoverFiles.digest;
import static dev.mikoto2000.rei.storage.CutoverFiles.installation;
import static dev.mikoto2000.rei.storage.CutoverFiles.require;
import static dev.mikoto2000.rei.storage.CutoverFiles.scan;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;
import java.util.function.Consumer;

/** Single, offline installation transition. No implicit repair, promotion or recovery. */
public final class DirectCutover {
  private DirectCutover() {}

  /** Standalone JVM entry only. Never fall through to Spring or to the user's default home. */
  public static void main(String[] args) {
    String dir = System.getenv("REI_DATA_DIR");
    if (args.length == 0
        || !"--delegation-cutover".equals(args[0])
        || dir == null
        || !Path.of(dir).isAbsolute()
        || System.getProperty("rei.data-dir") != null) {
      System.err.println("Explicit absolute REI_DATA_DIR and --delegation-cutover required");
      System.exit(2);
      return;
    }
    System.exit(run(Path.of(dir).normalize(), args, System.out));
  }

  private static final List<String> STEPS = List.of("INTENT", "BACKED_UP", "RESETTING", "COMPLETE");

  record Plan(
      Snapshot image, CutoverFacts facts, String installation, String digest, long capacity) {
    String binding() {
      return installation
          + " "
          + digest
          + " "
          + image.seal()
          + " "
          + (facts.externalHold() ? "LOCAL_ONLY" : "MANAGED");
    }
  }

  private static Connection open(Path root, String name, boolean write) throws SQLException {
    var db =
        DriverManager.getConnection(
            "jdbc:sqlite:"
                + root.resolve(name).toUri().toASCIIString()
                + (write ? "?mode=rw" : "?mode=ro&immutable=1"));
    try (var q = db.createStatement()) {
      q.execute("PRAGMA busy_timeout=0");
      q.execute("PRAGMA foreign_keys=ON");
      if (write) {
        q.execute("PRAGMA synchronous=FULL");
        q.execute("BEGIN EXCLUSIVE");
      } else q.execute("PRAGMA query_only=ON");
      return db;
    } catch (SQLException e) {
      db.close();
      throw e;
    }
  }

  static Plan inspect(Path root) throws IOException, SQLException {
    require(status(root).equals("NOT_STARTED"), "already started");
    return inventory(root, false);
  }

  private static Plan inventory(Path root, boolean started) throws IOException, SQLException {
    String site = installation(root);
    var files = scan(root, started);
    try (var s = open(root, S, false);
        var c = open(root, C, false);
        var m = open(root, M, false)) {
      var facts = CutoverFacts.inspect(s, c, m);
      require(site.equals(installation(root)) && files.equals(scan(root, started)), "changed");
      var id = digest(site + " " + files.seal() + " " + facts);
      return new Plan(
          files,
          facts,
          site,
          id,
          Math.addExact(files.bytes(), Math.addExact(files.entries().get(C).size(), 67108864L)));
    }
  }

  private static void write(Path path, String text) throws IOException {
    try (var out =
        FileChannel.open(path, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
      ParentBoot.write(out, text);
    }
  }

  private static String read(Path file) throws IOException {
    StorageBackup.requireSafePath(file);
    require(
        Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && Files.size(file) < 512, "record");
    ParentOwnerLock.requirePrivateFile(file);
    return Files.readString(file);
  }

  private static String mark(String binding, String step) {
    return step + " " + digest(binding + " " + step);
  }

  static String status(Path root) throws IOException {
    var state = markers(root);
    if (state.startsWith("COMPLETE")) {
      var expected = read(root.resolve(FENCE)).split(" ")[2];
      var backup = root.resolve(CONTROL).resolve("backup");
      require(scan(backup, false).seal().equals(expected), "backup mismatch");
    }
    return state;
  }

  // Only the offline CLI and startup traverse the entire cold backup.
  private static String markers(Path root) throws IOException {
    var directory = root.resolve(CONTROL);
    var fence = root.resolve(FENCE);
    StorageBackup.requireSafePath(directory);
    StorageBackup.requireSafePath(fence);
    if (Files.notExists(directory, LinkOption.NOFOLLOW_LINKS)
        && Files.notExists(fence, LinkOption.NOFOLLOW_LINKS)) return "NOT_STARTED";
    var binding = read(fence);
    require(
        binding.matches("[a-f0-9]{64} [a-f0-9]{64} [a-f0-9]{64} (LOCAL_ONLY|MANAGED)")
            && binding.startsWith(installation(root) + " "),
        "binding");
    String last = "RECOVERY";
    for (var step : STEPS) {
      var file = directory.resolve(step);
      if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) return "HOLD_" + last;
      require(read(file).equals(mark(binding, step)), "step");
      last = step;
    }
    require(
        Files.isDirectory(directory.resolve("backup"), LinkOption.NOFOLLOW_LINKS)
            && read(directory.resolve("manifest")).equals(binding),
        "backup");
    return binding.endsWith("LOCAL_ONLY") ? "COMPLETE_LOCAL_ONLY" : "COMPLETE";
  }

  static void startup(Path root) throws IOException {
    require(!status(root).startsWith("HOLD"), "delegation cutover recovery required");
  }

  static boolean allowed(Path root, boolean external) {
    try {
      var state = markers(root);
      return "COMPLETE".equals(state) || !external && "COMPLETE_LOCAL_ONLY".equals(state);
    } catch (IOException | RuntimeException e) {
      return false;
    }
  }

  private static void locked(Path root, Plan plan, boolean reset, Consumer<String> probe)
      throws SQLException, IOException {
    // No raw reads of database files inside the lock interval (POSIX process locks).
    try (var s = open(root, S, true);
        var c = open(root, C, true);
        var m = open(root, M, true)) {
      require(
          plan.facts().equals(CutoverFacts.inspect(s, c, m))
              && installation(root).equals(plan.installation()),
          "stale");
      if (reset) {
        require(
            read(root.resolve(FENCE)).equals(plan.binding())
                && status(root).equals("HOLD_RESETTING"),
            "intent");
        plan.facts().reset(c);
        probe.accept("BEFORE_COMMIT");
        require(
            read(root.resolve(FENCE)).equals(plan.binding())
                && status(root).equals("HOLD_RESETTING"),
            "intent");
        try (var q = c.createStatement()) {
          q.execute("COMMIT");
        }
      }
    }
  }

  private static void verify(Path root, Plan plan) throws IOException, SQLException {
    require(plan.installation().equals(installation(root)), "replacement");
    plan.image().verifyAfter(scan(root, true));
    try (var s = open(root, S, false);
        var c = open(root, C, false);
        var m = open(root, M, false)) {
      CutoverFacts.check(s);
      StorageMigrationCoordinator.verifyReadyTables(s, StorageMigrationCoordinator.SCHEMA_VERSION);
      CutoverFacts.check(m);
      plan.facts().verify(c);
    }
  }

  static void apply(Path root, String pin, Consumer<String> probe)
      throws IOException, SQLException {
    require(pin.matches("[a-f0-9]{64}"), "confirm");
    var state = status(root);
    if (state.startsWith("COMPLETE")) {
      require(read(root.resolve(FENCE)).split(" ")[1].equals(pin), "different request");
      return;
    }
    require("NOT_STARTED".equals(state), "recovery");
    // Refuse missing infrastructure before the coordinator can create anything.
    var before = inspect(root);
    require(before.digest().equals(pin) && before.facts().stop().isEmpty(), "blocked");
    try (var coordinator = new StorageMigrationCoordinator(root)) {
      var plan = inspect(root);
      require(
          plan.equals(before) && Files.getFileStore(root).getUsableSpace() >= plan.capacity(),
          "changed or capacity");
      locked(root, plan, false, probe);
      require(plan.equals(inspect(root)), "changed");
      var directory = root.resolve(CONTROL);
      Files.createDirectory(directory);
      var binding = plan.binding();
      write(root.resolve(FENCE), binding);
      write(directory.resolve("INTENT"), mark(binding, "INTENT"));
      probe.accept("INTENT");
      var copy = directory.resolve("backup");
      plan.image().backup(root, copy);
      try (var s = open(copy, S, false);
          var c = open(copy, C, false);
          var m = open(copy, M, false)) {
        require(plan.facts().equals(CutoverFacts.inspect(s, c, m)), "copy");
      }
      write(directory.resolve("manifest"), binding);
      write(directory.resolve("BACKED_UP"), mark(binding, "BACKED_UP"));
      probe.accept("BACKED_UP");
      write(directory.resolve("RESETTING"), mark(binding, "RESETTING"));
      require(
          plan.equals(inventory(root, true))
              && read(root.resolve(FENCE)).equals(binding)
              && status(root).equals("HOLD_RESETTING")
              && scan(copy, false).equals(plan.image()),
          "changed before reset");
      locked(root, plan, true, probe);
      probe.accept("COMMITTED");
      verify(root, plan);
      require(
          scan(copy, false).equals(plan.image())
              && read(root.resolve(FENCE)).equals(binding)
              && status(root).equals("HOLD_RESETTING")
              && read(directory.resolve("manifest")).equals(binding),
          "changed during reset");
      write(directory.resolve("COMPLETE"), mark(binding, "COMPLETE"));
    }
  }

  /** Offline administrator command. Never bootstrap the normal application on input errors. */
  public static int run(Path root, String[] args, PrintStream out) {
    try {
      if (args.length == 2 && args[1].equals("dry-run")) {
        var p = inspect(root);
        var facts = p.facts();
        out.println(
            "S=storage.db M=memory.db retained. C=memory-consolidation.db legacy-only: completed standalone reviews / unissued clarifications. Shared, referenced, uncertain and other data retained.");
        out.println(facts.counts());
        out.println(
            "Only deleteReviews/deleteRequests are proposed. retain* includes unknown ownership, non-eligible status, lineage and shared references. Byte counts are logical. Usage is a subtotal.");

        out.println(
            "backupBytes="
                + p.image().bytes()
                + " requiredBytes="
                + p.capacity()
                + " externalHold="
                + facts.externalHold()
                + " digest="
                + p.digest());
        String stop = facts.stop();
        if (Files.getFileStore(root).getUsableSpace() < p.capacity()) stop = "CAPACITY";
        out.println(stop.isEmpty() ? "OFFLINE_CONFIRMATION_REQUIRED" : "HOLD_" + stop);
        return stop.isEmpty() ? 0 : 4;
      }
      if (args.length == 5
          && args[1].equals("apply")
          && args[2].equals("--offline-exclusive")
          && args[3].equals("--confirm-reset")) {
        apply(root, args[4], step -> {});
      } else if (args.length != 2 || !args[1].equals("status")) {
        out.println("Expected dry-run | status | apply --offline-exclusive --confirm-reset DIGEST");
        return 2;
      }
      var state = status(root);
      out.println(state);
      return state.startsWith("HOLD") ? 4 : 0;
    } catch (CutoverFiles.Hold stopped) {
      out.println("HOLD: " + stopped.getMessage());
      return 4;
    } catch (IOException | SQLException | RuntimeException e) {
      out.println(
          "HOLD: verify offline ownership, media, schema, sidecars, confirmation and recovery records. No automatic retry.");
      return 4;
    }
  }
}
