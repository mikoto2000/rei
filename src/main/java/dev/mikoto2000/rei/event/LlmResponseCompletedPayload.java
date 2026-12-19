package dev.mikoto2000.rei.event;

import dev.mikoto2000.rei.modeloptions.LlmModelName;

/**
 * LLM からの回答受信完了。回答本文は Message イベントで扱う。
 *
 * @param requestId 要求の識別子
 * @param durationMs 継続時間ミリ秒
 * @param model 応答元が報告したモデル名。取得できない場合は UNKNOWN
 */
public record LlmResponseCompletedPayload(
    String requestId,
    long durationMs,
    Long firstResponseMillis,
    Integer promptTokens,
    Integer completionTokens,
    String model)
    implements AgentEventPayload {
  public LlmResponseCompletedPayload {
    model = LlmModelName.normalize(model);
  }

  public LlmResponseCompletedPayload(
      String requestId,
      long durationMs,
      Long firstResponseMillis,
      Integer promptTokens,
      Integer completionTokens) {
    this(
        requestId,
        durationMs,
        firstResponseMillis,
        promptTokens,
        completionTokens,
        LlmModelName.UNKNOWN);
  }

  public LlmResponseCompletedPayload(String requestId, long durationMs) {
    this(requestId, durationMs, null, null, null, LlmModelName.UNKNOWN);
  }
}
