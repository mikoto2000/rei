# Phase 1-E レビュー反映 R10〜R15

以下は U1〜U4 を維持した採用案。実行、設定変更、データ削除は別フェーズ。

## R10 登録の起点と利用開始

任意の Profile に実行パスを書く案、独立の登録 DB を作る案を比較し、**既存の管理者 application.yaml と既存の資格情報ストアを起点**とする。`rei.delegation.runtime-environments` と `rei.delegation.billing-routes` は管理者だけが編集できる registry 設定。利用者側 Profile はそれらの ID を参照する。資格情報は元の管理機構に残す。CLI 実行ファイルの配布・版管理は管理者が行い、SDK はビルド依存と管理者の出荷プロファイルで固定する。

```yaml
rei:
  delegation:
    runtime-environments:
      codex-library:
        type: codex-app-server
        installation-ref: codex-local-install
        auth-refs: [personal]
        billing-routes: [personal-plan]
    billing-routes:
      personal-plan:
        provider: openai
        mode: subscription
        auth-ref: personal
```

`runtime-environments.<id>` は型・管理インストール ID・認証／課金候補・必要な sandbox 設定 ID を持つ。`installation-ref` は既存管理者設定から解決した実行ファイル絶対パス、許容 version と fingerprint、隔離 home／cwd、起動モードを指す。App Server は既存起動方式を解決、Copilot は spawned の管理 Runtime を登録する。パス・秘密・任意のコマンド列を Project／Profile に書かない。`billing-routes.<id>` のモードは `local/subscription/api-metered`。ID は管理用の主張で、実行前に観測した登録主体・Workspace・提供元・契約／課金モードと一致させる。証明できなければ `BILLING_UNVERIFIED`。プロバイダーが課金先を証明する情報を返さない構成は、有効化の証拠待ちとする。予算推定や一覧を課金経路の証明にしない。

認証登録は Plan の既存アカウント別名、管理済みの環境別 CLI 認証 alias、API の既存 credential 参照を使う。初回の CLI alias には管理者が登録 ID を割り当て、公式ログインを該当隔離環境で利用者が実施。host 管理の metadata は外部主体・環境 identity・世代・方式・確認時刻を持つ。別名ではなく、認証確認後の主体＋Workspace と世代を拘束する。refresh で同一性が変わらなければ同じ登録。変更・失効はキャッシュを無効化し、旧承認／grant／resume の流用を拒否。

| 方式 | 初回から実行までの手順。外部構成は後続実装後の例 |
| --- | --- |
| 既存ローカル LLM | 既存接続 ID `local` を確認 → `backend models --type rei --connection local` → `config init profile local-research --type rei`、接続参照とモデル方式を記入 → 静的 validate、reload、必要なら diagnose → `subagent run researcher --task ...`。[設定例](configuration-design.md) |
| Plan HTTP | 既存 `/chatgpt` の正規ログイン手順で `personal` を登録、status とモデル一覧を確認 → `type: plan-http`、`auth.method: plan-registration`、`auth.ref: personal`、確認済み `billing-route: personal-plan` → validate、reload、diagnose → 固定 snapshot のプレビュー・承認後に plan を実行 |
| Codex CLI | 管理者が実行体と隔離 config home を登録 → 対象環境で公式 `codex login` を行い `codex login status` と方式を確認 → `type: codex-cli`、隔離 environment と `runtime-managed` 登録・確認済み課金 ID を参照 → `backend models` が未対応ならその旨を表示し公式選択方式を使う → validate、reload、診断、動的公開と実効 sandbox の証拠を承認して実行 |
| Codex App Server | 管理者が版固定の起動方法と `environment-ref` を登録 → 既存 Plan 登録を束縛、RPC status と catalog を確認 → `type: codex-app-server`、`settings.environment-ref: codex-library`、登録・課金とモデル ID を記入 → validate、reload、診断 → 限定 snapshot で plan・承認・実行。bundled catalog は Plan 利用権を証明しない |
| Claude Code | 管理者がコード本体と隔離 cwd/home を登録 → 対象環境で公式 `claude auth login` と `claude auth status`、購読方式を確認 → `type: claude-code`、`runtime-managed`、確認済み購読 ID → 一覧が未対応なら明示表示、検証済み既定方式 → validate、reload、診断 → Tool-free 固定 snapshot を承認後に委譲 |
| Copilot | 管理者が SDK 版／spawned Runtime と OS classifier を登録 → 公式フローで当該 GitHub 主体と契約/Workspace を確認 → Profile 前に `backend models --type copilot --environment copilot-managed --account copilot-personal` → `config init profile copilot-personal --type copilot`、返った ID、`runtime-managed`、確認済み課金 ID を指定 → validate、reload、診断 → 証拠のある限定範囲で承認・実行 |

