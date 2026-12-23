package dev.mikoto2000.rei.externalagent;

import java.util.List;
import java.util.Set;

/**
 * 外部エージェントへの委譲で受け渡す受け入れ条件評価を表す。
 *
 * <p>Criterion evidence is bound to one receipt/specification/patch; model success is never proof.
 *
 * @param criterionId 判断基準識別子
 * @param status 状態
 * @param evidence 根拠
 * @param explanation 説明
 * @param evaluator 評価の判断
 * @param evaluatedPatchSha256 評価済み変更差分内容の同一性を照合するSHA-256ハッシュ
 */
public record AcceptanceEvaluation(
    String criterionId,
    String status,
    List<String> evidence,
    String explanation,
    String evaluator,
    String evaluatedPatchSha256) {
  /** 受け取った情報からAcceptanceEvaluationを作成する。 */
  public AcceptanceEvaluation {
    if (!Set.of("VERIFIED", "FAILED", "NOT_VERIFIED").contains(status))
      throw new IllegalArgumentException("Invalid acceptance status");
    evidence = List.copyOf(evidence);
  }
}
