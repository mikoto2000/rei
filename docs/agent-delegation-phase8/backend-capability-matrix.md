# 上位機能から見た六つの Backend

[統合時の比較](../agent-delegation-phase1/implementation-progress/phase-07-b-backend-sharing.md)を起点に、管理された新経路だけを比較する。**済** は現実装、**試** は製品 Fixture の既存証拠、**実** は範囲を限定した実体確認、A〜F は Phase 8 案、10 は Copilot 後続、**無** は非対応、**禁** は契約上許可しない操作、**未** は未検証。空白を許可と解釈しない。

| 利用形態 | Rei Local | plan-http | codex-app-server | codex-cli | claude-code | copilot |
|---|---|---|---|---|---|---|
| 手動 | 済・試 | 済・試 | 済・試 | 済・試 | 済・試 | 済・試 |
| 親 Run | 旧済、v1 A | 限定済、A | 無 | 無 | 無 | 10-E 候補 |
| Standing Grant | 外部用は不要 | 一系統済、B | 無 | 無 | 無 | 10-E 要審査 |
| Goal | C1 | B＋C1 | 無 | 無 | 無 | 未 |
| DAG | C2 | B＋C2 | 無 | 無 | 無 | 未 |
| Scheduler | C3 | B＋C3 | 無 | 無 | 無 | 未 |
| Dot / 固定 Job | C4 | B＋C4 | 無 | 無 | 無 | 未 |
| 固定 Snapshot | host 入力、外部契約対象外 | 済・試 HTTP | 済・試 RPC | 済・試 stdin | 済・試 stdin | 済・試 SDK |
| ホスト Tool | 済・許可制 | 無 | 現行禁、D 候補 | 禁 | 禁 | 禁、10-D |
| 任意の直接 FS | 禁 | 禁 | 禁・隔離未 | 禁・隔離未 | 禁・隔離未 | 禁・隔離未 |
| review request | E 条件付 | E 先行 | E 固定のみ候補 | E 固定のみ候補 | E 固定のみ候補 | E 固定のみ候補 |
| 隔離実装 | F 提案のみ、適用はホスト | 無 | 無 | 新経路無 | 新経路無 | 10-F |
| 外部 Session 継続 | 対象外 | 無 | 無 | 無 | 無 | 10-E |
| 既存 Session / 自律権を暗黙継承 | 禁 | 禁 | 禁 | 禁 | 禁 | 禁 |

## 組合せの検証

- 能力の AND 条件は route owner、認証と課金元、明示モデル、対応入力と成果 schema、操作ごとの予算、停止・復旧、実効隔離、実行主体。表示・metadata 取得だけで発行権を得ない。要求の一部が未検証ならその計画を拒否する。親委譲と固定手動は別能力。
- Local の Tool はホスト制御下。C は割当可能な親枠と重複排除が必要。HTTP 自動起動は caller を含む Grant と B の管理制限、C2 は並列余裕と依存の採用も必要。D は既存の no-tools とは別宣言で、追加開示、応答による推論、同時曝露を立証する。E は人の単発承認、資料の網羅性と評価基準が照合できる範囲。F は提案者の能力に加え、ホスト適用・OS 隔離・独立評価・Git CAS が必要。
- 外部のホスト予約・操作発行上限・ホスト期限は強制可能な単位で Strict。外部停止、Provider 内の call 数・費用や実時間の Strict を要求されたら証明できない経路を拒否。Observed は明示許可とし、既知小計、欠損、請求、外部曝露を別表示する。

| 根拠 | 停止、終端、復旧 | 原資と会計 | 実配備の判定 |
|---|---|---|---|
| [Local](../agent-delegation-phase1/implementation-progress/phase-03.md) | ホストの取消・子 Run と既存 Checkpoint | Run の step・モデル枠。外部用台帳とは別 | 構成別 UNVERIFIED。管理済み接続と現在権限を要求 |
| [Plan](../agent-delegation-phase1/implementation-progress/phase-05-product.md) | SSE 終端。remote stop / replay 不可 | 確認した subject。発行単位と報告 token、未確定分を保持 | 実口座 UNVERIFIED。新規管理領域と witness |
| [App Server](../agent-delegation-phase1/implementation-progress/phase-06-verification.md) | interrupt 受付と thread / turn 終端を分離 | 同じ Plan 原資。turn 内累積最大、確定課金は未 | Windows x64 実・無課金の限定試験。推論 UNVERIFIED |
| [Codex CLI](../agent-delegation-phase1/implementation-progress/phase-07-a-codex-cli.md) | 専有プロセス停止、JSONL 終端・exit と両 pipe EOF | Plan 登録。thread 累積、cache / reasoning は内訳 | 標準 NOT READY。新旧排他と回収、Native 未 |
| [Claude](../agent-delegation-phase1/implementation-progress/review-r51-r55.md) | instance と Session owner、result と exit / drain | 全 API 登録共通。message / 主ループ結果は別系列の小計、modelUsage・推計額・請求を区別 | 標準 NOT READY。購読は別経路、Native 起動拒否 |
| [Copilot](../agent-delegation-phase1/implementation-progress/review-r41-r45.md) | abort 受付、idle、有限 callback | 配備別単一支払主体。event / API call を区別した小計 | 標準 NOT READY。実・Windows / Linux x64 無認証。JVM 限定 |

外部五経路の再起動は元の台帳によるローカル照合が基本。UNKNOWN を自動再送せず、後着監査を採用と分離する。上記は履歴とコードの比較で今回の実機検証ではない。
