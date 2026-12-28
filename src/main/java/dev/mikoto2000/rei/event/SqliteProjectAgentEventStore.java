package dev.mikoto2000.rei.event;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.mikoto2000.rei.persistence.ToolOutcomeEvidence.ToolCall;
import dev.mikoto2000.rei.persistence.ToolOutcomeEvidence.ToolResult;
import dev.mikoto2000.rei.storage.StorageDatabase;
import dev.mikoto2000.rei.storage.StorageObjectRegistry;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * SQLiteプロジェクトエージェントイベントの記録を保持し、後続の処理で参照できるようにする。
 *
 * <p>Indexed individual events; project counters survive later logical deletion.
 */
public final class SqliteProjectAgentEventStore extends ProjectAgentEventStore {
  /** 対象を特定できるよう、イベントを探す。 */
  @Override
  public Optional<AgentEvent> findEvent(String project, String id) {
    return database.read(db -> {
      try (var query =
          db.prepareStatement(
              "SELECT record FROM agent_events WHERE project_id=? AND id=? LIMIT 1")) {
        query.setString(1, scope(project));
        query.setString(2, id);
        try (var rows = query.executeQuery()) {
          return rows.next()
              ? Optional.of(json.readValue(rows.getString(1), AgentEvent.class))
              : Optional.empty();
        }
      }
    });
  }

  @Override
  public Map<ToolCall, ToolResult> toolResults(
      String project, String session, Set<ToolCall> calls) {
    return database.read(db -> DurableToolResults.read(db, project, session, calls));
  }

  /** Verify the same proof under the storage writer transaction that admits its references. */
  public static boolean matchesToolResults(
      Connection db, String project, String session, Map<ToolCall, ToolResult> expected)
      throws SQLException, IOException, java.security.NoSuchAlgorithmException {
    return DurableToolResults.read(db, project, session, expected.keySet())
        .entrySet()
        .containsAll(expected.entrySet());
  }

  /** Verify a bounded event body against its registration metadata. */
  public static boolean matchesEventBody(
      String record, long size, long registeredSize, String digest)
      throws java.security.NoSuchAlgorithmException {
    return size == registeredSize
        && java.util.HexFormat.of()
            .formatHex(
                java.security.MessageDigest.getInstance("SHA-256")
                    .digest(record.getBytes(StandardCharsets.UTF_8)))
            .equals(digest);
  }

  /** 最大記録バイト数。 */
  public static final int MAX_RECORD_BYTES = 1024 * 1024;

  /** 読み取り予算。 */
  private static final long READ_BUDGET = 16L * 1024 * 1024;

  /** データベース。 */
  private final StorageDatabase database;

  private final Path root;

  /** 保存や受け渡しに用いるデータ形式の変換。 */
  private final ObjectMapper json = EventJsonCodec.mapper();

  /** 指定された値や利用先を使って、SqliteProjectAgentEventStoreを初期化する。 */
  public SqliteProjectAgentEventStore(Path root) {
    super(root);
    this.root = root.toAbsolutePath().normalize();
    database = new StorageDatabase(root);
  }

  /** 実行状況の通知で用いる対象範囲を返す。 */
  public static String scope(String project) {
    return UUID.fromString(project).toString();
  }

  /** 既存の記録へ経緯を残すため、SQLiteプロジェクトエージェントイベント保存先を追記する。 */
  @Override
  public AgentEvent append(AgentEvent event) {
    return database.transaction(db -> append(db, event));
  }

  Path root() {
    return root;
  }

  /** 同じevent機能内の共同確定から、渡されたtransactionへ登録する。 */
  AgentEvent appendInTransaction(Connection db, AgentEvent event) {
    try {
      return append(db, event);
    } catch (java.sql.SQLException
        | com.fasterxml.jackson.core.JsonProcessingException
        | java.security.NoSuchAlgorithmException error) {
      throw new IllegalStateException("Cannot append event in coordinated transaction", error);
    }
  }

