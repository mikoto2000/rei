package dev.mikoto2000.rei.conversation;

import com.fasterxml.jackson.core.JsonProcessingException;
import dev.mikoto2000.rei.application.session.CursorKey;
import dev.mikoto2000.rei.application.session.SessionTurn;
import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.core.project.ProjectStorage;
import dev.mikoto2000.rei.storage.StorageDatabase;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** SQLite会話一回のやり取りの記録を保持し、後続の処理で参照できるようにする。 */
public final class SqliteConversationTurnStore extends ConversationTurnStore {
  /** 会話履歴と受付記録の管理で用いる一回のやり取り件数を返す。 */
  @Override
  public long turnCount(String conversation) {
    return database.read(connection -> {
      try (var query =
          connection.prepareStatement(
              "SELECT COUNT(*) FROM turns WHERE project_id=? AND conversation_key=?")) {
        query.setString(1, scope(conversation));
        query.setString(2, key(conversation));
        try (var rows = query.executeQuery()) {
          rows.next();
          return rows.getLong(1);
        }
      }
    });
  }

  /** 必要な内容を参照できるよう、対象範囲を読み取る。 */
  @Override
  public List<Turn> readRange(String conversation, long from, int limit) {
    if (from < 0 || limit < 1 || limit > 100)
      throw new IllegalArgumentException("Invalid turn range");
    return database.read(connection -> {
      try (var query =
          connection.prepareStatement(
              "SELECT record FROM turns WHERE project_id=? AND conversation_key=? AND ordinal>=? ORDER BY ordinal LIMIT ?")) {
        query.setString(1, scope(conversation));
        query.setString(2, key(conversation));
        query.setLong(3, from);
        query.setInt(4, limit);
        var result = new ArrayList<Turn>();
        try (var rows = query.executeQuery()) {
          while (rows.next())
            result.add(StorageDatabase.JSON.readValue(rows.getString(1), Turn.class));
        }
        return List.copyOf(result);
      }
    });
  }

  /** 対象を特定できるよう、実行を探す。 */
  @Override
  public Optional<Turn> findRun(String conversation, String run) {
    return database.read(connection -> {
      try (var query =
          connection.prepareStatement(
              "SELECT record FROM turns WHERE project_id=? AND conversation_key=? AND run_id=? LIMIT 1")) {
        query.setString(1, scope(conversation));
        query.setString(2, key(conversation));
        query.setString(3, run);
        try (var rows = query.executeQuery()) {
          return rows.next()
              ? Optional.of(StorageDatabase.JSON.readValue(rows.getString(1), Turn.class))
              : Optional.empty();
        }
      }
    });
  }

  /** データベース。 */
  private final StorageDatabase database;

  @Override
  protected boolean hasCancelled(String conversation) {
    return database.read(connection -> {
      try (var query =
          connection.prepareStatement(
              "SELECT EXISTS(SELECT 1 FROM turns WHERE project_id=? AND conversation_key=? AND status IN ('CANCELLED','FAILED'))")) {
        query.setString(1, scope(conversation));
        query.setString(2, key(conversation));
        try (var rows = query.executeQuery()) {
          return rows.next() && rows.getBoolean(1);
        }
      }
    });
  }

  @Override
  public dev.mikoto2000.rei.context.CancelledTaskHistory promptHistory(String conversation) {
    return database.read(connection -> {
      try (var query =
          connection.prepareStatement(
              "SELECT run_id,status,created_seconds,created_nanos FROM turns WHERE project_id=? AND conversation_key=? AND (source IS NULL OR source<>?) ORDER BY ordinal")) {
        query.setString(1, scope(conversation));
        query.setString(2, key(conversation));
        query.setString(3, ConversationLogStore.BEHAVIOR_NOTIFICATION);
        var attempts = new ArrayList<dev.mikoto2000.rei.context.CancelledTaskHistory.Attempt>();
        try (var rows = query.executeQuery()) {
          while (rows.next())
            attempts.add(
                new dev.mikoto2000.rei.context.CancelledTaskHistory.Attempt(
                    rows.getString(1),
                    rows.getString(2),
                    rows.getObject(3) == null
                        ? null
                        : Instant.ofEpochSecond(rows.getLong(3), rows.getInt(4))));
        }
        return dev.mikoto2000.rei.context.CancelledTaskHistory.from(attempts);
      }
    });
  }

  /** 指定された値や利用先を使って、SqliteConversationTurnStoreを初期化する。 */
  public SqliteConversationTurnStore(Path root) {
    super(null);
    database = new StorageDatabase(root);
  }

