# 利用者判断の確定事項

## Phase 9 改訂　案C''（優先）

単独利用で旧案件の継続を求めないため、段階移行・完全互換を終了。9-A・B 正式完了を維持。9-C で停止・初期化・一括切替、9-D で残存のみ照合、9-E で旧専用受付と依存を撤去する。三工程を同一版で検証する。以下の旧判定と要件は変更履歴として残す。旧 HOLD を遡及変更しない。
[新旧要求対応と提供範囲](implementation-progress/phase-09-direct-cutover.md)・[設計](implementation-progress/phase-09-direct-design.md)・[完了条件](implementation-progress/phase-09-direct-acceptance.md) を参照。

U1=B・U2=B・U3=B・U4=C。前回の暫定運用を次のとおり更新する。技術詳細の決定と運用方針は区別する。[前回の比較](https://github.com/mikoto2000/rei/blob/49c076697f3314d542f97b4a9ba92d6195bbded1/docs/agent-delegation-phase1/user-decision-points.md)

| ID | 確定事項と設計の変更 |
| --- | --- |
| U1 | 外部自動委譲は既定無効。恒常許可を正式に提供し、設定された範囲内では親・Goal・Dot・Scheduler が個別承認なく実行できる。実行時判定・監査を維持。固定と動的公開を区別。既定モデルは選択方式と課金経路を束縛できる場合だけ明示許可。[認可](authorization-and-policy.md) |
| U2 | 予算単位ごとに Strict / Observed を選ぶ。Strict 必須の上限を強制できなければ拒否。Observed は明示許可を要し、ホストが制御できる試行数・期限・並列・課金先を制限。未報告 usage は不明。[予算](budget-accounting.md) |
| U3 | 照合を優先する。保留副作用を迂回せず、旧実行を不明のまま保全し、必要条件を満たす場合だけ人間が独立した新規委譲を決定できる。通常 Retry・Resume・Continuation・Reconcile とは別の操作。[復旧](execution-recovery.md) |
| U4 | 旧 ExternalAgent 固有データと設定は安全な撤去後に原則破棄。形式の読取り互換、履歴 API、旧セッション継続、専用操作、一般移行を要求しない。共有データ・未確定の安全記録・成果を保全する。[後続要件](next-phase-requirements.md) |

## U4 の所有範囲と撤去条件

| 分類 | 現行の所有者と候補 | 取り扱い |
| --- | --- | --- |
| 旧機能固有 | `ExternalReviewRepository` の `external_reviews`、`external_review_continuations`、旧レビューにのみ紐付く CLI 参照。`ImplementationRequestRepository` の仕様依頼・評価行。`rei.external-agents` の専用設定、専用 receipt／実行台帳 | 所有範囲を検証した部分だけが破棄候補。CLI の汎用履歴や利用者アカウントの状態まで一括削除しない |
| 共有 | 通常会話・Checkpoint、Local SubAgent durable 記録と Role 保存データ、`ToolApprovalRepository`、イベント・監査、`GoalRepository` 等の共有消費、LLM 接続・認証 | 旧履歴と相関していても共有記録を維持。新基盤へ旧承認を移して再使用しない |
| 作業・副作用 | 隔離 Worktree、Git ref／commit、未マージ成果、merge claim、未確定実行・消費 | 作業内容の保全と照合を先に行う。未確定分は必要な最小記録を維持するか、対応する旧データの破棄を延期 |

新規受付停止 → 旧処理の把握と他 worker の発行遮断 → 停止・結果・副作用・claim の照合 → 参照と共有所有の検査 → 必要最小限の安全記録を保全 → 撤去判定、の順で Phase 1-F が設計する。未確定を未実行・非消費へ移さない。今回は削除を行わない。[レビュー所有者](../../src/main/java/dev/mikoto2000/rei/externalagent/ExternalReviewRepository.java#L65) · [実装依頼所有者](../../src/main/java/dev/mikoto2000/rei/externalagent/ImplementationRequestRepository.java#L72) · [隔離 Worktree と merge](https://github.com/mikoto2000/rei/blob/d9253a2de31bfcae5ebd0184197bdf313210167a/src/main/java/dev/mikoto2000/rei/externalagent/IsolatedImplementationService.java#L484)
