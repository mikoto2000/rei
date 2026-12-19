# Phase 7-A　Codex CLI による固定資料レビュー

手動の資料レビューを `codex-cli` として登録した。標準配布の実環境判定は **NOT READY**。管理用 YAML を読み込んでも実際の課金経路は開かない。製品試験は同じ Shell、承認、SQLite、SPI、Java の ProcessBuilder を使い、推論先だけを管理されたローカル実行体に置き換える。[検証記録](phase-07-a-verification.md)

## 旧入口と公開範囲

| 入口・責務 | 既存実装と今回の扱い |
| --- | --- |
| 手動、会話、親からの依頼 | `/agent codex`、`ExternalAgentReviewAdvisor`、`ExternalAgentTools`、`ExternalAgentDelegationService` が従来の所有者・同時実行・取消・通知を扱う。新しい Profile の有効化を必要としない。 |
| レビューと実装 | `RoutingExternalAgentExecutor`、`CodexExternalAgentExecutor`、`CodexImplementationAdapter` がレビュー、資料レビュー、隔離した実装提案を処理する。旧経路には Project の cwd、結果 schema、設定による Session 継続がある。 |
| CLI と実行管理 | 旧 Executor は `CodexProperties` の command、モデル、期限、出力制限を読み、`exec --help` で必要な機能を判定する。Windows の npm native バイナリ解決がある。既存ログイン・環境の実際の支払主体は Rei の新しい登録から証明できない。 |
| 出力・会計・保存 | 旧 `ExternalAgentProcessRunner` が stdin、stdout/stderr、終了、子孫、無活動・総期限を管理する。`CodexTokenUsage`、レビュー固有 parser、`ExternalReviewRepository` が旧モデル予算、結果、SQLite の `external_reviews` と `external_review_continuations` を所有する。通常チャットの `/resume` も別の入口を使う。 |
| 新入口 | `/subagent plan` と `run --plan` が人間の固定計画を受け付ける。親 Run、自動選択、Grant、ホスト Tool、Session 継続は対象外。旧 Executor の Project・環境・認証・PATH 解決は持ち込まない。 |

## 採用版と実行体

