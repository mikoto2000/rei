# Phase 0 以降の差分

## 調査基準

現行実装の確認対象は `f6a329f924ec2067b89c2df715ca2a8114901aee`。2026-12-10 に `git ls-remote origin refs/heads/main` で確認し、ローカル `origin/main` と一致した。ローカル作業中の `main` は Phase 0 の基準 `eaab00e11245289fec53ed33d1f28420bf69eb5f`。未コミット作業と Phase 0 文書専用コミットは設計基準の開発履歴に含めず、Phase 0 文書は公開済みコミットへ参照を固定した。[調査概要](https://github.com/mikoto2000/rei/blob/8b67f5453520aed9beaf89eaee3a3797248e1db1/docs/agent-delegation-phase0/README.md)

## 実装・テストで確認した変更

| 差分 | 設計への反映 |
| --- | --- |
| #674 は LLM 開始イベントに `requestedModel`、完了・失敗に観測モデルを記録する。ストリーミングでは取得済み値を保持し、未取得を UNKNOWN とする。識別子の正規化・診断の安全な表示がある。[AgentEventChatModel:21](../../src/main/java/dev/mikoto2000/rei/llm/AgentEventChatModel.java#L21) [LlmModelName:4](../../src/main/java/dev/mikoto2000/rei/modeloptions/LlmModelName.java#L4) [AgentEventChatModelIdentityTest:36](../../src/test/java/dev/mikoto2000/rei/llm/AgentEventChatModelIdentityTest.java#L36) [WebApiModelIdentityTest:11](../../src/test/java/dev/mikoto2000/rei/web/WebApiModelIdentityTest.java#L11) | 実行計画の `requested selection`、信頼できる `resolved binding`、結果の `observed model` を別フィールドにする。観測値だけで認可や課金先を判定しない。 |
| #675 は `requestId` で開始・終端を結び、要求モデル名で所要時間を集計する。旧ログや開始欠落・矛盾は不明となる。同じ名前の複数接続は合算し、重複終端も個別計上する。[ProfileEventLogStore:29](../../src/main/java/dev/mikoto2000/rei/event/ProfileEventLogStore.java#L29) [ProfileModelIdentityTest:283](../../src/test/java/dev/mikoto2000/rei/event/ProfileModelIdentityTest.java#L283) [プロファイルの仕様](../profile-log.md) | 既存プロファイルは表示集計。予算は Profile と登録世代を含む試行／操作の永続キーで重複排除する。 |
| レビュー復旧では Tool Calling options が無ければ `REVIEW_PARTIAL` で停止する。条件に合うコールバックを絞り、回復用 prompt を作る。[StagnationChatModel:564](../../src/main/java/dev/mikoto2000/rei/core/stagnation/StagnationChatModel.java#L564) [StagnationReviewRecoveryOptionsTest:36](../../src/test/java/dev/mikoto2000/rei/core/stagnation/StagnationReviewRecoveryOptionsTest.java#L36) [StagnationReviewRecoveryOptionsTest:63](../../src/test/java/dev/mikoto2000/rei/core/stagnation/StagnationReviewRecoveryOptionsTest.java#L63) | 通常チャット内の限定復旧として維持する。委譲試行の再送や外部セッション再開に拡張しない。 |
| ログ説明は `activity_segments` 管理下の履歴と旧ログ参照を明記する。[ManagedActivityLogTest:25](../../src/test/java/dev/mikoto2000/rei/storage/ManagedActivityLogTest.java#L25) [プロファイルの仕様](../profile-log.md) | 診断ログの既存読出しを維持する。ログ投影を外部送信や予算の確定台帳に転用しない。 |

`eaab00e11..f6a329f92` は 9 コミット、18 パス。差分に SubAgent／ExternalAgent 実装、LLM 接続選択・認証の実装、Run／Goal／Scheduler／DAG／Checkpoint、Tool 承認、外部送信、予算、永続化スキーマの直接変更は見当たらなかった。変更された Web イベントとプロファイル永続ログの互換性は考慮する。Phase 0 の停止・認可・安全境界・業務責務に関する結論は維持する。[比較差分](https://github.com/mikoto2000/rei/compare/eaab00e11245289fec53ed33d1f28420bf69eb5f...f6a329f924ec2067b89c2df715ca2a8114901aee)
