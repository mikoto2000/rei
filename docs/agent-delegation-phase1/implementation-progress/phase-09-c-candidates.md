# Phase 9-C　切替候補と証拠の対応

[判定と条件 ID](phase-09-c-readiness.md) · [性能上の境界](phase-09-c-performance-impact.md) · [次に絞る操作](phase-09-c-scope-proposal.md)

## 比較方法

[9-A の経路](phase-09-a-routes.md)・[保全表](phase-09-a-storage.md)・[診断](phase-09-a-inventory.md)・[R113〜117](review-r113-r117.md) と現行 [Comparison](../../../src/main/java/dev/mikoto2000/rei/subagent/inventory/Comparison.java) を出発点とする。以下は 9-A の分類を細分した評価。各行に下記の共通条件と該当 Backend の条件を重ねる。B 番号は後表を参照。

- **保存**は新旧で再利用できるデータ契約、**業務**は同じ権限・操作・結果を提供する範囲。E = EQUIVALENT、P = PARTIAL、N = NOT_EQUIVALENT、U = UNVERIFIED、対象外は NOT_APPLICABLE。コピー前後の一致だけで E にしない。
- **候**は隔離比較だけの CANDIDATE（C）または HOLD（H）。未代替 UNREPLACED も H。**復**の I = ISOLATED_ONLY は明記した合成断片の最新整合点の照合まで。H = HOLD は該当標本での復元証明なし。破損側はすべて H。**着手**と**実切替**は独立判定。いずれも H = HOLD。I2〜6 の全てを満たす行はない。

## 操作ごとの判断

|入口・対象と新旧の差|保存|業務|候|復|着手|実切替|適用できる証拠・不足と固有課題|
|---|---|---|---|---|---|---|---|
|手動 Local。旧 `/subagent` の定義→v1 Role・Profile・Policy、子 Run と結果|P|P|H|I|H|H|01/08/10 の子・同名予約・checkpoint。削除後の .local-owners と R21、旧 Tool・定義の復帰権限が未解決|
|手動外部。旧 `/agent` と既存 Plan → `/subagent plan`・run の固定入力と検証済み応答|P|P|H|I|H|H|01〜09 の承認・残枠・別名。動的資料・旧実行体の owner を引き継げない。#733|
|親 LLM の delegateTask・SubAgentTools → ParentBoot と元 Caller の固定 slot|P|P|H|I|H|H|05〜11/18。StandingPlanDispatch・親 step の Grant、受領順・停止版、親 Tool 全体の対応なし。#735|
|Goal 元開始→固定1〜16件逐次、試行ごとの子結果|P|P|H|I|H|H|10/18。#746 の世代別停止は別試験。元 Run、再評価・停止受付の復元と委譲閉鎖の連結不足。#732|
|DAG の graph・node 並列→固定 wave の予約・枝別受領|P|P|H|I|H|H|10/11。後続 Local のみ依存本文、Plan は順序のみ。正規子 UUID・動的 graph・枝別再開なし。#699|
|PersistentAgentScheduler の発火→固定1枠、元 due と受領|P|P|H|I|H|H|11/12。旧発火と再配送拒否まで。正規定義での受付・boot 越し発行権未証明。#701|
|DotDelegationService の依頼・投稿→固定一名、lease と結果|P|P|H|I|H|H|11/12。旧 POLL と HOST の別担当、元 WAITING の resume intent。動的チーム・元投稿の正規受領不足。#704|
|通常資料。旧二種の review / reviewParallel / rereview → 8-E 固定資料・指摘・独立評価と本人受領|P|P|H|I|H|H|01/09/14。旧 ExternalReview と固定 rev は別系列。正当な前版・解消・受領の連鎖なし。#709|
|Repository Review の作業域参照→申告 SHA と固定資料|P|N|H|H|H|H|14 は履歴形式のみ。実 tree と依存文脈の検証・権限まで再現しない|
|Tutorial Review の BeginnerReviewService → 固定指摘|U|N|H|H|H|H|01/14 で教材固有の静的根拠・出力・履歴を証明できない|
|**T0** 保存済み一件置換の内容と hash 束縛だけ|E|U|C|H|H|H|適格な A 標本限定。14 の復元自体は I。正規二 ID の復元に使えず、U1 比較だけ。#722|
|**T1** 新規一件の提案保存・ID 返却。旧 review 結果→固定 PROPOSE|P|P|H|H|H|H|14/18。新規受付の同一性、旧履歴の枝刈り、受領証跡・排他・復帰に差。#709|
|`/agent codex implement`・`claude implement` 直接要求→合成 repo の Local 一置換|P|N|H|I|H|H|15。旧 Proposer、テスト、専用 Worktree、未追跡物を保全。隔離・実行権は移らない。#713|
|仕様起票 prepareCodexImplementation と requestCodexImplementation → 8-F 別業務版|P|N|H|I|H|H|15。previous、authorization、旧 receipt、取消・却下版を保持。評価・本人決定は別。#713|
|隔離実装の検査・評価・採否→限定 Host と別主体評価|P|N|H|I|H|H|14/15。未評価・採否待ち・受領済み未統合の区別まで。recipe、OS と担当未立証。#713|
|旧 IsolatedImplementationService の commit → ManagedGit の合成 bare commit|P|N|H|I|H|H|15/16。元基準・OID と claim を保存。独立公開印、実 ref への権限・人間決定なし。#713|
|旧 merge receipt・期待 ref → 別判断の merge|P|N|H|I|H|H|16/18。到達性と CAS 対照。旧 .merge-claim の帰属と片側確定の解決なし。#713|
|continueReview・外部保存 Session → 固定単発|U|N|H|H|H|H|01/03 の ID や終端記録だけでは認証・継続・利用権を復元できない|
|attempt show / stop / reconcile → 元台帳のローカル照会|P|P|H|I|H|H|02〜04/09/18。未確認曝露を保全。別 backend で元応答を再取得・停止できない|
|Host の限定資料取得・追加開示 P/D|P|U|H|I|H|H|09/13。二操作、個別認可・二次承認の照合のみ。実 Runtime 無効。#706/707|
|管理 Shell・Web API・MCP・Slack の個別 principal と受付|U|U|H|H|H|H|10/12 は入口別の本人性・宛先・通知の復元証拠ではない。診断は JVM 管理入口のみ|
|通常チャット・`/resume`・cancel の継続（対照）|対象外|対象外|H|I|H|H|10/17 の checkpoint と要約の保全。現行 RunService のまま。切替対象外|

