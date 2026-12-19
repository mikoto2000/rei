# Phase 8-A　親 Run の委譲受付と停止

**レビュー後の補足**　所有実体、再入、Local の部分使用量と再現手順は [R63〜R67](review-r63-r67.md) が優先する。新規接続には[親 Host 契約](../parent-host-contract.md)を適用する。以下は初回実装時の記録。

[実装依頼書](../implementation-briefs/phase-08-a.md)に対する実装記録。[検証・自己レビュー](phase-08-a-verification.md)と併せて読む。判断は [P8-U1=C](../confirmed-decisions.md)、[R56〜R62](../review-r56-r62.md) と Phase 1 の U1〜U4、R1〜R55 を引き継ぐ。対象は永続 Checkpoint を持つ、明示的に選ばれた親からの単一 Standing Grant の Plan HTTP と、Tool なしの v1 Local。

## 利用者から見えること

一つの親で同じ Task を二度指示したとき、二つの正規の位置には二つの子がある。通信や Tool 応答の再配送で同じ位置を再び受け取ったときは、元の結果版を使う。使用量が不明な場合の表示、子の停止依頼、外部終端と課金停止はそれぞれ別の事実として扱う。

**既定の配備では新しい親経路は無効。** YAML を追加するだけでは開かない。通常チャット、従来の親委譲、手動 CLI と通常の `/resume` は従来の入口を使う。新規の資格情報、実課金、実環境の自動切替はない。

### 確認手順

1. 管理されたホストでのみ、永続化可能な親の Run を選ぶ。下記の構成を満たす検証用ホストは [ParentFixture](../../../src/test/java/dev/mikoto2000/rei/subagent/delegation/ParentFixture.java)。[検証手順](phase-08-a-verification.md)で Local または HTTP の親モデル試験を実行できる。利用者がシェルで任意の root や slot を作成する操作は提供しない。
2. 同じ Project、Session、local-shell 所有者で親の Run ID、root または receipt から照会する。HTTP 子の attempt が分かれば既存の照会も使える。以下の山括弧は実際の ID に置き換える。

```text
/subagent activation show <parent-run-id> --format json
/subagent activation show <receipt> --format json
/subagent attempt show <attempt-id> --format json
/subagent budget usage <attempt-id> --format json
/subagent budget exposure <attempt-id> --format json
/subagent attempt reconcile <attempt-id> --format json
```

3. 全子の新規発行を止めるときは親 Run を既存の取消入口から停止する。HTTP の個別停止は `/subagent attempt stop <attempt-id>`。個別停止で兄弟の停止は証明できない。Local の外部 Attempt は存在しない。親停止、期限切れ、正常終了でも同じ root を閉じる。
4. `stopAcceptance=REQUESTED` は独立 pending または確定記録が見えた状態。`stopFence=COMMITTED` と停止版が正規の停止確定。途中の `OPEN` は S の記録であり実行許可を示さない。独立領域を照合できなければ `UNCONFIRMED`。C の `commands` は稼働中の所有ホストが読める場合に receipt ごとの状態を表示する。S と C の照会は別時点になる。競合時は改めて照会する。
5. 子ごとの `delivery` は PENDING、FENCED または CANCEL_REQUESTED。後二者でも外部停止・課金停止を断定しない。`unconfirmedExternal`、`unknownUsage`、`observedTokenSubtotal` と `billingStop` を確認する。SAVED_RECEIPT は保存版の存在を示し、再実行を許可しない。RECONCILE_ONLY や予約 2、UNKNOWN のときは既存記録と witness を突き合わせる。外部再送・手動の行更新・返金は行わない。R23 の共通 JSON と終了コードを使い、所有権のない照会には内容を返さない。照会成功と実行成功は別。

## ホストの接続条件

