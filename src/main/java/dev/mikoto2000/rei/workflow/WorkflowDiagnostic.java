package dev.mikoto2000.rei.workflow;

/** 手順書の検証で見つかった問題。位置は表示用の JSON パスで表す。 */
public record WorkflowDiagnostic(String path, String message) {
  /** 受け取った情報からWorkflowDiagnosticを作成する。 */
  public WorkflowDiagnostic {
    if (path == null || path.isBlank() || message == null || message.isBlank())
      throw new IllegalArgumentException("Diagnostic requires path and message");
  }
}
