package dev.mikoto2000.rei.core;

import dev.mikoto2000.rei.core.contextbudget.TokenEstimator;
import dev.mikoto2000.rei.toolcontract.FileResultBudgetExceededException;
import dev.mikoto2000.rei.toolcontract.FileResultBudgetExceededException.Axis;
import dev.mikoto2000.rei.toolcontract.FileResultBudgetExceededException.Diagnostic;
import dev.mikoto2000.rei.toolcontract.FileResultBudgetExceededException.Limit;
import dev.mikoto2000.rei.toolcontract.FileResultBudgetExceededException.Stage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.function.UnaryOperator;

/**
 * ファイル結果の使用量と上限を管理する。
 *
 * <p>Tool output selection only; actual model usage remains owned by ModelCallBudget.
 */
final class FileResultBudget {
  /** 保存や受け渡しに用いるデータ形式の変換。 */
  private static final com.fasterxml.jackson.databind.ObjectMapper JSON =
      new com.fasterxml.jackson.databind.ObjectMapper();

  /** トークン数。 */
  private static final TokenEstimator TOKENS = TokenEstimator.conservative();

  /** 共通の実行基盤において、fitsに該当するか判定する。 */
  static boolean fits(Object value, int bytes, int tokens) throws IOException {
    return exceeded(value, bytes, tokens) == null;
  }

  static Limit exceeded(Object value, int bytes, int tokens) throws IOException {
    byte[] encoded = encoded(value);
    if (encoded.length > bytes) return new Limit(Axis.JSON_BYTES, bytes, encoded.length);
    if (tokens == Integer.MAX_VALUE) return null;
    int measured = TOKENS.text(new String(encoded, StandardCharsets.UTF_8));
    return measured > tokens ? new Limit(Axis.CONSERVATIVE_TOKENS, tokens, measured) : null;
  }

  static byte[] encoded(Object value) throws IOException {
    return JSON.writeValueAsBytes(value);
  }

  /** Return the measurements of a candidate only when an enforced limit is exceeded. */
  static Diagnostic rejection(Object value, int bytes, int tokens, Stage stage, int resultCount)
      throws IOException {
    byte[] encoded = encoded(value);
    int estimated = TOKENS.text(new String(encoded, StandardCharsets.UTF_8));
    return encoded.length > bytes || estimated > tokens
        ? new Diagnostic(stage, bytes, encoded.length, tokens, estimated, resultCount)
        : null;
  }

  static void require(Object value, int bytes, int tokens, Stage stage, int resultCount)
      throws IOException {
    var rejected = rejection(value, bytes, tokens, stage, resultCount);
    if (rejected != null) throw new FileResultBudgetExceededException(rejected);
  }

  /** Try the existing reductions and keep the last measurement used to reject a candidate. */
  static <T> T fit(T value, int bytes, int tokens, Stage stage, UnaryOperator<T> smaller)
      throws IOException {
    Diagnostic rejected = null;
    for (int attempt = 0; attempt < 128; attempt++) {
      rejected = rejection(value, bytes, tokens, stage, 1);
      if (rejected == null) return value;
      T next = smaller.apply(value);
      if (next.equals(value)) break;
      value = next;
    }
    throw new FileResultBudgetExceededException(rejected);
  }

  /** 共通の実行基盤で用いるhalfを返す。 */
  static String half(String value) {
    int end = value.length() / 2;
    if (end > 0 && Character.isLowSurrogate(value.charAt(end))) end--;
    return value.substring(0, end);
  }
}