0.162.1 を採用した。既存 Executor は機能検出型で、旧設定に特定のバージョンを強制していない。Phase 6 の Windows x64 と同じバイナリを照合し、exec の実際の型を固定した。調査時の latest は 0.177.3。新しい版に替える場合は JSONL、設定、再試行、配布ツリーを再検証する。[固定リリース](https://github.com/openai/codex/releases/tag/rust-v0.162.1)・[非対話モード](https://developers.openai.com/codex/noninteractive/)・[固定版の引数](https://github.com/openai/codex/blob/rust-v0.162.1/codex-rs/exec/src/cli.rs)

| 配布物・環境 | 同一性と検証範囲 |
| --- | --- |
| Windows x64 | 公式 `codex-x86_64-pc-windows-msvc.exe` の SHA-256 は `dd13bdb162a184fa04039488b234a8258ef9b76f84e926c505d5742b19249a6a`。隔離 home/cwd で版、exec help、未ログインを確認。 |
| Linux x64 / WSL2 | 公式 musl tar.gz の SHA-256 は `86f268d81b898f3e144c5ecff2ad2fda2c5802e042d6195b72538fe0fa125057`。Linux ファイルシステムに展開した実行体は `628e35487d888a28f0427fc37501da529dd3d81fcbad7a2c3421c1e8670d92e1`。同じ無認証検査を実行。 |
| Linux ARM64 / DGX Spark | 0.162.1 に aarch64 musl 配布物がある。ARM 実機での起動、隔離、子孫回収は未検証。GPU 搭載の有無はリモート推論の権限や配布物の互換性を証明しない。 |
| Native Image | 実バイナリでの Process、JNA、JSONL、起動・停止は未検証。JVM 試験のみ。既存 Copilot の Native 制限は継続。 |

運用者の `rei.delegation.codex-cli.installations` が environment ID、install-ref、絶対ディレクトリ、tree-sha256、binary-sha256、platform、version、account、registration、provider-scope、billing-route、model を登録する。配置 hash は管理ディレクトリの各通常ファイルを相対パス順に並べ、UTF-8 の相対パス、NUL、ファイルの SHA-256 バイト列を連結して SHA-256 を取る。区切りは `/`。採用版では `CopilotInstallation.treeDigest` の既存形式を再利用した。実行ファイル名は Windows の `codex.exe`、Linux の `codex` に固定する。専用ツリーの相対名とバイト、リンク・特殊ファイル、OS/CPU を照合する。Profile から executable、Shell、追加引数は指定できない。版を確認するプロセスには資格情報を渡さない。資料はメモリ上の固定バイトから推論プロセスの stdin に送る。

管理者は既存の `/chatgpt login --account <登録名>` で本人の Plan 登録を作成する。今回このログイン操作は実施していない。Fixture は loopback のテスト登録から有効な世代・subject のスコープを取り出す。以下は管理設定の形式で、値はプレースホルダーである。実際の支払主体・契約・旧発行権を別途確認する。[Plan 登録手順](../../chatgpt-plan-subagents.md)

```yaml
rei:
  delegation:
    codex-cli:
      installations:
        - id: managed-codex
          install-ref: codex-01621
          directory: C:/managed/codex-0.162.1
          tree-sha256: <verified-tree-digest>
          binary-sha256: <verified-binary-digest>
          platform: win32-x64
          version: 0.162.1
          account: <plan-registration-label>
          registration: <registration-generation>
          provider-scope: <existing-plan-subject-scope>
          billing-route: <verified-route>
          model: <explicit-model>
```

## 承認・発行・結果

1. v1 の Agent・Role・Policy で Project 内の許可資料を解決し、ホストが読んだ固定本文と hash を保護保存する。承認用の operation digest は選択した登録・モデル・配備・実行引数・設定・stdin を含む。実効期限は管理設定、Role、Policy、承認、計画、lease の最短を使う。
2. 人間による per-run 承認の消費、予算予約、独立 witness と一回限りの operation claim は `PlanShellExecution` と `SqliteDelegationLedger` の既存処理を通す。起動直前に配布物・現在権限・期限・登録を再検査する。元ファイルを再読込しない。
3. schema 34 の `delegation_cli_processes` は operation を主キーとする。ホストの instance と起動意図を永続化してから起動する。元の operation の epoch と instance に相関した観測は停止後も追記できる。OS の PID を永続的な所有者として保存しない。
4. 成果候補は `ProtectedPlanOutcomes` が保護保存し、Role schema、期待条件、元の資料参照と引用を検査する。最終採用には生きた承認・権限・lease が必要。停止済みの計画の再実行、他 Backend へのフォールバック、外部からの再取得は提供しない。

## JSONL と使用量

0.162.1 は最初に `thread.started` を出力する。`turn.started` 以降の item、終了、usage には外部 turn ID がない。相関は専有プロセス、単一の thread と単一 turn、ホスト instance に限定する。最終 agent_message と CLI の完了、終了コード、パイプの終端を突き合わせる。reasoning を成果に含めない。追加 thread/turn、Tool、再経路選択に由来する error item は成果を閉じる。未認識の通知を Provider がすべて stdout に転送する保証はない。[イベント定義](https://github.com/openai/codex/blob/rust-v0.162.1/codex-rs/exec/src/exec_events.rs)・[固定版のイベント変換](https://github.com/openai/codex/blob/rust-v0.162.1/codex-rs/exec/src/event_processor_with_jsonl_output.rs)

`turn.completed.usage` は直近の thread 累積値。入力と出力を加えた観測小計を元の操作に記録する。キャッシュ、書き込みキャッシュ、reasoning は報告された内訳として保持する。重複を加算せず、古い値で小計を下げない。上流は sample がない場合にゼロの構造を合成するため、正の sample がない場合は未報告として扱う。tokens から料金を計算しない。ホストが厳密に制限できるのは claim・プロセス発行・待機で、Provider の呼び出し回数・利用枠・課金は不明。資料、資格情報、stdout/stderr の生値を台帳や argv に掲載しない。

stdout/stderr は並行して読み、両者間の全順序は仮定しない。stdout は既存の受信・保護保存上限、1 行はさらに最大 256 KiB、4,096 イベント、JSON nesting は 32、stderr は最大 64 KiB。UTF-8、重複キー、改行終端を検査する。プロセス終了後の stdin 完了・両 pipe EOF を合わせた待機は最大 2 秒。停止、期限、破損、drain 不成立では既受領の証拠と不明曝露を残す。ローカルのプロセス終了だけで Provider 停止や課金停止を確定しない。

## 管理・運用

以下は製品テストと同じ v1 契約の例。標準配布では実推論の有効化に必要な `CodexCliAdmission` は提供しない。テストでは専用配備のみに対応する権限を注入し、実行可能な Fixture と照合する。

```yaml
api-version: rei.delegation/v1
roles: [{id: inspect, name: Inspect, system-prompt: Review sources}]
profiles:
  - id: personal
    type: codex-cli
    settings: {environment-ref: fixture}
    auth: {method: plan-registration, ref: default}
    billing-route: fixture-plan
    model: {mode: explicit, id: allowed}
policies:
  - id: docs
    access: {data-mode: fixed-snapshot, paths: [docs/**]}
    approval: {external: per-run}
agents: [{id: inspect, role: inspect, policy: docs, backend: {default: personal}}]
```

```text
/subagent backends
/subagent profiles
/subagent profiles personal
/subagent config init profile personal --type codex-cli --account default
/subagent config validate
/subagent config reload
/subagent backend status personal --format json
/subagent backend models personal --offline --format json
/subagent backend models personal --refresh --format json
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

`config init` は無効のひな形を標準出力に生成する。静的 validate・reload・一覧は Runtime を起動しない。offline は設定上のモデルを `CONFIGURED_MODEL` として表示し、利用権未検証を既存終了コード 4 で返す。明示的な refresh は Plan 登録のメタデータを問い合わせる。0.162.1 の `codex debug models --bundled` は配布時点のカタログを表示できる。これを利用者の登録・契約で実行できるモデル一覧に昇格させない。[固定版のモデル診断](https://github.com/openai/codex/blob/rust-v0.162.1/codex-rs/cli/src/main.rs#L285-L293)。カタログに存在しても CLI 実行の証明にはならない。固定されたモデル・認証世代・課金経路を変更した場合、元の承認から実行できない。Profile の選択を停止するには `route suspend` を使用する。既存の `route rollback` は原資の拘束が解消できた場合だけ旧経路への所有権移譲を認める。

## 実環境判定の解除条件

- CLI の一般的な認証には ChatGPT ログイン・API キーがある。7-A では Rei の管理する Plan 登録、その SIWC 主体・世代と明示モデルに限定する。既定ログイン、既存ホーム、OS の資格情報、他の API Project を探索しない。Plan HTTP・App Server と同じ `plan-` + subject の SHA-256 を原資として使う。同一 subject の別名、Profile・配備・認証世代の変更では枠を増やさない。異なる subject が同一契約を払う可能性、旧 CLI の独立発行は実証が必要。[認証の公式文書](https://developers.openai.com/codex/auth/)
- 配布物、launcher とすべての依存物、起動前後の置き換え防止、読み取り専用配備、更新停止を証明する。新旧経路の原資・所有権・未確定曝露、独立 witness とバックアップ復元を照合する。既存利用環境の切替は Phase 9。
- 専用 home/cwd と環境の許可リストに加え、OS での filesystem・Shell・Git・ネットワーク・昇格を検証する。MCP、Skills、プラグイン、AGENTS.md、システム設定、自動コンテキスト、再委譲、Provider Tool、モデル変更、内部 retry と実際の発行回数を配備別に確認する。CLI の read-only や approval=never 単独では有効化しない。
- Windows では Job Object 相当の親死亡・子孫回収、Linux ではプロセスグループ・離脱・WSL 終了を検証する。JVM crash・電断後は独立 witness と未確定操作を保持し、PID やディレクトリ名だけから回収しない。通常終了時の Java ProcessHandle 回収・一時領域削除とは別の検証である。
- 診断、確認した権限、宛先、隔離、実際の請求と停止証拠が揃うまで、標準配布で有効化する操作はない。登録用の自由な bool や任意の UUID を追加してこの判定を解除しない。

### 送信停止時の照合

`/subagent attempt show <plan> --format json` で CLI の `anomaly`、`drained`、終端・小計を確認する。入力完了が不明な計画は `attempt reconcile` と `budget exposure` で元の操作を調べる。 [R47 の診断値と保全条件](review-r46-r50.md#r47)
