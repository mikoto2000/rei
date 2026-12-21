# Phase 9-A　既存環境を変更せずに比較する

[上位依頼](../phase1-f/implementation-briefs/phase-09.md)・[9-A 要求](../phase1-f/implementation-briefs/phase-09-a.md)・[進捗と Release](../phase1-f/phase-09-roadmap.md)

| 正本 | 内容 |
|---|---|
| [経路比較](phase-09-a-routes.md) | 入口、6 Backend、Runtime、認証、課金、R62 の差と候補 |
| [保全表](phase-09-a-storage.md) | 所有者、世代、正本、参照、独立記録、R33・R70 |
| [9-B 入力](phase-09-a-scenarios.md) | 隔離演習の合成条件と合否。今回の実行対象外 |
| [検証](phase-09-a-verification.md) | 実験、対応表、差分、品質、独立判定 |

## 使用条件

設置全体の集計を読む権限を持つ運用者が、明示的に用意した非稼働・非共有・ローカルの**隔離コピー**を比較する。今回の試験対象は合成入力だけ。実環境の採取・停止・書換えは行わない。Project 単位の閲覧者には配布しない。全体件数と媒体指紋も管理情報として扱う。

1. 既に安全に採取された固定コピーを専用の空ディレクトリに置く。配下の DB は SQLite の独立して読める単一ファイル形式に限る。`storage.db` (S) が必須。`memory-consolidation.db` (C)、`memory.db` (M)、`delegation-witnesses` (W) はあれば下記の範囲を検査する。データディレクトリ本体、資格情報ディレクトリ、稼働ファイル、ネットワークドライブ、同期領域は渡さない。世代を合わせるために原本の WAL や journal を外してはならない。
2. 読み取りを委ねた OS アカウントの私有領域を使う。親経路の差替え、別名やハードリンク、他 writer のない状態を準備者が保証する。Unix は所有者限定（例 ディレクトリ 0700、ファイル 0600）。Windows は専用所有者、SYSTEM、Administrators 以外に許可を与えない。対象・標識・読み取る媒体は同じ所有者に揃える。検査は OS の実効読み取り、所有者、既存の私有 ACL 規則、実際の open で行う。アプリのユーザー名や自己申告フラグを管理権の根拠にしない。管理権を委任できない場合は渡さず HOLD。
3. そのコピー専用の `inventory.scope` を置く。例は ASCII `rei-offline-v1:S43` と LF 1 個、BOM なし。これは準備者による対象と S 世代の指定。真正性・停止・排他や管理権の証明として使わない。標識も私有化する。C/M/W はそれぞれのファイル指紋で版を特定する。S の世代からの類推は禁止。
4. JVM Backend の第一引数に診断を指定する。通常 Shell、軽量 CLI、Web、MCP には転送しない。下記の `$jar` はビルドした Spring Boot JAR、`$copy` は上記の絶対パス。世代の数字は事前に確認した S の `user_version`（1〜43）。カレントディレクトリ・設定・環境変数の既定値は使用しない。

```powershell
java --enable-native-access=ALL-UNNAMED -jar $jar --delegation-inventory $copy 43
java --enable-native-access=ALL-UNNAMED -jar $jar --delegation-inventory $copy 43 --json
```

実試験は同じ [ReiApplication.main](../../../src/main/java/dev/mikoto2000/rei/ReiApplication.java) をクラスパスから別 JVM で起動。既存 SubAgentCommand 経由の [InventoryCommand](../../../src/main/java/dev/mikoto2000/rei/subagent/inventory/InventoryCommand.java) が BackendMode、StartupOptions、Spring、DataSource の生成より先に分岐する。通常引数の値や `--` 後に同名文字列を与えても分岐しない。

## 結果の読み方

