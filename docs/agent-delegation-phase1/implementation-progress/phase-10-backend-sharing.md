# R38　3 Backend の操作・観測・採否

Phase 6 の `FixedSnapshotOperation.Transport` は `PlanSseAssembler.Result` を返していた。10-C の `CopilotTurn` は実 SDK の Session イベントを受け取るため、3 経路に共通する終端、成功、結果本文、観測 token 合計、保護保存する元の証拠を `SnapshotObservation` に抽出した。共通型は `delegationplan` 内部に閉じ、公開 `AgentBackend` SPI の型と署名を維持する。

| 契約 | Plan HTTP | Codex App Server | Copilot |
| --- | --- | --- | --- |
| 選択・権限 | 管理された Plan 認証・明示モデル、既存の人間承認または許可された親 Run | 管理されたインストール・登録、Tool-free の固定資料 | GitHub 主体・認証世代・課金主体・証拠の digest、明示モデル、人間承認のみ |
| 発行と識別子 | 固定 HTTP 要求の claim、サーバーの応答と SSE | 一つの claim、子プロセス、thread/start、turn/start、thread・turn・item | 一つの claim、instance、session、clientTurn、create/send の intent、SDK 受付 message |
| 途中の観測 | SSE の delta と assembler | 接続内 RPC と turn 通知 | `user.message`、`assistant.turn_start`、`assistant.message`、`assistant.usage` 等。非 streaming。部分 text を公開しない |
| 終端・異常 | assembler が確認した terminal / failed。切断だけなら未知 | 対応する thread・turn の terminal と最終 item。子終了だけなら未知 | 受付・turn・最終 message・idle の相関。拒否・不一致・切断・応答喪失は保守的に扱う |
| 停止と照合 | ホストの停止フェンス、既存の台帳照合 | 接続中の turn/interrupt と端末観測 | `session.abort` 受理と外部終了を別々に記録。再起動後はローカル台帳照合のみ |
| 会計 | ホスト発行 HTTP の回数、SDK を介さない受信 token | Runtime operation、turn の累積使用量・部分観測 | Runtime operation、call 単位の入力・出力、任意課金属性。quota の累積値、部分観測、不明を分ける |
| 成果 | HTTP 固有の元の応答 evidence を保存 | 既存の App Server 証跡表と変換結果を継承 | Copilot 固有の Session/turn 識別子と相関した結果を保存 |
| 採用 | 3 経路とも `ProtectedPlanOutcomes` と `FixedSnapshotOperation` が保護保存、Role schema、期待条件、資料参照、停止・承認の最終判定を担う | 同左 | 同左 |

## 実装の分担

| 利用箇所 | 再利用・変更の範囲 |
| --- | --- |
| `DelegationConfigLoader`、`DelegationDefinitions`、`DelegationAdministration`、`DelegationCommands`、`SubAgentCommand` | 既存の v1 YAML、共通シェル、profile/status/models に新しい type を登録。メタデータ用の小さいポート `CopilotDelegationCatalog` を介して SDK の型を管理 API に出さない。 |
| `FixedSnapshotBackend`、`FixedSnapshotOperation`、`PlanShellExecution`、`ManagedPlanPreparation`、`ToolPermissionPolicy`、`DelegationToolPermissionResolver` | 同じ承認・予算・操作 claim・fence・固定資料とホストの結果検証を使用する。Copilot の親経由の自動起動、未確認の strict 上限、Tool の要求を拒否する。 |
| `PlanHttpOperation.observe`、`AppServerSnapshot`、`PlanReviewWorkflow`、`ProtectedPlanOutcomes` | Plan と既存 App Server の終端表現を内部の共通型へ射影し、従来の元 evidence の保存形式を保つ。`CopilotSnapshot` は Copilot 固有の終端結果から直接射影する。 |
| `CopilotBackend`、`CopilotSnapshot`、`CopilotTurn`、`CopilotRuntime` | 独立 descriptor、SDK 入力の固定、stage ごとの journal、Session オプション、相関、使用量、取消、stdio 子プロセスを所有する。 |
| `CopilotSettings`、`CopilotAccounts`、`CopilotEvidence`、`CopilotInstallation`、`CopilotDelegation` | OS・配布物、認証世代、主体・課金、管理者証拠、メタデータのキャッシュ、起動前後の同一性を管理する。 |
| `SqliteDelegationLedger`、`PlanShellActivations`、`PlanRouteWitness`、`StorageMigrationCoordinator`、`CopilotMigration` | 共通の操作・予約・lease・曝露を再利用し、schema 33 に外部相関と観測値だけを追加。Copilot の新規経路は既存データのある環境でも独立 witness を要求する。Plan HTTP の旧経路移行条件は維持する。 |
| `PlanAttemptAdministration`、`PlanBudgetManagement` | 所有者に制限した照会・ローカル照合、部分 token、未知の外部曝露、運用拘束を共通シェルへ返す。 |

共通 SPI に Microsoft SDK の Session/Event、HTTP 接続、Codex RPC 型を追加していない。時点ごとの receipt、callback、停止通知、quota の単位は各 transport に残した。`PlanShellExecution` の共通のシェル所有権と、既存の Plan 限定の業務（親 Run・恒常許可・修復）を確認し、今回必要な入口だけを共用した。

**Phase 7** は人間承認、固定資料、claim、終端の保護保存、採否フェンスを利用できる。CLI 固有の終了コードとプロセス終了が外部終端を証明する条件、内部の再発行、Tool・ファイル能力、旧経路の所有者、回復可能な外部参照は CLI ごとに検証する。今回、Phase 7 のアダプターは実装していない。[Phase 6 の引き継ぎ](phase-06-backend-sharing.md)・[R37〜R40 の承認済み判断](review-r37-r40.md)

[R38 の適用結果と Copilot 固有の後着観測](review-r41-r45.md#r41)。
