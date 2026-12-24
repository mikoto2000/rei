package dev.mikoto2000.rei.storage;

import static dev.mikoto2000.rei.storage.ParentActivation.digest;
import static dev.mikoto2000.rei.storage.ParentBoot.require;
import static dev.mikoto2000.rei.storage.SqliteDelegationLedger.statement;
import static dev.mikoto2000.rei.storage.SqliteDelegationLedger.update;

import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * A second sequence within the existing host receipt. Positive ordinals prove protocol transitions.
 * Negative ordinals prove the mutable ledger image, including partial effects. Only a named ledger
 * transition may extend a verified prefix, never a read or recovery.
 */
final class HostState {
  private HostState() {}

  private record Tail(String root, int count, String proof, String image) {}

  private static boolean copilot(Connection c, String id) throws SQLException {
    return GrantBook.count(
            c,
            "SELECT count(*) FROM delegation_attempts WHERE id=? AND plan_ref LIKE 'copilot-v1:source:%'",
            id)
        == 1;
  }

  private static String projection(Connection c, String id) throws SQLException {
    var fields = new ArrayList<String>();
    try (var header =
            statement(
                c,
                "SELECT a.*,s.*,p.*,x.*,r.root,r.parent,r.owner,r.authority,r.boot,h.binding,h.payer,d.decision,d.kind,d.target,v.installation,v.registration,v.billing_route FROM delegation_attempts a JOIN delegation_decisions d ON d.decision=a.approval AND d.target=a.id AND d.kind='ATTEMPT' JOIN delegation_verified_plan_routes v ON v.scope=a.exposure_scope JOIN delegation_shell_activations s ON s.attempt=a.id JOIN delegation_preparations p ON p.attempt_id=a.id JOIN delegation_protected_attempts x ON x.attempt_id=a.id JOIN delegation_host_calls h ON h.attempt=a.id JOIN delegation_parent_roots r ON r.root=h.root WHERE a.id=?",
                id);
        var ops =
            copilot(c, id)
                ? statement(
                    c,
                    "SELECT o.*,t.* FROM delegation_operations o LEFT JOIN delegation_copilot_sessions t ON t.operation=o.id WHERE o.attempt_id=? ORDER BY o.ordinal",
                    id)
                : statement(
                    c,
                    "SELECT o.*,t.* FROM delegation_operations o LEFT JOIN delegation_app_sessions t ON t.operation=o.id WHERE o.attempt_id=? ORDER BY o.ordinal",
                    id)) {
      for (var q : List.of(header, ops)) {
        try (var rows = q.executeQuery()) {
          int columns = rows.getMetaData().getColumnCount();
          while (rows.next()) {
            fields.add("row");
            for (int j = 1; j <= columns; j++) fields.add(rows.getString(j));
          }
        }
        require(!fields.isEmpty());
      }
    }
    return digest(fields);
  }

  static void start(ParentBoot boot, Connection c, String id, String root) throws SQLException {
    append(boot, c, id, new Tail(root, 0, "", ""), projection(c, id));
  }

  private static void append(ParentBoot boot, Connection c, String id, Tail old, String image)
      throws SQLException {
    commit(boot, c, id, old, detail(c, id, image));
  }

  private static void commit(ParentBoot boot, Connection c, String id, Tail old, String detail)
      throws SQLException {
    int n = old.count() + 1;
    String proof =
        digest(List.of("host-state/v1", owner(c, id), id, old.root(), n, old.proof(), detail));
    boot.recordSourceState(old.root(), n, proof + "." + detail);
    require(
        update(
                c,
                "INSERT INTO delegation_host_events VALUES(?,?,?,?,?)",
                id,
                "STATE_" + n,
                detail,
                proof,
                -n)
            == 1);
  }

  private static String detail(Connection c, String id, String image) throws SQLException {
    String value =
        copilot(c, id)
            ? GrantBook.text(
                c,
                "SELECT s.observed_tokens FROM delegation_copilot_sessions s JOIN delegation_operations o ON s.operation=o.id WHERE o.attempt_id=?",
                id)
            : GrantBook.text(
                c,
                "SELECT s.observed_tokens FROM delegation_app_sessions s JOIN delegation_operations o ON s.operation=o.id WHERE o.attempt_id=?",
                id);
    return image
        + "."
        + (value == null ? "unknown" : value)
        + "."
        + GrantBook.count(c, "SELECT count(*) FROM delegation_operations WHERE attempt_id=?", id);
  }

  private static String owner(Connection c, String id) throws SQLException {
    try (var q =
            statement(
                c, "SELECT project,session,principal FROM delegation_attempts WHERE id=?", id);
        var r = q.executeQuery()) {
      require(r.next());
      return digest(List.of(r.getString(1), r.getString(2), r.getString(3)));
    }
  }

