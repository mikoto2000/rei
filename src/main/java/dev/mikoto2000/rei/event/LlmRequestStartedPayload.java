package dev.mikoto2000.rei.event;

import dev.mikoto2000.rei.modeloptions.LlmModelName;

/**
 * LLM への依頼送信開始。プロンプト本文は機密情報保護のため保持しない。
 *
 * @param requestId 要求の識別子
 * @param feature 機能
 * @param requestedModel 要求に指定したモデル名。取得できない場合は UNKNOWN
 */
public record LlmRequestStartedPayload(String requestId, String feature, String requestedModel)
    implements AgentEventPayload {
  public LlmRequestStartedPayload {
    requestedModel = LlmModelName.normalize(requestedModel);
  }

  public LlmRequestStartedPayload(String requestId, String feature) {
    this(requestId, feature, LlmModelName.UNKNOWN);
  }
}
