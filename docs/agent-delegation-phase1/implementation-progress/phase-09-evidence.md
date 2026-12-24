# Phase 9 要求と証拠の対応表

[最終評価](phase-09-final-assessment.md) · [検証版と実行結果](phase-09-final-verification.md) · [独立レビュー](phase-09-final-review.md)

## 正式要求の変更と追跡

[上位依頼](../phase1-f/implementation-briefs/phase-09.md)と[旧工程](../phase1-f/phase-09-roadmap.md)は冒頭の改訂指示を優先する。案C'' の根拠は[単独利用者の決定](phase-09-direct-cutover.md)。従来の Release U0〜U4 の運用段階と、[確定方針 U1〜U4](../confirmed-decisions.md)の識別子は別系統である。

|要求・レビュー|分類|実装・試験の根拠|残る制約|
|---|---|---|---|
|A 読取境界、R113〜115|実装済み・検証済み|[集計単位と欠損](review-r113-r117.md)、InventoryTest。私有の静止コピー、SQLite メモリ画像、前後の媒体指紋。使用量は Backend ごとに小計と未報告を分離|権限や世代の不整合は拒否。照会と移行を区別|
|A 旧世代、R116・117|限定範囲で成立|[旧版と正式 view の検証](review-r113-r117-verification.md)、[所有関係](phase-09-a-storage.md)|媒体・命令数に上限。大規模は #722|
|B 再現、R118〜120|限定範囲で成立|[18項目の実測表](review-r118-r122.md)。01〜08 起源・原資・不明・別名、09〜13 保護物・複数 DB・writer・発火・開示、14〜18 未受領・未統合・Git・整合点・切り戻し|14 の旧合成履歴に欠落。真正性や実配備先での再開権限を補完しない|
|B 証拠の継続性、R121・122|後続工程へ引き継ぎ|[固定した旧版・演習結果](review-r118-r122-verification.md)を元の版で機械照合。現行では保全・履歴・復元拒否を別に再試験|#728。証拠の世代・所有・媒体が異なる場合の流用禁止|
|R62 の経路別同等性と段階展開|案C'' による要求変更|[保存内容の比較](phase-09-proposal-equivalence.md)と[B01〜09](phase-09-proposal-scenarios.md)。保存本文は EQUIVALENT、業務は PARTIAL。B05・08 の制限、B09 NOT_READY を保持|127/128件の枝刈りや受領前提が異なる。旧業務の継続を完了条件から除外|
|長期並存、旧 Session・旧版への復帰、廃止機能の再現|案C'' による提供終了・対象外|[提供範囲](phase-09-direct-cutover.md)。旧作業を引き継がず共通受付に一本化。C16〜18|旧履歴の参照権と新規の発行権を分離|
|R21 旧受付と名前の予約|案C'' による要求変更|[旧依頼書](../phase1-f/implementation-briefs/phase-09.md)の並存用振分けを終了。下記の予約名は維持|運用ファイルの自動削除なし。deny overlay を含めて保全|
|R54・55 旧 Claude 購読、認証と原資|案C'' による提供終了・対象外|[旧購読の移転](review-r51-r55.md)は終了。新規は別の明示選択で、Session owner と原資を照合|利用権を推定しない。既存曝露を分割・解除しない|
|R33・R70、消費・原資・所有者|限定範囲で成立|[旧経路の帰属](review-r33-r36.md)と[復元時の照合](phase-09-b.md)。既知原資の別名、帰属不明時の全 Plan 拘束、予約・debit・失効・独立印を保持。C06・09〜12|R33 の案件別移転は不要。決定だけで所有確定せず、未確定を解除しない|
|C・D・E の現行契約|実装済み・検証済み|[承認済み20項目の個別結果](phase-09-direct-verification.md)と下表。今回も統合版で再実行|合成設置に限定。実データの対象確定は別工程|
|設置全体の停止、独立先・原資・実効権限、実容量|実環境でのみ確認可能|[運用手順](phase-09-direct-operations.md)。writer 一覧と排他、別媒体、最新性、承認に対応する設置・対象の確認|未実施。設置外は自動探索しない|
|既存独立先が必要、未確定の外部操作、両側巻戻しの疑い|未解決・阻害事項|C09〜14 と [9-B 復元条件](phase-09-proposal-recovery.md)。対象設置で HOLD を継続|実適用の阻害。限定実装では正しく止まることを検証|
|追加開示、実回収、長期性能等|後続工程へ引き継ぎ|[課題別の処置](phase-09-final-issues.md)と[10-D 以降](phase-09-to-10.md)|検証済みの能力だけを使う|