- [ChatExecutionService](../../../src/main/java/dev/mikoto2000/rei/core/chat/ChatExecutionService.java) は任意注入の `ParentCommands.Host` をチェックポイント開始後に呼ぶ。Host 自身が対象を明示選択し、未選択なら null。親の権限、設定版、期限を確認し続けられる場合にのみ、正規 project、session、元 Run、task、authority revision、現在性検査で `ParentBoot.open` した能力を返す。通常配布に開放用 Bean は追加していない。試験では同じ `RunExecutionContext.bindParent` に明示結合する。親モデルの応答、HTTP の送信先と Local の接続先を制御する。業務入口、予約、SQLite、保護保存、実際の Spring Tool callback と採否は製品コード。
- ホストは同じ storage root の S と既存 Checkpoint Repository の `parentOrigin()` を使う。DB バックアップに巻き戻されない専用領域を別途用意し、改変、複製、共有、旧 writer 混在を防ぐ。単機のローカル FS、排他ロック、同一ファイルのハードリンク、同期書き込みが必要。別ホスト、コピーの並行実行、信頼できない OS 権限では無効のままにする。
- `requireStandingParent` により現行の親スコープ、EXCLUSIVE、非 MCP、子ではないことを検査する。モデルへ内部 ID や権限変更操作を与えない。承認済みの明示入力以外、通常の一括 Tool、揮発親、応答・順序が不明な継続は新入口にしない。親モデル自身の transport 内部 retry や非同期処理の完全性をホストが実証できない構成も有効化しない。
- Plan は既存の route、登録、原資、固定資料の Policy と一致する人間承認済み Grant 一件が必要。例の Tool 引数は `backendId=chatgpt-plan`、`agent=inspect`、`task=review`、`accountRef=default`、`modelId=allowed`、順序付き `sourceRefs`、`expectedOutput`。この値は試験用で、実環境用の登録情報として使えない。
- Local は明示 `backendId=rei-local`、`agent`、`task`。v1 の Profile type は既存の `rei`。許可 Tool は空。接続指紋と、ホストが検証した単一の非待機購読・内部再試行なしの能力 `parent-single-subscription` を必須とした。一般の実接続には付与していない。未確認、拒否、失効後に従来の Local や他 Backend へ切り替えない。

## 既存経路の特性化と変更理由

| 変更前に確認した境界 | 8-A の取り扱い |
|---|---|
| `SubAgentTools.delegateTask` → `PlanShellExecution.dispatch` → prepare・offer では親 Run がそのまま admission と実行 owner になる。shell activation の run は UNIQUE | 親を検証してから個別の子 ID を生成。元親と同じプロジェクト・会話の子に最初の保護計画を束縛し、既存制約を維持 |
| `sharedLlmReservation` はメモリ上の消費。既存の S マーカーは 0 → 2 → 1。中断した 2 から消費済みかを推定できない | 2 は再予約禁止。Local も同じ親カウンタを使い、再開時に新しい枠を発行しない |
| `claimToolId` は未対応なら UUID を補う。`planTools` と境界イベントは揮発的。通常の `executeResumable` は一括実行へ短絡でき、`BoundedToolLoop` の反復数にも恒久性がない | 親指定時だけ保護した assistant と個別呼出しに限定。全件を事前検証し元 ordinal を使う。従来の一括処理は維持 |
| `RunLlmConnectionModel` の進捗保存は応答前。`preserveToolResults` は callback 後。承認継続に completed prefix はあっても元受付と発行有無を識別できない | C に step と command を追加し、受領は既存の raw-results イベントと一緒に保存。旧 PendingTools の推測変換を拒否 |
| S の writer monitor と SQLite transaction は寿命が違う。送信開始後まで承認 writer が claim を包む保証はない | 既存の短い内側の fence のさらに外側で対象親だけを直列化。外部応答は排他外で待つ |
| 従来 Local は複数 Tool や追加購読を持ち得る。Goal 予約・RunRegistry は別の既存責務を持つ | Local を一購読に限定し、Goal や RunRegistry に新しい業務正本を作らない |

## R57 の保存順序と応答消失

