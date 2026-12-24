package dev.mikoto2000.rei.checkpoint;

import dev.mikoto2000.rei.toolcontract.ParentOrigin;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/** The existing checkpoint lease, not an assistant call id, owns the next step. */
final class CheckpointParentOrigin implements ParentOrigin {
  private final JdbcClient db;
  private final TransactionTemplate tx;

  CheckpointParentOrigin(JdbcClient db, TransactionTemplate tx) {
    this.db = db;
    this.tx = tx;
    tx.executeWithoutResult(status -> {
      db.sql(
              """
              CREATE TABLE IF NOT EXISTS checkpoint_parent_origins(
               root TEXT PRIMARY KEY,project TEXT NOT NULL,task TEXT NOT NULL,parent TEXT NOT NULL,authority TEXT NOT NULL,
               session TEXT NOT NULL,principal TEXT NOT NULL,step INTEGER NOT NULL DEFAULT 0,
               intent TEXT UNIQUE,origin_revision INTEGER,confirmed TEXT,UNIQUE(project,task))
              """)
          .update();
      db.sql(
              """
              CREATE TABLE IF NOT EXISTS checkpoint_parent_steps(
               root TEXT NOT NULL REFERENCES checkpoint_parent_origins(root),step INTEGER NOT NULL,
               head INTEGER NOT NULL,lease TEXT NOT NULL,event TEXT NOT NULL UNIQUE,
               assistant TEXT,batch TEXT,accepted INTEGER,ack INTEGER,PRIMARY KEY(root,step))
              """)
          .update();
      db.sql(
              """
              CREATE TABLE IF NOT EXISTS checkpoint_parent_commands(
               root TEXT NOT NULL,step INTEGER NOT NULL,ordinal INTEGER NOT NULL,slot TEXT NOT NULL,
               receipt TEXT NOT NULL UNIQUE,call_id TEXT NOT NULL,input TEXT NOT NULL,state TEXT NOT NULL,
               admission TEXT,response TEXT,digest TEXT,version INTEGER,
               PRIMARY KEY(root,step,ordinal),UNIQUE(root,slot),FOREIGN KEY(root,step) REFERENCES checkpoint_parent_steps(root,step))
              """)
          .update();
    });
  }

  private static void require(boolean ok) {
    if (!ok) throw new IllegalStateException("Parent checkpoint conflict");
  }

  /** Startup comparison only. Never replace a missing C admission with data from S. */
  @Override
  public boolean uses(javax.sql.DataSource source) {
    return tx.getTransactionManager()
            instanceof org.springframework.jdbc.datasource.DataSourceTransactionManager manager
        && manager.getDataSource() == source;
  }

