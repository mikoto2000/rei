# Phase 10-D〜F　横断設計と受け入れ条件

基準は [#758](https://github.com/mikoto2000/rei/pull/758) の `3f684c0c403547fab6904ba91ed8a37bad9bfee3`。開始時 fetch との差分なし。schema 43。案C'' の[受入条件](phase-09-direct-acceptance.md)と[開始条件](phase-09-to-10.md)、[正式依頼](../phase1-f/implementation-briefs/phase-10.md)、[共通条件](../phase1-f/live-and-copilot.md)を適用する。旧権限、旧案件、旧資格情報を移管しない。実設置への操作と公開は範囲外。

## 制御する境界

[固定版](phase-10-a-sdk-and-runtime.md)と [R41〜45](review-r41-r45.md)を維持。Java SDK 2.0.12、Runtime 1.0.125、protocol 4。配布ソース JAR SHA-256 `0485ff6d8a3676689490c357c50154420ee5248e7c6f1cf85d803569b2187fec` を再照合した。
[Session](https://github.com/microsoft/copilot-sdk/blob/04645ce13c6ccc80738c7db89706bacc9c04ae30/java/sdk/src/main/java/com/microsoft/copilot/CopilotSession.java) は handler ありの外部要求を非同期処理し例外時も回答し得る。SessionRequestBuilder は handler の有無を hasHandler に設定する。D では handler なしの固定宣言、external_tool.requested の通知、experimental な session.tools.handlePendingToolCall の明示呼出しに限定。外部要求に turn はなく、completed にあるのは requestId。実体・接続世代・単一進行 turn・配送寿命の独立な確認を要する。SDK の型は copilot パッケージに閉じる。
[継続](https://docs.github.com/en/copilot/how-tos/copilot-sdk/features/session-persistence) と [固定版 Client](https://github.com/microsoft/copilot-sdk/blob/04645ce13c6ccc80738c7db89706bacc9c04ae30/java/sdk/src/main/java/com/microsoft/copilot/CopilotClient.java) の resumeSession は本人性、未配送一覧、権限の継続、課金停止を証明しない。実配備での配布物別証明が取れるまで拡張は隔離した構成だけ。通常の設定、CLI、MCP、環境変数から拡張を選べない。10-C の Tool-free を維持し、実 Runtime を開ける launcher には拡張を渡さない。

## 要求、依存関係と検証

|単位と開始条件|再利用と差分|受け入れ試験、停止条件|
|---|---|---|
|D　A〜C、Phase 9 統合、[R93〜97](../../agent-delegation-phase8/implementation-progress/review-r93-r97.md) 成立後|PlanShellExecution、SourceDisclosure の要求・実行・開示・発行、ParentBoot、HostDisclosure、独立状態証跡を再利用。本人の単発、隔離原資の二枠。初回は目録だけ。固定資料一件に対する追加承認に元実体、session、turn、call、型付き要求 ID、元 lease、マスク後応答の実パラメータ全体を結合。SDK 用の相関・引渡しと効果証明を追加|実 SDK と合成 stdio で P → K → 固定 → 本人判断 → D claim → 元の一回の送信 → 受付 → 二効果確認 → 採用を照合。30秒以内かつ既存有効期限の最短、待機中も停止を検査。別引数、重複、失効、切断、停止、送信競合、証跡の片側復元を注入。RPC 完了、idle 単独では採用不可|
|E　D の独立判定後、A〜C と 8-A〜C、R41〜43|D の権限に依存しない Tool-free。既存 Session 台帳と元 Operation、保護計画、本人、登録世代、モデル、原資、現在権限、元 turn を結合。継続は明示した元操作から新規の承認・予約・claim に限る。接続回復のみで送信しない。自動は管理親の固定一件だけ。ParentActivation、Standing Grant、元 debit、親子予約、独立証跡を使う|同一受付再配送、別 owner、世代差、現権限の縮小、同一原資の別名、再接続失敗・取消・遅延、欠損と復元を照合。新世代の再認証でも元登録・同じ支払主体の証明がなければ拒否。本人限定診断と既存証拠の参照のみを許す。再起動後の回収は所有証明のない実体に触れず保留|
|F　D・E の個別判定後、8-E・8-F と [R103〜107](../../agent-delegation-phase8/implementation-progress/review-r103-r107.md)|新しい Tool-free の固定提案だけ。ImplementationService の固定レビュー、正規依頼、revision、計画、baseline と本人の事前承認に結合。提案者の SDK 呼出しに元 root・一枠・発行証跡。独立評価者は別主体の Local を維持。D の開示や Session 継続は不可|合成 bare repository の note.txt だけ。Host 検査と固定 recipe、Artifact、R61、本人受領と却下、commit と merge の別決定、部分確定と復元を照合。評価者に旧文脈を渡さず SDK に編集、Tool、Shell、Git 権限なし|

## 共通の失敗と進行判定

発行前の失効は拒否。意図確定後の通信断は UNKNOWN、停止・失効で採用を閉じる。abort の受付、ローカル終了、Provider 停止、課金停止を分離。元 callback からの有限の後着観測と矛盾時隔離を保ち、API call 別の既知小計と未確認分を区別する。二効果に同じ量を重複記入しない。片側復元・所有者不明で新規発行も自動再送もしない。証拠を保ち元 owner が照合する。起動後の障害に備え同一原資の独立 witness と現在の admission を使い続ける。

設計、D、E、F、全体で独立担当がコード・保存結果・再実行の範囲を分けてレビューする。各段階で Red、Green、関連回帰、台帳の直接検査、静的検査を行い、必須指摘を再検証してから依存する経路を進める。未証明部分は閉じ、独立する限定経路のみ続行。最後に同一コードで Windows 全体、WSL2、軽量 CLI、静的解析、配布設定と参照を照合する。

[Phase 11](../phase1-f/implementation-briefs/phase-11.md)へは [#706](https://github.com/mikoto2000/rei/issues/706) の五条件を SDK 別に引き継ぐ。実課金・本人性、Tool と通信の実効制限、外部発行数と停止、crash 回収、独立媒体、OS 強制隔離、Native 実体、長期保存と運用の証明は別途必要。8-D 全体 PARTIAL、production Host 無効、実環境 NOT READY。
