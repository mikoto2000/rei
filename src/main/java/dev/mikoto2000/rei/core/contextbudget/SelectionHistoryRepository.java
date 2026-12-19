package dev.mikoto2000.rei.core.contextbudget;

import dev.mikoto2000.rei.storage.StorageDatabase;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

/** Production repository. Legacy summary text has no read or fallback path. */
public final class SelectionHistoryRepository extends ConversationSummaryRepository {
  private final StorageDatabase database;
  private final Path root;

  public SelectionHistoryRepository(Path root) {
    super(root);
    this.root = root.toAbsolutePath().normalize();
    this.database = new StorageDatabase(root);
  }

  public ContextSelectionSnapshot snapshot(String scope) {
    return database.read(db -> {
      try (var query = db.prepareStatement("SELECT record,revision,through_sequence FROM context_selections WHERE scope=?")) {
        query.setString(1, scope);
        try (var rows = query.executeQuery()) {
          if (rows.next()) {
            var value = StorageDatabase.JSON.readValue(rows.getString(1), ContextSelectionSnapshot.class);
            if (!scope.equals(value.scope()) || rows.getLong(2) != value.revision() || rows.getLong(3) != value.throughSequence())
              throw new IllegalStateException("Context selection identity mismatch");
            return value;
          }
        }
      }
      try (var query = db.prepareStatement("SELECT legacy_through,status FROM context_selection_legacy WHERE path=?")) {
        query.setString(1, legacyPath(scope));
        try (var rows = query.executeQuery()) {
          return new ContextSelectionSnapshot(1, scope, 0, 0, rows.next() ? rows.getLong(1) : 0,
              "PENDING", List.of(), Instant.EPOCH);
        }
      }
    });
  }

  @Override
  public ConversationSummary read(String scope) {
    var selected = snapshot(scope);
    return selected.revision() == 0 ? ConversationSummary.empty()
        : new ConversationSummary(BlockSelector.render(selected.blocks()), selected.throughSequence(), selected.updatedAt());
  }

  @Override
  public void save(String scope, ConversationSummary ignored) {
    throw new IllegalStateException("Free-text summaries cannot be stored by the selection repository");
  }

  public ContextSelectionSnapshot commit(String scope, ContextSelectionSnapshot expected, List<ContextBlock> blocks, long through) {
    if (!scope.equals(expected.scope()) || through <= expected.throughSequence()) throw new IllegalArgumentException("Invalid selection cursor");
    var next = new ContextSelectionSnapshot(1, scope, expected.revision() + 1, through, expected.legacyThrough(),
        through < expected.legacyThrough() ? "PARTIAL" : "COMPLETE", blocks, Instant.now());
    database.transaction(db -> {
      long revision = 0;
      try (var query = db.prepareStatement("SELECT revision FROM context_selections WHERE scope=?")) {
        query.setString(1, scope);
        try (var rows = query.executeQuery()) { if (rows.next()) revision = rows.getLong(1); }
      }
      if (revision != expected.revision()) throw new IllegalStateException("Context selection revision changed");
      try (var write = db.prepareStatement("INSERT INTO context_selections VALUES(?,?,?,?) ON CONFLICT(scope) DO UPDATE SET revision=excluded.revision,through_sequence=excluded.through_sequence,record=excluded.record")) {
        write.setString(1, scope); write.setLong(2, next.revision()); write.setLong(3, through);
        write.setString(4, StorageDatabase.JSON.writeValueAsString(next)); write.executeUpdate();
      }
      try (var update = db.prepareStatement("UPDATE context_selection_legacy SET scope=?,status=? WHERE path=? AND (scope IS NULL OR scope=?)")) {
        update.setString(1, scope); update.setString(2, next.state()); update.setString(3, legacyPath(scope)); update.setString(4, scope); update.executeUpdate();
      }
      // Conservative scope protection: do not let existing raw-result retention invalidate a selected exchange.
      try (var delete = db.prepareStatement("DELETE FROM object_references WHERE kind='CONTEXT_SELECTION' AND owner=?")) {
        delete.setString(1, scope); delete.executeUpdate();
      }
      for (String source : blocks.stream().map(ContextBlock::scope).distinct().toList()) {
        String conversation = source.split("/run/|/log|/after-archive-v2/", 2)[0];
        String project = dev.mikoto2000.rei.core.project.ProjectStorage.projectId(conversation);
        try (var protect = db.prepareStatement("INSERT OR IGNORE INTO object_references SELECT id,'CONTEXT_SELECTION',? FROM stored_objects WHERE scope=? AND conversation_key=? AND kind IN ('RAW_RESULT','RAW_RESULT_BODY') AND status='AVAILABLE'")) {
          protect.setString(1, scope); protect.setString(2, project == null ? "" : project);
          protect.setString(3, ContextFiles.key(conversation)); protect.executeUpdate();
        }
      }
      return null;
    });
    return next;
  }

  private String legacyPath(String scope) {
    return root.relativize(ContextFiles.directory(root, scope).resolve("summaries/" + ContextFiles.key(scope) + ".json")).toString().replace('\\', '/');
  }
}
