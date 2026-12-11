package dev.mikoto2000.rei.autonomous;

/** Prompt identity used when recovering drafts saved before tool scope was explicit. */
public final class DraftRequest {
  private DraftRequest() {}

  public static final String INSTRUCTION = "今回は Bluesky の投稿案を考え、ドラフトとして返してください。公開しないでください。";

  public static boolean isLegacyDraftRequest(String request) {
    return request != null
        && request.contains(
            INSTRUCTION + "\n通常の Rei として、直近の会話・活動の文脈と、必要なら検索・記事取得ツールを使って考えてください。");
  }
}
