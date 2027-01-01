# Phase 9　委譲を初めて切り替えるときの手順

[提供範囲](phase-09-direct-cutover.md)・[所有関係と停止条件](phase-09-direct-design.md)・[受け入れ条件](phase-09-direct-acceptance.md)

**実環境は NOT READY。以下は隔離試験での手順と、将来の設置判断に必要な確認事項。** この版を配備すると旧版の新規委譲は終了する。新規委譲は初期化件数がゼロでも切替完了まで停止する。旧版の設定やアカウントで自動的に再開する経路はない。通常の会話、通常の Session、Project、資料や予定の移行操作は不要。切替途中の保全が必要な場合は通常起動自体を停止する。

## 作業前に設置を確認する

1. 本体、管理サーバー、Shell、常駐処理、予約実行、外部の子孫、別端末を含む全 writer を終了し、旧版の再起動とアクセスを禁止する。停止を確認できない場合はここで中止。自分が設置管理者であること、別の管理者やプロセスが入れないことを確認する。CLI の宣言だけでは確認できない。
2. 対象は既存の単独・専用・ローカル領域。標準配置の `storage.db`（S、schema 43）、`memory-consolidation.db`（C）、`memory.db`（M）、`.storage/instance.lock`（空）が必要。新規の隔離設置は本体の通常の初期作成と終了を先に済ませる。既存設置で DB や表が足りない場合は、確認のために本体を起動して書き換えたり、仮の表を足したりしない。
3. データルート、設定の参照先、所有者と書込権限、媒体、空き容量を確認する。利用者のリポジトリ、Git、別領域への参照、共有ファイル、リンク、junction、SQLite の sidecar がある環境では実行しない。残った WAL 等を手で消さない。旧隔離実装の保管先、子プロセス、未受領の外部応答、管理外の旧発行が不明なら中止する。
4. W（独立した発行証跡）、ParentBoot の独立先、別領域、古い復元、使用履歴の有無を元の管理記録と突合する。この版は既存の独立先を利用中の設置を扱えない。旧 `.storage/plan-route-witnesses` が単独で残る場合も保留する。設置外の自動探索は行わないため、痕跡なしという診断だけで適用してはいけない。旧原資と Local の利用先の独立、既消費・停止・承認・残高の保全を確認できない場合も中止する。
5. 保全コピーは機密情報を含み得る。親ディレクトリの ACL、別媒体での保全、復旧担当、旧版への巻戻し禁止を確認する。切替中は設置を動かさない。実運用では対象別の dry-run の許可、次に診断結果に対する利用者の初期化承認が必要。

## 停止中の診断

JDK 25 の独立した管理入口を使う。通常アプリの `java -jar` 起動や対話コマンドに保守引数を渡さない。専用の PowerShell セッションを使い、`REI_DATA_DIR` を明示する。`-Drei.data-dir` や暗黙のホームは使用しない。例の隔離先は架空。実データへの読み替えは今回の作業に含まれない。

```powershell
$env:REI_DATA_DIR = 'C:\isolated\rei-demo'
$jar = (Resolve-Path '.\target\rei-0.0.1-SNAPSHOT.jar').Path
$admin = @('--enable-native-access=ALL-UNNAMED',
  '-Dloader.main=dev.mikoto2000.rei.storage.DirectCutover',
  '-cp', $jar, 'org.springframework.boot.loader.launch.PropertiesLauncher',
  '--delegation-cutover')
java @admin status
java @admin dry-run
```

`status` が `NOT_STARTED` で、診断が `OFFLINE_CONFIRMATION_REQUIRED` で終わった場合だけ、次の全項目を確認する。これは削除への同意や外部実行許可を表さない。診断は既存の媒体の内容と構成を読み、暗号学的ハッシュで対象を特定する。バックアップの作成、アプリ起動、migration、DB 作成、外部呼び出しを行わない。

