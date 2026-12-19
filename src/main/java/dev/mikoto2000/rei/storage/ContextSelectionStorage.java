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
      Runnable verifySources) {
    database.withWriterLock(() -> {
      verifySources.run();
      database.transaction(db -> {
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
      });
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
