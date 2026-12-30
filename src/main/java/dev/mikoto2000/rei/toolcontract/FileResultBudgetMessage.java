package dev.mikoto2000.rei.toolcontract;

/** ファイル結果の出力上限を超えたときに表示する利用者向けの案内。 */
public final class FileResultBudgetMessage {
  private FileResultBudgetMessage() {}

  /** 確認済みの上限エラーと、利用者が条件を絞って再要求する方法を示す。 */
  public static String display(String toolName) {
    return "検索・読み取り結果を出力上限内に収められませんでした。" + guidance(toolName) + "条件を変えたら、新しいメッセージで再試行してください。";
  }

  /** 超過した制限軸が分かる場合の案内。計測値そのものは表示しない。 */
  public static String display(String toolName, String limit) {
    String axis =
        switch (limit) {
          case "bytes" -> "（バイト）";
          case "tokens" -> "（推定トークン）";
          case "bytes_and_tokens" -> "（バイト・推定トークン）";
          case null, default -> null;
        };
    if (axis == null) return display(toolName);
    return "結果が出力上限" + axis + "を超えました。" + guidance(toolName) + "条件を変えたら、新しいメッセージで再試行してください。";
  }

  private static String guidance(String toolName) {
    return switch (toolName) {
      case "readMultiFile" -> "ファイル数・行範囲を減らすか、シンボルを限定してください。";
      case "readSkillResource" -> "同じスキル内でファイル数・行範囲を絞ってください。";
      case "grepMultiQuery" -> "検索範囲・検索語を絞るか、maxMatches を減らしてください。";
      case "searchFilePage" -> "検索範囲・検索語を絞り、以前のカーソルを外してください。";
      case "searchAndRead" -> "baseDir・includeGlob・検索語で対象を絞るか、maxFiles・contextLines を減らしてください。";
      case null, default -> "検索では baseDir・includeGlob・検索語を、読み取りではファイル数・行範囲を絞ってください。";
    };
  }
}
