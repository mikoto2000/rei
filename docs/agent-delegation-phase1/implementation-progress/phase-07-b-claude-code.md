# Phase 7-B — Claude Code による固定資料レビュー

## 作業基準

[PR #690](https://github.com/mikoto2000/rei/pull/690) で Phase 7-A と R46〜R50 を統合した。base は `1f287bdcf1e9d2dc842bb1c3230aa028e0cc55dc`、head は `6c99a9471a85104a495c790d44b38800b5472deb`。Phase 7-A の `3f4faf35ad980db750cbf86dfd015dff69fd00af` は head の祖先。Windows A/B、POSIX、partition、静的解析、軽量 CLI、Native frontend、Native Rust の全8チェック成功後に通常の merge commit を作成した。fetch 後の `da2aea3c2b2195db899f0b9cfe8c8593bddb6a6b` と head のツリーは一致した。

## 旧経路

`/agent claude` のレビューは ExternalAgentReviewAdvisor と ExternalAgentDelegationService、ホスト Tool は ExternalAgentTools、エージェント選択は RoutingExternalAgentExecutor を通る。ExternalAgentConfiguration が ClaudeCodeExternalAgentExecutor と ClaudeCodeProcessRunner を組み合わせる。既存の実装・修正提案には個別の有効化条件と結果 schema がある。旧経路は公開対象を境界内から読み、隔離 cwd で版、help、購読認証を照合し、資料を stdin に渡す。API / cloud への切替を拒否する。任意の外部 Session UUID は同じ所有者の保存済みレビュー用で、Source root marker、履歴と実行種別の照合を要する。新経路に旧 Session、資格情報、作業ディレクトリを引き渡さない。[旧経路の運用](../../claude-code-reviews.md)

旧経路の固定範囲は ClaudeCodeReviewsTest の入力・購読・取消・モデル予算・履歴・Session 所有者、ClaudeImplementationAdapterTest の実装提案、ClaudeCodeExtensionsAdapterTest と ClaudeCodeExtensionServiceTest の設定を使って確認する。

## 採用する外部契約

設計時に参照した公式 native CLI 2.1.341 を固定する。Windows x64・Linux x64・Linux ARM64 の配布元はプラットフォーム別バイナリと SHA-256 を公開する。ARM64 の配布と DGX Spark 実機の動作確認は別の項目である。[固定版](https://github.com/anthropics/claude-code/releases/tag/v2.1.341)・[配布 manifest](https://downloads.claude.ai/claude-code-releases/2.1.341/manifest.json)

購読用 OAuth は Anthropic 自身のログインフローを使う。Rei が購読トークンを回収・代理保管する経路は提供しない。新しい登録の対象を運用者が管理する Anthropic API 資格情報に限定する。組織・利用権・モデル・費用負担・旧経路との排他は管理者が実証する必要がある。[認証の公式条件](https://code.claude.com/docs/en/legal-and-compliance)・[非対話 CLI](https://code.claude.com/docs/en/headless)

## 配備・認証の登録

標準配布の実環境判定は **NOT READY**。固定資料の手動レビューに限り、製品試験では隔離した実行体 Fixture に対して承認から結果採否までを通した。JVM の標準構成では有効な配備を認定する `ClaudeCodeAdmission` を提供しない。Native Image は推論プロセスの起動前に拒否する。[検証結果](phase-07-b-verification.md)

| 配布先 | 固定版 2.1.341 の SHA-256 | 確認範囲 |
| --- | --- | --- |
| Windows x64 | `80d2f1b12bd1934b9f288bed736e910388289075671e373a6dbfd6ae5aa1c806` | 公式バイナリ、版、help、隔離 home での無認証状態 |
| Linux x64 / WSL2 | `7ed575937424744e244f16560d71438c1f4e77f3d1487b24d153d2750eb4baaa` | 同じ検査を Linux 側のファイルシステムで実施 |
| Linux ARM64 | `b406fb810df10643416b6699bcab0c64a4bb6c7a766b5c09a591ae0f7d3f6b91` | manifest の掲載を確認。ARM64・DGX Spark の実行、OS 隔離、回収は未検証 |

管理者が版固定の配布物を展開し、絶対ディレクトリに `claude.exe` または `claude` を置く。Rei は配置ツリー、バイナリ、プラットフォームを照合し、専用の空のディレクトリで `--bare --version` を検査する。起動直前にも実行体を照合する。任意 launcher、PATH、npm wrapper、自動更新に依存する配備は対象外。読み取り専用配備と OS による差し替え防止には個別の証拠が必要である。

管理設定 `rei.delegation.claude-code` は `enabled`、`witness-directory`、`allowed-roles` と `installations` を受け取る。各配備の `id` は v1 の environment-ref、`install-ref` は管理用配備 ID。実行用の `directory`、`tree-sha256`、`binary-sha256`、`platform`、`version`、認証用の `account`、`generation`、`principal`、`credential-file`、`credential-sha256`、さらに `billing-route` と `model` を束縛する。資格情報は所有者の専用ファイルに格納し、YAML には登録参照だけを置く。Linux は所有者だけの権限、Windows は所有者・SYSTEM・Administrators に限定した許可 ACL を確認する。配備、認証世代、固定モデルが変わると元の実行許可は使えない。

新経路は Anthropic の登録 API key を子の環境にだけ渡す。購読、Bedrock、Vertex、既存ログインの自動探索は対象外。すべての API 登録を単一原資 `anthropic-api-shared` として扱う。Profile 名、認証世代、契約の別名で新しい枠は生まれない。異なる支払者を独立運用するには安定した識別と移行証跡が必要である。旧経路の購読と組織の API 契約の実際の支払者は設定文字列からは証明できない。旧発行・未確定曝露・独立 witness と排他を照合できるまでは新経路を閉じる。旧レビュー履歴と購読の Session owner は旧 DB の管理を続ける。

## v1 YAML と手動操作

製品テストの Role、Policy、Backend Profile の対応は次の通り。`fixture`、`allowed` 等はテストの設定値であり、配備の証明には使えない。

```yaml
api-version: rei.delegation/v1
roles: [{id: inspect, name: Inspect, system-prompt: Review sources}]
profiles:
  - id: personal
    type: claude-code
    settings: {environment-ref: fixture}
    auth: {method: credential-ref, ref: default}
    billing-route: fixture-plan
    model: {mode: explicit, id: allowed}
policies:
  - id: docs
    access: {data-mode: fixed-snapshot, paths: [docs/**]}
    approval: {external: per-run}
agents: [{id: inspect, role: inspect, policy: docs, backend: {default: personal}}]
```

```text
/subagent backends --format json
/subagent config init profile personal --type claude-code --account default
/subagent config validate --format json
/subagent config reload --format json
/subagent profiles personal --format json
/subagent backend status personal --format json
/subagent backend models personal --offline --format json
```

ひな形は標準出力に無効な Profile を生成する。管理者が内容を確認して設定ディレクトリに配置する。静的操作から実行体・ログイン・モデル推論は開始しない。offline は有効な Profile に登録されたモデルを `CONFIGURED_MODEL`・未検証として表示する。refresh は取得非対応。運用者が指定するモデルとアカウントの実際の利用権は別に実証する。診断は既存 R23 の共通 envelope・終了コードを使う。

以下は専用配備を認定した製品 Fixture の手順。標準配布では activate に必要な認定がないため、資料を送信する段階には進まない。

```text
/subagent backend route activate personal
/subagent plan inspect --task review --source docs/a.md --expected-result {"checked":true} --format json
/subagent attempt disclosure <plan> --source source-1 --format json
/approval approve <approval>
/subagent run --plan <plan> --format json
/subagent attempt show <plan> --format json
/subagent budget usage <plan> --format json
/subagent budget exposure <plan> --format json
/subagent attempt stop <plan>
/subagent attempt reconcile <plan>
/subagent backend route suspend personal
```

停止後は元の plan で状態と外部曝露を照会する。route suspend と rollback は新経路からの発行を停止する。旧購読経路への発行所有権・未確定の費用を移転する操作は Phase 9 の範囲。再起動後も照会には元の Project・Rei Session・principal が必要である。

## 入力、実行と採否

`PlanDisclosure` が Task、Role、期待結果、対象 Project と公開資料を固定する。Claude 用の UTF-8 JSON は `instructions` と `document` を持ち、固定化した本文から一度の手動実行用に構成する。専用の固定 system prompt は argv、資料・作業指示は stdin にだけ渡す。承認する digest はこのバイト列と固定 argv、Profile、Role を解決した Agent、配備・モデルを束縛する。承認後に元ファイルを変更しても固定本文を使う。

CLI 契約は単一入力の `--print --verbose --output-format stream-json`。明示モデル、`--max-turns 1`、`--tools ""`、空の MCP、`--strict-mcp-config`、`--permission-mode dontAsk`、`--permission-prompts none`、`--bare --safe-mode --restricted`、`--no-chrome --no-session-persistence`、空の setting sources を固定する。CLI が子で使う home・cwd は一時領域に作る。認証キーを版確認プロセスに渡さない。ホスト Tool、既存 Session の再利用、Shell、追加ディレクトリ、別 Backend への自動 fallback を提供しない。[公式 CLI 引数](https://code.claude.com/docs/en/cli-reference)

実効期限は既存の管理者・Role・Policy・計画・承認・lease の制約を引き継ぐ。版確認は残り時間と3秒の短い方、版出力の回収は最大1秒。推論可能な起動の前に per-run 承認、予算予約、claim、独立 witness、発行意図を確定し、認証と配備を再確認する。送信は最大8 KiBずつで、書き込み前に現在の権限・期限を確認する。DB の writer lock を OS の書き込み待ちに持ち込まない。停止時に既に渡ったバイトがある場合は外部曝露を保持する。

stdout/stderr は並行読み取り。stdout は設定された出力上限内、1行最大256 KiB、4,096イベント、JSON 深度32、stderr は最大64 KiBか出力上限の小さい方。UTF-8、重複キー、末尾の改行、JSON の完全性を確認する。停止後も所有済みパイプをまとめて最大2秒 drain し、stdin の異常は `STDIN_INCOMPLETE` または `STDIN_UNCONFIRMED` に残す。I/O が完了していないときや回収の未確認時には一時領域を保全する。捕捉した子孫の所有確認・回収方法は [R47・R48](review-r46-r50.md) に従う。

固定版の公開メッセージ型では system/init が外部 Session ID を知らせ、assistant がメッセージ・モデル・使用量を、result が問い合わせの結果を報告する。result 後にも情報通知があり得るため、両パイプの終了と exit を採否前に確認する。別 Session の証拠は帰属させない。Tool、追加メッセージ ID、別 request、retry、モデル変更、異常終了理由、相反する result は採用を閉じる。同じ result の再配送で計上を増やさない。CLI の出力が固定資料と結び付き、共通の保護保存・ホスト検証・最終承認フェンスを通過したときだけ成果を返す。[対象版公開型](https://unpkg.com/@anthropic-ai/claude-agent-sdk@0.3.341/sdk.d.ts)

## 永続化と会計

schema 35 の `delegation_claude_processes` は元の Operation を主キーとし、Runtime instance と観測した外部 Session にそれぞれ一意制約を持つ。親の操作・試行に Rei の所有者、承認、登録、課金原資、発行 epoch がある。観測した message ID、result UUID、任意の request ID、終端、異常、終了コード、drain の完否と使用量を限定保存する。外部 Session を他の試行に関連付けると保存を拒否し、新しい試行は結果不明となる。元の所有者は DB を開き直しても証拠を照会できる。CLI のトランスクリプトは再開しない。

result.usage はメインループの値。input、output、cache read、cache creation の既報分を小計にする。長い内訳、reasoning やモデル別集計は小計に重ねて加算しない。modelUsage は query 内のモデル別の累積推計で、補助呼び出しを含み得る。total_cost_usd はその問い合わせの見積額。請求額や全 Provider 呼び出し回数としては確定できない。観測小計、明示のゼロ、欠測、使用量不明を区別する。追加の確定値による精算機能は提供しない。停止・異常・権限失効時にも相関済みの既知分を元 Operation に残す。

## 実環境を開く前に必要な証拠

- 対象 OS で実プロセスと配備 hash、依存物・launcher、差し替え防止、独立 witness を結び付ける。Windows Job Object 相当、Linux process group 等を候補として JVM 強制終了・ホスト再起動・離脱した子孫を実機で確認する。
- 専用キーの主体、モデル利用権、課金原資、旧経路との排他、バックアップ復元後の所有権を実証する。同じ支払者の過去の消費・曝露・不明使用量は保全する。
- managed policy や管理プラグインの Hooks が適用される条件、CLAUDE.md、メモリ、Skills、MCP、プラグイン、外部ネットワーク、資格情報とファイルへの OS レベルのアクセスを実プロセスで検証する。Safe mode や空の Tool リストだけでは配備を認定しない。
- Provider 側の追加推論・retry・fallback、外部停止、請求・使用量を別途実証する。ホストの一回の起動、turn 上限、正常 exit はその代替証拠にならない。確認までは JVM 配布で実推論を閉じ、Native・ARM64・DGX Spark の採否は Phase 11 へ引き継ぐ。

## 証拠の読み方

| 項目 | 強制・観測できる範囲 |
| --- | --- |
| 発行、予算、入力 | 正規の手動所有者による1回の承認消費、1 Attempt の予約、1 Operation の claim、管理プロセスの起動、固定入力の容量・追加送信停止はホストで制御する |
| ホスト待機と外部時間 | ホストは管理期限と単調時計で待機を打ち切る。Provider 側の同時数・実行時間・停止時刻は未確認 |
| 認証、モデル、Tool | init の `apiKeySource` が `ANTHROPIC_API_KEY`、`claude_code_version` が固定版、要求モデルと permission mode が一致し、Tool・MCP・Skills・プラグインが空であることを採否前に確認。明示的な矛盾は監査に残す |
| 追加呼び出し | `--max-turns 1` を設定し、受信した turn 数、result index、キュー、Tool・中断・代理実行を検査する。実際の Provider 内部呼び出し回数は UNKNOWN。Strict なモデル呼び出し・トークン・外部同時数を求める設定では計画を拒否する |
| 使用量と曝露 | `budget usage` の `observedTokenSubtotal` と `observedTokens`、`unknownUsage` を個別に読む。`budget exposure` の `unconfirmedExternal` は終端を証明できない発行数。推計額から請求を確定したり、再発行したりしない |
| 秘密と参照 | Session と result には形式を確認した UUID、message と request には長さ・文字種を制限した識別子だけを保存する。登録キーを含む識別子を拒否する。CLI の stderr・生イベントを台帳に転記しない |

単一の API 原資を新規に activate するには、既存 rollout 台帳が新規環境と識別した DB と、SQLite バックアップの外にある正規の witness が必要。同じ DB の他の管理経路と witness ディレクトリが食い違う場合は拒否する。旧環境のデータを削除してこの条件を満たす運用は行わない。[R33 の既存環境の扱い](review-r33-r36.md#r33-既存環境の移行)

CLI が `error_during_execution` を返した場合は、exit 0 でも元 Operation の外部曝露を保持する。`attempt show` の `terminal=failed` は CLI が失敗を報告した証拠である。`UNCONFIRMED_ERROR_RESULT` は Provider 側の終端確認が欠けていることを示す。サブエージェントの init は元 Session の所有証拠として登録しない。

R51〜R53 適用後の会計では、使用量が欠損した result の UUID・推計額と、追加 request の個別証拠も照会できる。[観測範囲と表示例](review-r51-r55.md)
