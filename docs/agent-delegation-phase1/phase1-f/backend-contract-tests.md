# Backend 共通契約と能力別の検証表

Contract test kit は全 Runtime に同じ fixture を適用し、capability matrix が真の経路だけに能力別 suite を追加する。unsupported は標準の拒否結果と 0 outbound calls を評価する。fixture の fake transport、process log、永続 store の観測を証跡とする。

| 適用 | 契約 | 最低限の fixture |
| --- | --- | --- |
| 全種別 | version/capability は宣言と観測を区別。欠損・不一致は fail closed | 未登録 type、環境不一致、旧 version、metadata timeout |
| 全種別 | 不変 plan receipt、実行前 authz、期限、revoke、idempotency | 署名主体不一致、digest/epoch mismatch、同一 request key の異なる payload、複数 operation |
| 全種別 | cancellation と終了は別状態。終了後の receipt/result は読取のみ | start/cancel 競合、terminal 後の通知、外部状態不明、失敗メッセージの秘匿 |
| 全種別 | JSON envelope 検証、使用量 unknown、証拠と projected event、output 上限 | 無効 JSON/UTF-8、schema/証拠/意味、重複イベント、未知費用と観測枠 |
| model listing | catalog の scope と TTL、default/refresh/offline、unsupported | Profile 前後の同じ binding、未認可 cache、期限、排他 flag |
| fixed snapshot | 送信素材の固定と権限の積集合 | 容量、symlink、TOCTOU、変更 digest、観測できない外部読取 |
| Tool callback / dynamic | operation ごとの名前・引数・path と実効の capability | 未登録 Tool、親が持たない権限、外部からの callback 再送、revocation |
| worktree | 実体・範囲、独立 home/cwd、変更・成果の所有 | 別 repo、汚れ、path escape、子プロセス停止、Git claim |
| session / resume / reconcile | provider ID と binding 固定、重複受付を防ぐ | 次の owner epoch、別 account、out-of-order、crash after send |
| strict quota | 発行前予算、未知を free と見なさず厳格枠を維持 | shared cap、同時派遣、reconcile、限度超過、時刻揺れ |

## 管理・入口の parity

- 設定の strict decoder は入力パス、duplicate/unknown keys、参照閉包、明示 disable、途中書込と同時 reload、設定の error line/column、last-known-good revision を確認する。
- discovery は stale cache と失効、flags の排他、metadata と inference の分離、scope を変えた同一 model ID でキャッシュが共有されないことを検証する。
- grant/予算は lineage の stale replay、改名、二重 renew、R12 の scope deny と authorize の競合、別 run の共有残高と UNKNOWN を検証する。
- CLI / Web API /親 Tool は同一入力・principal で同一 action と safe error。親 Tool から accept/commit/merge、無権限の live/reenable を拒否。許可主体の API 再送が生成する durable effect は 1。

test kit に実 account は不要。live の追加証跡は [外部運用](live-and-copilot.md) を参照。CLI/API、parent Tool と Workflow も同じ fixture contract に対して authz と side effect を比較する。

Phase 5 の製品試験は `PlanShellExecutionTest`。固定送信、分割・修復、親 Run の恒常許可、停止後の終端証拠、両 DB の巻き戻り、U3 を実際の Shell・HTTP・SQLite に接続する。`SqliteDelegationLedgerTest` と `SqlitePlanDispatchOwnershipTest` の競合試験は別 worker と接続を使用する。[検証記録](../implementation-progress/phase-05-product.md)