## 切替契約の製品照合

[DirectCutover](../../../src/main/java/dev/mikoto2000/rei/storage/DirectCutover.java)・[CutoverFiles](../../../src/main/java/dev/mikoto2000/rei/storage/CutoverFiles.java)・[CutoverFacts](../../../src/main/java/dev/mikoto2000/rei/storage/CutoverFacts.java)を[専用試験](../../../src/test/java/dev/mikoto2000/rei/storage/DirectCutoverTest.java)と照合した。S は storage.db、C は memory-consolidation.db、M は memory.db。

|受入 ID|検証した境界と期待結果|
|---|---|
|C01〜04|未使用、旧履歴、未受領、未発行、共有投影を分離。明示した絶対パスで単独 JVM を起動。診断では通常起動も migration も行わず、読み取り専用で媒体・空ディレクトリと判定の確認値を生成。旧確認値を拒否|
|C05〜08|削除は C の external_reviews と implementation_requests に限定。完了した旧単独レビュー、未発行・未承認で独立した NEEDS_CLARIFICATION の全件が適格な表だけ処理。未知の所有・型・状態・系列、Tool Discovery 等の参照は表ごと保全または停止。S・M の内容と C の対象外行、定義、共有ファイルを照合|
|C09〜12|未確定レビュー・依頼、非空の旧 checkpoint、未確定 Attempt、POSSIBLE は HOLD_UNSETTLED。独立照合を要する発行履歴・原資・曝露等は HOLD_INDEPENDENT_REQUIRED。旧発行印だけの残存、親所有印、旧隔離実装、別 writer の競合でも拒否。管理者の停止確認も必要|
|C13〜15|容量不足は HOLD_CAPACITY。独立した二つの開始記録、INTENT → BACKED_UP → RESETTING → COMPLETE。排他下で再照合し C の一取引で処理。失敗時は直前の段階に応じ HOLD_RECOVERY / HOLD_INTENT / HOLD_BACKED_UP / HOLD_RESETTING または不整合で拒否。片側欠落、commit 前後の例外、コピー破損で再処理しない。完了後の同じ確認値は無変更、別値は拒否|
|C16〜18|切替前は新規発行を止める。COMPLETE_LOCAL_ONLY は旧レビュー・依頼・継続・評価の存在を処分前に記録し、共通外部を閉じる。Local の原資分離は適用前提。COMPLETE でも各 Backend の承認・原資・運用条件を満たす必要がある|
|C19〜20|通常業務と以下の共通契約、提供終了案内、状態照会・復旧手順と品質ゲートを検査。切替中は通常起動も拒否。保全コピーと現在の拘束の両方を回復判断に使う|

## 旧経路の撤去と残した責務

