# Phase 8-0　照合と自己レビュー

> この下は b96b07d76 時点の履歴。現行の [確定判断](confirmed-decisions.md)と[R56〜R62 対応](review-r56-r62.md)を参照。

## 基準と方法

開始時に `git fetch origin --prune` を実施。origin/main は `13d55ff9f1a0aa7d2c8407cbe17c10f186f8b542`。PR #691 の第二親は承認済み `13edde71d06a01f7fcef3b3247378cda19d1e7ec`。Phase 7-B の `66b75a584625e2d505b706b65b7ce0d860f7e20a` も祖先。承認先端との git diff は空、tree は `c88ee1887c62664442744a30fc74c79e708f7481`。追加変更も二重適用もない。専用ブランチ `codex/agent-delegation-phase8-design` をこの main から作成した。

[現行調査](current-implementation-inventory.md)の Java 本体、SQL、既存テストの期待値、利用手順を照合。特に grant の旧更新条件、PlanShell の予約状態、Goal の release 条件、DAG の人間による再開、予定発火の集約、Dot の receipt、旧 merge claim を追跡した。App Server の固定版 schema と既存 reader の差は [R37](host-tool-and-disclosure-design-r37.md) に記録した。AGENTS.md は当該ツリーに見当たらず [DEVELOP](../../DEVELOP.md) と既存設計を参照した。今回は文書のみ。履歴にある試験結果は再実行結果として扱わない。

## 確定判断との照合

| 根拠 | 本設計が維持する条件と確認先 |
|---|---|
| [U1〜U4](../agent-delegation-phase1/confirmed-decisions.md) | 自動は既定無効と人の恒常許可、Strict / Observed、U3 の未知を残す人の独立判断、U4 は Phase 9 の独立ゲート。A・B と後続境界 |
| [R1〜R4](../agent-delegation-phase1/review-resolution.md) | 使用量不明と運用緩和を分離、Role 候補の交差、操作再認可、既存 Run の再利用。A・B |
| [R5〜R9](../agent-delegation-phase1/phase1-d/review-r5-r9.md) | 承認済み発行、ハンドル前停止、証拠の重複排除、曝露と追加枠、生成権限を閉じた SPI。A・D と保存 |
| [R10〜R15](../agent-delegation-phase1/phase1-e/review-r10-r15.md) | 登録・許可の分離、lineage、設定異常時の失効、Role 成果契約、独立 Workflow、モデル照会の副作用制限。B・E・F と操作表 |
| [R16〜R18](../agent-delegation-phase1/implementation-progress/review-r16-r18.md) | 旧専用データと共有データ、業務操作の人間決定、Phase 2 の保存境界を維持 |
| [R19〜R24](../agent-delegation-phase1/implementation-progress/review-r19-r24.md) | 登録接続・固定と現在の積・ID owner・直接アクセスと callback・R23・最終 SHA の検証。A・D と試験 |
| [R25〜R32](../agent-delegation-phase1/implementation-progress/phase-05-product.md) | 人間決定、親予約、保護保存、旧新排他、未知・追加枠、固定変換、CLI、製品回帰を再利用。承認と予算の複製なし |
| [R33〜R36](../agent-delegation-phase1/implementation-progress/review-r33-r36.md) | 既存領域は移行まで拒否、R34 七判断、実利用に基づく共通化、資料横断意味検証の限界。B・E |
| [R37〜R40](../agent-delegation-phase1/implementation-progress/review-r37-r40.md) | 要求・実行・追加開示・外部発行を区別、SnapshotObservation、残期限、配備 identity。D・能力表 |
| [R41〜R45](../agent-delegation-phase1/implementation-progress/review-r41-r45.md) | 終端後の証拠、異常終了時の回収、支払主体の保全、Native の判断と UX の時期を維持。A・D・後続境界 |
| [R46〜R50](../agent-delegation-phase1/implementation-progress/review-r46-r50.md) | 実効隔離、固定 stdin 送信時の停止・失効、子孫の所有確認、実効モデルと内部発行の限界を維持。実際に共有されたプロセス処理だけ再利用 |
| [R51〜R55](../agent-delegation-phase1/implementation-progress/review-r51-r55.md) | 出典別小計・追加証拠・相関、購読との差、全 API 登録の共通 scope。B・E・能力表 |

## 反例から修正した点

| 観点 | 反例と理由 | 反映・残る試験 |
|---|---|---|
| 認可 | 親の child run ID だけで発行すると自己申告主体・別 Caller でも通る。grantTarget の同名候補は distinct 表示で隠れる | 元ホストの受付、親とサービスの双方、候補一意性を先に照合。使用版を claim と handoff でも確認。A1、B3 |
| 予算 | 親 Run ID のまま複数受付すると UNIQUE と衝突。子 ID だけに変えると発火枠が復活。共通 reservation と Goal を両方減算する危険 | child run と root を分離。scope の既存 POSSIBLE 集計を残し、同じ実原資の予約は一回。B1、B2、C1 |
| 復旧 | 従来の op witness だけでは承認 DB や親停止記録だけの巻戻しを検知できない | 復元世代と独立証跡、起票元の割当停止と root CAS、Local 用参照を追記。不一致は新規発行禁止。A3、B4 |
| Tool | 親の未終端中に通常の次 ordinal を使うと前操作の検証済み条件と衝突。現行の同時曝露上限は 1。拒否の応答でも推論が走り得る | 同じ writer に限定親子 claim を設計。通常の逐次制約は維持。上限不足・送信不許可では応答不可。D1〜D3 |
| 業務 | 設定に Grant があれば offer が自動照合へ進む。旧実装は commit 済みで評価待ちになり得る。別 Role 名だけでは評価者の別主体性を証明できない | E は per-run 専用、F は commit 前で分離。評価者と成果の固定、Git 個別承認・CAS、旧 owner 保持。E1〜F3 |
| 構造 | 全 Caller の状態、SDK の応答、外部業務の採否を同じ型に載せると既存の責務が失われる | Caller による進捗、Delegation の操作、Backend 別の観測、既存 Repository の業務決定を分けた。既存の Run・承認・予算を使う。新規サービスは境界 Adapter に限定 |

