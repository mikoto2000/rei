package dev.mikoto2000.rei.storage;

import static dev.mikoto2000.rei.storage.ParentActivation.digest;
import static dev.mikoto2000.rei.storage.ParentBoot.require;
import static dev.mikoto2000.rei.storage.SqliteDelegationLedger.statement;
import static dev.mikoto2000.rei.storage.SqliteDelegationLedger.update;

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

  private static String projection(Connection c, String id) throws SQLException {
    var fields = new ArrayList<String>();
    try (var header =
            statement(
                c,
                "SELECT a.*,s.*,p.*,x.*,r.root,r.parent,r.owner,r.authority,r.boot,h.binding,h.payer FROM delegation_attempts a JOIN delegation_shell_activations s ON s.attempt=a.id JOIN delegation_preparations p ON p.attempt_id=a.id JOIN delegation_protected_attempts x ON x.attempt_id=a.id JOIN delegation_host_calls h ON h.attempt=a.id JOIN delegation_parent_roots r ON r.root=h.root WHERE a.id=?",
                id);
        var ops =
            statement(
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
    int n = old.count() + 1;
    String detail = image + "." + usage(c, id);
    String proof = digest(List.of("host-state/v1", id, old.root(), n, old.proof(), detail));
    boot.recordSourceState(old.root(), n, proof);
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

  private static String usage(Connection c, String id) throws SQLException {
    String value =
        GrantBook.text(
            c,
            "SELECT s.observed_tokens FROM delegation_app_sessions s JOIN delegation_operations o ON s.operation=o.id WHERE o.attempt_id=?",
            id);
    return value == null ? "unknown" : value;
  }

  static String verifiedSubtotal(ParentBoot boot, Connection c, String id, String root)
      throws SQLException {
    return history(boot, c, id, root, null).image().split("[.]")[1];
  }

  private static Tail history(
      ParentBoot boot, Connection c, String id, String root, Set<String> expected)
      throws SQLException {
    require(java.util.Objects.requireNonNull(root).matches("[a-f0-9]{64}"));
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
        previous = digest(List.of("host-state/v1", id, root, n, previous, detail));
        require(previous.equals(r.getString(3)));
        String name = "source-" + root + ".-" + n;
        boot.checkFile(name, previous);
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
    require(tail.image().equals(projection(c, id) + "." + usage(c, id)));
    return tail;
  }

  static void verify(ParentBoot boot, Connection c, String id, String root, Set<String> expected)
      throws SQLException {
    matched(boot, c, id, root, expected);
  }

  static <T> StorageDatabase.Work<T> transition(
      StorageDatabase db,
      String id,
      ParentBoot recovering,
      boolean stopping,
      StorageDatabase.Work<T> change) {
    return c -> {
      var boot = recovering == null ? db.parentBoot().get() : recovering;
      String root = GrantBook.text(c, "SELECT root FROM delegation_host_calls WHERE attempt=?", id);
      if (root == null) return change.run(c);
      Tail tail;
      try {
        require(boot != null);
        tail = matched(boot, c, id, root, null);
      } catch (IllegalStateException invalid) {
        // Safety stops must remain available, but must not authenticate a damaged projection.
        if (stopping) return change.run(c);
        throw invalid;
      }
      T result = change.run(c);
      String after = projection(c, id);
      if (!tail.image().startsWith(after + ".")) append(boot, c, id, tail, after);
      return result;
    };
  }
}
