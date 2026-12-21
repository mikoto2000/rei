package dev.mikoto2000.rei.subagent.inventory;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarFile;

/** Opt-in packaged CLI smoke, using a new synthetic fixture for each case. */
public final class InventorySmoke {
  private static final int GENERATION = 43;
  private static final long DB_LIMIT = 64L << 20;
  private static final int WITNESS_LIMIT = 4096;
  private static final String ORPHAN = "22222222-2222-2222-2222-222222222222";
  private static final Set<String> CHILD_ENV = Set.of("PATH", "SYSTEMROOT", "WINDIR", "LANG");
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Map<String, String> DATABASES =
      Map.of("S", "storage.db", "C", "memory-consolidation.db", "M", "memory.db");

  private InventorySmoke() {}

  public static void main(String[] args) throws Exception {
    if (args.length != 4) {
      throw new IllegalArgumentException(
          "Usage: InventorySmoke <output-parent> <rei-jar> <approved-sha256> <case>");
    }
    String approvedJarHash = args[2].toLowerCase(Locale.ROOT);
    require(approvedJarHash.matches("[a-f0-9]{64}"), "Supply the approved JAR SHA-256");
    String name = args[3];
    boolean boundary = name.matches("[SCMW]:[+-]1|[SCMW]:0");
    require(
        boundary || Set.of("matched", "missing", "orphan", "swapped", "absent").contains(name),
        "Unknown case");
    Path parent = Path.of(args[0]).toRealPath();
    require(Files.isDirectory(parent), "Output parent must be a directory");
    checkSpace(parent);
    checkSpace(Path.of(System.getProperty("java.io.tmpdir")).toRealPath());
    require(Runtime.version().feature() == 25, "Use JDK 25");
    Path jar = Path.of(args[1]).toRealPath();
    require(Files.isRegularFile(jar), "Supply the packaged Rei JAR");
    verifyJarHash(jar, approvedJarHash);
    try (var packaged = new JarFile(jar.toFile())) {
      var manifest = packaged.getManifest();
      require(
          manifest != null
              && "dev.mikoto2000.rei.ReiApplication"
                  .equals(manifest.getMainAttributes().getValue("Start-Class")),
          "Supply the packaged Rei JAR");
    }

    Path root = Files.createTempDirectory(parent, "rei-inventory-smoke-").toRealPath();
    InventoryTest.restrict(root);
    System.out.println(root);
    Path copy = InventoryTest.unresolved(root);
    InventoryTest.prepareCompanions(root, copy);
    String medium = boundary ? name.substring(0, 1) : "";
    int delta = boundary ? Integer.parseInt(name.substring(2)) : 0;
    if (DATABASES.containsKey(medium)) {
      sizeDatabase(copy.resolve(DATABASES.get(medium)), delta);
    }
    Set<String> ledger = Set.of(InventoryTest.CLAIM, InventoryTest.SECOND_CLAIM);
    Set<String> issued =
        switch (name) {
          case "missing" -> Set.of(InventoryTest.CLAIM);
          case "orphan" -> Set.of(InventoryTest.CLAIM, InventoryTest.SECOND_CLAIM, ORPHAN);
          case "swapped" -> Set.of(InventoryTest.CLAIM, ORPHAN);
          case "absent" -> Set.of();
          default -> ledger;
        };
    int entries = name.equals("absent") ? 0 : 1 + issued.size();
    if (entries > 0) {
      Path scope =
          Files.createDirectories(
              copy.resolve("delegation-witnesses").resolve(InventoryTest.PAYER));
      for (String issue : issued) Files.writeString(scope.resolve("op-" + issue), "issued");
      if (medium.equals("W")) {
        int target = WITNESS_LIMIT + delta;
        for (int i = entries; i < target; i++) {
          Files.writeString(scope.resolve("note-" + i + ".txt"), "synthetic note");
        }
        entries = target;
      }
    }
    InventoryTest.seal(copy, GENERATION);
    Map<String, Fingerprint> before = snapshot(copy);
    for (String database : DATABASES.values()) {
      require(before.containsKey(database), "Missing generated SQLite database");
      for (String suffix : List.of("-shm", "-wal", "-journal")) {
        require(!before.containsKey(database + suffix), "Fixture contains a sidecar");
      }
    }
    long matched = issued.stream().filter(ledger::contains).count();
    Map<String, Long> expectedCounts =
        name.equals("absent")
            ? Map.of()
            : Map.of(
                "matchedIssues",
                matched,
                "missingIssues",
                ledger.size() - matched,
                "orphanIssues",
                issued.size() - matched);
    boolean refuse = boundary && delta > 0;
    writeJson(
        root.resolve("fixture.json"),
        Map.of(
            "case",
            name,
            "jarSha256",
            approvedJarHash,
            "witnessEntries",
            entries,
            "expectedExit",
            refuse ? 5 : 0,
            "expectedWitnessCounts",
            expectedCounts,
            "os",
            System.getProperty("os.name"),
            "arch",
            System.getProperty("os.arch"),
            "java",
            Runtime.version().toString()));
    writeJson(root.resolve("before.json"), before);
    try {
      checkSpace(root);
      var data =
          checkJson(
              launch(jar, approvedJarHash, root, copy, true, refuse),
              refuse,
              expectedCounts,
              before);
      if (name.equals("matched") || name.equals("S:+1")) {
        require(before.equals(snapshot(copy)), "Synthetic copy changed after JSON diagnosis");
        checkSpace(root);
        checkText(launch(jar, approvedJarHash, root, copy, false, refuse), refuse, data);
      }
    } finally {
      Map<String, Fingerprint> after = snapshot(copy);
      writeJson(root.resolve("after.json"), after);
      require(before.equals(after), "Synthetic copy changed");
    }
    Files.createFile(root.resolve("PASS"));
  }

