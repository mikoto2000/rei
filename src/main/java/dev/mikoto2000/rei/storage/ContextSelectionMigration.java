package dev.mikoto2000.rei.storage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/** Local-only inventory. Old files remain immutable; their cursors never become new cursors. */
final class ContextSelectionMigration {
  private ContextSelectionMigration() {}

  static void apply(Connection db, Path root)
      throws IOException, SQLException, java.security.NoSuchAlgorithmException {
    try (var sql = db.createStatement()) {
      sql.execute(
          "CREATE TABLE IF NOT EXISTS context_selections(scope TEXT PRIMARY KEY,revision INTEGER NOT NULL,through_sequence INTEGER NOT NULL,record TEXT NOT NULL)");
      sql.execute(
          "CREATE TABLE IF NOT EXISTS context_selection_legacy(path TEXT PRIMARY KEY,sha256 TEXT NOT NULL,legacy_through INTEGER NOT NULL,scope TEXT,status TEXT NOT NULL)");
    }
    var available = summaryFiles(root);
    try (var sql = db.createStatement();
        var rows = sql.executeQuery("SELECT path FROM context_selection_legacy")) {
      while (rows.next()) {
        Path source = root.resolve(rows.getString(1)).normalize();
        if (!source.startsWith(root))
          throw new IOException("Unsafe legacy selection inventory path");
        available.add(source);
      }
    }
    if (available.isEmpty()) {
      ContextSourceReconciliation.apply(db, root, java.util.Map.of());
      verify(db);
      return;
    }
    var known = new HashSet<String>();
    try (var sql = db.createStatement();
        var rows = sql.executeQuery("SELECT session_id FROM sessions")) {
      while (rows.next()) known.add(rows.getString(1));
    }
    discoverLogs(root.resolve("conversations"), known);
    Path projects = root.resolve("projects");
    if (Files.isDirectory(projects, LinkOption.NOFOLLOW_LINKS)) {
      try (var dirs = Files.newDirectoryStream(projects)) {
        for (Path dir : dirs) {
          StorageBackup.requireSafePath(dir);
          UUID.fromString(StorageBackup.fileName(dir));
          discoverLogs(dir.resolve("conversations"), known);
        }
      }
    }
    var scopes = new java.util.HashMap<String, ContextSourceReconciliation.Scope>();
    for (String conversation : known) {
      remember(
          root,
          available,
          scopes,
          conversation,
          new ContextSourceReconciliation.Scope(conversation, "turn", "", ""));
      remember(
          root,
          available,
          scopes,
          conversation + "/log",
          new ContextSourceReconciliation.Scope(conversation, "log", "", ""));
      String project = StorageObjectRegistry.scope(conversation);
      String key = StorageObjectRegistry.key(conversation);
      try (var query =
          db.prepareStatement(
              "SELECT run_id,status FROM turns WHERE project_id=? AND conversation_key=? ORDER BY ordinal")) {
        query.setString(1, project);
        query.setString(2, key);
        try (var rows = query.executeQuery()) {
          while (rows.next()) {
            String run = rows.getString(1);
            remember(
                root,
                available,
                scopes,
                conversation + "/run/" + run,
                new ContextSourceReconciliation.Scope(conversation, "run", run, ""));
            if (Set.of("FAILED", "CANCELLED").contains(rows.getString(2))) {
              remember(
                  root,
                  available,
                  scopes,
                  dev.mikoto2000.rei.context.CancelledTaskHistory.summaryKey(conversation, run),
                  new ContextSourceReconciliation.Scope(conversation, "turn", "", run));
              remember(
                  root,
                  available,
                  scopes,
                  dev.mikoto2000.rei.context.CancelledTaskHistory.summaryKey(
                      conversation + "/log", run),
                  new ContextSourceReconciliation.Scope(conversation, "log", "", run));
            }
          }
        }
      }
    }
    inventory(db, root, root.resolve("state/context/summaries"), scopes.keySet());
    if (Files.isDirectory(projects, LinkOption.NOFOLLOW_LINKS)) {
      try (var dirs = Files.newDirectoryStream(projects)) {
        for (Path dir : dirs)
          inventory(db, root, dir.resolve("state/context/summaries"), scopes.keySet());
      }
    }
    ContextSourceReconciliation.apply(db, root, scopes);
    verify(db);
  }

