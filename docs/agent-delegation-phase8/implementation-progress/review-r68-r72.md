# Phase 8-B　独立レビュー R68〜R72

[初回実装](phase-08-b.md)と[初回の検証](phase-08-b-verification.md)に対する変更を記す。今回の証拠、再現手順、判定は[検証記録](review-r68-r72-verification.md)に集約した。対象は管理された単機の Plan HTTP 固定資料レビュー。実環境 **NOT READY**。U1〜U4、R1〜R67、P8-U1=C を維持する。

## R68

### 旧 writer と発行所有権

### 反例の範囲

- 36 と 37 の実装をそれぞれ別 JVM で起動した。`StorageMigrationCoordinator.prepare` が保持する `.storage/instance.lock` は通常の二重起動・移行を拒否する。旧 JVM を止めず検証用にこの lease だけを閉じ、移行前の WAL 接続、未送信の lease、発行済み Operation、準備済み JDBC 文を残して移行した。
- 36→37 では、旧版の再起動は future schema として拒否された。`StorageDatabase` の新規接続は開く時、保持した writer は transaction 利用時にも `PRAGMA user_version` を検査する。旧 worker の claim、既存操作への終端報告、新規原資登録は失敗した。保有していた権限だけでは発行できない。旧管理 CLI も同じ DB 境界を通る。旧版の各画面を個別起動した試験ではない。
- 一方、独立した移行前の prepared statement から exposure の `denied=1` は書けた。これは禁止方向の書込みでもある。別途、隔離 DB の直接 SQL で予約投影の変更も再現した。旧製品による無承認の外部送信を観測した事実はない。37 の `require_grant_intent` は正の ceiling の口座に限り INSERT 時に現在の serial、claim、Operation ID、Attempt の一致を要求する。予約、現値更新、削除、他表の UPDATE、ファイル、既に外部へ渡った処理には及ばない。独立ファイルの同期自体も SQL から証明できない。
- 起動時だけの判定、親専用 OS ロックだけ、INSERT 制約だけではこの境界が残る。既に配布された 37 の writer に新しい制約を強制するため、同じ版の DDL 差替えを避け、**schema 38** とした。36→38、37→38 で上記 prepared statement も拒否された。

### 実装と配備の境界

[GrantWriter](../../../src/main/java/dev/mikoto2000/rei/storage/GrantWriter.java) は共有発行に関係する 29 表の INSERT / UPDATE / DELETE に 87 本の BEFORE trigger を追加する。現行 coordinator と [StorageDatabase](../../../src/main/java/dev/mikoto2000/rei/storage/StorageDatabase.java) の書込接続だけが接続ローカルな `rei_grant_writer()` を登録する。未登録なら文を実行できず、世代不一致も拒否する。非保持接続も transaction 内で schema を再確認する。schema 37 のテーブル・不可変制約・claim 制約と旧 15 表の manifest を維持し、38 で既存行を移し替えない。新規・移行・再オープンで定義を検査する。manifest 自体は移行証拠で発行可否の入力ではない。

用途審査、Host の Policy 登録、multi の発行時にはさらに現行 37 / 38 定義、同一保存先の coordinator の FileLock 有効性、接続済みの ParentBoot があれば R63 の実体・owner・独立領域を検査する。通常の single へ実行 Policy の登録要件を拡張しない。親起動には別途独占 ParentBoot が必須。同一 JVM は正規保存先ごとの writer で直列化し、別 JVM には coordinator、親 owner、SQLite transaction の異なる排他が働く。旧版が親専用ロックを知ることは前提にしない。

この世代検査は旧バイナリの誤共存対策。任意の拡張を登録できる DB 管理者に対する認証、コピー先で動く別ホストや独立した旧プロセスの停止証明には使えない。実配備では管理 Host が全入口、実行物、同一物理原資、DB と独立領域の対応、稼働 worker、停止と再起動手順を確認・監視し、旧経路を隔離できる場合だけ専用 reviewer と実行 Policy を接続する。喪失時は起票・経路を止め、再照合まで再開しない。一般構成にはこの Host を追加していない。未実証の配備は R33・R62 と下記 Phase 9 ゲートに残す。

### writer 対応表