|境界|確認した実装・試験|残した理由|
|---|---|---|
|Shell、Web、軽量 CLI|ExternalAgentCommand、ResearchOperationsController、RemoteCommands は旧送信を拒否。SubAgentCommand と対応する Web・軽量 CLI で旧 init を終了。ExternalAgentCommandTest、SubAgentControllerTest、RemoteCommandsTest|構文の識別と終了案内、既存定義の照会・検査・再読込、v1 config init|
|Tool、親、Runner|SubAgentParentToolCatalog、SubAgentTools、SubAgentRunner.rejectLegacy。正規の親コマンドを検査し、管理対象外の旧呼出しを受付前に拒否。SubAgentIntegrationTest と親 Tool 試験|明示した管理対象の子委譲と DAG の既存記録照合。同名の Tool を根拠に旧動作を復活させない|
|製品組立と設定|旧直結 executor、旧サービス、Advisor 等9クラスは試験側に移動。Spring 登録、旧補完、起動プロンプト、Native の廃止型を除去。旧設定で復活する切替なし|合成した旧履歴、読み取り用 repository、既存設定の識別、通常の Git・モデル・Runtime・教材機能|
|新規受付|v1 の Agent / Role / Profile / Policy、DelegationAdministration と AgentBackend。LocalAgentBackend の受付・発行時、設置済み SqliteDelegationLedger の admission で再確認。DelegationShellIntegrationTest で計画時の呼出し0、切替後の手動 Local 1回|外部は承認済み計画を要求。限定された親の Standing Grant は既存条件を維持。失敗時の旧定義・他 Provider への暗黙転送なし|

### Plan の内部型と発行権限

条件付きの Spring 登録には `ChatGptSubAgentBackend` と `CodexAppServerSubAgentBackend` が残る。前者の Source と captureSources は [PlanDisclosure](../../../src/main/java/dev/mikoto2000/rei/delegationplan/PlanDisclosure.java) も使用する。旧実行を呼ぶ [SubAgentRunner](../../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentRunner.java) の runManualBackend と runAutomaticBackend は登録された製品構成で先頭の rejectLegacy により拒否し、旧直送先を選ばない。管理された Plan HTTP / App Server は認可済みの共通操作として実行する。内部型の存在や接続設定だけで旧入口は再開しない。

### 名前の予約が残る理由

[旧来のクラス](../../../src/main/java/dev/mikoto2000/rei/subagent/delegation/MigratedAgentIds.java)のコメントは旧方針で撤去予定としていた。[案C'' の予約済み名の維持](phase-09-direct-cutover.md)を優先する。`DelegationConfiguration.reload` は `.local-owners` とその lock で v1 の ID を保全し、`DelegationAdministration.agentRoutes` は削除済みなら unavailable、無効なら disabled と表示する。所有済み ID の現在の定義がなければ `requireAgent` が MIGRATED_AGENT_UNAVAILABLE を返す。[製品 Shell 試験](../../../src/test/java/dev/mikoto2000/rei/subagent/delegation/DelegationShellIntegrationTest.java)で reload 後の終了値5と追加呼出しゼロを検査した。名前だけで実行できる分岐はない。コメントの記述は今後の保守で見直す。

## Phase 8 の横断非回帰

[元の要求 ID と試験名](../../agent-delegation-phase8/phase-08-evidence.md)、[R108〜112](../../agent-delegation-phase8/implementation-progress/review-r108-r112.md)を下記の単位で引き継ぐ。旧直接委譲の成功を期待していた箇所は拒否と共通 Local の隔離を検査し、通常チャット・Session・/resume・Project・資料を回帰対象に含めた。

|範囲|維持した契約|統合版での主な対照|
|---|---|---|
|A1〜3、B1〜4|root Activation、durable admission、本人と実行世代、現権限、停止フェンス、再配送、固定応答版、親子予算・Grant・共有上限、別名|ParentActivationTest、GrantBookTest、元応答の再受領、失効・競合、旧 writer|
|C1〜4|Goal の停止、DAG の枝と順序、Scheduler の元 due、Dot の一名・受領と所有権|GoalDelegationTest、SubAgentDagServiceTest、ScheduleWriterTest、DotParentOwnershipTest、共通枠の競合|
|D1〜3|元操作と追加操作の認可・終端を分離。後着使用量、未報告、外部曝露、片側復元、UNKNOWN の自動再送禁止|HostDisclosureTest、PlanAppServerRpcTest、PlanShellExecutionTest の sourceStops / sourceAccounting。制御 RPC に限定|
|E・F、R109|固定レビューの成果採否、本人受領、独立評価、隔離実装、個別 Git claim。モデル判断単独で採用しない|PlanShellExecutionTest の acceptedReviewProceedsToIndependentImplementationAndMerge と stoppingReviewFencesItsApprovedImplementation。実リポジトリを使用しない|
