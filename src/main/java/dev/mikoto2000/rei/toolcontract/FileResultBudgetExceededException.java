package dev.mikoto2000.rei.toolcontract;

import java.io.IOException;

/** Required file result data exceeds an enforced output limit. */
public final class FileResultBudgetExceededException extends IOException {
  @java.io.Serial private static final long serialVersionUID = 7108371609297714309L;

  public static final String CODE = "file_result_budget_exceeded";
  public static final String MESSAGE = "結果が出力上限を超えました。";
  public static final String LEGACY_RUN_MESSAGE =
      "検索・読み取り結果が出力上限を超えました。baseDir・includeGlob・検索語で対象を絞り、maxFiles・contextLinesを減らして再試行してください。";

  public enum Stage {
    READ_SYMBOL_BATCH,
    READ_SYMBOL,
    READ_SECTION,
    SEARCH_FILE,
    SEARCH_BATCH,
    FINAL_JSON
  }

  /** Measurements from the actual rejected JSON candidate. An unused axis has null values. */
  public record Diagnostic(
      Stage stage,
      int maxBytes,
      int bytes,
      Integer maxTokens,
      Integer estimatedTokens,
      int resultCount)
      implements java.io.Serializable {
    public String limit() {
      if (maxTokens != null && estimatedTokens > maxTokens) {
        return bytes > maxBytes ? "bytes_and_tokens" : "tokens";
      }
      return "bytes";
    }
  }

  private final Diagnostic diagnostic;

  public FileResultBudgetExceededException(Diagnostic diagnostic) {
    super(MESSAGE);
    this.diagnostic = java.util.Objects.requireNonNull(diagnostic);
  }

  public Diagnostic diagnostic() {
    return diagnostic;
  }
}
