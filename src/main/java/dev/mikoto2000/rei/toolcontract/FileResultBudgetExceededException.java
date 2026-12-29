package dev.mikoto2000.rei.toolcontract;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.mikoto2000.rei.tooldelivery.FileReadContext.BudgetLimit;
import java.io.IOException;
import java.util.Objects;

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
    READ_PAGE,
    SEARCH_FILE,
    SEARCH_BATCH,
    FINAL_JSON
  }

  public enum Axis {
    SOURCE_BYTES,
    JSON_BYTES,
    CONSERVATIVE_TOKENS,
    DELIVERY_TOKENS
  }

  /** The first failed limit for a measured candidate page. Contains no source text. */
  public record Limit(Axis axis, int limit, int measured)
      implements BudgetLimit, java.io.Serializable {}

  /** When the pager only reports the first failing axis, other measurements are absent. */
  public record Diagnostic(
      Stage stage,
      Integer maxBytes,
      Integer bytes,
      Integer maxTokens,
      Integer estimatedTokens,
      int resultCount,
      @JsonInclude(JsonInclude.Include.NON_NULL) Axis axis)
      implements java.io.Serializable {
    public Diagnostic(
        Stage stage,
        Integer maxBytes,
        Integer bytes,
        Integer maxTokens,
        Integer estimatedTokens,
        int resultCount) {
      this(stage, maxBytes, bytes, maxTokens, estimatedTokens, resultCount, null);
    }

    public String limit() {
      if (maxTokens != null && estimatedTokens > maxTokens) {
        return maxBytes != null && bytes > maxBytes ? "bytes_and_tokens" : "tokens";
      }
      return "bytes";
    }
  }

  private final Limit exceeded;
  private final Diagnostic diagnostic;

  public FileResultBudgetExceededException(Diagnostic diagnostic) {
    super(MESSAGE);
    this.exceeded = null;
    this.diagnostic = Objects.requireNonNull(diagnostic);
  }

  public FileResultBudgetExceededException() {
    this((Limit) null);
  }

  public FileResultBudgetExceededException(Limit exceeded) {
    this(exceeded, null);
  }

  public FileResultBudgetExceededException(Limit exceeded, int resultCount) {
    this(
        exceeded,
        switch (exceeded.axis()) {
          case SOURCE_BYTES, JSON_BYTES ->
              new Diagnostic(
                  Stage.READ_PAGE,
                  exceeded.limit(),
                  exceeded.measured(),
                  null,
                  null,
                  resultCount,
                  exceeded.axis());
          case CONSERVATIVE_TOKENS, DELIVERY_TOKENS ->
              new Diagnostic(
                  Stage.READ_PAGE,
                  null,
                  null,
                  exceeded.limit(),
                  exceeded.measured(),
                  resultCount,
                  exceeded.axis());
        });
  }

  private FileResultBudgetExceededException(Limit exceeded, Diagnostic diagnostic) {
    super(
        exceeded == null
            ? "File result metadata exceeds byte/token budget; narrow the request or increase its budget"
            : "File result exceeds "
                + exceeded.axis()
                + " limit "
                + exceeded.limit()
                + " (measured "
                + exceeded.measured()
                + ")");
    this.exceeded = exceeded;
    this.diagnostic = diagnostic;
  }

  public Limit exceeded() {
    return exceeded;
  }

  public Diagnostic diagnostic() {
    return diagnostic;
  }
}