|表示|確認点|
|---|---|
|`external_reviews`、`implementation_requests`、`deleteReviews`、`deleteRequests`、対応する `Bytes`|前二者は総件数。削除は後二者だけ。旧専用の単独完了レビューと未発行の要件確認待ち。バイトは列値の論理量で、空き領域の増加量は保証しない|
|`retainReviews`、`retainRequests`、`reverseOrUnclear`、`sharedChanges`|対象表で所有・状態・系列が曖昧ならその表を保全。逆参照・Tool Discovery 等があれば両表を保全。変更案本体や評価、承認、対応先の Git、他の表・ファイルは削除しない|
|`uncertainReviews`、`uncertainRequests`、`legacyCheckpoints`、`unsettled`、`possible`|未終端や未確定を含む場合は停止。保存上の完了だけで外部課金停止を証明しない|
|`attempts`、`operations`、`reserved`、`debits`、`tokensKnownSubtotal`、`usageUnknown`、`exposureScopes`、`deniedScopes`、`witnessRecords`|予約等は件数。トークンは記録済み小計だけ。未報告や旧経路の消費はゼロとみなさない。既存の管理経路や会計の照合が必要なら切替全体が保留|
|`approvals`、`pending`、`approved`、`decisions`、`approvalConsumed`|承認、決定、消費を保持。再使用の許可は与えない|
|`backupBytes`、`requiredBytes`|全ファイルのサイズ合計、さらに C 一個分と 64 MiB を加えた事前目安。媒体の管理領域などの余裕は別途必要|
|`externalHold`、`digest`|旧使用の可能性があれば切替後も共通外部を停止。確認値は設置、ファイル・空ディレクトリ、内容、判定に束縛する。署名や復旧鍵の役目はない|

旧案の本文や ID は表示しない。確認が足りなければ適用禁止。対象が変われば再診断と再承認が必要。出力、設置の同一性、承認、時刻を別媒体に保全し、対象ルートに診断出力を書かない。

## 承認後の一度限りの操作

次は**将来、対象ごとに明示承認を受けた場合に限る**。自動で dry-run の値を適用しない。`--offline-exclusive` は上記の独立先・原資と全 writer の停止、作業中の排他を含む管理者の申告。

```powershell
$pin = Read-Host '対象と削除件数を承認した診断の digest'
java @admin apply --offline-exclusive --confirm-reset $pin
$applyExit = $LASTEXITCODE
java @admin status
```

終了値 2 は指定誤り、4 は保留。0 でも表示を確認する。`COMPLETE` は切替の完了、`COMPLETE_LOCAL_ONLY` では Local のみ。実環境を有効化する許可、特定 Runtime・モデルの動作保証、既存の承認や予算の解除を含まない。完了後に同一の確認値を再提示しても初期化は繰り返さない。

## 復旧が必要な場合

- `HOLD_UNSETTLED`、`HOLD_INDEPENDENT_REQUIRED`、`HOLD_CAPACITY` は未確定状態、独立記録を要する既存管理、容量をそれぞれ確認する合図。不正な権限、媒体、schema、sidecar、記録、digest の不一致や I/O エラーも中断条件。実行中の writer を疑う場合は停止を再確認する。
- `HOLD_RECOVERY`、`HOLD_INTENT`、`HOLD_BACKED_UP`、`HOLD_RESETTING` や破損時の `HOLD`、電源断、終了値を取得できなかった場合は全プロセスの停止を継続。最後の記録だけで C の commit 有無を決めない。`.phase9-fence`、`.storage/phase9-cutover` 以下の段階記録・manifest・backup、最新の DB と sidecar を改変せず保全する。片側の欠落は復旧待ち。両方の巻戻しは設置単独では検出できない。
- [9-B](phase-09-b.md)の隔離確認と[復元時の照合](phase-09-proposal-recovery.md)に従い、新しい承認、消費、失効、外部曝露、元の所有印・独立先端を照合。バックアップの上書き復帰、開始印の削除、自動再発行、旧バイナリへの切り戻しは禁止。証拠不足なら HOLD を維持。この版には復旧を確定するコマンドはない。
- 完了後も保全コピーを保持。起動時・管理照会・再提示時はコピーの全目録を再照合するため、設置の容量に応じて所要時間が増える。稼働中の発行判定は設置と進捗・拘束の照合に限る。異常が判明したら受付を停止する。

## 切替後の新規委譲

