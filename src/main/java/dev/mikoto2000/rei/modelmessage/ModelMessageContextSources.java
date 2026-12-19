package dev.mikoto2000.rei.modelmessage;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;

/** Durable occurrence coordinates. A trace ordinal or matching text is never a Run position. */
final class ModelMessageContextSources {
  static final long SEGMENT = 1_000_000_000L;

  private ModelMessageContextSources() {}

  static void create(Connection db) throws SQLException {
    try (var sql = db.createStatement()) {
      sql.execute(
          "CREATE TABLE model_message_context_segments(project TEXT NOT NULL,root_path TEXT NOT NULL,conversation TEXT NOT NULL,run TEXT NOT NULL,segment INTEGER NOT NULL,closed INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(project,root_path,conversation,run,segment))");
      sql.execute(
          "CREATE TABLE model_message_context_sources(project TEXT NOT NULL,root_path TEXT NOT NULL,conversation TEXT NOT NULL,run TEXT NOT NULL,segment INTEGER NOT NULL,sequence INTEGER NOT NULL,source_key TEXT NOT NULL,payload_id TEXT NOT NULL,sha256 TEXT NOT NULL,PRIMARY KEY(project,root_path,conversation,run,sequence),UNIQUE(project,root_path,conversation,run,segment,source_key))");
      sql.execute(
          "CREATE TABLE model_message_context_requests(project TEXT NOT NULL,root_path TEXT NOT NULL,conversation TEXT NOT NULL,run TEXT NOT NULL,request_key TEXT NOT NULL,segment INTEGER NOT NULL,through_sequence INTEGER NOT NULL,PRIMARY KEY(project,root_path,conversation,run,request_key))");
      sql.execute(
          "CREATE TABLE model_message_context_terminals(project TEXT NOT NULL,root_path TEXT NOT NULL,conversation TEXT NOT NULL,run TEXT NOT NULL,payload_id TEXT NOT NULL,sha256 TEXT NOT NULL,PRIMARY KEY(project,root_path,conversation,run))");
    }
  }

  static long begin(Connection db, ModelMessagePayloadStore.Scope scope, String run)
      throws SQLException {
    long next;
    try (var query =
        db.prepareStatement(
            "SELECT COALESCE(MAX(segment),0)+1 FROM model_message_context_segments WHERE project=? AND root_path=? AND conversation=? AND run=?")) {
      bind(query, scope.project(), scope.root(), scope.conversation(), run);
      try (var rows = query.executeQuery()) {
        next = rows.getLong(1);
      }
    }
    if (next < 1 || next > (Long.MAX_VALUE - SEGMENT) / SEGMENT) throw invalid();
    try (var close =
        db.prepareStatement(
            "UPDATE model_message_context_segments SET closed=1 WHERE project=? AND root_path=? AND conversation=? AND run=?")) {
      bind(close, scope.project(), scope.root(), scope.conversation(), run);
      close.executeUpdate();
    }
    try (var insert =
        db.prepareStatement("INSERT INTO model_message_context_segments VALUES(?,?,?,?,?,0)")) {
      bind(insert, scope.project(), scope.root(), scope.conversation(), run, next);
      insert.executeUpdate();
    }
    return next;
  }

  static void request(
      Connection db,
      ModelMessagePayloadStore.Scope scope,
      String run,
      String key,
      long segment,
      long through)
      throws SQLException {
    if (through < segment * SEGMENT || through / SEGMENT != segment) throw invalid();
    try (var known =
        db.prepareStatement(
            "SELECT count(*) FROM model_message_context_segments WHERE project=? AND root_path=? AND conversation=? AND run=? AND segment=? AND closed=0")) {
      bind(known, scope.project(), scope.root(), scope.conversation(), run, segment);
      try (var rows = known.executeQuery()) {
        if (rows.getInt(1) != 1) return;
      }
    }
    try (var insert =
        db.prepareStatement(
            "INSERT OR IGNORE INTO model_message_context_requests VALUES(?,?,?,?,?,?,?)")) {
      bind(insert, scope.project(), scope.root(), scope.conversation(), run, key, segment, through);
      insert.executeUpdate();
    }
    try (var query =
        db.prepareStatement(
            "SELECT segment,through_sequence FROM model_message_context_requests WHERE project=? AND root_path=? AND conversation=? AND run=? AND request_key=?")) {
      bind(query, scope.project(), scope.root(), scope.conversation(), run, key);
      try (var rows = query.executeQuery()) {
        if (!rows.next() || (rows.getLong(1) != segment || rows.getLong(2) != through))
          throw invalid();
      }
    }
  }

