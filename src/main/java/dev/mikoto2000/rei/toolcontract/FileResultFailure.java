package dev.mikoto2000.rei.toolcontract;

import dev.mikoto2000.rei.toolcontract.FileResultBudgetExceededException.Diagnostic;

/** Shared, bounded error text for local read and search tools. */
public enum FileResultFailure {
  READ("readMultiFile", "件数・行範囲を減らすか、シンボルを限定してください。"),
  SKILL("readSkillResource", "同じスキル内で件数・行範囲を減らしてください。"),
  SEARCH("searchAndRead", "検索語を絞り、maxFiles・contextLinesを減らしてください。"),
  GREP("grepMultiQuery", "検索対象・検索語を絞るか、maxMatchesを減らしてください。"),
  PAGE("searchFilePage", "対象・検索語を絞り、カーソルなしで検索してください。");

  private final String tool;
  private final String guidance;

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
    // All substitutions are fixed application strings.
    return """
    {"success":false,"error":"%s","tool":"%s","limit":"%s","message":"%s","guidance":"%s"}
    """
        .stripTrailing()
        .formatted(
            FileResultBudgetExceededException.CODE,
            tool,
            diagnostic.limit(),
            FileResultBudgetExceededException.MESSAGE,
            guidance);
  }

  public String display(Diagnostic diagnostic) {
    String limit =
        diagnostic == null
            ? ""
            : switch (diagnostic.limit()) {
              case "bytes" -> "（バイト）";
              case "tokens" -> "（推定トークン）";
              default -> "（バイト・推定トークン）";
            };
    return "結果が出力上限" + limit + "を超えました。" + guidance;
  }
}