手順の `backend`／`config` は `/subagent` 配下。ひな形は可視の登録名を提示し、未確定 ID は placeholder。例の ID は実環境の確認済み登録に差し替える。資格情報の抽出・複製・削除で登録を作らない。[管理仕様と公開根拠](management-and-discovery.md)

## R11 恒常許可の累積枠

「毎月リセット」と「grant 全期間」を比較し、v1 は **全期間の累積**を採用する。`limits.max-attempts` は一つの Delegation、Run／Goal の既存枠と各 Scheduler fire の独立上限は既存所有者が併用する。grant 内の `max-attempts` は属性を廃止し、`limits.per-activation-attempts`（既定 1）と `limits.lifetime-attempts`（必須正整数、管理者上限以下）を使う。activation は検証済み Job fire、手動では受付 ID。子 task を増やしても activation が増えない。

grant の内部 `lineageId` は人間の承認で発行し、表記用 ID・YAML 版と分離する。外部を dispatch する試行を初回発行 intent で一件累積し、複数 turn・LLM／Tool call は別単位で計上。未知発行も拘束し、Gateway 前の未発行が証明済みの準備だけ回収可能。claim と親枠と累積予約を同じ操作キーで確定する。再起動・Job 再作成・Goal/Run/DAG の増加、同じ grant の再適用、改名、取消後の再有効化で reset しない。既存 lineage の範囲縮小は残高を継承。増枠・期限延長・新 lineage は人間承認の別決定で、同一 scope／目的の旧保留と累積を表示し、重なる有効 lineage や再発行で上限を迂回しない。expiry 後の新規発行は拒否し、不明枠は保存する。定期実行は承認済み累積枠内で都度承認不要。

