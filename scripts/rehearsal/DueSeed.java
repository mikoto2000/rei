package dev.mikoto2000.rei.temporal;

import javax.sql.DataSource;

/** Model a crash after C stores the due receipt. No dispatcher or scheduling thread. */
public final class DueSeed {
  public static void redeliver(DataSource c) {
    var clock = java.time.Clock.fixed(java.time.Instant.ofEpochMilli(63000), java.time.ZoneOffset.UTC);
    var scheduler = new PersistentAgentScheduler(c, clock);
    var saved = scheduler.receipts.entry("project", "timer-managed-one");
    org.assertj.core.api.Assertions.assertThat(saved.status()).isEqualTo("RUNNING");
    org.assertj.core.api.Assertions.assertThat(saved.runId()).isEqualTo("run");
    org.assertj.core.api.Assertions.assertThat(saved.task().executeAt().toEpochMilli()).isEqualTo(60000);
    org.assertj.core.api.Assertions.assertThat(scheduler.claimDue()).isEmpty();
    org.assertj.core.api.Assertions.assertThat(scheduler.receipts.claim(saved)).isFalse();
  }

  public static void replay(DataSource c) {
    org.assertj.core.api.Assertions.assertThatThrownBy(() ->
        ScheduleWriter.client(c).sql("INSERT INTO agent_schedule_firings SELECT * FROM agent_schedule_firings").update())
        .isInstanceOf(org.springframework.dao.DataAccessException.class)
        .hasMessageContaining("UNIQUE constraint failed: agent_schedule_firings.id");
  }

  public static void create(DataSource c) {
    var db = ScheduleWriter.client(c);
    db.sql("INSERT INTO agent_schedules(id,created,due,action,session,project,root,status,run) "
        + "VALUES('timer-managed-one',1,60000,'fixed','session','project','project','RUNNING','run')").update();
    db.sql("INSERT INTO agent_schedule_bindings(id,revision,service,delegator,policy,expires,zone,total,generation,due) "
        + "VALUES('timer-managed-one','r1','svc','A','rule',120000,'UTC',2,1,60000)").update();
    db.sql("INSERT INTO agent_schedule_firings(id,generation,due,started,run,revision,receipt,state,root,admission,child) "
        + "VALUES('timer-managed-one',1,60000,61000,'run','r1','due','RUNNING','root','child-slot','child')").update();
  }
}
