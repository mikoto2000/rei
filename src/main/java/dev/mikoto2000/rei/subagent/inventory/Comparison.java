package dev.mikoto2000.rei.subagent.inventory;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.Map;
import java.util.TreeMap;

/** Contract-level rehearsal only. A route never inherits the eligibility of a stored artifact. */
record Comparison(
    String original,
    String managed,
    String equivalence,
    String rehearsal,
    String evidence,
    String migration) {
  private Comparison(
      String original, String managed, String equivalence, String rehearsal, String evidence) {
    this(original, managed, equivalence, rehearsal, evidence, "HOLD");
  }

  static Map<String, Comparison> routes(boolean bound, boolean candidate) {
    var routes = new TreeMap<String, Comparison>();
    routes.put(
        "changeBinding",
        new Comparison(
            "ExternalAgent/propose",
            "fixed-review/reviewProposal",
            bound ? "EQUIVALENT" : "UNVERIFIED",
            candidate ? "CANDIDATE" : "HOLD",
            "C_PROPOSAL_DIGEST_ONLY"));
    routes.put(
        "manual",
        new Comparison("/subagent", "Rei Local", "PARTIAL", "HOLD", "CHECKPOINT_AND_TOOL_LIMITS"));
    routes.put(
        "fixedReview", new Comparison("/agent", "Plan HTTP", "PARTIAL", "HOLD", "FIXED_ONLY"));
    routes.put(
        "parent",
        new Comparison(
            "Goal/DAG/Scheduler/Dot",
            "Rei Local/Plan HTTP",
            "PARTIAL",
            "HOLD",
            "FIXED_PARENT_SUBSET"));
    routes.put(
        "directImplementation",
        new Comparison(
            "Codex CLI/Claude Code",
            "isolated Host",
            "NOT_EQUIVALENT",
            "UNREPLACED",
            "SYNTHETIC_ONE_REPLACEMENT"));
    routes.put(
        "git",
        new Comparison(
            "existing commit/merge",
            "managed Git",
            "NOT_EQUIVALENT",
            "UNREPLACED",
            "EXISTING_CLAIMS_AND_REFS"));
    routes.put(
        "continuation",
        new Comparison(
            "resume/subscription",
            "fixed turn",
            "NOT_EQUIVALENT",
            "UNREPLACED",
            "NO_SESSION_TRANSFER"));
    routes.put(
        "liveRuntime",
        new Comparison(
            "registered owner",
            "Codex App Server/Codex CLI/Claude Code/Copilot SDK",
            "UNVERIFIED",
            "HOLD",
            "RUNTIME_AUTH_GENERATION_PAYER_AND_ISOLATION"));
    routes.put(
        "chat",
        new Comparison("chat /resume", "unchanged", "NOT_APPLICABLE", "HOLD", "OUTSIDE_CUTOVER"));
    return routes;
  }

  // Mirror the persisted TextChangeSetService.propose commitment. Never resolve the stored path.
  static long verify(Connection db) throws SQLException {
    var ids = new HashSet<String>();
    var roots = new java.util.HashMap<String, String>();
    long matched = 0;
    try (var sql = db.createStatement();
        var r =
            sql.executeQuery(
                """
                SELECT id,project_id,root,path,baseline,proposed,baseline_hash,proposed_hash,proposal_hash,status
                FROM C.text_change_sets LIMIT 4097
                """)) {
      while (r.next()) {
        if (ids.size() >= 4096 || !valid(r) || !ids.add(r.getString(1))) return -1;
        String root = r.getString(3);
        String retained = roots.putIfAbsent(r.getString(2), root);
        if (retained != null && !retained.equals(root)) return -1;
        matched++;
      }
    }
    return matched;
  }

  private static boolean valid(ResultSet r) throws SQLException {
    for (int i = 1; i <= 10; i++) {
      String value = r.getString(i);
      if (value == null
          || value.length() > 65536
          || (i <= 4 && (value.isBlank() || value.indexOf(0) >= 0))) return false;
    }
    String project = r.getString(2);
    if (!r.getString(1).matches("[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}")
        || !project.matches("[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}")
        || !"PROPOSED".equals(r.getString(10))) return false;
    String base = digest(r.getString(5));
    String proposed = digest(r.getString(6));
    String binding = String.join("\0", project, r.getString(3), r.getString(4), base, proposed);
    return base.equals(r.getString(7))
        && proposed.equals(r.getString(8))
        && digest(binding).equals(r.getString(9));
  }

  private static String digest(String value) {
    return OfflineCopy.hash(value.getBytes(StandardCharsets.UTF_8));
  }
}
