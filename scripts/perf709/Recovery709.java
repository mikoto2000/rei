package dev.mikoto2000.rei.fixedreview;

import dev.mikoto2000.rei.storage.StorageDatabase;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.DriverManager;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.sqlite.SQLiteConnection;

final class Recovery709 {
  private Recovery709() {}

  static void restore(Path root) throws Exception {
    var backup = root.resolve("backup");
    // The live owner binds the original installation identity. Restore pages in its disposable
    // fixture after releasing ParentBoot, while keeping the original file identities in place.
    for (String name : List.of("approvals.db", "data/storage.db")) {
      var destination = root.resolve(name);
      var image = backup.resolve(destination.getFileName());
      long start = System.nanoTime();
      try (var connection = DriverManager.getConnection("jdbc:sqlite:" + destination)) {
        var sqlite = connection.unwrap(SQLiteConnection.class);
        if (sqlite.getDatabase().restore("main", image.toString(), null) != 0)
          throw new IllegalStateException("Synthetic SQLite restore failed");
      }
      FixedReview709.emit("restore", Map.of("media", name, "ns", System.nanoTime() - start));
    }
    long start = System.nanoTime();
    var target = root.resolve("independent");
    long count = 0;
    try (var paths = Files.list(backup.resolve("independent"))) {
      for (Path file : paths.sorted().toList()) {
        Path same = target.resolve(file.getFileName());
        if (!Files.isRegularFile(same) || !descriptor(file).equals(descriptor(same)))
          throw new IllegalStateException("Independent media differs from the stopped checkpoint");
        count++;
      }
    }
    FixedReview709.emit("restore-media-check", Map.of("media", "independent", "files", count,
        "ns", System.nanoTime() - start));
  }

  static void inventoryAndBackup(Path root, JdbcTemplate business, StorageDatabase storage) throws Exception {
    var cFile = root.resolve("approvals.db");
    var sFile = root.resolve("data/storage.db");
    volumes(root, "before-checkpoint");
    var cLogical = new LinkedHashMap<String, Long>();
    cLogical.put("eventBytes", cBytes(business, "event", "review_events"));
    cLogical.put("findingBytes", cBytes(business, "finding", "review_findings"));
    // The Change Set table may contain snapshots shared within the same database.
    cLogical.put("changeSetRows", business.queryForObject("SELECT count(*) FROM text_change_sets", Long.class));
    cLogical.put("changeSetTextBytes", cBytes(business, "baseline", "text_change_sets")
        + cBytes(business, "proposed", "text_change_sets"));
    var sLogical = storage.read(c -> {
      var values = new LinkedHashMap<String, Long>();
      try (var sql = c.createStatement(); var rows = sql.executeQuery("""
          SELECT count(*), coalesce(sum(size),0) FROM delegation_snapshots
          """)) {
        if (!rows.next()) throw new IllegalStateException("Missing protected snapshot tally");
        values.put("protectedSnapshotRows", rows.getLong(1));
        values.put("protectedSnapshotBytes", rows.getLong(2));
      }
      return values;
    });
    FixedReview709.emit("logical-volume", Map.of("c", cLogical, "s", sLogical));
    for (Path path : List.of(cFile, sFile)) {
      long start = System.nanoTime();
      try (var c = DriverManager.getConnection("jdbc:sqlite:" + path);
           var statement = c.createStatement(); var rows = statement.executeQuery("PRAGMA wal_checkpoint(FULL)")) {
        if (!rows.next()) throw new IllegalStateException("Missing checkpoint result");
        int busy = rows.getInt(1);
        FixedReview709.emit("checkpoint", Map.of("db", path.getFileName().toString(),
            "ns", System.nanoTime() - start, "busy", busy,
            "walFrames", rows.getInt(2), "checkpointed", rows.getInt(3)));
        if (busy != 0) throw new IllegalStateException("Checkpoint was busy");
      }
    }
    volumes(root, "after-checkpoint");
    var backup = Files.createDirectory(root.resolve("backup"));
    var media = new LinkedHashMap<String, Map<String, Object>>();
    for (Path original : List.of(cFile, sFile)) {
      var name = original.getFileName().toString();
      var copy = backup.resolve(name);
      long start = System.nanoTime();
      try (var c = DriverManager.getConnection("jdbc:sqlite:" + original);
           var sql = c.prepareStatement("VACUUM INTO ?")) {
        sql.setString(1, copy.toString());
        sql.execute();
      }
      long elapsed = System.nanoTime() - start;
      checkSqlite(copy);
      media.put(name, descriptor(copy));
      FixedReview709.emit("backup", Map.of("media", name, "ns", elapsed));
    }
    var independent = root.resolve("independent");
    var destination = Files.createDirectory(backup.resolve("independent"));
    long witnessStart = System.nanoTime();
    try (var entries = Files.list(independent)) {
      for (Path witness : entries.sorted().toList()) {
        if (!Files.isRegularFile(witness) || Files.isSymbolicLink(witness)) continue;
        Path out = destination.resolve(witness.getFileName());
        Files.copy(witness, out);
        var hash = descriptor(out);
        if (!descriptor(witness).equals(hash)) throw new IllegalStateException("Witness copy differs");
        media.put("independent/" + witness.getFileName(), hash);
      }
    }
    FixedReview709.emit("backup", Map.of("media", "independent", "ns", System.nanoTime() - witnessStart));
    FixedReview709.emit("backup-inventory", Map.of("media", media));
  }

  private static long cBytes(JdbcTemplate db, String field, String table) {
    return db.queryForObject("SELECT coalesce(sum(length(CAST(" + field + " AS BLOB))),0) FROM " + table, Long.class);
  }

  private static Map<String, Object> descriptor(Path file) throws Exception {
    var digest = MessageDigest.getInstance("SHA-256");
    try (var in = Files.newInputStream(file)) {
      var bytes = new byte[65536];
      int read;
      while ((read = in.read(bytes)) >= 0) digest.update(bytes, 0, read);
    }
    return Map.of("bytes", Files.size(file), "sha256", HexFormat.of().formatHex(digest.digest()));
  }

  private static void checkSqlite(Path file) throws Exception {
    long start = System.nanoTime();
    try (var connection = DriverManager.getConnection("jdbc:sqlite:" + file.toUri() + "?mode=ro");
         var sql = connection.createStatement(); var rows = sql.executeQuery("PRAGMA quick_check")) {
      if (!rows.next() || !"ok".equals(rows.getString(1)) || rows.next())
        throw new IllegalStateException("Backed-up SQLite image failed quick_check");
    }
    FixedReview709.emit("backup-check", Map.of("media", file.getFileName().toString(),
        "outcome", "ok", "ns", System.nanoTime() - start));
  }

  private static void volumes(Path root, String phase) throws Exception {
    var physical = new LinkedHashMap<String, Map<String, Long>>();
    for (String name : List.of("approvals.db", "approvals.db-wal", "approvals.db-shm",
        "data/storage.db", "data/storage.db-wal", "data/storage.db-shm", "independent")) {
      Path path = root.resolve(name);
      long count = 0;
      long bytes = 0;
      if (Files.exists(path)) {
        try (var entries = Files.walk(path)) {
          for (var file : entries.filter(Files::isRegularFile).toList()) {
            count++;
            bytes += Files.size(file);
          }
        }
      }
      physical.put(name, Map.of("files", count, "bytes", bytes));
    }
    FixedReview709.emit("physical-volume", Map.of("phase", phase, "media", physical));
  }
}
