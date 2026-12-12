# Phase 8-B 実装依頼　同一口座の複数 Standing Grant

れいの Phase 8-B だけを実装し、独立してレビューできる状態で提出してください。[対象設計](../standing-grant-design-r34.md)、[依存関係](../implementation-roadmap.md)、[現行実装とテスト](../current-implementation-inventory.md)、[共通保存順序](../persistence-and-recovery.md)、[操作表](../cli-and-tool-contract.md)、[能力](../backend-capability-matrix.md)、[判断保留](../user-decision-points.md)を参照してください。

## 開始条件

A の root と子 Run の関連が承認済みで、R34 の七判定と旧 writer 閉鎖を適用できること。設計案の承認状況を確認し、未承認の選択肢を既定で有効にしないでください。[U1〜U4](../../agent-delegation-phase1/confirmed-decisions.md) と R1〜R55 を維持してください。

`git fetch origin --prune` 後、最新 main と承認済み成果の SHA・ツリー・追加差分を照合し、専用ブランチ `codex/agent-delegation-phase8-b` と専用 Worktree を作成してください。他の作業ツリー・未コミット変更・ローカル main に干渉しないでください。

## 実装順と提出範囲

1. [PlanStandingGrants](../../../src/main/java/dev/mikoto2000/rei/delegationplan/PlanStandingGrants.java).prepare / matching と [SqliteDelegationLedger](../../../src/main/java/dev/mikoto2000/rei/storage/SqliteDelegationLedger.java).grantRequest / confirmGrant / revokeGrant を対象に、一系統の旧 DB、改名・復元、失効を先に固定してください。
2. S に authority・version・履歴と使用版の参照を追加。旧 lineage、debit、消費済み decision と全曝露を一対一で照合。復元不能な履歴を示し、安全な単一構成と移行不整合を区別します。
3. grant list / apply / revoke を owner と期待版で制御。人間の新用途承認、改名・再承認での累積保持、候補重複と枯渇時の拒否を実装。自動で別 Grant を探し直さないでください。
4. 共通 claim で既存 scope 集計と全管理者上限、Grant・発火・親枠を同時検査。既存 grant_debits は初回だけ。Plan の手動・別 Backend からの共有枠迂回も拒否。usage / exposure を本人の範囲に制限してください。

既存 writer の transaction と claim を用い、別 DB は同一 receipt で照合してください。S の変更には着手時点の次の migration と verify・backup 復元試験を使用してください。Project / Session / principal、現在権限との積、期限と owner epoch、承認、親・原資の予約を発行直前に照合し、停止後の採用、UNKNOWN の再発行、未報告量のゼロ化、暗黙の経路変更を禁止します。

## テストと完了条件

[試験表](../test-strategy.md) の B1〜B4 と A2。別 Project の最終一枠を競わせ、各勝者の予約・debit・operation・witness・送信数を実測してください。既存動作を Characterization で固定した後、t_wada 流 Red → Green → Refactor で挙動単位に細粒度コミットしてください。Clock / Latch / Barrier、独立 Connection と制御可能な Fixture を使い、実装した Application / CLI と保存先を通して確認してください。実時間の偶然に依存しないでください。

- **中断・切り戻し**　原資や旧 debit の帰属が証明不能なら当該 scope の追加発行を停止。既存の拘束を緩める移行は中断。対象の新規受付を閉じ、元 owner の照会・停止・照合と証拠を維持。データの巻戻しや旧経路への再送を行わないでください。
- **対象外**　R33 の旧口座移行、Copilot / Claude の識別制限解除、共通課金サービス。実アカウント、外部課金、本番 DB、旧経路の撤去を含めません。
- **提出**　最終検証前と提出前に fetch し、追加変更の影響を反映・再検証してください。試験表の全体品質ゲート（Windows 全体、軽量 CLI、ArchUnit、Spotless、Checkstyle、SpotBugs、package / verify、SQLite、Native 静的検査と可能な WSL2 関連試験）と上記受け入れ条件が揃って合格です。実環境有効化は別判定です。
- 利用手順、変更ファイル・DB と復元手順、基準・最終コード・HEAD、コミット一覧、再現手順と件数、未達と制限、自己レビュー、C 向けの適用主体と migration 照合表を提出してください。別途指示がない限り push・PR・merge を行わず、この単位で停止し次の実装へ進まないでください。
