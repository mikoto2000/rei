# 10-F　固定レビューからの Copilot 変更提案

[横断設計](phase-10-def-design.md) · [10-E](phase-10-e.md) · [8-F レビュー](../../agent-delegation-phase8/implementation-progress/review-r103-r107.md)

## 入口と運用

許可単位は明示設置した合成 Host、固定レビューから移した revision 1、合成 bare repository の `note.txt` 一件。実装者に SDK、評価者に Local を使う。D の Tool、E の継続と standing は不要。`ImplementationHost.proposalHost()` の既定は無効。既存の合成 Local 案件の計画は新規プロパティを省略し、過去の digest を保持する。通常配布物のコマンドから有効化できない。

1. 合成環境で `PlanShellExecutionTest#copilotImplementation` を実行する。`ReviewFixture` は固定レビュー、別評価、本人受領、修正提案を既存の 8-E で処理する。`ImplementationWorkflowTest.handoff` は指摘、元資料 `docs/a.md` と baseline の一致、依頼、仕様、対象、recipe、epoch と評価者を確定する。元の承認、既存会話、任意の作業ツリーを実装権限に流用しない。
2. 検査用の `implementation request` → `plan` → `status` で作業領域、対象・禁止、本文の hash、予算、評価者と `proposal` を見る。実装計画の `approve-run` と、別に Copilot の送信先・資料・モデル・指示を固定した `/approval approve` が必要。`/subagent run --plan` で直接発行できない。同一実装の `run` は承認画像に束縛される。既存パッチの再提示で SDK を再起動しない。
3. 実装の RUNNING を耐久化し、専用領域の所有証明を維持。元レビュー・その評価・提案の三つの受付、世代、現権限、停止と内容を子の発行直前まで検査。子の一枠だけを本人承認と結合し、共通の予約・独立証跡・claim 後に 10-C と同じ制限で送る。操作の SDK 相関、終端・使用量、承認・予約、原資の installation と発行印を照合する。
4. SDK には仕様、選定した資料と固定の変更前本文を渡す。SDK の返却は単一置換提案。Host が path・変更前 digest を検査し、専用領域へ適用。`diff` と `test` で検査記録・固定 Artifact を確認。`evaluate` は別の主体・管理者・role・profile・agent、読み取り限定で新しい評価文脈。R61 の required で同系・不明を拒否し、preferred では別系統を優先。評価者に実装者の Session や編集権を渡さない。
5. `accept` と `reject` は成果と評価の組に対する本人判断。`commit` と `merge` はそれぞれ異なる意図と承認が必要。合成 Git のオブジェクト、親、ref、本文と独立証跡を確認する。外部公開しない。
6. `cancel` は新しい実行と成果採用を閉じる。`status` と `reconcile` で元 owner が実装履歴・証跡・Git を確認。送信後の切断は UNKNOWN で曝露を残す。承認済み計画の自動再試行や部分確定済みの Git 再発行をしない。`usageEvidence=HELD` は新たな評価・公開を止め、既存の merge OID を保全する。元の運用者が原本を照合するまで別口座や旧実装へ逃がさない。

## 検証とレビュー

開始 `7afae51b38b2e1dad46d7463f86e1a8a156d0bf5`。f-red で送信承認欠落、f-unknown-red で未採用への採用証明要求による再起動失敗を再現。未確定の照会と採用の封印を分離し f3 は 2/2。f-arch は 73/73、初回 f-final は 24/24。採用済みの使用量変更を検出。初回独立 NO GO は原資の managed 欠損検出と元レビュー停止の反映時点。f-review-red の 4 件で欠落・差し替え、RUNNING と EVALUATING 直後の停止を確認し、発行枠の検査と封印を修正。

再検査中に子スコープ内で Shell 所有者を要求してしまった。中間の f-review-green は7件中4件成功、権限エラー2件と停止観測の待機超過1件。期限は変更せず、元の本人が照合済みの三受付だけを子の発行時に再検査する方式に変更。f-guards 5/5、f-recheck 28/28。起動中の証跡喪失は、最初の f-launch-red では SDK クライアントを構築する時点が claim より前で注入が成立しなかった。制御 peer の auth.getStatus で実際の原本移動を確認した f-auth-red が失敗。親の create / created / send 直前にも所有証跡を要求し、起点のイベント履歴と独立記録の照合を強化した。f-auth-check で起動時と停止の 2/2。

実装・試験終点 `d881e3602043b826aca83a9b6ccd1b29ca63e502`。独立再レビューは限定 GO。担当者はソースと f-arch、f-final、f-review-red、f-review-green、f-guards、f-auth-red、f-auth-check の保存結果を照合。試験の独立再実行なし。再レビュー後の f-ready は 33/33、失敗・エラー・Skip 各0。ArchUnit と Guard、Spotless 3,693、Checkstyle 0。再現は JDK 25、配備条件は [A](phase-10-a-sdk-and-runtime.md)、`.\mvnw.cmd -o -Pfull "-Dtest=PlanShellExecutionTest#copilotImplementation+copilotParent+acceptedReviewProceedsToIndependentImplementationAndMerge+stoppingReviewFencesItsApprovedImplementation,ImplementationWorkflowTest#independentReceiptAndSeparateGitDecisions+aliasAndUnknownLineageDoNotOpenARequiredEvaluation,ArchitectureGuardTest,PackageArchitectureTest,CopilotRuntimeTest" test spotless:check checkstyle:check`。

限定実装、制御 stdio での SDK 提案、独立評価、合成 Git の個別照合は PASS。実 Runtime での権限制御と外部操作の確実性、OS 強制隔離、実配備は未証明。F 全体 PARTIAL。依存する実配備を閉じたまま A〜F の横断確認へ進める。
