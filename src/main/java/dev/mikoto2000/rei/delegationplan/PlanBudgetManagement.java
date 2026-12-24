package dev.mikoto2000.rei.delegationplan;

import dev.mikoto2000.rei.storage.SqliteDelegationLedger;
import dev.mikoto2000.rei.storage.StorageDatabase;
import dev.mikoto2000.rei.subagent.ExternalDelegationContentGuard;
import dev.mikoto2000.rei.subagent.SubAgentRunner;
import dev.mikoto2000.rei.toolcontract.DelegationApprovalPort;
import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import dev.mikoto2000.rei.toolcontract.DelegationProblem.Code;
import dev.mikoto2000.rei.tooldelivery.ReadingRun;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Human-only decisions on a single owned run. Holds are independent of observation and strict
 * usage.
 */
final class PlanBudgetManagement {
  record Request(
      String action, String attempt, Integer limit, String unit, Instant until, String reason) {}

  private record Decision(
      String id, String digest, String run, Instant deadline, boolean applied) {}

  private final StorageDatabase db;
  private final SqliteDelegationLedger ledger;
  private final DelegationApprovalPort approvals;
  private final Clock clock;
  private final CopilotRetention retention;

  PlanBudgetManagement(
      StorageDatabase db,
      SqliteDelegationLedger ledger,
      DelegationApprovalPort approvals,
      Clock clock,
      @org.jspecify.annotations.Nullable CopilotRetention retention) {
    this.retention = retention;
    this.db = db;
    this.ledger = ledger;
    this.approvals = approvals;
    this.clock = clock;
  }