[上位受付設計](../upper-execution-and-activation.md#r57-親の-tool-要求を固定する位置)を次の境界に実装した。

1. `StagnationChatModel` は親指定時、各モデル要求の前に C で元 Run、Checkpoint head、lease、世代を確認し step を一つ確保する。直前の step が ACK 未確定なら次へ進めない。親向けの外側の stream 再試行は行わない。通常の最終回答で終了する場合は root を閉じる。
2. `ToolLoopSupport` は単一応答の保護参照、Tool 登録、ID 重複、名前、schema、全件の順序と prefix を確認。`ParentActivation` は許可した二つの入力に限定し、重複 JSON キーや余分な値を拒否する。キー整列した JSON と SHA-256 で元 owner・版・正確な入力を照合。call ID は相関と元 batch の照合専用。変更時は置換しない。枝 `parent` と `v1:<step>:<元の0始まり位置>` から root 内で一意の receipt を決める。
3. C の同じ transaction で assistant の参照・digest、順序付き batch と全件の READY を保存する。途中で失敗すれば callback はゼロ。CLAIMED を取得した個別呼出しだけに ScopedValue で内部能力を渡す。重複要求は callback を通らず保存版を照会する。S の確定前に所有を失っても別の候補は選び直さない。
4. 子 ID を先に確定し、独立領域に receipt を記録。Plan は同じ S transaction で admission と保護 Attempt を登録し、C に対応を補う。Local は外部 Attempt なしで同じ親子関係を記録する。承認待ちで未発行を証明できるときだけ元 slot に戻す。新しい保護継続は schema 2、旧形式と混用しない。
5. 採用を確認後に S に保護した応答の参照と digest を版 1 として一度だけ保存。C の同じ receipt に版・参照・応答 digest を補記。既存の親 Checkpoint 保存で全件の digest と件数を検査し同じ transaction で ACK を確定する。承認継続の completed prefix は元の位置と応答値が一致する場合に再利用する。
6. 同じ親が生存し現在権限を再確認できれば、C 補記前や親受領前の消失は S の同じ版から取得できる。S の版保存前に中断した場合は既存 Attempt の照合まで。旧 boot、元 capability のない新 Run、失効済み、入力の不一致には業務結果を再投影しない。自動再送や再採番はない。全体の exactly-once、次の推論・通知と ACK の原子性は保証しない。

## R56 の排他と障害時の扱い

[停止設計](../persistence-and-recovery.md#r56-停止の確定と排他)で定めた正規の停止点は **S の root 停止 CAS と停止 receipt の commit**。開始前の拒否と、すでに開始した処理を分ける。

- [ParentBoot](../../../src/main/java/dev/mikoto2000/rei/storage/ParentBoot.java) は storage の正規パスと独立領域を対応付け、JVM の所有者集合と `.parent-owner` の OS ファイルロックを併用する。別名への差し替えは同じ inode への `.parent-owner.identity` と照合する。所有記録だけを失った環境は再初期化しない。独立領域には installation、root、child、pending、done を保存する。既存の PlanRouteWitness と併用し、ファイルを force する。電断時のディレクトリエントリの耐久性・管理者による両方のコピー・共有 FS は未実証。
- 順序は installation 排他 → C の現在性確認・短い更新を終了 → S monitor → S の claim transaction 終了 → 再検査・既存の witness → config → 承認 fence → lease 検査 → 非待機 handoff。採用は外側、S monitor、config、承認、S の条件更新の順。S 書込中に別 DB writer を待たない。外部応答・join・子取消 callback は外側の外。通常チャットは Host 未選択でこの排他を取得しない。
- [ParentActivation](../../../src/main/java/dev/mikoto2000/rei/storage/ParentActivation.java) はプロジェクト・会話・主体・親・task・authority・boot・epoch 1・停止版 0・OPEN に条件を付け、同一 Connection 上で revision を増加し一件を要求する。単機で旧版の再開を認めず、毎回固定の所有世代を検査する。設計例の可変な期待 revision 引数は持ち回らず、外側排他、固定世代、子ごとの一意性と状態 CAS を併用した。異なる worker への引継ぎは未提供。
- managed dispatch は claim と実送信の間に外側排他を解かない。claim 後の権限・期限再検査が失敗すれば未送信でも POSSIBLE と debit を保持する。送信後に停止した場合は終端と使用量を記録できても、停止後の採用・次の送信を許さない。採用済みの過去の版を停止で上書きしない。
- 対象の管理サービスは親経路の選択前に所有 boot を登録する。設定 reload、Profile の拒否変更、route 操作、安全設定変更、Grant 取消は発行を閉じ、対象 installation の稼働中の新規親を停止してから更新する。初回は影響先を狭めず、変更が最終的に失敗しても閉鎖済みの親は開き直さない。既存の起票済み Grant・承認の現在性検査と S 原資制限も維持する。ホスト固有の権限更新も同じ `change` の外側入口に接続する必要がある。別 writer や別管理面をこの条件に含められない構成は非対応。
- 停止は独立 pending → C の intent と slot 閉鎖 → S の epoch 2・停止版 1・CLOSED と receipt → C 確認 → 独立 done。排他解放後に子の配送表を補い既存 Attempt 停止と取得済みハンドルの取消を行う。遅いハンドルは登録失敗時に取消。登録前の停止も同じ元キーで閉じ、遅延作成を拒否する。停止中の失敗は受付を閉じたまま再照合し、記録が食い違う場合は隔離する。
- Local は S で子生成を記録し、実 worker の購読直前に親予約・未開始・OPEN を条件に一回の開始権を消費する。config と現在性を再検査し、外側を保持するのは非待機の購読開始まで。Tool ありの構成は入口で拒否。二回目の購読、子からの再委譲、未証明の Tool には開始権がない。既知の tokens は停止後も元子に一回記録する。

## 二経路の予約と保存先

Plan HTTP は `PlanShellExecution`、`PlanStandingGrants`、`PlanShellActivations`、`SqliteDelegationLedger`、既存の Fixed Snapshot と検証を使う。保護 plan・snapshot から Role、Profile、Policy、モデル、登録、課金原資、固定資料をたどれる。各子の run が予約と `prepareGranted` の検査キー、元 root が Grant debit の発火キー。既存の全期間枠や原資の共通曝露は分割しない。グループ・修復を含む既存 slot 予約は維持し、親への token 転記は既存の operation 単位の一意記録に従う。

Local は `DelegationService.startGuarded`、`LocalAgentBackend`、`SubAgentRunner` と既存の Tool 権限・親枠を使う。C の command と S の子・構成版・接続指紋を対応付け、親カウンタと別に消費を合算しない。外部 Operation、課金、Provider 終端を作らない。

| 正本 | 追加記録と制約 |
|---|---|
| S、storage.db 35 → 36 | [ParentSchema](../../../src/main/java/dev/mikoto2000/rei/storage/ParentSchema.java) を既存 StorageMigrationCoordinator で適用。STRICT の `delegation_parent_roots`、`delegation_parent_admissions`、`delegation_parent_stops`、`delegation_parent_delivery`。root 内の枝と slot、子、非 null の Attempt、停止版、配送対象を一意化。応答は既存の保護 Snapshot で参照中の削除を防止 |
| C、既存の Checkpoint DataSource | [CheckpointParentOrigin](../../../src/main/java/dev/mikoto2000/rei/checkpoint/CheckpointParentOrigin.java) が利用時に `checkpoint_parent_origins`、`checkpoint_parent_steps`、`checkpoint_parent_commands` を用意。元 task、step、ordinal、receipt の重複を防止。既存の head、revision、lease と保存 transaction を共用 |
| DB 外 | 元の Path と所有証跡、停止・発行記録、既存の原資別 witness。C の保護メッセージと S の保護結果はそれぞれ既存保存先。M への新規 writer、DB 間 FK、分散 transaction は追加していない |

### 障害時の再起動と切り戻し

1. 新規親を選択しない。既存の安全停止、route、所有者、記録と独立領域を保全する。旧経路への再送で解決しない。
2. 進行中の親を停止し、停止版と子の配達状態、S の Attempt、Operation、C の ACK と独立記録を照合する。停止確定や外部終端が不明なら未確認のまま残す。
3. ホスト停止中に既存手順で S、C、対応する保護領域とバックアップを退避。DB ファイルだけの生コピーや独立 witness の巻戻しをしない。正規の場所と所有関係が確認できる組だけを復旧する。
4. 排他取得後、旧 root を閉鎖し、同一停止版で未配送の子を照合する。片側だけの復元、消失した発行主体や孤立した子記録、所有ファイルの欠落は実行権の再生成に使わない。確認不能ならこの機能を隔離し運用者が証跡を突き合わせる。旧 schema への自動ダウングレードや旧 worker の並行起動は行わない。

## 8-B への引き継ぎ

例として元 root R、二つの slot `v1:1:0` と `v1:1:1` には子 X、Y と別の Attempt が対応する。どちらも単一 lineage L の activation R に debit し、上限 2 のときは二件で使い切る。最初の応答再配送は X の版 1 を参照し、L の消費も親の枠も増えない。予約 2 のままなら R の新しい枠に振り替えない。

今後の複数 Grant でも親の同じ枠、原資、累積消費、不明使用量、曝露を共有する。今回の登録時の一括閉鎖を将来細分化する場合も、個別権限の失効と原資停止の両方を守る。8-B は独立レビューと統合後に別途判断する。Goal、DAG、Scheduler、Dot の起票、動的 Tool 開示、R34 の複数 Grant は未実装。
