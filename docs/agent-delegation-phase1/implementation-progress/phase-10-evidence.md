# Phase 10 要求・証拠対応表

[最終評価](phase-10-final-assessment.md) · [再現と件数](phase-10-final-verification.md) · [独立判定](phase-10-final-review.md) · [運用上の未達条件](phase-10-to-11.md)

## 境界と取得方法

[正式依頼書](../phase1-f/implementation-briefs/phase-10.md)と[能力ごとの基準](../phase1-f/live-and-copilot.md)を適用。DB の S は storage、業務側は checkpoint、レビュー・実装の各履歴とする。独立媒体はこれらの SQLite の外に置く原本であり、実機での独立した耐障害性を保証しない。SDK 本体と Session 型は copilot パッケージに閉じ、既存 AgentBackend、FixedSnapshotOperation と SnapshotObservation の境界を維持。S43 に新しい migration は不要。

下表で「試験」は再現可能な検査箇所を示す。`#` で始まるメソッドは [PlanShellExecutionTest](../../../src/test/java/dev/mikoto2000/rei/subagent/delegation/PlanShellExecutionTest.java)。実 SDK が起動する Java stdio peer と一時設置、合成アカウント・固定 Clock を使う。Windows と WSL2 の共通対象は [選択一覧](../../../scripts/DelegationLinux.java)で管理。SQL の行数だけで判定せず、テスト内で実際の相関、値や digest と独立ファイルを読む。生の承認・本文・資格情報、テスト用 DB は配布しない。

|要求|製品実装と試験|取得した証拠、限界|
|---|---|---|
|[A](phase-10-a-sdk-and-runtime.md) 配布と起動|CopilotInstallation / CopilotRuntime、CopilotRuntimeTest、CopilotManagementTest|2.0.12 と 1.0.125、protocol 4。配置差し替え・依存追加・版違い・Native・PATH 代替を拒否。公式配布物の無認証起動と終了は別枠。異常終了後の全回収・ARM64 未証明|
|[B](phase-10-b-administration.md) 管理|CopilotSettings、Accounts、Evidence、Delegation、v1 loader、CopilotManagementTest|offline、静的 status、明示 refresh、異なる本人、失効した登録を試験。モデルの存在やログインを利用権と同一視しない。支払元が同じ別 Profile・世代・経路は同じ scope。改名をまたぐ安全な移行は提供しない|
|[C](phase-10-c-fixed-snapshot.md) 正規手動|共通 Shell、保護 Snapshot、操作台帳、CopilotSnapshot と Turn、`#copilotUsesApprovedSnapshotAndRetainsUncertainCharges`、`#copilotDisconnectAfterIdleKeepsEvidenceAndExposure`|人の承認、予約、単一の送信、明示モデル、保護成果、検証・採否を確認。イベント ID と API call の重複、retry と Tool の矛盾、停止・失効・通信断、再オープンを検査。[R41](review-r41-r45.md#r41) の有限観測を維持。idle、abort、プロセス終了は外部課金確定を表さない|
|[D](phase-10-d.md) 要求・実行・開示・発行|SourceDisclosure、CopilotSource、HostDisclosure、SourceFixture、`#copilotDisclosure` の human / invalid / foreign / duplicate / revoke / denied-issue / no-disclosure 等|初回目録、固定元資料とマスク、元 session・進行 turn・request・call・event の相関、実パラメータ digest、別承認、正規回答一回を確認。別引数や違う主体・権限、期限切れで送信しない。SDK 生引数の完全性と実効的制限は未証明|
|D 終端と会計|同試験の only-p / only-d / p-proof / after-stop / claim-stop / lost / generation-lost / missing-proof、HostDisclosureTest|同一 Attempt の ordinal 1 と 2。片方の証明しかないとき一方を未確定に保つ。初回 5 と追加 14、既知 19 でも不明あり。停止後・応答引渡し失敗後の観測を保持。S の小計のみ 1 に差し戻すと INCONSISTENT、独立媒体の下限 19。効果情報は制御 peer の別証拠、実 Provider は未証明|
|[E](phase-10-e.md) Session と世代|CopilotHistory、CopilotContinuation、`#copilotContinue`|同じ本人・認証・原資、元の承認、保護履歴、別 instance と別 client turn。新規の承認と二つ目の予約・操作。同じ Session UUID、6 イベント fingerprint を照合。各 14 観測、確定額不明。別 owner、元発行印欠損、S 巻戻し、失効、欠落・重複・過去 sequence・provider call 再利用、切断・停止を拒否。実サービスの履歴再取得、別 boot の自動復旧は無効|
|E 自動委譲|ParentBoot、ParentActivation、GrantBook、ParentFixture、`#copilotParent`|管理親だけ。受付と固定引数の相違は quota、debit、操作すべて 0。正常時は root と子、activation、lineage、予約1、debit 1、操作1、idle と validated_ref、観測14、操作確定 token は NULL。再投影で再送せず、小計の改変を拒否。切断後 UNKNOWN、親停止後採用0。明示した隔離設定以外は提供しない|
|[F](phase-10-f.md) 実装者|ReviewService、ImplementationService、PlanShellExecution、LocalAttempt、`#copilotImplementation` と ReviewFixture|計画・revision・baseline・原文、実装と追加送信の別承認、既存操作の claim、専用作業領域。別パス・承認なし・失効・元レビュー停止を拒否。起動中の managed 喪失は LAUNCH に留める。切断後に S を再度開き、UNKNOWN と POSSIBLE 各1、追加発行なし|
|F 評価・公開|Selection、WorkArea、ManagedGit、ImplementationWorkflowTest の handoff / finishDelivery / verifyReopened と R61 回帰|固定レビュー系3操作で各34、SDK 1で小計14、Local 1で10、親5件の採用と checkpoint、評価者 judge、Artifact と検査ログ2、24遷移と各独立記録、本人受領、別々の commit / merge と親 OID、note.txt の実内容を確認。却下・起点停止・証拠欠損では後続を閉じ、部分確定済み ref を保持。既存の部分確定・競合試験は Local も併用。実運用リポジトリの公開と強制隔離は対象外|
|共通契約と切替|DelegationShellIntegrationTest、ParentActivationTest、GrantBookTest、DirectCutoverTest、InventoryTest、StorageMigrationCoordinatorTest、旧 writer 試験|Local、Plan HTTP、App Server、Codex CLI、Claude Code、Copilot の製品境界、通常チャット・/resume、Phase 8 の親と業務経路、案C'' の診断・旧受付拒否を全体で確認。実際の切替、実データへの演習や未知の課金枠の解除はしない|

## 失敗時の読取り

1. 元の project、session、principal を照合し、元 Attempt の status、使用量・未確認曝露を確認する。親では受理済みの command と単一 debit、業務では revision と承認・評価・Git 意図を併せて調べる。
2. 承認待ち、エラー、停止要求後にも観測した使用量は消さない。要求の受付、Runtime の停止、Provider の外部終端、課金停止を別に記録する。矛盾や片側復元は新規発行を停止して原本と照合する。
3. 運用者が履歴、発行印、原資、権限、独立証跡を一緒に照合できない場合、再送・採用・原資解放を禁止する。通常チャットの再開や旧経路は復旧手段に使わない。
