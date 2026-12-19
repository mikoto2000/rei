package dev.mikoto2000.rei.implementation;

import static dev.mikoto2000.rei.implementation.Evidence.Failure;
import static dev.mikoto2000.rei.implementation.Evidence.allowed;
import static dev.mikoto2000.rei.implementation.Evidence.check;
import static dev.mikoto2000.rei.implementation.Evidence.hash;
import static dev.mikoto2000.rei.implementation.Evidence.json;
import static dev.mikoto2000.rei.implementation.Evidence.parse;
import static dev.mikoto2000.rei.implementation.Evidence.same;

import dev.mikoto2000.rei.externalagent.ImplementationRequestRepository;
import dev.mikoto2000.rei.storage.ParentBoot;
import dev.mikoto2000.rei.storage.ProtectedDelegationSnapshots;
import dev.mikoto2000.rei.storage.SqliteDelegationLedger;
import dev.mikoto2000.rei.storage.StorageDatabase;
import dev.mikoto2000.rei.tooldelivery.ReadingRun;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** C metadata, protected S payloads, independent, one-way receipt before C commit. */
final class ImplementationHistory {
  record Turn(String parent, String slot, String authority, String root) {
    static String slot(String id, int rev, String purpose) {
      return hash("implementation-slot/v1", id, rev, purpose);
    }

    static Turn issue(ReadingRun owner, String id, int rev, String purpose, String decision) {
      String parent = java.util.UUID.randomUUID().toString();
      String slot = slot(id, rev, purpose);
      return new Turn(
          parent,
          slot,
          "implementation/v1/" + hash(slot, parent, decision),
          hash("parent/v1", owner.projectId(), owner.conversationId(), slot, parent));
    }
  }

  private record Row(
      String id,
      int seq,
      int rev,
      String project,
      String session,
      String principal,
      String state,
      Turn turn,
      String evidence,
      String previous,
      long created) {}

  record Event(int seq, int rev, String state, String body, String image, Turn turn) {
    // Same single-value framing as Evidence.hash. Do not reserialize a newer DTO over old evidence.
    String valueDigest() {
      return Evidence.sha("[" + body + "]");
    }

    <T> T as(Class<T> type) {
      return parse(body, type);
    }

    @Override
    public String toString() {
      return state;
    }
  }

  record History(String id, List<Event> events) {
    Event last() {
      return events.getLast();
    }

    int rev() {
      return events.isEmpty() ? 0 : last().rev();
    }

    int seq() {
      return events.size();
    }

    History through(int revision) {
      same(revision > 0 && revision <= rev());
      return new History(id, events.stream().takeWhile(e -> e.rev() <= revision).toList());
    }

    String previous() {
      return seq() == 0 ? id : last().image();
    }

    boolean has(String state) {
      return events.stream().anyMatch(a -> a.rev() == rev() && a.state().equals(state));
    }

    Event event(String state) {
      return events.stream()
          .filter(a -> a.rev() == rev() && a.state().equals(state))
          .findFirst()
          .orElseThrow(() -> new Failure(6));
    }

    void expect(String state) {
      same(!events.isEmpty() && last().state().equals(state));
    }
  }

  private final JdbcClient db;
  private final TransactionTemplate transaction;
  private final ProtectedDelegationSnapshots payloads;
  final ParentBoot boot;
  final Clock clock;

  ImplementationHistory(
      ImplementationRequestRepository repository,
      StorageDatabase storage,
      ParentBoot boot,
      Clock clock) {
    this.boot = boot;
    this.clock = clock;
    same(boot.manages(storage));
    var data = repository.implementationEvents(boot::uses);
    db = JdbcClient.create(data);
    transaction = new TransactionTemplate(new DataSourceTransactionManager(data));
    payloads = new ProtectedDelegationSnapshots(storage);
  }

  private static SqliteDelegationLedger.Scope scope(ReadingRun run) {
    // Separate retention namespace, outside the temporary local-shell preparation collector.
    return new SqliteDelegationLedger.Scope(
        run.projectId(), run.conversationId(), "implementation/local-shell");
  }

  private List<Row> rows(String id) {
    check(id != null && id.matches("[0-9a-f]{64}"), 2);
    return db.sql("SELECT * FROM implementation_events WHERE id=? ORDER BY seq LIMIT 513")
        .param(id)
        .query((r, n) -> {
          var t =
              new Turn(
                  r.getString("parent"),
                  r.getString("slot"),
                  r.getString("authority"),
                  r.getString("root"));
          return new Row(
              id,
              r.getInt("seq"),
              r.getInt("rev"),
              r.getString("project"),
              r.getString("session"),
              r.getString("principal"),
              r.getString("state"),
              t,
              r.getString("evidence"),
              r.getString("previous"),
              r.getLong("created"));
        })
        .list();
  }