S は storage.db の StorageDatabase writer、L は [SqliteDelegationLedger](../../../src/main/java/dev/mikoto2000/rei/storage/SqliteDelegationLedger.java)。共通発行は [PlanShellActivations.reserve](../../../src/main/java/dev/mikoto2000/rei/storage/PlanShellActivations.java) → L の claimHeld → DB commit → 現在性 → op 証跡 → handoff。原資は名前・Backend ごとに分割しない。「旧拒否」は未来版検査と 38 の接続制約で当該 S の旧書込みを拒否する意味。第四列以降の判定は限定構成について示す。

| 経路 | 実装位置 | 変更対象 | writer | 上限検査 | 発行制御 | 所有権 | 旧版の挙動 | 判定 |
|---|---|---|---|---|---|---|---|---|
| Plan HTTP 手動 | PlanShellExecution、PlanReviewWorkflow.execute | Attempt、予約、単発承認、操作 | S・L | 口座、親相当の単発枠、曝露 | 共通発行、修復も各回 | MANAGED、登録、boot | 旧拒否 | 同じ原資を通算 |
| 既存 single | PlanStandingGrants.prepare、GrantBook.select | 申請、版、使用、debit | 承認 DB と S・L | 系列、発火、曝露 | 共通発行 | 元 owner、版、経路 | 旧拒否、旧証跡保留 | 現行 single 維持 |
| Plan HTTP multi | GrantBook.pin、GrantReservations.enforce、L.claim | 固定版、予約、debit、操作 | S・L | 系列、発火、原資、Policy、曝露 | R69・R71 と共通発行 | 同一 installation と原資 | 37 も拒否 | 限定対応 |
| 親 8-A | ParentBoot.guard、ParentActivation.Command、L.forParent | root、受付、slot、親残、採用 | Checkpoint と S | 親と子、系列、原資 | 正規受付から共通発行 | R63・R64、child witness | 旧拒否 | 同じ root を継続 |
| Codex App Server | AppServerSnapshot、L.appHandoff | Attempt、RPC、観測 | S・L | 同じ Plan 登録なら共通原資と曝露 | 共通発行、追加 RPC の現在性 | 選択した Runtime と boot | 旧拒否 | 手動、Grant 非対応 |
| Codex CLI | CodexCliSnapshot、L.requireLiveLease | Attempt、起動意図、JSONL | S・L | 同じ Plan scope を通算 | 共通発行、起動前検査 | 検証済み配備、boot | 旧拒否 | 手動、Grant 非対応 |
| Claude Code | ClaudeCodeSnapshot、L.requireLiveLease | 実行・使用量 | S・L | R55 の anthropic-api-shared。Plan 登録と異なる API 原資 | 共通発行 | API 登録・専用 process | 旧拒否 | 分割なし |
| Copilot | CopilotSnapshot、PlanRouteWitness.bindCopilotPayer | Session、終端、課金観測 | S・L | R43 の GitHub 課金経路、Plan 原資なし | 共通発行、送信前検査 | SDK、登録、単一課金主体 | 旧拒否 | 分割なし |
| Rei Local | ParentActivation、LocalAgentBackend | local_calls、親使用量 | 親 S と Local | R65、親残。管理 Plan の外部発行なし | 親受付と採用 | 正規 child | 旧親更新拒否 | 既存維持 |
| 予算・曝露 | PlanBudgetManagement.handle、L.denyExposureScope | 追加許可、保留、曝露 | S・既存人間決定 | U3 の対象、期限、未確定分 | 新 Attempt のみ再検査 | owner、predecessor | 旧拒否 | 原操作の再送なし |
| Grant 管理 | PlanShellExecution、GrantBook.review / changeLimit / revoke | 審査、申請、上限、失効 | S、本人承認は別 | 管理 maximum と CAS | 管理だけで送信なし | 原資管理者と本人を分離 | 旧拒否 | 取消可 |
| 停止・照合 | PlanAttemptAdministration.apply、PlanSafetyControls.manage | epoch、STOPPED / UNKNOWN | S・L、独立 deny | 新規枠なし | stop / recoverExpired | owner、対象世代 | 旧拒否 | ローカル照合 |
| 後着観測 | FixedSnapshotOperation、L.observeTerminal | 終端・小計、未報告 | S・L | 既存 Operation に一回 | 採用権なし | Attempt、操作、epoch | 旧報告も拒否 | 現行担当で保全 |
| 旧 ExternalAgent | RoutingExternalAgentExecutor.execute、旧 Codex / Claude executor | 旧実行・外部 process | 旧系、S 外もあり | 新枠を共有する証明なし | 旧契約のまま | 旧 owner | 38 単独では止まらない | 同じ原資の共存不可 |
| 旧 Plan route | PlanClient、SqlitePlanDispatchOwnership.requireLegacy | lane、legacy / managed | S、独立 mark | MANAGED と排他 | 旧 claim に移管しない | 既存 lane、installation | 旧 S 拒否 | multi の rollback 拒否 |

