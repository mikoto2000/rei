package dev.mikoto2000.rei.event;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.mikoto2000.rei.persistence.ToolOutcomeEvidence.ToolCall;
import dev.mikoto2000.rei.persistence.ToolOutcomeEvidence.ToolResult;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** Complete, bounded scan of the indexed original runs, independent of notification replay. */
final class DurableToolResults {
  private static final int ROW_LIMIT = 4096;
  private static final int RUN_LIMIT = 16;
  private static final long BYTE_LIMIT = 16L * 1024 * 1024;
  // Run ownership may survive in only one source when a row is damaged. Bound the
  // discovery scan separately from the already bounded set of matching events.
  private static final int PROJECT_ROW_LIMIT = 32768;
  private static final long PROJECT_BYTE_LIMIT = 64L * 1024 * 1024;
  private static final ObjectMapper JSON =
      EventJsonCodec.mapper().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);

  private DurableToolResults() {}

  private record Invocation(String run, String call) {}

  private record Registered(AgentEvent event, String digest) {}

  private static final class Match {
    final ToolCall call;
    Registered start;
    Registered end;
    boolean conflict;

    Match(ToolCall call) {
      this.call = call;
    }

    void accept(Registered registered, String name) {
      var event = registered.event();
      if (!call.toolName().equals(name)) {
        conflict = true;
      } else if (event.type() == AgentEventType.TOOL_STARTED) {
        if (start != null || !call.startedId().equals(event.id())) conflict = true;
        start = registered;
      } else {
        if (end != null) conflict = true;
        end = registered;
      }
    }

    ToolResult verifiedResult() {
      var started = start;
      var terminal = end;
      if (conflict
          || started == null
          || terminal == null
          || started.event().sequence() >= terminal.event().sequence()
          || !Objects.equals(started.event().turnId(), terminal.event().turnId())) return null;
      return new ToolResult(
          started.digest(), terminal.digest(), terminal.event().terminalToolOutcome());
    }
  }

  static Map<ToolCall, ToolResult> read(
      Connection db, String project, String session, Set<ToolCall> calls)
      throws SQLException, IOException, NoSuchAlgorithmException {
    var matches = new HashMap<Invocation, Match>();
    for (var call : calls) {
      var prior = matches.putIfAbsent(new Invocation(call.runId(), call.callId()), new Match(call));
      if (prior != null) prior.conflict = true;
    }
    var runs = calls.stream().map(ToolCall::runId).distinct().toList();
    if (runs.isEmpty() || runs.size() > RUN_LIMIT) return Map.of();
    String scope = SqliteProjectAgentEventStore.scope(project);
    String conversation =
        UUID.nameUUIDFromBytes(session.getBytes(StandardCharsets.UTF_8)).toString();
    String sql =
        """
        SELECT e.id,e.sequence,e.run_id,e.session_id,e.event_type,e.created_seconds,e.created_nanos,
               e.conversation_key,length(CAST(e.record AS BLOB)),e.record,
               o.kind,o.scope,o.conversation_key,o.run_id,o.relative_path,o.size,o.sha256,
               o.created,o.origin_verified,o.status
        FROM agent_events e
        LEFT JOIN stored_objects o ON o.id='event:'||e.project_id||':'||e.id
        WHERE e.project_id=?
        UNION ALL
        SELECT NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL,0,NULL,
               NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL
        FROM stored_objects orphan
        WHERE ((orphan.scope=? AND orphan.kind='EVENT') OR (orphan.id>=? AND orphan.id<?))
          AND NOT EXISTS (
            SELECT 1 FROM agent_events e WHERE e.project_id=? AND e.id=substr(orphan.id,?)
          )
        LIMIT ?
        """;
    try (var query = db.prepareStatement(sql)) {
      query.setString(1, scope);
      query.setString(2, scope);
      String prefix = "event:" + scope;
      query.setString(3, prefix + ":");
      query.setString(4, prefix + ";");
      query.setString(5, scope);
      query.setInt(6, prefix.length() + 2);
      query.setInt(7, PROJECT_ROW_LIMIT + 1);
      try (var rows = query.executeQuery()) {
        int scanned = 0;
        int matched = 0;
        long remainingProjectBytes = PROJECT_BYTE_LIMIT;
        long remainingRunBytes = BYTE_LIMIT;
        var runIds = Set.copyOf(runs);
        while (rows.next()) {
          long size = rows.getLong(9);
          // An orphan in the project's ledger has no body to establish its original Run.
          if (Thread.currentThread().isInterrupted()
              || ++scanned > PROJECT_ROW_LIMIT
              || size > remainingProjectBytes
              || size <= 0
              || size > SqliteProjectAgentEventStore.MAX_RECORD_BYTES) return Map.of();
          remainingProjectBytes -= size;
          String record = rows.getString(10);
          var envelope = JSON.readTree(record);
          if (!envelope.isObject()) return Map.of();
          if (!runIds.contains(Objects.toString(rows.getString(3), ""))
              && !runIds.contains(Objects.toString(rows.getString(14), ""))
              && !runIds.contains(envelope.path("runId").asText())) continue;
          if (++matched > ROW_LIMIT || size > remainingRunBytes) return Map.of();
          remainingRunBytes -= size;
          // Decode original numerics directly to preserve the stored timestamp's nanoseconds.
          var event = JSON.readValue(record, AgentEvent.class);
          Registered registered =
              readRow(rows, project, scope, session, conversation, size, record, event);
          if (registered == null || !accept(matches, registered)) return Map.of();
        }
      }
    }
    var results = new HashMap<ToolCall, ToolResult>();
    for (var match : matches.values()) {
      var verified = match.verifiedResult();
      if (verified != null) results.put(match.call, verified);
    }
    return Map.copyOf(results);
  }

  private static Registered readRow(
      ResultSet row,
      String project,
      String scope,
      String session,
      String conversation,
      long size,
      String record,
      AgentEvent event)
      throws SQLException, NoSuchAlgorithmException {
    if (!session.equals(row.getString(4))
        || !conversation.equals(row.getString(8))
        || !"EVENT".equals(row.getString(11))
        || !scope.equals(row.getString(12))
        || !conversation.equals(row.getString(13))
        || row.getString(3) == null
        || !row.getString(3).equals(row.getString(14))
        || !("sqlite/agent_events/" + scope + "/" + row.getLong(2)).equals(row.getString(15))
        || !row.getBoolean(19)
        || !"AVAILABLE".equals(row.getString(20))
        || !SqliteProjectAgentEventStore.matchesEventBody(
            record, size, row.getLong(16), row.getString(17))) {
      return null;
    }
    return event.version() == 1
            && project.equals(event.projectId())
            && session.equals(event.sessionId())
            && row.getString(1).equals(event.id())
            && row.getLong(2) > 0
            && row.getLong(2) == event.sequence()
            && row.getString(3).equals(event.runId())
            && row.getString(5).equals(event.type().name())
            && row.getLong(6) == event.timestamp().getEpochSecond()
            && row.getInt(7) == event.timestamp().getNano()
            && event.timestamp().toString().equals(row.getString(18))
        ? new Registered(event, row.getString(17))
        : null;
  }

  private static boolean accept(Map<Invocation, Match> matches, Registered registered) {
    var event = registered.event();
    switch (event.type()) {
      case TOOL_STARTED -> {
        if (!(event.payload() instanceof ToolStartedPayload p)) return false;
        return accept(matches, registered, p.toolCallId(), p.toolName());
      }
      case TOOL_COMPLETED -> {
        if (!(event.payload() instanceof ToolCompletedPayload p)) return false;
        return accept(matches, registered, p.toolCallId(), p.toolName());
      }
      case TOOL_FAILED -> {
        if (!(event.payload() instanceof ToolFailedPayload p) || p.error() == null) return false;
        return accept(matches, registered, p.toolCallId(), p.toolName());
      }
      default -> {
        return !(event.payload() instanceof ToolCompletedPayload)
            && !(event.payload() instanceof ToolFailedPayload)
            && (!(event.payload() instanceof ToolStartedPayload)
                || event.type() == AgentEventType.TOOL_PLANNED);
      }
    }
  }

  private static boolean accept(
      Map<Invocation, Match> matches, Registered registered, String id, String name) {
    if (id == null || id.isBlank() || name == null || name.isBlank()) return false;
    var event = registered.event();
    if (event.correlationId() != null && !event.correlationId().equals(id)) return false;
    var match = matches.get(new Invocation(event.runId(), id));
    if (match != null) match.accept(registered, name);
    return true;
  }
}
