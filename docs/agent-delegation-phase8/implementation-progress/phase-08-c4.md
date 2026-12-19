# Phase 8-C4　固定 Dot Job

[R88〜R92 の現行契約](review-r88-r92.md)・[再検証](review-r88-r92-verification.md) を優先する。以下は初回実装時点の記録。人間による部分検証からの再判定と一回限りの採用を区別する。

## 着手時の調査と TDD

基準 b870b673c08601cb9566078e68a388137f9c6cd9（#702）。承認 c6fdb8badd922b035fee9832df3f51b828298fe7 の祖先関係を確認し、二ツリーの差分は空。着手時の Dot 44 件成功。

既存 Dot は一依頼一提出。独立したチーム定義・順序付き複数 member の writer はない。人の createHuman は project と session を照合。親の requestParent は EXCLUSIVE、人間入力の category 許可、実行中 Run、checkpoint、Tool 権限、既存予算を確認し、Goal 予約付き親を拒否。DotRequestRepository が S に PENDING を作り、親の場合は dependency と authority を bind し、保存済み tool 応答で WAITING に移した後に公開する。MCP は許可 project の一覧・取得・claim・submit の範囲。claim は期限・親・同時数を照合し CLAIMED。submit は submission と fingerprint で重複を排除し receipt、RESULT_RECEIVED、NOT_REQUESTED を保存。取消・期限切れ、未公開受付や lease 喪失の UNKNOWN は再配分しない。人の verify と依存完了、resume の REQUESTED、既存単発 timer、dispatch の STARTED、checkpoint 受付 ADMITTED、実際の READ_ONLY 実行は別境界。通常経路の特性は DotParentDelegationTest、DotMcpToolsTest、DotPersistenceConcurrencyTest、DotResumeIntegrationTest と再配送試験で固定する。

### 実装前 TODO と対応状況

- [x] S の配送確定と旧 writer・polling 排他、移行復元
- [x] 固定 1 member、現在権限、root と子受付、Local と Dot 専用 Grant
- [x] 提出、人の検証、採用・通知、再開と停止フェンス
- [x] 異常・競合・復旧と直接計数、四 Caller、品質・自己レビュー

## 適用範囲と操作

[正式依頼](../implementation-briefs/phase-08-c4.md)・[受け入れ試験と自己レビュー](phase-08-c4-verification.md)・[旧 Dot の操作](../../dot-polling-delegation.md)

**限定 Host のみ。実環境 NOT READY。** 既存 Dot は依頼、claim、submission、検証、再開が各一系列。今回も固定 **1 member、順序 0、同時 1、固定提出 1 件** とする。Job ID は当該 request の固定定義と世代を束ねる receipt。既存依頼から新しい member や人間承認を推測しない。一つの依頼で人の検証前に親へ内容が流れないことを優先した。複数 member、メンバー間の素材伝播、Goal 付き親、DAG 合成、定期委譲、動的な役割と Tool、他 Backend は対象外。

1. 通常の `/dot request` と `requestDotResearch` は引き続き POLL。Host 自動配線、設定からの任意関数呼出し、外部公開の起票オプションはない。検証用の選択手順は [DotJobFixture](../../../src/test/java/dev/mikoto2000/rei/dot/DotJobFixture.java) と [Shell 統合](../../../src/test/java/dev/mikoto2000/rei/subagent/delegation/DelegationShellIntegrationTest.java) にある。
2. 信頼された組み立て側が同じ S の ParentBoot、DotDelegationService、DotResumeService に DotHost を明示的に一つだけ設置。起票する Shell 本人が現在の Project / Session を選択中で、親が音声でない EXCLUSIVE の実行中 Run であること、人間入力から得た category・期限付き許可、許可 Project、Llm 用 Dot 設定、既存 tool guard、checkpoint、モデル・委譲残数を要求する。Agent 実行スコープから人の判断を呼べない。
3. 設置側が `ScheduledReview.dot` で Tool なしの Local、または `PlanShellExecution.dot` で `dot` 用途に一致する明示 account・model・資料・期待結果を選択する。外部は既存の管理者審査と人の承認を経た Standing Grant のみ。検証は [Plan Shell](../../../src/test/java/dev/mikoto2000/rei/subagent/delegation/PlanShellExecutionTest.java) の loopback に限定した。ユーザーの実資格情報や実課金は使わない。
4. `requestHosted` に元実行、依頼本文、正規 UUID、選択済み Member を渡す。instruction と expected_output は選択値と同一、acceptance_criteria は空を拒否。追加 context_summary と constraints の持込みを拒否する。元の Tool 応答の確定、親の WAITING、公開、checkpoint 待機版確定後に同じ Host が `deliver`。Runner の生出力を親に直接渡さない。
5. 所有 Shell の人が status と result を確認し、判定、根拠、満たした条件の番号を明示して verify する。VERIFIED は全条件が必要。再開は別途明示確認が必要。下記は既存文法を使う操作例。status / result は picocli の出力まで確認し、verify / resume / cancel は製品サービスで試験した。実環境で新規 HOST を作る手順ではない。

