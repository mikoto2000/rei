# Phase 8-E　固定資料のレビューと指摘履歴

> 初回実装の記録。現行の指摘・受領・再レビューは [R98〜R102](review-r98-r102.md) に従う。通常資料で同じ系列の再レビューを行う場合、下記の rerun の target は v1 のままにする。v2 は別系列となる。

[業務設計](../review-workflow-design.md)・[正式依頼](../implementation-briefs/phase-08-e.md)・[受け入れと検証](phase-08-e-verification.md)

## 提供範囲

明示した信頼済み Host で、一人の local-shell 利用者が一組の静的資料を Plan HTTP に一度だけ送る。送信には毎回、内容を確認した人の承認が必要。採用はホスト検証の成功、受領は人の明示的な CAS、提案は新しい計画での Change Set 作成を指す。適用権限の付与・ファイル変更・ビルド・Git 操作・自動連鎖は提供しない。

この版は独立レビュー用。実環境は **NOT READY**。通常の Shell・チャット・MCP に Host や Tool を自動登録しない。8-D は限定経路 PASS、全体 PARTIAL。実 Runtime の追加開示は無効のまま。通信は試験用 loopback、実資格情報・本番 DB・課金を使わない。[#706](https://github.com/mikoto2000/rei/issues/706) と [#707](https://github.com/mikoto2000/rei/issues/707) は未解決。

## 既存経路と Phase 9 の比較表

|目的|既存の正本・入口|今回確認できる範囲と残す機能|
|---|---|---|
|通常・資料|`ExternalAgentCommandRequest`、`ExternalAgentTools` の Codex / Claude 依頼、`ExternalAgentDelegationService.review`、`MaterialReviewReport`|固定本文・評価基準・引用・位置・重要度・結論。旧 provider 固有の形式と購読を維持|
|repo|`reviewParallel`、外部 CLI、旧作業環境|指定 repo と基準 SHA、明示したパスだけ。全件探索、未追跡・差分の収集、並列比較は旧機能のまま|
|教材|`/material-review beginner`、`BeginnerReviewService`、`BeginnerMaterialAnalyzer`、`ReviewCoverageLedger`|見出し抽出を共有し、固定ページの順序・前提・説明・再現環境を記録。全教材の探索、実機検証と旧 coverage は未代替|
|再評価|`rereview` と previousId、旧評価記録|新 revision と独立評価を別に起票。過去の受領や評価を補完しない|
|同一 Session 続行|`continueReview`、`ExternalReviewRepository.startContinuation`|旧 external Session は移送しない。旧継続 claim は読取りのみ|
|修正|`proposeFix`、`stageFix`、`TextChangeSetService`|明示した一件の指摘と一ファイルを再承認し PROPOSED まで。既存の明示適用・実装の入口は変更なし|
|能力・契約|既存 6 Backend と旧 CLI / Tool / MCP|新経路は Plan HTTP 専用。Local、App Server、Copilot、Codex CLI、Claude Code に暗黙移譲しない。R43・R54・R55 に従い既存購読の API Key 置換や原資の別名登録をしない|

旧 C の `external_reviews` は実行履歴。Project、root、Session、Run、旧 ID、target、previous、agent、状態と時刻を開始時から保持し、完了時に長さ制限を掛けた result、findings、資料レポート、changeSetId 等を保存する。元の対象はパス等の参照で、現在の固定本文と同一とは限らない。`external_review_continuations` は previous が一意で、後続が中断しても取得済みの claim は残る。再配送で再び継続しない。

`LegacyReviews` は同じ Project・root・Session と保存 Run の一致を確認できる管理側の照合関数を要求する。旧行に principal・epoch はない。別 Session なら元の Session を選択し、対応を証明できなければ旧入口を保全して新入口を拒否する。旧 finding に単独の永続 ID 列はないため、読み出した元の並びで `legacy:<旧Review ID>:<1始まりの位置>` と表示する。旧 ID、指摘内容、対象、結果、既存提案、継続記録、会計には書き込まない。旧履歴を新しい送信権、受領、解消、独立 PASS の根拠には使えない。旧機能の撤去はこれらの差と owner の移行・未確定操作を確認する Phase 9 まで保留。

## Host と操作手順

`ReviewService` に同じ C の DataSource、同じ S の `ParentBoot` と `PlanShellExecution`、Clock、現在の Selection を読み直す関数、`TextChangeSetService::reviewProposal` を渡す。Host は既存の全 writer 更新、単一所有、保護領域と独立媒体、正規認証・課金経路、予算上限・既存経路排他を確認した管理者の明示選択を前提とする。Selection は Project / Session / 正規 root / local-shell / 正の epoch / 失効時刻 / Agent / profile / 必要な評価 Agent。権限の変更は既存の親変更フェンスで停止と直列化し、世代を再利用しない。利用者やモデルにこれらの値を自己申告させない。

設定は既存 v1 の plan-http、明示モデル、登録済み plan-registration、許可済み billing-route、fixed-snapshot、対象パス、per-run、Grant なし。一件の送信に収まるものに限る。8-B の自動化、動的取得、グループ分割や修復の枠を開かない。設定と実行例は [PlanShellExecutionTest](../../../src/test/java/dev/mikoto2000/rei/subagent/delegation/PlanShellExecutionTest.java) と [ReviewFixture](../../../src/test/java/dev/mikoto2000/rei/fixedreview/ReviewFixture.java) を参照。

信頼済み Shell の CommandLine に `ReviewCommand.install(shell, service, currentOwner, legacy)` で登録する。以下は picocli のコマンドに Shell 表記の / を付けた例。ID は各段の出力を使う。通常の配布物には有効な Host を組み込んでいない。

~~~text
/review request input-1 --target v1 --source docs/a.md --criterion accuracy
/review plan <id> --rev 1 --profile personal
/subagent attempt disclosure <plan> --source source-1 --format json
/approval approve <approval>
/review run <id> --rev 1 --plan <plan>
/review status <id> --rev 1 --format json
/review accept <id> --rev 1 --digest <digest>
/review rerun <id> --rev 1 --key input-2 --target v2 --source docs/a.md --criterion accuracy
/review propose-fix <id> --rev 1 --digest <digest> --finding <finding>
/review stop <id> --rev 1
/review reconcile <id> --rev 1
/review legacy <旧ID>
~~~

rerun、propose-fix、stop は目的に応じた分岐。新版を起票した時点で前版の新規受領や提案はできない。rerun は新 rev、提案は新 id の rev 1 について plan からやり直す。plan が返す `data.plan.plan` と `data.plan.approval` は別の値。公開内容は承認前に全件確認する。一般の `/subagent run` や run-again による迂回は拒否。結果不明の操作を再送しない。

~~~text
/review request r1 --kind REPOSITORY --target repo@<40桁または64桁の小文字SHA> --source docs/a.md --criterion accuracy
/review tutorial request input-1 --target course --source docs/a.md --source docs/b.md --criterion accuracy
/review request input-1 --target v1 --source docs/a.md --criterion accuracy --evaluate
/review evaluate <id> --rev 1 --digest <digest>
~~~

評価が必要な場合はレビュー実行後に evaluate を起票する。評価用 id は別の Run、異なる Role、同一順序・同一内容の資料、元の結果 digest と評価対象を持つ。別の plan、承認、run が必要。対応する PASS の検証が済むまで元の accept は拒否。評価完了だけでは未受領。

正常な引数での応答は既存の `DelegationCliResult`、`rei.delegation/v1` の JSON。`--format json` は省略可能。code、message、data、diagnostics、actions、correlationId を返す。終了値 0 は処理成功、1 は内部障害、2 は入力不正、3 は権限・承認・評価不足、4 は能力未確認、5 は実行不能、6 は競合・結果不明。status の読取り成功と証拠の有効性は別。`HELD` や `proof=UNVERIFIED` では本文を返さない。構文解析で拒否された引数は picocli の診断に従う。

親には明示した `ReviewTools.Permit` と本人の現在文脈を組み合わせる。公開できるのは requestFixedReview、fixedReviewStatus、fixedReviewResult、requestFixedProposal の四つ。結果は現行かつ停止前で許可された版のみ。返答は未信頼データとして扱う。管理、承認、実行、受領、適用、Git は公開しない。

## 永続化と順序

C は従来の memoryConsolidationDataSource、S は storage.db。S の schema 40 と既存 migration を維持。新しい S テーブルや既存 DB の移行はない。C の追加は Host 構築時の一 transaction で行う。

|正本|内容|
|---|---|
|C `review_jobs`|request ID と rev の複合主キー。所有者、起票キー、Agent 選択、目的、順序付きパス、基準、親・slot・authority、元の結果と finding、前版の確定像を保存|
|C `review_events`|id、rev、seq ごとの追加専用イベント。各時点の状態、Plan / Attempt / 承認 / Snapshot 参照、結果版、指摘索引、評価 digest、受領 receipt、提案参照。対象テーブルの UPDATE・DELETE は禁止し、INSERT に transaction 内で登録する SQLite 関数を要求|
|C 読取 view|`review_requests` は現行 rev、`review_revisions` は各版の最新状態、`review_findings` は指摘 ID・発見 rev・照合状態・詳細のハッシュ。資料本文・応答原文をここに複製しない|
|C 共通領域|tool_approvals、checkpoint_parent_origins / steps / commands、text_change_sets。checkpoint には手動レビュー専用の正規起票を照合し、通常会話や /resume の checkpoint を合成しない|
|S 既存領域|protected plan・Snapshot、shell activation、parent root・admission、attempt、decision、preparation、operation、parent usage、外部曝露と保護結果。S の結果は operation ごとの原応答証拠と検証済み本文、親 response の version 1|
|独立証跡|既存の installation / 親 / 子 / 停止 / managed / op-* に加え、slot ごとの C イベント像、S 採用像。ファイルは独立媒体に新規作成し既存の内容を更新しない|

1. `request` は Project、Session、principal、受付キーから論理 ID を導出。初回のみ DRAFT。同じ依頼は既存の受付を返し、同じキーの別内容は 6。rev と目的別 ID が slot を定め、ランダムな parent、全 Job の digest を含む authority と合わせて root を固定する。EVALUATE と PROPOSE の ID は目的、元の id・rev・結果 digest、該当する finding に束縛する。
2. C に PLANNING を残してから、Role・Policy・モデル・課金経路・読取権限を確認して本文を固定し、S の保護計画と単発の承認要求を作る。C に WAITING_APPROVAL と ticket を保存。plan の再配送は同じ ticket に限る。途中断で ticket を結べない場合は新たな計画を自動作成しない。承認には再レビューに含めた旧指摘や別評価対象、提案の指摘も含む。動的な原文再取得はしない。
3. `run` は本人、現行版、期限、計画 digest、保護 Snapshot、Agent、profile、資料権限、送信権限を照合。承認がなければ 3。C の承認準備と RUNNING を一緒に確定する。RUNNING は受付処理中も含む。予約成功の判定には S の原簿を使う。
4. `ParentBoot.open` と `ParentActivation` で一つの step と一つの子を受付。S へ既存の PREPARED Attempt を結び、`PlanShellActivations.reserve` と親 counter、準備 receipt、lease、操作 claim を順に通す。支出元と外部曝露は既存経路と共有。手動一件の call slot は 1、Grant 消費は 0。発行権限の新規付与や上限の追加はない。送信直前にも現在の選択、権限、承認、期限、親の発行状態、子、受付入力、操作の独立証跡を確認する。ネットワーク応答を待つ間は C の transaction や親の排他を持ち続けない。
5. Plan HTTP の既存検証に業務検証を追加し、検証を通過した本文のみ S に採用する。親側の採用・保護応答版を確定し、C の親コマンドに SAVED と参照を記録。S の操作、承認、予約、原応答、検証済み本文、親版・使用量を照合して独立した採用像を記録する。C の業務投影はその後の別 transaction。結果が有効なら REVIEWABLE、別評価なら EVALUATED、提案なら PROPOSED。外部実行の成功だけで受領済みにはならない。
6. `accept` は保存した版・digest と必要な評価証拠を検証し、現在の承認を C の writer で再確認。親の排他内で取得した最新状態から ACCEPTED に進む。同じ値には同じ receipt を返す。既受領版の内容や受領者を変更しない。通知・自動実行を起動しない。
7. `propose-fix` は人が受領した現行版の有効な指摘だけを別件で起票する。別承認の一ファイル、指摘 ID、パス、旧 hash、非空の変更を検証。`TextChangeSetService` が現ファイルと元の本文も照合し、提案だけを保存する。C の参照と同一 transaction で、通常提案の古い履歴整理も起動しない。既存の保存上限に達したら拒否。保存後の再提示でも Change Set の参照・基準・案の整合を確認する。

C の一 transaction では `DataSourceTransactionManager` 配下の同じ接続を使う。呼出元の未確定 transaction への参加を拒否する。親の排他で受付、停止と現在権限の変更を順序付ける。S、C、独立媒体は分散トランザクションを組まない。C のイベントはコミットより先に独立証跡を確定し、不一致は保留する。独立媒体だけ進んだ状態から DB の版や証拠を生成し直さない。

## 目録・静的検証と履歴

- 通常資料は相対パス 1〜16、評価基準 1〜32、重複なし。さらに既存の単一グループ入出力上限と権限積が効く。対象範囲、順序、引用先 ID、パス、SHA-256、引用の実在と行を検証。本文全体の意味の正しさや評価網羅性は認定しない。明示された未実施項目を残し、複数資料では R36 の資料横断の意味検証を未確認とする。
- repo は明示した repo ID と SHA の形式を検査し、列挙外を除外。ホストは実際の承認対象ファイルの digest を基準にする。Git を呼んで指定 commit との同一性を証明する機能、ビルド・テスト・自動探索は提供しない。
- 教材は固定した順番で本文だけを既存の抽出器に渡す。説明に先立つ前提、暗黙の前提、環境欄、説明済み用語を記録する。前ページまでに説明がなければ未確認。必要ファイルをたどらず、演習・実測・読者の習得を保証しない。順序変更は新しい承認対象。
- 1 応答の新しい指摘は最大 128、過去からの持越し込み 256、1 依頼は 16 revision まで。ホストが id・rev・位置・メッセージ等から採番。位置はパスと行、引用は単一の出現箇所を求める。同じパス・基準・メッセージが一意なら旧 ID を引き継ぎ、明示された previous も検査。曖昧な一致や架空の参照は拒否する。
- NEW、CONTINUING、CHANGED、RESOLVED、REOPENED、OUT_OF_SCOPE、UNEVALUATED を区別。解消報告は旧指摘との一致、変更後の資料と引用 hash、明示した解消、応答内に未実施申告がないことを要求する。意味上の解消は人の確認を要する。未掲載は未評価または対象外。基準や記述の変更で対応を証明できなければ別の指摘として扱う。以前の行を変更しない。
- 再レビューは旧 root の停止を確定してから新しい業務版を作り、対象に含めた旧指摘を新しい送信内容として再承認する。審査中・不明な外部操作を別名の受付で自動再送しない。

## 停止・保留と復元

|状況|扱いと手順|
|---|---|
|承認前、取消、期限切れ、epoch 失効|元の権限を再使用しない。本人は status、stop、既存の attempt / budget で調査する|
|親停止と遅着|共通停止意思、S 停止、確認の順。未受領の版は CANCELLED、既受領は履歴。停止後に新しい受領や提案を起こせない。外部の停止完了は別の証拠が必要|
|送信断・UNKNOWN|同じ run は再発行しない。POSSIBLE、観測済み小計、未報告 UNKNOWN、予算拘束を残す。stop は外部停止や課金停止の証明にならない|
|C 投影未完了|status で Run と親・操作を照合。現行の RUNNING で採用像と全証拠が残り停止前なら reconcile で既存 S 版だけを投影する。変更案の DB 保存がロールバックされた場合も同じ条件。新しい HTTP は発行しない|
|版・履歴・独立媒体の欠損|信頼済み再提示、受領、追加発行を拒否。診断には HELD と未確認範囲、確認可能な直近の使用量を残す。旧署名を補完せず、元 owner が C、S、独立媒体を同じ世代で照合する。根拠を回復できなければ保留を維持|
|再起動|ParentBoot の既存復旧で残留 root を閉じる。確認済みの過去の結果・受領は、元の承認や権限などの証拠もそろう間のみ履歴として再提示できる。自動続行・自動再受領をしない|

実行記録の確認は `/subagent attempt show <plan> --format json`、`/subagent budget usage <plan>`、`/subagent budget exposure <plan>` を併用する。共通 attempt から業務専用の保護応答本文を取り出さない。切り戻しは新規選択を閉じて元 owner が停止と照合を行う。DB の巻戻し、旧経路への自動再送、旧 ID の変換を行わない。

## 次工程

8-F はこの版の独立レビューと main 統合後。指摘や Change Set を参照に使う場合も、実装の目的、権限、テスト、隔離、履歴、Git 判断を別に取る。Phase 9 は上記比較表に加え、旧 Session の継続、購読、監査と未確定曝露、旧 Tool / MCP の利用者を調査し、同等性のない入口を削除しない。どちらの実装も今回の対象外。
