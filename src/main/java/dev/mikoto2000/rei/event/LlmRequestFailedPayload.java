package dev.mikoto2000.rei.event;

import dev.mikoto2000.rei.modeloptions.LlmModelName;

/**
 * 実行状況の通知で受け渡す言語モデル要求失敗通知内容を表す。
 *
 * @param requestId 要求の識別子
 * @param durationMs 継続時間ミリ秒
 * @param error エラー
 * @param model 部分応答で報告されたモデル名。取得できない場合は UNKNOWN
 */
public record LlmRequestFailedPayload(
    String requestId, long durationMs, ErrorInformation error, String model)
    implements AgentEventPayload {
  public LlmRequestFailedPayload {
    model = LlmModelName.normalize(model);
  }

  public LlmRequestFailedPayload(String requestId, long durationMs, ErrorInformation error) {
    this(requestId, durationMs, error, LlmModelName.UNKNOWN);
  }
}
