# #704（R92） Dot の長期履歴・retention・併走負荷の評価設計

設計時の記録。統合対象の結果、採用版、見送った条件は [結果と統合範囲](issue-704-dot-performance-results.md) を参照する。

## 対象と基点

2026-12-25 JST、取得した `origin/main` は `d7157ae1be8055db3fa6b36be171927a70c98dfa`。設計ブランチは `codex/issue-704-design`。[#704](https://github.com/mikoto2000/rei/issues/704) のコメントは 0 件。公式 GitHub REST の `PATCH /repos/mikoto2000/rei/issues/704` に `status: In progress` を指定し、別の GET で `open / In progress` を確認した。

目的は、固定一名の HOST が従来の POLL と共有する処理、および Goal・DAG・Scheduler との併走で増える待ち時間と保存量を定量化し、保持期限・復元をまたいで現在性、所有者、既消費、保留、各確定点の一意性を確認すること。R92 は R88〜R91 の統合の前提条件から外れている。評価結果は Phase 9 の個別判断に渡す。

- [#705](https://github.com/mikoto2000/rei/pull/705) はマージ済み。[8-C4 の測定](phase-08-c4-verification.md#性能と残存制限)の POLL 3.879 / 3.882 ms は WSL2 の終了履歴 0 / 1,000 件、未取得 1 件、各 10 回の昇順 6 番目。Local/Plan の約 2.1 / 3.6 秒と S 本体の約 475 / 502 KB も同じ短期の複合試験。いずれも p99 や長期容量の根拠に使えない。
- [#716 の混在評価](../../agent-delegation-phase1/implementation-progress/issue-716-final-assessment.md)はクローズ済み。既存の計測形式、負荷管理、隔離復元資材を再利用できる。[M02/M03 の Dot](../../agent-delegation-phase1/implementation-progress/issue-716-performance-results.md) は既存行の再配送中心で、主な規模軸は Operation 件数。新規 HOST、Dot 履歴の規模、保持期限の境界、POLL への差分を本件で測る。
- [#699](https://github.com/mikoto2000/rei/issues/699) と [#701](https://github.com/mikoto2000/rei/issues/701) は双方 `In progress`。同じ基点の別設計 worktree を確認した。[#700](https://github.com/mikoto2000/rei/pull/700) と [#702](https://github.com/mikoto2000/rei/pull/702) の製品経路を定形負荷に使い、DAG の形状・worker 比較と予定の反復系列は各担当の測定に委ねる。[#703](https://github.com/mikoto2000/rei/issues/703#issuecomment-7984222636) は [#754](https://github.com/mikoto2000/rei/pull/754) のマージでクローズ済み。Windows regression B の実行時間と診断は #703 に集約済みで、過去の遅延原因は未特定。確認時の公開 open PR 一覧は 0 件。ローカルの並行設計・実装の状態は取得時点の観測。

## 現行コードと測定境界

| 境界 | 現行の責務 | 照合・計測 |
|---|---|---|
| POLL | [DotMcpTools](../../../src/main/java/dev/mikoto2000/rei/dot/DotMcpTools.java) の一覧・取得・claim・提出、[DotController](../../../src/main/java/dev/mikoto2000/rei/web/DotController.java) の本人操作、[DotRequestRepository](../../../src/main/java/dev/mikoto2000/rei/dot/DotRequestRepository.java) の配送絞り込み・条件付き状態変更。通常の起票は POLL | 一覧全体、先行する `maintain`、read/query、返却件数・ページサイズ・cursor、claim 勝者と拒否。空一覧と該当ありを分け、固定 HOST が一覧・取得・claim・提出に出ないことを確認 |
| HOST | [DotHost](../../../src/main/java/dev/mikoto2000/rei/dot/DotHost.java) が固定 member・live permit・現行権限と元待機版を確認し、起票／公開、claim／起動、提出、検証、採用、通知、再開の確定を統括 | 公開から claim、保護応答確定から提出、検証から採用・通知、手動再開から worker 入場を分解。新規、同じ応答の再提示、拒否、不整合を別系列にする |
| 結果とレビュー | [DotJob.read/check](../../../src/main/java/dev/mikoto2000/rei/dot/DotJob.java) が S の request/member/receipt/親受付と owner・提出・採用等の独立証跡を照合。`inspectDot` が元の保護応答・子受付等を再検査。[DotReviews](../../../src/main/java/dev/mikoto2000/rei/dot/DotReviews.java) は各決定版を検査。部分検証だけが継続でき、否定は終端 | 各入口の `read`、`check`、`inspectDot` と実 read/不存在検査を別に数える。最新版固定＋過去版数、応答長固定＋検査回数等を変えて傾きを測る。現在性が変わり得る境界間の再検査を同一作業とみなさない |
| 親再開 | [DotResumption](../../../src/main/java/dev/mikoto2000/rei/dot/DotResumption.java) が intent・予約・dispatch・queue・admitted と独立証跡を照合。[DotResumeService](../../../src/main/java/dev/mikoto2000/rei/dot/DotResumeService.java) が C の元依存・通知 fact・checkpoint 版・元 Run の timer と発火証跡を扱い、既存 Scheduler と worker に接続 | 予約、活性化、dispatch、queue、worker 入場を分ける。timer の予約待ち、queue 待ちと照合時間を別計上。`createdByRun` の候補数、`singleFireEvidence` の履歴数を記録し、候補数上限 100 の前後の許容／拒否を機能確認 |
| 保持と排他 | [DotMaintenance](../../../src/main/java/dev/mikoto2000/rei/dot/DotMaintenance.java) の既定 5 秒周期に加え、複数の同期入口が `maintain` を呼ぶ。S の単一 transaction が期限切れ lease/依頼、結果と公開本文・ノート、監査を処理。受領識別子・指紋、member、再開 intent は残る。[ParentBoot](../../../src/main/java/dev/mikoto2000/rei/storage/ParentBoot.java) と [StorageDatabase](../../../src/main/java/dev/mikoto2000/rei/storage/StorageDatabase.java) の monitor は別 | 背景周期と要求経由をタグ付け。同一 phase で transaction の件数と各 SQL の施行／行数、S/C の monitor と SQLite writer の競合、親 mutex の待機・占有を計測。保護応答・独立証跡・HOST 除外マーカーの保持を専用カウンターで確認 |

[DotWriter](../../../src/main/java/dev/mikoto2000/rei/storage/DotWriter.java) の保持用部分索引と `dot_requests_poll(status,id)` は `EXPLAIN QUERY PLAN` で実際に使った計画を確認する。S はスキーマ 43、pom の sqlite-jdbc は 3.54.1.0。実行時は C の世代と各 DB の実設定も記録する。[現行の R88〜R92](review-r88-r92.md) を復元・診断の判定元にする。HOST の保護版・依存版と既存 POLL の receipt replay は、別の期待値を持つ。

## 実装担当に渡す比較条件

### 生成と隔離

- Windows x64 は NTFS の専用ローカル作業領域、WSL2 Linux x64 は Linux 側のローカルファイルシステム。JDK 25、同一の git SHA と Maven profile、同一 seed、試験専用 installation / Project / Session / Run、相互に分離した S・C・独立 witness を使う。Windows と WSL2 がホストを共有する場合も順次実行する。実行レシピは作業ディレクトリと localhost のみを参照し、Local は決定的な応答、Plan は loopback HTTP と制御可能な遅延または応答消失を使う。設定・承認・原資・外部の払い出しは試験用に固定する。
- [DotPersistenceConcurrencyTest](../../../src/test/java/dev/mikoto2000/rei/dot/DotPersistenceConcurrencyTest.java) の可変 Clock・複数 writer 競合と [DotJobFixture](../../../src/test/java/dev/mikoto2000/rei/dot/DotJobFixture.java) の実製品経路を使う。旧 0/1,000 件の `CANCELLED` ワークロードは校正用。大量の背景行は既存 writer と正規 schema で生成し、履歴・保護物の ID と参照整合、分布、件数、行長を事前照合する。実際に起票から再開まで通す sentinel 群を各規模に配置し、合成背景行の性能と実製品の履歴を照合した性能の母集団を明示する。過去 HOST の保護応答・witness・版数は製品所定の経路で生成した代表群を使い、拡張時も現在性や証跡を偽装しない。履歴を作れた範囲と整合性を確認できた範囲を各ケースで記録する。
- Dot 終了依頼は 0 / 1,000 / 10,000 / 100,000 件を必須軸とする。各比較で未完了 stock、同時に渡す仕事、配信比率、POLL のページと Project 範囲を固定する。POLL/HOST 混在は固定した履歴と相互に異なる依頼 ID を使う。通常上限の既定値は active 2 / queue 8、期限 1 時間、lease 30 分、結果保持 30 日、依頼保持 90 日。不明・要レビューも上限に含まれる。排他待ち・飽和のために上限を上げる必要はなく、poller と負荷投入を増やし、意図した満枠は別 outcome とする。
- 基本系列は同じ長さ・版数・期限分布を各規模に適用。追加系列は 1,000 と 100,000 件で一因子ずつ変える。保護応答は共通の受理上限内の小／中／上限近傍を用意し、実 UTF-8 bytes を保存。HOST の決定は部分 0 / 1 / 4 / 16 版と最終 VERIFIED または否定（REJECTED/FAILED）。否定を重ねられる仕様は仮定しない。Dot 再開 intent／元 Run の関連 timer・発火履歴には短／長を設け、全体の履歴数と元 Run 単位で読む件数を分ける。期限切れ比率は 0 / 10 / 50 / 100% を開始案とし、結果本文、公開本文・ノート、監査の該当件数を個別に記録。必要に応じて双方が効く代表交点だけ追加する。

### 負荷の組み合わせ

| ケース | 対照と測定する差 |
|---|---|
| POLL 単独 → HOST 単独 → POLL＋HOST | 同じ履歴コピーと同じ到着トレースで、各経路ごとに混在値から単独値を引き、倍率も出す。混在の分布と POLL／HOST 別分布を両方残す |
| Goal＋DAG＋Scheduler 単独 → 同じ背景負荷＋POLL＋HOST | 定形の Goal 1 系統、DAG は 4 node の固定形状・worker 1、Scheduler は短い定形 tick で投入。比較両側で同じ Project/Session 配置、投入時刻、件数、Fake を使う。各 Caller の差と Dot 側の逆方向の差を出す。共有原資を使う Plan の最終枠は専用の正しさ試験として追加 |
| 保持期限の直前 → 実行と重なる → 初回確定直後 | 各反復を同じ quiescent seed から複製。暖機は基準時刻・別コピーで行い、期限をまたいだ直後の初回更新は試行用コピーで計測。直前の Clock、期限を越えた Clock と背景 `maintain` の開始 barrier、同じ時計で最初の確定を済ませたコピーを使う。要求自身の先行 `maintain` が先に実行された場合は実 transaction の先着順で分類し直す。別ランの定常状態と通常 5 秒周期も記録 |
| poller 1 / 8 / 32 → 飽和 | 同一 App と複数の許可済み論理クライアントで実施。POLL がない対照では poller 0、HOST の到着率は対応対照と同じ。追加の段階は投入率と上限を事前設定し、待機キューまたは p95 の持続増で処理率が頭打ちになった地点、あるいは試験上限を報告。望む状態に到達しなかった試行も保存 |

Local で主系列を成立させ、同じ条件の代表点（基準／最大履歴、単独／混在、30/90 日期限の該当あり）を loopback Plan で確認する。Fake 待ち・実行前 queue・I/O を時間軸で分離する。最初の現行再現は 0/1,000 件、1 poller、各配送の成功と再提示を短く測る。そこから 10,000→100,000 件へ進め、100,000 件のライブ標本と証跡作成に必要な容量・時間を予備測定から外挿して実行枠を確定する。許容 bounds を超えたセルには理由と最大到達点を付け、未実測として残す。

### 標本と計装

- API 全体と各 stage を単調時計で計測し、enqueue／開始／確定／返答で分ける。収集間隔、暖機時間と回数、独立反復数を manifest に固定する。初期案は各 OS 各セルで独立 3 反復、30 秒または 30 操作の長い方を暖機、定常セルは各 stage の独立した p99 用標本を合計 1,000 件目標。nearest-rank p50/p95/p99、生の n、成功・拒否・保留・期限超過・エラーと throughput を報告。100 件未満の p99 は欠測、100〜999 件は参考。retention の初回確定や復元は独立コピー数を明記し、同じ transaction を観測した poller 数で n を水増ししない。試行を平衡順で交互にし、反復別値も出す。
- S/C の一時 JDBC wrapper または同等の試験計装で SQL 区分、begin/commit/rollback、待機と SQL の実行時間、`SQLITE_BUSY`・`SQLITE_LOCKED` の結果コードと拡張コードを記録する。JVM monitor への入場前／取得直後／解放直前を separate spans とする。SQLite writer lock が直接観測できなければ、最初の write 文の開始／成功と commit／rollback の終点で近似範囲を示し、monitor 保持時間と同一視しない。分母は query／transaction／操作に応じて併記し、CAS 敗者、満枠、期限切れ、busy 再試行を区別する。
- `ParentBoot` の `installationFence` と直接同期の関連経路に、待機・保持・呼び出し元のタグを付ける。S/C/独立 witness I/O の spans を内側に記録し、同じ区間を加算しない。witness は存在／欠損検査、内容読み取り、同期書き込みを区分する。各 operation/stage で `DotJob.read/check`、`DotReviews.check`、`inspectDot`、`DotResumption`、`DotResumeService` の回数と inclusive/exclusive を紐付ける。計装なしと短い同条件で比較し、付加負荷を併記する。計装は試験専用で、計測した値を経路の判定やキャッシュには使わない。
- 定常の背景と区別した一次帰属は、POLL 一覧の前置 `maintain`、HOST の同一操作中の繰返し、版数・保護応答・timer 読取りの増分、共有 mutex／DB wait を候補にする。呼び出しが同じでも C/S と witness を別の確定点で読む場合は安全上の別責務。保存済みの query plan と回数で特定できるコストと、時間差だけで推測したコストを明示する。

## 保存量と復元検証

- 索引・正規 writer を備えた同一 seed の複製を使い、生成前、事前、保持処理中の観測点とピーク、初回確定直後、通常の checkpoint 後、復元前後を採取する。S の `dot_requests`、`dot_members`、`dot_receipts`、`dot_audit`、`dot_resume_intents` と `delegation_parent_admissions` の Dot 分、C の元依存・通知 fact・checkpoint・timer/発火履歴、関連 Operation・debit・late usage を数える。本文のある行と tombstone、保護応答版とその論理バイト、独立ファイルの種別ごとの個数・論理バイト、S と同居する `.dot-host-*` マーカーを別に記録。DB/WAL/SHM は媒体別のファイル長、確保領域を取れる OS では別列。checkpoint の有無と page/freelist を記録。同じバイトを DB 本体の合計と保護応答の内訳に二重計上しない。
- 正常と fault の復元は [9-B の資材](../../agent-delegation-phase1/implementation-progress/phase-09-b.md) と [#716 の隔離復元](../../agent-delegation-phase1/implementation-progress/issue-716-recovery-results.md) を起点にする。停止した同期点で現行の backup／整合性検査を用い、S、C、独立 witness、保護応答、関連する元 Run のデータ／設定と `.dot-host-*` の由来を manifest に残す。S だけの正式 backup を全体復元の証明に使えない。空の試験領域で世代・integrity check、全媒体照合、read-only 診断を実施し、隔離復元・読取り・実行可否の結果を個別に取る。
- 正常な停止済み全媒体、S のみ古い／C のみ古い、witness または保護応答だけ欠損、停止後の古い timer または古い依存版、別 boot と元 owner/権限の変化を試す。復元対象点は提出前後、検証・採用・通知、intent／予約／dispatch／admitted の代表的な確定前後。retention の前と後を各々含める。片側差し替えは停止済みのコピーへの故障注入とし、現行の診断と拒否を照合する。
- 復元時の Clock はバックアップ時刻より現在側に固定し、現在時刻の期限判定を保持する。各復元点で POLL の同一 receipt 再提示、別内容拒否、HOST の別方式からの流用・claim 拒否、元処理の状態照会、再検証／採用／通知／再開の要求を実製品入口で行う。確認済みの適法な replay では既存 ID／receipt が返り、意図不明・片側差分・停止／撤回・元 permit 消失は `UNKNOWN`／`INCONSISTENT`／保留または所定の拒否へ進む。比較は具体的な状態と理由で判定する。保持期限後の HOST 詳細は、元のレビュー記録や結果が不足すれば現在の診断動作を記録し、原本を ACK から再生成しない。保留は再送・返金・再実行の許可にならない。
- SQL 集計に加え、独立ファイルの前後、Fake の発行・結果・遅着使用量、親イベント、timer 予約・入場のカウンターを照合する。既消費／未確認曝露は維持。新規発行・追加 debit・再採用・再通知・再開・worker 入場は拒否系列で全て増分 0。正常な同一試行の再提示は request/member、受付版、receipt、通知、予約、admitted が各確定につき一意。停止／失効と遅着結果が競合するセルでこれを確認し、別 owner に権限を移さない。全媒体が同時に過去へ戻る場合の検知、実クラッシュ時の媒体耐久性、外部停止は別途検証が必要。

## 受入条件と判定資料

| #704 の条件 | 合格をレビューできる資料 |
|---|---|
| polling、受付、claim、検証、照合、親再開、retention の分布と処理数、SQLite と親 mutex | OS × 規模 × 模式 × poller × 保持 phase ごとの表、単独／併走の対応 ID、各 stage の n と p50/p95/p99、throughput、transaction・writer lock・monitor の待機と保持、busy/locked/CAS、Fake 待ち、欠測・拒否理由 |
| 容量と復元 | 各媒体の前後・ピーク行数とバイト、保持処理の影響と状態別差分、復元入力の由来、全媒体・片側・欠損の期待値／実測、既消費・保留・一意性・増分 0 の直接照合 |
| HOST／Job／Resume の責務と重複コスト | 入口／stage 別の呼出し数、SQL 計画と transaction、C/S/witness のファイル処理回数、排他 span、同一ケースで両方の構成に共通の操作と片方にだけある操作の時間差、安全契約を保つ改善候補か現状維持の判断 |
| Goal／DAG／Scheduler との併走差 | 背景単独と背景＋Dot の対応行、Dot 単独と背景＋Dot の対応行。定形負荷の fixture 版・入力と共有条件を添付し、#699/#701 の専用系列と #703 の CI 指標は各ソースを参照 |

異常な二重確定、保留の解消や権限・会計契約の逸脱を観測した系列は止めて証拠を保全する。性能判断は同一 OS・同じ操作の対応差と反復の再現性で行う。劣化が再現した場合は #716 の調査目安（対話 p95 1 秒、停止受付 2 秒、1,000 件比の中央値 10 倍かつ 100 ms 以上、復元 60 秒等）を参考に原因と優先度を整理する。R92 独自の SLA は未定であり、これらの値は製品保証や Phase 9 の一律ゲートに含めない。SQL 計画、保持書き込み頻度、確定点内の余剰 I/O に絞って改善を比較する余地がある。検証省略、過去データだけの判断、保留証跡の削除を用いる案は対象外。

## 再現と並行作業

- 実装は専用ブランチの opt-in テスト／ハーネスとする。製品入口の校正は JDK 25 と依存のある隔離 checkout で `./mvnw -o -Pfull "-Dtest=DotPersistenceConcurrencyTest,DotSnapshotRetentionTest,DotResumeIntegrationTest,DotCapacityTest" test` を用いる。Windows は `./mvnw.cmd`、WSL2 は Linux 側 checkout。`DelegationShellIntegrationTest#dotFixedReview`、`PlanShellExecutionTest#dotFixedReview+goalAndDotShareTheLastSlot`、既存 [Linux selector](../../../scripts/DelegationLinux.java) と [DotCheck](../../../scripts/rehearsal/DotCheck.java) を製品の正常・復元対照に使う。校正実行と本測定は別枠で行う。新ハーネスの呼出しは実装時に固定し、Windows/WSL2 の実コマンド、起動引数、必要データの生成コマンドを成果物に記載する。
- run manifest に基点・ハーネス・集計スクリプトの SHA、OS／カーネル、CPU・コア、メモリ、ディスク種別・FS・空き、JDK/JVM、sqlite-jdbc と SQLite 実版、schema・PRAGMA・writer 設定、保持・上限・seed・Clock、Fake の応答サイズと遅延、実行順・暖機・反復、CPU/GC/IO などを収める。生データは run ID、対応対照 ID、case・反復・queue・operation・stage、開始／終了 ns、outcome とカウンターの NDJSON/CSV。SQL は識別子と計画を保存し生の本文を出さない。容量・復元は整合点、ファイルハッシュと数、前後 ID と状態の集計、Fake のカウンターを合わせる。独立レビューは集計の再生成、必須セルの n、採用外 run と理由、媒体の一致、保持前後の結果を再検査できることを確認する。
- #699/#701 と併走する他担当には基点、環境 manifest、Fake、標本の定義、重い測定枠を共有する。設計・軽いコード確認は並行可能。重い計測とビルド・CI・seed 生成は同じ物理ホスト／ディスクで同時実行せず、枠の所有者を記録して排他取得後に開始。予備測定で DB/WAL、証跡、復元 clone と一時領域のピークを見積もり、負荷・メモリ・空き容量と予定時間を確認。空きや負荷が基準を外れたら、そのセルを中止して実行順と理由を残し、再試行する。本試験の予算は予備測定後に確定する。
- 初期の部分検証版数、期限比率、暖機と標本数、追加 Plan セル、飽和の定義は本設計の提案。履歴と保護物を正規 writer で作る時間、HOST の retention 後に到達可能な現行診断、ネイティブ SQLite ロック時刻の取得可否、OS ごとの容量予算は未確認。予備測定で固定し、実測できない項目には取得範囲か欠測理由を書く。製品の性能、改善要否、復元の合否は実装・両環境の本測定・独立レビュー後に判定する。
