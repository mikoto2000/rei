package dev.mikoto2000.rei.checkpoint;

import dev.mikoto2000.rei.modeloptions.AcceptedRunOptions;
import dev.mikoto2000.rei.modeloptions.CurrentChatSelection;

/** Explicit human resume connection decision, before a Run is reserved. */
final class CheckpointResumeRoute {
  enum Reason {
    DESTINATION_UNAVAILABLE("再開先の接続設定とログイン状態を確認してください。"),
    DESTINATION_UNVERIFIED("再開先のアカウントと課金経路を確認できません。確認可能な接続を選んでください。"),
    MISSING_CONNECTION_PROOF("保存時の接続を確認できません。現在の接続への作業引き継ぎには送信確認が必要です。"),
    INCOMPATIBLE_CONNECTION("保存時と現在の接続設定が異なります。元の接続とモデルを確認してください。"),
    INCOMPATIBLE_DISCOVERY("保存したツール探索と現在の接続が一致しません。接続とツール設定を確認してください。"),
    OPERATION_REVIEW_REQUIRED(
        "保存済み操作の結果を確認してください。/resume show で照合内容を表示できます。保存時の接続で復元できる場合は、その接続で /resume すると続行できます。"),
    REPLAY_UNSUPPORTED("このタスクの権限範囲で新しい入力を安全に作れません。保存時の接続とツール設定を確認してください。");

    private final String guidance;

    Reason(String guidance) {
      this.guidance = guidance;
    }

    String guidance() {
      return guidance;
    }
  }

  record Selection(AcceptedRunOptions connection, Reason reason) {
    boolean canRestore() {
      return reason == null;
    }
  }

  static Selection decide(
      CurrentChatSelection connections, AcceptedRunOptions saved, boolean current) {
    if (connections == null || !current && saved == null)
      return new Selection(
          null,
          connections == null ? Reason.DESTINATION_UNAVAILABLE : Reason.MISSING_CONNECTION_PROOF);
    AcceptedRunOptions snapshot;
    try {
      snapshot = current ? connections.captureCurrentChat() : connections.captureSavedChat(saved);
    } catch (IllegalArgumentException | IllegalStateException unavailable) {
      return new Selection(null, Reason.DESTINATION_UNAVAILABLE);
    }
    if (snapshot == null
        || !snapshot.hasIdentifiedResumeDestination()
        || snapshot.replayFingerprint() == null)
      return new Selection(null, Reason.DESTINATION_UNVERIFIED);
    if (saved == null || saved.replayFingerprint() == null)
      return new Selection(snapshot, Reason.MISSING_CONNECTION_PROOF);
    if (!saved.replayFingerprint().equals(snapshot.replayFingerprint()))
      return new Selection(snapshot, Reason.INCOMPATIBLE_CONNECTION);
    return new Selection(saved, null);
  }

  private CheckpointResumeRoute() {}
}