  static void response(
      Connection db,
      ModelMessagePayloadStore.Scope scope,
      String run,
      String key,
      String role,
      ModelMessagePayloadStore.Ref ref)
      throws SQLException {
    try (var query =
        db.prepareStatement(
            "SELECT segment,through_sequence FROM model_message_context_requests WHERE project=? AND root_path=? AND conversation=? AND run=? AND request_key=?")) {
      bind(query, scope.project(), scope.root(), scope.conversation(), run, key);
      try (var rows = query.executeQuery()) {
        if (rows.next())
          record(db, scope, run, rows.getLong(1), key + "/" + role, ref, rows.getLong(2));
      }
    }
  }

  static void record(
      Connection db,
      ModelMessagePayloadStore.Scope scope,
      String run,
      long segment,
      String key,
      ModelMessagePayloadStore.Ref ref,
      long through)
      throws SQLException {
    Message message = read(db, scope, run, ref);
    if (!(message instanceof AssistantMessage) && !(message instanceof ToolResponseMessage)) return;
    try (var query =
        db.prepareStatement(
            "SELECT sequence,payload_id,sha256 FROM model_message_context_sources WHERE project=? AND root_path=? AND conversation=? AND run=? AND segment=? AND source_key=?")) {
      bind(query, scope.project(), scope.root(), scope.conversation(), run, segment, key);
      try (var rows = query.executeQuery()) {
        if (rows.next()) {
          var previous = new ModelMessagePayloadStore.Ref(rows.getString(2), rows.getString(3));
          if (previous.equals(ref)) return;
          Message old = read(db, scope, run, previous);
          if (!(old instanceof ToolResponseMessage a)
              || !(message instanceof ToolResponseMessage b)
              || a.getResponses().size() > b.getResponses().size()
              || !b.getResponses().subList(0, a.getResponses().size()).equals(a.getResponses()))
            throw invalid();
          try (var update =
              db.prepareStatement(
                  "UPDATE model_message_context_sources SET payload_id=?,sha256=? WHERE project=? AND root_path=? AND conversation=? AND run=? AND sequence=?")) {
            bind(
                update,
                ref.id(),
                ref.sha256(),
                scope.project(),
                scope.root(),
                scope.conversation(),
                run,
                rows.getLong(1));
            update.executeUpdate();
          }
          return;
        }
      }
    }
    long sequence;
    try (var query =
        db.prepareStatement(
            "SELECT MAX(COALESCE(MAX(sequence),?),?)+1 FROM model_message_context_sources WHERE project=? AND root_path=? AND conversation=? AND run=? AND segment=?")) {
      bind(
          query,
          Math.multiplyExact(segment, SEGMENT),
          through,
          scope.project(),
          scope.root(),
          scope.conversation(),
          run,
          segment);
      try (var rows = query.executeQuery()) {
        sequence = rows.getLong(1);
      }
    }
    if (segment < 1 || sequence / SEGMENT != segment) throw invalid();
    try (var query =
        db.prepareStatement(
            "SELECT count(*) FROM model_message_context_segments WHERE project=? AND root_path=? AND conversation=? AND run=? AND segment=? AND closed=0")) {
      bind(query, scope.project(), scope.root(), scope.conversation(), run, segment);
      try (var rows = query.executeQuery()) {
        if (rows.getInt(1) != 1) throw invalid();
      }
    }
    try (var insert =
        db.prepareStatement(
            "INSERT INTO model_message_context_sources VALUES(?,?,?,?,?,?,?,?,?)")) {
      bind(
          insert,
          scope.project(),
          scope.root(),
          scope.conversation(),
          run,
          segment,
          sequence,
          key,
          ref.id(),
          ref.sha256());
      insert.executeUpdate();
    }
  }