  @Override
  public int verifyGoal(Key k, List<Evidence> admissions) {
    return tx.execute(status -> {
      var row =
          db.sql(
                  """
                  SELECT g.required,
                   (SELECT count(*) FROM goal_delegation_receipts WHERE root=p.root) AS received,
                   (SELECT count(*) FROM checkpoint_parent_steps WHERE root=p.root AND ack IS NOT NULL) AS acknowledged,
                   (SELECT count(*) FROM checkpoint_parent_commands WHERE root=p.root AND (admission IS NOT NULL OR state IN ('SAVED','ACK'))) AS bound
                  FROM goal_delegation_origins g JOIN checkpoint_parent_origins p USING(root)
                  JOIN agent_goals a ON a.id=g.goal JOIN agent_goal_attempts t ON t.goal=g.goal AND t.run=g.run AND t.number=g.attempt
                  WHERE g.root=? AND g.run=p.parent AND g.task=p.task AND g.principal=p.principal
                  AND p.project=? AND p.session=? AND p.parent=? AND p.authority=? AND p.task=? AND p.principal=? AND g.attempt=1 AND a.run=g.run
                  AND (p.authority='goal/v1/'||g.revision OR p.authority='goal/v2/'||g.revision||'/'||g.generation||'/'||g.required||'/'||g.goal||'/'||g.definition)
                  AND g.required BETWEEN 1 AND 16 AND a.project=p.project AND a.session=p.session
                  AND a.used>=(SELECT count(*) FROM goal_delegation_reservations WHERE goal=g.goal AND state<>'RELEASED')
                  """)
              .params(
                  k.root(),
                  k.project(),
                  k.session(),
                  k.parent(),
                  k.authority(),
                  k.task(),
                  k.principal())
              .query()
              .singleRow();
      int required = ((Number) row.get("required")).intValue();
      int received = ((Number) row.get("received")).intValue();
      require(
          received <= required
              && admissions.size() <= required
              && received == ((Number) row.get("acknowledged")).intValue());
      int acknowledged = 0;
      int bound = 0;
      for (var item : admissions) {
        var state =
            db.sql(
                    """
                    SELECT c.state,c.step,c.admission FROM checkpoint_parent_commands c
                    JOIN checkpoint_parent_steps s USING(root,step)
                    LEFT JOIN goal_delegation_receipts g USING(root,step,receipt)
                    WHERE c.root=? AND c.receipt=? AND c.input=? AND c.slot=?
                      AND c.step BETWEEN 1 AND ? AND c.ordinal=0 AND c.slot='v1:'||c.step||':0'
                      AND s.lease=? AND s.head<=s.accepted
                      AND (s.step=1 OR EXISTS(SELECT 1 FROM checkpoint_parent_steps previous
                            WHERE previous.root=s.root AND previous.step=s.step-1 AND previous.ack<=s.head))
                      AND c.state IN ('CLAIMED','SAVED','ACK')
                      AND (c.admission IS NULL OR c.admission=c.receipt)
                      AND (c.state='CLAIMED' OR (c.admission=c.receipt AND c.response=? AND c.response<>'' AND c.digest=? AND c.version=1))
                      AND ((c.state<>'ACK' AND g.receipt IS NULL AND s.ack IS NULL) OR
                        (c.state='ACK' AND g.response=c.response AND g.digest=c.digest AND g.version=c.version
                         AND g.revision=s.ack AND s.ack>s.accepted AND c.step<=?
                         AND (?=1 OR EXISTS(SELECT 1 FROM checkpoint_revisions r WHERE r.project=? AND r.task=? AND r.revision=s.ack
                            AND r.event LIKE 'raw-results:%' AND json_extract(r.snapshot,'$.runId')=?
                            AND json_extract(r.snapshot,'$.sessionId')=?))))
                    """)
                .params(
                    k.root(),
                    item.receipt(),
                    item.input(),
                    item.slot(),
                    required,
                    PersistentCheckpointRepository.OWNER,
                    item.response(),
                    item.digest(),
                    received,
                    k.authority().startsWith("goal/v1/") ? 1 : 0,
                    k.project(),
                    k.task(),
                    k.parent(),
                    k.session())
                .query()
                .singleRow();
        if ("ACK".equals(state.get("state"))) acknowledged++;
        if (state.get("admission") != null) bound++;
        if (item.reserved() == 1) {
          require(item.calls() > 0 && item.calls() <= 16);
          require(
              db.sql(
                          """
                          SELECT count(*) FROM goal_delegation_reservations b JOIN goal_delegation_origins g USING(goal,run)
                          WHERE g.root=? AND b.attempt=? AND b.digest=? AND b.id=?||'.'||b.ordinal
                          AND b.ordinal BETWEEN 1 AND ? AND b.state='COMMITTED'
                          """)
                      .params(k.root(), item.attempt(), item.plan(), item.receipt(), item.calls())
                      .query(Integer.class)
                      .single()
                  == item.calls());
        }
      }
      require(acknowledged == received && bound == ((Number) row.get("bound")).intValue());
      return received;
    });
  }

  @Override
  public void requireUnopenedFiring(String root, String run, String receipt) {
    require(
        !db.sql(
                """
                SELECT EXISTS(SELECT 1 FROM checkpoint_parent_origins WHERE root=? OR task=? OR parent=?)
                  OR EXISTS(SELECT 1 FROM checkpoint_parent_steps WHERE root=?)
                  OR EXISTS(SELECT 1 FROM checkpoint_parent_commands WHERE root=? OR receipt=?)
                """)
            .params(root, root, run, root, root, receipt)
            .query(Boolean.class)
            .single());
  }

