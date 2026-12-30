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
    return FileResultBudgetMessage.display(tool, diagnostic == null ? null : diagnostic.limit());
  }

  /**
   * Every enforced result budget failure ends the turn with a local notice so the user can narrow
   * the request and send a new message. A failure is never fed back to the model to continue the
   * same Run, and it never starts an automatic retry or resume.
   */
  public String manualReadNotice(String response) {
    if (response == null || !response.startsWith("{")) return null;
    for (String limit : List.of("bytes", "tokens", "bytes_and_tokens")) {
      if (result(limit).equals(response)) {
        return tool + ": " + FileResultBudgetMessage.display(tool, limit);
      }
    }
    return null;
  }
}
