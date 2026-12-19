# Phase 8 受け入れ試験

適用範囲は[最終総括](phase-08-final-assessment.md)と[要求別の証拠](phase-08-evidence.md)を参照。設計上の候補と未選択の拡張は提供能力に含めない。

8-E は [R98〜R102 の契約](implementation-progress/review-r98-r102.md) を適用する。異なる引用位置・曖昧な照合・未評価を挟む再発・停止済み評価・片側復元・Git 宣言と実体の直積を確認する。

8-D の障害注入に DB の片側復元、同一 boot 内の証跡欠損、別スレッドの期限切れ、配送世代の交代を含める。[R93〜R97 の再検証](implementation-progress/review-r93-r97-verification.md)

8-D の D1〜D3、A2、R59、R60 は [試験結果と未証明事項](implementation-progress/phase-08-d-verification.md) に記録した。

8-C4 の [C4・A3・B3・CX の対応表](implementation-progress/phase-08-c4-verification.md#受け入れ試験) で製品経路と既存共通試験の範囲を区別する。

8-C3 の [C3・A2・B3・CX の試験対応表](implementation-progress/review-r83-r87-verification.md#受け入れ試験) で通常予約、共通基盤、管理対象の実測を分ける。

C3・A2・B3・CX の [製品経路、競合と障害注入](implementation-progress/phase-08-c3-verification.md#受け入れ試験) は元発火の累積数と再配送による増分を区別する。

C2・A1・B2・CX は [反例と実測](implementation-progress/review-r78-r82-verification.md)、長期性能は [R82](implementation-progress/review-r78-r82.md#r82) を参照。

8-C2 の適用範囲は[単独 DAG の限定 Host](implementation-progress/phase-08-c2.md)。C2・A1・B2・CX、R77 の試験と適用外の組合せは[統合と検証](implementation-progress/phase-08-c2-verification.md)を参照。

C1・A2・B2・CX は [R74 の対応表](implementation-progress/review-r73-r77.md#r74) と [R73〜R76 の障害注入](implementation-progress/review-r73-r77-verification.md) で具体化した。C2 では [R77](implementation-progress/review-r73-r77.md#r77) の並列予約・受領・停止を単独 DAG で検証した。

C1、A2、B2、CX の実施範囲と結果は [Goal 統合の検証](implementation-progress/phase-08-c1-verification.md)を参照。

8-B 以降は [R68〜R72 の検証記録](implementation-progress/review-r68-r72-verification.md)にある旧 JVM、予約・発行・現値の部分復元、原資別の上限縮小、保留の各試験を B1〜B4・R58a〜c と併せて実施する。

8-A 以降の着手・受け入れ条件は[親 Host 契約](parent-host-contract.md)に従う。[R63〜R66 の必須回帰](implementation-progress/review-r63-r67-verification.md)を A1〜A3、R56、R57 に加える。R57c の 20 は設計例。標準 HTTP Fixture は 34 × 2 = 68 で再配送増分 0 を検証する。

以下は**後続で作る試験**。既存の根拠は[現行調査](current-implementation-inventory.md)。今回の実行結果ではない。各行は public 入口からの期待値と、台帳を直接検査する条件を組にする。

## 特性化と TDD

| 単位 | 現在利用できる試験 | 変更前に追加で固定する境界 |
|---|---|---|
| A | DelegationServiceTest、SubAgentParentApprovalTest、PlanShellExecutionTest、DurableRunRegistryTest | 同 owner 別 slot と Run UNIQUE、managed.owns の分岐、Shell 専用と現在の親判定、detach 中の通知 |
| B | SqliteDelegationLedgerTest、SqlitePlanDispatchOwnershipTest、DelegationApprovalReceiptTest | 一系統の owner 拘束、grant の上書き前情報、旧 debit と scope の全体集計、reserved=2 の途中終了 |
| C1 | ManagedPlanPreparationTest、GoalDelegationReservationsTest、GoalRecoveryTest | 通常の親予約が同じ Goal を含む場合の減算回数と再評価 |
| C2 | SubAgentDagServiceTest、ParallelSubAgentDelegatorTest | graph / child 一括保存と resume UUID、現行 partial の独立枝 |
| C3 | PersistentAgentSchedulerTest、AgentScheduleDispatcherTest | claimDue の予定値、interval / cron の coalesce と不確定発火 |
| C4 | DotCreationReplayTest、DotPersistenceConcurrencyTest、DotResumeIntegrationTest | owner、submission 重複、検証と再開の時差、Goal 付き親の拒否 |
| D | PlanAppServerRpcTest、ManagedAppServerTurnTest | 旧限定 reader と managed maxReads=0、拒否応答・割込順、相関欠落 |
| E | ExternalReviewHistoryTest、MaterialReviewCommandTest、BeginnerReviewServiceTest、ClaudeCodeReviewsTest | 旧 Session 一回継続、指摘の対応、提案保存と履歴反映の切断 |
| F | ImplementationRequestServiceTest、IsolatedImplementationServiceTest、CodexImplementationAdapterTest、ClaudeImplementationAdapterTest | 旧 commit 時点、merge-claim、dirty 保全、既存の親評価と客観判定 |

変更前の Characterization に続き、t_wada 流で一つの失敗を期待理由まで確認し、最小実装で Green、責務を整理して再実行。単体は純粋なキー・権限積・状態遷移、契約は実 Repository と Adapter、統合は独立 Connection・再起動、E2E は v1 設定と CLI / Application、実承認、台帳、制御した transport / process、観測、結果確認まで通す。

## 受け入れケース

| ID | 入力・障害注入 | 必ず観測する結果 |
|---|---|---|
| A1 | 親 LLM の認可済み Plan HTTP と Local を別々に実行。返答消失後の再配送、同じ Task の別 slot、別 Session からの偽装 | 同じ receipt と発行一回、別 slot は別の子、越境拒否。親枠と停止版を全子で共有 |
| A2 | ハンドル取得前、claim 前後、採用 CAS 前後で親停止・異常・detach、期限・認証・Policy 縮小 | 停止先行は採用ゼロ。既発行は UNKNOWN と後着証拠、採用先行は履歴不変。通常 /resume に新規発行なし |
| A3 | 承認直後、通常 Run 予約途中、投影直前で停止し DB を再オープン | 既決定と予約を使い回さず、採用後は同じ版を一回だけ反映。通知不明は明示 |
| B1 | A/B の別 Project・別 Grant が同じ scope の最終一枠、次に同じ lineage の別発火が lifetime 最終一枠を競合 | 各々で成功最大一件。scope、grant_debits、親 receipt と実送信を照合。旧 CLI・別 Profile・別名からも上限不変 |
| B2 | 同一 Activation の二 node、同じ Operation の複製、分割と修復、親の最後の一枠競合 | 発火上限を越えず、Attempt は初回だけ debit、各 ordinal は一意。元の Goal と親ラッパーで二重引落なし |
| B3 | 重複目的、枯渇と別候補、取消・再承認・改名・設定削除・boot 変更、別用途への再登録 | 合算・差替えなし。旧版、失効、消費と UNKNOWN を保持し、別用途には新しい人間決定が必要 |
| B4 | 旧一系統を未確定ありで移行し再適用。旧情報欠落、片側 DB 復元、witness だけ新しい、期限後の再 claim | 再適用で総数・ID・参照不変。帰属不明は scope 停止。新しい Grant に残枠が複製されない |
| C1 | Goal の通常呼出と子が競合、pause / resume、stage 変更、再評価、待機、取消、再作成 | 同じ物理枠は一回、未発行証明なしの返却ゼロ。UNKNOWN 子を飛ばさず、完了条件は既存 gate で判定 |
| C2 | A→C、B→D を逆順完了、A 不明、部分継続と停止設定、wave 間再起動、同時 resume | C 保留、D は許可時だけ一回。graph の元 ID と残枠を維持し、古い revision を拒否 |
| C3 | 同じ due に二 worker、DST、遅延、長時間実行、重複イベント、再起動、Grant 失効 | 元予定に一受付、履歴の実開始は別。過去回を埋めず、保留発火を自動再実行しない |
| C4 | Dot の同じ依頼を別 worker・member で再配送、同じ submission で本文交換、期限後の通知、再開 intent 障害 | 同内容は同じ receipt、入替・代理承認拒否。人の検証前は未採用。MCP と委譲の二重発行なし |
| D1 | 正常一件、別 thread / turn / call、名前空間、余分な引数、path・リンク・秘密・サイズ、直接 Shell 要求 | 許可した固定資料だけ実行、権限外は本文送信ゼロ。未承認の空エラーも送らない |
| D2 | 実行可・開示不可、追加承認後の元資料変更、待機中の失効、送信前の停止 | 実行回数と送信回数を別集計。承認 frame と完全一致する場合だけ一回。期限・失効時ゼロ |
| D3 | 実行後保存前、保存後送信前、送信直後の切断、同要求再配送、追加 turn、遅延 usage | K と D が各一意。元と追加の曝露、既知小計を保全。重複応答なし。予算不成立は送信拒否 |
| E1 | 通常 / 資料 / 固定 repo / 教材を個別に request から受領。根拠欠落、ページ順違い、却下 | 正しい版だけ受領可能。検証不能を未確認と表示し、Backend 成功で業務完了しない |
| E2 | 旧指摘の再レビュー、差分変更、旧結果遅着、修正提案直後に切断 | 指摘対応・未解消保持、Change Set 一件。再送・実装・Git なし。旧購読と Session が維持される |
| F1 | 一時 repo で仕様変更、元 tree の dirty、別 Worktree、リンク、想定外ファイル、test 失敗と停止 | 旧許可拒否、利用者領域不変、未受領成果保全。実行者に Git 権限なし |
| F2 | 同一評価者の別名、テスト後改変、評価の再配送、親による受領、異なる artifact | 独立性・同一 digest・人間決定のいずれかが欠ければ commit ゼロ |
| F3 | 正常な評価→受領→commit→merge。各 claim 前後で ref 移動、保護変更、オブジェクト作成後、ref 更新直後に停止 | 二つの独立決定。CAS 敗者は変更ゼロ。成功済みは reconcile で補記のみ、曖昧なら UNKNOWN。実 repo は使用禁止 |

## 競合と品質の判定

テストでは Clock と単調時間、二つの独立接続、Latch / Barrier、書込み直前・直後で停止可能な Fixture を使う。各段の writer 取得前に同期し、保持中に相互待ちを作らない。配送順を反転し、再オープン後に DB と witness、送信 spy、親枠を比較。[障害表](persistence-and-recovery.md)の全行で未発行証明と不明を分ける。実プロセス試験だけ有限 deadline と回収の上限を記録する。Thread.sleep による順序制御は禁止。

実装開始時に最新 main、[DEVELOP](../../DEVELOP.md)、POM と CI を確認。[直前の再現記録](../agent-delegation-phase1/implementation-progress/review-r51-r55-verification.md)の Windows 10,141 件（成功 10,131、失敗・エラー 0、Skip 10）、Shell 116、Claude 31 / event 39、WSL2 197、軽量 CLI 224、構造検査 7 は履歴値。増減の理由と実行環境を示す。

最終実装 SHA で Windows JDK 25 の `.\mvnw.cmd -Pfull,quality verify` と `.\mvnw.cmd -f terminal/pom.xml verify` を基準に実行する。Runtime Fixture の前提と追加プロパティは上記再現記録と最新 CI に合わせる。全体単体・統合、SQLite migration と復元、ArchUnit、全体 Spotless・Checkstyle・SpotBugs、package / verify、Native 設定静的照合、利用可能な WSL2 では Linux 側に配置した関連検証を含める。通常 chat / Provider / Tool / resume、旧親、旧 CLI、Goal・DAG・timer・Dot、六 Backend、管理と復旧を非回帰対象とする。実資格・実課金・本番 DB は使わない。失敗・未実施・Skip の根拠は個別に報告し、古い成功を転記しない。

## レビュー追加試験

以下は未実施の実装受け入れ条件。ID は上の試験と別。各行の「／」で分けた条件をそれぞれ実行する。Clock と単調時計を独立操作し、Latch / Barrier を commit・callback・実送信の両側に置く。制御可能な Fixture、実 writer の別 Connection、別 boot、DB 再オープンで件数を突合する。Thread.sleep は使わない。

各行共通で、記載がない試行は新規発行・新規消費・採用 0、既存の使用量、不明、曝露と旧結果は不変。発行数は Fixture への実送信数。親 HTTP の正常一件は一資料・修復なし、受付・子 Attempt・親予約・Grant debit・Operation・witness・実送信各 1、観測 10 tokens を一回、終端確認時の残曝露 0、正常採用 1 とする。送信後未確認なら曝露 1、採用 0、観測した小計＋不明。CLI の診断は [R23](cli-and-tool-contract.md) の変更操作に対する期待値。照会成功は 0 で状態を検査する。

R56a の「claim 直後」は二通りに分ける。分離経路では確定後に排他を解き、停止 commit を先行させて下表の開始拒否を確認する。連続経路では外側排他内に停止側を割り込ませず、到着を通知した上で開始と解放を進める。開始済み扱いで停止確定後の追加送信を 0 にする。停止完了を待つ Barrier を同じ lock の内側に置かない。

### 親と各 Caller

| ID | 入力・注入点 | 永続状態・発行と会計 | 採否・診断 |
|---|---|---|---|
| R56a | 親停止を admission 前／子登録中／claim 前／claim 直後／handoff 開始後に割込 | 閉鎖版と登録済み全子を照合。前三区間は送信・debit 0。claim 後は送信 0 でも debit と POSSIBLE 各 1、開始後は送信 1、後続片 0 | 全件不採用。閉鎖 3、発行不明 6 |
| R56b | pending 前／直後、元だけ commit、S 確定直後、列挙中、一部配送後、Runtime 終了直後に crash。片側復元／別 boot 競合 | 受付前は成功応答なし。それ以降は pending・receipt・配送記録を再照合し同一停止版へ収束または隔離。追加発行・返金なし | 隔離 6、未到達 5。外部停止未確認を表示 |
| R56c | 終端確認後、採用 CAS の直前／直後・投影前に停止／権限縮小。旧 worker から遅着 | 送信 1、消費・使用量各一回。閉鎖後投影 0、結果版書換え 0 | 停止先行採用 0、採用先行は 1 を保持。配送不可 3 |
| R56d | Local の次の購読・Tool・子生成直前に停止／開始後に取消し Checkpoint 復旧 | 開始前 0、後は開始済み 1 の枠のみ保持。中断記録、再開開始 0、外部 Operation なし | 採用・投影 0、停止 5、未証明 Tool 4 |
| R57a | 同一 batch を slot 保存前／後、S 受付後・子作成前に中断 | 直後の発行 0。元の確定回答があれば同じ step と順で復旧し正常一件。なければ閉鎖 | 採用 1、成功コード 0、対応不明は採用なし 6 |
| R57b | 同時再配送、発行後・応答保存前に中断／応答保存後・親受領前に消失、Checkpoint と承認継続から再開 | 同じ親受付キーの一件のみ。実送信 1、全枠一回。応答消失は同じ版、結果不明なら再送 0 | 受領済み prefix 不変、成功 0 または UNKNOWN 6 |
| R57c | 同一 Task を正規の二位置で許可。発火上限 2・逐次終端／一方を重複配送 | 2 slot、2 Attempt、親・debit・送信各 2、20 tokens、曝露 0 | 採用 2、重複増分 0、成功 0 |
| R57d | 同じキーで別 digest／claimToolId の UUID 補完と再生成 call ID／別 owner／対応不能／親停止 | 元 receipt 以外なし。元 step が証明できれば現状態だけ参照、再選択・再予約 0 | 競合 6、照会 0、越境・停止 3。内容非開示 |
| CX | C1 再評価、C2 resume、C3 同じ due、C4 同一 submission、E 同じ revision を元確定後に再配送／採用後に親停止 | 各一受付、試験用 HTTP 送信 1、予約一回（E 単発は Grant 0）。旧版投影 0。元 DB のみ復元なら保留 | 確定済み採用 1 を維持、受領最大 1。照会 0、不整合 6 |

### 用途の継続と追加送信

| ID | 入力・注入点 | 永続状態・発行と会計 | 採否・診断 |
|---|---|---|---|
| R58a | lifetime 2 消費済み 2 で改名／用途微修正／Profile 変更／取消・再作成／再承認 | 同一 purpose・系列、失効履歴と 2 debit を保持。旧許可は不使用 | 再発行 0、枯渇 3、旧版 6 |
| R58b | 同時に独立新設／既存用途と重複／Session 変更／帰属不明 | 審査履歴版の勝者のみ新組 1、管理操作の送信 0。旧口座が曝露上限なら新用途の送信 0 | 独立承認時のみ有効化 0、それ以外は保留 6、原資不足 3 |
| R58c | 旧履歴不足／復元不一致／分割・統合要求 | 元系列・消費・保留・証跡を維持、残枠複製 0 | 旧移行保留 6、未対応 4 |
| R59a | 専用枠 2 で同じ call 二配送／追加条件のない上限 1／内部回数 Strict または Observed 許可なし | 成功時は実体・turn・K 各 1、P と D 各 1、Grant 0、予約から曝露 2。事前不足なら P/D 0 | 両効果確認時だけ採用 1・残曝露 0。上限 3、強制不能 4 |
| R59b | P 後に上限縮小／D claim 後・write 前に crash／write 後に切断 | 送信は順に P のみ、P のみ、P+D。未確認曝露は 1、2、2。K 実行済みなら各 1、再送 0 | 採用 0、縮小 3 または UNKNOWN 6 |
| R59c | P+D 後に累積 40、70、70、旧 40、D 内訳 30。P だけ／D だけ／双方の効果終端を証明 | 実送信 2、turn 小計 70、残曝露 1／1／0。未報告費用は不明 | 部分終端 6。矛盾なく双方確認し他条件成立時のみ採用 1 |
| R60a | 事前許可／別承認が最短期限直前、同一 RPC へ再配送 | WAITING 中は実体・turn・K・P・追加予約各 1。承認後も元 frame と D のみ一回、送信計 2 | 両効果証明後に採用 1、成功 0 |
| R60b | 拒否／期限ちょうど／親停止／失効／実体消失／別 instance・RPC に遅着承認／待機保証なし | P 1、K 1、D・空・拒否・エラー全て 0。閉鎖記録、P 未確認曝露 1、D は未発行証明時だけ解放 | 採用 0、拒否 3、期限 5、流用 6、能力 4 |
| R60c | 待機中に時計巻戻し／lease 延長要求／停止後に usage、観測期限後に再通知 | 元期限不変、P 1、D 0。期限内の既知量だけ一回、不明を保持し受信終了 | 採用 0、期限 5、照合未了 6 |

### 独立評価と移行

R61b では evaluation 節を丸ごと省略した旧設定でも preferred と管理者最低条件の強い方を確認する。複数候補の提示順を反転しても同じ選定理由と主体になること。F の入力は一時 repo・一ファイルで検査済みの artifact 一版。Local の一回の評価は評価 Attempt・専用予約各 1、Fixture の実測 10 tokens 一回、外部 Operation・Grant・曝露追加なし。判定には人の受領と Git の効果数も含める。

| ID | 入力・注入点 | 永続状態・発行と会計 | 採否・診断 |
|---|---|---|---|
| R61a | 同一実効主体の別名／Run・文脈共有／評価 Role 欠落／編集権あり／親の自己推薦 | 除外理由保存、評価開始 0 | 受領・Git 0、独立性拒否 3 |
| R61b | 三 Policy × 別名・別接続・別 Runtime・量子化の SAME／別基盤 DISTINCT／由来非公開 UNKNOWN。候補順反転 | allowed は固定順、preferred は相違優先し単独 SAME／UNKNOWN なら理由保存、required は相違のみ。選定時一評価、候補不足 0 | 適格時は評価 1、受領は別決定。未証明 4、無権限 3 |
| R61c | 管理下限を緩和／未知値・節内欠落・null／認可失効／実行中 fallback・登録変更／完了時に必要な証明なし | 事前拒否は開始 0、開始後は評価 1 と実測を保持。差替え 0 | 受領・Git 0。設定 2、拒否 3、証明不足 4、版差 6 |
| R61d | 不合格後に候補変更を要求／評価再配送／人の受領時に artifact・基準・条件変更 | 元評価 1、理由と旧結果保持。追加消費 0 | 再抽選 3、同版照会 0、変更時受領・Git 0 と競合 6 |
| R62a | 一時 repo で Local 提案、テスト、評価、受領、commit、merge、各操作再配送 | 提案と評価各一回、各専用予約・実測別計上、Git claim・期待 OID 各一件 | 採用・人の受領・各 ref 更新各 1、成功 0。実配備・同等性・撤去を別表示 |
| R62b | 旧二 Adapter の既存 Fixture、従来の review 継続と新しい購読→API 切替要求 | 旧正常提案は各一件・旧枠のみ。切替による追加送信・資格変更 0 | 旧証拠不変、新経路へ転用 0、未代替 HOLD、拒否 3 |
| R62c | 未受領・未マージ、旧 claim、dirty、owner 不明、復元片落ちの manifest を照合 | 旧要求・判断・Session・Worktree・ref・証拠と全拘束を保全。Git 変更・撤去 0 | 同等性 PARTIAL / UNVERIFIED、撤去 HOLD。照会 0、不整合 6。実切替試験は Phase 9 |

## C4 の追加回帰

[R88〜R92 の検証記録](implementation-progress/review-r88-r92-verification.md) の反例を維持する。件数だけでなく同じ件数の別内容、版の欠落、取消後の片側復元、キューと入場の間、否定的な検証の再配送、POLL と HOST の最終枠を試験する。長期評価は [#704](https://github.com/mikoto2000/rei/issues/704) で追跡する。

## 8-E の実測

E1・E2・A3・CX の製品試験、障害注入、台帳の件数照合と残る制限は [8-E の記録](implementation-progress/phase-08-e-verification.md) を参照。

## 8-F の受け入れ実績

[検証記録](implementation-progress/phase-08-f-verification.md)で F1〜F3、A2、関連 CX、R61・R62 と片側復元を追跡する。合成 repo、制御モデル、実 Git、実 DB の確認範囲と OS 強制隔離・旧環境切替の未検証範囲を分ける。

## 8-F 独立レビューの反映

[8-F の再検証](implementation-progress/review-r103-r107-verification.md) で停止の部分確定と証跡欠損、時計逆行とプロファイル失効、根拠の不足、旧版と次版の片側復元を検査する。
