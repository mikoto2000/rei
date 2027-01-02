package dev.mikoto2000.rei.workflow;

/** Workflow の定義・承認・実行で利用者へ返す明示的なエラー。 */
public final class WorkflowException extends RuntimeException {
  private static final long serialVersionUID = 1L;
  private final String code;

  /** コードと表示用の詳細を持つ。 */
  public WorkflowException(String code, String detail) {
    super(detail == null || detail.isBlank() ? code : code + ": " + detail);
    this.code = code;
  }

  /** エラーコード。 */
  public String code() {
    return code;
  }
}
