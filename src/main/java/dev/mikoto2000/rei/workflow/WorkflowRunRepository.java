package dev.mikoto2000.rei.workflow;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Workflow の実行記録と工程結果を保存・取得する。 */
@Repository
public final class WorkflowRunRepository {
  private final JdbcClient db;
  private final Clock clock;

  /** 指定された共有 SQLite データソースに接続する。 */
  public WorkflowRunRepository(
      @Qualifier("memoryConsolidationDataSource") DataSource source, Clock clock) {
    this.db = JdbcClient.create(source);
    this.clock = clock;
    db.sql(
            "CREATE TABLE IF NOT EXISTS workflow_runs(id TEXT PRIMARY KEY,definition TEXT NOT NULL,project TEXT NOT NULL,session TEXT NOT NULL,title TEXT NOT NULL,source TEXT NOT NULL,status TEXT NOT NULL,run TEXT NOT NULL,owner_run TEXT,plan_hash TEXT,checkpoint TEXT,attempts INTEGER NOT NULL DEFAULT 0,created INTEGER NOT NULL,updated INTEGER NOT NULL,completed INTEGER)")
        .update();
    db.sql(
            "CREATE TABLE IF NOT EXISTS workflow_step_results(run TEXT NOT NULL,step TEXT NOT NULL,state TEXT NOT NULL,kind TEXT,label TEXT,output TEXT,detail TEXT,attempts INTEGER NOT NULL DEFAULT 0,started INTEGER,completed INTEGER,team_run TEXT,sub_run TEXT,PRIMARY KEY(run,step))")
        .update();
    db.sql(
            "CREATE INDEX IF NOT EXISTS workflow_runs_scope ON workflow_runs(project,session,updated)")
        .update();
  }

  /** 実行を登録する。 */
  public WorkflowRun create(WorkflowDefinition definition, String title, String runId, String planHash) {
    var id = UUID.randomUUID().toString();
    long now = clock.millis();
    db.sql(
            "INSERT INTO workflow_runs(id,definition,project,session,title,source,status,run,plan_hash,attempts,created,updated) VALUES(?,?,?,?,?,?,?,?,?,?,?,?)")
        .params(
            id,
            definition.id(),
            definition.projectId(),
            definition.sessionId() == null ? "" : definition.sessionId(),
            title,
            definition.sourceJson(),
            WorkflowRun.Status.PENDING.name(),
            runId,
            planHash,
            0,
            now,
            now)
        .update();
    return get(id).orElseThrow();
  }

  /** 状態を更新する。 */
  public void updateStatus(
      String id, WorkflowRun.Status status, String ownerRunId, String checkpointJson, Integer attempts, boolean completed) {
    long now = clock.millis();
    db.sql(
            "UPDATE workflow_runs SET status=?,owner_run=?,checkpoint=?,attempts=?,updated=?,completed=? WHERE id=?")
        .params(
            status.name(),
            ownerRunId,
            checkpointJson,
            toInt(attempts),
            now,
            completed ? now : null,
            id)
        .update();
  }

  /** 工程結果を保存する。 */
  public void saveStep(String runId, WorkflowRun.StepResult result) {
    long start = result.startedAt() == null ? 0 : result.startedAt().toEpochMilli();
    long end = result.completedAt() == null ? 0 : result.completedAt().toEpochMilli();
    db.sql(
            "INSERT INTO workflow_step_results(run,step,state,kind,label,output,detail,attempts,started,completed,team_run,sub_run) VALUES(?,?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT(run,step) DO UPDATE SET state=excluded.state,kind=excluded.kind,label=excluded.label,output=excluded.output,detail=excluded.detail,attempts=excluded.attempts,started=excluded.started,completed=excluded.completed,team_run=excluded.team_run,sub_run=excluded.sub_run")
        .params(
            runId,
            result.stepId(),
            result.state(),
            result.assigneeKind(),
            result.assigneeLabel(),
            result.output(),
            result.detail(),
            result.attempts(),
            start == 0 ? null : start,
            end == 0 ? null : end,
            result.teamRunId(),
            result.subAgentRunId())
        .update();
  }

  private static int toInt(Integer value) {
    return value == null ? 0 : value;
  }

  /** ID で検索する。 */
  public Optional<WorkflowRun> get(String id) {
    var row =
        db.sql("SELECT * FROM workflow_runs WHERE id=?")
            .param(id)
            .query((rs, n) -> new RowData(
                    rs.getString("id"),
                    rs.getString("definition"),
                    rs.getString("project"),
                    rs.getString("session"),
                    rs.getString("title"),
                    rs.getString("source"),
                    rs.getString("status"),
                    rs.getString("run"),
                    rs.getString("owner_run"),
                    rs.getString("plan_hash"),
                    rs.getString("checkpoint"),
                    rs.getInt("attempts"),
                    Instant.ofEpochMilli(rs.getLong("created")),
                    Instant.ofEpochMilli(rs.getLong("updated")),
                    rs.getObject("completed") == null ? null : Instant.ofEpochMilli(rs.getLong("completed"))))
            .optional();
    return row.map(this::toRun);
  }

  private WorkflowRun toRun(RowData row) {
    return new WorkflowRun(
        row.id(),
        row.definition(),
        row.project(),
        row.session().isEmpty() ? null : row.session(),
        row.title(),
        row.source(),
        row.status(),
        row.run(),
        row.ownerRun(),
        row.planHash(),
        row.checkpoint(),
        row.attempts(),
        row.created(),
        row.updated(),
        row.completed(),
        steps(row.id()));
  }

  private List<WorkflowRun.StepResult> steps(String runId) {
    return db.sql("SELECT * FROM workflow_step_results WHERE run=? ORDER BY step")
        .param(runId)
        .query((rs, n) -> {
          Object started = rs.getObject("started");
          Object completed = rs.getObject("completed");
          return new WorkflowRun.StepResult(
              rs.getString("step"),
              rs.getString("state"),
              rs.getString("kind"),
              rs.getString("label"),
              rs.getString("output"),
              rs.getString("detail"),
              rs.getInt("attempts"),
              started == null ? null : Instant.ofEpochMilli(rs.getLong("started")),
              completed == null ? null : Instant.ofEpochMilli(rs.getLong("completed")),
              rs.getString("team_run"),
              rs.getString("sub_run"));
        })
        .list();
  }

  /** プロジェクトと会話の範囲で一覧にする。 */
  public List<WorkflowRun> list(String projectId, String sessionId) {
    return db.sql(
            "SELECT id FROM workflow_runs WHERE project=? AND (?='' OR session=?) ORDER BY created DESC LIMIT 100")
        .params(projectId, sessionId == null ? "" : sessionId, sessionId == null ? "" : sessionId)
        .query(String.class)
        .list()
        .stream()
        .map(this::get)
        .flatMap(Optional::stream)
        .toList();
  }

  private record RowData(
      String id,
      String definition,
      String project,
      String session,
      String title,
      String source,
      String status,
      String run,
      String ownerRun,
      String planHash,
      String checkpoint,
      int attempts,
      Instant created,
      Instant updated,
      Instant completed) {}
}