既定の `config/delegation/` で v1 の Agent、Role、Profile、Policy を管理する。以下は製品 Shell の合成試験で使用した構成。`loopback` は試験用に束縛した接続で、実利用時には原資と権限を確認した接続が別途必要。

```yaml
api-version: rei.delegation/v1
roles:
  - id: role
    name: Fixture
    system-prompt: Inspect this fixture.
    tools: [readMultiFile]
profiles:
  - id: local
    type: rei
    settings: {connection-ref: loopback}
    model: {mode: backend-default}
policies:
  - id: reads
    access: {data-mode: local-only, tool-allow: [readMultiFile]}
agents:
  - id: review
    role: role
    policy: reads
    backend: {default: local}
```

```text
/subagent config init profile local --type rei
/subagent config validate
/subagent config reload
/subagent plan review --task Inspect
/subagent run review --task Inspect --format json
```

`config init` はひな形の表示。設定を確認し、同名の Profile を重複登録しない。計画は推論を起動しない。最終行は新規実行であり、診断に使わない。旧 `/subagent init <id>` と対応する Web・軽量 CLI の新規作成は提供終了。旧定義の照会・検査は継続できる。旧 `/agent` の直接レビュー・実装・受領や旧 `--backend` 直送は終了し、失敗時に戻らない。共通外部計画には別途、既存の承認・発行・運用条件がすべて必要。

## ウィザードで手動委譲する

対話型の Rei Shell で Project と Session を選び、`/subagent wizard` を入力する。Agent と登録済み Role、Profile、モデルを画面の番号で順に選ぶ。候補が一つでも番号を入力する。選択不可の理由は候補の横に表示される。モデル選択には設定済みの Local の既定モデルと保存済みの確認情報を使う。固定資料経路のモデルは Profile に固定されている。Plan HTTP・Codex App Server のモデル確認情報がない場合は、既存のモデル照会手順で確認した後、ウィザードを開き直す。

1. 依頼画面で `t` を選び、日本語や複数行のタスクを入力する。単独行の `.` で確定する。タスクに単独のピリオドを含める場合は `..` と入力する。固定資料付きの場合は `a` と `d` でプロジェクト相対パスを追加・削除し、必要なら `e` から完全一致の結果条件を JSON オブジェクトで入力する（例 `{"unverified":[]}`）。結果条件を削除するには空のまま `.` を入力する。
2. `p` で実行先、モデル、課金経路、呼び出し枠、開示予定の資料を確認する。固定資料の場合はパスと SHA-256 が表示され、`d` で所有者付きの開示詳細と実 ID を確認できる。プレビューでは推論・外部送信を開始しない。
3. Local はプレビューの `r` で直接実行する。固定資料付きは `a` で表示中の計画を明示承認し、その後 `r` で同じ計画を実行する。`n` は拒否を保存する。固定資料の期限切れが表示された場合は `b` で戻り、必要なら新しいプレビューを作る。
4. `b` で前の画面、`c` で取り消し。複数行入力中は `/back` または `/cancel` を使う。プレビューから戻る場合は旧 Attempt を閉じ、編集後に別の計画を作る。発行前の取り消し、Ctrl-C、EOF でも同じ停止・拒否処理を使う。状態を確認できない場合は表示された Attempt を照会する。
5. 実行中の Esc は停止を要求する。固定資料付きの結果画面では `u` で同じ Attempt を更新し、停止可能な状態では `s` で停止を要求できる。実行要求が発行前に拒否された場合も、結果画面の `c`・Ctrl-C・EOF で未発行の Attempt を停止し、承認を拒否する。`UNKNOWN` は発行・結果・請求に確認が必要な状態で、結果画面を閉じても保持される。状態更新は再送を行わない。

常設 Grant が適用される計画や、資料の追加開示に別承認が要る経路は、それぞれ既存の `/subagent grant`、`/subagent plan`、`/subagent run --plan`、`/subagent attempt disclosure` の手順で扱う。スクリプトやパイプ入力では既存の `plan`、`run`、`run --plan`、`/approval show|approve|deny`、`/subagent attempt show|stop` を使う。結果画面を閉じた後も、詳細に表示された Attempt ID から状態と保存済みの結果を照会できる。
