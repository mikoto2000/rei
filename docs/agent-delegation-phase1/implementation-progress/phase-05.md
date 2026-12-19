# Phase 5 外部実行の実装記録

作業基準と main の変更は [main 統合記録](phase-05-delta.md) に記載した。Phase 5 の新経路は登録済みの製品入口を持たず、固定要求の検証用 Fixture からのみ実行する。

## 物理永続化と所有権

`StorageMigrationCoordinator` の追加 migration 28 は `storage.db` に次の表を追加する。

| 表 | 保存する事実 |
| --- | --- |
| `delegation_attempts` | Project・Session・principal、ローカル受付キー、解決済み計画と Snapshot の参照、指紋、固定モデル・登録世代、期限、worker lease と epoch |
| `delegation_decisions` | 人間の決定参照を一つの Attempt または Grant lineage へ束縛する |
| `delegation_grants`、`delegation_grant_debits` | 固定された開示・認証・課金スコープの指紋、有効期限、取消、activation と lineage の累積利用 |
| `delegation_operations` | sequence と実バイトの指紋、発行意図、送信の可能性、終端の証拠、観測された使用量、検証採用参照 |
| `delegation_exposure` | 永続した曝露上限と deny。ホストの待機終了や lease の期限では曝露を解放しない |

同じ Project・Session・principal・受付キーは同じ計画 digest に限り同じ Attempt を返す。現行 epoch と lease、deny、固定 payload、個別承認または恒常許可、曝露上限を確認し、最初の claim と承認消費・Grant debit を一つの SQLite connection に確定する。短い writer lock は確定から非同期送信の開始までを停止・deny と直列化する。HTTP 応答待ちはそのロックの外側で行う。現在の保証範囲は同じデータディレクトリの一つの起動プロセスと、同じ writer fence を使う経路である。

結果受領と検証採用は別の更新。停止後に有効な終端証拠と使用量を追記できるが、旧 lease から採用できない。応答が確認できなかった操作は `POSSIBLE` として残り、期限切れ後の照合で Attempt は `UNKNOWN` となる。受信できなかった使用量は NULL として保持する。元の Attempt を削除、リセット、自動再送しない。

## Plan HTTP と現行の制約

`PlanHttpDelegationBackend` は SPI から固定済み操作だけを受け取り、`PlanHttpOperation` が台帳の発行フェンスと結果検証を適用する。既存 `PlanClient` が送信 JSON、登録済み認証、アカウント枠、HTTP/SSE を扱う。送信前に固定されたモデルと登録を照合し、live model catalog の照会は従来の明示操作に残す。固定要求を作る呼び出しにネットワーク処理はない。結果検証の production wiring は未提供で、Fixture は検証結果と採用時の状態を別々に確認する。

ホストの厳密な上限として、承認済み操作数、lease と計画の期限、未確定も数える曝露、恒常許可の累積利用を取り扱う。トークンは提供元の終端応答から観測する。厳密なトークンや金額の制限、親・Goal の別 DB と共有する予約、追加枠・拘束解除、U3 の人間操作は未接続。審査済みの共有予算準備なしで親実行から発行する経路は構成しない。

本実装は固定された単一 Plan HTTP 推論を対象とする。既存の分割・修復・意味検証が使う操作、固定 Snapshot の作成と保護本文の永続化、観測・通知の再配送、設定と CLI の受付、既存経路と共通の発行所有権は未接続。旧経路を使う操作と新経路で同じ操作を発行しないための製品側の切り替えが証明されていない。現時点の `plan-http` は設定から選択できず、通常チャット・既存の Plan HTTP・Local が既存の入口を所有する。

公開 API の停止は background 要求を対象とする。現在の固定 Plan HTTP はその契約で送信せず、停止はホスト側の採否フェンスと接続取消として扱う。外部停止・既存操作の結果再取得・課金経路の保証は個別に証明が必要。[OpenAI Responses API の停止契約](https://developers.openai.com/api/reference/resources/responses/methods/cancel) [ChatGPT と API の課金](https://help.openai.com/en/articles/9039756-managing-billing-for-chatgpt-and-the-api-platform)

## 後続への引き継ぎ

Phase 5 の再開条件は、既存承認・親予算との準備 receipt、Plan HTTP の多段操作ごとの承認済み payload、固定 Snapshot と結果の保護保存、旧新入口の所有権、および製品設定・照合と通知の完成。Phase 6・7・10 では固有 Runtime の開始と停止・証拠を、この境界と同じ強さで検証する。未確定を安全に保持できるまで、次 Backend の製品実行を先行させない。

[最終テスト・品質ゲートと自己レビューの記録](phase-05-verification.md)