  Object handle(ReadingRun owner, Request request, boolean strictConcurrency) {
    SubAgentRunner.requireShellDelegationOwner(owner);
    var scope = PlanDisclosure.scope(owner);
    var target =
        ledger
            .inspect(scope, request.attempt())
            .orElseThrow(() -> new DelegationProblem(Code.EXECUTION_OWNER_DENIED));
    var host = ledger.hostStatus(scope, target.id());
    String planRef =
        host.isEmpty() ? ledger.protectedPlan(scope, target.id()).planRef() : "app-v1:source:";
    boolean nativeTurn =
        planRef.startsWith("claude-v1:")
            || planRef.startsWith("cli-v1:")
            || planRef.startsWith("app-v1:")
            || planRef.startsWith("copilot-v1:");
    String action = request.action();
    if (Set.of("usage", "holds", "exposure").contains(action)) {
      if (request.reason() != null
          || request.until() != null
          || request.unit() != null
          || request.limit() != null) throw new DelegationProblem(Code.INVALID_ARGUMENTS);
      var report = status(scope, target, nativeTurn);
      if (retention != null
          && planRef.startsWith("copilot-v1:")
          && !planRef.startsWith("copilot-v1:proposal:")) {
        report.put("continuationRetention", retention.state(target.id()));
        report.put("continuationLimit", CopilotRetention.LIMIT);
      }
      if (!host.isEmpty()) {
        report.put("host", host);
        report.put("unknownUsage", target.operations().isEmpty() ? 0 : 1);
        report.put("observedTokens", null);
        report.put("confirmedCostUsd", null);
        report.put(
            "observedTokenSubtotal",
            ledger
                .appSession(scope, target.id())
                .map(SqliteDelegationLedger.AppSession::observedTokens)
                .orElse(null));
        var subtotal = ledger.copilotSession(scope, target.id()).get("observed_tokens");
        if (subtotal != null) report.put("observedTokenSubtotal", Long.valueOf(subtotal));
        if (!"MATCHED".equals(host.get("evidence"))) {
          int bound =
              Math.max(
                  target.operations().size(),
                  Integer.parseInt(host.getOrDefault("preservedClaims", "2")));
          if ("1".equals(host.get("claims"))) bound = 2;
          report.put("unconfirmedExternal", bound);
          report.put("runtimeOperationsClaimed", bound);
          report.put("unknownUsage", 1);
          report.put(
              "observedTokenSubtotal",
              host.containsKey("preservedTokens")
                  ? Long.valueOf(host.get("preservedTokens"))
                  : null);
        }
      }
      if (planRef.startsWith("cli-v1:") || planRef.startsWith("claude-v1:")) {
        var process = ledger.cliProcess(scope, target.id());
        var subtotal = process.get("subtotal");
        report.put("observedTokenSubtotal", subtotal == null ? null : Long.valueOf(subtotal));
        if (planRef.startsWith("claude-v1:")) {
          report.put("reportedCostUsd", reportedCost(process.get("usage")));
          report.put("confirmedCostUsd", null);
        }
      }
      return report;
    }
    if (planRef.startsWith("app-v1:source:")) throw new DelegationProblem(Code.PROFILE_DENIED);
    if (request.reason() == null
        || request.reason().isBlank()
        || request.reason().length() > 256
        || request.reason().chars().anyMatch(Character::isISOControl)
        || ExternalDelegationContentGuard.hasUnmaskedCredentials(request.reason()))
      throw new DelegationProblem(Code.INVALID_ARGUMENTS);
    if (action.equals("release-hold")) {
      if (request.until() != null || request.limit() != null || request.unit() != null)
        throw new DelegationProblem(Code.INVALID_ARGUMENTS);
    } else {
      if (request.limit() == null
          || request.limit() < 1
          || request.until() == null
          || !request.until().isAfter(clock.instant())
          || request.until().isAfter(clock.instant().plusSeconds(86400)))
        throw new DelegationProblem(Code.INVALID_ARGUMENTS);
      if (action.equals("add-parallel")) {
        if (strictConcurrency) throw new DelegationProblem(Code.CAPABILITY_UNVERIFIED);
        if (request.limit() != 1 || request.unit() != null)
          throw new DelegationProblem(Code.INVALID_ARGUMENTS);
      } else if (!action.equals("add-budget")
          || !(nativeTurn ? "attempts" : "llm-calls").equals(request.unit())
          || request.limit() > (nativeTurn ? 1 : 16))
        throw new DelegationProblem(Code.INVALID_ARGUMENTS);
    }
    if (target.state() != SqliteDelegationLedger.State.UNKNOWN)
      throw new DelegationProblem(Code.CONFLICT);
    var unknown =
        target.operations().stream()
            .filter(op -> !op.terminal())
            .findFirst()
            .orElseThrow(() -> new DelegationProblem(Code.CONFLICT));
    String summary =
        action
            + " | run "
            + target.id()
            + " | unresolved operation "
            + unknown.id()
            + " | limit "
            + request.limit()
            + " | unit "
            + request.unit()
            + " | until "
            + request.until()
            + " | reason "
            + request.reason()
            + " | existing strict consumption and unresolved external exposure remain charged. Extra allowances apply only to a separately approved U3 run.";
    String digest = digest(summary);
    var decision =
        db.transaction(c -> {
          try (var insert =
              c.prepareStatement(
                  """
                  INSERT INTO delegation_budget_actions(id,attempt,operation,kind,digest,run,deadline,amount,until_ms)
                  VALUES(?,?,?,?,?,?,?,?,?) ON CONFLICT(attempt,operation,kind) DO UPDATE SET id=excluded.id,
                      digest=excluded.digest,run=excluded.run,deadline=excluded.deadline,amount=excluded.amount,until_ms=excluded.until_ms
                    WHERE delegation_budget_actions.applied=0 AND delegation_budget_actions.deadline<=?
                  """)) {
            insert.setString(1, "budget-" + java.util.UUID.randomUUID());
            insert.setString(2, target.id());
            insert.setString(3, unknown.id());
            insert.setString(4, action);
            insert.setString(5, digest);
            insert.setString(6, owner.runId());
            long expires = clock.millis() + 300000;
            insert.setLong(
                7,
                request.until() == null
                    ? expires
                    : Math.min(expires, request.until().toEpochMilli()));
            insert.setInt(8, request.limit() == null ? 0 : request.limit());
            insert.setLong(9, request.until() == null ? 0 : request.until().toEpochMilli());
            insert.setLong(10, clock.millis());
            insert.executeUpdate();
          }
          try (var query =
              c.prepareStatement(
                  "SELECT id,digest,run,deadline,applied FROM delegation_budget_actions WHERE attempt=? AND operation=? AND kind=?")) {
            query.setString(1, target.id());
            query.setString(2, unknown.id());
            query.setString(3, action);
            try (var row = query.executeQuery()) {
              if (!row.next() || !digest.equals(row.getString(2)))
                throw new DelegationProblem(Code.CONFLICT);
              return new Decision(
                  row.getString(1),
                  digest,
                  row.getString(3),
                  Instant.ofEpochMilli(row.getLong(4)),
                  row.getInt(5) != 0);
            }
          }
        });
    if (decision.applied()) return Map.of("state", "APPLIED", "decision", decision.id());
    var approver = SubAgentRunner.shellDelegationOwner(owner, decision.run());
    var binding = new DelegationApprovalPort.Binding(decision.id(), digest, decision.deadline());
    var approval = approvals.requestFixed(approver, binding, summary);
    try {
      approvals.prepareFixed(approver, binding, approval);
    } catch (IllegalStateException pending) {
      return Map.of("state", "APPROVAL_REQUIRED", "approval", approval);
    }
    db.withWriterLock(() ->
        approvals.withPreparedFence(
            approver,
            binding,
            approval,
            () ->
                db.transaction(c -> {
                  try (var update =
                      c.prepareStatement(
                          """
                          UPDATE delegation_budget_actions SET applied=1,approval=? WHERE id=? AND digest=? AND deadline>?
                          AND EXISTS(SELECT 1 FROM delegation_operations o JOIN delegation_attempts a ON a.id=o.attempt_id
                            WHERE a.id=delegation_budget_actions.attempt AND a.state='UNKNOWN' AND o.id=delegation_budget_actions.operation AND o.state='POSSIBLE')
                          """)) {
                    update.setString(1, approval);
                    update.setString(2, decision.id());
                    update.setString(3, digest);
                    update.setLong(4, clock.millis());
                    if (update.executeUpdate() != 1) throw new DelegationProblem(Code.CONFLICT);
                  }
                  return null;
                })));
    return Map.of("state", "APPLIED", "decision", decision.id());
  }

