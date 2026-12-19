package dev.mikoto2000.rei.subagent.inventory;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

/** Only fixed labels and aggregate facts leave the operator's isolated process. */
record Inventory(
    int generation,
    String storageOrigin,
    String migration,
    Map<String, String> media,
    Map<String, Long> metrics,
    List<String> missing,
    List<String> holds,
    Map<String, Comparison> comparison) {
  static Inventory assess(
      Connection db, int version, Map<String, String> media, java.util.Set<String> issues)
      throws SQLException {
    var facts = new Facts(db);
    for (String name : List.of("C", "M")) if (!media.containsKey(name)) facts.missing.add(name);
    try (var q =
        db.prepareStatement(
            "SELECT count(*) FROM S.storage_migrations WHERE version=? AND status='COMPLETE'")) {
      q.setInt(1, version);
      try (var row = q.executeQuery()) {
        if (row.next()) facts.values.put("migrations", row.getLong(1));
      }
    } catch (SQLException unavailable) {
      if (unavailable.getErrorCode() != 1) throw unavailable;
      facts.missing.add("migrations");
    }
    facts.measure(
        "pristine",
        "SELECT pristine FROM S.delegation_rollout_origin WHERE singleton=1 AND pristine IN (0,1)");
    facts.authority();
    facts.snapshots();
    facts.history();
    facts.compareWitnesses(issues);
    long origin = facts.values.getOrDefault("pristine", -1L);
    String label =
        version < 31
            ? "PRE_31"
            : origin == 0 ? "PRE_EXISTING" : origin == 1 ? "FRESH_AT_31" : "UNVERIFIED";
    var reasons = new TreeSet<String>();
    reasons.add("INDEPENDENT_RESTORE_NOT_PROVEN");
    if (!facts.missing.isEmpty()) reasons.add("INCOMPLETE");
    if (!"FRESH_AT_31".equals(label) || facts.values.getOrDefault("migrations", 0L) != 1)
      reasons.add("ORIGIN");
    if (version < 37 || facts.missing.contains("legacyAllPlan")) reasons.add("ALL_PLAN");
    facts.flag(reasons, "ALL_PLAN", "legacyAllPlan");
    facts.flag(reasons, "REGISTRATION_REVIEW", "multiRegistrationScopes");
    facts.flag(reasons, "HOST_INDEPENDENT_EVIDENCE", "hostCalls");
    facts.flag(reasons, "JOURNAL", "journalConflicts");
    facts.flag(reasons, "BILLING_SCOPE", "legacyAttributed", "legacyScopes", "deniedScopes");
    facts.flag(
        reasons,
        "OWNER",
        "ownerGaps",
        "grantOwnersMissing",
        "unassigned",
        "implementationOwnersMissing",
        "lineageGaps");
    facts.flag(
        reasons,
        "UNCONFIRMED",
        "unknownAttempts",
        "activeAttempts",
        "unknownUsage",
        "localUnknown",
        "possible",
        "unconfirmedExternal");
    facts.flag(reasons, "SNAPSHOT", "missingSnapshots", "corruptSnapshots");
    facts.flag(reasons, "WITNESS", "missingIssues", "orphanIssues");
    facts.flag(
        reasons, "CROSS_STORE", "checkpointRootGaps", "firingGaps", "operationGaps", "reviewGaps");
    facts.flag(reasons, "GIT", "openGitClaims", "unmergedRevisions", "legacyClaims");
    facts.flag(
        reasons,
        "RESULT",
        "pendingReviews",
        "pendingChanges",
        "unadoptedResponses",
        "unvalidatedResults",
        "dotMissing");
    boolean bound = false;
    if (facts.values.getOrDefault("changes", 0L) > 0) {
      try {
        long verified = Comparison.verify(db);
        if (verified >= 0) facts.values.put("verifiedChangeBindings", verified);
        bound =
            verified > 0
                && verified == facts.values.get("changes")
                && facts.values.getOrDefault("migrations", 0L) == 1;
      } catch (SQLException unavailable) {
        if (unavailable.getErrorCode() != 1) throw unavailable;
        facts.missing.add("verifiedChangeBindings");
      }
      if (!bound) reasons.add("CHANGE_BINDING");
    }
    // Only the project-bound, offline C projection can qualify. Reject every other risk signal.
    boolean candidate =
        bound
            && version == 40
            && java.util.Set.of("INDEPENDENT_RESTORE_NOT_PROVEN", "INCOMPLETE", "RESULT")
                .containsAll(reasons)
            && facts.idleStorage();
    return new Inventory(
        version,
        label,
        "HOLD",
        new TreeMap<>(media),
        facts.values,
        List.copyOf(facts.missing),
        List.copyOf(reasons),
        Comparison.routes(bound, candidate));
  }

  private static final class Facts {
    private final Connection db;
    private final Map<String, Long> values = new TreeMap<>();
    private final TreeSet<String> missing = new TreeSet<>();

    Facts(Connection db) {
      this.db = db;
    }

    void authority() throws SQLException {
      measure(
          "legacyScopes", "SELECT count(*) FROM S.delegation_dispatch_routes WHERE lane='LEGACY'");
      measure(
          "managedScopes",
          "SELECT count(*) FROM S.delegation_dispatch_routes WHERE lane='MANAGED'");
      measure("registrations", "SELECT count(DISTINCT registration) FROM S.delegation_attempts");
      measure("billingScopes", "SELECT count(*) FROM S.delegation_exposure");
      measure("deniedScopes", "SELECT count(*) FROM S.delegation_exposure WHERE denied=1");
      measure("verifiedRoutes", "SELECT count(*) FROM S.delegation_verified_plan_routes");
      measure("grants", "SELECT count(*) FROM S.delegation_grants");
      measure("revoked", "SELECT count(*) FROM S.delegation_grants WHERE revoked=1");
      measure("grantVersions", "SELECT count(*) FROM S.delegation_grant_versions");
      measure("grantUses", "SELECT count(*) FROM S.delegation_grant_uses");
      measure("grantHistory", "SELECT count(*) FROM S.delegation_grant_history");
      measure("grantDebits", "SELECT count(*) FROM S.delegation_grant_debits");
      measure(
          "grantOwnersMissing",
          "SELECT count(*) FROM S.delegation_grant_authorities WHERE trim(project)='' OR trim(session)='' OR trim(principal)=''");
      measure(
          "legacyAllPlan",
          "SELECT count(*) FROM S.delegation_grant_authorities WHERE state='LEGACY_UNRESOLVED' AND scope IN ('*','')");
      measure(
          "legacyAttributed",
          "SELECT count(*) FROM S.delegation_grant_authorities WHERE state='LEGACY_UNRESOLVED' AND scope NOT IN ('*','')");
      measure(
          "legacyDebits",
          "SELECT count(*) FROM S.delegation_grant_debits JOIN S.delegation_grant_authorities USING(lineage) WHERE state='LEGACY_UNRESOLVED'");
      measure(
          "legacyUnknownAttempts",
          "SELECT count(*) FROM S.delegation_attempts a JOIN S.delegation_grant_authorities h ON a.grant_lineage=h.lineage WHERE h.state='LEGACY_UNRESOLVED' AND a.state='UNKNOWN'");
      measure(
          "legacyUnconfirmed",
          "SELECT count(*) FROM S.delegation_attempts a JOIN S.delegation_grant_authorities h ON a.grant_lineage=h.lineage JOIN S.delegation_operations o ON a.id=o.attempt_id WHERE h.state='LEGACY_UNRESOLVED' AND o.state='POSSIBLE'");
      measure(
          "lineageGaps",
          """
          SELECT count(*) FROM S.delegation_attempts a LEFT JOIN S.delegation_grant_authorities h ON a.grant_lineage=h.lineage
           WHERE a.grant_lineage IS NOT NULL AND (h.lineage IS NULL OR (h.scope<>'*' AND h.scope<>a.exposure_scope)
           OR a.project<>h.project OR a.session<>h.session OR a.principal<>h.principal)
          """);
      measure(
          "aliasesBeyondFirst",
          "SELECT count(*)-count(DISTINCT lineage) FROM S.delegation_grant_aliases");
      measure(
          "unassigned",
          "SELECT count(*) FROM S.delegation_attempts a LEFT JOIN S.delegation_dispatch_routes d ON d.scope=a.exposure_scope WHERE d.scope IS NULL OR trim(a.registration)='' OR trim(a.principal)='' OR trim(a.session)='' OR trim(a.project)=''");
      measure("attempts", "SELECT count(*) FROM S.delegation_attempts");
      measure("consumed", "SELECT count(*) FROM S.delegation_attempts WHERE approval_consumed=1");
      measure(
          "unusedDecisions",
          "SELECT count(*) FROM S.delegation_attempts WHERE approval IS NOT NULL AND approval_consumed=0");
      measure(
          "callSlots", "SELECT coalesce(sum(call_slots),0) FROM S.delegation_shell_activations");
      measure(
          "reservationRecords",
          "SELECT count(*) FROM S.delegation_shell_activations WHERE reserved<>0");
      measure("budgetActions", "SELECT count(*) FROM S.delegation_budget_actions WHERE applied=1");
      measure(
          "unknownAttempts", "SELECT count(*) FROM S.delegation_attempts WHERE state='UNKNOWN'");
      measure("activeAttempts", "SELECT count(*) FROM S.delegation_attempts WHERE state='ACTIVE'");
      measure(
          "stoppedAttempts", "SELECT count(*) FROM S.delegation_attempts WHERE state='STOPPED'");
      measure(
          "multiRegistrationScopes",
          """
          SELECT count(*) FROM (SELECT exposure_scope FROM S.delegation_attempts
          GROUP BY exposure_scope HAVING count(DISTINCT registration)>1)
          """);
      measure(
          "journalConflicts",
          """
          SELECT count(*) FROM S.delegation_operations o JOIN S.delegation_attempts a ON o.attempt_id=a.id
          LEFT JOIN S.delegation_cli_processes x ON x.operation=o.id
          LEFT JOIN S.delegation_claude_processes y ON y.operation=o.id
          LEFT JOIN S.delegation_copilot_sessions c ON c.operation=o.id
          LEFT JOIN S.delegation_app_sessions p ON p.operation=o.id
          WHERE (x.operation IS NOT NULL AND a.plan_ref NOT LIKE 'cli-v1:%')
             OR (y.operation IS NOT NULL AND a.plan_ref NOT LIKE 'claude-v1:%')
             OR (c.operation IS NOT NULL AND a.plan_ref NOT LIKE 'copilot-v1:%')
             OR (p.operation IS NOT NULL AND a.plan_ref NOT LIKE 'app-v1:%')
          """);
      measure(
          "operationUsageMissing",
          "SELECT count(*) FROM S.delegation_operations WHERE observed_tokens IS NULL");
      measure("operationSubtotal", "SELECT sum(observed_tokens) FROM S.delegation_operations");
      measure("operations", "SELECT count(*) FROM S.delegation_operations");
      measure(
          "operationGaps",
          "SELECT count(*) FROM S.delegation_operations o LEFT JOIN S.delegation_attempts a ON o.attempt_id=a.id WHERE a.id IS NULL OR o.epoch>a.epoch");
      measure(
          "unknownUsage",
          """
          SELECT count(*) FROM S.delegation_operations o LEFT JOIN S.delegation_attempts a ON a.id=o.attempt_id
          WHERE o.observed_tokens IS NULL OR a.plan_ref LIKE 'copilot-v1:%'
          OR a.plan_ref LIKE 'cli-v1:%' OR a.plan_ref LIKE 'claude-v1:%' OR a.plan_ref LIKE 'app-v1:source:%'
          """);
      measure(
          "observedSubtotal",
          """
          SELECT sum(CASE
            WHEN a.plan_ref LIKE 'cli-v1:%' THEN x.subtotal
            WHEN a.plan_ref LIKE 'claude-v1:%' THEN y.subtotal
            WHEN a.plan_ref LIKE 'copilot-v1:%' THEN c.observed_tokens
            WHEN a.plan_ref LIKE 'app-v1:%' THEN p.observed_tokens
            ELSE o.observed_tokens END)
          FROM S.delegation_operations o JOIN S.delegation_attempts a ON a.id=o.attempt_id
          LEFT JOIN S.delegation_cli_processes x ON x.operation=o.id
          LEFT JOIN S.delegation_claude_processes y ON y.operation=o.id
          LEFT JOIN S.delegation_copilot_sessions c ON c.operation=o.id
          LEFT JOIN S.delegation_app_sessions p ON p.operation=o.id
          """);
      measure(
          "unconfirmedExternal",
          """
          SELECT count(*) FROM S.delegation_operations o LEFT JOIN S.delegation_copilot_sessions c ON c.operation=o.id
           WHERE o.state='POSSIBLE' OR (CASE WHEN json_valid(c.usage_samples) THEN json_type(c.usage_samples,'$.afterClose') END) IS NOT NULL
          """);
      measure("possible", "SELECT count(*) FROM S.delegation_operations WHERE state='POSSIBLE'");
      measure("terminal", "SELECT count(*) FROM S.delegation_operations WHERE state='TERMINAL'");
      measure(
          "unvalidatedResults",
          "SELECT count(*) FROM S.delegation_operations WHERE result_ref IS NOT NULL AND validated_ref IS NULL");
      measure(
          "validated",
          "SELECT count(*) FROM S.delegation_operations WHERE validated_ref IS NOT NULL");
      measure("snapshots", "SELECT count(*) FROM S.delegation_snapshots");
      measure(
          "missingSnapshots",
          """
          SELECT count(*) FROM S.delegation_attempts a LEFT JOIN S.delegation_protected_attempts p ON p.attempt_id=a.id
           LEFT JOIN S.delegation_snapshots b ON b.id=p.snapshot_id AND b.project=a.project AND b.session=a.session AND b.principal=a.principal
           WHERE b.id IS NULL OR b.id<>a.snapshot_ref OR b.digest<>a.snapshot_digest OR length(b.body)<>b.size
          """);
      measure("rejectedSteps", "SELECT count(*) FROM S.delegation_review_steps WHERE rejected=1");
      measure("hostCalls", "SELECT count(*) FROM S.delegation_host_calls");
      measure("hostEvents", "SELECT count(*) FROM S.delegation_host_events");
      measure("parentRoots", "SELECT count(*) FROM S.delegation_parent_roots");
      measure("parentStops", "SELECT count(*) FROM S.delegation_parent_stops");
      measure(
          "ownerGaps",
          "SELECT count(*) FROM S.delegation_parent_roots WHERE trim(owner)='' OR trim(principal)='' OR trim(session)='' OR trim(project)='' OR trim(boot)=''");
      measure("admissions", "SELECT count(*) FROM S.delegation_parent_admissions");
      measure("adopted", "SELECT count(*) FROM S.delegation_parent_admissions WHERE adopted=1");
      measure(
          "unadoptedResponses",
          "SELECT count(*) FROM S.delegation_parent_admissions WHERE response IS NOT NULL AND adopted=0");
      measure(
          "localReservations",
          "SELECT coalesce(sum(local_reserved),0) FROM S.delegation_parent_admissions");
      measure(
          "localCalls", "SELECT coalesce(sum(local_calls),0) FROM S.delegation_parent_admissions");
      measure(
          "localUnknown",
          "SELECT count(*) FROM S.delegation_parent_admissions WHERE local_unknown<>0");
      measure("dotRequests", "SELECT count(*) FROM S.dot_requests");
      measure("submissions", "SELECT count(*) FROM S.dot_receipts");
      measure("dotMembers", "SELECT count(*) FROM S.dot_members");
      measure("resumeIntents", "SELECT count(*) FROM S.dot_resume_intents");
      measure(
          "dotMissing",
          "SELECT count(*) FROM S.dot_requests d LEFT JOIN S.dot_receipts r ON r.request=d.id WHERE r.request IS NULL");
      measure(
          "reservations",
          "SELECT count(*) FROM S.delegation_attempts a JOIN S.delegation_shell_activations s ON a.id=s.attempt WHERE s.reserved=2 OR (s.reserved=1 AND a.state IN ('PREPARED','READY','ACTIVE'))");
    }

    void history() throws SQLException {
      measure(
          "findings",
          """
          SELECT count(*) FROM C.review_events r,json_each(r.event,'$.result.findings')
          WHERE r.seq=(SELECT max(seq) FROM C.review_events n WHERE n.id=r.id AND n.rev=r.rev)
          """);
      measure("runs", "SELECT count(*) FROM C.rei_run_registry");
      measure("checkpoints", "SELECT count(*) FROM C.checkpoint_heads");
      measure("goals", "SELECT count(*) FROM C.agent_goals");
      measure("goalCalls", "SELECT coalesce(sum(used),0) FROM C.agent_goals");
      measure("schedules", "SELECT count(*) FROM C.agent_schedules");
      measure("firings", "SELECT count(*) FROM C.agent_schedule_firings");
      measure("approvals", "SELECT count(*) FROM C.tool_approvals");
      measure("pendingApprovals", "SELECT count(*) FROM C.tool_approvals WHERE status='PENDING'");
      measure(
          "unusedApprovals",
          "SELECT count(*) FROM C.tool_approvals WHERE status IN ('APPROVED','DELEGATION_PREPARED')");
      measure("continuations", "SELECT count(*) FROM C.approval_continuations");
      measure(
          "checkpointRootGaps",
          """
          SELECT count(*) FROM C.checkpoint_parent_origins c LEFT JOIN S.delegation_parent_roots r ON r.root=c.root AND r.parent=c.parent
           AND r.project=c.project AND r.session=c.session AND r.principal=c.principal AND r.authority=c.authority WHERE r.root IS NULL
          """);
      measure(
          "firingGaps",
          """
          SELECT count(*) FROM C.agent_schedule_firings f LEFT JOIN S.delegation_parent_admissions a ON f.admission=a.receipt AND f.root=a.root AND f.child=a.child
           WHERE f.admission IS NOT NULL AND a.receipt IS NULL
          """);
      measure("childCheckpoints", "SELECT count(*) FROM M.subagent_checkpoints");
      measure(
          "graphs",
          "SELECT count(DISTINCT json_extract(snapshot,'$.graphId')) FROM M.subagent_checkpoints");
      measure("legacyReviews", "SELECT count(*) FROM C.external_reviews");
      measure("legacyImplementations", "SELECT count(*) FROM C.implementation_requests");
      measure(
          "legacyClaims",
          "SELECT count(*) FROM C.implementation_requests WHERE claim_owner IS NOT NULL");
      measure("reviewRevisions", "SELECT count(*) FROM C.review_jobs");
      measure(
          "pendingReviews",
          "SELECT count(*) FROM C.review_events e WHERE e.state='REVIEWABLE' AND NOT EXISTS(SELECT 1 FROM C.review_events n WHERE n.id=e.id AND n.rev=e.rev AND n.seq>e.seq)");
      measure("reviewReceipts", "SELECT count(*) FROM C.review_events WHERE state='ACCEPTED'");
      measure(
          "reviewGaps",
          "SELECT count(*) FROM C.review_jobs j LEFT JOIN C.review_events e USING(id,rev) WHERE e.seq IS NULL");
      measure("changes", "SELECT count(*) FROM C.text_change_sets");
      measure("pendingChanges", "SELECT count(*) FROM C.text_change_sets WHERE status='PROPOSED'");
      measure("documentChanges", "SELECT count(*) FROM C.text_document_change_sets");
      measure(
          "implementationRevisions",
          "SELECT count(*) FROM (SELECT id,rev FROM C.implementation_events GROUP BY id,rev)");
      measure(
          "implementationOwnersMissing",
          "SELECT count(*) FROM C.implementation_events WHERE trim(project)='' OR trim(session)='' OR trim(principal)=''");
      measure(
          "unmergedRevisions",
          "SELECT count(*) FROM (SELECT id,rev FROM C.implementation_events GROUP BY id,rev HAVING max(state IN ('ALLOCATED','PATCHED','TESTED','EVALUATED','ACCEPTED','COMMIT_CLAIMED','COMMITTED','MERGE_CLAIMED'))=1 AND max(state='MERGED')=0)");
      measure(
          "gitClaims",
          "SELECT count(*) FROM C.implementation_events WHERE state IN ('COMMIT_CLAIMED','MERGE_CLAIMED')");
      measure(
          "openGitClaims",
          """
          SELECT count(*) FROM C.implementation_events e WHERE e.state IN ('COMMIT_CLAIMED','MERGE_CLAIMED')
           AND NOT EXISTS(SELECT 1 FROM C.implementation_events n WHERE n.id=e.id AND n.rev=e.rev AND n.seq>e.seq
           AND n.state=CASE e.state WHEN 'COMMIT_CLAIMED' THEN 'COMMITTED' ELSE 'MERGED' END)
          """);
      measure("published", "SELECT count(*) FROM C.implementation_events WHERE state='MERGED'");
      measure("rejected", "SELECT count(*) FROM C.implementation_events WHERE state='REJECTED'");
      measure("accepted", "SELECT count(*) FROM C.implementation_events WHERE state='ACCEPTED'");
    }

    boolean idleStorage() {
      for (String key :
          List.of(
              "grantOwnersMissing",
              "legacyAllPlan",
              "legacyAttributed",
              "legacyScopes",
              "managedScopes",
              "grants",
              "billingScopes",
              "attempts",
              "operations",
              "parentRoots",
              "hostCalls",
              "dotRequests",
              "corruptSnapshots",
              "unassigned",
              "ownerGaps",
              "lineageGaps")) {
        if (values.getOrDefault(key, -1L) != 0) return false;
      }
      return true;
    }

    void flag(TreeSet<String> reasons, String reason, String... keys) {
      for (String key : keys) if (values.getOrDefault(key, 0L) > 0) reasons.add(reason);
    }

    void snapshots() throws SQLException {
      long corrupt = 0;
      try (var query = db.createStatement();
          var rows = query.executeQuery("SELECT digest,body FROM S.delegation_snapshots")) {
        while (rows.next()) {
          byte[] body = rows.getBytes(2);
          if (body == null
              || body.length == 0
              || body.length > 262144
              || !OfflineCopy.hash(body).equals(rows.getString(1))) corrupt++;
        }
      } catch (SQLException unavailable) {
        if (unavailable.getErrorCode() != 1) throw unavailable;
        missing.add("corruptSnapshots");
        return;
      }
      values.put("corruptSnapshots", corrupt);
    }

    void compareWitnesses(java.util.Set<String> issues) throws SQLException {
      if (issues == null) {
        missing.add("W");
        return;
      }
      long matched = 0;
      long unmatched = 0;
      var remaining = new java.util.HashSet<>(issues);
      try (var sql = db.createStatement();
          var rows =
              sql.executeQuery(
                  """
                  SELECT a.exposure_scope,o.id FROM S.delegation_operations o
                  JOIN S.delegation_attempts a ON o.attempt_id=a.id
                  """)) {
        while (rows.next()) {
          if (remaining.remove(rows.getString(1) + "/" + rows.getString(2))) matched++;
          else unmatched++;
        }
      } catch (SQLException unavailable) {
        if (unavailable.getErrorCode() != 1) throw unavailable;
        missing.add("witnessLinks");
        return;
      }
      values.put("matchedIssues", matched);
      values.put("missingIssues", unmatched);
      values.put("orphanIssues", (long) remaining.size());
    }

    // Each statement is an internal literal. Unavailable historical columns never constitute zero.
    void measure(String key, String query) throws SQLException {
      try (var sql = db.createStatement();
          var row = sql.executeQuery(query)) {
        if (row.next()) {
          long value = row.getLong(1);
          if (!row.wasNull() && value >= 0 && !row.next()) {
            values.put(key, value);
            return;
          }
        }
      } catch (SQLException error) {
        if (error.getErrorCode() != 1) throw error;
      }
      missing.add(key);
    }
  }
}
