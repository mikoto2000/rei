# Phase 1-E 自己レビュー・契約テスト・引き継ぎ

## 設計の評価と段階導入

- **最小構成**。既存 Rei 接続、v1 YAML、静的検証・reload・ひな形、選択・read-only の委譲と照会から適用する。モデル取得と認証状態は対応可能な登録から順次開放し、恒常許可・予算・安全な停止表示がそろう経路だけを外部自動委譲へ進める。管理 UI や対話ウィザードは前提にしない。コマンドでは既存 Run、承認、Plan 認証と Doctor の仕組みを利用する。
- **拡張**。Plan HTTP で固定 Snapshot と登録済みアカウント、次に App Server／CLI の能力を証明して接続する。profile 前のモデル取得は対応 backend から導入。Copilot はアダプターと公開仕様を確認できた場合に候補へ。Native の管理編集、動的 Project の恒常許可、生の課金問い合わせは別の実効性評価を要する。
- **自己レビュー**。一つの Role と候補集合で構成の増殖を抑え、既存接続を参照する。管理 SPI は実行 SPI に混ぜない。静的検証から外部通信を起こさず、外部権限・認証を catalog で代替しない。ユーザー／親 LLM／Job の主体と承認の差、未確定な予算と曝露を維持した。U1〜U4・R1〜R4 を維持し、R5〜R9 を追跡可能にした。追加の利用者判断は不要。R8 の追加運用枠や U3 は実行時に人間の明示承認を要する。

## テスト要求

| 層 | 確認するケース |
| --- | --- |
| YAML／設定読込 | 最小例と型別例、重複キー／ID、未知項目、型／版エラー、絶対パス・symlink・reparse point、scope 上書き、参照破損、管理者上限、原子的 reload と競合。静的 validate・ひな形生成・補完に transport 呼出しがないこと |
| モデル／認証 | Profile 前後の取得、一致する登録と課金、未対応と空一覧、古い cache の表示・認可への不使用・single flight、logout と登録世代、token refresh と主体変更、認証済みでも能力不足。管理操作は人間と権限を検査 |
| 解決／自動委譲 | agent と Role の曖昧性、既定の選択、モデル手入力と能力判定、禁止候補の明示指定、照合後もフォールバックなし、grant 期限・失効、Scheduler/Dot の主体の持ち越し防止 |
| CLI・API・親 Tool | スクリプト用 JSON と exit code、approval ID と plan digest、受付キーと重複 dispatch、SSE 再取得、外部通信・費用の明示、U3・予算・grant 操作が親 Tool に無いこと、旧通常 Chat 契約の非回帰 |
| R5・R6 | 生 transport 依存の ArchUnit、payload/宛先 mismatch、二重 claim、未承認で発行ゼロ。起動前・process／SDK 初期化・ハンドル到着前後の cancel、遅着解放、共有 process を停止しない |
| R7〜R9 | 終端要約・補完・重複・矛盾・stable key 欠如・メールボックス満杯と永続失敗。未知曝露 2 件と追加枠の重複・期限・遅延終端。Java package 制約、偽造／失効した権限の実行時拒否 |

Fixture は repo 内の 既存 SubAgent 定義検査の設定検査、`ChatConnectionServiceTest`、`PlanClientTest`、`ApprovalContinuationTest`、Phase 1-D の Characterization 要求を再利用候補にする。テスト名・実在範囲は [Phase 1-D の要求](../phase1-d/backend-contract-test-requirements.md) に照らす。CLI 製品の版依存、外部認証・OS 強制・真の停止や使用量は、後続で fixture と実環境の確認を分ける。

## Phase 1-F への契約

1. 現行 SubAgent YAML の項目と既存管理設定を棚卸しし、Role を保持する読み替え、LLM/Plan 設定の再利用、CLI 入口の段階移行を設計する。旧 ExternalAgent 固有設定・履歴の互換は U4 を維持し、安全上必要な最小限の照合記録・共有データ・未マージ成果を保全する。
2. ArchUnit、Characterization Test、Backend Contract Test と、その能力別 fixture を切替前に用意する。t_wada 流の TDD と細粒度コミットで後続実装する。物理 schema や削除は本フェーズで決定・実行しない。
3. rollout/rollback の各段階で plan 版、Grant と認証世代、操作の一回性、Goal／DAG の予約、未知曝露・U3 を維持し、旧入口／新入口が二重発行しない境界を作る。

残る確認は、設置済み Runtime の API・sandbox の実効性、課金と停止の確証、provider 範囲ごとの発行照合、既存ストアでの保存境界、GUI が管理を提供する範囲。設計例は実行・推論を行わず検証する。
