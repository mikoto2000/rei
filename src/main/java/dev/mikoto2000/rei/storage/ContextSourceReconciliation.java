package dev.mikoto2000.rei.storage;

import dev.mikoto2000.rei.context.CancelledTaskHistory;
import dev.mikoto2000.rei.context.ContextLogHistory;
import dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Read-only source reconciliation inside the startup migration's existing transaction. */
final class ContextSourceReconciliation {
  record Scope(String conversation, String domain, String run, String generation) {}

  record Gap(long position, String source, String reason) {}

  private record Turn(long ordinal, com.fasterxml.jackson.databind.JsonNode value, String record) {}

  private ContextSourceReconciliation() {}

  static void apply(Connection db, Path root, Map<String, Scope> scopes)
      throws IOException, SQLException {
    try (var sql = db.createStatement()) {
      sql.execute(
          "CREATE TABLE IF NOT EXISTS context_selection_rebuild(scope TEXT PRIMARY KEY,state TEXT NOT NULL,verified_through INTEGER NOT NULL,required_through INTEGER NOT NULL,gaps TEXT NOT NULL)");
      sql.execute(
          "CREATE TABLE IF NOT EXISTS context_selection_turn_sources(conversation TEXT NOT NULL,ordinal INTEGER NOT NULL,run TEXT NOT NULL,record TEXT NOT NULL,PRIMARY KEY(conversation,ordinal))");
    }
    Path payloadFile = root.resolve("memory-consolidation.db");
    StorageBackup.requireSafePath(payloadFile);
    try (var payloads = Files.exists(payloadFile) ? StorageBackup.readOnly(payloadFile) : null) {
      for (var entry : scopes.entrySet()) {
        long required;
        String oldStatus;
        try (var query =
            db.prepareStatement(
                "SELECT legacy_through,status FROM context_selection_legacy WHERE scope=?")) {
          query.setString(1, entry.getKey());
          try (var rows = query.executeQuery()) {
            if (!rows.next()) continue;
            required = rows.getLong(1);
            oldStatus = rows.getString(2);
          }
        }
        var scope = entry.getValue();
        var turns = turns(db, scope.conversation());
        var attempts = new ArrayList<CancelledTaskHistory.Attempt>();
        for (var turn : turns) {
          var value = turn.value();
          if (ContextLogHistory.BEHAVIOR_NOTIFICATION.equals(value.path("source").asText()))
            continue;
          var time = value.get("createdAt");
          attempts.add(
              new CancelledTaskHistory.Attempt(
                  value.path("runId").asText(),
                  value.path("status").asText(),
                  time == null || time.isNull()
                      ? null
                      : StorageDatabase.JSON.treeToValue(time, java.time.Instant.class)));
        }
        var visibility = CancelledTaskHistory.from(attempts);
        var gaps = new ArrayList<Gap>();
        if ("BLOCKED".equals(oldStatus)) gaps.add(new Gap(0, "legacy", "MALFORMED_LEGACY_CURSOR"));
        if (!scope.generation().isEmpty() && !scope.generation().equals(visibility.generation()))
          gaps.add(new Gap(0, "archive", "SUPERSEDED_ARCHIVE_GENERATION"));
        long runVerified = Long.MAX_VALUE;
        if (scope.domain().equals("run")) {
          var prefix =
              ModelMessagePayloadStore.inspectContextPrefix(
                  payloads,
                  project(scope.conversation()),
                  scope.conversation(),
                  scope.run(),
                  required);
          runVerified = prefix.verifiedThrough();
          if (prefix.reason() != null)
            gaps.add(new Gap(prefix.missingPosition(), scope.run(), prefix.reason()));
        } else if (scope.domain().equals("log")) {
          inspectLogs(root, scope, turns, visibility, payloads, required, gaps);
        } else {
          inspectTurns(db, scope, turns, visibility, payloads, required, gaps);
        }
        long verified =
            gaps.stream().mapToLong(g -> Math.max(0, g.position() - 1)).min().orElse(required);
        verified = Math.min(verified, runVerified);
        long processed = 0;
        try (var query =
            db.prepareStatement("SELECT through_sequence FROM context_selections WHERE scope=?")) {
          query.setString(1, entry.getKey());
          try (var row = query.executeQuery()) {
            if (row.next()) processed = row.getLong(1);
          }
        }
        String state =
            gaps.isEmpty()
                ? processed >= required ? "COMPLETE" : processed > 0 ? "PARTIAL" : "PENDING"
                : verified > 0 ? "PARTIAL" : "BLOCKED";
        try (var write =
            db.prepareStatement(
                "INSERT INTO context_selection_rebuild VALUES(?,?,?,?,?) ON CONFLICT(scope) DO UPDATE SET state=excluded.state,verified_through=excluded.verified_through,required_through=excluded.required_through,gaps=excluded.gaps")) {
          write.setString(1, entry.getKey());
          write.setString(2, state);
          write.setLong(3, verified);
          write.setLong(4, required);
          write.setString(5, StorageDatabase.JSON.writeValueAsString(gaps));
          write.executeUpdate();
        }
      }
    }
  }