  private long head(Key k) {
    if (k.authority().startsWith("implementation/v1/"))
      return db.sql(
              """
              SELECT j.rev FROM implementation_events j
              WHERE j.slot=? AND j.parent=? AND j.authority=? AND j.root=?
                AND j.state IN ('RUNNING','EVALUATING') AND j.project=? AND j.session=? AND j.principal=?
                AND NOT EXISTS (SELECT 1 FROM implementation_events n WHERE n.id=j.id AND n.seq>j.seq AND n.state<>'STOPPED')
              """)
          .params(
              k.task(),
              k.parent(),
              k.authority(),
              k.root(),
              k.project(),
              k.session(),
              k.principal())
          .query(Long.class)
          .single();
    if (k.authority().startsWith("review/v1/"))
      return db.sql(
              """
              SELECT j.rev FROM review_revisions j JOIN review_requests h USING(id)
              WHERE j.slot=? AND j.parent=? AND j.authority=? AND j.root=? AND j.state='RUNNING'
                AND h.project=? AND h.session=? AND h.principal=? AND h.rev=j.rev
              """)
          .params(
              k.task(),
              k.parent(),
              k.authority(),
              k.root(),
              k.project(),
              k.session(),
              k.principal())
          .query(Long.class)
          .single();
    if (k.authority().startsWith("dot/v1/")) {
      return db.sql(
              """
              SELECT h.revision FROM checkpoint_heads h JOIN checkpoint_revisions r USING(project,task,revision)
              WHERE h.project=? AND h.task=? AND h.owner IS NULL AND h.lease_run IS NULL
                AND json_extract(r.snapshot,'$.sessionId')=? AND json_extract(r.snapshot,'$.runId')=?
                AND json_extract(r.snapshot,'$.originalRunId')=? AND json_extract(r.snapshot,'$.status')='WAITING'
              """)
          .params(k.project(), k.task(), k.session(), k.parent(), k.parent())
          .query(Long.class)
          .single();
    }
    if (k.authority().startsWith("scheduler/v1/"))
      return db.sql(
              """
              SELECT f.generation FROM agent_schedule_firings f JOIN agent_schedule_bindings b USING(id)
              JOIN agent_schedules a USING(id)
              WHERE f.receipt=? AND f.run=? AND f.state='DISPATCHING' AND f.generation=b.generation
                AND f.revision=b.revision AND f.due=b.due AND a.due=f.due AND a.run=f.run AND a.status='RUNNING'
                AND a.project=? AND a.session=? AND b.delegator=? AND b.service='rei-scheduler'
              """)
          .params(k.task(), k.parent(), k.project(), k.session(), k.principal())
          .query(Long.class)
          .single();
    return db.sql(
            """
            SELECT h.revision FROM checkpoint_heads h JOIN checkpoint_revisions r USING(project,task,revision)
            WHERE h.project=? AND h.task=? AND h.owner=? AND h.lease_run=? AND h.revision>0
            AND json_extract(r.snapshot,'$.sessionId')=? AND json_extract(r.snapshot,'$.runId')=?
            AND json_extract(r.snapshot,'$.originalRunId')=? AND json_extract(r.snapshot,'$.status')='RUNNING'
            """)
        .params(
            k.project(),
            k.task(),
            PersistentCheckpointRepository.OWNER,
            k.parent(),
            k.session(),
            k.parent(),
            k.parent())
        .query(Long.class)
        .single();
  }

  private void lock(Key k) {
    require(
        db.sql(
                    """
                    UPDATE checkpoint_parent_origins SET step=step WHERE root=? AND project=? AND task=? AND parent=?
                     AND authority=? AND session=? AND principal=? AND intent IS NULL
                    """)
                .params(
                    k.root(),
                    k.project(),
                    k.task(),
                    k.parent(),
                    k.authority(),
                    k.session(),
                    k.principal())
                .update()
            == 1);
  }

