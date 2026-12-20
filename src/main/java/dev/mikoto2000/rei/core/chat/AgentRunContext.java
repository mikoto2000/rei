package dev.mikoto2000.rei.core.chat;

import java.nio.file.Path;
import java.util.Objects;

/**
 * 会話の実行で受け渡すエージェント実行文脈を表す。
 *
 * <p>Identity and location are captured before dispatch, never resolved at completion.
 *
 * @param runId 実行の識別子
 * @param conversationId 会話の識別子
 * @param projectRoot 作業対象のルートディレクトリ
 * @param projectId 所属プロジェクトの識別子
 * @param requestSource 依頼を受け付けた入力元
 * @param mode 動作モード
 * @param voiceInput 音声入力からの依頼かどうか
 * @param responseStyle 会話の応答形式
 * @param toolScope 実行に固有のツール範囲
 */
public record AgentRunContext(
    String runId,
    String conversationId,
    Path projectRoot,
    String projectId,
    RequestSource requestSource,
    Mode mode,
    boolean voiceInput,
    ResponseStyle responseStyle,
    ToolScope toolScope)
    implements dev.mikoto2000.rei.tooldelivery.ReadingRun {
  /** An operation invoked by the running agent lacks the authority of a human Shell action. */
  public static boolean inExecutionScope() {
    return AgentRunScope.current() != null;
  }

  @Override
  public String sourceName() {
    return requestSource.name();
  }

  @Override
  public String modeName() {
    return mode.name();
  }

  public AgentRunContext(
      String runId,
      String conversationId,
      Path projectRoot,
      String projectId,
      RequestSource requestSource,
      Mode mode,
      boolean voiceInput,
      ResponseStyle responseStyle) {
    this(
        runId,
        conversationId,
        projectRoot,
        projectId,
        requestSource,
        mode,
        voiceInput,
        responseStyle,
        ToolScope.STANDARD);
  }

  /** 会話の実行を利用するため、指定を補って共通の初期化へ引き渡す。 */
  public AgentRunContext(
      String runId,
      String conversationId,
      Path projectRoot,
      String projectId,
      RequestSource source,
      Mode mode,
      boolean voiceInput) {
    this(
        runId,
        conversationId,
        projectRoot,
        projectId,
        source,
        mode,
        voiceInput,
        ResponseStyle.NORMAL);
  }

  /**
   * 会話の実行を利用するため、指定を補って共通の初期化へ引き渡す。
   *
   * <p>Speech provenance adds recognition safety; RequestSource remains the caller's execution
   * authority.
   */
  public AgentRunContext(
      String runId,
      String conversationId,
      Path projectRoot,
      String projectId,
      RequestSource requestSource,
      Mode mode) {
    this(runId, conversationId, projectRoot, projectId, requestSource, mode, false);
  }

  /** 後続の処理が参照できるよう、音声入力からの依頼かどうかとして扱う。 */
  public AgentRunContext asVoiceInput() {
    return new AgentRunContext(
        runId,
        conversationId,
        projectRoot,
        projectId,
        requestSource,
        mode,
        true,
        responseStyle,
        toolScope);
  }

  /** Preparation never silently acquires a writable mode. */
  public AgentRunContext asReadOnly() {
    return new AgentRunContext(
        runId,
        conversationId,
        projectRoot,
        projectId,
        requestSource,
        Mode.READ_ONLY,
        voiceInput,
        responseStyle,
        toolScope);
  }

  public AgentRunContext withToolScope(ToolScope scope) {
    return new AgentRunContext(
        runId,
        conversationId,
        projectRoot,
        projectId,
        requestSource,
        mode,
        voiceInput,
        responseStyle,
        scope);
  }

  public boolean isAutonomousDraft() {
    return toolScope == ToolScope.DRAFT_CONTEXT_ONLY || toolScope == ToolScope.DRAFT_WITH_WEB_SEARCH;
  }

  public enum ToolScope {
    STANDARD,
    DRAFT_WITH_WEB_SEARCH,
    DRAFT_CONTEXT_ONLY;

    public boolean permits(String tool) {
      return this == STANDARD
          || this == DRAFT_WITH_WEB_SEARCH
          || switch (tool) {
            case "activitySummary", "activityWorkInferences", "today", "now" -> true;
            default -> false;
          };
    }
  }

  /** 会話の実行における依頼を受け付けた入力元の選択肢。 */
  public enum RequestSource {
    /** シェル。 */
    SHELL,
    /** Web経由の入力または調査に使う窓口。 */
    WEB,
    /** MCP経由の入力。 */
    MCP
  }

  /** 会話の実行における動作モードの選択肢。 */
  public enum Mode {
    /** 排他。 */
    EXCLUSIVE,
    /** 参照専用。 */
    READ_ONLY,
    /** 会話。 */
    CONVERSATION
  }

  /** 会話の実行を利用するため、指定を補って共通の初期化へ引き渡す。 */
  public AgentRunContext(
      String runId,
      String conversationId,
      Path projectRoot,
      String projectId,
      RequestSource requestSource) {
    this(runId, conversationId, projectRoot, projectId, requestSource, Mode.EXCLUSIVE);
  }

  /** 会話の実行を利用するため、指定を補って共通の初期化へ引き渡す。 */
  public AgentRunContext(String runId, String conversationId, Path projectRoot, String projectId) {
    this(runId, conversationId, projectRoot, projectId, RequestSource.SHELL);
  }

  /** 会話の実行を利用するため、指定を補って共通の初期化へ引き渡す。 */
  public AgentRunContext(String runId, String conversationId, Path projectRoot) {
    this(runId, conversationId, projectRoot, null);
  }

  /** 会話の実行を利用するため、指定を補って共通の初期化へ引き渡す。 */
  public AgentRunContext(
      String runId,
      dev.mikoto2000.rei.core.project.ProjectContext project,
      String logicalConversation) {
    this(runId, project.conversationId(logicalConversation), project.root(), project.id());
  }

  /** 受け取った情報からAgentRunContextを作成する。 */
  public AgentRunContext {
    Objects.requireNonNull(runId);
    Objects.requireNonNull(conversationId);
    Objects.requireNonNull(requestSource);
    if (responseStyle == null) responseStyle = ResponseStyle.NORMAL;
    if (toolScope == null) toolScope = ToolScope.STANDARD;
    if (mode == null) mode = Mode.EXCLUSIVE; // Legacy persisted ownership records have no mode.
    projectRoot = Objects.requireNonNull(projectRoot).toAbsolutePath().normalize();
  }
}
