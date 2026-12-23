# 8-E　レビュー業務の接続

適用範囲は[最終総括](phase-08-final-assessment.md)と[要求別の証拠](phase-08-evidence.md)を参照。設計上の候補と未選択の拡張は提供能力に含めない。

8-E は [R98〜R102 の契約](implementation-progress/review-r98-r102.md) を適用する。資料と個別引用、解消報告・人間確認・再発、過去版の受領と別評価の照合を分ける。

最初は人の単発承認による固定資料一組。8-A の受付・投影、既存手動 Snapshot と検証を使用し、**8-B の自動化も 8-D の全 Tool も不要**。計画の時点で資料を列挙できる用途に絞る。CLI は [操作表](cli-and-tool-contract.md)を正とする。

## 同等性と残す経路

| 利用者の目的 | 現行の証拠 | 新経路と同等性の条件 |
|---|---|---|
| 通常・資料レビュー | [ExternalAgentCommandRequest](../../src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentCommandRequest.java) の review / codex material-review、[ExternalAgentTools](https://github.com/mikoto2000/rei/blob/d9253a2de31bfcae5ebd0184197bdf313210167a/src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentTools.java).requestCodexReview / requestClaudeCodeReview、[MaterialReviewReport](../../src/main/java/dev/mikoto2000/rei/externalagent/MaterialReviewReport.java) | 固定対象、評価基準、出典位置と引用 hash、重要度、結論、検証失敗を保存。対応する Role の固定範囲のみ代替可能 |
| リポジトリ調査・並列比較 | [ExternalAgentDelegationService](https://github.com/mikoto2000/rei/blob/d9253a2de31bfcae5ebd0184197bdf313210167a/src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentDelegationService.java).reviewParallel、[ParallelCodexReviewsTest](../../src/test/java/dev/mikoto2000/rei/externalagent/ParallelCodexReviewsTest.java)、[既存の並列](../parallel-codex-reviews.md) | repo ID・基準 SHA・対象 manifest と除外を固定。並列は子ごとに独立受付・共通枠。未列挙ファイル探索と旧作業環境の再現は保留。網羅性を偽らない |
| チュートリアル | [初学者向け](../beginner-material-review.md)、[BeginnerReviewCommand](../../src/main/java/dev/mikoto2000/rei/externalagent/BeginnerReviewCommand.java) の `/material-review beginner`、[BeginnerMaterialAnalyzer](../../src/main/java/dev/mikoto2000/rei/externalagent/BeginnerMaterialAnalyzer.java)・[BeginnerReviewService](../../src/main/java/dev/mikoto2000/rei/externalagent/BeginnerReviewService.java) | 教材順、前提、ページごとの習得状態、再現条件、実測検証の出典を保存。静的検証を再利用し、実行していない手順は未検証。動的実行を許す権限は追加しない |
| 再レビュー | [ExternalAgentTools](https://github.com/mikoto2000/rei/blob/d9253a2de31bfcae5ebd0184197bdf313210167a/src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentTools.java).requestCodexReReview と previousId、[履歴](../external-review-history.md) | 旧指摘 ID と新旧 manifest、差分と検証根拠を固定した新 revision。解消・継続・再発・対象外・判定不能を個別記録。前回の欠落を解消扱いにしない |
| 同じ外部 Session で続行 | [既存の継続](../external-review-continuation.md)と [ExternalReviewRepository](../../src/main/java/dev/mikoto2000/rei/externalagent/ExternalReviewRepository.java).startContinuation の previous 一意 claim | 新規実行による比較とは異なる。旧 Codex / Claude の所有 Session を維持。新経路への移送・暗黙継続不可 |
| 修正提案 | [提案と明示適用](../external-review-fix-proposals.md)、stageFix → [TextChangeSetService](../../src/main/java/dev/mikoto2000/rei/core/TextChangeSetService.java).propose | 指摘、証拠、影響、対象の旧 hash と提案パッチ参照。本文は保護された Change Set 側、履歴は ID。対象の自動変更なし |
| 結果再表示・評価 | [ExternalReviewRepository](../../src/main/java/dev/mikoto2000/rei/externalagent/ExternalReviewRepository.java).get / list、[ExternalReviewHistoryTest](../../src/test/java/dev/mikoto2000/rei/externalagent/ExternalReviewHistoryTest.java)、[ExternalAgentEvaluationIntegrationTest](../../src/test/java/dev/mikoto2000/rei/externalagent/ExternalAgentEvaluationIntegrationTest.java) | 旧 ID は read adapter、評価者・根拠のない履歴に独立 PASS や受領を補わない。必要なら別評価用受付。API key で購読を代替できない R54 は切替保留 |

## 業務 revision の所有

1. `ReviewService.request` 案は C の既存 Repository に業務ヘッダと immutable revision を足す。owner、対象、基準、種別、起票元、親 request と previousReview、入力 digest を保存。受理は DRAFT。旧 external_reviews は project/root/session/run、target、previous、agent、結果を持つ**実行履歴**として残す。旧型でない結果を偽の provider で挿入しない。
2. plan は Role、成果 schema、モデルと公開範囲を検証し、保護 Snapshot・計画 ID に結ぶ。PLANNED → WAITING_APPROVAL。人の正規決定と予約後だけ RUNNING。対象や基準の変更は旧受付の発行を閉じ新 revision へ。承認流用不可。初回は単発専用を明示し、同名の既存 Grant を自動適用しない。現行 PlanShellExecution.offer は grants があれば matching に入るため、E1 は grants を持たない per-run Policy を要求し、選び直しを拒否する。
3. 結果は S の Attempt と operation ごとに protected outcome、根拠の参照と採否を持つ。採用済みだけを C に投影して REVIEWABLE。未確定は HELD、取消は CANCELLED、検証失敗は FAILED。旧版への遅延結果は旧版の監査に限る。投影の一意キーは revision・用途・Attempt・結果版。承認待ちと送信不明を混同しない。
4. 指摘はホスト採番の finding ID と source ID / 位置・引用 digest、分類・severity・根拠、結果版。再レビューで既存 ID を参照して解消判定を追記する。新しい指摘は別 ID。外部が返す番号だけでは対応させない。資料横断の意味検証未成立（R36）は対象グループと未確認を表示する。
5. 追加の評価を要求する場合は別 Run・独立 Role の評価証拠を結果 digest に束縛。評価済みでも未受領。accept は人が提示済み revision と結果 digest を指定し CAS、ACCEPTED。既受領の結果は不変。承認停止後や結果差替えで受領しない。通知は結果版ごとに重複排除する。
6. rerun は前版を残す新計画、propose-fix は別目的・別送信決定。Change Set 保存と業務参照の間の障害は発行キーと保存先の照合を優先し、孤立候補を再作成しない。コード変更は新しい [Implementation request](isolated-implementation-workflow-design.md) で仕様、テスト、発行、Git の承認を改めて取得する。

## 公開順序

E1 は履歴の読取りと固定一件の request → plan → run → status → accept、E2 は旧指摘照合・教材・提案、E3 は対象別 parity を比較。親は作成、許可済みの状態・結果参照と提案依頼まで。実行や追加開示を「提案」の副作用にしない。障害時は新規入口だけ閉じ、元 owner の取消・照合と既存履歴を保持。E の提出には業務ごとの [E 群](test-strategy.md) と、未代替の旧入口が使える証拠が必要。

## R56・R57 による業務の再配送

C の review_revisions に request、固定 revision、用途、明示の決定内の順序を一意に保存し、[親受付](upper-execution-and-activation.md)の step と slot に対応させる。再レビューや提案への移行は別の決定。同一受付の再配送は S の既存結果版を返し、再発行しない。取消・置換時は[共通停止](persistence-and-recovery.md#r56-停止の確定と排他)で旧版の root または祖先配下の該当枝を閉じ、旧版の採用・親投影・人の新規受領を止める。既受領は履歴、旧版の後着は監査のみ。旧レビューの未代替機能は [Phase 9](../agent-delegation-phase1/phase1-f/implementation-briefs/phase-09.md)で別途判断する。

## 8-E で確定した限定範囲

C の追加専用イベント、承認・親受付・採用・人間受領・提案の境界、旧履歴との対応は [8-E の記録](implementation-progress/phase-08-e.md) を参照。
