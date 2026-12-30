package dev.mikoto2000.rei.event;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.mikoto2000.rei.persistence.ToolOutcomeEvidence.Terminal;
import java.time.Instant;

/**
 * Agent Event の共通 Envelope。
 *
 * <p>すべてのイベントが共通して持つ属性を表す。append-only な「発生した事実」として扱う。
 *
 * @param id イベント自体を一意に識別する ID
 * @param sequence イベントの正規の発生順序を表す単調増加番号
 * @param timestamp イベント発生日時
 * @param type イベント種別
 * @param version イベント schema version（v1 では 1）
 * @param sessionId 会話・セッション単位の識別子
 * @param turnId ユーザー入力 1 回に対応する turn の識別子
 * @param runId Agent Loop の一回の実行単位
 * @param correlationId 一連のイベントを関連付ける ID
 * @param parentEventId 親イベントの ID（任意）
 * @param payload イベント種別ごとのデータ
 * @param projectId 所属プロジェクトの識別子
 * @param autonomousDraft Bluesky のドラフト生成に伴うイベントかどうか
 */
public record AgentEvent(
    String id,
    long sequence,
    Instant timestamp,
    AgentEventType type,
    int version,
    String sessionId,
    String turnId,
    String runId,
    String correlationId,
    String parentEventId,
    AgentEventPayload payload,
    String projectId,
    @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean autonomousDraft) {

  public AgentEvent(
      String id,
      long sequence,
      Instant timestamp,
      AgentEventType type,
      int version,
      String sessionId,
      String turnId,
      String runId,
      String correlationId,
      String parentEventId,
      AgentEventPayload payload,
      String projectId) {
    this(
        id,
        sequence,
        timestamp,
        type,
        version,
        sessionId,
        turnId,
        runId,
        correlationId,
        parentEventId,
        payload,
        projectId,
        false);
  }

  /** 実行状況の通知を利用するため、指定を補って共通の初期化へ引き渡す。 */
  public AgentEvent(
      String id,
      long sequence,
      Instant timestamp,
      AgentEventType type,
      int version,
      String sessionId,
      String turnId,
      String runId,
      String correlationId,
      String parentEventId,
      AgentEventPayload payload) {
    this(
        id,
        sequence,
        timestamp,
        type,
        version,
        sessionId,
        turnId,
        runId,
        correlationId,
        parentEventId,
        payload,
        null);
  }

  /** 指定された所有権を反映した情報を作成する。 */
  public AgentEvent withOwnership(dev.mikoto2000.rei.core.chat.AgentRunContext context) {
    if (context == null) return this;
    boolean conversation = !context.conversationId().isEmpty();
    return new AgentEvent(
        id,
        sequence,
        timestamp,
        type,
        version,
        conversation ? context.conversationId() : null,
        conversation ? context.runId() : null,
        runId == null ? context.runId() : runId,
        correlationId,
        parentEventId,
        payload,
        context.projectId(),
        autonomousDraft || context.autonomousDraft());
  }

  /** 指定された実行所有権を反映した情報を作成する。 */
  public AgentEvent withExecutionOwnership(
      dev.mikoto2000.rei.core.execution.ActiveExecution execution) {
    if (execution == null) return this;
    return new AgentEvent(
        id,
        sequence,
        timestamp,
        type,
        version,
        execution.conversationId(),
        turnId,
        execution.id(),
        correlationId,
        parentEventId,
        payload,
        execution.projectId(),
        autonomousDraft);
  }

  /** 受け取った情報からAgentEventを作成する。 */
  public AgentEvent {
    if (id == null || id.isBlank()) {
      throw new IllegalArgumentException("id must not be blank");
    }
    if (timestamp == null) {
      throw new IllegalArgumentException("timestamp must not be null");
    }
    if (type == null) {
      throw new IllegalArgumentException("type must not be null");
    }
    if (version <= 0) {
      throw new IllegalArgumentException("version must be positive");
    }
  }

  /** Interpret terminal tool evidence identically in the live and recovered checkpoint paths. */
  public Terminal terminalToolOutcome() {
    if (type == AgentEventType.TOOL_COMPLETED && payload instanceof ToolCompletedPayload p)
      return new Terminal(id, runId, p.toolCallId(), p.toolName(), false, p.resultSummary());
    if (type == AgentEventType.TOOL_FAILED
        && payload instanceof ToolFailedPayload p
        && p.error() != null)
      return new Terminal(id, runId, p.toolCallId(), p.toolName(), true, p.error().message());
    throw new IllegalArgumentException("Expected a terminal tool event");
  }

  /** Returns the omitted tool-call count for a checkpoint protocol repair event. */
  public int checkpointRepairOmittedToolCalls() {
    return ((CheckpointProtocolRepairedPayload) payload).omittedToolCalls();
  }

  /** Chat also reports cancellation through its legacy Run failure event. */
  public boolean representsRunCancellation() {
    return type == AgentEventType.AGENT_RUN_CANCELLED
        || type == AgentEventType.AGENT_RUN_FAILED
            && payload instanceof AgentRunFailedPayload failed
            && failed.error() != null
            && "cancelled".equals(failed.error().code());
  }

  /** sessionId と turnId を設定した複製を返す。 */
  public AgentEvent withContext(String sessionId, String turnId) {
    return new AgentEvent(
        id,
        sequence,
        timestamp,
        type,
        version,
        sessionId,
        turnId,
        runId,
        correlationId,
        parentEventId,
        payload,
        projectId,
        autonomousDraft);
  }

  AgentEvent withSequence(long sequence) {
    return new AgentEvent(
        id,
        sequence,
        timestamp,
        type,
        version,
        sessionId,
        turnId,
        runId,
        correlationId,
        parentEventId,
        payload,
        projectId,
        autonomousDraft);
  }
}