  private static List<Turn> turns(Connection db, String conversation)
      throws SQLException, IOException {
    var result = new ArrayList<Turn>();
    try (var query =
        db.prepareStatement(
            "SELECT ordinal,record FROM turns WHERE project_id=? AND conversation_key=? ORDER BY ordinal")) {
      query.setString(1, StorageObjectRegistry.scope(conversation));
      query.setString(2, StorageObjectRegistry.key(conversation));
      try (var rows = query.executeQuery()) {
        while (rows.next())
          result.add(
              new Turn(
                  rows.getLong(1),
                  StorageDatabase.JSON.readTree(rows.getString(2)),
                  rows.getString(2)));
      }
    }
    return List.copyOf(result);
  }

  private static void inspectTurns(
      Connection db,
      Scope scope,
      List<Turn> turns,
      CancelledTaskHistory visibility,
      Connection payloads,
      long required,
      List<Gap> gaps)
      throws SQLException, IOException {
    long expected = 0;
    for (var turn : turns) {
      if (turn.ordinal() < 0 || turn.ordinal() > (Long.MAX_VALUE - 3) / 3) {
        gaps.add(new Gap(0, "turn", "INVALID_TURN_ORDINAL"));
        continue;
      }
      long position = turn.ordinal() * 3 + 1;
      if (turn.ordinal() != expected)
        gaps.add(new Gap(expected * 3 + 1, "turn:" + expected, "MISSING_TURN_ORDINAL"));
      expected = turn.ordinal() + 1;
      String run = turn.value().path("runId").asText();
      try (var query =
          db.prepareStatement(
              "SELECT record FROM context_selection_turn_sources WHERE conversation=? AND ordinal=?")) {
        query.setString(1, scope.conversation());
        query.setLong(2, turn.ordinal());
        try (var rows = query.executeQuery()) {
          if (rows.next() && !StorageDatabase.JSON.readTree(rows.getString(1)).equals(turn.value()))
            gaps.add(new Gap(position, "turn:" + run, "CHANGED_TURN_SOURCE"));
        }
      }
      if ("COMPLETED".equals(turn.value().path("status").asText())) {
        try (var write =
            db.prepareStatement(
                "INSERT OR IGNORE INTO context_selection_turn_sources VALUES(?,?,?,?)")) {
          write.setString(1, scope.conversation());
          write.setLong(2, turn.ordinal());
          write.setString(3, run);
          write.setString(4, turn.record());
          write.executeUpdate();
        }
      }
      if (position > required || visibility.hides(run)) continue;
      var metadata = metadata(turn.value().path("metadata"));
      String reason =
          ModelMessagePayloadStore.inspectHistorySource(
              payloads,
              project(scope.conversation()),
              scope.conversation(),
              run,
              "assistant",
              metadata);
      if (reason != null) gaps.add(new Gap(position + 2, "turn:" + run, reason));
    }
    if (required > 0 && expected * 3 < required)
      gaps.add(new Gap(expected * 3 + 1, "turn:" + expected, "MISSING_TURN_RANGE"));
  }

