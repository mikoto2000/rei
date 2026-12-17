# Phase 8-C4 実装依頼　Dot の依頼・固定メンバー・結果受領

着手時は [R83〜R87 の引き継ぎ](../implementation-progress/review-r83-r87.md#後続への引き継ぎ) に従い、Dot の元受付・実行世代・旧 writer、無副作用の証明、同一所有者による確定後の権限公開、現在性と費用を個別に確認する。

[C3 の引き継ぎ](../implementation-progress/phase-08-c3.md#後続への引き継ぎ)に従い、元世代と受理の再配送、現在の権限、停止、部分確定と履歴照合を Dot の正規 writer で検証する。既存の再開予約は独立に維持する。

Dot の固定 Job 更新でも [原資別の実行上限](../implementation-progress/review-r68-r72.md#r71) と [Caller の責務](../implementation-progress/review-r68-r72.md#r72) を維持してください。権限縮小、旧受付の再提示、同じ原資の競合を試験してください。

れいの Phase 8-C4 だけを実装し、独立してレビューできる状態で提出してください。[対象設計](../goal-dag-scheduler-dot-integration.md)、[依存関係](../implementation-roadmap.md)、[現行実装とテスト](../current-implementation-inventory.md)、[共通保存順序](../persistence-and-recovery.md)、[操作表](../cli-and-tool-contract.md)、[能力](../backend-capability-matrix.md)、[確定判断](../confirmed-decisions.md)と[独立レビュー対応](../review-r56-r62.md)を参照してください。

## 開始条件

[親 Host 契約](../parent-host-contract.md)を適用する。着手前に Host の選択・正規起票・現在性・Capability の検証元を特定する。受け入れでは未選択・失効・未証明時の発行と採用を拒否し、Dot / Job の正規依頼者と固定 member を確認し、重複配送と親停止を照合する。個別の ParentBoot や別台帳は作らない。

A が承認済みであること。Local は先行可。外部自動化は B と当該 Caller 専用の人間承認済み Grant が必須。B 未統合なら外部は閉じて部分判定とすること。既存 timer を使い、新しい予定委譲を組み合わせる場合だけ C3 が必要。設計案の承認状況を確認し、未承認の選択肢を既定で有効にしないでください。[U1〜U4](../../agent-delegation-phase1/confirmed-decisions.md) と R1〜R55 を維持してください。

`git fetch origin --prune` 後、最新 main と承認済み成果の SHA・ツリー・追加差分を照合し、専用ブランチ `codex/agent-delegation-phase8-c4` と専用 Worktree を作成してください。他の作業ツリー・未コミット変更・ローカル main に干渉しないでください。

## 実装順と提出範囲

1. [DotDelegationService](../../../src/main/java/dev/mikoto2000/rei/dot/DotDelegationService.java).requestParent / createHuman、[DotRequestRepository](../../../src/main/java/dev/mikoto2000/rei/dot/DotRequestRepository.java).create / claim と MCP を特性化。S に依頼世代、配送方式、起票 principal、固定 member と Role、予算を関連付けます。
2. 同一 request の外部 polling とホスト委譲を排他にします。登録した主体でのみ実行。再配送の fingerprint 不一致、期限切れと権限失効を拒否し、親からの承認を受け付けません。
3. submit の receipt、review、[DotResumeService](../../../src/main/java/dev/mikoto2000/rei/dot/DotResumeService.java) と /dot status / result に保存・採用・通知版・再開状態を別々に投影。取消後の後着証拠と未確定枠を元 owner に残します。

既存 writer の transaction と claim を用い、別 DB は同一 receipt で照合してください。S の変更には着手時点の次の migration と verify・backup 復元試験を使用してください。Project / Session / principal、現在権限との積、期限と owner epoch、承認、親・原資の予約を発行直前に照合し、停止後の採用、UNKNOWN の再発行、未報告量のゼロ化、暗黙の経路変更を禁止します。

## R56・R57 の適用

S の request と固定 member・順序を claim 前に保存し、既存 submission の重複排除と併用。停止と submit・人の検証・再開 intent を競合させ、閉鎖後は監査だけを受け付けること。[共通の保存・停止規則](../goal-dag-scheduler-dot-integration.md#r56r57-の適用範囲)と[追加試験](../test-strategy.md#レビュー追加試験)の CX を当該 Caller で適用し、元 DB と S の片側障害、応答消失、失効済み worker でも許可と実発行の件数が増えないことを示してください。

## テストと完了条件

[試験表](../test-strategy.md) の C4・A3・B3。submission 再利用、別 member、期限後の受領、同一再開 intent と Goal 付き親の旧拒否を検証してください。既存動作を Characterization で固定した後、t_wada 流 Red → Green → Refactor で挙動単位に細粒度コミットしてください。Clock / Latch / Barrier、独立 Connection と制御可能な Fixture を使い、実装した Application / CLI と保存先を通して確認してください。実時間の偶然に依存しないでください。

- **中断・切り戻し**　代理承認、権限のない公開、同一依頼の二方式同時発行で中断。対象の新規受付を閉じ、元 owner の照会・停止・照合と証拠を維持。データの巻戻しや旧経路への再送を行わないでください。
- **対象外**　動的チーム、既存 MCP 権限拡大、Goal 付き親の拒否解除。実アカウント、外部課金、本番 DB、旧経路の撤去を含めません。
- **提出**　最終検証前と提出前に fetch し、追加変更の影響を反映・再検証してください。試験表の全体品質ゲート（Windows 全体、軽量 CLI、ArchUnit、Spotless、Checkstyle、SpotBugs、package / verify、SQLite、Native 静的検査と可能な WSL2 関連試験）と上記受け入れ条件が揃って合格です。実環境有効化は別判定です。
- 利用手順、変更ファイル・DB と復元手順、基準・最終コード・HEAD、コミット一覧、再現手順と件数、未達と制限、自己レビュー、旧 polling と新規受付の排他表を提出してください。別途指示がない限り push・PR・merge を行わず、この単位で停止し次の実装へ進まないでください。

## 独立レビュー後の契約

[R88〜R92](../implementation-progress/review-r88-r92.md) を適用する。固定 1 member・一提出を維持し、部分検証から人間が再判定できる。一回限りの採用、通知と再開の受付、実際の入場を別々に評価する。
