package dev.mikoto2000.rei.delegationplan;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import dev.mikoto2000.rei.copilot.CopilotDelegation;
import dev.mikoto2000.rei.copilot.CopilotHistory;
import dev.mikoto2000.rei.copilot.CopilotTurn;
import dev.mikoto2000.rei.storage.ProtectedDelegationSnapshots;
import dev.mikoto2000.rei.storage.SqliteDelegationLedger;
import dev.mikoto2000.rei.storage.StorageDatabase;
import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;

final class CopilotSnapshot {
  private CopilotSnapshot() {}

  /**
   * Partial provider observations are evidence for a subtotal, even when final usage is unknown.
   */
  record ObservedAccounting(String calls, Long subtotal) {
    void requirePreserved(Map<String, String> journal, Long finalTokens) {
      if (finalTokens != null || !matchesJournal(journal))
        throw new DelegationProblem(DelegationProblem.Code.CONFLICT);
    }

    private boolean matchesJournal(Map<String, String> recorded) {
      String samples = recorded.get("usage_samples");
      if (samples == null) return false;
      try {
        var reader =
            StorageDatabase.JSON
                .readerFor(JsonNode.class)
                .with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        JsonNode journal = reader.readValue(samples);
        if (journal == null || !journal.isObject()) return false;
        var persistedCalls = journal.path("calls");
        if (!persistedCalls.isArray()
            || persistedCalls.size() != 1
            || !persistedCalls.equals(reader.readValue(calls))) return false;
        var call = persistedCalls.get(0);
        var request = call.path("request");
        var input = counter(call.path("input"));
        var output = counter(call.path("output"));
        Long total =
            input == null && output == null
                ? null
                : Math.addExact(input == null ? 0L : input, output == null ? 0L : output);
        return request.isTextual()
            && !request.textValue().isBlank()
            && Objects.equals(subtotal, total)
            && Objects.equals(recorded.get("observed_tokens"), Objects.toString(total, null));
      } catch (IOException | IllegalArgumentException | ArithmeticException malformed) {
        return false;
      }
    }

    private static Long counter(JsonNode value) {
      if (value.isNull()) return null;
      if (value.isIntegralNumber() && value.canConvertToLong() && value.longValue() >= 0)
        return value.longValue();
      throw new IllegalArgumentException("Invalid Copilot token counter");
    }
  }

