# R35 と後続 Backend への引き継ぎ

| 実際の利用箇所 | Plan HTTP と Codex App Server の共通契約 |
| --- | --- |
| `PlanShellExecution`、`PlanDisclosure`、`ProtectedDelegationSnapshots` | Shell の所有者、v1 の解決結果、固定された資料、正規承認、承認消費・予約を同じ入口で扱う。承認画面には選択した Backend の公開範囲と会計単位を表示する。 |
| `FixedSnapshotBackend` | 既存の `AgentBackend` SPI の中で、型 ID、実行主体、Role、タスク、Project、Session、親と予約の対応、許可 Tool を検査する。SPI に Codex の型は追加していない。 |
| `FixedSnapshotOperation`、`SqliteDelegationLedger` | 起動前の一回限りの claim、lease の epoch、実際の送信時の承認・現行権限、停止、未知の外部曝露、確認済み終端の保護保存と採否を共用する。 |
| `ProtectedPlanOutcomes`、`PlanAttemptAdministration`、`PlanDelegationNotices` | 証拠、スキーマ、期待条件に基づく成果検証、検証済み参照、所有者別の照会・通知を再利用する。 |

HTTP は送信バイト列、SSE、厳密な発行回数、グループ別レビューと修復、親 Run の恒常許可を持つ。App Server は `AppServerSnapshot` と `ManagedAppServerTurn` で、隔離環境・登録・モデル・実際に公開する内容を固定する。スキーマ 32 が既存操作 ID を主キーとしてプロセス単位のインスタンス、発行段階、thread、turn、最終 item、累積使用量、割り込みの意図を記録する。生の RPC・TokenSet・外部ファイルパスをこの表に保存しない。

発行前に一つの Attempt の一つの operation を予約し、同じ claim を使って `launch`、`thread/start`、`turn/start` を順に発行する。各段階は SQLite の条件付き更新をコミットしてから送る。共通手順はネットワーク応答を待つ間に承認 DB のトランザクションを保持しない。入力・呼び出し権限・lease は再検査する。再送、別 backend へのフォールバック、別インスタンスからの応答の再利用は許可していない。

固定の RPC 番号は接続内に限って有効であり、プロセスに新しい UUID を付ける。発行段階と受領 ID は操作・epoch に従属する。利用する通知に永続カーソルはなく、早着フレームを接続内で件数・バイト数を制限して保持する。thread/turn の証明後に結果を処理する。重複または古い累積使用量は加算しない。停止後もローカルに届いた終端状態を記録できる。期限切れ・停止後の採用は台帳が拒否する。

| 次の段階 | 再利用できるものと、その段階で確認するもの |
| --- | --- |
| Phase 7 | 人間承認、Snapshot、claim、状態不明、保護保存を再利用できる。CLI ごとに実効 filesystem・Tool・終了確認・旧経路の所有権を検証する。 |
| Phase 10-A | 独立 descriptor と管理者側の環境参照を使える。Java SDK・配布物・ネイティブ依存・ランタイム起動は対象環境ごとに確認する。 |
| Phase 10-B | 登録世代、明示モデル、供給元主体と課金経路の照合を再利用できる。カタログの見え方と実際の利用権は GitHub 主体・組織側で検証する。 |
| Phase 10-C | `FixedSnapshotBackend` と操作 claim を候補にする。SDK が実際に発行する操作、内部の再試行、Tool 戻り値、停止・状態取得・使用量の意味を先に特性化する。 |

R33 の既存環境移行は Phase 9、R34 の複数 Grant は Phase 8 の予定を維持する。R36 の横断レビュー改善と後続 Backend の依存追加は今回の差分に含まれない。

## 次の Backend での共通化

現在の Plan 型と新 Backend の実利用箇所を、Phase 7 と 10-C の早い方で比較する。 [判断と検証条件](review-r37-r40.md#r38)。