~~~text
/dot status <request-id>
/dot result <request-id>
/dot verify <request-id> --status VERIFIED --note "出典を確認" --satisfied 0 --yes
/dot resume <request-id> --yes
/dot cancel <request-id>
~~~

HOST の CLI は R23 の `rei.delegation/v1`。正常な照会 0、所有者拒否 3、矛盾・結果不明 6。存在を秘匿する別 Project や既存文法の誤りは通常 Dot のエラーになり得る。状態には Job・固定世代・親・member・Role・順序・受付・予約・観測使用量・不明・外部操作・検証・応答版・採用・通知・再開を分けて表示する。MATCHED は照合した履歴、UNVERIFIED は確定証明不足、INCONSISTENT は証拠の欠損・矛盾。照合不能時に結果を返さない。実行中の権限、停止の外部到達、再開可能性は別判定。既存 Web、MCP、通常一覧から HOST の状態、成果、承認操作を取得できない。本人確認は信頼されたローカル Shell の範囲で、複数の OS 利用者を一人の principal とする運用は未実証。

## 依頼と会計

- 起票時の権限は既存の `DotDelegationService` に集約する。Project、Session、root、親 Run と task、依存先、起票者 local-shell、実行主体 rei-dot、request、順序、agent、Role、Backend、Profile、構成 revision または開示参照と Grant lineage・承認 digest・decision、call、固定資料、手順、Policy、予算一枠、期限を request と companion の組で照合する。定義変更時は新規依頼と新たな正規受付が必要。値が似た別 worker や再起動後の新規 Run は権限にならない。
- 外部送信は既存 Grant の R34 七条件、R58 用途、R69 独立証跡、R70 旧系列、R71 現在 Policy、lifetime、per-activation、同一原資の上限と未確認曝露の下にある。別用途の承認・別候補・改名を根拠に枠を開かない。選択時に固定した資料を使用し、後から編集されたファイルや先行処理の出力を追加送信しない。起票時に親が消費する委譲権と次の LLM 枠、root の子受付・予約、Grant debit、物理 Operation を区別する。Local は親一枠を予約して一購読、外部 Operation と debit は作らない。
- 既存 `ParentCommands.Batch` の固定一枠に dot/v1/0 を割り当てる。checkpoint の待機版、元権限の交差、claim、現在の構成、停止を発行側でも再検査する。S の親子の予算・予約・端数使用量と使用量不明は既存台帳へ。手動・Goal・DAG・Scheduler と同じ原資で競合する。観測値は既知の小計で、結果不明、課金停止未確認、旧系列の保留をゼロにしない。
- 子出力を検証して保護応答 v1 を固定する段階では、親への採用権限を渡さない。Dot の summary は上限と秘匿処理を通す。request / member / generation / child / 元受付 / 保護参照・digest と提出本文の fingerprint を結合し、同じ generation を submission ID として一回受領する。人の VERIFIED、採用、通知、再開はそれぞれ専用の状態。未提出、PARTIALLY_VERIFIED、REJECTED、FAILED、UNKNOWN はいずれも親の採用不可。再開時に渡すのは未信頼として印を付けた要約で、再開 Run は READ_ONLY。

## 保存順序と停止

C は checkpoint・依存・予定の保存側、S は storage.db。独立ファイルは ParentBoot の保護ディレクトリに置く。同じデータベース transaction という前提を置かない。