  static String digest(PlanDisclosure.Document doc, CopilotDelegation.Binding binding, int limit) {
    try {
      byte[] bytes =
          StorageDatabase.JSON.writeValueAsBytes(
              List.of(
                  "copilot-v1",
                  doc.goal().startsWith("continue/")
                      ? doc.goal()
                      : "empty/stdio/no-tools/one-message",
                  binding,
                  doc.profile(),
                  doc.root(),
                  doc.agent(),
                  doc.instructions(),
                  PlanDisclosure.input(doc).getFirst().content()));
      if (bytes.length > limit)
        throw new IllegalArgumentException("Copilot snapshot exceeds send limit");
      return HexFormat.of()
          .formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (java.io.IOException | java.security.NoSuchAlgorithmException failure) {
      throw new IllegalStateException("Cannot freeze Copilot input", failure);
    }
  }

  static FixedSnapshotOperation operation(
      CopilotDelegation provider,
      CopilotDelegation.Binding binding,
      StorageDatabase db,
      SqliteDelegationLedger ledger,
      SqliteDelegationLedger.Lease lease,
      PlanDisclosure.Document doc,
      String digest,
      FixedSnapshotOperation.Outcomes outcomes,
      Clock clock,
      Supplier<Duration> remaining,
      int receiveLimit,
      Consumer<Runnable> fence,
      Runnable current,
      SourceDisclosure extra,
      CopilotHistory capture,
      AtomicReference<ObservedAccounting> accounting,
      CopilotRetention.Entry pending) {
    var resume = pending == null ? null : pending.value();
    String instance = extra == null ? UUID.randomUUID().toString() : extra.instance;
    String session = resume == null ? UUID.randomUUID().toString() : resume.session();
    String clientTurn = UUID.randomUUID().toString();
    var journal =
        new CopilotTurn.Journal() {
          private static final String OWNER =
              " WHERE instance=? AND operation IN (SELECT id FROM delegation_operations WHERE attempt_id=? AND epoch=?)";

          private void update(String sql, Object... params) {
            updateObserved(null, sql, params);
          }

          private void updateObserved(Long subtotal, String sql, Object... params) {
            ledger.recordCopilot(
                lease,
                instance,
                subtotal,
                connection -> {
                  try (var statement = connection.prepareStatement(sql)) {
                    for (int i = 0; i < params.length; i++) statement.setObject(i + 1, params[i]);
                    if (statement.executeUpdate() != 1)
                      throw new IllegalStateException("Copilot operation fenced");
                  }
                  return null;
                });
          }

          public dev.mikoto2000.rei.copilot.CopilotSource.Host source() {
            return extra;
          }

          public CopilotHistory capture() {
            return capture;
          }

          public CopilotHistory continuation() {
            return resume == null ? null : resume.history();
          }

          public void issue(String stage, Runnable send) {
            Consumer<Runnable> authorized = "launch".equals(stage) ? Runnable::run : fence;
            Runnable issue =
                () ->
                    db.withWriterLock(() ->
                        authorized.accept(() -> {
                          ledger.requireLiveLease(lease, clock.instant());
                          switch (stage) {
                            case "launch" ->
                                update(
                                    """
                                    INSERT INTO delegation_copilot_sessions(operation,instance,session,client_turn,stage)
                                    SELECT o.id,?,?,?,'LAUNCH' FROM delegation_operations o JOIN delegation_attempts a ON a.id=o.attempt_id
                                    WHERE o.attempt_id=? AND o.epoch=? AND a.plan_ref LIKE 'copilot-v1:%' AND o.ordinal=1
                                    """,
                                    instance, session, clientTurn, lease.attempt(), lease.epoch());
                            case "create" -> transition("LAUNCH", "CREATE_INTENT");
                            case "created" -> transition("CREATE_INTENT", "CREATED");
                            case "send" -> transition("CREATED", "SEND_INTENT");
                            default ->
                                throw new IllegalArgumentException("Unsupported Copilot operation");
                          }
                          ledger.requireLiveLease(lease, clock.instant());
                          if (resume != null && "launch".equals(stage)) {
                            resume.claim();
                            evidence("continuation", resume.evidence());
                          }
                          if (extra != null) extra.initial(stage);
                          ledger.requireLiveLease(lease, clock.instant());
                          if (pending != null) pending.requireLive();
                          send.run();
                        }));
            if ("launch".equals(stage)) issue.run();
            else if (extra == null) ledger.withCopilotParent(lease, issue);
            else ledger.disclosure().run(issue);
          }

          private void transition(String before, String after) {
            update(
                "UPDATE delegation_copilot_sessions SET stage=?" + OWNER + " AND stage=?",
                after,
                instance,
                lease.attempt(),
                lease.epoch(),
                before);
          }

          public void receipt(String message) {
            update(
                "UPDATE delegation_copilot_sessions SET stage='RECEIVED',message=?"
                    + OWNER
                    + " AND stage='SEND_INTENT'",
                message,
                instance,
                lease.attempt(),
                lease.epoch());
          }

          public void observe(String turn, String finalMessage, Long tokens) {
            update(
                """
                UPDATE delegation_copilot_sessions SET turn=COALESCE(turn,?),final_message=COALESCE(final_message,?),
                observed_tokens=COALESCE(?,observed_tokens)
                """
                    + OWNER
                    + " AND stage IN ('SEND_INTENT','RECEIVED') AND (turn IS NULL OR turn=?) AND (final_message IS NULL OR final_message=? OR ? IS NULL)",
                turn,
                finalMessage,
                tokens,
                instance,
                lease.attempt(),
                lease.epoch(),
                turn,
                finalMessage,
                finalMessage);
          }

          public void usage(List<CopilotTurn.Usage> samples, Long subtotal) {
            String calls = encode(samples);
            if (accounting != null)
              accounting.compareAndSet(null, new ObservedAccounting(calls, subtotal));
            updateObserved(
                subtotal,
                """
                UPDATE delegation_copilot_sessions SET
                  usage_samples=json_set(COALESCE(usage_samples,'{}'),'$.calls',json(?)),
                  observed_tokens=COALESCE(?,observed_tokens)
                """
                    + OWNER
                    + " AND stage IN ('SEND_INTENT','RECEIVED')",
                calls,
                subtotal,
                instance,
                lease.attempt(),
                lease.epoch());
          }

          public void evidence(String kind, java.util.Map<String, ?> fields) {
            update(
                "UPDATE delegation_copilot_sessions SET usage_samples=json_set(COALESCE(usage_samples,'{}'),?,json(?))"
                    + OWNER,
                "$." + kind,
                encode(fields),
                instance,
                lease.attempt(),
                lease.epoch());
          }

          private String encode(Object fields) {
            try {
              return StorageDatabase.JSON.writeValueAsString(fields);
            } catch (java.io.IOException invalid) {
              throw new IllegalStateException("Unable to record Copilot observation", invalid);
            }
          }

          public void afterClose(String kind, String event) {
            ledger.quarantineCopilotCallback(lease, instance, kind, event);
          }

          public void terminal(UUID event) {
            update(
                "UPDATE delegation_copilot_sessions SET idle_event=?"
                    + OWNER
                    + " AND stage IN ('SEND_INTENT','RECEIVED') AND idle_event IS NULL",
                event.toString(),
                instance,
                lease.attempt(),
                lease.epoch());
          }

          public void abortAccepted() {
            update(
                "UPDATE delegation_copilot_sessions SET abort_accepted=1"
                    + OWNER
                    + " AND abort_requested=1",
                instance,
                lease.attempt(),
                lease.epoch());
          }

          public void abortRequested() {
            update(
                "UPDATE delegation_copilot_sessions SET abort_requested=1" + OWNER,
                instance,
                lease.attempt(),
                lease.epoch());
          }
        };
    return new FixedSnapshotOperation(
        binding.registration(),
        binding.model(),
        digest,
        (stopped, handoff) -> {
          var result =
              CopilotTurn.execute(
                  provider,
                  binding,
                  session,
                  clientTurn,
                  doc.instructions(),
                  (extra == null ? PlanDisclosure.input(doc) : SourceDisclosure.input(doc))
                      .getFirst()
                      .content(),
                  Math.min(receiveLimit, ProtectedDelegationSnapshots.MAX_PAYLOAD_BYTES),
                  remaining,
                  () -> {
                    if (stopped.getAsBoolean()) return true;
                    try {
                      current.run();
                      ledger.requireLiveLease(lease, clock.instant());
                      return false;
                    } catch (RuntimeException fenced) {
                      return true;
                    }
                  },
                  handoff,
                  journal);
          return new SnapshotObservation(
              true, extra == null || extra.both(), result.text(), result.tokens(), result);
        },
        ledger,
        lease,
        outcomes,
        clock,
        fence) {
      @Override
      public dev.mikoto2000.rei.subagent.SubAgentResult execute(Runnable recheck) {
        // Run inside the existing writer fence before claim as well as before adoption.
        return super.execute(() -> {
          recheck.run();
          if (pending != null) pending.requireLive();
        });
      }
    };
  }
}
