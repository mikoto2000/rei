package dev.mikoto2000.rei.workflow;

/** 手順書の工程の状態。 */
public enum WorkflowStepState {
  /** 未着手。依存待ちを含む。 */
  PENDING,
  /** 依存がすべて成功し、実行可能。 */
  READY,
  /** 実行の引受済み。 */
  RUNNING,
  /** 実行に成功。 */
  SUCCEEDED,
  /** 実行に失敗。 */
  FAILED,
  /** 失敗または停止により実行しない。 */
  NOT_RUN,
  /** 実行中に停止指示を受けた。 */
  CANCELLED
}
