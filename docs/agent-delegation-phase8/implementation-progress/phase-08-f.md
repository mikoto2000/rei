# Phase 8-F　隔離した提案、独立評価、人による受領と Git 操作

[依頼書](../implementation-briefs/phase-08-f.md) · [試験と自己レビュー](phase-08-f-verification.md) · [設計](../isolated-implementation-workflow-design.md)

## 使える範囲

**手動の試験 Host 専用。実配備 NOT READY、旧経路の撤去 HOLD。** 合成データだけを置いた使い捨て bare repository で、既存の `note.txt` 一件を置き換える。人が仕様、実装、検証、別評価、採否、commit、merge を順に判断する。提案と評価にそれぞれ一回の Rei Local を使う。モデルに開放する Tool はゼロ。通常 Shell への自動登録、親 LLM への新規操作、MCP、公開 API、外部 Runtime、push は提供しない。8-D 全体は PARTIAL、実 Runtime 追加開示は無効のまま。

[ImplementationCommand](../../../src/main/java/dev/mikoto2000/rei/implementation/ImplementationCommand.java) は明示的に組み込む picocli の入口。利用するのは [ImplementationService](../../../src/main/java/dev/mikoto2000/rei/implementation/ImplementationService.java) と、信頼済み Host の選択した本人の ReadingRun。テストではコマンド自体を起動し、実際の C、S、ParentBoot、Local Backend と合成 Git を通す。[実行例の組立](../../../src/test/java/dev/mikoto2000/rei/implementation/ImplementationWorkflowTest.java)ではモデル応答と登録証明を制御する。利用者の作業ツリーを指定する手順や、通常環境を有効にする設定はない。

## 本人の操作

先頭の `/implementation` は Shell 表記。以下は引数列の例で、`<...>` を直前の JSON envelope の `data` の値に置換し、段階ごとに内容を確認する。JSON は一引数。実際に使うのは合成の仕様のみとし、端末履歴に残る秘密や非公開本文を引数に含めない。本人の Project、Session、principal は入力で選べない。

~~~text
/implementation request delivery --rev 1 '{"schemaVersion":1,"objective":"Update text","instructions":["use after"],"target":"note.txt","allowedPaths":["note.txt"],"constraints":[],"acceptanceCriteria":[{"id":"C1","description":"contains after"}],"references":[],"changeMode":"REPLACE_EXISTING_TEXT"}'
/implementation plan <id> --rev 1
/implementation status <id> --rev 1 --format json
/implementation approve-run <id> --rev 1 <plan>
/implementation run <id> --rev 1 <approval>
/implementation diff <id> --rev 1
/implementation test <id> --rev 1 <patch>
/implementation evaluate <id> --rev 1 <artifact>
/implementation accept <id> --rev 1 <artifact> <evaluation>
/implementation commit <id> --rev 1 <artifact> refs/rei/implementation <base>
/implementation merge <id> --rev 1 <commit> refs/rei/implementation refs/rei/integration <base>
~~~

- `request` の delivery は本人の会話内の配送キー。返る id と業務 revision を指定する。同じ起票内容の再配送は同じ履歴に戻る。仕様形式の schemaVersion は業務 revision と独立。起票・計画・実行承認まで、または却下・検証失敗後のみ、同じキーの次の revision で再起票できる。前版の決定は再利用できない。確保済み repo の所有は解放しないため、修正には新しい専用配備が必要になる。
- `plan` の仕様、目録、base、禁止範囲、検証条件、予算、期限、実装者、評価候補と根拠を確認する。承認と実行は別操作。`evaluate` はその artifact のための別の承認と評価実行を記録する。評価結果を確認し、受領しない場合は `/implementation reject <id> --rev 1 <artifact> <evaluation>`。却下しても証拠と作業領域が残る。受領時点で両 ref は未変更。
- `/implementation cancel <id> --rev 1` で新規の採用を閉じる。`status` の state、decisionHistory、accepted、stopped は過去の事実、current は照合時点の状態。MATCHED だけで次段階を許可しない。未確定の outcome、checks、claim を確認し、Git 操作が中断されたときだけ `/implementation reconcile <id> --rev 1 <claim>` を使う。
- `--format json` が既定。共通の終了コードは 0 成功・照会、1 検証失敗、2 入力・設定、3 権限や採用条件の不足、4 能力・証明不足、5 停止要求、6 状態競合・照合不能。停止の受付成功は 0。照会が成功しても HELD や UNKNOWN は解消していない。C 履歴を検証できない場合には表示自体を閉じる。

