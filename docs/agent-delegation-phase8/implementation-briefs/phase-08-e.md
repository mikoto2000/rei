# Phase 8-E 実装依頼　固定資料のレビューと指摘履歴

[R98〜R102 の実装条件](../implementation-progress/review-r98-r102.md) と [再検証](../implementation-progress/review-r98-r102-verification.md) を受け入れ条件に含める。案Bで固定した資料を正本とし、個別解消確認と受領の独立性を維持する。

[8-D の引き継ぎ](../implementation-progress/phase-08-d.md#後続への引き継ぎ) を確認する。固定資料の承認を追加開示に拡張しない。

れいの Phase 8-E だけを実装し、独立してレビューできる状態で提出してください。[対象設計](../review-workflow-design.md)、[依存関係](../implementation-roadmap.md)、[現行実装とテスト](../current-implementation-inventory.md)、[共通保存順序](../persistence-and-recovery.md)、[操作表](../cli-and-tool-contract.md)、[能力](../backend-capability-matrix.md)、[確定判断](../confirmed-decisions.md)と[独立レビュー対応](../review-r56-r62.md)を参照してください。

## 開始条件

統合済みの 8-D を保全し、[R93〜R96 の復元・証跡照合・現在性](../implementation-progress/review-r93-r97.md) を既存の ParentBoot、ParentActivation、操作台帳で引き継ぐ。静的な固定一件のレビューは、既存の承認済み本文だけで開始できる。実 Runtime の追加開示能力を前提にしない。未証明の動的取得・自動追加開示を有効にしない。R97 の実機検証と長期計測は 8-E の完了条件に含めない。

レビュー結果の採用、人間の受領、修正提案、修正実装をそれぞれ独立した判断として扱う。どの決定からも後段の権限を推定しない。

[親 Host 契約](../parent-host-contract.md)を適用する。着手前に Host の選択・正規起票・現在性・Capability の検証元を特定する。受け入れでは未選択・失効・未証明時の発行と採用を拒否し、業務 revision に対応する受付と結果投影を確認し、失効済みの版を拒否する。個別の ParentBoot や別台帳は作らない。

A と対象となる手動固定経路の承認があること。静的な一件に B / D は不要。未検証の自動化・動的取得・並列は有効にしないこと。設計案の承認状況を確認し、未承認の選択肢を既定で有効にしないでください。[U1〜U4](../../agent-delegation-phase1/confirmed-decisions.md) と R1〜R55 を維持してください。

`git fetch origin --prune` 後、最新 main と承認済み成果の SHA・ツリー・追加差分を照合し、専用ブランチ `codex/agent-delegation-phase8-e` と専用 Worktree を作成してください。他の作業ツリー・未コミット変更・ローカル main に干渉しないでください。

## 実装順と提出範囲

1. [ExternalReviewRepository](../../../src/main/java/dev/mikoto2000/rei/externalagent/ExternalReviewRepository.java) の旧 ID・継続 claim、[ExternalAgentDelegationService](https://github.com/mikoto2000/rei/blob/d9253a2de31bfcae5ebd0184197bdf313210167a/src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentDelegationService.java) の履歴と提案を特性化。C に request、revision、finding、結果・受領版を追加し、旧履歴の adapter を用意します。
2. 新しい /review request・plan・run・status・accept を同じ Application Service に接続。承認済み固定一件を Plan HTTP 製品経路で検証し、委譲の採用、必要な別評価、人の受領を独立にします。
3. 通常資料・固定 repo・tutorial request について manifest、評価基準、ページ順と静的検査、未実施項目を保存。rerun で旧指摘 ID と新しい根拠を照合します。
4. propose-fix は新しい送信決定と [TextChangeSetService](../../../src/main/java/dev/mikoto2000/rei/core/TextChangeSetService.java) の保存まで。approved review を実装へ転用しません。親 Tool は起票、状態・許可済み結果、提案依頼だけに制限します。

既存 writer の transaction と claim を用い、別 DB は同一 receipt で照合してください。S の変更には着手時点の次の migration と verify・backup 復元試験を使用してください。Project / Session / principal、現在権限との積、期限と owner epoch、承認、親・原資の予約を発行直前に照合し、停止後の採用、UNKNOWN の再発行、未報告量のゼロ化、暗黙の経路変更を禁止します。

## R56・R57 の追加条件

C の業務 revision・目的別 slot を保存し、[業務への適用](../review-workflow-design.md#r56r57-による業務の再配送)に従って S の停止確定、受付、採用、C の投影・人の受領を分けてください。[追加試験](../test-strategy.md#レビュー追加試験) CX を旧版の遅着・応答消失・採用直後の停止で実施。静的レビューは D に依存させず、履歴の照合、固定レビュー、再レビューと提案の順に分割可能です。旧機能ごとの能力差を記録し、旧経路撤去は Phase 9 の別判断とします。

## テストと完了条件

[試験表](../test-strategy.md) の E1・E2 と A3。履歴復元、同時受領と内容差替え、旧 Session、教材順序、購読差、Change Set 保存直後の切断を検証してください。既存動作を Characterization で固定した後、t_wada 流 Red → Green → Refactor で挙動単位に細粒度コミットしてください。Clock / Latch / Barrier、独立 Connection と制御可能な Fixture を使い、実装した Application / CLI と保存先を通して確認してください。実時間の偶然に依存しないでください。

- **中断・切り戻し**　旧 owner を識別できない、レビュー許可で書込み可能、評価前の受領があれば中断。対象の新規受付を閉じ、元 owner の照会・停止・照合と証拠を維持。データの巻戻しや旧経路への再送を行わないでください。
- **対象外**　無制限の repo 探索、Session 移行、修正適用、実装・Git。実アカウント、外部課金、本番 DB、旧経路の撤去を含めません。
- **提出**　最終検証前と提出前に fetch し、追加変更の影響を反映・再検証してください。試験表の全体品質ゲート（Windows 全体、軽量 CLI、ArchUnit、Spotless、Checkstyle、SpotBugs、package / verify、SQLite、Native 静的検査と可能な WSL2 関連試験）と上記受け入れ条件が揃って合格です。実環境有効化は別判定です。
- 利用手順、変更ファイル・DB と復元手順、基準・最終コード・HEAD、コミット一覧、再現手順と件数、未達と制限、自己レビュー、Phase 9 向け parity と F の新規起票に渡す参照を提出してください。別途指示がない限り push・PR・merge を行わず、この単位で停止し次の実装へ進まないでください。
