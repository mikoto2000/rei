package dev.mikoto2000.rei.storage;

import java.util.Map;

/** SQLite boundary for opaque context snapshots; no dependency on chat or model classes. */
final class ContextSelectionStorage {
  private final StorageDatabase database;

  ContextSelectionStorage(StorageDatabase database) {
    this.database = database;
  }

  String read(String scope) {
    return database.read(db -> {
      try (var query =
          db.prepareStatement(
              "SELECT record,revision,through_sequence FROM context_selections WHERE scope=?")) {
        query.setString(1, scope);
        try (var rows = query.executeQuery()) {
          if (!rows.next()) return null;
          var value = StorageDatabase.JSON.readTree(rows.getString(1));
          if (!scope.equals(value.path("scope").asText())
              || rows.getLong(2) != value.path("revision").asLong(-1)
              || rows.getLong(3) != value.path("throughSequence").asLong(-1))
            throw new IllegalStateException("Context selection metadata mismatch");
          return rows.getString(1);
        }
      }
    });
  }

  long legacyThrough(String path) {
    return database.read(db -> {
      try (var query =
          db.prepareStatement(
              "SELECT legacy_through,status FROM context_selection_legacy WHERE path=?")) {
        query.setString(1, path);
        try (var rows = query.executeQuery()) {
          return !rows.next()
              ? 0L
              : "BLOCKED".equals(rows.getString(2)) ? Long.MAX_VALUE : rows.getLong(1);
        }
      }
    });
  }

  static void recordGap(
      java.sql.Connection db, String scope, long safe, long position, String source, String reason)
      throws java.sql.SQLException, java.io.IOException {
    var gaps = StorageDatabase.JSON.createArrayNode();
    long required = position;
    try (var query =
        db.prepareStatement(
            "SELECT verified_through,required_through,gaps FROM context_selection_rebuild WHERE scope=?")) {
      query.setString(1, scope);
      try (var rows = query.executeQuery()) {
        if (rows.next()) {
          gaps =
              (com.fasterxml.jackson.databind.node.ArrayNode)
                  StorageDatabase.JSON.readTree(rows.getString(3));
          if (!gaps.isEmpty()) safe = Math.min(safe, rows.getLong(1));
          required = Math.max(required, rows.getLong(2));
        }
      }
    }
    var gap =
        StorageDatabase.JSON
            .createObjectNode()
            .put("position", position)
            .put("source", source)
            .put("reason", reason);
    boolean present = false;
    for (var existing : gaps)
      if (existing.path("position").isIntegralNumber()
          && existing.path("position").longValue() == position
          && java.util.Objects.equals(existing.path("source").asText(null), source)
          && java.util.Objects.equals(existing.path("reason").asText(null), reason)) present = true;
    if (!present) gaps.add(gap);
    try (var write =
        db.prepareStatement(
            "INSERT INTO context_selection_rebuild VALUES(?,?,?,?,?) ON CONFLICT(scope) DO UPDATE SET state=excluded.state,verified_through=excluded.verified_through,required_through=excluded.required_through,gaps=excluded.gaps")) {
      write.setString(1, scope);
      write.setString(2, safe > 0 ? "PARTIAL" : "BLOCKED");
      write.setLong(3, safe);
      write.setLong(4, required);
      write.setString(5, gaps.toString());
      write.executeUpdate();
    }
  }

  long sourceThrough(String scope) {
    return database.read(db -> {
      try (var query =
          db.prepareStatement(
              "SELECT verified_through,gaps FROM context_selection_rebuild WHERE scope=?")) {
        query.setString(1, scope);
        try (var rows = query.executeQuery()) {
          return rows.next() && !"[]".equals(rows.getString(2)) ? rows.getLong(1) : Long.MAX_VALUE;
        }
      }
    });
  }

  void commit(
      String scope,
      long expectedRevision,
      long revision,
      long through,
      String record,
      String legacyPath,
      String state,
      Map<String, String> conversations,
      Runnable verifySources,
      Runnable beforeCommit) {
    database.withWriterLock(() -> {
      if (beforeCommit != null) beforeCommit.run();
      verifySources.run();
      if (beforeCommit != null) beforeCommit.run();
      database.transactionGuarded(
          db -> {
            writeRecord(
                db,
                scope,
                expectedRevision,
                revision,
                through,
                record,
                legacyPath,
                state,
                conversations);
            return null;
          },
          beforeCommit);
    });
  }

  /** SQL transition shared by the production transaction and crash-recovery verification. */
  static void writeRecord(
      java.sql.Connection db,
      String scope,
      long expectedRevision,
      long revision,
      long through,
      String record,
      String legacyPath,
      String state,
      Map<String, String> conversations)
      throws java.sql.SQLException {
    try (var barrier =
        db.prepareStatement(
            "SELECT verified_through,gaps FROM context_selection_rebuild WHERE scope=?")) {
      barrier.setString(1, scope);
      try (var rows = barrier.executeQuery()) {
        if (rows.next() && !"[]".equals(rows.getString(2)) && through > rows.getLong(1))
          throw new IllegalStateException("Context selection source gap blocks cursor advancement");
      }
    }
    long existing = 0;
    try (var query = db.prepareStatement("SELECT revision FROM context_selections WHERE scope=?")) {
      query.setString(1, scope);
      try (var rows = query.executeQuery()) {
        if (rows.next()) existing = rows.getLong(1);
      }
    }
    if (existing != expectedRevision || revision != expectedRevision + 1)
      throw new IllegalStateException("Context selection revision changed");
    try (var write =
        db.prepareStatement(
            "INSERT INTO context_selections VALUES(?,?,?,?) ON CONFLICT(scope) DO UPDATE SET revision=excluded.revision,through_sequence=excluded.through_sequence,record=excluded.record")) {
      write.setString(1, scope);
      write.setLong(2, revision);
      write.setLong(3, through);
      write.setString(4, record);
      write.executeUpdate();
    }
    try (var update =
        db.prepareStatement(
            "UPDATE context_selection_legacy SET scope=?,status=? WHERE path=? AND (scope IS NULL OR scope=?)")) {
      update.setString(1, scope);
      update.setString(2, state);
      update.setString(3, legacyPath);
      update.setString(4, scope);
      update.executeUpdate();
    }
    try (var update =
        db.prepareStatement(
            "UPDATE context_selection_rebuild SET state=CASE WHEN ?>=required_through THEN 'COMPLETE' ELSE 'PARTIAL' END WHERE scope=? AND gaps='[]'")) {
      update.setLong(1, through);
      update.setString(2, scope);
      update.executeUpdate();
    }
    try (var delete =
        db.prepareStatement(
            "DELETE FROM object_references WHERE kind='CONTEXT_SELECTION' AND owner=?")) {
      delete.setString(1, scope);
      delete.executeUpdate();
    }
    for (var conversation : conversations.entrySet()) {
      try (var protect =
          db.prepareStatement(
              "INSERT OR IGNORE INTO object_references SELECT id,'CONTEXT_SELECTION',? FROM stored_objects WHERE scope=? AND conversation_key=? AND kind='RAW_RESULT' AND status='AVAILABLE'")) {
        protect.setString(1, scope);
        protect.setString(2, conversation.getValue());
        protect.setString(3, conversation.getKey());
        protect.executeUpdate();
      }
    }
  }
}
