package dev.mikoto2000.rei.toolcontract;

import dev.mikoto2000.rei.toolcontract.FileResultBudgetExceededException.Diagnostic;
import java.util.List;
import tools.jackson.databind.json.JsonMapper;

/** Shared, bounded error text for local read and search tools. */
public enum FileResultFailure {
  READ("readMultiFile", "件数・行範囲を減らすか、シンボルを限定してください。"),
  SKILL("readSkillResource", "同じスキル内で件数・行範囲を減らしてください。"),
  SEARCH("searchAndRead", "検索語を絞り、maxFiles・contextLinesを減らしてください。"),
  GREP("grepMultiQuery", "検索対象・検索語を絞るか、maxMatchesを減らしてください。"),
  PAGE("searchFilePage", "対象・検索語を絞り、カーソルなしで検索してください。");

  private final String tool;
  private final String guidance;

  private static final String LEGACY_LIMIT = "unknown";
  private static final String LEGACY_SEARCH_RESULT =
      """
      {"success":false,"error":"file_result_budget_exceeded","message":"%s","guidance":"検索結果は取得できていません。同じ条件を繰り返さず、baseDir・includeGlob・検索語を絞り、maxFiles・contextLinesを減らして再試行してください。既知のパスはreadMultiFileで確認できます。"}
      """
          .stripTrailing()
          .formatted(FileResultBudgetExceededException.LEGACY_RUN_MESSAGE);

  FileResultFailure(String tool, String guidance) {
    this.tool = tool;
    this.guidance = guidance;
  }

  public static FileResultFailure forTool(String tool) {
    return switch (tool) {
      case "readMultiFile" -> READ;
      case "readSkillResource" -> SKILL;
      case "searchAndRead" -> SEARCH;
      case "grepMultiQuery" -> GREP;
      case "searchFilePage" -> PAGE;
      case null, default -> null;
    };
  }

  public String result(Diagnostic diagnostic) {
    return diagnostic == null ? legacySearchResult() : result(diagnostic.limit());
  }

  /** 旧検索の詳細計測がない上限エラーには、既存の失敗結果を使う。 */
  private String legacySearchResult() {
    return switch (this) {
      case SEARCH, GREP, PAGE -> LEGACY_SEARCH_RESULT;
      case READ, SKILL -> null;
    };
  }

  private String result(String limit) {
    // All substitutions are fixed application strings.
    return """
    {"success":false,"error":"%s","tool":"%s","limit":"%s","message":"%s","guidance":"%s"}
    """
        .stripTrailing()
        .formatted(
            FileResultBudgetExceededException.CODE,
            tool,
            limit,
            FileResultBudgetExceededException.MESSAGE,
            guidance);
  }

  public String display(Diagnostic diagnostic) {
    return FileResultBudgetMessage.display(tool, diagnostic == null ? null : diagnostic.limit());
  }

  /** 停止判定に使う、証跡収集ありでも取り得る固定の上限超過結果としての制限軸。 */
  private static final List<String> LIMITS = List.of("bytes", "tokens", "bytes_and_tokens");

  /** 証跡収集が付けた包みを調べるためのデータ形式の変換。 */
  private static final JsonMapper JSON = JsonMapper.builder().build();

  /**
   * Every enforced result budget failure ends the turn with a local notice so the user can narrow
   * the request and send a new message. A failure is never fed back to the model to continue the
   * same Run, and it never starts an automatic retry or resume.
   */
  public String manualReadNotice(String response) {
    var limit = fixedLimit(response);
    if (limit == null) limit = fixedLimit(evidenceOutput(response));
    return limit == null ? null : tool + ": " + FileResultBudgetMessage.display(tool, limit);
  }

  /**
   * 固定形式の上限超過の失敗結果と完全一致する場合だけ true を返す。証跡の包みは調べない。
   *
   * <p>証跡収集の上限に達して記録できないときも、停止判定へそのまま届けられるかを判断するために使う。
   */
  public boolean isFixedBudgetFailure(String response) {
    return fixedLimit(response) != null;
  }

  /** 応答が固定形式の上限超過の失敗結果と完全一致する場合だけ、その制限軸を返す。 */
  private String fixedLimit(String response) {
    if (response == null || !response.startsWith("{")) return null;
    if (response.equals(legacySearchResult())) return LEGACY_LIMIT;
    for (String limit : LIMITS) {
      if (result(limit).equals(response)) return limit;
    }
    return null;
  }

  /**
   * 証跡収集がツール結果を {@code output} に包んだ場合だけ、その内側の文字列を取り出す。
   *
   * <p>証跡収集ありのローカル補助ロールでは、上限超過の結果も証跡用 JSON の {@code output}
   * として返る。包みを外した場合も固定形式の完全一致だけを確認し、本文やパスを停止判定の材料にしない。
   */
  private static String evidenceOutput(String response) {
    if (response == null || !response.startsWith("{") || !response.contains("\"evidenceId\""))
      return null;
    try {
      var envelope = JSON.readTree(response);
      if (envelope == null || !envelope.isObject()) return null;
      var id = envelope.get("evidenceId");
      var output = envelope.get("output");
      if (id == null || !id.isString() || output == null || !output.isString()) return null;
      return output.asString();
    } catch (RuntimeException malformed) {
      return null;
    }
  }
}
