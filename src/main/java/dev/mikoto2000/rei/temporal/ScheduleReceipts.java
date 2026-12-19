package dev.mikoto2000.rei.temporal;

import dev.mikoto2000.rei.temporal.PersistentAgentScheduler.Entry;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/** C writer. No model input or protected response text is kept in timer history. */
final class ScheduleReceipts {
  final DataSource source;
  final JdbcClient db;
  final TransactionTemplate tx;
  final Clock clock;
  final ScopedValue<Boolean> registering = ScopedValue.newInstance();
  final ScopedValue<Boolean> internal = ScopedValue.newInstance();

  ScheduleReceipts(DataSource source, JdbcClient db, TransactionTemplate tx, Clock clock) {
    this.source = source;
    this.db = db;
    this.tx = tx;
    this.clock = clock;
    tx.executeWithoutResult(status -> {
      initialize(db);
      ScheduleWriter.migrate(db);
    });
  }

  private static void initialize(JdbcClient db) {
    db.sql(
            "CREATE INDEX IF NOT EXISTS agent_schedule_history_owner ON agent_schedule_history(id,sequence)")
        .update();
    db.sql(
            """
            CREATE TABLE IF NOT EXISTS agent_schedule_bindings(
              id TEXT PRIMARY KEY REFERENCES agent_schedules(id), revision TEXT NOT NULL, service TEXT NOT NULL,
              delegator TEXT NOT NULL, policy TEXT NOT NULL, expires INTEGER NOT NULL, zone TEXT NOT NULL,
              total INTEGER NOT NULL, generation INTEGER NOT NULL DEFAULT 1, due INTEGER NOT NULL,
              previous TEXT NOT NULL DEFAULT '')
            STRICT
            """)
        .update();
    db.sql(
            """
            CREATE TABLE IF NOT EXISTS agent_schedule_firings(
              id TEXT NOT NULL REFERENCES agent_schedule_bindings(id), generation INTEGER NOT NULL,
              due INTEGER NOT NULL, started INTEGER NOT NULL, run TEXT NOT NULL UNIQUE, revision TEXT NOT NULL,
              receipt TEXT NOT NULL UNIQUE, state TEXT NOT NULL, root TEXT UNIQUE, admission TEXT UNIQUE,
              child TEXT, response TEXT, digest TEXT, PRIMARY KEY(id,generation), UNIQUE(id,due,generation))
            STRICT
            """)
        .update();
  }

  static boolean managed(String id) {
    return id.startsWith("timer-managed-");
  }

  static void require(boolean value) {
    if (!value) throw new IllegalStateException("Scheduled delegation unavailable or unverified");
  }

  static String hash(Object... fields) {
    try {
      var digest = MessageDigest.getInstance("SHA-256");
      for (Object field : fields) {
        var bytes =
            java.util.Objects.requireNonNull(field).toString().getBytes(StandardCharsets.UTF_8);
        digest.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.length).array());
        digest.update(bytes);
      }
      return java.util.HexFormat.of().formatHex(digest.digest());
    } catch (java.security.NoSuchAlgorithmException impossible) {
      throw new IllegalStateException(impossible);
    }
  }

  Entry entry(String project, String id) {
    require(managed(id));
    return db.sql("SELECT * FROM agent_schedules WHERE project=? AND id=?")
        .params(project, id)
        .query(PersistentAgentScheduler.ROW)
        .single();
  }

  record Definition(
      String revision,
      String service,
      String delegator,
      String policy,
      long expires,
      String zone,
      int total,
      int generation,
      long due,
      String previous) {}

  Definition binding(String id) {
    return db.sql("SELECT * FROM agent_schedule_bindings WHERE id=?")
        .param(id)
        .query((r, i) ->
            new Definition(
                r.getString("revision"),
                r.getString("service"),
                r.getString("delegator"),
                r.getString("policy"),
                r.getLong("expires"),
                r.getString("zone"),
                r.getInt("total"),
                r.getInt("generation"),
                r.getLong("due"),
                r.getString("previous")))
        .single();
  }

  record Rule(String pattern, String zone, int remaining) {}

  Rule rule(String id) {
    return db.sql(
            """
            SELECT expression, zone, remaining FROM agent_schedule_crons WHERE id=?
            UNION ALL SELECT CAST(interval_ms AS TEXT),'UTC',remaining FROM agent_schedule_intervals WHERE id=?
            """)
        .params(id, id)
        .query((r, i) -> new Rule(r.getString(1), r.getString(2), r.getInt(3)))
        .single();
  }

  String revision(Entry e, String service, String policy, long expires, int total) {
    var task = e.task();
    var rule = rule(task.id());
    var creator =
        db.sql("SELECT creator_run FROM agent_schedules WHERE id=?")
            .param(task.id())
            .query(String.class)
            .single();
    return hash(
        "schedule/v1",
        task.id(),
        task.createdAt(),
        e.projectId(),
        e.projectRoot(),
        task.conversationId(),
        creator,
        task.action(),
        rule.pattern(),
        rule.zone(),
        total,
        service,
        "local-shell",
        policy,
        expires);
  }

  void check(Entry entry, Definition def) {
    ScheduleWriter.verify(db);
    var task = entry.task();
    var rule = rule(task.id());
    require(
        entry.equals(entry(entry.projectId(), task.id()))
            && task.executeAt().toEpochMilli() == def.due()
            && def.generation() > 0
            && def.total() <= 100
            && rule.remaining() > 0
            && rule.remaining() + def.generation() - 1 == def.total()
            && rule.zone().equals(def.zone())
            && "local-shell".equals(def.delegator())
            && revision(entry, def.service(), def.policy(), def.expires(), def.total())
                .equals(def.revision()));
  }

  boolean claim(Entry entry) {
    var id = entry.task().id();
    Definition def;
    try {
      def = binding(id);
      check(entry, def);
    } catch (IllegalStateException
        | org.springframework.dao.IncorrectResultSizeDataAccessException invalid) {
      // A malformed definition is not a transient writer fault. Never retry it at the head of every
      // tick.
      return false;
    }
    var started =
        db.sql(
                "SELECT timestamp FROM agent_schedule_history WHERE id=? AND status='RUNNING' AND detail=?")
            .params(id, entry.runId())
            .query(Long.class)
            .single();
    var receipt = hash("firing/v1", id, def.revision(), def.generation(), def.due());
    db.sql(
            """
            INSERT INTO agent_schedule_firings(id,generation,due,started,run,revision,receipt,state)
              VALUES(?,?,?,?,?,?,?,'CLAIMED')
            """)
        .params(id, def.generation(), def.due(), started, entry.runId(), def.revision(), receipt)
        .update();
    return true;
  }

  boolean cancelled(String id) {
    return db.sql(
            "SELECT EXISTS(SELECT 1 FROM agent_schedule_history WHERE id=? AND status='FUTURE_CANCELLED')")
        .param(id)
        .query(Boolean.class)
        .single();
  }

  void advance(String id, Instant due) {
    require(
        db.sql(
                    """
                    UPDATE agent_schedule_bindings AS b SET generation=generation+1,due=?,
                      previous=(SELECT receipt FROM agent_schedule_firings WHERE id=b.id AND generation=b.generation AND state='COMPLETED')
                      WHERE id=? AND generation<total
                    """)
                .params(due.toEpochMilli(), id)
                .update()
            == 1);
    require(
        db.sql("UPDATE agent_schedules SET status='ARMED' WHERE id=? AND status='SCHEDULED'")
                .param(id)
                .update()
            == 1);
  }
}