| 確定点 | 確認する記録と再配送時の扱い |
|---|---|
| 本人による起票 | S の dot_requests と dot_members を一 transaction で保存。依存先を C に確保し S に bind。owner と request の独立証拠作成後だけ同一 boot 内の permit を公開。保存応答が失われた場合、既存 ID は定義一致時に元の記録を返す。未公開での障害は UNKNOWN。 |
| 親の待機と claim | Tool 応答、親の所有・会話受付 WAITING、C の checkpoint と revision、S の公開値 2 を要求。従来 polling は 1。claim 証拠、固定 receipt の claim、S の checkpoint 番号と同一メモリ permit がそろう前に起動しない。別 Connection の通常 claim は HOST を参照できない。 |
| root・子受付 | 発行前の root 名と child について既存 C、S、独立証拠を検査。root 証拠、C の origin、S の parent_roots を経て固定の slot を登録。R57 の callback 前受付、child 証拠、予約、Local 購読または Plan claim / handoff の既存境界を通す。途中失敗なら元の失敗、予約、既消費と未確認曝露を保全する。 |
| 提出 | 子 receipt・応答参照・digest・使用量下限を独立した .dot 証拠に封印。既存 submit が S の receipt と member 証明、RESULT_RECEIVED、再開 NOT_REQUESTED を同時保存。submission 証拠を記録。親への採用前に子の root は閉じ、以後は C と S の元受付・応答、停止版、使用量、Grant と独立証拠を inspectDot で照合する。 |
| 人の判定・採用・通知 | 検証内容と条件番号をハッシュ化し、人の VERIFIED を証明。採用版は元 identity、提出証明、検証、ACK に、通知版は採用版と元の依存先・親に結ぶ。adopt と notify を別々に先行記録し S に条件付きで保存。C の dependency 完了も必要。同じ人の判定再提示で確定済みの検証・採用・通知は増やさない。 |
| 再開 | 元通知版と checkpoint 版を intent に束縛して S REQUESTED を確定。同一 permit のみ一度だけ既存 scheduleAt に PENDING を作成。元の creator、Project、root、Session、action、時刻・ID を照合して timer 証拠、S の紐付け、C の activate と進める。重複や照合対象 100 件超では保留。別 timer を新規作成して取り繕わない。 |
| 親への配送 | 既存 timer の active claim、元の待機・通知・承認と予約を再確認。STARTED と dispatch 証拠を経て checkpoint の新 Run を予約。ADMITTED はキュー受付。worker 入口で元親 WAITING、引継ぎ元と次版、READ_ONLY、停止・承認・intent を再検査し enter 証拠と S の resumed を一度だけ記録。これは入場確定で、親の全処理完了を保証しない。 |

停止は共通 ParentBoot の発行・変更と同じ mutex で順序付ける。元 owner を独立に確認し stop を先行記録、S の stopped と未完了 request・未開始 intent を閉じ、permit を除去する。破損した提出本文を根拠に取消を拒まない。root.stop とキャンセル配送はこの区間を抜けてから行う。確定済みの提出、採用、通知は巻き戻さない。通知後の取消でも未入場 worker は進めない。送信後の中止は Provider 側の停止や請求終了の証拠にならない。後着会計は元操作に残す。

既存の待機親を持つ発行前拒否に限り、claim なし、元 permit、元証拠、C・S・独立ファイルに起票や消費なしを requireUnopenedDot で照合し REJECTED / EXPIRED と依存失敗を記録できる。未公開、親不明、root 作成途中、予約後、応答消失の状態を一律に解放しない。起票時に既に消費した親の権利を再配布しない。

## 移行と復旧

- S は StorageMigrationCoordinator の **38 → 39**。dot_requests.delivery は POLL 既定、HOST と二値。旧 ID・結果・承認・再開・監査を保ち、既存依頼を昇格させない。dot_members は request 主キー、generation と receipt は一意、ordinal は 0、定義・member・Role・epoch は固定。checkpoint、admission、child、response、digest、proof、reviewed、adopted、notified、stopped、resumed を同じ行で追跡する。配送値と固定情報の更新を trigger で禁止。既存の status,id に加え期限清掃向けに request / result / audit の索引を加える。
- S の五表（dot_requests、dot_members、dot_receipts、dot_resume_intents、dot_audit）と GrantWriter が保護する親受付・会計・操作等で INSERT / UPDATE / DELETE に rei_grant_writer_39 を要求。38 の関数だけを持つ Connection や保持済み文を拒否する。C の既存 ScheduleWriter の対象にも agent_schedule_dot_writer と rei_schedule_writer_dot を追加。管理対象でない通常 timer も同じ writer 世代になる。既存 R68・R83 の確認を残した。
- 旧 JVM は停止し、利用中の接続、polling worker、Scheduler を閉じてから同一時点の C、S、独立 witness、保護応答と関連設定を保全する。ファイルの一部や古い WAL を単独で差し替えない。正式 coordinator によるバックアップ検証と空の領域への復元、migration、再オープンを行う。C の予定表は現行 Scheduler 初期化で世代を照合する。旧版と並走する配備、旧版への DB の巻戻し、管理外 SQL の読み取りや DDL、偽造 UDF、全媒体の協調巻戻しに対する防御は保証しない。共有 checkpoint 全表の writer を一括更新する変更はしていない。
- 片側復元、欠損、異なる boot、取消済みの権限では許可を再生成しない。同一 live owner の元確定に到達できる時だけ既存記録を再投影する。失敗時は新規 Host 選択を停止し、元 Project / Session / request、承認版、activation、attempt と会計・未確認曝露を照合する。live permit が消失した実行は履歴照会と管理者照合に留める。S の retention で本文が消えた後に ACK から結果を復元しない。新旧切替は [Phase 9](../../agent-delegation-phase1/phase1-f/implementation-briefs/phase-09.md) へ引き継ぐ。

