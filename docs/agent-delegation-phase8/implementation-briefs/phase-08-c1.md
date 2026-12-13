# Phase 8-C1 実装依頼　Goal の予算と再評価

[R74 の受け入れ表](../implementation-progress/review-r73-r77.md#r74) を併用する。再評価で元成果を検証し、別 Run は照合に限る。先行 UNKNOWN、物理予算、停止後の業務受領、同一応答の再提示を [R73〜R76 の検証](../implementation-progress/review-r73-r77-verification.md) で固定する。

実装結果は [正規起票、単一開始と復旧手順](../implementation-progress/phase-08-c1.md) と[検証記録](../implementation-progress/phase-08-c1-verification.md)を参照。以下は着手時の依頼。

Goal の再評価でも [原資別の実行上限](../implementation-progress/review-r68-r72.md#r71) と [Caller の責務](../implementation-progress/review-r68-r72.md#r72) を維持してください。権限縮小、旧受付の再提示、同じ原資の競合を試験してください。

れいの Phase 8-C1 だけを実装し、独立してレビューできる状態で提出してください。[対象設計](../goal-dag-scheduler-dot-integration.md)、[依存関係](../implementation-roadmap.md)、[現行実装とテスト](../current-implementation-inventory.md)、[共通保存順序](../persistence-and-recovery.md)、[操作表](../cli-and-tool-contract.md)、[能力](../backend-capability-matrix.md)、[確定判断](../confirmed-decisions.md)と[独立レビュー対応](../review-r56-r62.md)を参照してください。

## 開始条件

[親 Host 契約](../parent-host-contract.md)を適用する。着手前に Host の選択・正規起票・現在性・Capability の検証元を特定する。受け入れでは未選択・失効・未証明時の発行と採用を拒否し、Goal の正規起票、開始世代、親予算を束縛し、停止後の旧 worker を拒否する。個別の ParentBoot や別台帳は作らない。

A が承認済みであること。Local は先行可。外部自動化は B と当該 Caller 専用の人間承認済み Grant が必須。B 未統合なら外部は閉じて部分判定とすること。既存 Goal の通常予約と単一操作の Goal receipt を両方確認すること。設計案の承認状況を確認し、未承認の選択肢を既定で有効にしないでください。[U1〜U4](../../agent-delegation-phase1/confirmed-decisions.md) と R1〜R55 を維持してください。

`git fetch origin --prune` 後、最新 main と承認済み成果の SHA・ツリー・追加差分を照合し、専用ブランチ `codex/agent-delegation-phase8-c1` と専用 Worktree を作成してください。他の作業ツリー・未コミット変更・ローカル main に干渉しないでください。

## 実装順と提出範囲

1. [GoalLoopService](../../../src/main/java/dev/mikoto2000/rei/goal/GoalLoopService.java).run と [GoalChatGateway](../../../src/main/java/dev/mikoto2000/rei/goal/GoalChatGateway.java).dispatch の前後で、C の goal・開始世代・claim・attempt・stage・親 Run を保存。pause、wait、取消と再起動を区別します。
2. [GoalDelegationReservations](../../../src/main/java/dev/mikoto2000/rei/goal/GoalDelegationReservations.java).prepare / commit を ordinal ごとに適用。既存 reserveLlm と同じ原資なら二重減算を防ぎ、Strict token 非対応、16 slot 超過、claim 失効を発行前に拒否します。
3. 採用結果の一回反映と observe を分離。既存の達成検証を通し、/goal progress に子の保留と残枠を投影。reconcile 後も先行副作用を確認し、releaseClosed の証明なしに移管済み枠を戻さないでください。

既存 writer の transaction と claim を用い、別 DB は同一 receipt で照合してください。S の変更には着手時点の次の migration と verify・backup 復元試験を使用してください。Project / Session / principal、現在権限との積、期限と owner epoch、承認、親・原資の予約を発行直前に照合し、停止後の採用、UNKNOWN の再発行、未報告量のゼロ化、暗黙の経路変更を禁止します。

## R56・R57 の適用

C の Goal 開始世代と step・目的 ordinal を予約前に確定し、再評価後も同じ slot を照合。pause の凍結と取消の確定を区別し、後者では S の停止後に Goal 判定へ遅延結果を加えないこと。[共通の保存・停止規則](../goal-dag-scheduler-dot-integration.md#r56r57-の適用範囲)と[追加試験](../test-strategy.md#レビュー追加試験)の CX を当該 Caller で適用し、元 DB と S の片側障害、応答消失、失効済み worker でも許可と実発行の件数が増えないことを示してください。

## テストと完了条件

[試験表](../test-strategy.md) の C1・A2・B2。通常呼出と子の競合、再評価中の先行 UNKNOWN、取消後の使用量を検証してください。既存動作を Characterization で固定した後、t_wada 流 Red → Green → Refactor で挙動単位に細粒度コミットしてください。Clock / Latch / Barrier、独立 Connection と制御可能な Fixture を使い、実装した Application / CLI と保存先を通して確認してください。実時間の偶然に依存しないでください。

- **中断・切り戻し**　同一原資を識別できない場合は外部を拒否。達成判定や再開での枠復活があれば中断。対象の新規受付を閉じ、元 owner の照会・停止・照合と証拠を維持。データの巻戻しや旧経路への再送を行わないでください。
- **対象外**　自動再試行の拡張、他 Caller の統合。実アカウント、外部課金、本番 DB、旧経路の撤去を含めません。
- **提出**　最終検証前と提出前に fetch し、追加変更の影響を反映・再検証してください。試験表の全体品質ゲート（Windows 全体、軽量 CLI、ArchUnit、Spotless、Checkstyle、SpotBugs、package / verify、SQLite、Native 静的検査と可能な WSL2 関連試験）と上記受け入れ条件が揃って合格です。実環境有効化は別判定です。
- 利用手順、変更ファイル・DB と復元手順、基準・最終コード・HEAD、コミット一覧、再現手順と件数、未達と制限、自己レビュー、DAG 配下で使う Goal 予約証跡を提出してください。別途指示がない限り push・PR・merge を行わず、この単位で停止し次の実装へ進まないでください。