### 共通の読替条件

1. 旧 ID は installation・Project・root・Session・principal・親 Run/step・元世代に残す。旧受付、未受付、取消済み、再配送を区別する。起動後も現在権限、承認・失効、予約・debit・上限、役割と結果受領者を再検査。本人と管理者を交換しない。旧 writer、既存 statement、別 JVM、Host と lease が残る間は双方の新規受付を閉じる。旧 ID は権限内の照会・停止のみ、非対応の再開は保留。
2. [保全表](phase-09-a-storage.md)どおり S/C/M、独立 witness・所有印、保護 Snapshot・結果、Artifact、未追跡物と Git を同じ閉鎖点で保全。project 別の履歴・指摘・評価や未受領・未統合成果を原 ID から参照する。停止や期限後に採用を再開しない。外部停止とローカル停止を分ける。Journal ごとの小計・欠損、UNKNOWN、未確認曝露を保持し自動再送しない。切り戻せるのは最新拘束を保った未受付分のみ。各行に B11/17/18 と #722/728/736/737 の規模・容量条件が掛かる。
3. 限定親は明示組立の Local または固定 Plan HTTP。手動外部5種は固定資料ごとに人間の承認、予算予約、claim、witness、結果検証・採否が必要。親の固定 Plan には用途・版・発火と共有枠が加わる。8-E の固定レビューは手動 Plan HTTP。別 Backend の一回性・使用量・停止の証明は転用しない。

### Runtime 別の絞り込み

[能力表](../../agent-delegation-phase8/backend-capability-matrix.md)と[9-A 認証・課金](phase-09-a-routes.md)。組合せごとにさらに狭い方を適用する。実配備での本人・認証世代・隔離と payer 一致はいずれも UNVERIFIED。

|旧→新の単位|保存|業務|候|復|着手|実切替|固有の I2/I5 と B の上限|
|---|---|---|---|---|---|---|---|
|通常接続・旧定義→Rei Local|P|P|H|I|H|H|01/08。親子の接続・モデル枠、ToolPermissionGuard、取消。限定親は Tool なし|
|既存 Plan→Plan HTTP/SSE|P|P|H|I|H|H|02〜07。ChatGPT 登録と旧 X、共有 multi Grant、SSE 終端。精算・remote stop 不明|
|旧 Codex 配置→管理 App Server|P|P|H|I|H|H|03/13。Plan と共通原資、RPC thread/turn と interrupt を区別。P/D は制御環境のみ|
|旧 CodexExternalAgentExecutor→CLI 0.162.1|P|P|H|I|H|H|02/03。旧ログイン・組織不明。管理 Plan 登録、専用 home、stdin/JSONL、exit と両 EOF。旧 cwd・継続なし|
|旧 ClaudeCodeExternalAgentExecutor 購読→2.1.341 API|P|N|H|I|H|H|03/08。R54/55 別決裁、API 間 anthropic-api-shared。result・drain は購読 Session の復旧根拠にならない|
|旧対応なし→Copilot SDK 2.0.12 / Runtime 1.0.125|対象外|対象外|H|I|H|H|03/08 の記録・改名対照のみ。JVM・単一 payer、abort/idle と後着観測。旧入口を作らない|

