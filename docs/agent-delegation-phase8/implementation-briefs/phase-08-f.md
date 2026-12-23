# Phase 8-F 実装依頼　隔離実装、独立評価、人間採否、Git

## 8-E からの開始条件

[R98〜R102](../implementation-progress/review-r98-r102.md) の限定経路について独立 GO、main 統合、統合後 CI 成功を確認する。引き継ぐのは実装依頼の候補だけ。元 Review Request、revision、結果 digest、finding ID、系列、基準、引用と位置・hash、実際の manifest・資料 digest、宣言 Git SHA（UNVERIFIED）、照合根拠を照会する。判定不能・未評価・対象外を解消扱いせず、モデル報告、人間による個別確認、再発を区別する。

必要な別評価、受領 receipt、元版の現在性・停止・証拠照合状態を再確認する。保存済み提案は独自の承認と Change Set の固定 baseline まで調べる。欠落・不整合は保留する。レビュー承認、受領、提案保存のいずれも、ファイル変更、適用、新規送信、検証コマンド、Git 操作、push、PR 作成、main 統合の権限を生まない。各目的で隔離、権限、検証、発行を改めて判断する。本項は引き継ぎ条件のみ。

れいの Phase 8-F だけを実装し、独立してレビューできる状態で提出してください。[対象設計](../isolated-implementation-workflow-design.md)、[依存関係](../implementation-roadmap.md)、[現行実装とテスト](../current-implementation-inventory.md)、[共通保存順序](../persistence-and-recovery.md)、[操作表](../cli-and-tool-contract.md)、[能力](../backend-capability-matrix.md)、[確定判断](../confirmed-decisions.md)と[独立レビュー対応](../review-r56-r62.md)を参照してください。

## 開始条件

[親 Host 契約](../parent-host-contract.md)を適用する。着手前に Host の選択・正規起票・現在性・Capability の検証元を特定する。受け入れでは未選択・失効・未証明時の発行と採用を拒否し、隔離実装と独立評価者、受領、Git 操作の権限を分離し、P8-U1=C に従う。個別の ParentBoot や別台帳は作らない。

A と Local の対象経路が承認済みであること。E はレビュー起点だけに必要。P8-U1=C は確定済みです。独立性や要求された多様性を証明できない場合は、当該成果の受領・Git を閉じます。設計案の承認状況を確認し、未承認の選択肢を既定で有効にしないでください。[U1〜U4](../../agent-delegation-phase1/confirmed-decisions.md) と R1〜R55 を維持してください。

`git fetch origin --prune` 後、最新 main と承認済み成果の SHA・ツリー・追加差分を照合し、専用ブランチ `codex/agent-delegation-phase8-f` と専用 Worktree を作成してください。他の作業ツリー・未コミット変更・ローカル main に干渉しないでください。

## 実装順と提出範囲

