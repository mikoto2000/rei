# 実装着手判定と自己レビュー

**条件付きで実装着手可能。最初の作業は P2 の特性化と契約の固定。** 本計画のレビュー後に着手し、P3 以降は各 Phase の exit evidence を揃える。外部 Runtime は P2〜P4 の計画を書いたことを根拠に有効化できない。

| 自己レビュー観点 | 設計上の解決・後続証跡 |
| --- | --- |
| 共通基盤だけで長期化していないか | P3 で通常入口から Local 結果を返し、P5 で Plan HTTP を実接続無しの adapter で確認する。 |
| 失敗と未知を区別しているか | prepare/charge/start を保存し、送信後の不明を terminal failure や自由な再送に変換しない。 |
| 認証と課金を混同していないか | RuntimeEnvironment、AccountBinding、BillingRoute、モデル発見は別の evidence。確認のない binding は fail closed。 |
| 動作上の互換を保てるか | 実在 Role、Tool 集合、JSON/証拠・意味検証、承認・修復、resume/cancel を P2/P3 で fixture 比較。 |
| reload と緊急停止を混同していないか | last-known-good の reload と永続 deny を分離。deny は再起動後も適用し、操作権限を分ける。 |
| 新旧を二重実行しないか | owner pin と operation idempotency を先に書き、legacy continuation の owner を維持。 |
| Workflow の権限が親 Agent に漏れないか | lifecycle の human-only 操作を API principal で強制。独立評価と Git ref 比較を前提にする。 |
| 旧データを復元できるか | U4 を drain/restore/dry-run/承認後に分離。Git・認証・hold を処分対象から除外。 |
| Phase を独立依頼できるか | 各 brief がスコープ、実行条件、提出証跡、次 Phase へ進む条件を単独で定義する。 |

今回追加で選択が必要な利用者判断はない。実装レビュー時は [SQLite](persistence-design.md) の transaction/backup rehearsal、[テスト](test-strategy.md) の exit gates、[外部実行](live-and-copilot.md) の認証証跡、[移行](workflow-and-rollout.md) の owner/restore を未検証の項目として扱う。未確認条件を capability の成功として登録しない。

## Phase 1 から維持する決定

[U1〜U4](../confirmed-decisions.md)、[R1〜R4](../review-resolution.md)、[R5〜R9](../phase1-d/review-r5-r9.md) を引き継ぐ。共通委譲と通常チャットの接続は別責務、Role・Backend・Policy・Workflow を分離し、隔離実装の人による承認・採否と旧データ処分をホストで管理する。論理委譲と試行、外部発行前の固定認可、停止・結果・受入の区別、使用量と曝露、不明の保全、Java の生成境界を維持した上で、設定・操作・移行の条件を具体化した。

## リリース受け入れ

| 群 | 判定 |
| --- | --- |
| architecture | common core が transport/CLI/永続実装に依存せず、各入口に実行と承認の単一 owner がある。 |
| 機能 | 3 Role の成果/安全動作を比較し、採用 Backend と Workspace/Workflow の capability を各々証明。 |
| 利用者体験 | 初回手順、runtime 無効理由、課金確認状態、承認と post-run の差分・停止が CLI/API で追える。 |
| 安全 | 無権限・認証不明・予算超過は発行せず、二重 dispatch と外部 UNKNOWN の再送が fixture で 0。 U4 の対象・復元・承認を実証。 |
| 保守性 | phase の CI と rollback rehearsal、capability 追加の contract test での再検証、保留の再開条件が記録される。 |