  private static void remember(
      Path root,
      Set<Path> available,
      java.util.Map<String, ContextSourceReconciliation.Scope> scopes,
      String key,
      ContextSourceReconciliation.Scope scope) {
    String project = StorageObjectRegistry.scope(key);
    Path directory =
        (project.isEmpty() ? root : root.resolve("projects").resolve(project))
            .resolve("state/context/summaries");
    if (available.contains(directory.resolve(StorageObjectRegistry.key(key) + ".json")))
      scopes.put(key, scope);
  }

  private static Set<Path> summaryFiles(Path root) throws IOException {
    var files = new HashSet<Path>();
    summaryFiles(root.resolve("state/context/summaries"), files);
    Path projects = root.resolve("projects");
    if (Files.isDirectory(projects, LinkOption.NOFOLLOW_LINKS)) {
      try (var directories = Files.newDirectoryStream(projects)) {
        for (Path directory : directories) {
          StorageBackup.requireSafePath(directory);
          summaryFiles(directory.resolve("state/context/summaries"), files);
        }
      }
    }
    return files;
  }

  private static void summaryFiles(Path directory, Set<Path> result) throws IOException {
    StorageBackup.requireSafePath(directory);
    if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) return;
    try (var files = Files.newDirectoryStream(directory, "*.json")) {
      for (Path file : files) {
        StorageBackup.requireSafePath(file);
        result.add(file);
      }
    }
  }

  private static void discoverLogs(Path directory, Set<String> known) throws IOException {
    StorageBackup.requireSafePath(directory);
    if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) return;
    try (var files = Files.newDirectoryStream(directory, "*.jsonl")) {
      for (Path file : files) {
        StorageBackup.requireSafePath(file);
        try (var lines = Files.newBufferedReader(file)) {
          String line;
          while ((line = lines.readLine()) != null) {
            if (line.isBlank()) continue;
            // Parse only the identity; never interpret displayed text as a protocol payload.
            try {
              var row = StorageDatabase.JSON.readTree(line);
              if (row != null && row.path("conversationId").isTextual())
                known.add(row.path("conversationId").textValue());
            } catch (com.fasterxml.jackson.core.JsonProcessingException malformed) {
              // The ordinary log reader skips malformed lines. Reconciliation diagnoses
              // missing explicit positions without turning that policy into a global outage.
            }
          }
        }
      }
    }
  }

  private static void inventory(Connection db, Path root, Path directory, Set<String> keys)
      throws IOException, SQLException, java.security.NoSuchAlgorithmException {
    StorageBackup.requireSafePath(directory);
    if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) return;
    try (var files = Files.newDirectoryStream(directory, "*.json")) {
      for (Path file : files) {
        StorageBackup.requireSafePath(file);
        String relative = root.relativize(file).toString().replace('\\', '/');
        String matched = null;
        for (String key : keys) {
          String project = StorageObjectRegistry.scope(key);
          Path parent =
              (project.isEmpty() ? root : root.resolve("projects").resolve(project))
                  .resolve("state/context/summaries");
          String hash =
              UUID.nameUUIDFromBytes(key.getBytes(java.nio.charset.StandardCharsets.UTF_8))
                  .toString();
          if (directory.equals(parent) && StorageBackup.fileName(file).equals(hash + ".json")) {
            if (matched != null && !matched.equals(key))
              throw new IOException("Ambiguous legacy context identity");
            matched = key;
          }
        }
        long through = 0;
        String status = matched == null ? "UNRESOLVED" : "PENDING";
        try {
          var row = StorageDatabase.JSON.readTree(Files.readString(file));
          var cursor = row.get("throughSequence");
          if (cursor == null
              || !cursor.isIntegralNumber()
              || !cursor.canConvertToLong()
              || cursor.longValue() < 0) status = "BLOCKED";
          else through = cursor.longValue();
        } catch (IOException malformed) {
          status = "BLOCKED";
        }
        try (var insert =
            db.prepareStatement(
                "INSERT OR IGNORE INTO context_selection_legacy VALUES(?,?,?,?,?)")) {
          insert.setString(1, relative);
          insert.setString(2, StorageBackup.hash(file));
          insert.setLong(3, through);
          insert.setString(4, matched);
          insert.setString(5, status);
          insert.executeUpdate();
        }
      }
    }
  }

  static void verify(Connection db) throws SQLException {
    try (var sql = db.createStatement()) {
      sql.executeQuery(
              "SELECT scope,revision,through_sequence,record FROM context_selections LIMIT 0")
          .close();
      sql.executeQuery(
              "SELECT path,sha256,legacy_through,scope,status FROM context_selection_legacy LIMIT 0")
          .close();
    }
  }
}