Plan HTTP の Phase 5 実装は確認済み口座ごとに一つの lineage に限定する。Phase 8 で複数用途の許可を検討する際にも上記の累積契約を適用する。表示 ID・版を変えて口座の残枠を作り直したり、同じ操作に重複する Grant を足したりすることはできない。[R34 の既存 Grant 移行とレビュー条件](../implementation-progress/review-r33-r36.md#r34-同一口座の恒常許可)

## R12 YAML 失敗と即時停止

YAML 編集は変更を適用しない。reload が全体検証を通った時点だけ切り替える。失敗時は **旧版が有効であり、外部発行がまだ許可され得る** と旧 revision と共に明示する。不正 YAML から権限縮小の意図を部分適用しない。緊急操作は独立した耐久の deny overlay を使う。

```text
/subagent grant revoke <grant> --expect <revision>
/subagent safety disable profile <id>
/subagent safety disable account <id>
/subagent safety disable project <id>
/subagent safety disable external
/subagent safety show
/subagent safety enable <scope> [<id>] --expect <revision>
```

disable/revoke は対象を覆う発行 gate に即時適用し、再起動後も維持。enable は管理者または同等の明示権限と現在版の確認を要する。旧 snapshot や backup で revocation を復活させない。稼働中の処理には scope 内の停止を要求し、停止証拠が得られなければ不明・曝露を保持。既に送ったデータを引き戻す操作は提供しない。

## R13 既存 Role の成果契約

既定を `envelope-json` とする。ホストの共通 JSON envelope と Role schema を順に検証する。`text` は新規 Role が明示し、構造化・証跡・Goal/DAG／Workflow の契約を要求されない場合のみ可。旧定義は既存入口の loader に残し、新 v1 loader に暗黙の変換を追加せず、prompt、完了条件、schema、証跡、requiredToolCalls、semanticValidation、maxRepairs、親承認継承の契約を検証結果から明示移し替える。Tool と成果検証の陰でモデル実行を増やさない。

| 現在の同梱 Role | 維持する schema と Tool | limits |
| --- | --- | --- |
| researcher | researcher-result.schema.json。`webSearchAndRead, searchKnowledge, readMultiFile` | 12 step／120s／修復既定 0 |
| reviewer | reviewer-result.schema.json。`readMultiFile, grepMultiQuery, searchAndRead` | 10 step／30m／修復既定 0 |
| document-editor | document-draft-result.schema.json。`readMultiFile, grepMultiQuery, searchAndRead, readPdfFile` | 8 step／120s／修復 1 |

同梱 3 件に明示の evidenceTools／requiredToolCalls／semanticValidation／inheritApprovals は無い。旧利用者定義にある場合は省略して既定化しない。`readFile` は Local SubAgent の allowlist 外で、従来の最小例は `readMultiFile` に訂正する。[同梱定義](../../../config/subagents/researcher.yaml) · [許可リスト](../../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentToolPolicy.java#L12) · [共通 envelope](../../../src/main/resources/subagents/schemas/envelope.schema.json)

## R14 業務 Workflow の入口

`delegateTask` に Git 操作を加える案と比較し、実装は **`/implementation` をホスト Workflow の入口**とする。`/implementation request`、`plan <id>`、`status <id>`、`approve-run <id>`、`run <id>`、`cancel <id>`、`diff <id>`、`test <id>`、`evaluate <id>`、`accept <id>`、`reject <id>`、`commit <id>`、`merge <id>`、`reconcile <id>`。承認、仕様/plan の版、base/ref、差分 hash を個別に束縛。`ImplementationRequestService` と `IsolatedImplementationService` を境界に再利用し、独立評価後の人間による採否、commit 権限、merge の個別承認を維持する。Worktree の作成と提案の委譲は承認済み run の後。

自然言語からは `prepareImplementation` と読み取りの `getImplementationStatus` を利用できる。仕様・実行・成果の preview を提示し、親 Tool が accept/commit/merge を自己承認できない。Web 側は version/idempotency key と同じサービス、Native は状態と承認導線。教材レビュー、再レビュー、修正提案はホスト側の `review` 操作群へ残す。[既存 Workflow](https://github.com/mikoto2000/rei/blob/d9253a2de31bfcae5ebd0184197bdf313210167a/src/main/java/dev/mikoto2000/rei/externalagent/ImplementationRequestService.java)

## R15 モデル取得の操作性

`models` は有効なキャッシュを優先し、無ければ許可済みメタデータだけ取得する。`--refresh` は強制照会、`--offline` はローカル／キャッシュ限定で Runtime 起動もネットワークも行わない。二つは排他。Profile 前の照会も同じ。`backend status` の既定は保存状態、明示 `--refresh` だけ probe。auth 登録、費用先、通信先、種別を表示し、追加承認が必要なら待機する。自動ログイン、推論テスト、別登録・別課金への切替、補完／validate／init の外部通信は禁止。

## 対応の検証条件

R10 は空の環境から 6 経路の手順と課金不一致拒否、R11 は再起動・改名・複数 Job・並列・未知で累積枠の重複防止、R12 は YAML 破損中でも独立失効が有効、R13 は同梱 3 件の成果・Tool・schema の回帰、R14 は独立評価と hash 単位の二段承認、R15 は cache miss／refresh／offline の効果差を固定する。実効課金、sandbox、Runtime 別カタログ情報は実環境の有効化条件に残る。