  static Message read(
      Connection db,
      ModelMessagePayloadStore.Scope scope,
      String run,
      ModelMessagePayloadStore.Ref ref)
      throws SQLException {
    byte[] body = ModelMessagePayloadStore.read(db, scope, ref);
    try (var query =
        db.prepareStatement(
            "SELECT count(*) FROM model_message_payloads p WHERE p.id=? AND p.run=? AND EXISTS(SELECT 1 FROM model_message_receipts r WHERE r.project=p.project AND r.root_path=p.root_path AND r.conversation=p.conversation AND r.run=p.run AND r.payload_id=p.id AND r.sha256=p.sha256) AND EXISTS(SELECT 1 FROM model_message_references r WHERE r.payload_id=p.id)")) {
      bind(query, ref.id(), run);
      try (var rows = query.executeQuery()) {
        if (rows.getInt(1) != 1) throw invalid();
      }
    }
    return new ModelMessageCodec().decode(body);
  }

  static ModelMessagePayloadStore.ContextPrefix prefix(
      Connection db,
      String project,
      String conversation,
      String run,
      long required,
      String expectedRoot)
      throws SQLException {
    var sources = new ArrayList<ModelMessagePayloadStore.ContextSource>();
    if (required == 0) return finish(sources, 0, null, 0);
    if (db == null || !available(db) || required / SEGMENT < 1)
      return finish(sources, required, "RUN_SOURCE_MAPPING_UNAVAILABLE", 1);
    String root = expectedRoot;
    boolean mapped = false;
    try (var query =
        db.prepareStatement(
            "SELECT DISTINCT root_path FROM model_message_context_segments WHERE project=? AND conversation=? AND run=? AND (? IS NULL OR root_path=?)")) {
      bind(query, project, conversation, run, expectedRoot, expectedRoot);
      try (var rows = query.executeQuery()) {
        while (rows.next()) {
          mapped = true;
          if (root == null) root = rows.getString(1);
          else if (!root.equals(rows.getString(1)))
            return finish(sources, required, "AMBIGUOUS_CONTEXT_ROOT", 1);
        }
      }
    }
    if (!mapped || root == null || root.isBlank())
      return finish(sources, required, "RUN_SOURCE_MAPPING_UNAVAILABLE", 1);
    var scope = new ModelMessagePayloadStore.Scope(project, root, conversation);
    long expectedSegment = 1;
    long targetSegment = required / SEGMENT;
    try (var query =
        db.prepareStatement(
            "SELECT segment,closed FROM model_message_context_segments WHERE project=? AND root_path=? AND conversation=? AND run=? AND segment<=? ORDER BY segment")) {
      bind(query, project, root, conversation, run, targetSegment);
      try (var segments = query.executeQuery()) {
        while (segments.next()) {
          long segment = segments.getLong(1);
          if (segment != expectedSegment)
            return finish(
                sources, required, "MISSING_CONTEXT_SEGMENT", expectedSegment * SEGMENT + 1);
          long expected = segment * SEGMENT + 1;
          try (var records =
              db.prepareStatement(
                  "SELECT sequence,payload_id,sha256 FROM model_message_context_sources WHERE project=? AND root_path=? AND conversation=? AND run=? AND segment=? AND sequence<=? ORDER BY sequence")) {
            bind(records, project, root, conversation, run, segment, required);
            try (var rows = records.executeQuery()) {
              while (rows.next()) {
                long sequence = rows.getLong(1);
                if (sequence != expected)
                  return finish(sources, required, "MISSING_CONTEXT_OCCURRENCE", expected);
                var ref = new ModelMessagePayloadStore.Ref(rows.getString(2), rows.getString(3));
                try {
                  Message message = read(db, scope, run, ref);
                  if (!(message instanceof AssistantMessage)
                      && !(message instanceof ToolResponseMessage)) throw invalid();
                  sources.add(new ModelMessagePayloadStore.ContextSource(sequence, ref, message));
                } catch (IllegalStateException | IllegalArgumentException invalid) {
                  return finish(sources, required, sourceProblem(db, scope, run, ref), sequence);
                }
                expected++;
              }
            }
          }
          if (segment == targetSegment && expected <= required)
            return finish(sources, required, "MISSING_CONTEXT_OCCURRENCE", expected);
          if (segment < targetSegment && segments.getInt(2) != 1)
            return finish(sources, required, "UNCLOSED_CONTEXT_SEGMENT", expected);
          expectedSegment++;
        }
      }
    }
    if (expectedSegment <= targetSegment)
      return finish(sources, required, "MISSING_CONTEXT_SEGMENT", expectedSegment * SEGMENT + 1);
    return finish(sources, required, null, 0);
  }