## 一件置換を境界ごとに再検査

- [旧結果の処理](https://github.com/mikoto2000/rei/blob/d9253a2de31bfcae5ebd0184197bdf313210167a/src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentDelegationService.java)の `proposeFix` は当該 Run での Provider を指定した本人の明示的な提案依頼、同じ Project・実 root・Provider の成功済み旧レビュー ID を要求する。Run 単位で外部委譲を claim し、成功かつ取消なしで `stageFix` へ進み、レビュー対象内の draft を `propose` に渡し保存 ID を結果へ返す。[固定レビュー](../../../src/main/java/dev/mikoto2000/rei/fixedreview/ReviewService.java)は元担当・本人受領済みの最新 revision・結果 digest・有効な指摘（NEW / CONTINUING / CHANGED / REOPENED）・対象 path と資料 digest を拘束し、[propose-fix](../../agent-delegation-phase8/implementation-progress/phase-08-e.md) を新 ID の rev 1、別計画・別承認で起票する。決定時に再認可して PROPOSE の結果と change を記録する。独立評価は `implementationCandidate` の追加要件。同メソッドの評価・receipt・proof は後段向け証拠に限る。`ReviewFixture` の明示組立で `reviewProposal` を注入する。production Host の利用権はない。
- [共有サービス](../../../src/main/java/dev/mikoto2000/rei/core/TextChangeSetService.java)は作成時の実 root、正規相対 path、現ファイルと等しい非空 baseline と変更後本文を検査。UTF-8 の SHA-256 を h とし、`h(NUL結合(project, root, path, h(before), h(after)))` を保存する。ID・申請元・本人・rev はこの式に含まれない。異なる受付の同一 digest を統合しない。同じ受付の再配送には元受付への対応付けが必要。`owned` は Project と実 root を検査。`inspect` は現ファイルも照合する。`owned → get` は APPLYING の場合 [lease 照合](../../../src/main/java/dev/mikoto2000/rei/core/PersistedReceiptLease.java)で生存を確認できない行を UNKNOWN に更新し得る。U1 の媒体比較にこの照会を使わない。
- [Repository](../../../src/main/java/dev/mikoto2000/rei/core/TextChangeSetRepository.java)で旧保存は同 Project の新しい100件外の一部終端行を guard がなければ枝刈り可能。新保存は同じ DataSource の transaction 必須、枝刈りなし。双方とも挿入時点の同 Project 件数は128未満を要求するため、上限付近で成否が分かれ得る。[ReviewHistory.change](../../../src/main/java/dev/mikoto2000/rei/fixedreview/ReviewHistory.java) は元の Project・root・path・本文を検査し、ID・案・三つの hash・作成日時を含む別の digest を結果に束縛する。T1 での差は内容ハッシュに現れない。PROPOSED は適用許可を表さない。STALE、DISCARDED、APPLYING、適用結果不明や履歴上の却下・未受領を新しい許可へ読み替えない。旧承認、評価、受領は元の対象・版・目的のみ。有効な旧 ID があっても別の適用、実装、commit、merge を開始しない。
- [Inventory](../../../src/main/java/dev/mikoto2000/rei/subagent/inventory/Inventory.java)は C.text_change_sets の全件が非空集合で集計一致、4,096件以内、各10列の非 null・長さ、先頭4列、重複のない小文字 UUID 形式の ID、同形式の Project とその一意な root、PROPOSED、三つの hash を検査する。実ファイルや申請元の認証は検査しない。新規起源 S40/43、連続 COMPLETE、必要な表・列、発行領域等が空、保留理由が INDEPENDENT_RESTORE_NOT_PROVEN / INCOMPLETE / RESULT の範囲内で初めて C。R115 の限定許容を切替へ持ち込まない。`C.external_reviews` が一行でもあれば LEGACY_RESULT が付き、S の operation も空でなければならない。実際の旧履歴・新規発行を同居させると内容 E でも候補 H となる。行の抜き取りや会計の除去で C にしない。
- **旧側単独で成立する範囲**。[ExternalFixProposalTest](../../../src/test/java/dev/mikoto2000/rei/externalagent/ExternalFixProposalTest.java) は前の review ID と保存 ID の対応、明示依頼、他 Project・古い baseline・範囲外・取消後の拒否を検査。新しい Run での再レビューは固定 rev への継承にならない。
- **固定側単独で成立する範囲**。[ReviewFixture](../../../src/test/java/dev/mikoto2000/rei/fixedreview/ReviewFixture.java) の proposal / abort-save は同じ propose-fix から同じ ID、run 再配送と履歴保存失敗後の reconcile で Change Set 一件、元本文不変を検査する。restore-backup は受領前の C だけに戻すと HELD で受領と再提案を拒否。旧 Run の claim と固定側の再配送キーは共通の受付 ID にならない。これらは既存試験の確認で、今回の27件には含めない。
- **交差しない証拠**。A の実サービス対照は異なる ID・同じ束縛を確認する。B14 は一つの合成 ID と `h("delta")`、合成の前版参照、ticket 欠落、本人確認のない RESOLVED を含む。[R120](review-r118-r122.md)どおり正当な受領は未立証。[今回の再計算](phase-09-c-readiness-verification.md)でも不一致。B14 の保存一致と T0 の復元 H は両立する。既存 T0 を U2 の対象に数えない。

## A の18入力から B の18結果へ

[入力と停止条件](phase-09-a-scenarios.md) · [B の構成表](phase-09-b-scenarios.md) · [R118〜122](review-r118-r122.md)。対応番号は同じ。正常な最新点は全47構成で保存一致・業務 UNVERIFIED・隔離照合のみ・実行 HOLD。以下はその内訳。上表の各候補に指定した番号以外へ成功を拡張しない。

|番号・世代|復元して照合できた範囲と拒否境界|
|---|---|
|01 S28〜30|S31 で既存起源、旧レビュー、未使用承認、取消済み子。別 Project へ移さない|
|02 S30/31|旧 lane と独立印、既知29。別名による新規発行拒否|
|03 S32〜35|対象 Journal の既知17、未知2・未確認外部2。POSSIBLE を保持|
|04 S31/33|旧配置・payer 不足、missing/orphan 各1。補完せず保留|
|05 S36|決定のみ、本人欠落、全 Plan 拘束|
|06 S36→37|原資 X の旧名・失効・予約・debit・小計17、LEGACY_UNRESOLVED 維持|
|07 S36→37|帰属ゼロ・複数の双方で全 Plan 拘束|
|08 S37|削除済み Local ID と別名・登録更新、旧 owner・共有制限を維持|
|09 S29〜40 の対象版|保護本文、結果参照、独立証跡の欠損と同長差替えを拒否|
|10 S36/37/C2/39/40|C/S/M 片側巻戻し拒否。GoalRepository の STOPPED・使用2と再 claim 拒否、親 slot SAVED。短い M ID は復号拒否、revision 2・UNKNOWN は別照合|
|11 S37/C2/C3/39/40|旧接続、別 JVM、未登録 DML を別対照込みで拒否。14 の権限不足 C writer も拒否。S36→37 は raw 更新を許すため排他なしの S37 は H|
|12 S39|元 due・lease、既存 RUNNING と再配送拒否。合成 r1 は正規発火不可。Dot の異なる投稿、旧文字列、投影・検証なしの再開拒否|
|13 S40＋S43 対照|P 終端・D 未確定、既知41・不明1・未確認2と独立印。S43 正規対照の既知70は別系列|
|14 S40|旧レビューと固定3版・指摘6・別評価・未受領3・受領0。T0/T1 の正規標本なし|
|15 S40|直接・仕様、未追跡物、却下・取消・未統合1。旧判断を流用しない|
|16 S43|commit/merge 各3境界の ref・OID・独立印。旧基準の更新拒否、業務行だけで確定不可|
|17 旧→40/43、41〜43|coordinator 16中断点・進捗・要約・出所。閉鎖証明と最新点が必要|
|18 S40→43|追加消費・失効・停止・人間判断後の旧点拒否。最新点も未確認外部1を維持|

[RestoredChecks](../../../scripts/rehearsal/RestoredChecks.java)の別配置14〜16は ParentBoot が拒否。元位置の [別 S43 対照](../../../scripts/rehearsal/test_history.py)は S・所有印・独立系列を保持して同じ C を戻し、最新履歴、旧版・再開始・証明不足・別 Session の拒否を検査した。正規の人間決定、再発行成功や無条件の復帰を証明しない。R119 の通常複製は元媒体健全・停止・全一致が必要。作業コピー消失時の隔離復元は停止を継続管理した生存中の監督、封印済みの最新点と独立系列が必要。dirty、監督喪失、巻戻し、欠損なら停止証明を再生成せず HOLD。