1. [ImplementationRequestService](https://github.com/mikoto2000/rei/blob/d9253a2de31bfcae5ebd0184197bdf313210167a/src/main/java/dev/mikoto2000/rei/externalagent/ImplementationRequestService.java) と [ImplementationRequestRepository](../../../src/main/java/dev/mikoto2000/rei/externalagent/ImplementationRequestRepository.java) に /implementation request・plan・status・approve-run を接続。仕様、base、許可 manifest、recipe、actor と実効権限を固定し、旧自動許可を使わないでください。
2. [IsolatedImplementationService](https://github.com/mikoto2000/rei/blob/d9253a2de31bfcae5ebd0184197bdf313210167a/src/main/java/dev/mikoto2000/rei/externalagent/IsolatedImplementationService.java) のテスト後 commit を旧経路に残し、新入口は専用 Worktree の作成、run、cancel、diff、test へ段階分割。Local 提案を [ImplementationProposal](../../../src/main/java/dev/mikoto2000/rei/externalagent/ImplementationProposal.java) とホスト検査で適用。外部へ直接編集・テスト・Git 権限を与えません。
3. evaluate、accept、reject を個別決定にし、C の artifact に固定差分・テスト・独立性証拠を関連付けます。受領後の変更で Git 権限を失効させてください。
4. commit / merge は別の人間確認、専用 ref、永続 claim と独立証跡、期待 OID と保護条件の CAS で各一回。reconcile は ref と意図から結果だけ補記。既存 .merge-claim を解除しないでください。

既存 writer の transaction と claim を用い、別 DB は同一 receipt で照合してください。S の変更には着手時点の次の migration と verify・backup 復元試験を使用してください。Project / Session / principal、現在権限との積、期限と owner epoch、承認、親・原資の予約を発行直前に照合し、停止後の採用、UNKNOWN の再発行、未報告量のゼロ化、暗黙の経路変更を禁止します。

## P8-U1=C・R61・R62 の合格条件

- [選定規則](../isolated-implementation-workflow-design.md#r61-選定と実効モデルの再照合)を実装。別主体・Run・コンテキスト・評価 Role・最小読取権限、固定基準と artifact は常に必須。v1 Policy に allowed / preferred（既定）/ required を追加し、管理下限、SAME / DISTINCT / UNKNOWN と認可を別に検査。ホストだけが登録候補を決定的に選び、理由と実装・評価モデルの証拠を計画・承認に束縛します。
- 発行直前、評価完了、人間受領と各 Git 決定時に版・実測・権限を再検査。失効、fallback、必要な証明不足で停止し、降格・再抽選・古い評価の流用を禁止。評価結果を保持し、受領・commit・merge は別の人間判断とします。
- 要求と隔離、提案と検証、独立評価と受領、Git と障害照合の順に分割可能。[追加試験](../test-strategy.md#レビュー追加試験) R61a〜d・R62a〜c と[新旧比較](../isolated-implementation-workflow-design.md#r62-既存契約との比較)を提出。限定実装、実配備、機能同等性、Phase 9 撤去の四判定を分離し、旧 Session・認証課金・Worktree・成果・claim の非回帰を確認。撤去や処分は行わないでください。

## テストと完了条件

[試験表](../test-strategy.md) の F1〜F3 と A2。隔離した一時 repo で汚れ・テスト失敗、偽の独立評価、二重承認、ref 競合、Git 成功後の DB 保存失敗まで通してください。既存動作を Characterization で固定した後、t_wada 流 Red → Green → Refactor で挙動単位に細粒度コミットしてください。Clock / Latch / Barrier、独立 Connection と制御可能な Fixture を使い、実装した Application / CLI と保存先を通して確認してください。実時間の偶然に依存しないでください。

- **中断・切り戻し**　OS 隔離・評価独立性・人の決定・ref 排他のいずれかが欠けた段階で停止。未マージ成果を保持すること。対象の新規受付を閉じ、元 owner の照会・停止・照合と証拠を維持。データの巻戻しや旧経路への再送を行わないでください。
- **対象外**　利用者の実 repo での試験、全 Backend の書込み能力、push、Copilot 固有実装。実アカウント、外部課金、本番 DB、旧経路の撤去を含めません。
- **提出**　最終検証前と提出前に fetch し、追加変更の影響を反映・再検証してください。試験表の全体品質ゲート（Windows 全体、軽量 CLI、ArchUnit、Spotless、Checkstyle、SpotBugs、package / verify、SQLite、Native 静的検査と可能な WSL2 関連試験）と上記受け入れ条件が揃って合格です。実環境有効化は別判定です。
- 利用手順、変更ファイル・DB と復元手順、基準・最終コード・HEAD、コミット一覧、再現手順と件数、未達と制限、自己レビュー、業務状態・保護 Git の証跡と Phase 9 向け切替保留表を提出してください。別途指示がない限り push・PR・merge を行わず、この単位で停止し次の実装へ進まないでください。

## 固定資料レビューからの引き継ぎ

[8-E の実装境界と旧経路の比較表](../implementation-progress/phase-08-e.md) を確認する。レビュー受領・Change Set の参照から実装、書込み、ビルド、Git 権限を引き継がない。

## 限定実装後の参照先

[操作と保証範囲](../implementation-progress/phase-08-f.md)と[検証対象・比較・残課題](../implementation-progress/phase-08-f-verification.md)を参照。8-E 統合を確認済み。独立レビューと統合判断は別に行う。

## 8-F 独立レビューの反映

[独立レビュー後の受け入れ条件と手順](../implementation-progress/review-r103-r107.md) を適用する。R106 は案B。本人による明示的な再依頼と別登録の合成 repository を必要とし、旧成果の自動処分は許可しない。
