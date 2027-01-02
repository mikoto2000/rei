package dev.mikoto2000.rei.workflow;

import java.util.List;

/** 検証済みの手順書。JSON の構造をそのまま表す。 */
public record WorkflowPlan(
    String schemaVersion,
    String title,
    String description,
    List<Step> steps) {
  /** 受け取った情報からWorkflowPlanを作成する。 */
  public WorkflowPlan {
    steps = steps == null ? List.of() : List.copyOf(steps);
  }

  /** 手順書の工程。 */
  public record Step(
      String id,
      String title,
      String description,
      List<String> dependsOn,
      List<Input> inputs,
      List<Output> outputs,
      Assignee assignee) {
    /** 受け取った情報からStepを作成する。 */
    public Step {
      dependsOn = dependsOn == null ? List.of() : List.copyOf(dependsOn);
      inputs = inputs == null ? List.of() : List.copyOf(inputs);
      outputs = outputs == null ? List.of() : List.copyOf(outputs);
    }
  }

  /** 工程の入力。誰のどの出力を使うかを表す。 */
  public record Input(String id, String description, Source from) {}

  /** 入力の参照元。 */
  public record Source(String stepId, String outputId) {}

  /** 工程の出力。 */
  public record Output(String id, String description) {}

  /** 担当の表示。Agent / Team の登録とは接続しない。 */
  public record Assignee(Kind kind, String label) {
    /** 担当の種別。 */
    public enum Kind {
      AGENT,
      TEAM
    }
  }
}