  private static String sourceProblem(
      Connection db,
      ModelMessagePayloadStore.Scope scope,
      String run,
      ModelMessagePayloadStore.Ref ref)
      throws SQLException {
    try (var query =
        db.prepareStatement(
            "SELECT p.project,p.root_path,p.conversation,p.run,p.sha256,EXISTS(SELECT 1 FROM model_message_receipts r WHERE r.project=p.project AND r.root_path=p.root_path AND r.conversation=p.conversation AND r.run=p.run AND r.payload_id=p.id AND r.sha256=p.sha256),EXISTS(SELECT 1 FROM model_message_references r WHERE r.payload_id=p.id) FROM model_message_payloads p WHERE p.id=?")) {
      bind(query, ref.id());
      try (var row = query.executeQuery()) {
        if (!row.next()) return "MISSING_CONTEXT_PAYLOAD";
        if (!scope.project().equals(row.getString(1))
            || !scope.root().equals(row.getString(2))
            || !scope.conversation().equals(row.getString(3))
            || !run.equals(row.getString(4))
            || !ref.sha256().equals(row.getString(5))
            || row.getInt(6) != 1) return "INVALID_CONTEXT_SOURCE_IDENTITY";
        if (row.getInt(7) != 1) return "MISSING_CONTEXT_REFERENCE";
        return "INVALID_CONTEXT_PAYLOAD";
      }
    }
  }

  private static ModelMessagePayloadStore.ContextPrefix finish(
      List<ModelMessagePayloadStore.ContextSource> sources,
      long required,
      String reason,
      long position) {
    var boundaries =
        ModelMessageTransactions.completePrefixes(
            sources.stream().map(ModelMessagePayloadStore.ContextSource::message).toList());
    int count = boundaries.isEmpty() ? 0 : boundaries.getLast();
    long through = count == 0 ? 0 : sources.get(count - 1).sequence();
    if (count < sources.size() && reason == null) {
      reason = "INCOMPLETE_CONTEXT_EXCHANGE";
      position = sources.get(count).sequence();
    }
    if (reason == null && through < required) {
      reason = "MISSING_CONTEXT_OCCURRENCE";
      position = through + 1;
    }
    return new ModelMessagePayloadStore.ContextPrefix(
        sources.subList(0, count), through, reason, position);
  }

  static boolean available(Connection db) throws SQLException {
    try (var query = db.createStatement();
        var rows =
            query.executeQuery(
                "SELECT count(*) FROM sqlite_schema WHERE type='table' AND name IN ('model_message_schema','model_message_context_segments','model_message_context_sources','model_message_context_terminals','model_message_context_requests')")) {
      if (rows.getInt(1) != 5) return false;
    }
    try (var query = db.createStatement();
        var rows = query.executeQuery("SELECT version FROM model_message_schema")) {
      return rows.next() && rows.getInt(1) == 4 && !rows.next();
    }
  }

  static void terminal(
      Connection db, ModelMessagePayloadStore.Scope scope, ModelMessagePayloadStore.History history)
      throws SQLException {
    if (history.entries().isEmpty()) return;
    var ref = history.entries().getLast().reference();
    try (var query =
        db.prepareStatement("SELECT count(*) FROM model_message_payloads WHERE id=? AND run=?")) {
      bind(query, ref.id(), history.run());
      try (var rows = query.executeQuery()) {
        if (rows.getInt(1) != 1) return;
      }
    }
    var message = read(db, scope, history.run(), ref);
    if (!(message instanceof AssistantMessage assistant) || !assistant.getToolCalls().isEmpty())
      return;
    try (var insert =
        db.prepareStatement(
            "INSERT INTO model_message_context_terminals VALUES(?,?,?,?,?,?) ON CONFLICT(project,root_path,conversation,run) DO UPDATE SET payload_id=excluded.payload_id,sha256=excluded.sha256")) {
      bind(
          insert,
          scope.project(),
          scope.root(),
          scope.conversation(),
          history.run(),
          ref.id(),
          ref.sha256());
      insert.executeUpdate();
    }
  }

  static void bind(java.sql.PreparedStatement statement, Object... values) throws SQLException {
    for (int index = 0; index < values.length; index++)
      statement.setObject(index + 1, values[index]);
  }

  static IllegalStateException invalid() {
    return new IllegalStateException("Context source occurrence rejected");
  }
}
