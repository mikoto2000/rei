package dev.mikoto2000.rei.toolcontract;

import dev.mikoto2000.rei.tooldelivery.FileReadContext.BudgetLimit;
import java.io.IOException;

/** A bounded file result cannot retain its required metadata; the caller may narrow the request. */
public final class FileResultBudgetExceededException extends IOException {
  @java.io.Serial private static final long serialVersionUID = 7108371609297714309L;

  public static final String CODE = "file_result_budget_exceeded";
  public static final String MESSAGE =
      "検索・読み取り結果が出力上限を超えました。baseDir・includeGlob・検索語で対象を絞り、maxFiles・contextLinesを減らして再試行してください。";

  public enum Axis {
    SOURCE_BYTES,
    JSON_BYTES,
    CONSERVATIVE_TOKENS,
    DELIVERY_TOKENS
  }

  /** The first failed limit for a measured candidate page. Contains no source text. */
  public record Limit(Axis axis, int limit, int measured)
      implements BudgetLimit, java.io.Serializable {}

  private final Limit exceeded;

  public FileResultBudgetExceededException() {
    this(null);
  }

  public FileResultBudgetExceededException(Limit exceeded) {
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
  }

  public Limit exceeded() {
    return exceeded;
  }
}