  private static void checkSpace(Path path) throws IOException {
    FileStore store = Files.getFileStore(path);
    require(
        store.type().equalsIgnoreCase("NTFS") || store.type().equalsIgnoreCase("ext4"),
        "Use local NTFS or the WSL2 Linux filesystem");
    long free = store.getUsableSpace();
    require(
        free >= (20L << 30) && free >= 0.15 * store.getTotalSpace(),
        "Disk preflight stopped (need at least 20 GiB and 15% available)");
  }

  // Grow the file with normal SQLite overflow pages. Dropping the staging table leaves freelist
  // pages, so the final schema and evidence rows are identical across the size cases.
  private static void sizeDatabase(Path file, int delta) throws Exception {
    try (var db = DriverManager.getConnection("jdbc:sqlite:" + file);
        var sql = db.createStatement()) {
      sql.execute("PRAGMA journal_mode=DELETE");
      require(pragma(sql, "auto_vacuum") == 0, "Fixture must retain SQLite freelist pages");
      long pageSize = pragma(sql, "page_size");
      require(DB_LIMIT % pageSize == 0, "Fixture page size must divide 64 MiB");
      long target = DB_LIMIT / pageSize + delta;
      db.setAutoCommit(false);
      sql.execute("CREATE TABLE inventory_smoke_padding (content BLOB)");
      long pages = target - pragma(sql, "page_count") + pragma(sql, "freelist_count");
      require(pages > 0, "Fixture already exceeds its target size");
      try (var insert =
          db.prepareStatement("INSERT INTO inventory_smoke_padding VALUES (zeroblob(?))")) {
        insert.setLong(1, pages * (pageSize - 4));
        insert.executeUpdate();
      }
      sql.execute("DROP TABLE inventory_smoke_padding");
      require(pragma(sql, "page_count") == target, "Unexpected SQLite page count");
      db.commit();
      require(Files.size(file) == target * pageSize, "Unexpected SQLite file size");
    }
  }

  private static long pragma(Statement sql, String name) throws SQLException {
    try (var row = sql.executeQuery("PRAGMA " + name)) {
      if (!row.next()) throw new SQLException("Missing expected pragma " + name);
      return row.getLong(1);
    }
  }

