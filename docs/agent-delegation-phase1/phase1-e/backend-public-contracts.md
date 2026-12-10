# 外部 Runtime の公開管理機能

調査日 2026-12-11 JST。公開ドキュメントと安定リリースを静的に照合した。Rei に未実装の管理機能を実行済みとして扱わない。

| 方式 | 選択・認証と診断 | 利用枠・使用量・能力の範囲 |
| --- | --- | --- |
| Codex CLI／公開版 0.175.0 | モデル指定と config 既定、対話モデル選択。`login status`、公式 login/logout。プロファイルは管理済み環境と実効認証モードを固定する。機械可読な完全一覧・アカウント選択の共通 API・資格情報を変えない専用 ping は未確認 | 実行結果と CLI 表示の usage は範囲付きで扱う。汎用 quota／capability API の提供は CLI 公開仕様では未確認。Rei CLI 接続で App Server から補完しない。[CLI 仕様](https://learn.chatgpt.com/docs/developer-commands?surface=cli) · [リリース](https://github.com/openai/codex/releases/tag/rust-v0.175.0) |
| Codex App Server／同リリース系列 | 公開 RPC `model/list` と thread のモデル指定、provider 既定・行の default、`account/read`、login/logout。バージョンに応じた initialize を診断に使う。SIWC の既存 Plan 登録と App Server 管理認証を混同しない | 公開仕様の `account/rateLimits/read`、`account/usage/read`、`modelProvider/capabilities/read` は対応版かつ該当認証方式の候補。前者はアカウント集計、後者は provider の能力境界で、れいの実行台帳や厳密上限に使えない。[App Server](https://learn.chatgpt.com/docs/app-server) |
| Claude Code CLI／公開版 v2.1.341 | `--model` と CLI の既定・ワークスペース設定、`claude auth status`、公式 `auth login/logout`。表示名や ambient credential に依存しない。Rei では購読用の分離環境を使う。完全一覧、汎用診断 API、複数アカウントの共通切替は未確認 | Rei の既存実行パーサーが受ける usage と、CLI の利用枠表示を分ける。専用の安定した機械可読 quota／capability 問い合わせと厳密費用制御は未確認。[CLI 仕様](https://code.claude.com/docs/en/cli-reference) · [リリース](https://github.com/anthropics/claude-code/releases/tag/v2.1.341) |
| Microsoft Copilot Java／v2.0.11 | `listModels/getAuthStatus/ping`、session model、管理された runtime／明示登録ごとの接続。公式もしくは backend が所有する認証を使う。れいでは SDK 型を管理面へ出さない | 公開イベントは session/turn usage、累積 checkpoint 等を提供。実装が使える quota／課金先・完全な内部 capability の確認は別に必要。SDK catalog の存在で保証しない。前回に取得した公開 preview の権限 callback 任意化にかかわらず、れいは host handler を必須とする。[リリース](https://github.com/microsoft/copilot-sdk/releases/tag/v2.0.11) · [Phase 1-D の型対応](../phase1-d/copilot-backend-mapping.md) |

ホストは公開資料だけから導入済みの版・認証状態・利用枠を表示しない。CLI と App Server の実際の利用可能範囲は、管理 Profile を選んだ動的診断で現物を確認する設計。今回の試験では実アカウント、SDK、提供元への推論を利用していない。
