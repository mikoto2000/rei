# 8-B　R34 複数 Standing Grant 設計レビュー

適用範囲は[最終総括](phase-08-final-assessment.md)と[要求別の証拠](phase-08-evidence.md)を参照。設計上の候補と未選択の拡張は提供能力に含めない。

**8-B の具体化**　[共有枠の現在性](implementation-progress/review-r68-r72.md#r71)と[証跡の内容照合](implementation-progress/review-r68-r72.md#r69)を七条件すべてに適用する。旧系列の解消は [R70](implementation-progress/review-r68-r72.md#r70) に従う。

**判定案**　Plan HTTP の同一確認口座に限り、個別の認可系統を複数持てる設計を採用候補とする。口座の制限を全発行経路に適用し、下記七点と移行試験が成立した配備だけで使用する。現行は一系統のまま。[R11](../agent-delegation-phase1/phase1-e/review-r10-r15.md#r11-恒常許可の累積枠)・[R34 の要求](../agent-delegation-phase1/phase1-f/implementation-briefs/phase-08.md#r34-の設計レビューゲート)に対する技術レビューで、個々の Grant の承認を兼ねない。

## 1　独立させる用途

同じ課金原資で、次の三件を別の人間決定・期限・累積消費・取消対象とする例。値は試験入力であり既定値ではない。

| 所有者 Project / Session / principal | 目的と Role | 承認範囲 | 発火ごと / 全期間 |
|---|---|---|---|
| A / S1 / 甲 | 調査者、技術調査 | `research/**` の許可資料。Web 取得は別能力のため初回不可 | 1 / 5 |
| B / S2 / 乙 | 査読者、変更点確認 | 指定 repo の固定 diff と根拠ファイル | 2 / 8 |
| C / S3 / 乙 | 校閲者、表記確認 | `manual/**` 内の許可文書のみ | 1 / 3 |

B を revoke しても A と C の権限を変更しない。B の発行が不明なら全経路で同じ口座制限に算入する。他所有者には他者の目的・資料・残数を公開しない。

## 2　原資と認可の設計比較

| 案 | 競合・失効・移行 | 判定 |
|---|---|---|
| 既存一系統の目的集合を広げる | debit は単純。Project 別の owner・失効を持てず権限が広がる | 既存制限のままの退避先。集合拡張は却下 |
| Grant 名や Profile ごとに billing scope を分ける | 別予算・曝露で同時発行し、改名で枠が復活 | 却下 |
| 同じ scope に独立 lineage を下げ、口座と個別を同じ writer で検査 | 既存 debit・所有証拠を使える。全発行者への共通検査と履歴が必要 | 推奨。未対応 writer と混在不可 |

Provider account は認証先。課金原資は契約・共有利用枠であり、billing scope はその安全上の集約キー。登録の表示 ID、資格世代や BillingRoute 名は原資の同一性を証明しない。管理者の確認済み経路、既存の subject と独立 witness を継承。別名・登録変更で証明が切れたら新規枠を生成せず閉じる。口座変更は正規移行まで旧責務を保持。

Plan HTTP、App Server、Codex CLI の共有 subject には同じ原資の制限を適用し、同時に所有できない route の排他を残す。旧利用済みは R33。Copilot は R43 の witness 配備別単一支払主体、Claude は R55 の `anthropic-api-shared` に据え置く。両者に Grant 機能を追加しない。この二つの識別・統合問題は実環境有効化前と Phase 9 で扱う。

## 3　lineage と選択

現行 [PlanStandingGrants](../../src/main/java/dev/mikoto2000/rei/delegationplan/PlanStandingGrants.java).prepare は `plan-authority-` と billingScope だけから lineage を作る。[SqliteDelegationLedger](../../src/main/java/dev/mikoto2000/rei/storage/SqliteDelegationLedger.java).grantRequest は同 owner の更新だけ許し、confirmGrant は同じ現値を更新する。matching は subject、完全一致の目的、資料範囲の候補が一件必要。新案では次を分離する。

- Grant ID は管理操作の参照、表示名と YAML 名は変更可能。lineage はホストで割り当てる不変の消費系列。設定 revision は候補定義、承認 revision は人が確定した owner、許可用途、実行主体、Role、Agent、Profile、モデル、資料境界、原資・経路、上限、期限、決定 ID と digest の不可変版。Attempt から使用版を直接引く。失効は追記と有効ポインタ CAS。
- 新規登録は管理者が owner・用途・境界の同一性と既存履歴（失効分を含む）を審査し、当該 owner の人が既存消費と拘束を確認して承認。正規化キーは検索補助。改名、目的の微修正、Profile 交換、別 Session、削除と再作成で同一用途を別系列にしない。同一性が未解決なら保留。異なる owner への既存権限の転用不可。独立した目的の新設は区別できる根拠を残す。重複する適用範囲は明示解消まで停止。
- 取消と再承認をまたいで同じ lineage の全 debit を数える。上限引上げは明示の再承認と管理者上限内。既消費を下回る縮小は直ちに発行停止。新しい承認版を準備中の Attempt に差し替えない。古い確定版は照会専用。起動世代の再確認を省略しない。

| 選択案 | 利点 | 問題と結論 |
|---|---|---|
| Caller が ID 指定、ホストが再検査 | deterministic | LLM の選び直しで枯渇回避。親からの任意指定を拒否 |
| ホストが静的境界から一意に決定 | 既存 matching を拡張可能 | **推奨**。予算・失効・期限で先に候補を落とさない |
| 重複時拒否 | 合算、差替え不能 | 推奨の必須条件。競合時に非公開候補の詳細は返さない |
| 人間がその場で選択 | 意図を明示できる | 対話と承認版管理が増える。初回は管理画面で範囲を分けて再承認。既受付の別 Grant への付替え不可 |

候補は登録履歴・同一用途の保留も照合し、現行の有効ポインタとは別に評価。取消・枯渇した選択から自動で別系列、単発承認、別 Backend へ逃がさない。正規の解消操作は旧 receipt を閉じ、継承すべき debit と parent を維持して新計画にする。

### 設定と消費版の固定

[DelegationConfigLoader](../../src/main/java/dev/mikoto2000/rei/subagent/delegation/DelegationConfigLoader.java) の v1 は standing-grants の scope、paths、expires-at、limits、explicit と dispatch / snapshot-send を検査し、per-activation は既定 1、lifetime は必須。[DelegationAdministration](../../src/main/java/dev/mikoto2000/rei/subagent/delegation/DelegationAdministration.java).configuredGrants は名前を distinct にし、grantTarget は Agent / Profile が一意でなければ拒否する。初回の管理 ID は設定内で一意、各 ID の対象も一つに限定し、複数用途は固有 ID で表す。重名を表示で潰して曖昧な apply を許さない。既存の `UNIQUE(project,session,principal,name)` と別名履歴に反する再利用は拒否する。

[PlanStandingGrants](../../src/main/java/dev/mikoto2000/rei/delegationplan/PlanStandingGrants.java).apply は既存の approval fence で confirmGrant を行う。新規 lineage の承認要求には事前割当した一意の**未有効** ID と元用途の確認参照を結ぶ。確認後に同じ ID を有効化し、拒否しても別用途に転用しない。ローテーション中の予約は版不一致で送信不可。既存 grantActive だけに頼らず、claim と handoff で保存した grant_uses の decision / rev と active_rev を一致させる。

## 4　保存と一系統からの移行

S の `delegation_grants` を有効投影、`delegation_grant_requests` を現行申請、`delegation_decisions` を一回の決定記録、`delegation_grant_debits` を Attempt ごとの正とする。追加案は[物理設計](persistence-and-recovery.md)を参照。

1. 新規発行を原資単位で閉じ、旧 writer を排除。全 DB の整合バックアップ、scope・route・witness、版別件数、owner、decision、debit、POSSIBLE、usage 不明、停止・失効、保護参照の manifest を取る。
2. 旧 lineage 自体を唯一の初期系列として登録。既存 attempt と activation 文字列、初回 debit、承認、申請、保護計画、監査をそのまま保持。旧名は alias とする。旧の一意な run は専用名前空間で参照し、新旧 ID の衝突を拒否。
3. 現値しか残らない列から過去の承認版や目的を逆算しない。承認証跡と保護記録から確認できた範囲だけ移す。不足は `LEGACY_UNRESOLVED`、旧消費・不明量・曝露は共通拘束。帰属や残枠が確定するまで該当 scope の新規発行禁止。再承認しても過去の欠落を消せない。
4. 旧残枠を配布しない。新用途は個別承認から開始し、口座残数は旧発行も控除。原資別・系列別総数、ID 集合と digest、外部証拠、復元と再実行の無差分を照合後に段階開放。旧バイナリに戻して書かない。旧 ExternalAgent の移行は含めない。

## 5　Activation と多層予算

[Caller 対応表](goal-dag-scheduler-dot-integration.md)と[親受付](upper-execution-and-activation.md)を共通入力とする。親 LLM はホスト受付と Run 共有枠、Goal は元開始と Goal 枠、DAG は graph / node と共通親枠、Scheduler は予定発火と発火上限、Dot は依頼と依頼者枠。ネストは祖先の全制限を検査し、同じ物理原資は一度だけ減らす。

| 強制単位 | 計数と確定点 |
|---|---|
| Grant lifetime / per-activation-attempts | 全期間の lineage 件数と (lineage, rootActivation) 件数。初回 claim で一つの debit を両集計に使用。修復・追加操作は同じ Attempt なら再 debit しない。別試行は別 debit |
| 管理者上限、口座枠、親 / Goal | 単位別の既消費＋他の有効予約＋本件必要量が上限内。Attempt と発行 slot、同時数、期限は別軸。親の同じ receipt を複数階層で二重取得しない |
| 外部曝露 | scope 全体で未終端の可能性と未確認の追加曝露を数える。[SqliteDelegationLedger](../../src/main/java/dev/mikoto2000/rei/storage/SqliteDelegationLedger.java).requireAdmission の owner 内保留検査に加え、別 Project も claim 内で検査。現在の route 上限 1 を自動拡張しない |
| tokens、内部 call、課金 | 強制できない Strict は拒否。Observed を明示許可した単位だけ小計と欠落を別記録。運用拘束解除や追加枠で不明分・物理曝露を消さない |

発行時に上表すべてと、当該 owner・現承認版・固定計画・Activation・現在権限・Capability・残期限・lease を AND で検査。例として B の発火残 1、口座残 1、親残 2 に対し B の二 node と A の一件を同時に要求したとき、勝者は最大一件。敗者は debit せず、既取得の他 DB 枠は未発行証明があるものだけ解放。A が UNKNOWN なら B の残数だけで再開しない。

## 6　成立性試験

別 Connection の同時発行、同一 Operation、別 Project・別 Grant、同一発火、別発火で最後の各枠を順に競合させる。各結果を予約、debit、operation、証拠、実送信の五箇所で突合する。[B 群と障害表](test-strategy.md)が必須。承認直後・予約後・claim 後・送信後で再オープンし、有効化と取消を競合。改名・再承認後も元 debit が残り、片側復元や証拠欠落は停止すること。単一 DB の成功だけでは合格にしない。

## 7　縮退と判定

`/subagent grant list` に mode、理由、当人の lineage と承認版、全期間・発火残、共通保留の有無、解消操作を返す案。従来構成は single、追加は能力未検証 4、候補重複・移行不一致は競合 6、期限・枠・失効は拒否 3、所有証明の取得不能は 5。初期化・移行不整合時は一系統への自動後退も不可。新規を閉じて既存の取消・照会・照合を維持。

認可、保存、移行、競合試験は以上の制限下で実装可能と判定。scope 合算を旧 writer が迂回できる配備は保留。技術案に利用者方針の変更は不要。重複候補を人が都度選ぶ拡張は今回選ばない。

## R58 用途の確定と管理操作

初回は **審査済みの継続目的一つに消費系列一つ**。purpose identity は同じ業務を追うホストの不変 ID。lineage は debit・失効・決定を失わない台帳の不変 ID。原資が同じでも、根拠を伴う異なる業務には別の組を許す。表示名・Grant ID・設定 revision では組を作れない。異なる owner へ転用できず、Session 替え・原資変更も新設の根拠にならない。

現行 [DelegationCommands](../../src/main/java/dev/mikoto2000/rei/subagent/DelegationCommands.java) の Grants → [PlanShellExecution](../../src/main/java/dev/mikoto2000/rei/delegationplan/PlanShellExecution.java).grants は list が設定名起点、apply の --expect は設定 revision、revoke は reviewedGrant の保存 revision。後者は設定・OAuth がなくても可能。この意味を保つ。以下は同じ管理操作の **追加案**。LLM が選択できる引数にはしない。

| 人が行う操作 | 入力・確認 | S での結果 |
|---|---|---|
| grant list / 用途照合 | owner は自己の ID、旧名、失効を含む履歴を検索。管理者だけが原資全体の衝突を審査 | YAML にない tombstone も対象。審査中・同一性不明は保留、他者には理由分類のみ |
| grant apply で既存を指定 | 設定名、期待設定版、purpose ID、期待有効版または失効版、変更理由。改名なら新旧対応を明示 | 同一性確認後に別名履歴を追記。表示だけなら権限版は不変。許可本文・実行条件・対象・期限・上限・設定 binding の変更と再承認は同じ系列の次の承認版 |
| grant apply で新用途を明示 | 管理者は下記の比較記録、独立根拠、期待原資履歴版を指定。単なる ID 未指定は拒否 | 未有効の組を一度だけ予約。失効・枯渇した用途の反復、範囲重複、別名疑いは承認画面へ進めず要照合 |
| /approval approve → 同じ apply | 当該 owner の認証済み人間が固定 binding、既消費と残枠を確認。申請 ID と期待各版で再実行 | 既存 C の決定を fence し S で一回有効化。競合・期限切れ・証跡欠損は非有効。反復は同じ receipt |
| grant revoke / 設定削除・再作成 | 本人の取消は保存名・期待版で経路不通でも可能。削除時も版不一致で即閉鎖 | 失効イベント・有効ポインタ無効化、準備中の旧決定も再利用不可。再作成は照合から。失効解除には同じ系列で別の人間決定が必要 |

複数系列での入力案は `grant apply <id> --expect <config-rev>` に継続指定（purpose ID と系列の期待版）または独立新設指定を一つだけ加え、どちらも管理者の審査 receipt と理由を必須にする。審査は grant list から履歴を選び、同じ管理面で候補と署名主体を確認して確定する。CLI に渡す参照だけで審査権を与えない。既存 single の構文は維持。`grant revoke <id> --expect <saved-rev>` は保存申請版を照合し、複数系列では表示した承認版も照合する。revoked 系列への旧申請の遅着は競合。再承認は新しい決定を要求し、旧取消記録を上書きしない。

比較記録には元と候補の Project・Session・principal、利用目的、Role / Agent / Profile、資料・公開先・許可操作、旧名、既存・失効系列、消費・不明・曝露、原資証明、境界重複、根拠参照、判定（継続／独立／不明）、判断者・承認者と各時刻を残す。類似検索は補助。人が重複を解消できない、主体変更で継承が必要、あるいは同じ用途の移管なら自動有効化せず元系列を拘束したまま移行審査へ。単なる管理者 UUID や人の承認で口座の制限を解除できない。

S の grant_authorities.purpose_ref を必須 UNIQUE、履歴付きの用途決定を FK で結ぶ。別名は U(owner,alias) で系列を恒久予約、判断履歴は U(scope,審査連番)、申請は U(審査ID,候補版)、承認は U(decision)。同じ原資の履歴版 CAS で二人の新設を直列化。失効・発行・口座状態の変化は確定時に再検査。旧系列は一つの保留目的参照に隔離し、確認できない過去の用途を生成しない。分割・統合は拒否。将来は別途承認した移行で旧新対応、残枠非複製、全消費・失効・未確認曝露、独立証跡と片側復元時の閉鎖を証明する。

以上を七点の合格条件に加える。1 は業務の独立根拠、2 は原資不変、3 は選択・再承認の一意性、4 は旧系列保全、5 は lifetime 継承、6 は同時新設と復元試験、7 は照合不能時にも照会・取消可能であること。