  /** 会話履歴と受付記録の管理で用いる対象範囲を返す。 */
  public static String scope(String conversation) {
    String project = ProjectStorage.projectId(conversation);
    return project == null ? "" : UUID.fromString(project).toString();
  }

  /** 対象を照合・参照するためのキーを返す。 */
  public static String key(String conversation) {
    return UUID.nameUUIDFromBytes(conversation.getBytes(java.nio.charset.StandardCharsets.UTF_8))
        .toString();
  }

  /** 会話履歴と受付記録の管理に関する登録を処理する。 */
  public static void put(Connection connection, String scope, String key, long ordinal, Turn turn)
      throws SQLException, JsonProcessingException {
    try (var write =
        connection.prepareStatement(
            "INSERT INTO turns(project_id,conversation_key,ordinal,run_id,run_order,created_seconds,created_nanos,status,source,source_id,record) VALUES(?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT(project_id,conversation_key,ordinal) DO UPDATE SET status=excluded.status,record=excluded.record")) {
      write.setString(1, scope);
      write.setString(2, key);
      write.setLong(3, ordinal);
      write.setString(4, turn.runId());
      write.setBytes(5, StorageDatabase.orderKey(turn.runId()));
      write.setObject(6, turn.createdAt() == null ? null : turn.createdAt().getEpochSecond());
      write.setObject(7, turn.createdAt() == null ? null : turn.createdAt().getNano());
      write.setString(8, turn.status().name());
      write.setString(9, turn.source());
      write.setString(10, turn.sourceId());
      write.setString(11, StorageDatabase.JSON.writeValueAsString(turn));
      write.executeUpdate();
    }
  }

  /** 会話履歴と受付記録の管理で用いる次を返す。 */
  private static long next(Connection connection, String scope, String key) throws SQLException {
    try (var query =
        connection.prepareStatement(
            "SELECT COALESCE(MAX(ordinal),-1)+1 FROM turns WHERE project_id=? AND conversation_key=?")) {
      query.setString(1, scope);
      query.setString(2, key);
      try (var rows = query.executeQuery()) {
        rows.next();
        return rows.getLong(1);
      }
    }
  }

  /** 要求された処理を開始する。 */
  @Override
  public void start(AgentRunContext context, String request) {
    start(context, request, Instant.now());
  }

  /** 要求された処理を開始する。 */
  @Override
  public void start(AgentRunContext context, String request, Instant time) {
    database.transaction(connection -> {
      String scope = scope(context.conversationId()), key = key(context.conversationId());
      put(
          connection,
          scope,
          key,
          next(connection, scope, key),
          new Turn(context.runId(), request, Status.RUNNING, null, time));
      return null;
    });
  }

  /** 要求された処理を利用できるよう、Orderedを開始する。 */
  @Override
  public void startOrdered(AgentRunContext context, String request, Instant observed) {
    database.transaction(connection -> {
      String scope = scope(context.conversationId()), key = key(context.conversationId());
      Instant time = Objects.requireNonNull(observed);
      try (var query =
          connection.prepareStatement(
              "SELECT created_seconds,created_nanos FROM turns WHERE project_id=? AND conversation_key=? AND created_seconds IS NOT NULL ORDER BY created_seconds DESC,created_nanos DESC LIMIT 1")) {
        query.setString(1, scope);
        query.setString(2, key);
        try (var rows = query.executeQuery()) {
          if (rows.next()) {
            var last = Instant.ofEpochSecond(rows.getLong(1), rows.getInt(2));
            if (!time.isAfter(last)) time = last.plusNanos(1);
          }
        }
      }
      put(
          connection,
          scope,
          key,
          next(connection, scope, key),
          new Turn(context.runId(), request, Status.RUNNING, null, time));
      return null;
    });
  }

  /** 指定された対象の内容を読み取り、後続の処理で参照できるようにする。 */
  @Override
  public List<Turn> read(String conversation) {
    return database.read(connection -> {
      try (var query =
          connection.prepareStatement(
              "SELECT record FROM turns WHERE project_id=? AND conversation_key=? ORDER BY ordinal")) {
        query.setString(1, scope(conversation));
        query.setString(2, key(conversation));
        var result = new ArrayList<Turn>();
        try (var rows = query.executeQuery()) {
          while (rows.next())
            result.add(StorageDatabase.JSON.readValue(rows.getString(1), Turn.class));
        }
        return List.copyOf(result);
      }
    });
  }

