package dev.mikoto2000.rei.toolcontract;

import dev.mikoto2000.rei.toolcontract.FileResultBudgetExceededException.Diagnostic;
import java.util.List;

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
    return result(diagnostic.limit());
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
    return displayLimit(diagnostic == null ? null : diagnostic.limit());
  }

  private String displayLimit(String limit) {
    String axis =
        switch (limit) {
          case "bytes" -> "（バイト）";
          case "tokens" -> "（推定トークン）";
          case "bytes_and_tokens" -> "（バイト・推定トークン）";
          case null, default -> "";
        };
    return "結果が出力上限" + axis + "を超えました。" + guidance;
  }

  public boolean requiresUserInput() {
    return this == READ || this == SKILL;
  }

  /** Only a complete application-generated read failure ends the turn with a local notice. */
  public String manualReadNotice(String response) {
    if (!requiresUserInput() || response == null || !response.startsWith("{")) return null;
    for (String limit : List.of("bytes", "tokens", "bytes_and_tokens")) {
      if (result(limit).equals(response)) {
        return tool + ": " + displayLimit(limit) + "条件を変更したら、新しいメッセージを送信してください。";
      }
    }
    return null;
  }
}
