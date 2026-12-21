# Goal 不確定Runの手動復旧

再起動後に保存状態がRUNNINGのまま残った場合、まず `/goal show <goalId>` と `/goal history <goalId>`、現在の成果物を確認する。`/goal stop-target <goalId>` で現在の実行世代と対象Runを記録する。

```text
/goal reconcile <goalId> --stop-generation <観測した世代> --run-id <観測した対象Runまたはnone> --acknowledge-uncertain-side-effects
```

claim後に試行Runを開始していない場合だけ `--run-id none` を使う。照合は観測した世代と対象Runが両方一致し、現在のプロセスで受付・待機・実行中のRunがない場合に受け付ける。復旧とGoalの新規Run受付・継続受付は同じサービス内で直列化する。

操作はPAUSEDへ移し、旧claimを無効化する。未確定の試行はBLOCKED / uncertain_run_reconciledとして履歴に残す。試行回数とLLM消費予算を減らさず、完了証拠を作らず、自動再実行しない。古い完了callbackや予約は無効になる。

副作用の結果は不明のままである。別プロセスの外部処理の終了まではこの操作で確認できないため、実行元停止と既存成果物の照合は操作者が行う。確認後は `/goal verify` で独立検証するか、必要な場合だけ `/goal run` で明示再開する。再開時のChatにも過去Runの副作用が不明であることを伝える。予算が枯渇しているGoalには追加予算を付与しない。

HTTPの `POST /api/v1/projects/{projectId}/goals/{goalId}/reconcile` には、同じ観測の `expectedGeneration` と `expectedRunId`、`acknowledgeUncertainSideEffects: true` を送る。対象Runがないときの `expectedRunId` は `"none"` とする。デスクトップの照合は確認画面に表示した世代とRunを使用する。

デスクトップでGoalの詳細を開き直すと、保存済みの停止要求とその対象世代を確認できる。受付を確認できなかった要求のIDはデスクトップにも保持される。停止要求の照会と、同じ要求の明示的な再送は別のボタンで行う。

## 停止結果と競合時の確認

停止要求の受付、Goalの永続状態、元Runの観測、外部状態は個別に確認する。HTTPの停止POSTは確定結果を `200`、受付済みの保留または受付未確認を `202`、対象不一致などによる拒否を `409` で返す。保存された結果は `GET /api/v1/projects/{projectId}/goals/{goalId}/stops/{requestId}` で照会する。デスクトップは照会したIDと応答のIDが一致する場合だけ結果を反映する。

競合時は、元の世代と対象Runを照合する。Runがある場合はその終了を確認し、必要な委任閉鎖の証拠がそろった場合に限り、永続化を有限に再試行する。証拠が足りない要求は保留を継続する。停止通知、Runや委任の発行はこの再試行に含まれない。Goalが確定しても外部状態が `UNKNOWN` の場合は、実行元で確認する。

#732 の合成回帰試験は、`GoalStopSqliteTest` で複数のSQLite接続を使った競合・旧世代拒否・証拠欠損を、`GoalHttpTest` で受付と終端後の照会を検証する。デスクトップの `goal_stop_status` と `GoalControls.test.tsx` では別IDの照会結果の拒否と元の要求の復元を検証する。実環境での #716 混在負荷の再測定と実外部停止の確認は今回の取り込みで省略する。実環境有効化は **NOT READY**、旧経路撤去は **HOLD** のままとする。
