# Phase 8-C2 実装依頼　DAG の依存解放と並列予算

単独 DAG に対する[レビュー後の契約](../implementation-progress/review-r78-r82.md)と[受け入れ試験](../implementation-progress/review-r78-r82-verification.md)を適用する。Goal 配下は R77 に従い閉じておく。

8-C2 の適用範囲は[単独 DAG の限定 Host](../implementation-progress/phase-08-c2.md)。C2・A1・B2・CX、R77 の試験と適用外の組合せは[統合と検証](../implementation-progress/phase-08-c2-verification.md)を参照。

DAG の兄弟 slotでも [原資別の実行上限](../implementation-progress/review-r68-r72.md#r71) と [Caller の責務](../implementation-progress/review-r68-r72.md#r72) を維持してください。権限縮小、旧受付の再提示、同じ原資の競合を試験してください。

れいの Phase 8-C2 だけを実装し、独立してレビューできる状態で提出してください。[対象設計](../goal-dag-scheduler-dot-integration.md)、[依存関係](../implementation-roadmap.md)、[現行実装とテスト](../current-implementation-inventory.md)、[共通保存順序](../persistence-and-recovery.md)、[操作表](../cli-and-tool-contract.md)、[能力](../backend-capability-matrix.md)、[確定判断](../confirmed-decisions.md)と[独立レビュー対応](../review-r56-r62.md)を参照してください。

## 開始条件

Goal 配下を扱う場合、C1 と R73〜R77 の統合を確認し、[R77 の境界](../implementation-progress/review-r73-r77.md#r77) に従って Goal 予算 receipt と元 root を継承できることを先に確認してください。単独 DAG の依存関係は維持します。

[親 Host 契約](../parent-host-contract.md)を適用する。着手前に Host の選択・正規起票・現在性・Capability の検証元を特定する。受け入れでは未選択・失効・未証明時の発行と採用を拒否し、元 graph・node の安定受付と並列の所有権を照合し、競合で二重消費しないことを示す。個別の ParentBoot や別台帳は作らない。

A が承認済みであること。Local は先行可。外部自動化は B と当該 Caller 専用の人間承認済み Grant が必須。B 未統合なら外部は閉じて部分判定とすること。Goal 配下を選ぶ場合だけ C1 が必要。設計案の承認状況を確認し、未承認の選択肢を既定で有効にしないでください。[U1〜U4](../../agent-delegation-phase1/confirmed-decisions.md) と R1〜R55 を維持してください。

`git fetch origin --prune` 後、最新 main と承認済み成果の SHA・ツリー・追加差分を照合し、専用ブランチ `codex/agent-delegation-phase8-c2` と専用 Worktree を作成してください。他の作業ツリー・未コミット変更・ローカル main に干渉しないでください。

## 実装順と提出範囲

1. [SubAgentDagService](../../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentDagService.java).submit の graph と全 child の M 内一括保存を維持。SavedPlan に元世代、node、必須成果、owner と上位 receipt を結びます。再開時の新 UUID を元世代にしません。
2. [ParallelSubAgentDelegator](../../../src/main/java/dev/mikoto2000/rei/subagent/ParallelSubAgentDelegator.java) の wave 前に各 admission を決め、graph・親・並列と発火枠を確保。実行順と結果到着順を分け、採用済みの必須依存を hash と revision で照合します。
3. getSubAgentGraph に保留理由、独立枝の結果、共通残枠を表示。人の正確な resume 指示を維持。M だけ反映遅れなら採用版だけ再投影し、親停止で以後の wave を閉じます。

既存 writer の transaction と claim を用い、別 DB は同一 receipt で照合してください。S の変更には着手時点の次の migration と verify・backup 復元試験を使用してください。Project / Session / principal、現在権限との積、期限と owner epoch、承認、親・原資の予約を発行直前に照合し、停止後の採用、UNKNOWN の再発行、未報告量のゼロ化、暗黙の経路変更を禁止します。

## R56・R57 の適用

M の元 graph と node・plan 版を一括保存してから wave を発行。親停止と次 wave、resume UUID 変更と M 投影消失を競合させ、停止後は独立枝も開始せず、同じ node の受付と親枠を複製しないこと。[共通の保存・停止規則](../goal-dag-scheduler-dot-integration.md#r56r57-の適用範囲)と[追加試験](../test-strategy.md#レビュー追加試験)の CX を当該 Caller で適用し、元 DB と S の片側障害、応答消失、失効済み worker でも許可と実発行の件数が増えないことを示してください。

## テストと完了条件

[R77 の受け入れ条件](../implementation-progress/review-r73-r77.md#c2-の受け入れ条件) を追加します。graph revision と node 起票、callerPath・hostSlot・ordinal の再配送、異なる worker の並列予約と最終一枠、枝と全体の停止、部分成功・UNKNOWN と依存解放を検証してください。Goal 配下では元 root・Goal の物理枠、node と Goal それぞれの受領と停止版を直接照合してください。逐次処理の ScopedValue だけで並列所有権が成立すると仮定しないでください。

[試験表](../test-strategy.md) の C2・A1・B2。並列二枝、部分継続可否の両方、wave 間の障害、二重 resume、graph owner 入替を検証してください。既存動作を Characterization で固定した後、t_wada 流 Red → Green → Refactor で挙動単位に細粒度コミットしてください。Clock / Latch / Barrier、独立 Connection と制御可能な Fixture を使い、実装した Application / CLI と保存先を通して確認してください。実時間の偶然に依存しないでください。

- **中断・切り戻し**　必須 UNKNOWN の解放、完了 node の再発行、部分的な graph 保存で中断。対象の新規受付を閉じ、元 owner の照会・停止・照合と証拠を維持。データの巻戻しや旧経路への再送を行わないでください。
- **対象外**　新しい DAG engine、動的チーム。実アカウント、外部課金、本番 DB、旧経路の撤去を含めません。
- **提出**　最終検証前と提出前に fetch し、追加変更の影響を反映・再検証してください。試験表の全体品質ゲート（Windows 全体、軽量 CLI、ArchUnit、Spotless、Checkstyle、SpotBugs、package / verify、SQLite、Native 静的検査と可能な WSL2 関連試験）と上記受け入れ条件が揃って合格です。実環境有効化は別判定です。
- 利用手順、変更ファイル・DB と復元手順、基準・最終コード・HEAD、コミット一覧、再現手順と件数、未達と制限、自己レビュー、依存・共通枠の照合例を提出してください。別途指示がない限り push・PR・merge を行わず、この単位で停止し次の実装へ進まないでください。