  @Override
  public List<GraphEntry> graphEntries(Key k, String batch) {
    return db.sql(
            """
            SELECT c.slot,c.receipt,c.input,c.call_id,c.state,c.admission,c.response,c.digest
            FROM checkpoint_parent_commands c JOIN checkpoint_parent_steps s USING(root,step)
            JOIN checkpoint_parent_origins p ON p.root=c.root
            WHERE c.root=? AND c.step=1 AND p.step=1 AND s.assistant=? AND s.batch=? AND s.head<=s.accepted
              AND p.project=? AND p.session=? AND p.parent=? AND p.task=? AND p.principal=? AND p.authority=?
              AND p.intent IS NULL AND s.lease=? AND s.ack IS NULL
              AND ((c.version IS NULL AND c.state<>'SAVED') OR c.version=1 AND c.state='SAVED')
            ORDER BY c.ordinal
            """)
        .params(
            k.root(),
            k.authority(),
            batch,
            k.project(),
            k.session(),
            k.parent(),
            k.task(),
            k.principal(),
            k.authority(),
            PersistentCheckpointRepository.OWNER)
        .query((r, i) ->
            new GraphEntry(
                new Slot(r.getString(1), r.getString(2), r.getString(3), r.getString(4)),
                r.getString(5),
                r.getString(6),
                r.getString(7),
                r.getString(8)))
        .list();
  }

  @Override
  public void register(Key k) {
    tx.executeWithoutResult(status -> {
      db.sql(
              "INSERT INTO checkpoint_parent_origins(root,project,task,parent,authority,session,principal) VALUES(?,?,?,?,?,?,?)")
          .params(
              k.root(),
              k.project(),
              k.task(),
              k.parent(),
              k.authority(),
              k.session(),
              k.principal())
          .update();
      head(k);
    });
  }

  @Override
  public void current(Key k) {
    require(
        db.sql(
                    "SELECT count(*) FROM checkpoint_parent_origins WHERE root=? AND authority=? AND intent IS NULL AND parent=?")
                .params(k.root(), k.authority(), k.parent())
                .query(Integer.class)
                .single()
            == 1);
    head(k);
  }

  @Override
  public long begin(Key k) {
    return tx.execute(status -> {
      lock(k);
      long expected = head(k);
      require(
          db.sql(
                      """
                      UPDATE checkpoint_parent_origins SET step=step+1 WHERE root=? AND NOT EXISTS
                      (SELECT 1 FROM checkpoint_parent_steps WHERE root=? AND ack IS NULL)
                      """)
                  .params(k.root(), k.root())
                  .update()
              == 1);
      long step =
          db.sql("SELECT step FROM checkpoint_parent_origins WHERE root=?")
              .param(k.root())
              .query(Long.class)
              .single();
      if (k.authority().startsWith("scheduler/v1/")
          || k.authority().startsWith("dot/v1/")
          || k.authority().startsWith("implementation/v1/")
          || k.authority().startsWith("review/v1/")) {
        require(step == 1);
        db.sql("INSERT INTO checkpoint_parent_steps(root,step,head,lease,event) VALUES(?,?,?,?,?)")
            .params(
                k.root(),
                step,
                expected,
                PersistentCheckpointRepository.OWNER,
                (k.authority().startsWith("implementation/v1/")
                        ? "implementation:"
                        : k.authority().startsWith("review/v1/")
                            ? "review:"
                            : k.authority().startsWith("dot/v1/") ? "dot:" : "schedule:")
                    + k.task())
            .update();
        return step;
      }
      require(
          db.sql(
                      """
                      INSERT INTO checkpoint_parent_steps(root,step,head,lease,event)
                      SELECT ?,?,?,?,? FROM checkpoint_heads WHERE project=? AND task=? AND revision=? AND owner=? AND lease_run=?
                      """)
                  .params(
                      k.root(),
                      step,
                      expected,
                      PersistentCheckpointRepository.OWNER,
                      "parent:" + k.root() + ":" + step,
                      k.project(),
                      k.task(),
                      expected,
                      PersistentCheckpointRepository.OWNER,
                      k.parent())
                  .update()
              == 1);
      return step;
    });
  }

