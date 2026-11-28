package dev.mikoto2000.rei.autonomous;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** Conversation tools can save proposals; publication is deliberately absent. */
@Component
@org.springframework.aot.hint.annotation.RegisterReflectionForBinding(
    AutonomousDraftTools.Result.class)
@ConditionalOnProperty(
    prefix = "rei.autonomous-action",
    name = {"enabled", "bluesky.enabled"},
    havingValue = "true")
public final class AutonomousDraftTools
    implements org.springframework.ai.tool.ToolCallbackProvider {
  @Override
  public org.springframework.ai.tool.ToolCallback[] getToolCallbacks() {
    return org.springframework.ai.tool.method.MethodToolCallbackProvider.builder()
        .toolObjects(this)
        .build()
        .getToolCallbacks();
  }

  public static final String INSTRUCTIONS =
      "\nBluesky への投稿を考えたら saveBlueskyDraft で未承認ドラフトに保存してください。"
          + "会話・活動・検索を材料にして構いませんが、個人情報や具体的すぎる情報は本文から除いてください。"
          + "公開はユーザーが一覧で選択して行います。コマンドや HTTP で公開を代行しないでください。";

  public record Result(String status, String reason, AutonomousDraft draft) {}

  private final AutonomousDraftStore drafts;
  private final AutonomousTargetResolver targets;

  public AutonomousDraftTools(AutonomousDraftStore drafts, AutonomousTargetResolver targets) {
    this.drafts = drafts;
    this.targets = targets;
  }

  @Tool(
      name = "saveBlueskyDraft",
      description =
          "会話・活動・検索結果から考えた Bluesky 投稿案を未承認ドラフトとして保存します。公開しません。個人情報・固有名詞など公開すべきでない具体情報を除き、ユーザーが確認できる全文と作成理由を渡してください。公開操作はユーザーがドラフト一覧で選んで行います。")
  public Result saveBlueskyDraft(String text, String reason) {
    var content = AutonomousDraft.Content.create(1, text, reason, java.util.List.of());
    var target = targets.resolve();
    var reservation =
        drafts.reserve(
            "manual:tool:" + java.util.UUID.randomUUID(),
            AutonomousDraft.Trigger.MANUAL,
            target == null ? "" : target.did(),
            target == null ? "" : target.handle());
    if (!reservation.decision().shouldConsider())
      return new Result("SKIPPED", reservation.decision().reason(), null);
    try {
      var saved =
          drafts.complete(
              reservation.claim(), content.text(), content.reason(), content.sourceIds());
      return saved
          .map(draft -> new Result("DRAFT_CREATED", "pending_review", draft))
          .orElseGet(() -> new Result("SKIPPED", "consideration_aborted", null));
    } catch (RuntimeException failure) {
      drafts.fail(reservation.claim());
      throw new IllegalStateException("Draft save failed");
    }
  }
}