## 四つの Caller の再評価

[Goal](review-r73-r77.md)、[DAG](review-r78-r82.md)、[Scheduler](review-r83-r87.md) の判断時期と制限を引き継ぐ。元の業務記録は各 Caller に残し、S の予約と操作、C の受付、独立証拠を ParentBoot / ParentActivation のもとで照合する。M は DAG の保存領域。

| 共通契約 | Goal | DAG | Scheduler | Dot |
|---|---|---|---|---|
| 正規起票 | 人の新規 Goal と GoalDelegations | 単独 graph の全 node を一括確定 | ScheduleReceipts の定義と予定 due | 人の指示を受けた Shell 親と既存 request writer |
| 元世代 | 元 Goal と選択された Run | SavedPlan v2 の graph・元世代 | 定義版、due、発火世代 | request・固定定義・generation |
| root Activation | openGoal | openDag | openFiring | openDot |
| durable admission | step・順序・元予算予約 | 固定 node / slot | 発火 receipt の一枠 | Job receipt の dot/v1/0 |
| 親予算 | Goal の元枠を移管 | 計画の上限と個別予約 | 一発火一枠 | 一 Job 一枠、既存親委譲も消費 |
| Standing Grant | goal 用 | dag 用 | scheduler 用 | dot 用 |
| 共有原資 | GrantBook の同一 scope | 同左、並列でも同じ上限 | 同左、次回も既消費を継承 | 同左、別 alias で増枠不可 |
| 現在権限 | Goal・Run・構成を再検査 | 元版・依存・現在 Policy | 元定義と先行発火・現在 Policy | 元許可、待機親、固定 Member、承認・現在 Policy |
| 停止フェンス | 選択停止と親停止 | root / node 停止先行 | 将来分と進行中を分離 | request の stop、root 停止、worker 入場 |
| UNKNOWN | 受領不明を保留 | 予約済み node を隔離 | 未起票の証明と区別 | 未公開・部分確定を別方式に移さない |
| 固定応答版 | 保護応答と ACK | 保護 v1 と依存 hash | 保護 v1 と発火証明 | 保護 v1 と submission 証明 |
| 結果受領 | Goal の受領記録 | C SAVED と M の receipt | 発火元への受領と次回確定 | 人の検証後に採用・通知・再開 |
| 再配送 | 元 step を再照合 | 元世代の受領済み node は再発行不可 | 同一 due の再 claim で増分なし | 元 request・提出・timer を照合 |
| 片側復元 | 元予約・ACK 不一致で保留 | M / C / S を照合 | C / S と先行証明を照合 | C / S、提出・通知・再開の独立証拠を照合 |
| 旧 writer 排除 | S の共通保護、旧 Host 停止 | S の共通保護、旧 Host 停止 | S と C の予定七表 | S の五表・共通保護と C の既存 timer |
| 独立 witness | root・子・停止・原資 | 同左と .dag | 同左と .schedule | 同左と .dot、owner・request・claim・採否・再開 |

判定の対象は四つの個別経路。Goal 配下の並列 DAG、Goal 付き親の Dot、定期実行からの動的チーム作成は未対応。共通化したのは設置権限、固定レビュー選択、一枠の保護応答・観測下限、親受付と停止。起票・再配送・業務上の採用や通知を共通フレームワークに移していない。

## 後続への引き継ぎ

- [8-D](../implementation-briefs/phase-08-d.md) では固定 member が使える現在権限と、能力追加・資料開示の許可を分ける。親が本人に代わって人間承認を供給しない。元の権限と現時点の権限の積、U3 の独立した再実行、用途別 Standing Grant、同一原資・未確認曝露を維持する。追加開示は R59・R60 の確定境界に従う。Tool 呼出しも R57 の一意受付と R56 の停止を通し、停止後に採用・親再開を行わない。固定応答・通知、旧 writer 排除、部分確定時の片側復元と性能測定を回帰対象に含める。
- Phase 9 は配備排他、ローカル本人性、owner 変更、旧系列の人手照合、retention 後の診断、C / S / 独立ファイルの整合復元、未完了の timer と未確認曝露の扱いを運用で実証する。既存 polling や旧データを削除せず、旧 writer が同居できると仮定しない。実アカウント、モデル、請求、隔離、実行回数・外部停止が証明できるまで実環境を有効化しない。いずれの後続実装にも着手していない。