認証登録や旧 CLI の実 home を調べて課金主体を推測しない。独立性を確認できない経路の同時利用は有効化対象外。

## R69

### 履歴と現在投影

### どこを照合するか

旧方式の連番と receipt は DB 全体の巻戻しを検出する。ところが同じキーで ceiling や有効版を置換しても内容を比較しなかった。変更不能な履歴への通常 UPDATE は schema 37 から拒否される。部分復元を模したテストでのみ該当する trigger を外し、定義を復帰後に照合した。正規操作の抜け道と混同しない。

現値だけの比較では過去の審査内容、履歴だけの hash では現在の可否を守れない。そこで [GrantProof](../../../src/main/java/dev/mikoto2000/rei/storage/GrantProof.java) と [PlanRouteWitness](../../../src/main/java/dev/mikoto2000/rei/storage/PlanRouteWitness.java) が既存 `grant-<serial>` に `v2:<projection>:<chain>`（ASCII 132 byte）を記録する。各 digest は SHA-256。入力の形式名、列順、行とクエリの境界、UTF-8 の長さ、NULL と空文字を区別する。SQL の順序と列型は現行 schema に固定し、将来列を変更する場合も旧形式と互換性を検証する。ファイルに資格情報や資料本文は複製しない。

| 対象 | 固定する意味 |
|---|---|
| 全 action | 直前の mark（先頭は空）、その時点の投影 digest、serial、scope、receipt、lineage、action、actor、reason、at_ms、evidence。審査時は候補、期待版、fingerprint も含む |
| 審査・上限・本人決定・取消 | books の上限と serial、authorities と旧 grants の現値、purpose・別名・状態・review、有効版を含む versions と対応する application・decision。confirm で申請 run / boot / digest と承認を再照合 |
| multi の予約開始と確定 | reserve / reserved と元 Attempt、call_slots。予約以降の activation、使用した版、scope、所有者、要求・binding digest、OPEN または閉鎖状態。旧発行済み分も通算 |
| multi の claim | reason に Operation、evidence に Attempt。debit、approval 消費、発火、ordinal、payload digest、epoch、intent、操作の状態、外部同時上限と拒否、lane・登録・課金経路・installation |
| 観測と終了 | terminal、usage、adopt、finish、fence、deny、safety-stop で結果・検証参照、既知使用量、STOPPED / UNKNOWN / COMPLETE 等を更新。未報告は NULL を保つ |
| policy | Host の revision と実行上限。初回は審査 evidence にも固定。過去の上限変更で既消費を減らさない |

履歴は serial 順の連続性を確認し、過去分は当時の独立 projection と DB の履歴内容から chain を再計算する。先端だけは SQLite の**現在**の投影も再計算する。全時点の DB を再生成する方式は採らない。`active / pinned` と現在認可、経路有効性、boot、lease、親・本人の承認フェンスは別途必要。`op-*` は対応する scope と Operation の存在を検査する。claim 済み未送信があるため全 Operation に送出 mark があるとは仮定しない。親の `ownership-v1`、旧新経路の managed / legacy / retired、R43・R55 の原資制約も維持する。

### 確定順序と障害

1. 同じ writer 内で既存証跡を検査後、S transaction で履歴と投影を更新する。claim では debit、claim 意図、Operation INSERT、承認消費の順で準備する。
2. 変更後投影を含む mark を独立先へ CREATE_NEW / SYNC で保存・照合する。旧 mark を消去・修復しない。
3. SQLite を commit する。両領域間に分散原子性はない。同期後の rollback で先行した mark、欠落、連番違い、旧形式、内容不一致なら次の発行・採用を拒否する。
4. handoff 直前に現在 Policy、権限、原資、予約、版、lease と経路を再検査する。独立 `op-*` を記録してから transport に渡す。失敗時にも発行可能性と消費は残す。
5. 終端確認・後着使用量は元 Operation と epoch で受領する。停止・失効・証拠追記は壊れた先端を再認証しない。保全用 mark が書けなければ不一致が残る。整合性が戻ったと推測しない。
6. 検証済み成果の採用、複数資料の完了、親への投影・再配送を独立に検査する。結果不明からの再送は行わない。

