package dev.mikoto2000.rei.temporal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.time.Clock;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

@Tag("integration")
class ScheduleWriterTest {
  @TempDir Path dir;

  @Test
  void existingRowsSurviveUpgradeAndNoLegacyStatementMayRewriteTheSchedule() throws Exception {
    var source = new DriverManagerDataSource("jdbc:sqlite:" + dir.resolve("timer.db"));
    var raw = JdbcClient.create(source);
    raw.sql(
            "CREATE TABLE agent_schedules(id TEXT PRIMARY KEY,created INTEGER NOT NULL,due INTEGER NOT NULL,action TEXT NOT NULL,session TEXT NOT NULL,project TEXT NOT NULL,root TEXT NOT NULL,status TEXT NOT NULL,run TEXT,outcome TEXT NOT NULL DEFAULT '')")
        .update();
    raw.sql(
            "INSERT INTO agent_schedules VALUES('timer-managed-old',1,2,'review','s','p','r','RUNNING','run','')")
        .update();
    raw.sql(
            "INSERT INTO agent_schedules VALUES('timer-normal',1,2,'dot-resume:1','other','p','r','SCHEDULED',NULL,'')")
        .update();
    try (var old = source.getConnection();
        var stale = old.prepareStatement("UPDATE agent_schedules SET status='FAILED' WHERE id=?")) {
      stale.setString(1, "missing");
      assertThat(stale.executeUpdate()).isZero();
      var timers = new PersistentAgentScheduler(source, Clock.systemUTC());
      stale.setString(1, "timer-managed-old");
      assertThatThrownBy(stale::executeUpdate)
          .isInstanceOf(java.sql.SQLException.class)
          .hasMessageContaining("rei_schedule_writer");
      var claim = timers.claimDue().orElseThrow();
      assertThat(claim.task().action()).isEqualTo("dot-resume:1");
      timers.finish(claim, "COMPLETED", "ok");
      assertThat(
              raw.sql("SELECT status FROM agent_schedules WHERE id='timer-managed-old'")
                  .query(String.class)
                  .single())
          .isEqualTo("RUNNING");
      for (var table :
          java.util.List.of(
              "schedules",
              "schedule_history",
              "schedule_intervals",
              "schedule_crons",
              "schedule_events",
              "schedule_bindings",
              "schedule_firings")) {
        assertThatThrownBy(() -> raw.sql("DELETE FROM agent_" + table).update())
            .hasStackTraceContaining("rei_schedule_writer");
        assertThatThrownBy(() -> raw.sql("UPDATE agent_" + table + " SET id=id").update())
            .hasStackTraceContaining("rei_schedule_writer");
        assertThatThrownBy(() ->
                raw.sql("INSERT OR REPLACE INTO agent_" + table + " SELECT * FROM agent_" + table)
                    .update())
            .hasStackTraceContaining("rei_schedule_writer");
      }
    }
    var restored = dir.resolve("restored.db");
    java.nio.file.Files.copy(dir.resolve("timer.db"), restored);
    var again =
        new PersistentAgentScheduler(
            new DriverManagerDataSource("jdbc:sqlite:" + restored), Clock.systemUTC());
    assertThat(again.history("p", "timer-normal")).hasSize(2);
    assertThat(again.receipts.entry("p", "timer-managed-old").runId()).isEqualTo("run");
    raw.sql("DROP TRIGGER schedule_writer_schedules_UPDATE").update();
    assertThatThrownBy(() -> new PersistentAgentScheduler(source, Clock.systemUTC()))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void conflictingMigrationRollsBackAsOneUnit() {
    var source = new DriverManagerDataSource("jdbc:sqlite:" + dir.resolve("bad.db"));
    var raw = JdbcClient.create(source);
    raw.sql("CREATE TABLE sentinel(x)").update();
    raw.sql(
            "CREATE TRIGGER schedule_writer_schedules_UPDATE BEFORE UPDATE ON sentinel BEGIN SELECT 1; END")
        .update();
    assertThatThrownBy(() -> new PersistentAgentScheduler(source, Clock.systemUTC()))
        .isInstanceOf(RuntimeException.class);
    assertThat(
            raw.sql("SELECT count(*) FROM sqlite_schema WHERE name GLOB 'schedule_writer_*'")
                .query(Integer.class)
                .single())
        .isOne();
  }
}