  @Override
  public void accept(Key k, long step, String ref, String batch, List<Slot> slots) {
    tx.executeWithoutResult(status -> {
      lock(k);
      long revision = head(k);
      int changed =
          db.sql(
                  """
                  UPDATE checkpoint_parent_steps SET assistant=?,batch=?,accepted=?
                  WHERE root=? AND step=? AND head<=? AND lease=? AND assistant IS NULL AND ack IS NULL
                  """)
              .params(
                  ref,
                  batch,
                  revision,
                  k.root(),
                  step,
                  revision,
                  PersistentCheckpointRepository.OWNER)
              .update();
      if (changed == 0) {
        require(
            db.sql(
                        "SELECT count(*) FROM checkpoint_parent_steps WHERE root=? AND step=? AND assistant=? AND batch=? AND accepted<=?")
                    .params(k.root(), step, ref, batch, revision)
                    .query(Integer.class)
                    .single()
                == 1);
        return;
      }
      int ordinal = 0;
      for (var s : slots)
        db.sql(
                """
                INSERT INTO checkpoint_parent_commands(root,step,ordinal,slot,receipt,call_id,input,state)
                VALUES(?,?,?,?,?,?,?,'READY')
                """)
            .params(k.root(), step, ordinal++, s.key(), s.receipt(), s.call(), s.input())
            .update();
    });
  }

  @Override
  public boolean claim(Key k, Slot s) {
    return Boolean.TRUE.equals(
        tx.execute(status -> {
          lock(k);
          head(k);
          return db.sql(
                      "UPDATE checkpoint_parent_commands SET state='CLAIMED' WHERE root=? AND slot=? AND input=? AND receipt=? AND state='READY'")
                  .params(k.root(), s.key(), s.input(), s.receipt())
                  .update()
              == 1;
        }));
  }

  @Override
  public void waitForApproval(Key k, Slot s) {
    require(
        db.sql(
                    "UPDATE checkpoint_parent_commands SET state='READY' WHERE receipt=? AND root=? AND input=? AND state='CLAIMED' AND admission IS NULL")
                .params(s.receipt(), k.root(), s.input())
                .update()
            == 1);
  }

  @Override
  public void bind(Key k, Slot s) {
    require(
        db.sql(
                    "UPDATE checkpoint_parent_commands SET admission=? WHERE root=? AND receipt=? AND state='CLAIMED' AND input=?")
                .params(s.receipt(), k.root(), s.receipt(), s.input())
                .update()
            == 1);
  }

  @Override
  public void response(Key k, Slot s, String ref, String digest) {
    tx.executeWithoutResult(status -> {
      lock(k);
      head(k);
      require(
          db.sql(
                      """
                      UPDATE checkpoint_parent_commands SET admission=receipt,response=?,digest=?,version=1,
                        state=CASE WHEN state='ACK' THEN state ELSE 'SAVED' END
                      WHERE root=? AND receipt=? AND input=? AND call_id=? AND state IN ('CLAIMED','SAVED','ACK')
                      AND (response IS NULL OR (response=? AND digest=? AND version=1))
                      """)
                  .params(ref, digest, k.root(), s.receipt(), s.input(), s.call(), ref, digest)
                  .update()
              == 1);
    });
  }

  static Ack acknowledgementFor(String event) {
    return ACK.isBound() && event.startsWith("raw-results:") ? ACK.get() : null;
  }

