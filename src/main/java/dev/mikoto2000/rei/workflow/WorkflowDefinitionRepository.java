package dev.mikoto2000.rei.workflow;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Workflow の定義案を保存・取得する。 */
@Repository
public final class WorkflowDefinitionRepository {
  private final JdbcClient db;
  private final Clock clock;

  /** 指定された共有 SQLite データソースに接続する。 */
  public WorkflowDefinitionRepository(
      @Qualifier("memoryConsolidationDataSource") DataSource source, Clock clock) {
    this.db = JdbcClient.create(source);
    this.clock = clock;
    db.sql(
            "CREATE TABLE IF NOT EXISTS workflow_definitions(id TEXT PRIMARY KEY,project TEXT NOT NULL,session TEXT NOT NULL,title TEXT NOT NULL,source TEXT NOT NULL,status TEXT NOT NULL,created_by TEXT NOT NULL,created INTEGER NOT NULL,updated INTEGER NOT NULL,approved_by TEXT,approved INTEGER)")
        .update();
    db.sql(
            "CREATE INDEX IF NOT EXISTS workflow_definitions_scope ON workflow_definitions(project,status,updated)")
        .update();
  }

  private static final org.springframework.jdbc.core.RowMapper<WorkflowDefinition> ROW =
      (rs, n) -> new WorkflowDefinition(
          rs.getString("id"),
          rs.getString("project"),
          rs.getString("session").isEmpty() ? null : rs.getString("session"),
          rs.getString("title"),
          rs.getString("source"),
          rs.getString("status"),
          rs.getString("created_by"),
          Instant.ofEpochMilli(rs.getLong("created")),
          Instant.ofEpochMilli(rs.getLong("updated")),
          rs.getString("approved_by"),
          rs.getObject("approved") == null ? null : Instant.ofEpochMilli(rs.getLong("approved")));

  /** 検証済みの定義案を保存する。 */
  public WorkflowDefinition create(
      String projectId, String sessionId, String title, String source, String createdBy) {
    var id = UUID.randomUUID().toString();
    long now = clock.millis();
    db.sql(
            "INSERT INTO workflow_definitions(id,project,session,title,source,status,created_by,created,updated) VALUES(?,?,?,?,?,?,?,?,?)")
        .params(
            id,
            projectId,
            sessionId == null ? "" : sessionId,
            title,
            source,
            WorkflowDefinition.PROPOSED,
            createdBy,
            now,
            now)
        .update();
    return get(id).orElseThrow();
  }

  /** 定義案を承認する。 */
  public WorkflowDefinition approve(String id, String approvedBy) {
    long now = clock.millis();
    int updated =
        db.sql(
                "UPDATE workflow_definitions SET status=?,approved_by=?,approved=?,updated=? WHERE id=? AND status=?")
            .params(WorkflowDefinition.APPROVED, approvedBy, now, now, id, WorkflowDefinition.PROPOSED)
            .update();
    if (updated != 1)
      throw new IllegalStateException("Workflow definition is not awaiting approval");
    return get(id).orElseThrow();
  }

  /** 定義案を却下する。 */
  public WorkflowDefinition reject(String id, String rejectedBy) {
    long now = clock.millis();
    int updated =
        db.sql("UPDATE workflow_definitions SET status=?,updated=? WHERE id=? AND status=?")
            .params(WorkflowDefinition.REJECTED, now, id, WorkflowDefinition.PROPOSED)
            .update();
    if (updated != 1)
      throw new IllegalStateException("Workflow definition is not awaiting approval");
    return get(id).orElseThrow();
  }

  /** ID で検索する。 */
  public Optional<WorkflowDefinition> get(String id) {
    return db.sql("SELECT * FROM workflow_definitions WHERE id=?")
        .param(id)
        .query(ROW)
        .optional();
  }

  /** プロジェクトと会話の範囲で一覧にする。 */
  public java.util.List<WorkflowDefinition> list(String projectId, String sessionId) {
    return db.sql(
            "SELECT * FROM workflow_definitions WHERE project=? AND (?='' OR session=?) ORDER BY updated DESC LIMIT 100")
        .params(projectId, sessionId == null ? "" : sessionId, sessionId == null ? "" : sessionId)
        .query(ROW)
        .list();
  }
}