  private AgentEvent append(Connection db, AgentEvent event)
      throws java.sql.SQLException,
          com.fasterxml.jackson.core.JsonProcessingException,
          java.security.NoSuchAlgorithmException {
    String project = scope(event.projectId());
    long next;
    try (var query =
        db.prepareStatement(
            "INSERT INTO event_sequences(project_id,sequence) VALUES(?,1) ON CONFLICT(project_id) DO UPDATE SET sequence=sequence+1 WHERE sequence<9223372036854775807 RETURNING sequence")) {
      query.setString(1, project);
      try (var rows = query.executeQuery()) {
        if (!rows.next()) throw new ArithmeticException("Event sequence overflow");
        next = rows.getLong(1);
      }
    }
    var stored = event.withSequence(next);
    String record = json.writeValueAsString(stored);
    put(db, stored, record, true, null, null);
    return stored;
  }

  /** 実行状況の通知に関する登録を処理する。 */
  public static void put(
      Connection db, AgentEvent event, String record, boolean replayable, Long start, Long end)
      throws java.sql.SQLException, java.security.NoSuchAlgorithmException {
    String project = scope(event.projectId());
    byte[] bytes = record.getBytes(StandardCharsets.UTF_8);
    if (bytes.length > MAX_RECORD_BYTES
        || event.id().length() > 4096
        || event.sessionId() != null && event.sessionId().length() > 4096
        || event.runId() != null && event.runId().length() > 4096
        || event.sequence() < 1)
      throw new IllegalArgumentException("Event exceeds supported record/identity bounds");
    String turnScope =
        event.sessionId() == null
            ? null
            : dev.mikoto2000.rei.core.project.ProjectStorage.projectId(event.sessionId());
    if (turnScope != null) turnScope = scope(turnScope);
    else if (event.sessionId() != null) turnScope = "";
    String key =
        event.sessionId() == null
            ? null
            : UUID.nameUUIDFromBytes(event.sessionId().getBytes(StandardCharsets.UTF_8)).toString();
    try (var insert =
        db.prepareStatement(
            "INSERT INTO agent_events(project_id,sequence,id,event_type,created_seconds,created_nanos,session_id,run_id,turn_scope,conversation_key,legacy_replayable,legacy_start,legacy_end,record) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
      insert.setString(1, project);
      insert.setLong(2, event.sequence());
      insert.setString(3, event.id());
      insert.setString(4, event.type().name());
      insert.setLong(5, event.timestamp().getEpochSecond());
      insert.setInt(6, event.timestamp().getNano());
      insert.setString(7, event.sessionId());
      insert.setString(8, event.runId());
      insert.setString(9, turnScope);
      insert.setString(10, key);
      insert.setBoolean(11, replayable);
      insert.setObject(12, start);
      insert.setObject(13, end);
      insert.setString(14, record);
      insert.executeUpdate();
    }
    StorageObjectRegistry.registerEvent(db, event, record);
  }

  /** 実行状況の通知で用いる直近発生順序を返す。 */
  @Override
  public long lastSequence(String project) {
    return database.read(db -> {
      try (var query =
          db.prepareStatement("SELECT sequence FROM event_sequences WHERE project_id=?")) {
        query.setString(1, scope(project));
        try (var rows = query.executeQuery()) {
          return rows.next() ? rows.getLong(1) : 0;
        }
      }
    });
  }

  /** 実行状況の通知で用いる直近を返す。 */
  @Override
  public List<AgentEvent> recent(String project, int limit) {
    checkLimit(limit);
    return database.read(db -> {
      var result = read(db, project, 0, limit, true, false).events();
      var copy = new ArrayList<>(result);
      Collections.reverse(copy);
      return List.copyOf(copy);
    });
  }

  /** 必要な内容を参照できるよう、変更後を読み取る。 */
  @Override
  public List<AgentEvent> readAfter(String project, long after, int limit) {
    checkLimit(limit);
    if (after < 0) throw new IllegalArgumentException("Negative event sequence");
    return database.read(db -> read(db, project, after, limit, false, false).events());
  }

  /** 必要な内容を参照できるよう、ページを読み取る。 */
  @Override
  public Page readPage(String project, long after, boolean discard) {
    if (after < 0 || discard)
      throw new IllegalArgumentException(
          "SQLite replay requires a sequence cursor with no partial-line state");
    return database.read(db -> read(db, project, after, 128, false, true));
  }

  /** 指定された対象の内容を読み取り、後続の処理で参照できるようにする。 */
  @Override
  public List<AgentEvent> runLifecycle(String projectId) {
    return database.read(db -> {
      var result = new ArrayList<AgentEvent>();
      try (var query =
          db.prepareStatement(
              """
              SELECT record FROM agent_events WHERE project_id=?
                AND event_type IN (
                  'AGENT_RUN_STARTED','AGENT_RUN_COMPLETED','AGENT_RUN_FAILED','AGENT_RUN_CANCELLED',
                  'EXECUTION_STARTED','EXECUTION_COMPLETED','EXECUTION_FAILED','EXECUTION_CANCELLED'
                )
              ORDER BY sequence
              """)) {
        query.setString(1, scope(projectId));
        try (var rows = query.executeQuery()) {
          while (rows.next()) result.add(json.readValue(rows.getString(1), AgentEvent.class));
        }
      }
      return List.copyOf(result);
    });
  }

  private Page read(
      Connection db, String project, long after, int limit, boolean reverse, boolean replay)
      throws SQLException, IOException {
    var result = new ArrayList<AgentEvent>();
    long bytes = 0, next = after;
    String sql =
        "SELECT sequence,legacy_replayable,length(CAST(record AS BLOB)),record FROM agent_events WHERE project_id=? AND sequence>? ORDER BY sequence "
            + (reverse ? "DESC" : "ASC")
            + " LIMIT ?";
    try (var query = db.prepareStatement(sql)) {
      query.setString(1, scope(project));
      query.setLong(2, after);
      query.setInt(3, limit);
      try (var rows = query.executeQuery()) {
        while (rows.next()) {
          if (Thread.currentThread().isInterrupted())
            throw new java.io.InterruptedIOException("Event read interrupted");
          if (replay && !rows.getBoolean(2)) {
            next = rows.getLong(1);
            continue;
          }
          long size = rows.getLong(3);
          if (size > MAX_RECORD_BYTES)
            throw new IllegalStateException("Stored event exceeds record limit");
          if (size > READ_BUDGET - bytes) break;
          result.add(json.readValue(rows.getString(4), AgentEvent.class));
          bytes += size;
          next = rows.getLong(1);
        }
      }
    }
    return new Page(List.copyOf(result), next, false);
  }

  /** 実行状況の通知で用いる参照先状態を返す。 */
  @Override
  public Map<String, String> referenceStatus(String project, Set<String> ids) {
    // 扱える量を超える要求を検出し、上限に応じた扱いを選ぶ。
    if (ids.size() > 10000) throw new IllegalArgumentException("Reference lookup exceeds budget");
    return database.read(db -> {
      var result = new HashMap<String, String>();
      try (var query =
          db.prepareStatement("SELECT 1 FROM agent_events WHERE project_id=? AND id=?")) {
        for (String id : ids) {
          query.setString(1, scope(project));
          query.setString(2, id);
          try (var rows = query.executeQuery()) {
            result.put(id, rows.next() ? "available" : "not-found");
          }
        }
      }
      return Map.copyOf(result);
    });
  }

  /** 後続の操作を進められるか判断するため、上限を確認する。 */
  private static void checkLimit(int limit) {
    if (limit < 1 || limit > 1000)
      throw new IllegalArgumentException("Event limit must be 1..1000");
  }
}
