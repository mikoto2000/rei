# Phase 8-C1　Goal からの限定委譲

初回の実装記録。選択確定・限定能力・予算移管・復元は [R73〜R76](review-r73-r77.md)、DAG との境界は [R77](review-r73-r77.md#r77) に追記した。

[依頼書](../implementation-briefs/phase-08-c1.md)・[Host 契約](../parent-host-contract.md)・[統合、受け入れ試験、再現方法](phase-08-c1-verification.md)

## 提供範囲

人が作成した新規 Goal に対し、信頼する構成層が明示選択した一回の起票に限り、既存 Planning Loop から v1 Rei Local または固定資料を扱う Plan HTTP を呼べる。独立レビュー対象。実環境は **NOT READY**。通常配布にこの選択を行う Bean や設定スイッチはない。実証は制御したモデル、実 SQLite、保護保存、loopback HTTP の範囲。実アカウント・実課金・本番 DB は使わない。

## 既存動作と接続点

| 責務 | 正本と変更 |
|---|---|
| Goal と達成判定 | [GoalRepository](../../../src/main/java/dev/mikoto2000/rei/goal/GoalRepository.java) の agent_goals、agent_goal_attempts、履歴、stage 群と [GoalLoopService](../../../src/main/java/dev/mikoto2000/rei/goal/GoalLoopService.java)。run → claim → next → beginAttempt → dispatch → completed。達成証拠・条件・stage は既存 verifier が判定。子成功だけで COMPLETED にしない |
| 既存の反復 | 未選択の Goal は通常予約、repair の留保、承認待ち、pause、明示再開、stage 検証、停止後の照合を維持。通常の再開でも max_runs・used や token 不明を初期化しない。通常チャット、/resume、従来 Tool、旧 CLI、timer、Dot、DAG の仕様は維持 |
| 選択と権限 | [GoalDelegations](../../../src/main/java/dev/mikoto2000/rei/goal/GoalDelegations.java) が Goal の起票、現在性、予約の結合、受領を担当。[GoalChatGateway](../../../src/main/java/dev/mikoto2000/rei/goal/GoalChatGateway.java) の独立 chat にだけ選択を束縛。未選択の Goal は汎用 parent-run Host を借りない。選択時に checkpoint がなければ拒否 |
| 正規の親 | ChatExecutionService が開始した checkpoint の task と親 Run を [ParentBoot](../../../src/main/java/dev/mikoto2000/rei/storage/ParentBoot.java) に渡す。Root、slot、子 handle、採用、応答版、停止は 8-A の [ParentActivation](../../../src/main/java/dev/mikoto2000/rei/storage/ParentActivation.java)。一 installation の独占所有を共有する |
| 外部実行 | PlanShellExecution、PlanStandingGrants、PlanShellActivations、SqliteDelegationLedger の既存経路。認可・固定 Snapshot・Grant・台帳・独立 witness は [8-B](phase-08-b.md) と [R68〜R72](review-r68-r72.md) に従う。Goal に新しい承認・原資管理・Run ループを置かない |

## 起票と保存順序

C は既存 Goal と永続 checkpoint を同じ transaction に参加させられる DataSource、S は storage.db。C の Repository 初期化で goal_delegation_origins と goal_delegation_receipts を追加し、既存の goal_delegation_reservations を使用。S は **38 のまま**。migration や既存データの更新・破棄なし。C と S の commit は別。独立領域の root、child、pending、done と、Plan の発行・Grant 証跡も DB バックアップとは独立に保つ。

1. 構成層が本人の Project、作業 root、Session、実行権限、許可する Role・Agent・対象・利用モデル・接続・Policy、期限と Capability を確かめ、管理下の installation と現在性検査を渡す。入口は `goals.delegations().select(goal, "local-shell", policyRevision, deadline, orderedArguments, boot, current)`。current は失効・不明で例外を投げる短いローカル検査。LLM・CLI 入力から任意の Host や current を作らない。新規 READY、attempts 0、Strict token 上限なし、1〜16 個の順序付き入力だけを許す。元の Goal を再読して照合する。
2. C に Goal ごと一つの開始世代、定義指紋、revision、principal、期限、要求数を保存。定義指紋は既存の Goal ID、Project、root、Session、目的、達成条件、予算、stage plan 版を使う。revision はこれと principal、Policy 版、期限、世代、入力列の digest を束縛。生の入力列と許可は現プロセス内限り。開始時の claim token と attempt 1、run、実行 stage と版、EXCLUSIVE / WEB の owner、checkpoint lease を照合する。
3. root は goal/v1・Project・Goal ID の digest に固定。独立記録 → C の親起票と Goal 対応 → S の root の順。紐付け先の authority には revision を含める。worker や新 Run、復元による枠の再生成を禁止。通常の Goal ID に対する複数回の新規発火権を設けず、選択済み Goal は一開始限りとした。再評価は照合に限定する。
4. 各モデル前に C の永続 step を進める。選択済みでは一段あたり一つの delegateTask。Host が先に固定した同じ順番の入力と構造比較し、重複 JSON キー、余分な属性、別 backend、複数同時要求、範囲外を拒否。Tool call ID や自然言語を単独のキーにしない。共通キーは `(root, goal, v1:<永続step>:0)`。同じ Task も事前に二段あれば二つの受付にできる。別の入力への差し替えは競合。
5. C の checkpoint_parent_steps と checkpoint_parent_commands に参照・入力 digest・slot・receipt を保存し、claim した callback だけを通す。独立 child 記録 → S の delegation_parent_admissions に元入力・Agent・Profile・計画・子 Run・必要なら Attempt と Grant → C の対応確認。ここまでと予約を終えてから購読または外部 claim。再提示は元の受付を照合し、再選択・再予約・自動 retry はしない。保存途中で証拠不足なら閉じる。

## 会計と発行

- **同じ物理枠**　通常呼出と子が同じ agent_goals.used を競う。S の Local または shell の予約を 2（移管中）にし、既存の親予算ラッパーと repair 留保を通す。その動的範囲に限り、Goal の通常減算箇所で [GoalDelegationReservations](../../../src/main/java/dev/mikoto2000/rei/goal/GoalDelegationReservations.java) を使う。receipt と ordinal で PREPARED と一回の減算を C で確定し、同じ owner・run・子または Attempt・計画 digest を確認して COMMITTED。全 ordinal の後で S を 1 にする。途中の 2 や移管済みを推定返却しない。開始前に再照合。後着 observe は再予約や再加算をしない。
- **Local**　固定接続、Tool なし、検証済み非待機・一購読、内部再試行なしの構成のみ。Local の計画は入力・Agent・Profile・接続を含む指紋で照合。親の一枠、local_calls と R65 累積値・部分値・不明を使用。外部 Operation、Grant debit、外部曝露は作らない。
- **Plan HTTP**　管理原資のみ。明示した `goal` subject と目的、Role・Agent・Profile、モデル、認証、課金経路、資料、期限を満たす Grant が一つ必要。parent-run や manual だけの承認は使えない。固定文書にも goal を保存し再照合する。管理者の用途審査と人間承認済み revision、保護された計画、親と原資の予約を確認。最初の Operation claim で Attempt に一度 debit。追加群・修復は ordinal 別 Operation であり、同じ Attempt の lifetime と per-activation を重ねて消費しない。元 root と lineage に固定し、原資の手動発行と他 Goal も合算。
- **現在の上限と発行**　R71 の実効値は承認済み共有上限と現在の Policy の小さい方。不明・縮小・保留・未確認曝露で発行できなければ拒否。claim 後、独立証跡と lease を確認し、引き渡し直前にも同じ親排他内で Goal 現在性と所有実体を確認。Local も購読直前に再確認。既存 claim は無かったことにしない。usage は Operation ごとの観測と元の親予約に結び、既知小計、不明、外部終端、課金停止を区別。後着観測を成果に昇格しない。
- **対象外**　Codex App Server、Codex CLI、Claude Code、Copilot SDK の Goal 自動起動、任意 Tool、複数同時子、Strict token、旧経路へのフォールバックは開かない。R68 の 29 表・87 制約や R69 の Grant 検査を迂回する S writer は増えていない。C の記録単独で発行不能。R70 の旧系列保留を自動解放しない。R72 に従い Goal 側は業務の起票と受領に限定する。

## 停止と復旧

業務上の pause、承認待ち、CANCELLED、異常終了、期限切れ、権限失効、所有喪失を、S の停止確定や Provider 終端と区別する。明示取消は GoalLoopService が親を閉じてから業務状態と stage を確定する。正常・異常終了は親 chat の終了と Goal 終了で同じ停止を利用する。現在性を証明できない worker は発行・採用・投影できない。権限変化を通知する構成層には既存の全 root 凍結と停止が必要。期限や外部状態の常時監視機能を追加していない。

**順序**　起票に対する新規 open を閉じる → 開始・停止の共通排他 → 独立 pending → C の checkpoint_parent_origins.intent で新規受付を閉じる → S の root 停止 CAS commit（禁止確定点、epoch 更新、停止行）→ C の confirmed → 独立 done → 排他解放 → 子の照合・取消配送。Goal はこの確認を検証して frozen を保存する。別接続は未確定の root を閉鎖済み扱いできない。停止前に採用済みの成果は消さず、未受領のまま止める。後から登録される handle には既存の取消を使う。子の停止要求やローカル終了だけで外部停止・課金停止を断定しない。

**排他**　permit の参照と起動を短く同期し、停止時には参照を取り出してから permit のモニタを解放する。Goal の業務 transaction から親排他を取りに行かない。ParentBoot の認可済み範囲 → 必要な C 照合、S writer、独立証跡の順で各境界を検査する。claim 後の追加検査は同じ key・authority の内部継続で、別 root の guard への再入を許さない。排他内でモデル、HTTP 応答、承認、worker 終了を待たない。

| 観測位置 | 扱い |
|---|---|
| 起票のみ、slot 未確定、child 記録と admission の不一致 | 元の世代を照合。別 root や別 slot に差し替えない。欠落証跡を推測で生成しない |
| 移管中、未報告 usage、POSSIBLE / UNKNOWN | 既知小計、消費、予約、未確認曝露、witness を残す。子の未受領では BLOCKED と delegation_reconciliation_required。通常失敗の retry に回さない。U3 の人間決定は別途必要 |
| 採用済み、版未保存 | adopted と version を区別。成果や別の回答を再生成しない |
| 版保存後、受領前 | 保護参照・digest・元 slot・現在権限を照合。生きている元の受付だけが v1 を再提示可能。checkpoint の raw-results、ACK と goal_delegation_receipts を C の同じ transaction で確定。失敗時は ACK も rollback |
| 受領済み、次の反復前 | (root,step) と receipt の一意性、応答版、参照、digest、ack revision で確認。親モデルの次の呼出や業務全体の exactly-once は保証しない。通常完了には既存のファイル等の証拠が必要 |
| pause、承認待ち、再評価、再開 | 元の状態・履歴・消費を保持。権限・期限を延長しない。未選択の通常 Goal の再開は従来どおり。選択済みの別 Run や新 boot は照合のみ。未受領では verify による完了も拒否。全件受領後も判定未達なら自動で次の起票を作らない |
| 停止途中、片側復元 | boot は S の root・子と独立ファイルを対応付け、[CheckpointParentOrigin](../../../src/main/java/dev/mikoto2000/rei/checkpoint/CheckpointParentOrigin.java) で C の owner・revision・slot・応答・予約を検査。元の root に停止を再適用する。片側の欠落や異なる版で不整合なら利用停止。全記録を同時に過去に戻す攻撃への耐性は主張しない |

## 利用・照合手順

1. 本人の Project と Session で通常の Goal を作成。例の hash には人が定めた完了条件を用いる。作成だけで新経路は有効にならない。
2. 限定構成でのみ、管理者が正規起票を選択する。Local は verified 接続、Plan は管理下の同一原資で対象 subject に `goal` を明示し、[設定・比較・審査・承認の手順](phase-08-b.md)に従う。公開済み Policy と固定資料を確認する。運用者操作を親 Tool に渡さない。
3. 正規の起票を開始し、Goal の進捗から root を取得。原資の操作は Plan の場合だけ使用する。

```text
/goal create "設計を確認" --file achieved.txt --sha256 <sha256>
/goal run <goal-id>
/goal progress <goal-id>
/goal history <goal-id>
/subagent activation show <root> --format json
/subagent grant list --activation <root> --format json
/goal verify <goal-id>
```

Goal の既存テキスト出力に generation、revision、親 Run、root、stage、残呼出数、受領数 / 必要数、recovery を追加。管理対象を別 Session から list に出さず、個別照会は 3。開始済み管理対象への run / wait-resume は 6、RECONCILE_ONLY。/subagent は既存 R23 JSON と終了コード。子の slot、receipt、Run、Attempt、Backend、lineage と固定 Grant digest、予約、停止フェンス、配送、採用、版、使用量不明、外部未確認を区別する。Grant の拘束と原資の残は grant list と既存の budget usage / holds / exposure で確認する。照会だけで再発行・停止解除しない。

4. 取消は `/goal cancel <goal-id>`。異常終了後は新規選択を閉じ、元 installation・DB・独立領域を保全。正規の owner で起動し、pending、confirmed、S の停止行、子の終端、未確定操作を確認する。実行中 worker がなく、先行副作用を確認した人だけが `/goal reconcile <goal-id> --run-id <run-id> --acknowledge-uncertain-side-effects` を使用できる。これは業務上の照合であり外部結果の確定や枠の解放は行わない。不整合なら DB や witness を上書きせず管理者に引き継ぐ。
5. 切り戻しでは新規選択を止めて旧 root の停止・照合を優先する。通常 Goal は既存経路を使用できる。管理対象の失敗を別 Backend、別原資、旧経路へ渡さない。

製品試験で作成・初回開始・取消は GoalLoopService を通し、一覧・進捗・再実行拒否と activation show を CLI で検証。上記の管理者選択は [GoalParentFixture](../../../src/test/java/dev/mikoto2000/rei/core/chat/GoalParentFixture.java) が制御する。通常配布で全手順を実行できるという意味ではない。

## 引き継ぎ

実環境は全 writer の同一性と旧経路隔離、所有者の継続監視、障害後の C・S・独立領域の保全、現在の認証・課金原資・権限、実際の一購読や内部 retry、外部停止・課金と実効上限の検証が必要。Phase 9 の移行・R70 保留を維持する。P8-U1=C を含む既存判断の変更なし。

8-C2 は独立レビューと統合、次の依頼の後。Goal 配下なら元の開始世代、root、業務 revision、hostSlot、親予約と ordinal・計画 digest、停止版、応答版と受領を引き継ぎ、graph / node の固有受付と衝突させない。今回の単一順次受付を並列実行の保証に拡張しない。DAG、他 Caller、後続フェーズの実装は未着手。
