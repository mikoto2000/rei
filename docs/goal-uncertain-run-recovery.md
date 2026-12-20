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
