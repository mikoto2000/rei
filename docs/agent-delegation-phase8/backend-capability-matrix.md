# 上位機能から見た六つの Backend

8-E は [R98〜R102 の契約](implementation-progress/review-r98-r102.md) を適用する。手動固定 Plan HTTP に限定する。宣言した Git SHA は未検証。別評価・提案は毎回新しい承認を要する。

制御 RPC の配送世代・効果別証明は試験構成に限る。[R97-A の有効化条件](implementation-progress/review-r93-r97.md#r97) が未達の実 Runtime は no-tools のまま。

8-D の App Server 専用試験は配布能力に加算しない。他の Backend は変更なし。 [8-D の適用条件](implementation-progress/phase-08-d.md#範囲と信頼境界)

Dot の限定対象は固定一名の Tool なし Local と固定資料 Plan HTTP。[8-C4 の実装記録](implementation-progress/phase-08-c4.md#依頼と会計)を参照。実環境 NOT READY。

[Scheduler の限定経路](implementation-progress/review-r83-r87.md) は同一の明示選択と有限の各1枠に限定。別 boot による既存予定の発行権復元は全 Backend で無効。

C2 の [依存入力](implementation-progress/review-r78-r82.md#r78) は後続 Local のみ。後続 Plan HTTP は順序制御に限定する。

Goal 行は [R74 の限定能力](implementation-progress/review-r73-r77.md#r74) に従う。固定 1〜16 件の逐次実行に限り、別 Run の追加発行、並列、Strict token は対象外。

[発行経路と writer の一覧](implementation-progress/review-r68-r72.md#writer-対応表)を参照。複数 Standing Grant は管理 Plan HTTP 固定レビューだけに対応する。手動の別 Backend でも同じ原資に属する限り共有上限と発行停止を引き継ぐ。

8-A 以降の着手・受け入れ条件は[親 Host 契約](parent-host-contract.md)に従う。Local は一購読の能力と[使用量の方式](implementation-progress/review-r63-r67.md#r65)を別々に確認する。実接続は未実証。

[統合時の比較](../agent-delegation-phase1/implementation-progress/phase-07-b-backend-sharing.md)を起点に、管理された新経路だけを比較する。**済** は現実装、**試** は製品 Fixture の既存証拠、**実** は範囲を限定した実体確認、A〜F は Phase 8 案、10 は Copilot 後続、**無** は非対応、**禁** は契約上許可しない操作、**未** は未検証。空白を許可と解釈しない。

| 利用形態 | Rei Local | plan-http | codex-app-server | codex-cli | claude-code | copilot |
|---|---|---|---|---|---|---|
| 手動 | 済・試 | 済・試 | 済・試 | 済・試 | 済・試 | 済・試 |
| 親 Run | 旧済、v1 A | 限定済、A | 無 | 無 | 無 | 10-E 候補 |
| Standing Grant | 外部用は不要 | 一系統済、B | 無 | 無 | 無 | 10-E 要審査 |
| Goal | C1 | B＋C1 | 無 | 無 | 無 | 未 |
| DAG | C2 | B＋C2 | 無 | 無 | 無 | 未 |
| [Scheduler](implementation-progress/phase-08-c3.md) | 試・固定1購読 | 試・管理 Grant、固定資料1枠 | 無 | 無 | 無 | 無 |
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

## R61 実効モデルの証拠

設定や自己申告は選択意図、実行時報告は当該呼出しの観測、検証済み配布・経路との対応は由来の根拠。別々に出所・版・対象・期限を記録する。現行に全経路共通の実効重み証明はない。下表右列を証明できない比較は原則 UNKNOWN。

| Backend | 現行で得られる情報 | 8-F で実証を要する対応 |
|---|---|---|
| Rei Local | [LocalAgentBackend](../../src/main/java/dev/mikoto2000/rei/subagent/LocalAgentBackend.java).observeModel は選択した接続で応答 metadata の既知名を記録。初期 UNKNOWN | 全呼出しの実接続とロードした配布物、重み hash・親版・量子化履歴を管理登録と照合。最後の既知名だけでは不可 |
| Plan HTTP | [PlanClient](../../src/main/java/dev/mikoto2000/rei/chatgpt/PlanClient.java) の可視カタログと要求 model。[PlanSseAssembler](../../src/main/java/dev/mikoto2000/rei/chatgpt/PlanSseAssembler.java) のエラー分類は由来を返さない | 固定登録・宛先と全応答の実効 revision、ルーティング保証 |
| Codex App Server | [PlanAppServerRpc](../../src/main/java/dev/mikoto2000/rei/chatgpt/PlanAppServerRpc.java) の model/list、thread 開始時の model・modelProvider 検査 | turn 内部を含む実モデル、変更通知とサーバ側の固定版 |
| Codex CLI | 明示指定と管理実体、[CodexCliEvents](../../src/main/java/dev/mikoto2000/rei/delegationplan/CodexCliEvents.java) の JSONL による turn・usage 観測 | 実効モデル確認が別途必要。CLI 本体の hash は重みの hash ではない |
| Claude Code | [ClaudeCodeEvents](../../src/main/java/dev/mikoto2000/rei/delegationplan/ClaudeCodeEvents.java) の init と message.model、[ClaudeCodeAccounting](../../src/main/java/dev/mikoto2000/rei/delegationplan/ClaudeCodeAccounting.java) の modelUsage | 主・補助呼出し別の由来、別名と実版の対応、欠落・重複の識別 |
| Copilot Java SDK | [CopilotTurn](../../src/main/java/dev/mikoto2000/rei/copilot/CopilotTurn.java) の model イベント、usage、model metrics、変更検出 | SDK 報告と Provider の全実効版・fallback の対応。能力追加は 10-D〜F の該当段階 |

同一配布の重み、証明済み別名・別サーバー・同じ原型の量子化違いは SAME。確認できた別基盤は DISTINCT。同系列のサイズ・revision 違い、fine-tune は初回は由来が同じ単なる変換なら SAME、別学習で異なる基盤と検証できる場合に限り DISTINCT、それ以外は UNKNOWN。複数実効モデルなら全組の相違が立証されて初めて DISTINCT。一つでも同一なら SAME、残りの未確定は UNKNOWN。Provider、Runtime、接続、Profile、ファイル hash の相違だけで昇格しない。DISTINCT でも評価主体の独立性、見落としの非相関を保証しない。[選定規則](isolated-implementation-workflow-design.md#r61-選定と実効モデルの再照合)を適用する。

## 8-E の対象

Grant のない Plan HTTP の固定一組と、旧 CLI・購読を維持する範囲は [8-E の記録](implementation-progress/phase-08-e.md) を参照。

## 8-F の配備範囲

[独立性とモデル証拠](implementation-progress/phase-08-f.md#p8-u1c-と-r61)を満たす試験 Host の Rei Local だけを提案者・評価者とする。いずれも固定入力と構造化応答に限定し、既存六 Backend のレビュー能力から直接編集、テスト起動、Git 権限を導出しない。実主体・OS 隔離は実配備前に別途実証する。
