package dev.mikoto2000.rei.event;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.mikoto2000.rei.toolcontract.FileResultBudgetExceededException.Diagnostic;

/**
 * Tool 呼び出しの失敗。
 *
 * @param toolCallId Tool 呼び出しの ID
 * @param toolName Tool 名
 * @param error エラー情報
 * @param fileResultBudget ファイル出力上限の診断（任意）
 */
public record ToolFailedPayload(
    String toolCallId,
    String toolName,
    ErrorInformation error,
    @JsonInclude(JsonInclude.Include.NON_NULL) Diagnostic fileResultBudget)
    implements AgentEventPayload {
  public ToolFailedPayload(String toolCallId, String toolName, ErrorInformation error) {
    this(toolCallId, toolName, error, null);
  }
}