- 引数不正は 2、実効読取権限拒否・私有条件違反・標識不一致は 3、必須画像の欠損・内容不正・DB の世代不一致・不安定な媒体・その他の I/O エラー等は 5。原因が重なる場合は最初の失敗で終了する。いずれも対象を HOLD とし、エラーに実パスや例外本文を出さない。0 は診断結果を取得できたことだけを示す。
- 通常表示は U0/U1、世代、起源、HOLD と整形した内訳。`--json` は既存 DelegationCliResult の envelope。呼び出しごとに変わる correlationId を除き、`data` を照合する。項目がない場合は未確認のまま保持する。
- `media` の S/C/M は全ファイルの SHA-256、W は対象相対名と内容 SHA-256 のソート済み対応の指紋。バイト差の検出用で、異なる物理配置の論理同一性は[保全表](phase-09-a-storage.md)に沿って突合する。件数一致では不足する。欠損媒体が同一状態の二回の比較も復元証明にならない。
- `metrics` は読めた観測値、`missing` は未提供の媒体、旧列、未報告小計等。`holds` は重複可能な保留理由。`ORIGIN`、`ALL_PLAN`、`BILLING_SCOPE`、`OWNER`、`REGISTRATION_REVIEW`、`JOURNAL`、`UNCONFIRMED`、`HOST_INDEPENDENT_EVIDENCE`、`SNAPSHOT`、`WITNESS`、`CROSS_STORE`、`GIT`、`RESULT`、`CHANGE_BINDING` はそれぞれ移行開始点、全 Plan、個別原資、所有、複数登録、記録帰属、未確定、Host 独立証拠、保護、発行証跡、参照、公開、未採用、提案の確認が必要。`INCOMPLETE` と別に、常に `INDEPENDENT_RESTORE_NOT_PROVEN` を残す。
- `comparison` の対象は各行の部分契約。`CANDIDATE` は保存済み一件置換の内容束縛を隔離して再照合できる場合だけ。認可、入力元、未受領の採用、Worktree での適用、外部発行には使えない。`UNREPLACED` は確認した機能差、`HOLD` は追加確認や対象外。`migration` は一律 HOLD。終了後に戻す設定や取り消す予約はない。

[R113〜R115 の JSON 項目・単位と判定条件](review-r113-r117.md)を参照。旧受領は legacyAcceptance=UNVERIFIED。各経路にも migration=HOLD を明示する。[#722 の合成スモーク](phase-09-a-inventory-smoke.md)に上限の再現手順、過去の合成回帰の証拠、規模評価の未確認事項をまとめている。

## 読み取り境界と停止条件

[OfflineCopy](../../../src/main/java/dev/mikoto2000/rei/subagent/inventory/OfflineCopy.java) が明示対象だけを読み、SQLite に渡すのはメモリ画像。S/C/M は各 64 MiB 以下、ヘッダの read/write 版とも 1。sidecar、リンク、非正規ファイル、非対応 view・仮想表、世代の不一致、再読結果の変化は照合を中止する。準備中はコピーに接続しない。SQLite はメモリ内だけで ATTACH し、trusted_schema を無効化、temp_store を MEMORY、query_only を有効化して静的な SELECT を実行する。進捗上限は 1 万命令単位で 4 千回。大規模・破損・非対応環境は隔離保留し、診断のための自動変換は行わない。JVM と JDBC の一時ライブラリ領域は対象外に取る。Linux では SQLite JDBC のプラットフォーム判定でローカルの uname が起動し得るため、信頼された OS の PATH を使う。Backend は起動しない。

W は上限 4,096 エントリ、各 4 KiB。対象は Plan / Copilot の所定形式の scope と anthropic-api-shared の直下の legacy、managed、retired、grant-番号、op-UUID 形式、および根の verified-copilot-payer。op の issued と S の scope/operation の組を突合する。旧形式、対象外ファイル、Grant の連鎖、P/D、親停止、Git の正当性は別途保全し、[9-B](phase-09-a-scenarios.md) で照合する。設定や認証を探索せず、保存パスと URL を開かない。DB 内のパス・名前・主体・ID・資格・本文・個別 digest は出力しない。

診断は整合バックアップの作成や排他の取得を行わない。検査中に同一内容へ戻す競合、外部ディレクトリの差替え、偽造画像、独立記録を含む同一復元点までは証明できない。信頼できる静止コピーだけに限定する。元 owner、ACL、媒体のいずれかを保証できなければ調査せず保留する。