  private static String launch(
      Path jar, String approvedJarHash, Path root, Path copy, boolean json, boolean refuse)
      throws Exception {
    Path run = Files.createDirectory(root.resolve(json ? "json" : "text"));
    Path home = Files.createDirectory(run.resolve("home"));
    Path tmp = Files.createDirectory(run.resolve("tmp"));
    Path never = run.resolve("unexpected-rei-data");
    Path out = run.resolve("stdout");
    Path err = run.resolve("stderr");
    boolean windows = System.getProperty("os.name").startsWith("Windows");
    String java =
        Path.of(System.getProperty("java.home"), "bin", windows ? "java.exe" : "java").toString();
    var command =
        new ArrayList<>(
            List.of(
                java,
                "--enable-native-access=ALL-UNNAMED",
                "-Duser.home=" + home,
                "-Djava.io.tmpdir=" + tmp,
                "-Xlog:class+init=info:file=class-init.log",
                "-jar",
                jar.toString(),
                "--delegation-inventory",
                copy.toString(),
                Integer.toString(GENERATION)));
    if (json) command.add("--json");
    var builder =
        new ProcessBuilder(command)
            .directory(run.toFile())
            .redirectOutput(out.toFile())
            .redirectError(err.toFile());
    builder
        .environment()
        .keySet()
        .removeIf(key -> !CHILD_ENV.contains(key.toUpperCase(Locale.ROOT)));
    builder.environment().put("REI_DATA_DIR", never.toString());
    builder.environment().put("TEMP", tmp.toString());
    builder.environment().put("TMP", tmp.toString());
    builder.environment().put("TMPDIR", tmp.toString());
    verifyJarHash(jar, approvedJarHash);
    long start = System.nanoTime();
    Process process = builder.start();
    boolean completed;
    try {
      process.getOutputStream().close();
      completed = process.waitFor(45, TimeUnit.SECONDS);
    } finally {
      if (process.isAlive()) {
        process.destroyForcibly();
        process.waitFor(5, TimeUnit.SECONDS);
      }
    }
    writeJson(
        run.resolve("process.json"),
        Map.of(
            "exit",
            process.isAlive() ? "unavailable" : process.exitValue(),
            "timedOut",
            !completed,
            "wallMillis",
            TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)));
    require(completed, "Packaged CLI timed out");
    require(process.exitValue() == (refuse ? 5 : 0), "Unexpected packaged CLI exit");
    require(Files.notExists(never, NOFOLLOW_LINKS), "Normal startup created a data directory");
    String init = Files.readString(run.resolve("class-init.log"));
    require(
        init.contains("InventoryCommand")
            && !init.contains("SpringApplication")
            && !init.contains("StorageMigrationCoordinator"),
        "Unexpected startup path");
    String output = Files.readString(out);
    String diagnostics = Files.readString(err);
    for (String value :
        List.of(
            copy.toString(),
            InventoryTest.PAYER,
            InventoryTest.CLAIM,
            InventoryTest.SECOND_CLAIM,
            ORPHAN,
            "secret-project",
            "token-secret",
            "raw-secret")) {
      require(
          !output.contains(value) && !diagnostics.contains(value), "CLI disclosed fixture data");
    }
    return output;
  }

  private static JsonNode checkJson(
      String output, boolean refuse, Map<String, Long> witness, Map<String, Fingerprint> before)
      throws IOException {
    var envelope = JSON.readTree(output);
    var data = envelope.path("data");
    if (refuse) {
      require(
          envelope.path("code").asText().equals("OWNERSHIP_UNAVAILABLE")
              && data.isObject()
              && data.isEmpty(),
          "Refusal included unexpected data");
      return data;
    }
    require(
        envelope.path("code").asText().equals("OK")
            && data.path("generation").asInt() == GENERATION
            && data.path("migration").asText().equals("HOLD"),
        "Unexpected diagnostic decision");
    require(
        data.path("holds").toString().contains("\"INDEPENDENT_RESTORE_NOT_PROVEN\""),
        "Independent restore hold is missing");
    var metrics = data.path("metrics");
    for (String key : List.of("consumed", "unknownAttempts", "unconfirmedExternal")) {
      checkMetric(metrics, key, 1);
    }
    checkMetric(metrics, "migrationHistory", GENERATION);
    for (var db : DATABASES.entrySet()) {
      require(
          data.path("media").path(db.getKey()).asText().equals(before.get(db.getValue()).sha256()),
          "Unexpected DB media fingerprint");
    }
    if (witness.isEmpty()) {
      require(
          data.path("missing").toString().contains("\"W\"")
              && data.path("media").path("W").isMissingNode(),
          "Absent witness must remain unverified");
      for (String key : List.of("matchedIssues", "missingIssues", "orphanIssues")) {
        require(metrics.path(key).isMissingNode(), "Witness absence must not be counted");
      }
    } else {
      require(
          data.path("media").path("W").asText().matches("[a-f0-9]{64}"),
          "Missing witness fingerprint");
      for (var count : witness.entrySet()) checkMetric(metrics, count.getKey(), count.getValue());
    }
    return data;
  }

  private static void checkText(String output, boolean refuse, JsonNode data) throws IOException {
    if (refuse) {
      require(
          output
              .strip()
              .equals(
                  "OWNERSHIP_UNAVAILABLE  HOLD  --delegation-inventory <absolute-offline-copy>"
                      + " <S-version> [--json]"),
          "Unexpected text refusal");
      return;
    }
    int newline = output.indexOf('\n');
    require(
        newline > 0
            && output.substring(0, newline).strip().endsWith("migration=HOLD")
            && JSON.readTree(output.substring(newline + 1)).equals(data),
        "Text and JSON disagree");
  }

  private static void checkMetric(JsonNode metrics, String name, long count) {
    var value = metrics.path(name);
    require(value.isIntegralNumber() && value.asLong() == count, "Unexpected metric " + name);
  }

  private record Fingerprint(
      boolean directory,
      long bytes,
      String created,
      String modified,
      String fileKey,
      String owner,
      String permissions,
      String sha256) {}

  private static Map<String, Fingerprint> snapshot(Path copy) throws Exception {
    var files = new TreeMap<String, Fingerprint>();
    try (var walk = Files.walk(copy)) {
      for (Path file : walk.toList()) {
        var a = Files.readAttributes(file, BasicFileAttributes.class, NOFOLLOW_LINKS);
        require(a.isDirectory() || a.isRegularFile(), "Unexpected file type in synthetic copy");
        var acl = Files.getFileAttributeView(file, AclFileAttributeView.class, NOFOLLOW_LINKS);
        String permissions =
            acl == null
                ? Files.getPosixFilePermissions(file, NOFOLLOW_LINKS).stream()
                    .sorted()
                    .toList()
                    .toString()
                : acl.getAcl().toString();
        files.put(
            copy.relativize(file).toString(),
            new Fingerprint(
                a.isDirectory(),
                a.size(),
                a.creationTime().toString(),
                a.lastModifiedTime().toString(),
                String.valueOf(a.fileKey()),
                Files.getOwner(file, NOFOLLOW_LINKS).getName(),
                permissions,
                a.isDirectory() ? "" : hash(file)));
      }
    }
    return files;
  }

  private static String hash(Path file) throws Exception {
    var digest = MessageDigest.getInstance("SHA-256");
    try (var in =
        new java.security.DigestInputStream(Files.newInputStream(file, NOFOLLOW_LINKS), digest)) {
      in.transferTo(java.io.OutputStream.nullOutputStream());
    }
    return HexFormat.of().formatHex(digest.digest());
  }

  private static void verifyJarHash(Path jar, String approvedJarHash) throws Exception {
    require(approvedJarHash.equals(hash(jar)), "Packaged Rei JAR SHA-256 does not match approval");
  }

  private static void writeJson(Path file, Object data) throws IOException {
    JSON.writerWithDefaultPrettyPrinter().writeValue(file.toFile(), data);
  }

  private static void require(boolean condition, String message) {
    if (!condition) throw new IllegalStateException(message);
  }
}