  private static java.math.BigDecimal reportedCost(String sample) {
    if (sample == null) return null;
    try {
      var value =
          StorageDatabase.JSON
              .reader()
              .with(
                  com.fasterxml.jackson.databind.DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
              .readTree(sample)
              .path("reported_cost_usd");
      return value.isNumber() ? value.decimalValue() : null;
    } catch (com.fasterxml.jackson.core.JsonProcessingException invalidEvidence) {
      throw new IllegalStateException("Unreadable Claude accounting evidence", invalidEvidence);
    }
  }

  private Map<String, Object> status(
      SqliteDelegationLedger.Scope scope,
      SqliteDelegationLedger.Attempt attempt,
      boolean nativeTurn) {
    var operations = attempt.operations();
    var actions =
        db.read(c -> {
          var list = new java.util.ArrayList<Map<String, Object>>();
          try (var sql =
              c.prepareStatement(
                  "SELECT kind,amount,until_ms,child FROM delegation_budget_actions WHERE attempt=? AND applied=1 ORDER BY kind")) {
            sql.setString(1, attempt.id());
            try (var row = sql.executeQuery()) {
              while (row.next())
                list.add(
                    Map.of(
                        "kind",
                        row.getString(1),
                        "amount",
                        row.getInt(2),
                        "expiresEpochMs",
                        row.getLong(3),
                        "allocated",
                        row.getString(4) != null));
            }
          }
          return List.copyOf(list);
        });
    var report = new java.util.LinkedHashMap<String, Object>();
    report.put(
        "observedTokens",
        operations.stream().anyMatch(o -> o.observedTokens() == null)
            ? null
            : operations.stream()
                .mapToLong(SqliteDelegationLedger.Operation::observedTokens)
                .sum());
    report.putAll(
        Map.of(
            "attempt",
            attempt.id(),
            nativeTurn ? "runtimeOperationsClaimed" : "strictCallsIssued",
            operations.size(),
            "observedTokenSubtotal",
            operations.stream()
                .map(SqliteDelegationLedger.Operation::observedTokens)
                .filter(java.util.Objects::nonNull)
                .mapToLong(Long::longValue)
                .sum(),
            "unknownUsage",
            operations.stream().filter(o -> o.observedTokens() == null).count(),
            "unconfirmedExternal",
            operations.stream().filter(o -> !o.terminal()).count(),
            "holdReleased",
            actions.stream().anyMatch(a -> "release-hold".equals(a.get("kind"))),
            "decisions",
            actions));
    if (nativeTurn) {
      report.put("internalModelCalls", "UNKNOWN");
      var copilot = ledger.copilotSession(scope, attempt.id());
      if (!copilot.isEmpty()) {
        String partial = copilot.get("observed_tokens");
        report.put("observedTokenSubtotal", partial == null ? null : Long.valueOf(partial));
        // Older Copilot rows also contain per-call observations without a finality proof.
        report.put("observedTokens", null);
        report.put("unknownUsage", (long) operations.size());
        if (copilot.containsKey("observationAfterClose"))
          report.put("unconfirmedExternal", (long) operations.size());
      }
      ledger
          .appSession(scope, attempt.id())
          .ifPresent(session -> {
            if (session.observedTokens() != null)
              report.put("observedTokenSubtotal", session.observedTokens());
          });
    }
    return report;
  }

  private static String digest(String value) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    } catch (java.security.NoSuchAlgorithmException impossible) {
      throw new IllegalStateException(impossible);
    }
  }
}
