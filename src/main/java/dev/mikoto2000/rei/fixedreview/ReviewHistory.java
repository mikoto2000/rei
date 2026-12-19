package dev.mikoto2000.rei.fixedreview;

import static dev.mikoto2000.rei.fixedreview.Review.Source;
import static dev.mikoto2000.rei.fixedreview.Review.Spec;
import static dev.mikoto2000.rei.fixedreview.Review.allowed;
import static dev.mikoto2000.rei.fixedreview.Review.current;
import static dev.mikoto2000.rei.fixedreview.Review.hash;
import static dev.mikoto2000.rei.fixedreview.Review.json;
import static dev.mikoto2000.rei.fixedreview.Review.parse;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;
import dev.mikoto2000.rei.delegationplan.PlanShellExecution.ReviewTicket;
import dev.mikoto2000.rei.fixedreview.ReviewService.Selection;
import dev.mikoto2000.rei.storage.ParentBoot;
import dev.mikoto2000.rei.storage.ReviewEvidence;
import dev.mikoto2000.rei.toolcontract.ParentOrigin.Key;
import java.sql.SQLException;
import java.util.List;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.sqlite.Function;
import org.sqlite.SQLiteConnection;

/** C, append only. A witness precedes commit. A torn write closes this slot permanently. */
final class ReviewHistory {
  record Link(String id, int revision, String digest, String finding) {}

  record Job(
      String id,
      int rev,
      String parent,
      String delivery,
      Selection owner,
      Spec spec,
      String purpose,
      Link from,
      String previous,
      @JsonInclude(Include.NON_NULL) Integer format) {
    boolean supported() {
      return Integer.valueOf(2).equals(format);
    }

    String slot() {
      return slotFor(id, rev);
    }

    String authority() {
      return "review/v1/" + hash(json(this));
    }

    String root() {
      return hash(json(List.of("parent/v1", owner.project(), owner.session(), slot(), parent)));
    }

    Key key() {
      return new Key(
          root(), owner.project(), owner.session(), owner.principal(), parent, slot(), authority());
    }

    String agent() {
      return purpose.equals("EVALUATE") ? owner.evaluator() : owner.agent();
    }
  }

  record Basis(
      String series,
      int revision,
      String location,
      String quoteHash,
      String lifecycle,
      String match,
      String proposal) {}

  record Index(
      String id,
      String proof,
      String state,
      int discovered,
      @JsonInclude(Include.NON_NULL) Basis basis) {}

  record Confirmation(String finding, String proof, String receipt) {}

  record Version(
      String ref,
      String digest,
      String operation,
      Long tokens,
      List<Index> findings,
      String change,
      String changeHash) {}

  record Entry(
      Job job,
      int seq,
      String state,
      ReviewTicket ticket,
      Version result,
      String receipt,
      String evaluation,
      @JsonInclude(Include.NON_NULL) List<Review.Material> manifest,
      @JsonInclude(Include.NON_NULL) List<Confirmation> confirmations) {
    Entry {
      if (manifest != null) manifest = List.copyOf(manifest);
      if (confirmations != null) confirmations = List.copyOf(confirmations);
    }

    Entry transition(String next) {
      return new Entry(
          job, seq + 1, next, ticket, result, receipt, evaluation, manifest, confirmations);
    }

    String image() {
      return hash(json(this));
    }
  }

  final DataSource source;
  final ParentBoot boot;
  private final JdbcTemplate jdbc;
  final JdbcClient db;
  private final TransactionTemplate tx;
  private static final String LEGACY_WRITER = "rei_fixed_review_v1";
  private static final String WRITER = "rei_fixed_review_v2";