旧 v1 相当の receipt だけの記録も削除しない。内容を独立して裏付けられない当該原資は保留する。既存 single の通常利用と、旧形式の証跡を含む配備の継承可否を分ける。正規の照合と後継許可は R70 へ引き継ぐ。意図的な全証拠の偽造、カーネル侵害、DB と独立側の完全な同時巻戻し、電断時のファイルシステムの実効耐久性は保証外。

**コスト**　従来も履歴件数に応じたファイル照合が必要だった。現在は検査ごとに同一原資の履歴一巡、既存 op の照合、現在の系列・予約・発行済み行の走査と digest 計算を加える。過去分ごとの投影再構築は行わない。診断で複数系列を列挙する場合や非常停止時には複数回の照合があり、索引のない列は他口座を含む走査にもなり得る。限定件数・ローカルディスクでの設計。履歴の長い配備では writer 保持時間、同期 I/O と一覧遅延を計測してから有効化する。検証を省くキャッシュは置かない。

## R70

### 保留と Phase 9 の移行ゲート

**現行の扱い**　[GrantSchema.migrate](../../../src/main/java/dev/mikoto2000/rei/storage/GrantSchema.java) は schema 36 以前の grants、grant_requests、GRANT 決定の和集合から旧 lineage を残す。旧版で有効だったという投影だけでは各回の許可本文を復元できない。`legacy-…` は照合用の仮 ID であり、業務の同一性を承認した記録ではない。過去の version 行は生成しない。申請に由来する旧 owner・別名を保ち、owner 不明なら空の帰属を他人に割り当てない。

| 不明項目 | 保留理由と解消に必要な証拠 |
|---|---|
| Purpose identity | 固定業務と後継候補の同一性。旧申請、対象、既存用途全体との比較、管理者の根拠 |
| Owner | 正規本人、Project、Session、principal と新旧管理権の対応 |
| Billing scope | 安定した課金主体、認証世代、全経路、独立した発行所有権 |
| 承認 revision | 当時の本文 digest、決定 ID、時刻、失効。欠けた版の推測禁止 |
| Grant debit | Attempt と系列の対応。旧 lifetime 消費を残し残数を複製しない |
| Activation | 元 root、admission と全 slot の帰属。発火ごとの拘束を維持 |
| Operation | claim、epoch、送出、応答の対応。証拠不十分なら発行可能性を残す |
| 未確認曝露 | 外部終端、使用量と停止の独立証拠。不明はゼロにしない |
| 独立 witness | DB 外の世代、連番、内容、発行参照。DB 単独から再発行しない |
| 旧 writer | 全起票者、稼働バイナリ、旧接続・lease、復旧時の排他を実証 |

一系列の保留でも同じ原資なら全 owner・全管理経路の予約と発行に影響する。旧 Attempt の exposure_scope が一意ならその scope を閉じる。複数または不明なら `*` で `plan-%` 全体を閉じる。Plan HTTP と同一原資の App Server・Codex CLI にも及ぶ。別主体の Copilot・Claude、Local へこのワイルドカードを適用しない。同一主体の別名・複数 route の対応が未証明なら配備ごと有効化を保留する。一般利用者の scope 指定で範囲を狭めない。

`grant list` は owner 内だけで `state=LEGACY_UNRESOLVED`、`holdReason`、`holdScope`（BILLING_SCOPE / ALL_PLAN）、`releaseAvailable=false`、別名、旧消費、失効を返す。発火別は `--activation`。既知原資の shared は合計と未確認数、未知原資では UNATTRIBUTED。残枠を推定しない。管理者の `grant compare` は同一 scope と `*` の系列を比較する。元の所有者は保存済み申請の `grant revoke`、`attempt show / stop / reconcile`、`budget usage / exposure` で照合できる範囲を確認する。取消・後着終端の登録でも系列の保留を残す。改名、設定再作成、通常の review / apply、再起動では解除できない。保留解除 CLI は未提供。

### 正規解消の順序

[Phase 9 の正式依頼](../../agent-delegation-phase1/phase1-f/implementation-briefs/phase-09.md)で次を独立に検証する。R11・R33 の継続性、R54 の購読同等性と変更同意、R55 の共有原資、R62 の撤去判定を維持する。