## 起票と現在性

単独仕様は [ImplementationRequestService](https://github.com/mikoto2000/rei/blob/d9253a2de31bfcae5ebd0184197bdf313210167a/src/main/java/dev/mikoto2000/rei/externalagent/ImplementationRequestService.java).fixedSpecification を通し、登録済み seed で既存 validator を使う。canonical 仕様、基準 ID と本文、起点 Run、登録全体を固定する。計画は起票の証拠を参照し、実 repo の identity、両 ref の同一 base OID、seed と blob・tree の照合結果、領域 ID、固定本文と入力、検証環境、評価方針、期待出力を束縛する。承認は plan digest、前イベント、本人 Run、epoch、期限を含む。旧 AUTHORIZED、自動許可、Standing Grant、親コメントは入口にならない。

8-E 起点では JSON の後に `<review-id> <review-rev> <result-digest> <finding-id>` を付ける。[ReviewService](../../../src/main/java/dev/mikoto2000/rei/fixedreview/ReviewService.java).implementationCandidate が同じ所有者、最新の原レビュー、評価、人の受領 receipt、提案、Change Set を再読する。対象は NEW / CONTINUING / CHANGED / REOPENED のみ。固定 manifest、引用・位置・資料系列・実 digest、基準、評価参照、Change Set 参照と baseline、元二記録の証拠を引き継ぐ。本文の似た別指摘、解消報告だけの指摘、宣言 SHA から権限を導出しない。別名の資料には仕様の CODE_FACT に元 locator と baseline digest の明示対応が必要。実 blob と同じ版だけを計画可能にし、次の判断でも元証拠を再検証する。[R98〜R102](review-r98-r102.md) の確認済み解消との区別を維持する。引き継ぎ後も実装の承認は未発行。

[ImplementationHost](../../../src/main/java/dev/mikoto2000/rei/implementation/ImplementationHost.java) の登録は信頼境界。本人・用途別許可、リポジトリと実行体の識別、保護、排他、隔離、期限、検証環境、評価候補、資格世代、宛先・原資は Host が検証して渡す。変更は ParentBoot の変更排他を取り、縮小後の再許可を含め epoch を進める。Host を差し替える利用者入力は受けない。毎段階の同一版検査と操作直前の履歴先端・現在権限・期限検査を行う。登録の差や安全版変更は同じ計画を継続する権利を与えない。

## 実行と証拠

| 段階 | 固定する事実 | 進行を閉じる例 |
|---|---|---|
| REQUESTED → PLANNED → APPROVED | 仕様、起点、計画、実装承認 | 旧版、他者、曖昧な対象、期限切れ |
| ALLOCATING → ALLOCATED → RUNNING | 専用領域の所有、現物、実装の親・slot | 他の Worktree、未証明の隔離、二重使用 |
| PROPOSED → APPLYING → PATCHED | 保護応答、検査する提案、適用後の版と差分・tree | baseline 違い、許可外、保存失敗 |
| TESTING → TESTED または TEST_FAILED | 環境、recipe、実測ログ、検証版と artifact | 開始のみ、失敗、改変 |
| EVALUATION_APPROVED → EVALUATING → ASSESSED → EVALUATED | 評価入力と承認、別の親・応答、基準ごとの結果 | 未証明モデル、別成果、根拠の欠落 |
| ACCEPTED または REJECTED | 同じ成果と評価への人間判断 | 不合格の受領、同時決定の敗者 |
| 各 Git 操作の APPROVED → CLAIMED → OBJECT → COMMITTED / MERGED | 当該操作だけの判断、期待 OID、書込証拠、公開の照合 | 保護変更、競合、不明な公開結果 |
| STOPPED | 先行事実と停止の決定 | 新しい実行・採否・Git 更新を閉じる |

[LocalAttempt](../../../src/main/java/dev/mikoto2000/rei/implementation/LocalAttempt.java) は実装と評価に別々の親、目的別 slot、authority、root、子 Run を使う。C の現在の開始行を CheckpointParentOrigin と照合。ParentBoot.open、ParentActivation の registerNodes / invoke、DelegationAdministration.parentLocal、project / seal / stop を再利用する。S の path は implementation、受付は各一件。実行ごとに共通の一回分の予約を使い、子の応答・観測モデル・使用量・採用状態と親の確定証拠を照合する。Local の子がこの経路の Attempt に当たり、外部 attempt、Operation、Grant、追加課金枠を生成しない。未観測は unknown とし、停止や採用拒否で消費を消さない。再配送で新しい予約もモデル呼出しも作らない。

### 領域と検証

[ManagedGit](../../../src/main/java/dev/mikoto2000/rei/implementation/ManagedGit.java) は専用の synthetic.git、SHA-256、固定 config、未使用 HEAD、二つの管理 ref を要求する。管理した Git の実パスと hash を確認し、継承環境を絞り、hooks、既定設定、置換、対話を使わない。外部プロセスの既存 runner を再利用する。通常の内部 Git 呼出しは各8秒、出力65,536バイト上限。Windows では volume と file ID、reparse とリンク数、Linux では fileKey とリンク数等を検査。host.lock は協調する全 writer が必要。読み取り専用の Git 配備や OS の強制隔離をこれで証明できるとはしない。

[WorkArea](../../../src/main/java/dev/mikoto2000/rei/implementation/WorkArea.java) は ALLOCATING と専用所有証跡の後に detached Worktree を作る。相互の管理ポインタ、base、index、実体、mode、ファイル集合を検査。非空の LF 系テキスト一件、上限 1,024 Java 文字、通常ファイル 100644 に限定する。モデルは固定入力に対する構造化提案だけを返す。Host が ImplementationProposal の parse / apply を使う。複数編集、作成・削除・rename、空置換、同一内容、範囲外を拒否。適用後の実データから full-index diff と tree OID を確定する。

FixedPatchChecks を介し GitPatchInspector の capture / review と SelfPatchReviewService.verify を使う。`literal-v1` は管理者の requiredText の包含を検査する。初回と最終検証はそれぞれ新規の一時ディレクトリに同版一件をコピーし、digest を照合してデータとして読む。リポジトリ由来のコードや依存物、任意コマンドを実行しない。検証要求の全体期限は45秒、ログは実領域 identity、内容 digest、recipe、終了コード。結果・検証版を含むログ digest とともに保護する。失敗や未完了は採用不可。TESTED の immutable artifact は依頼、revision、plan、base と元本文、実装 Attempt、適用結果、検証結果を含む。受領・Git 判断時にも実体と検証対象を再照合する。

OS 隔離の証拠がない場合は Host が登録を発行してはならない。今回の証拠は制御した試験用の登録と実ファイル検査に限る。利用者データ・資格領域、他の領域、共有 metadata、外部ネットワークからの強制隔離、非協調 writer、異常終了時の回収を運用環境で実証するまで production Host は無効。検証コピーや未受領・未統合成果を製品が自動処分することはない。試験用一時領域の寿命は試験ハーネスが所有する。

## P8-U1=C と R61

本人の実行承認から評価入力を自動送信しない。本人が成果を指定し `evaluate` を選んだ時点で、候補集合、実装の観測結果を含む artifact、仕様と基準、固定差分、検証状態から評価計画と別承認を記録する。実装者とは異なる実効主体・管理者・Agent・Role・Profile、別の親と子、独立した新しい読取専用コンテキストを要求する。モデルが自分を選定する入口はない。実装者の会話、作業領域、資格、Git 権限、任意 Tool を渡さない。

~~~yaml
# v1 の評価者が参照する policy 内
evaluation:
  model-diversity: preferred
~~~

[Selection](../../../src/main/java/dev/mikoto2000/rei/implementation/Selection.java) は版付き登録を優先度と ASCII Agent ID で整列し、除外した候補も理由とともに固定する。節省略は preferred、節や値の null、未知・重複・不足は無効。下限を意図的に下げた値は拒否し、省略時も管理下限を保持する。依頼の共通条件と個別条件の強い方を適用し、現在登録の変更は同じ承認で許可しない。

| 条件 | 同じモデル SAME | 異なる根拠あり DISTINCT | 系列未証明 UNKNOWN |
|---|---|---|---|
| allowed | 固定順 | 固定順 | 固定順 |
| preferred | 相違候補なしのとき | 優先 | 相違候補なしのとき |
| required | 除外 | 可 | 除外 |

明示モデル、Runtime または fingerprint が同じ場合や、同じ基盤系列の別名は保守的に SAME。別系列を証明する登録がなければ DISTINCT にしない。UNKNOWN はモデルの相互関係だけに許す。実効主体、権限、実モデルの証明欠落を代替しない。発行前と応答後、採否時に有効な登録・固定選定と観測したモデルを再照合する。別モデルへの fallback は既知の消費を残したまま不採用。予算不足・失効・不利な結果を理由に再抽選しない。試験 Host の主体、系列、管理者、宛先の証明を実サービスの同等性には転用できない。

[Assessment](../../../src/main/java/dev/mikoto2000/rei/implementation/Assessment.java) は返された artifact と各基準の一対一対応を確認し、AcceptanceEvaluation に根拠、評価者、基準 digest、応答証拠を結ぶ。全件 VERIFIED かつ不足リストが空のときだけ人が受領できる。FAILED や NOT_VERIFIED、根拠不足を機械テストや親 LLM で補えない。採否は版と先端を照合して一度だけ追記する。

## 永続化と復旧

- C は既存 ImplementationRequestRepository の同一 checkpoint DataSource。明示的な F 組立時だけ `implementation_events` を追加する。PK は (id, seq)、rev は業務版、slot / parent / authority / root は開始行で一意。所有者、状態、保護参照、前行の digest、時刻を保持する。上限は1依頼24版、512行。旧要求と評価表は独立のまま。
- S は storage.db schema 40 の親・受付・消費・保護保存を再利用。新規 migration なし。実装本文は project / session / implementation/local-shell に分け、準備中の通常 local-shell の一時回収から分離する。保護保存は OS の隔離や媒体の暗号化を保証しない。
- [ImplementationHistory](../../../src/main/java/dev/mikoto2000/rei/implementation/ImplementationHistory.java) は設置単位の既存排他下で先端を再検査する。まず S に本文、次に C の transaction で期待 seq に対する INSERT、独立媒体の連番証跡を排他作成し、C を commit する。C と S、ファイル、Git に跨る単一 transaction は仮定しない。S だけの孤立参照は決定にならず、C の片戻しは次番号の存在でも止まる。前行連鎖と全証跡・保護本文を検証し、復元時に欠落を自動生成しない。モデル待機中は C transaction を保持しない。
- Git は repo パスと物理 identity、ALLOCATING 行の専用所有証跡も使う。各操作ごとに決定と一回の claim を保存する。commit は受領済み tree と base、merge は同じ tree と base、既公開の commit を親とする。合成専用の固定 author と内容から期待 OID を事前計算する。書込後に内容、tree、親、両 ref を確認する。`update-ref --stdin` の一 transaction 内で no-deref、相手 ref の verify、更新対象の旧値付き update、prepare、commit を使う。実 ref の確認後、操作固有の公開証跡を独立に作り、業務結果を追記する。保護対象、PR 必須先、他の checkout、管理外 ref、競合の自動解消を対象に含めない。
- 停止を先に記録し、必要な親を stopBeforeOpen で閉じる。古い開始行を使う再発行、停止後の人間受領や ref 更新を許さない。先行した副作用は残す。排他を取った Git 操作では停止との確定順が効く。即時の OS プロセス回収を保証しない。

| 障害 | 対応 |
|---|---|
| 領域確保・適用途中、結果保存の失敗 | UNKNOWN。現物と既消費を保全し、強制復元、再適用、後続の受領を禁止 |
| 評価やテストの未完了、観測不一致 | 状態・使用量と停止記録を残す。HELD のまま別評価で上書きしない |
| claim だけ、object だけ、公開証跡なし、ref 競合 | 不明を維持。ref が期待値に見えるだけでは補記しない |
| 公開証跡あり、業務結果だけ欠落 | 同じ claim の reconcile が実体、両 ref、元 artifact、受付、独立証跡を確認して結果だけを補記。停止後も新しい Git 書込みを行わない |
| 復元・再起動 | 全 writer を止め、同じ C、S、保護媒体、独立 witness、seed、bare、Worktree、検証コピーと権限登録を対で保全。元の所有者・設置で status を照合。欠損は保留し、承認や証跡を再発行しない |

独立媒体自体を含む全体の同時巻き戻し、媒体喪失、信頼境界を外れる管理者変更は検出保証外。実配備では別媒体の耐久性、バックアップ時点、所有者の検証と保全手順を要する。

## R62 の経路別比較

[既存入口の調査](../current-implementation-inventory.md)と[旧契約](../isolated-implementation-workflow-design.md#r62-既存契約との比較)を前提に、次の四判定を分離する。限定実装の判定は[検証記録](phase-08-f-verification.md)の合成経路だけに適用する。実配備は NOT READY。旧機能との同等性は PARTIAL。旧経路の撤去は HOLD。

| 観点 | 旧経路の維持対象 | 新経路と残る差 |
|---|---|---|
| 仕様・起票 | prepareCodexImplementation / requestCodexImplementation、元メッセージ、仕様 hash と previousRequestId。直接 `/agent <codex または claude> implement` は別入口 | 新しい配送キーと業務版。旧 request、承認、receipt からの自動移行なし |
| 承認 | 旧 authorization、実行 envelope、実行済み claim | 用途ごとの人の判断。自動許可を転用しない |
| 実装者 | ExternalAgentDelegationService と CodexExternalAgentExecutor / ClaudeCodeExternalAgentExecutor の各 Proposer | Rei Local だけ。旧 CLI、レビュー継続、直接実装を新 SPI へ置換しない |
| 提案・編集 | ImplementationProposal の既存テキスト置換と複数 baseline。TextChangeSetService の提案経路も維持 | 一件の置換だけ。Change Set は参照。作成・削除・移動や任意編集を追加しない |
| 検証 recipe | IsolatedImplementationService の管理テストと検査 | 使い捨てコピーの literal-v1。旧プロジェクト別テストの代替は未検証 |
| 評価と受領 | 客観テスト、PARENT_LLM の別保存、READY_FOR_APPROVAL | 独立評価を別に予約し、同一 artifact に明示受領または却下。旧成功を読替えない |
| commit | 旧 Worktree はテスト後に自動 commit して receipt を残す | 人の受領後も別承認まで ref 変更なし |
| merge | `/agent … implementation` で照会し `merge` で個別判断。旧 patch hash、対象 HEAD、.merge-claim | もう一つの判断と一回の claim。専用二 ref 限定で他の運用には使えない |
| 認証・課金 | Codex、Claude の各既存認証と固有上限、購読、共有原資の拘束 | 試験用 Local 原資のみ。別登録、購読から API への切替、別予算の付与なし |
| 旧 Session・Worktree・claim | 既存 ID、認証世代、再開条件、owner、dirty、旧 receipt・未解消の claim を保持 | 新しい専用領域と別の二 Run。旧領域を接収、掃除、解放しない |
| 停止・復旧 | 旧実行状態、UNKNOWN、照合、未受領・未マージ成果、既消費 | STOPPED と公開済み結果の照合。旧失敗への自動復帰も新しい操作への変換もなし |

[Phase 9](../../agent-delegation-phase1/phase1-f/implementation-briefs/phase-09.md#r62-経路別の切替と撤去判定) では各入口・資格・契約別に利用者、Session、使用量不明と原資、許可、Worktree、ref と patch、receipt、旧 claim、未受領・未統合成果を棚卸しする。不一致・所有不明・欠損・機能差・復元未証明なら停止する。再認証や課金経路変更を伴う切替は独立した判断を要する。処分の許可、復旧、切り戻し、実機隔離、既存 recipe の代替が成立するまで旧経路を維持する。今回の比較に実データでの移行や撤去は含まれない。