  ReviewHistory(DataSource source, ParentBoot boot) {
    this.source = source;
    this.boot = boot;
    jdbc = new JdbcTemplate(source);
    db = JdbcClient.create(jdbc);
    tx = new TransactionTemplate(new DataSourceTransactionManager(source));
    current(boot.uses(source));
    exclusive(() -> {
      jdbc.execute(
          """
          CREATE TABLE IF NOT EXISTS review_jobs(
             id TEXT NOT NULL,rev INTEGER NOT NULL,owner TEXT NOT NULL,project TEXT NOT NULL,session TEXT NOT NULL,
             principal TEXT NOT NULL,slot TEXT UNIQUE NOT NULL,parent TEXT UNIQUE NOT NULL,authority TEXT UNIQUE NOT NULL,
             root TEXT UNIQUE NOT NULL,job TEXT NOT NULL,PRIMARY KEY(id,rev))
          """);
      jdbc.execute(
          """
          CREATE TABLE IF NOT EXISTS review_events(
             id TEXT NOT NULL,rev INTEGER NOT NULL,seq INTEGER NOT NULL,state TEXT NOT NULL,
             event TEXT NOT NULL,PRIMARY KEY(id,rev,seq), FOREIGN KEY(id,rev) REFERENCES review_jobs(id,rev))
          """);
      jdbc.execute(
          """
          CREATE VIEW IF NOT EXISTS review_requests AS
          SELECT id,project,session,principal,max(rev) AS rev FROM review_jobs GROUP BY id
          """);
      jdbc.execute(
          """
          CREATE VIEW IF NOT EXISTS review_revisions AS
          SELECT j.*,e.seq,e.state,e.event FROM review_jobs j JOIN review_events e USING(id,rev)
          WHERE e.seq=(SELECT max(seq) FROM review_events x WHERE x.id=j.id AND x.rev=j.rev)
          """);
      jdbc.execute(
          """
          CREATE VIEW IF NOT EXISTS review_findings AS SELECT r.id,r.rev,f.value AS finding
          FROM review_revisions r,json_each(r.event,'$.result.findings') f
          """);
      for (String table : List.of("review_jobs", "review_events")) {
        // Retain v1 triggers on upgraded C databases. A v1-only connection cannot append.
        jdbc.execute(
            "CREATE TRIGGER IF NOT EXISTS "
                + table
                + "_INSERT_v2 BEFORE INSERT ON "
                + table
                + " WHEN rei_fixed_review_v2() IS NOT 1 BEGIN SELECT RAISE(ABORT,'review writer'); END");
        for (String op : List.of("INSERT", "UPDATE", "DELETE")) {
          String guard = op.equals("INSERT") ? " WHEN rei_fixed_review_v1() IS NOT 1" : "";
          jdbc.execute(
              "CREATE TRIGGER IF NOT EXISTS "
                  + table
                  + "_"
                  + op
                  + " BEFORE "
                  + op
                  + " ON "
                  + table
                  + guard
                  + " BEGIN SELECT RAISE(ABORT,'review writer'); END");
        }
      }
      return true;
    });
  }

  <T> T exclusive(Supplier<T> work) {
    current(!TransactionSynchronizationManager.isActualTransactionActive());
    return boot.reviewFence(() ->
        tx.execute(status ->
            jdbc.execute(
                (ConnectionCallback<T>)
                    c -> {
                      var nativeConnection = c.unwrap(SQLiteConnection.class);
                      register(nativeConnection, LEGACY_WRITER);
                      try {
                        register(nativeConnection, WRITER);
                        try {
                          return work.get();
                        } finally {
                          Function.destroy(nativeConnection, WRITER);
                        }
                      } finally {
                        Function.destroy(nativeConnection, LEGACY_WRITER);
                      }
                    })));
  }

  private static void register(SQLiteConnection connection, String name) throws SQLException {
    Function.create(
        connection,
        name,
        new Function() {
          @Override
          protected void xFunc() throws SQLException {
            result(1);
          }
        },
        0);
  }

  static String slotFor(String id, int rev) {
    return hash(json(List.of(id, rev)));
  }

  int head(String id) {
    return db.sql("SELECT coalesce(max(rev),0) FROM review_jobs WHERE id=?")
        .param(id)
        .query(Integer.class)
        .single();
  }

  Entry raw(String id, int rev) {
    var event =
        db.sql("SELECT event FROM review_events WHERE id=? AND rev=? ORDER BY seq DESC LIMIT 1")
            .params(id, rev)
            .query(String.class)
            .optional();
    allowed(event.isPresent());
    var entry = parse(event.orElseThrow(), Entry.class);
    current(entry.job().id().equals(id) && entry.job().rev() == rev);
    return entry;
  }

  void verify(Entry entry) {
    Job j = entry.job();
    current(
        db.sql(
                    """
                    SELECT count(*) FROM review_jobs WHERE id=? AND rev=? AND slot=? AND parent=? AND root=?
                    AND authority=? AND project=? AND session=? AND principal=? AND owner=? AND job=?
                    """)
                .params(
                    j.id(),
                    j.rev(),
                    j.slot(),
                    j.parent(),
                    j.root(),
                    j.authority(),
                    j.owner().project(),
                    j.owner().session(),
                    j.owner().principal(),
                    json(j.owner()),
                    json(j))
                .query(Integer.class)
                .single()
            == 1);
    var events =
        db.sql("SELECT seq,state,event FROM review_events WHERE id=? AND rev=? ORDER BY seq")
            .params(j.id(), j.rev())
            .query((rs, n) -> {
              var saved = parse(rs.getString(3), Entry.class);
              current(
                  rs.getInt(1) == n + 1
                      && saved.seq() == n + 1
                      && saved.job().equals(j)
                      && rs.getString(2).equals(saved.state()));
              boot.reviewWitness(j.slot(), n + 1, saved.image(), false);
              return saved;
            })
            .list();
    current(events.size() == entry.seq() && events.getLast().equals(entry));
    boot.reviewWitness(j.slot(), entry.seq() + 1, null, false);
  }

  Entry latest(String id, int rev) {
    current(head(id) == rev && rev > 0);
    boot.reviewWitness(slotFor(id, rev + 1), 1, null, false);
    var entry = raw(id, rev);
    verify(entry);
    current(entry.job().supported());
    return entry;
  }