  private static void inspectLogs(
      Path root,
      Scope scope,
      List<Turn> turns,
      CancelledTaskHistory visibility,
      Connection payloads,
      long required,
      List<Gap> gaps)
      throws IOException, SQLException {
    String project = StorageObjectRegistry.scope(scope.conversation());
    Path directory =
        (project.isEmpty() ? root : root.resolve("projects").resolve(project))
            .resolve("conversations");
    StorageBackup.requireSafePath(directory);
    // Use the ordinary reader's ordering, legacy sequence allocation and malformed-line policy.
    var reading = ContextLogHistory.read(directory, scope.conversation(), StorageDatabase.JSON);
    if (required > 0)
      for (var problem : reading.problems())
        gaps.add(
            new Gap(0, root.relativize(problem.file()) + ":" + problem.line(), problem.reason()));
    var logs = reading.rows();
    long expected = 1;
    var byRun = new HashMap<String, List<ContextLogHistory.Row>>();
    var hiddenAt = visibility.indexedTimestampFilter();
    var completed =
        turns.stream()
            .filter(t -> "COMPLETED".equals(t.value().path("status").asText()))
            .map(t -> t.value().path("runId").asText())
            .collect(java.util.stream.Collectors.toSet());
    for (var row : logs) {
      if (row.sequence() > (Long.MAX_VALUE - 3) / 3) {
        gaps.add(new Gap(0, "log", "INVALID_LOG_SEQUENCE"));
        continue;
      }
      long position = row.sequence() * 3 + 1;
      if (position > required) break;
      if (row.sequence() != expected)
        gaps.add(new Gap(expected * 3 + 1, "log:" + expected, "MISSING_OR_DUPLICATE_LOG_SEQUENCE"));
      expected = row.sequence() + 1;
      String run = row.metadata().get(ModelMessagePayloadStore.HISTORY_RUN);
      if (ContextLogHistory.PROTOCOL_SPEAKER.equals(row.speaker())) {
        if (run != null) byRun.computeIfAbsent(run, ignored -> new ArrayList<>()).add(row);
        if (run == null || visibility.hides(run) || !completed.contains(run)) continue;
        String reason =
            !ModelMessagePayloadStore.hasHistoryReference(row.metadata())
                ? "MISSING_PROTOCOL_REFERENCE"
                : ModelMessagePayloadStore.inspectHistorySource(
                    payloads,
                    project(scope.conversation()),
                    scope.conversation(),
                    run,
                    row.metadata().get(ModelMessagePayloadStore.HISTORY_ROLE),
                    row.metadata());
        if (reason != null) gaps.add(new Gap(position, "log:" + row.sequence(), reason));
      } else if (hiddenAt.test(row.timestamp() == null ? null : row.timestamp().toInstant())
          && !ContextLogHistory.BEHAVIOR_NOTIFICATION.equals(row.source())) {
        // Archived display records are deliberately absent from automatic context.
        continue;
      }
    }
    if (required >= expected * 3 + 1)
      gaps.add(new Gap(expected * 3 + 1, "log:" + expected, "MISSING_LOG_RANGE"));
    var nativeRuns = new java.util.HashSet<String>();
    for (var turn : turns) {
      String run = turn.value().path("runId").asText();
      if (visibility.hides(run) || !"COMPLETED".equals(turn.value().path("status").asText()))
        continue;
      var metadata = metadata(turn.value().path("metadata"));
      if (java.util.Set.of(
              ContextLogHistory.PROTOCOL_VERSION,
              ContextLogHistory.PROTOCOL_FIRST,
              ContextLogHistory.PROTOCOL_LAST,
              ContextLogHistory.PROTOCOL_COUNT)
          .stream()
          .noneMatch(metadata::containsKey)) continue;
      if (!nativeRuns.add(run)) gaps.add(new Gap(0, "run:" + run, "DUPLICATE_PROTOCOL_RUN"));
      try {
        long first = Long.parseLong(metadata.getOrDefault(ContextLogHistory.PROTOCOL_FIRST, ""));
        long last = Long.parseLong(metadata.getOrDefault(ContextLogHistory.PROTOCOL_LAST, ""));
        int count = Integer.parseInt(metadata.getOrDefault(ContextLogHistory.PROTOCOL_COUNT, ""));
        if (first <= 0
            || first > (Long.MAX_VALUE - 3) / 3
            || last > (Long.MAX_VALUE - 3) / 3
            || !run.equals(metadata.get(ModelMessagePayloadStore.HISTORY_RUN))
            || metadata.getOrDefault(ModelMessagePayloadStore.HISTORY_ENDPOINT, "").isBlank()
            || last < first
            || count < 1
            || !"1".equals(metadata.get(ContextLogHistory.PROTOCOL_VERSION)))
          throw new NumberFormatException();
        if (first * 3 + 1 > required) continue;
        var rows = byRun.getOrDefault(run, List.of());
        if (rows.size() != count
            || rows.isEmpty()
            || rows.getFirst().sequence() != first
            || rows.getLast().sequence() != last
            || rows.stream()
                    .map(e -> e.metadata().get(ModelMessagePayloadStore.HISTORY_ID))
                    .distinct()
                    .count()
                != count)
          gaps.add(new Gap(first * 3 + 1, "run:" + run, "INCOMPLETE_PROTOCOL_MANIFEST"));
      } catch (NumberFormatException invalid) {
        gaps.add(new Gap(0, "run:" + run, "MALFORMED_PROTOCOL_MANIFEST"));
      }
    }
  }

  private static Map<String, String> metadata(com.fasterxml.jackson.databind.JsonNode node) {
    var result = new HashMap<String, String>();
    node.properties()
        .forEach(entry -> {
          if (entry.getValue().isTextual())
            result.put(entry.getKey(), entry.getValue().textValue());
        });
    return Map.copyOf(result);
  }

  private static String project(String conversation) {
    String project = StorageObjectRegistry.scope(conversation);
    return project.isEmpty() ? "default" : "project:" + project;
  }

  static void verify(Connection db) throws SQLException {
    try (var sql = db.createStatement()) {
      sql.executeQuery(
              "SELECT scope,state,verified_through,required_through,gaps FROM context_selection_rebuild LIMIT 0")
          .close();
      sql.executeQuery(
              "SELECT conversation,ordinal,run,record FROM context_selection_turn_sources LIMIT 0")
          .close();
    }
  }
}