1. 対象原資の新しい起票・発行を全入口で停止する。
2. 旧新 writer、所有実体、発行済み worker と復旧担当を確定する。
3. 同一閉鎖点で全 DB、独立領域、保護記録、資格登録の ID・件数・digest を manifest に残す。
4. 旧 lineage、仮 purpose、別名、設定変更履歴を列挙する。
5. 旧 owner と管理・承認主体の正規の対応を確認する。
6. 実際の課金原資と全 route を特定する。`*` の縮小にも Operation と独立証拠を要する。
7. 旧消費、発火、予約、失効、承認・決定、Operation、UNKNOWN、未報告分、曝露を突合する。
8. 解けない情報と範囲を残し、安全な帰属や残枠を証明できない対象を HOLD にする。
9. 独立の管理者が後継用途の同一性と重複を審査する。
10. 本人が将来の固定版を新しく承認する。過去の発行を遡及承認しない。
11. 元 lineage のまま新しい版を構成する。旧 scope・owner・仮 purpose を上書きせず、旧新対応、審査、根拠、版と manifest を不変の解消 receipt で結ぶ。
12. 累積・発火別消費、失効、旧決定 ID と共有拘束が欠落、二重利用、緩和されていないことを照合する。
13. 版と独立 witness の対応を確定し、片側確定なら閉鎖を維持する。
14. 再起動、DB 側と独立側それぞれの復元、旧 writer 遅延、切り戻しを試験する。新規受付を止めても旧発行権を復活させない。
15. 配備別の有効化判断に合格した範囲でのみ新規発行する。撤去とデータ処分は R62・U4 の別判断に残す。

今回完了したのは保留の診断・維持と上記ゲートの設計。旧配備の解消、移行、解除、撤去はいずれも未実施。

## R71

### 管理操作と実行時上限

初回実装の `GrantManager.maximum` は compare、用途審査、`grant limit` 時に認証した管理者の設定可能値だった。本人決定とは別であり、実行時に使われた値は books.ceiling。管理者のログイン状態と配備全体の現在制約を兼用すると、別担当者の権限や不在で実行枠が変わる。R34 の共有枠、R56 の縮小反映と R58 の独立審査を両立させるため、管理操作の都度の認証は維持し、実行条件を分けた。

| 値 | 正本と効力 |
|---|---|
| maximum | [PlanShellExecution](../../../src/main/java/dev/mikoto2000/rei/delegationplan/PlanShellExecution.java) の reviewer が原資ごとに返す管理操作の認可上限。初回設定、同じ上限での審査、変更を制限。担当者の失効は以後の管理を拒否。既存本人決定を取り消す操作は独立 |
| ceiling | 履歴版の CAS を通った承認済みの通算 Attempt 上限。既存 single の 0 は multi 未導入。multi の上限を 0 に戻す変更なし |
| executionLimit | 管理 Host が原資単位で `publishGrantPolicy(billingScope, revision, maximum)` に渡す現在の強制値。0 なら使用停止。CLI 利用者や審査担当の自由入力にはしない |
| effectiveCeiling | `min(ceiling, executionLimit)`。親予算、Grant 固有の発火・全期間、外部曝露はさらに別の制約。緩和だけで承認枠は増えない |

### 設定と失効

1. 専用 Host で独立領域と全経路の排他を立証する。配備ごとに正規の認証・管理権を調べる `installGrantReviewer` を一度登録し、現在の原資に対して実行 Policy を明示的に公開する。管理者認証だけでは multi を開けない。一般配布の既定は未接続。CLI フラグ、固定試験値、別名で有効化しない。
2. [GrantPolicy](../../../src/main/java/dev/mikoto2000/rei/storage/GrantPolicy.java) は保存先を共有する writer の生存中だけ有効。初回審査から revision を独立証跡付き履歴に含め、以後は最後に記録した正の revision を超える更新だけを受け付ける。Host は初回審査前も永続的な単調版を管理する。DB の過去値から現在値を復元しない。lease 解放で失効し、再起動後は新しい版を要求する。負値、旧版、保存失敗では対象の旧キャッシュへ戻らない。
3. 公開は `DelegationAdministration.changeAuthority` 経由。接続した R64 の `ParentBoot.change` が受付を凍結し、既存 root を保守的に一括停止してから writer に入る。変更中と callback 内の再入を拒否し、新しい人の応答や外部通信を開始排他の中で待たない。Host は現在性の失効前に停止または縮小を同期し、公開処理に入れない場合も新しい受付を閉じる。未通知の外部 IAM 変更を DB から検出する仕組みはない。
4. YAML reload、認証、route、元の本人許可は各々の generation と既存の停止契約に従う。別の原資へ Policy は移さない。上限更新は人間の新しい決定、審査、予約、別 root への移し替えを代行しない。失効した担当者からの compare / review / limit は拒否する。配備の実行許可そのものの失効時は管理者のログアウトだけに依存せず Host が公開上限を 0 にして経路を閉じる。