  @Override
  public List<Turn> readOriginals(String conversation) {
    return database.read(connection -> {
      try (var query =
          connection.prepareStatement(
              "SELECT ordinal,record FROM turns WHERE project_id=? AND conversation_key=? ORDER BY ordinal")) {
        query.setString(1, scope(conversation));
        query.setString(2, key(conversation));
        var result = new ArrayList<Turn>();
        try (var rows = query.executeQuery()) {
          while (rows.next()) {
            result.add(
                positioned(
                    StorageDatabase.JSON.readValue(rows.getString(2), Turn.class),
                    rows.getLong(1)));
          }
        }
        return List.copyOf(result);
      }
    });
  }

  @Override
  public Optional<Turn> readOriginal(String conversation, long ordinal, String run) {
    return database.read(connection -> {
      try (var query =
          connection.prepareStatement(
              "SELECT record FROM turns WHERE project_id=? AND conversation_key=? AND ordinal=? AND run_id=? AND status='COMPLETED'")) {
        query.setString(1, scope(conversation));
        query.setString(2, key(conversation));
        query.setLong(3, ordinal);
        query.setString(4, run);
        try (var rows = query.executeQuery()) {
          return rows.next()
              ? Optional.of(StorageDatabase.JSON.readValue(rows.getString(1), Turn.class))
                  .filter(Turn::completed)
              : Optional.empty();
        }
      }
    });
  }

  @Override
  public List<Turn> readForContext(String conversation) {
    return database.transaction(connection -> {
      try (var query =
          connection.prepareStatement(
              "SELECT ordinal,record FROM turns WHERE project_id=? AND conversation_key=? ORDER BY ordinal")) {
        query.setString(1, scope(conversation));
        query.setString(2, key(conversation));
        var result = new ArrayList<Turn>();
        long gap = Long.MAX_VALUE;
        long expectedOrdinal = 0;
        try (var rows = query.executeQuery()) {
          while (rows.next()) {
            long ordinal = rows.getLong(1);
            var turn = StorageDatabase.JSON.readValue(rows.getString(2), Turn.class);
            if (ordinal != expectedOrdinal) gap = Math.min(gap, expectedOrdinal);
            expectedOrdinal = ordinal + 1;
            try (var expected =
                connection.prepareStatement(
                    "SELECT run,record FROM context_selection_turn_sources WHERE conversation=? AND ordinal=?")) {
              expected.setString(1, conversation);
              expected.setLong(2, ordinal);
              try (var source = expected.executeQuery()) {
                if (source.next()
                    && (!turn.runId().equals(source.getString(1))
                        || !StorageDatabase.JSON
                            .readTree(rows.getString(2))
                            .equals(StorageDatabase.JSON.readTree(source.getString(2)))))
                  gap = Math.min(gap, ordinal);
              }
            }
            if (turn.completed() && ordinal < gap) {
              try (var retain =
                  connection.prepareStatement(
                      "INSERT OR IGNORE INTO context_selection_turn_sources VALUES(?,?,?,?)")) {
                retain.setString(1, conversation);
                retain.setLong(2, ordinal);
                retain.setString(3, turn.runId());
                retain.setString(4, rows.getString(2));
                retain.executeUpdate();
              }
            }
            result.add(positioned(turn, ordinal));
          }
        }
        var present =
            result.stream()
                .map(turn -> Long.parseLong(turn.metadata().get(CONTEXT_ORDINAL)))
                .collect(java.util.stream.Collectors.toSet());
        try (var expected =
            connection.prepareStatement(
                "SELECT ordinal FROM context_selection_turn_sources WHERE conversation=?")) {
          expected.setString(1, conversation);
          try (var source = expected.executeQuery()) {
            while (source.next())
              if (!present.contains(source.getLong(1))) gap = Math.min(gap, source.getLong(1));
          }
        }
        if (gap != Long.MAX_VALUE) {
          StorageDatabase.recordContextSourceGap(
              connection, conversation, gap * 3, gap * 3 + 1, "turn:" + gap, "TURN_SOURCE_GAP");
          var marked = new ArrayList<Turn>();
          for (var turn : result) {
            var metadata = new HashMap<>(turn.metadata());
            metadata.put(CONTEXT_GAP, Long.toString(gap));
            marked.add(
                new Turn(
                    turn.runId(),
                    turn.request(),
                    turn.status(),
                    turn.assistantMessage(),
                    turn.createdAt(),
                    turn.source(),
                    turn.sourceId(),
                    metadata));
          }
          return List.copyOf(marked);
        }
        return List.copyOf(result);
      }
    });
  }

  /** 終了時に必要な状態を反映し、処理を完了させる。 */
  @Override
  public void finish(AgentRunContext context, Status status) {
    finish(context, status, null);
  }