  static void acknowledge(JdbcClient db, PersistentCheckpoint state, Ack a) {
    if (a == null) return;
    long revision = state.revision();
    require(
        db.sql(
                    """
                    UPDATE checkpoint_parent_steps SET ack=? WHERE root=? AND step=? AND ack IS NULL AND accepted<?
                    AND EXISTS(SELECT 1 FROM checkpoint_parent_origins WHERE root=? AND project=? AND task=? AND parent=? AND intent IS NULL)
                    """)
                .params(
                    revision,
                    a.root(),
                    a.step(),
                    revision,
                    a.root(),
                    state.projectId(),
                    state.taskId(),
                    state.runId())
                .update()
            == 1);
    int i = 0;
    for (String digest : a.digests())
      require(
          db.sql(
                      """
                      UPDATE checkpoint_parent_commands SET state='ACK' WHERE root=? AND step=? AND ordinal=? AND digest=? AND version=1 AND state='SAVED'
                      """)
                  .params(a.root(), a.step(), i++, digest)
                  .update()
              == 1);
    require(
        db.sql("SELECT count(*) FROM checkpoint_parent_commands WHERE root=? AND step=?")
                .params(a.root(), a.step())
                .query(Integer.class)
                .single()
            == i);
    a.receive().run();
  }

  record AcknowledgedCommand(
      String receipt,
      String response,
      String digest,
      long version,
      int ordinal,
      String authority,
      String principal,
      long head,
      long accepted) {}

  static boolean hasAcknowledgement(JdbcClient db, PersistentCheckpoint state, Ack ack) {
    if (ack == null) return false;
    if (db.sql(
            "SELECT EXISTS(SELECT 1 FROM checkpoint_parent_steps WHERE root=? AND step=? AND"
                + " ack=?)")
        .params(ack.root(), ack.step(), state.revision())
        .query(Boolean.class)
        .single()) return true;
    return ack.goalReceipt()
        && db.sql(
                "SELECT EXISTS(SELECT 1 FROM goal_delegation_receipts WHERE root=? AND step=? AND"
                    + " revision=?)")
            .params(ack.root(), ack.step(), state.revision())
            .query(Boolean.class)
            .single();
  }

  static List<AcknowledgedCommand> acknowledgedCommands(
      JdbcClient db, PersistentCheckpoint state, Ack ack) {
    if (ack == null) return List.of();
    // Only the managed Goal callback is required to write a receipt in C.
    String goalReceipt =
        ack.goalReceipt()
            ? """
            AND EXISTS (SELECT 1 FROM goal_delegation_receipts g
              WHERE g.root=c.root AND g.step=c.step AND g.receipt=c.receipt
                AND g.response=c.response AND g.digest=c.digest AND g.version=c.version
                AND g.revision=s.ack AND c.admission=c.receipt)
            """
            : "";
    var commands =
        db.sql(
                """
                SELECT c.receipt,c.response,c.digest,c.version,c.ordinal,p.authority,p.principal,
                  s.head,s.accepted
                FROM checkpoint_parent_commands c
                JOIN checkpoint_parent_steps s USING(root,step)
                JOIN checkpoint_parent_origins p USING(root)
                WHERE c.root=? AND c.step=? AND s.ack=? AND s.lease=? AND s.accepted<s.ack
                  AND p.project=? AND p.task=? AND p.parent=? AND p.session=?
                  AND c.state='ACK' AND c.version=1
                """
                    + goalReceipt
                    + " ORDER BY c.ordinal")
            .params(
                ack.root(),
                ack.step(),
                state.revision(),
                PersistentCheckpointRepository.OWNER,
                state.projectId(),
                state.taskId(),
                state.runId(),
                state.sessionId())
            .query((row, index) ->
                new AcknowledgedCommand(
                    row.getString(1),
                    row.getString(2),
                    row.getString(3),
                    row.getLong(4),
                    row.getInt(5),
                    row.getString(6),
                    row.getString(7),
                    row.getLong(8),
                    row.getLong(9)))
            .list();
    require(commands.stream().map(AcknowledgedCommand::digest).toList().equals(ack.digests()));
    return commands;
  }

