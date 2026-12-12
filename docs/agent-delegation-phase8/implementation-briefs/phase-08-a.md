# Phase 8-A 実装依頼　親 Run と一意な委譲受付

れいの Phase 8-A だけを実装し、独立してレビューできる状態で提出してください。[対象設計](../upper-execution-and-activation.md)、[依存関係](../implementation-roadmap.md)、[現行実装とテスト](../current-implementation-inventory.md)、[共通保存順序](../persistence-and-recovery.md)、[操作表](../cli-and-tool-contract.md)、[能力](../backend-capability-matrix.md)、[判断保留](../user-decision-points.md)を参照してください。

## 開始条件

Phase 8-0 の A 対象設計が承認済みで、限定親 HTTP と v1 Local の両経路が維持されていること。P8-U1 は影響しません。設計案の承認状況を確認し、未承認の選択肢を既定で有効にしないでください。[U1〜U4](../../agent-delegation-phase1/confirmed-decisions.md) と R1〜R55 を維持してください。

`git fetch origin --prune` 後、最新 main と承認済み成果の SHA・ツリー・追加差分を照合し、専用ブランチ `codex/agent-delegation-phase8-a` と専用 Worktree を作成してください。他の作業ツリー・未コミット変更・ローカル main に干渉しないでください。

## 実装順と提出範囲

1. [SubAgentTools](../../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentTools.java).delegateTask → [PlanShellExecution](../../../src/main/java/dev/mikoto2000/rei/delegationplan/PlanShellExecution.java).dispatch と [SubAgentRunner](../../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentRunner.java).requireStandingParent を特性化。計画・単発承認・旧入口・MCP 拒否を分け、最初の製品経路を既存単一 Grant の Plan HTTP としてください。
2. 上位受付の BoundCaller / Receipt を実装。永続親 step と slot、取消版、実際の起票種別をホストが確定してから S の activations / admissions へ関連付けます。同じ要求は同じ子、同じキーの入力変更は競合です。
3. [PlanShellActivations](../../../src/main/java/dev/mikoto2000/rei/storage/PlanShellActivations.java) の run 一意性を残して子 Run ごとの予約に変更。prepareGranted の検査用 run と debit 用 root Activation を分けます。旧 Shell の承認、boot、sharedLlmReservation、reserved=2 の障害を弱めないでください。
4. [DelegationService](../../../src/main/java/dev/mikoto2000/rei/subagent/delegation/DelegationService.java).startGuarded を通る v1 Local の明示親入口を追加し、既存の親上限、Role 検証、接続固定を使います。結果版の投影・停止 CAS と activation show を両経路で確認してください。

既存 writer の transaction と claim を用い、別 DB は同一 receipt で照合してください。S の変更には着手時点の次の migration と verify・backup 復元試験を使用してください。Project / Session / principal、現在権限との積、期限と owner epoch、承認、親・原資の予約を発行直前に照合し、停止後の採用、UNKNOWN の再発行、未報告量のゼロ化、暗黙の経路変更を禁止します。

## テストと完了条件

[試験表](../test-strategy.md) の A1〜A3 に加え、同じ親で二受付、起動ハンドル前の取消、親終了後の遅延 usage、旧 /resume の非回帰を必須とします。既存動作を Characterization で固定した後、t_wada 流 Red → Green → Refactor で挙動単位に細粒度コミットしてください。Clock / Latch / Barrier、独立 Connection と制御可能な Fixture を使い、実装した Application / CLI と保存先を通して確認してください。実時間の偶然に依存しないでください。

- **中断・切り戻し**　親の起票記録や予算が復元不能、同じ受付が再発行、停止後に採用される場合は中断。対象の新規受付を閉じ、元 owner の照会・停止・照合と証拠を維持。データの巻戻しや旧経路への再送を行わないでください。
- **対象外**　複数 Grant、上位自律 Caller の有効化、旧親の強制移行。実アカウント、外部課金、本番 DB、旧経路の撤去を含めません。
- **提出**　最終検証前と提出前に fetch し、追加変更の影響を反映・再検証してください。試験表の全体品質ゲート（Windows 全体、軽量 CLI、ArchUnit、Spotless、Checkstyle、SpotBugs、package / verify、SQLite、Native 静的検査と可能な WSL2 関連試験）と上記受け入れ条件が揃って合格です。実環境有効化は別判定です。
- 利用手順、変更ファイル・DB と復元手順、基準・最終コード・HEAD、コミット一覧、再現手順と件数、未達と制限、自己レビュー、B へ渡す root Activation と予約の例を提出してください。別途指示がない限り push・PR・merge を行わず、この単位で停止し次の実装へ進まないでください。