## 判定と残余

設計提出 **PASS**。外部の第三者レビューや利用者の承認は未実施。A は設計上の阻害なし。A 対象の設計承認と次の依頼後に開始できる。B の複数系列は移行・全 writer の強制が合格条件。D は宣言可能な schema まで確認、実際の待機・回数・隔離を未立証。F の評価者条件は [P8-U1](user-decision-points.md) を保留。全実環境の有効化を承認していない。

後続で必要な動作試験は[受け入れ表](test-strategy.md)を参照。8-0 で Java 回帰・実 Runtime・本番 DB 操作は実施しない。指摘の修正は設計への反映に限る。

## 提出前の検査

再 fetch 後の origin/main も `13d55ff9f1a0aa7d2c8407cbe17c10f186f8b542`。設計本体の検査対象は `2034f5455387c4993eed5818d1450ba8eaaa3fb4`。ここからは本記録の追記だけ。以下の検査は専用 Worktree 上で実施した。

- 変更した Markdown 31 件の相対リンク 568 件と見出し参照 17 件、表の列数、設計索引から各詳細と 9 依頼書への到達を検査。未解決 0。参照する Java ファイルは重複除外で 146 件、リンク直後のメンバー名 81 箇所をソース文字列と照合し、言及したテスト名 50 種のファイルが存在した。コンパイルやテストの成功を意味しない。
- 9 依頼書を A、B、C1〜C4、D、E、F の順に読み、開始条件と試験表、先行できる部分、保留と完了を照合した。全体を直列必須とする依存はなし。P8-U1 保留中に F 完了と判定しない。
- `git diff --check 13d55ff9f1a0aa7d2c8407cbe17c10f186f8b542 HEAD` 成功。設計以外の差分なし。作業基準と承認済みツリーの再確認には `git diff --exit-code 13edde71d06a01f7fcef3b3247378cda19d1e7ec origin/main` を使用できる。

### 設計本体のローカルコミット

```text
41a6ef314　Phase 8 の上位入口と既存台帳・業務の再利用境界を調査
b8c1426f6　親 Run と Activation・受付・試行の識別と停止順序を設計
43ea1ff30　R34 の七判断と口座共有・Grant 移行条件を定義
37cee3507　Goal・DAG・Scheduler・Dot の既存所有者と再配送条件を分割
fd20a0274　R37 の Tool 実行と追加開示・再推論の認可を分離
a31446de8　レビューの同等性と指摘・再評価・受領の境界を設計
67dc6a8e0　隔離実装の独立評価・人間受領と Git 操作の復旧を分離
eb0772e3f　三つの SQLite と独立証跡の保存順序・障害時照合を設計
02de7fac7　六 Backend の能力と旧経路・実環境の切替条件を比較
ba60fc2f3　R23 の操作ごとに主体・副作用・受領・診断を対応付け
47f828efb　Phase 8 の依存関係と製品・競合・復旧の合格条件を策定
71c63eb8d　独立評価者の未決事項と保留中の実装範囲を明記
13e4c1ecc　8-A と 8-B の実装依頼を受付・原資別に具体化
9c151ceff　8-C の四つの起票元に独立した実装・受け入れ手順を用意
9d8447c55　8-D〜F の実装依頼に開示・受領・Git の独立ゲートを追加
61f78c0d8　自己レビューで設定解決と未終端 turn の発行条件を補強
03fc878ae　per-run と評価者の選定・既存チャネルの互換条件を補足
fb609f007　親停止の確定点と Local の保存・二重計上防止を明記
964ef9b70　Phase 1 の索引と全体要求から Phase 8 の個別設計へ接続
2034f5455　Phase 8-0 の設計索引と U1〜R55 の照合・自己レビューを記録
```

### 変更一覧

更新した `docs/agent-delegation-phase1/` 配下の文書は次の 6 件。既存の結果は維持した。

- `README.md`
- `implementation-progress/README.md`
- `phase1-f/README.md`
- `phase1-f/implementation-briefs/phase-08.md`
- `phase1-f/implementation-roadmap.md`
- `phase1-f/upper-layer-integration.md`

新規の `docs/agent-delegation-phase8/` 配下は次の 25 件。ファイルごとの目的と読む順序は README に示した。

- `README.md`
- `backend-capability-matrix.md`
- `cli-and-tool-contract.md`
- `current-implementation-inventory.md`
- `design-review.md`
- `goal-dag-scheduler-dot-integration.md`
- `host-tool-and-disclosure-design-r37.md`
- `implementation-briefs/phase-08-a.md`
- `implementation-briefs/phase-08-b.md`
- `implementation-briefs/phase-08-c1.md`
- `implementation-briefs/phase-08-c2.md`
- `implementation-briefs/phase-08-c3.md`
- `implementation-briefs/phase-08-c4.md`
- `implementation-briefs/phase-08-d.md`
- `implementation-briefs/phase-08-e.md`
- `implementation-briefs/phase-08-f.md`
- `implementation-roadmap.md`
- `isolated-implementation-workflow-design.md`
- `persistence-and-recovery.md`
- `phase-boundaries.md`
- `review-workflow-design.md`
- `standing-grant-design-r34.md`
- `test-strategy.md`
- `upper-execution-and-activation.md`
- `user-decision-points.md`