  Entry start(Job j) {
    current(head(j.id()) + 1 == j.rev());
    current(
        db.sql("SELECT count(*) FROM review_jobs WHERE id=? AND json_extract(job,'$.delivery')=?")
                .params(j.id(), j.delivery())
                .query(Integer.class)
                .single()
            == 0);
    current(
        db.sql(
                    """
                    INSERT INTO review_jobs(id,rev,owner,project,session,principal,slot,parent,authority,root,job)
                    VALUES(?,?,?,?,?,?,?,?,?,?,?)
                    """)
                .params(
                    j.id(),
                    j.rev(),
                    json(j.owner()),
                    j.owner().project(),
                    j.owner().session(),
                    j.owner().principal(),
                    j.slot(),
                    j.parent(),
                    j.authority(),
                    j.root(),
                    json(j))
                .update()
            == 1);
    return save(new Entry(j, 1, "DRAFT", null, null, null, null, null, null));
  }

  Entry save(Entry entry) {
    // A restored C database can lag the independent successor even after a physical stop.
    boot.reviewWitness(slotFor(entry.job().id(), entry.job().rev() + 1), 1, null, false);
    Job j = entry.job();
    current(
        db.sql("INSERT INTO review_events VALUES(?,?,?,?,?)")
                .params(j.id(), j.rev(), entry.seq(), entry.state(), json(entry))
                .update()
            == 1);
    boot.reviewWitness(j.slot(), entry.seq(), entry.image(), true);
    return entry;
  }

  static java.util.Map<String, Object> arguments(Job j, ReviewTicket ticket) {
    return java.util.Map.of(
        "agent",
        j.agent(),
        "task",
        j.authority(),
        "backendId",
        "chatgpt-plan",
        "accountRef",
        ticket.account(),
        "modelId",
        ticket.plan().model(),
        "sourceRefs",
        j.spec().paths(),
        "expectedOutput",
        "fixed-review/v1");
  }

  ReviewEvidence.Result inspect(Entry e) {
    Job j = e.job();
    var input = hash(json(List.of(j.key(), "delegateTask/v1", arguments(j, e.ticket()))));
    String slot = "v1:1:0";
    String expected = hash(json(List.of(j.root(), "review", slot)));
    String batch =
        hash(
            json(
                List.of(
                    new dev.mikoto2000.rei.toolcontract.ParentOrigin.Slot(
                        slot, expected, input, "review"))));
    var result = ReviewEvidence.inspect(boot, j.key(), expected);
    current(
        db.sql(
                    """
                    SELECT count(*) FROM checkpoint_parent_commands c
                    JOIN checkpoint_parent_origins o ON o.root=c.root
                    JOIN checkpoint_parent_steps s ON s.root=c.root AND s.step=c.step
                    WHERE c.root=? AND c.receipt=? AND c.response=? AND c.digest=? AND c.input=? AND c.slot=?
                    AND c.state='SAVED' AND c.version=1 AND c.admission=c.receipt AND c.call_id='review'
                    AND c.step=1 AND o.step=1 AND c.ordinal=0 AND s.head=? AND s.accepted=s.head AND s.ack IS NULL
                    AND s.event=? AND s.assistant=? AND s.batch=? AND o.authority=s.assistant
                    AND o.project=? AND o.session=? AND o.parent=? AND o.task=? AND o.principal=?
                    AND (o.intent IS NULL)=? AND (SELECT count(*) FROM checkpoint_parent_commands WHERE root=c.root)=1
                    """)
                .params(
                    j.root(),
                    expected,
                    result.reference(),
                    hash(json(result.value())),
                    input,
                    slot,
                    j.rev(),
                    "review:" + j.slot(),
                    j.authority(),
                    batch,
                    j.owner().project(),
                    j.owner().session(),
                    j.parent(),
                    j.slot(),
                    j.owner().principal(),
                    result.active() ? 1 : 0)
                .query(Integer.class)
                .single()
            == 1);
    return result;
  }

  String change(String id, Job j, Source src, String replacement) {
    var values =
        db.sql(
                """
                SELECT project_id,root,path,baseline,proposed,baseline_hash,proposed_hash,proposal_hash,created_at
                FROM text_change_sets WHERE id=?
                """)
            .param(id)
            .query((rs, n) -> {
              current(
                  j.owner().project().equals(rs.getString(1))
                      && java.nio.file.Path.of(j.owner().root())
                          .equals(java.nio.file.Path.of(rs.getString(2)))
                      && src.path().equals(rs.getString(3))
                      && src.text().equals(rs.getString(4))
                      && replacement.equals(rs.getString(5)));
              return List.of(
                  id,
                  rs.getString(5),
                  rs.getString(6),
                  rs.getString(7),
                  rs.getString(8),
                  rs.getString(9));
            })
            .single();
    return hash(json(values));
  }
}