  // Stop authenticates the generation, not the proposal, protected bodies or adoption receipts.
  record StopTarget(boolean recorded, List<String> slots) {}

  StopTarget stopOwner(ReadingRun owner, String id, int rev) {
    var events = rows(id);
    same(!events.isEmpty() && events.size() <= 512 && events.getLast().rev() == rev);
    for (var row : events.reversed()) {
      if (row.rev() != rev) break;
      allowed(
          owner.projectId().equals(row.project())
              && owner.conversationId().equals(row.session())
              && row.principal().equals("local-shell"));
      try {
        boot.implementationWitness(id, row.seq(), hash(row), false);
        return new StopTarget(
            events.stream().anyMatch(e -> e.rev() == rev && e.state().equals("STOPPED")),
            events.stream()
                .filter(e -> e.rev() == rev && e.turn().slot() != null)
                .map(e -> e.turn().slot())
                .toList());
      } catch (IllegalStateException missing) {
        // An earlier independently witnessed event of this same revision also proves ownership.
      }
    }
    throw new dev.mikoto2000.rei.toolcontract.DelegationProblem(
        dev.mikoto2000.rei.toolcontract.DelegationProblem.Code.OWNERSHIP_UNAVAILABLE);
  }

  History load(ReadingRun owner, String id) {
    var rows = rows(id);
    same(rows.size() <= 512);
    var events = new ArrayList<Event>();
    String previous = id;
    for (var row : rows) {
      allowed(
          owner.projectId().equals(row.project())
              && owner.conversationId().equals(row.session())
              && row.principal().equals("local-shell"));
      same(row.seq() == events.size() + 1 && previous.equals(row.previous()));
      previous = hash(row);
      boot.implementationWitness(id, row.seq(), previous, false);
      var ref = ProtectedDelegationSnapshots.Ref.parse(row.evidence());
      String body = new String(payloads.read(scope(owner), ref), StandardCharsets.UTF_8);
      events.add(new Event(row.seq(), row.rev(), row.state(), body, previous, row.turn()));
    }
    boot.implementationWitness(id, rows.size() + 1, null, false);
    return new History(id, List.copyOf(events));
  }

  void live(String id, int seq) {
    same(
        db.sql("SELECT max(seq) FROM implementation_events WHERE id=?")
                .param(id)
                .query(Integer.class)
                .single()
            == seq);
  }

  History append(ReadingRun run, History h, String state, Object value) {
    return append(run, h, state, value, null);
  }

  History append(ReadingRun run, History h, String state, Object value, Turn turn) {
    same(!TransactionSynchronizationManager.isActualTransactionActive() && h.seq() < 512);
    Turn t = turn == null ? new Turn(null, null, null, null) : turn;
    String body = json(value);
    var ref = payloads.save(scope(run), body.getBytes(StandardCharsets.UTF_8));
    var row =
        new Row(
            h.id(),
            h.seq() + 1,
            h.rev() + ("REQUESTED".equals(state) ? 1 : 0),
            run.projectId(),
            run.conversationId(),
            "local-shell",
            state,
            t,
            ref.encoded(),
            h.previous(),
            clock.millis());
    String image = hash(row);
    transaction.executeWithoutResult(status -> {
      same(
          db.sql(
                      """
                      INSERT INTO implementation_events(id,seq,rev,project,session,principal,state,slot,parent,authority,root,evidence,previous,created)
                      SELECT ?,?,?,?,?,?,?,?,?,?,?,?,?,? WHERE (SELECT coalesce(max(seq),0) FROM implementation_events WHERE id=?)=?
                      """)
                  .params(
                      row.id(),
                      row.seq(),
                      row.rev(),
                      row.project(),
                      row.session(),
                      row.principal(),
                      row.state(),
                      t.slot(),
                      t.parent(),
                      t.authority(),
                      t.root(),
                      row.evidence(),
                      row.previous(),
                      row.created(),
                      row.id(),
                      h.seq())
                  .update()
              == 1);
      boot.implementationWitness(row.id(), row.seq(), image, true);
    });
    var events = new ArrayList<>(h.events());
    events.add(new Event(row.seq(), row.rev(), state, body, image, t));
    return new History(row.id(), List.copyOf(events));
  }
}
