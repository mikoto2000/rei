package dev.mikoto2000.rei.workflow;

import java.time.Instant;

/** 保存された検証済み手順書の定義案。 */
public record WorkflowDefinition(
    String id,
    String projectId,
    String sessionId,
    String title,
    String sourceJson,
    String status,
    String createdBy,
    Instant createdAt,
    Instant updatedAt,
    String approvedBy,
    Instant approvedAt) {
  /** 状態。 */
  public static final String PROPOSED = "PROPOSED";
  public static final String APPROVED = "APPROVED";
  public static final String REJECTED = "REJECTED";

  /** 受け取った情報からWorkflowDefinitionを作成する。 */
  public WorkflowDefinition {
    status = status == null ? PROPOSED : status;
  }
}
