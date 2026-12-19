# Phase 5 の main 統合記録

## 作業基準

- 開始時の `origin/main` は `ee4020ac10269042baa1a4140d040222a8692321`。前回基準は `c3659565fdb6004d4c560f91c3f5d5426a95b2b8`。
- Phase 2〜4 のレビュー承認済み成果は `588b348b7e23ded07c532ac8ee8bff5452ac3942`。既存の全体検証対象は `2f85a07d3adaaf66453f01d8067ac514b0306735`。
- 祖先関係に加え、原基準に対する双方のツリー差分を比較した。Agent Backend SPI、Local 設定・管理、R19〜R24 のテスト、Phase 1 の設計文書は最新 main に存在しなかった。承認済み成果を Phase 5 の Worktree で一度だけ統合した。
- 統合コミットは `7fcdf5d57148dc318ffb6d1a5e1cbf27e8845e48`。唯一のテキスト競合は `ChatConnectionServiceTest`。main の補助推論接続の回帰テストと Phase 2〜4 の Local 接続テストを両方維持した。

## 追加変更と扱い

| main の追加コミット | 分類 | Phase 5 の対応 |
| --- | --- | --- |
| `501926416`、`86bd4b08e`、`ee4020ac1` | Phase 5 への影響なし | Bluesky の facets、ドラフト用ツール範囲と検索の明示設定、ルート lockfile を維持する。Run のツール範囲とチェックポイントへの保存を委譲権限と混ぜない。 |
| `6729982ff`、`93a1b7735` | 既存設計の前提変更 | #686 の修復・再開を継承。現在チャット接続での入力再構築と表示履歴の投影は通常会話の責務。外部操作の固定登録は変えず、通常の Resume に外部再発行を接続しない。 |
| `ab9f04c07` | 軽微な実装上の影響 | 補助推論は親 Run または現在の選択を継承する。Phase 5 の Profile は明示されたアカウント・モデル・登録世代に固定し、通常チャット選択へのフォールバックを入れない。 |
| `1986aee45` | Phase 5 への影響なし | 通常 Responses 経路の診断。Plan HTTP は `PlanSseAssembler` と `PlanClient` の分類を再利用する。 |
| `7975f9cf6` | 既存機能による代替が可能 | 既存 review/durable 参照の所有者と生存確認を再利用する。外部操作の未確定記録の保持は既存 Tool discovery の寿命から独立させる。 |

Agent Backend SPI、`DelegationService`、`DelegationAdministration`、設定と Local 実装は承認済み成果から取得する。main の `ToolPermissionGuard`、既存承認・Continuation、RunRegistry、Goal・Scheduler・Dot・DAG、イベント配信、CLI・Web API・Native Client の入口について、Phase 5 向けの新規受付を既存入口に暗黙に追加しない。認証と通信は Plan の既存登録・アカウント容量・認証世代と固定 Snapshot の承認契約を基準とする。

`StorageDatabase.transaction` と `StorageMigrationCoordinator` を採用する。Tool 承認と Goal の別 DataSource は暗黙にトランザクション参加しない。外部発行の照合に必要な永続準備が証明できるまで既存親経路を開かない。RunRegistry の短期保持や通常会話のイベントに発行意図・集約・課金事実を代行させない。

## Characterization

`ChatGptSubAgentBackendTest` は承認拒否、Snapshot の fingerprint と引用、分割や修復、使用量・期限・共有予算、送信後不明を確認する。`PlanClientTest` は認証世代、モデル一覧、許可された JSON、HTTP/SSE 応答の分類、および発行ガードが拒否したときに POST が起きないことを確認する。`ChatConnectionServiceTest` と `CheckpointProtocolResumeTest` は通常接続と再開の非回帰を確認する。

## 製品接続の継続分

継続実装の起点は `3bfbe96403d9ff4f18915f13e9589339ac82ad70`、Phase 2〜4 承認済みは `588b348b7e23ded07c532ac8ee8bff5452ac3942`。作業開始時と最終検証開始時の `origin/main` は `ee4020ac10269042baa1a4140d040222a8692321`。双方を含む起点から専用 Worktree で実装した。前回提出後の main 追加差分、重複取り込み、上流との競合はない。製品接続の対象コードは `1af54df6406ef9ed0605ea0ec886c787f1b0362b`。[利用例・制約・検証結果](phase-05-product.md)

## 初回の最終検証と提出

最終検証前および提出前の `origin/main` は `ee4020ac10269042baa1a4140d040222a8692321`。作業中の fetch で追加コミットは確認されず、最新 main からの未取り込み変更はない。最終検証コードは `80ff66d6468b7b6dc60bb45f1bafc86c9ecf3607`。Phase 5 の実装、再利用、未接続の安全境界は [実装記録](phase-05.md)、Characterization、障害・並行処理試験、失敗分類、残存リスクは [検証記録](phase-05-verification.md) に記載した。
