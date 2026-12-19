# Phase 1-D〜1-F への要求

以下は引き継ぐ契約。Java API、YAML、コマンド、物理スキーマ、段階移行の手順は各フェーズで設計する。

## Phase 1-D Backend SPI

- 計画から許可済み情報だけを取り出す実行入口を設ける。共通要求には所有範囲、試行と操作の相関、凍結計画、期限・予約参照、送信方法、検証要件を入れ、本文またはアクセスハンドルを必要な範囲で渡す。
- 結果は実行確度・生の外部結果への制御された参照・終端証拠・診断・利用量、任意の固有スキーマ版、外部 Session／Turn を返せる。公開された結果だけで Workflow の成果を採用しない。
- 実行ハンドルの寿命、disposal、外部参照への再接続、停止受付・停止証明、順不同・重複イベントを規定する。照会、結果再取得、冪等キー、再開・継続はオプション能力。再送の効果と有効期間を検証可能にする。
- 安全境界の種別、適用条件、確認時点・理由、報告不能を表せる。アダプターの申告をホストが検査する。未知の詳細も安全なバージョン付き拡張として診断に残せる。
- Local、Plan HTTP、Codex App Server、CLI の違いを最低一つずつ当て、認可境界・usage の単位・観測できる終端の差を消していないか確認する。[適用可能性](backend-applicability.md)

## Phase 1-E 設定・ディスカバリー

- Role／Profile／Policy の独立管理と、登録済み SubAgent からの参照を提供する。名前と版、解決結果、選択理由、Profile が失効した場合の表示を共有する。
- catalog のモデル一覧、明示指定、既定利用、実行で確認した能力、接続・認証状態を別々に表示する。利用者とアカウントを束縛し、人間操作が必要なログイン・ログアウトを発見系と区別する。
- 静的設定の検証と、実際の認証・権限・Runtime 能力を確かめる動的な検証を分ける。動的検証の通信、費用またはデータ公開の有無を提示する。ひな形が未知能力や資格情報を埋めないようにする。
- CLI／Web／GUI が同じ解決・検証・承認のサービスを利用する。利用者が停止・回復・消費不明の差を把握できる投影を用意する。[利用者判断](user-decision-points.md)

## Phase 1-F 移行・テスト

- 既存 Role loader、Tool 認可、固定接続、Local loop、Plan verifier、RPC、CLI executor、概念別の台帳、隔離実装を再利用候補にする。旧 ExternalAgent 固有の記録は U4 に従い、共有認証・承認・予算、通常／Local の Checkpoint、未確定安全記録、未マージ成果と Worktree を保全する。受付停止、稼働・保留の照合、参照の確認、同等の業務機能と安全性の確認後に固有記録の撤去を設計する。
- Characterization Test は抽出直前に小さく追加する。送信意図の前後のクラッシュ、承認後の版／登録差し替え、取消と遅延成果、Side effect Unknown と二重 merge、外部 usage なし、並列と DAG の cancel を既存 fixture と一緒に固定する。実装は t_wada 流の TDD と細粒度コミットを前提とする。
- Backend Contract Test は利用可能と宣言した能力だけに適用。必須能力不足の事前拒否、上限と送信範囲、イベント重複や順不同、停止証拠、結果不明の非再送、秘密の非露出、会計の重複排除と永続再開を検証する。実機のアカウントやネットワークを必要とする保証はテスト層を分ける。
- 新規受付と旧実行の照会・保全を分け、既存通常チャットと並行可能な置換境界を設ける。安全性同等性テスト、読取り／監査、保留実行の扱いを撤去前の判定条件にする。

[DurableSubAgentRepositoryTest:152](../../src/test/java/dev/mikoto2000/rei/subagent/DurableSubAgentRepositoryTest.java#L152) [ChatGptSubAgentBackendTest:731](../../src/test/java/dev/mikoto2000/rei/subagent/ChatGptSubAgentBackendTest.java#L731) [ExternalReviewHistoryTest:212](../../src/test/java/dev/mikoto2000/rei/externalagent/ExternalReviewHistoryTest.java#L212) [PlanAppServerClientTest:247](../../src/test/java/dev/mikoto2000/rei/chatgpt/PlanAppServerClientTest.java#L247) [Phase 0 テスト調査](https://github.com/mikoto2000/rei/blob/8b67f5453520aed9beaf89eaee3a3797248e1db1/docs/agent-delegation-phase0/test-inventory.md)