  /** 終了時に必要な状態を反映し、処理を完了させる。 */
  @Override
  public void finish(AgentRunContext context, Status status, String message) {
    if (status == Status.RUNNING)
      throw new IllegalArgumentException("Expected a terminal turn status");
    mutate(
        context,
        true,
        turn ->
            new Turn(
                turn.runId(),
                turn.request(),
                status,
                message,
                turn.createdAt(),
                turn.source(),
                turn.sourceId(),
                turn.metadata()));
  }

  /** 会話履歴と受付記録の管理に必要なMutationを扱う。 */
  @FunctionalInterface
  private interface Mutation {
    /** 指定された内容を、現在の対象へ反映する。 */
    Turn apply(Turn turn);
  }

  /** 会話履歴と受付記録の管理に関するmutateを処理する。 */
  private void mutate(AgentRunContext context, boolean runningOnly, Mutation mutation) {
    database.transaction(connection -> {
      String scope = scope(context.conversationId()), key = key(context.conversationId());
      try (var query =
          connection.prepareStatement(
              "SELECT ordinal,record FROM turns WHERE project_id=? AND conversation_key=? AND run_id=?"
                  + (runningOnly ? " AND status='RUNNING'" : ""))) {
        query.setString(1, scope);
        query.setString(2, key);
        query.setString(3, context.runId());
        try (var rows = query.executeQuery()) {
          while (rows.next())
            put(
                connection,
                scope,
                key,
                rows.getLong(1),
                mutation.apply(StorageDatabase.JSON.readValue(rows.getString(2), Turn.class)));
        }
      }
      return null;
    });
  }

  /** 後から経緯や使用量を確認できるよう、付随情報を記録する。 */
  @Override
  public void recordMetadata(AgentRunContext context, Map<String, String> metadata) {
    mutate(
        context,
        false,
        turn -> {
          var combined = new HashMap<>(turn.metadata());
          combined.putAll(metadata);
          return new Turn(
              turn.runId(),
              turn.request(),
              turn.status(),
              turn.assistantMessage(),
              turn.createdAt(),
              turn.source(),
              turn.sourceId(),
              combined);
        });
  }

  /** 既存の記録へ経緯を残すため、アシスタント通知を追記する。 */
  @Override
  public void appendAssistantNotification(ConversationLogEntry entry) {
    database.transaction(connection -> {
      String scope = scope(entry.conversationId()), key = key(entry.conversationId());
      try (var query =
          connection.prepareStatement(
              "SELECT 1 FROM turns WHERE project_id=? AND conversation_key=? AND source=? AND source_id=? LIMIT 1")) {
        query.setString(1, scope);
        query.setString(2, key);
        query.setString(3, ConversationLogStore.BEHAVIOR_NOTIFICATION);
        query.setString(4, Objects.requireNonNull(entry.sourceId()));
        try (var rows = query.executeQuery()) {
          if (rows.next()) return null;
        }
      }
      put(
          connection,
          scope,
          key,
          next(connection, scope, key),
          new Turn(
              "behavior:" + entry.sourceId(),
              "",
              Status.COMPLETED,
              entry.content(),
              entry.timestamp().toInstant(),
              entry.source(),
              entry.sourceId(),
              entry.metadata()));
      return null;
    });
  }

  /** 対象を特定できるよう、やり取り一覧を探す。 */
  @Override
  public List<SessionTurn> findTurns(String conversation, CursorKey after, int limit) {
    if (limit < 1 || limit > 101) throw new IllegalArgumentException("Invalid fetch limit");
    return database.read(connection -> {
      String sql =
          "SELECT record FROM turns WHERE project_id=? AND conversation_key=? AND created_seconds IS NOT NULL"
              + (after == null ? "" : " AND (created_seconds,created_nanos,run_order)>(?,?,?)")
              + " ORDER BY created_seconds,created_nanos,run_order,ordinal LIMIT ?";
      try (var query = connection.prepareStatement(sql)) {
        query.setString(1, scope(conversation));
        query.setString(2, key(conversation));
        int index = 3;
        if (after != null) {
          query.setLong(index++, after.time().getEpochSecond());
          query.setInt(index++, after.time().getNano());
          query.setBytes(index++, StorageDatabase.orderKey(after.id()));
        }
        query.setInt(index, limit);
        var result = new ArrayList<SessionTurn>();
        try (var rows = query.executeQuery()) {
          while (rows.next()) {
            var turn = StorageDatabase.JSON.readValue(rows.getString(1), Turn.class);
            result.add(
                new SessionTurn(
                    turn.runId(),
                    turn.request(),
                    turn.assistantMessage(),
                    turn.createdAt(),
                    turn.source(),
                    turn.sourceId(),
                    turn.metadata()));
          }
        }
        return List.copyOf(result);
      }
    });
  }
}
