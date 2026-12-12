# Phase 7-A　4 Backend の共通契約

| 経路 | 発行単位と相関 | 終端・会計 |
| --- | --- | --- |
| Plan HTTP | 固定リクエストを claim して HTTP 送信 | SSE の終端、HTTP 単位の発行と報告トークン |
| App Server | 一つの claim からプロセス、thread/start、turn/start を個別記録 | RPC の thread/turn と累積値。interrupt 受理と終端は別 |
| Copilot SDK | SDK Client / Session と送信 intent、API call ID | idle・後着 callback と call 小計。完全配送や課金確定は未証明 |
| Codex CLI | 専有プロセスの launch intent、固定 stdin、JSONL thread ID。外部 turn ID の報告なし | turn.completed の累積小計と両パイプ EOF、exit code を照合。停止・異常時は既受領証拠だけを追記 |

`DelegationAdministration` と `FixedSnapshotBackend` が型・Role・手動所有者を決定する。`PlanShellExecution`・`PlanDisclosure`・`PlanShellActivations`・`PlanRouteWitness`・`FixedSnapshotOperation` が公開計画、予算予約、claim、発行所有権、採否の最終フェンスを提供する。`SnapshotObservation` と `ProtectedPlanOutcomes` は Provider 固有型を必要としない。4 経路とも元の操作を保持する。増えた永続化は CLI のプロセス証拠のみ。[7-A の契約と運用](phase-07-a-codex-cli.md)

`ExternalAgentProcessRunner.OwnedTree` は旧 Executor の祖先確認と子孫の回収処理を再利用する。Windows で PID が再利用された場合に備え、起動時刻と生存を親子リンクごとに確認してから回収対象にする。列挙件数だけでは所有者を確定できない。新たな一般 Run、承認、Budget、監視デーモンは追加していない。旧経路の Worktree・認証探索を引き継がない。stdout の framing、stdin の発行、使用量と終端は CLI 固有の変換に留めた。

## 後続への引き継ぎ

- **7-B** は管理された配備の同一性、既存承認・固定 Snapshot・claim、ProcessHandle、有限 drain、採否、保護保存を候補にする。Claude Code 自身の配布機構、auth、Session owner、出力形式・累積値、Tool 制御、停止後の配送を個別に特性化する。Codex の flags や thread ID を流用しない。
- **8** は複数 Grant・上位 Workflow の承認主体を明示する。試行単位の拘束、共通原資の不明曝露と運用権限を保全する。
- **9** は既存の CLI ログインが消費する原資と既発行操作を照合する。旧経路からの移行は未実施。未確定の発行を残したまま同じ原資の別枠を作らない。
- **11** は Native 実バイナリ・ARM64 と OS ごとの実効隔離を検証する。各 Runtime の有効化判定は個別に維持する。

7-B は stdin のバックプレッシャー・失効、捕捉済み子孫と実効隔離、各 CLI 固有の実行／課金証拠を試験した上で共通化を判断する。 [R46〜R50 の引き継ぎ](review-r46-r50.md#r50)