  // Diagnostic lower bounds survive a database rollback. No result, terminal flag or
  // permission can be recovered from this one side, including a file ahead of COMMIT.
  static void preserve(
      ParentBoot boot, Connection c, String id, String root, java.util.Map<String, String> state)
      throws SQLException, IOException {
    String scope = owner(c, id);
    String previous = "";
    int operations = 0;
    long tokens = -1;
    for (int n = 1; ; n++) {
      String line = boot.sourceState(root, n);
      if (line == null) {
        if (n > 1) state.put("preservedClaims", Integer.toString(operations));
        if (n - 1
            < GrantBook.count(
                c, "SELECT count(*) FROM delegation_host_events WHERE attempt=? AND seq<0", id))
          state.remove("preservedClaims");
        break;
      }
      String[] parts = line.split("[.]", -1);
      require(
          parts.length == 4
              && (parts[1].equals("observed") || parts[1].matches("[a-f0-9]{64}"))
              && parts[3].matches("[012]"));
      previous = digest(List.of("host-state/v1", scope, id, root, n, previous, line.substring(65)));
      require(previous.equals(parts[0]));
      operations = Math.max(operations, Integer.parseInt(parts[3]));
      if (!parts[2].equals("unknown")) tokens = Math.max(tokens, Long.parseLong(parts[2]));
      if (tokens >= 0) state.put("preservedTokens", Long.toString(tokens));
    }
  }

  private static Tail history(
      ParentBoot boot, Connection c, String id, String root, Set<String> expected)
      throws SQLException {
    require(java.util.Objects.requireNonNull(root).matches("[a-f0-9]{64}"));
    String scope = owner(c, id);
    int n = 0;
    String previous = "", detail = "";
    try (var q =
            statement(
                c,
                "SELECT stage,detail,proof,seq FROM delegation_host_events WHERE attempt=? AND seq<=0 ORDER BY seq DESC",
                id);
        var r = q.executeQuery()) {
      while (r.next()) {
        n++;
        require(r.getInt(4) == -n && r.getString(1).equals("STATE_" + n));
        detail = r.getString(2);
        previous = digest(List.of("host-state/v1", scope, id, root, n, previous, detail));
        require(previous.equals(r.getString(3)));
        String name = "source-" + root + ".-" + n;
        boot.checkFile(name, previous + "." + detail);
        if (expected != null) expected.add(name);
      }
    }
    require(n > 0);
    boot.requireStateEnd(root, n + 1);
    return new Tail(root, n, previous, detail);
  }

  private static Tail matched(
      ParentBoot boot, Connection c, String id, String root, Set<String> expected)
      throws SQLException {
    var tail = history(boot, c, id, root, expected);
    require(tail.image().equals(detail(c, id, projection(c, id))));
    return tail;
  }

  static void verify(ParentBoot boot, Connection c, String id, String root, Set<String> expected)
      throws SQLException {
    matched(boot, c, id, root, expected);
  }

  /** The original connection may still be interrupted and report usage after a fence. */
  record Observation(Long tokens) {}

  static <T> StorageDatabase.Work<T> transition(
      StorageDatabase db,
      String id,
      ParentBoot recovering,
      boolean stopping,
      boolean channel,
      Observation notice,
      StorageDatabase.Work<T> change) {
    return c -> {
      var boot = recovering == null ? db.parentBoot().get() : recovering;
      String root = GrantBook.text(c, "SELECT root FROM delegation_host_calls WHERE attempt=?", id);
      if (root == null) {
        if (!stopping) {
          require(!channel);
          if (GrantBook.count(
                  c, "SELECT count(*) FROM delegation_operations WHERE attempt_id=?", id)
              > 0) require(!HostReceipts.source(c, id));
        }
        return change.run(c);
      }
      Tail tail;
      try {
        require(boot != null);
        tail = matched(boot, c, id, root, null);
      } catch (IllegalStateException invalid) {
        // Safety stops must remain available, but must not authenticate a damaged projection.
        if (stopping) return change.run(c);
        if (!channel || notice == null || boot == null) throw invalid;
        // Require the entire original history. Only the current projection may be
        // inconsistent. Never turn the damaged DB image into a trusted checkpoint.
        var prefix = history(boot, c, id, root, null);
        T observed = change.run(c);
        if (notice.tokens() != null) {
          var parts = prefix.image().split("[.]");
          if ("unknown".equals(parts[1]) || notice.tokens() > Long.parseLong(parts[1]))
            commit(boot, c, id, prefix, "observed." + notice.tokens() + "." + parts[2]);
        }
        return observed;
      }
      T result = change.run(c);
      String after = projection(c, id);
      if (!tail.image().startsWith(after + ".")) append(boot, c, id, tail, after);
      return result;
    };
  }
}
