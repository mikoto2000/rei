package dev.mikoto2000.rei.workflow;

import java.time.Instant;
import java.util.List;

/** Workflow の実行記録。 */
public record WorkflowRun(
    String id,
    String definitionId,
    String projectId,
    String sessionId,
    String title,
    String sourceJson,
    String status,
    String runId,
    String ownerRunId,
    String planHash,
    String checkpointJson,
    int attemptCount,
    Instant createdAt,
    Instant updatedAt,
    Instant completedAt,
    List<StepResult> steps) {
  /** 受け取った情報からWorkflowRunを作成する。 */
  public WorkflowRun {
    steps = steps == null ? List.of() : List.copyOf(steps);
  }

  /** 実行状態。 */
  public enum Status {
    PENDING,
    RUNNING,
    SUCCEEDED,
    FAILED,
    CANCELLED,
    WAITING_APPROVAL
  }

  /** 工程結果。 */
  public record StepResult(
      String stepId,
      String state,
      String assigneeKind,
      String assigneeLabel,
      String output,
      String detail,
      int attempts,
      Instant startedAt,
      Instant completedAt,
      String teamRunId,
      String subAgentRunId) {}
}