### 各段階での検査

- 用途審査・選択・本人決定の確定では現在 Policy の存在と版を検査する。準備した計画に残枠を保証しない。`GrantReservations.enforce` が予約と初回以降の全 claim で現在上限を使う。他の Attempt の消費と予約の和が実効上限未満であることを要求し、対象の一件を二重計上しない。
- `reserved=2` を親カウンターより先に記録する。親残の取得後にも既存の整合性と現在 Policy、同じ予約が履歴先端であることを照合して 1 に確定する。途中失敗時は 2 を再取得・返却しない。確定済み予約の再提示も再検査する。
- 承認 8、消費 4、未発行予約 2、現在上限 3 なら超過。消費 4 と予約 2 を維持して両方の claim と別 Grant の追加予約を拒否する。未発行で正規に停止できた 1 のみ集計を外せる。親カウンターは増やさない。緩和 19 でも有効値は 8。
- claim 後に縮小した場合、handoff 直前にも再検査する。未送信を推測して debit や POSSIBLE を解放しない。送信後は観測を継続し、外部停止を推測しない。超過中は同じ Attempt の修復・次の資料群も閉鎖。上限内で他の条件も満たす場合のみ既消費の一件として継続可能。失効・停止した受付を緩和で再開しない。
- `requireLiveLease`、単体成果採用、全資料完了、親の採用・再配送時にも検査する。会計・停止・取消は新しい実行権を要しない。
- owner 限定 `grant list` と管理者 `grant compare` の `currentPolicy` が UNVERIFIED なら有効値を推測しない。CURRENT は原資の Policy と証跡についての表示で、route、個別 Grant や実環境の READY を意味しない。`executionRevision`、`executionLimit`、`effectiveCeiling`、`overLimit`、共有集計で超過とちょうど満枠を区別する。`maximum` と用途の比較資料は管理者側のみ。R23 の JSON と終了コードを維持し、権限・上限不足は 3、未接続は 4、現在性不能は 5、版競合は 6 で扱う。

## R72

### 責務と後続 Caller

| 責務 | 正本と依存方向 |
|---|---|
| 用途審査 | Shell の管理者診断・認可から GrantBook.review へ。比較資料、根拠、期待版を receipt に結ぶ |
| lineage と重複 | GrantBook.record / overlaps / conflict が purpose、所有者、別名、失効済みを含む比較を保持 |
| 申請と承認版 | PlanStandingGrants と既存 Approval が申請・人間決定を扱い、S 内で application / confirm、版追加、取消と旧計画の閉鎖 |
| 一意な候補 | 既存 Policy と PlanStandingGrants が元要求を検査。GrantBook.select / pin / pinned が使用版を固定。権限合成や差替えを許さない |
| 履歴と独立証跡 | GrantBook.stage / seal、GrantProof、PlanRouteWitness。SQLite と独立先の順序を維持 |
| 共有上限 | reviewer、GrantBook.changeLimit、GrantPolicy、GrantReservations。親予算と外部曝露は既存の別台帳 |
| 実行 | PlanShellActivations、SqliteDelegationLedger が予約、claim、送信、終端、停止、採否を所有。GrantWriter は schema と接続の検査に限定 |
| 診断 | GrantBook.list は本人、compare は管理者の読取面。申請のない系列を本人に推測帰属しない |
| Caller | 固有の業務状態、受付 ID、再開条件は起票者に残す。ParentOrigin、root、admission、固定した Grant 使用版で接続する |

今回の抽出は接続世代、内容照合、実行上限に限定した。別 Repository に transaction を移したり、二つ目の Approval、Budget、Run を作ったりしない。Goal の再評価、DAG の兄弟、Scheduler の再配送、Dot の再作成、Workflow の修復は同一業務・元受付・予算を先に照合する。Caller 固有型を GrantBook に渡さず、起票キーを復元できなければ発行しない。これらの機能は未接続。

R35・R38・R50 に従い、複数の実利用箇所で SQL や認可が重複する、一覧のため実行 lock が必要になる、審査と実行が独立に変わる、証跡変更が複数 Repository に波及する場合に該当部分を分離する。同じ writer、transaction、lock 順、失効と復元を維持する試験を先に用意する。