  @Override
  public long intent(Key k, String request) {
    return tx.execute(status -> {
      db.sql(
              "INSERT INTO checkpoint_parent_origins(root,project,task,parent,authority,session,principal) VALUES(?,?,?,?,?,?,?) ON CONFLICT(root) DO NOTHING")
          .params(
              k.root(),
              k.project(),
              k.task(),
              k.parent(),
              k.authority(),
              k.session(),
              k.principal())
          .update();
      db.sql(
              """
              UPDATE checkpoint_parent_origins SET intent=?,origin_revision=coalesce((SELECT revision FROM checkpoint_heads WHERE project=? AND task=?),0)
              WHERE root=? AND parent=? AND authority=? AND intent IS NULL
              """)
          .params(request, k.project(), k.task(), k.root(), k.parent(), k.authority())
          .update();
      return db.sql(
              "SELECT origin_revision FROM checkpoint_parent_origins WHERE root=? AND intent=?")
          .params(k.root(), request)
          .query(Long.class)
          .single();
    });
  }

  @Override
  public void confirm(Key k, String request) {
    require(
        db.sql("UPDATE checkpoint_parent_origins SET confirmed=intent WHERE root=? AND intent=?")
                .params(k.root(), request)
                .update()
            == 1);
  }

  @Override
  public java.util.Map<String, String> commands(String root) {
    var result = new java.util.LinkedHashMap<String, String>();
    db.sql(
            "SELECT receipt,state FROM checkpoint_parent_commands WHERE root=? ORDER BY step,ordinal")
        .param(root)
        .query((rs, index) -> java.util.Map.entry(rs.getString(1), rs.getString(2)))
        .list()
        .forEach(entry -> result.put(entry.getKey(), entry.getValue()));
    return result;
  }

  @Override
  public long confirmedRevision(String root, String request) {
    return db.sql(
            "SELECT origin_revision FROM checkpoint_parent_origins WHERE root=? AND intent=? AND confirmed=?")
        .params(root, request, request)
        .query(Long.class)
        .single();
  }

  @Override
  public boolean pendingStop(Key k, String request) {
    return db.sql(
                """
                SELECT count(*) FROM checkpoint_parent_origins
                WHERE root=? AND project=? AND session=? AND principal=? AND task=? AND parent=? AND authority=?
                  AND intent=? AND confirmed IS NULL
                """)
            .params(
                k.root(),
                k.project(),
                k.session(),
                k.principal(),
                k.task(),
                k.parent(),
                k.authority(),
                request)
            .query(Integer.class)
            .single()
        == 1;
  }

  @Override
  public boolean closed(String root, String request) {
    return db.sql(
                "SELECT count(*) FROM checkpoint_parent_origins WHERE root=? AND intent=? AND confirmed=?")
            .params(root, request, request)
            .query(Integer.class)
            .single()
        == 1;
  }

  // The issuing lease may have expired. Read its original identity without reacquiring it.
  @Override
  public List<List<String>> dagHistory(Key k) {
    var rows =
        db.sql(
                """
                SELECT s.head,s.lease,s.event,s.assistant,s.batch,s.accepted,c.ordinal,c.slot,c.receipt,
                       c.input,c.call_id,c.state,c.admission,c.response,c.digest,c.version
                FROM checkpoint_parent_origins p JOIN checkpoint_parent_steps s USING(root)
                JOIN checkpoint_parent_commands c USING(root,step)
                WHERE p.root=? AND p.project=? AND p.session=? AND p.parent=? AND p.task=? AND p.principal=?
                AND p.authority=? AND p.step=s.step AND s.step=1 AND s.assistant=p.authority
                AND s.head<=s.accepted AND s.ack IS NULL ORDER BY c.ordinal LIMIT 17
                """)
            .params(
                k.root(),
                k.project(),
                k.session(),
                k.parent(),
                k.task(),
                k.principal(),
                k.authority())
            .query((r, i) -> {
              require(i == r.getInt("ordinal"));
              List<String> fields = new java.util.ArrayList<>();
              for (int j = 1; j <= r.getMetaData().getColumnCount(); j++)
                fields.add(r.getString(j));
              return fields;
            })
            .list();
    require(!rows.isEmpty() && rows.size() <= 16);
    return rows;
  }
}
