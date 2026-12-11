# Phase 5 製品接続の作業記録

作業起点は `3bfbe96403d9ff4f18915f13e9589339ac82ad70`。開始時に fetch した main は `ee4020ac10269042baa1a4140d040222a8692321`。Phase 2〜4 の承認済み SHA と最新 main はともに起点の祖先で、前回の検証以降に main の追加差分はない。

## 完了判定

検証対象は `1af54df6406ef9ed0605ea0ec886c787f1b0362b`。専用ブランチは `codex/agent-delegation-phase5-product`。開始・最終検証・提出時の `origin/main` は同じ `ee4020ac10269042baa1a4140d040222a8692321` で、作業基準に含まれる。元の main、他の Worktree、本番データへの変更、push・PR・マージ、後続 Phase の実装は行っていない。

| 判定 | 結果 | 根拠と適用範囲 |
| --- | --- | --- |
| A 製品機能 | PASS | 単一ホスト・固定 Snapshot の Plan HTTP で、手動・恒常許可を持つ親 Run からの実行、分割／修復、採否、復旧・運用を実装した。 |
| B 安全契約 | PASS | 対応構成で、正規承認、呼び出し予約、一回の発行、現在の権限、停止後の採否、DB 復元、結果不明の保全を fixture で検証した。 |
| C リポジトリ回帰・品質 | FAIL | 既存テストに 11 件の失敗があり、全体 Spotless と SpotBugs に既存指摘が残る。 |
| D 実環境有効化 | UNVERIFIED | 実口座、課金経路、推論での請求は未検証。既定無効。 |
| E 後続 Phase | 条件付き | Phase 6・7・10-A は P5 レビューと各実行体の前提確認後。10-B は A の環境確定後、10-C は B と個別の認証・課金証拠取得後。 |

## 着手時の計画

| 対象 | 作業と完了条件 | 依存 |
| --- | --- | --- |
| R25 | 固定計画に対する人間承認、運用 Grant、資料と現在権限の再検査を製品入口で確認する | YAML、Snapshot |
| R26 | ホストの activation と親の枠を同じ発行意図に拘束し、再起動後に観測量と運用枠を照合する | 台帳と既存予算 |
| R27 | 資料の固定、保護された成果・根拠と保持、復元時の発行禁止を確認する | 所有者スコープ |
| R28 | 旧経路の未確定曝露を保持し、新規受付と切り戻しを排他にする | 所有権表 |
| R29 | Shell の状態・停止・照合、後着使用量、追加枠、U3 と通知を障害境界で検証する | 台帳 |
| R30 | 承認済み変換と各段の固定・予約、採否と通信断を検証する | 固定単一推論、R27 |
| R31 | v1、モデル取得、診断、計画・承認後の実行と結果の確認を CLI から通す | metadata は独立、発行は R25〜R28 |
| R32 | 製品 E2E、障害・並行試験、最終実装で全体回帰・品質・Native 設定を検証する | 各製品経路 |

開始時は R25〜R28 に前回の部分実装があり、R29〜R31 の製品接続と今回の R32 は未検証。[前回の結果](phase-05-continuation.md)。

## 製品で使う経路

- 手動では、選択済みの Project と Session で固定の資料・指示・期待値を準備する。人間が確認できる範囲は、固定本文、パス、ダイジェスト、モデル、登録と課金先。送信と採用の双方で、現在のガード、設定版、資格登録、許可、lease を再確認する。
- 親の `delegateTask` は対象エージェントの既定 Profile が `plan-http` の場合、既存の親 Run、`auto-select: true`、管理者の自動委譲設定、同じ Project/Session の人間が承認した `parent-run` grant をすべて必要とする。対象の目的と資料の範囲を照合し、モデルが指定する期待値はホスト内で検証する。親が管理決定を発行したり、エラー後に旧経路へ渡したりする入口はない。
- グループごとに固定 payload を保存する。各 call に承認済みの変換規則と順番を対応させ、既存の引用・成果スキーマ・意味検査を通ったグループを採用する。修復で使える動的入力は同じグループの直前応答のうち最大 8,192 文字。通信が切れた場合は UNKNOWN を残す。グループ間の結論の真偽は未検証として扱う。
- 予約は既存 Run の `sharedLlmReservation()`、手動の `StandaloneSubAgentBudget`、Goal の `GoalDelegationReservations` を使用する。汎用 Run の一回性のない予約 API を呼ぶ前に DB に受付を確定する。途中終了の予約は保守的に消費済みとして扱い、再試行で親枠を再取得しない。Goal の未発行証明つき返却は終了後も可能。上位ワークフローの受付・再開の全面切替は後続の範囲。
- プロファイル単独で実行を有効化しない。既存の `/chatgpt` 資格登録、明示モデル、許可 Role が必要。運用者が別途取得した証拠を `rei.delegation.plan-rollout.routes` の `account / registration / provider-scope / billing-route / evidence-sha256` に固定する。認証・課金・宛先を実口座で確認してから設定する。既定は空。専用資格情報ディレクトリにはデータ領域の外の絶対パスを指定する。単一ホストのローカルファイルシステム、既存 writer fence とインスタンスロックを対象とする。
- スキーマ 31 より前からの保存領域は旧経路の未確定操作の有無を証明できないため、新経路を有効化しない。新規領域でも旧経路が取得済みの subject は引き継がない。`suspend` で受付・後続送信を閉じ、`rollback` は全対象が停止済みまたは採用済みで外部の未確定操作がない場合だけ旧経路へ戻す。切り戻した subject は新規口座として再利用しない。
- 復元時は両 DB から独立した資格情報側の `delegation-witnesses` を維持する。発行直前に同期保存した全 operation ID と DB を照合する。再起動前に作られた計画の直接実行を禁止し、恒常許可は人間が再確認する。運用者が資格情報・証跡・全 DB を一緒に過去へ戻した環境では外部履歴を証明できないため、実口座を再有効化する前に別途照合が必要。
- 保護本文は最大 256 KiB/件、8 MiB・256件/Project、64 MiB・4,096件/保存領域。`prune-snapshots` は選択 Session に未決着 Attempt がなく、起動世代が古く、どこからも参照されない本文のみを一度に最大128件削除する。旧操作の不明使用量と曝露、後着の証拠、消費履歴、通知はこの操作の対象外。通知は同じ ID で再配送する。

結果不明の操作に運用拘束が残っている間、同じ所有者・課金スコープでの通常計画の作成と発行を拒否する。人間が `release-hold` を承認すると通常の受付を再検査できる。元の使用量・曝露は引き続き不明で、外部同時実行枠や予算は個別に判定する。`grant list` では対象許可の有効期限、失効、累積消費と上限を確認できる。

管理対象の Plan HTTP には、資格情報側に保存する独立した停止設定がある。Profile・Account・Project・管理対象全体を停止できる。停止すると該当する稼働中 Attempt をフェンスし、発行の可能性が残る操作は UNKNOWN にする。復帰には `safety show` で表示された revision と有効な現行 YAML が必要で、停止前の計画と許可は復活しない。復元時は `managed-safety.json` を含む資格情報側の証跡を保全する。

恒常許可は確認済み provider subject あたり同時に 1 系統。同じ口座で名前を変えても、その系統の累積消費と未確認曝露を承認時に提示する。最初に確認した Project・Session 以外から同じ口座に別枠を作ることはできない。取消後に再び使う場合は新しい人間承認が必要。旧形式の製品用許可が残る試験的な保存領域は照合待ちとする。

## 利用例

以下の `inspect` は設定に登録した agent ID、`personal-plan` は Profile ID、`docs-review` は恒常許可 ID。ひな形で得た Profile に使用する明示モデルと課金経路を設定し、同じ v1 設定で Role、Policy、Agent を関連付ける。ひな形の `enabled: false` は、運用証拠を得た対象だけで有効にする。次は固定 Snapshot のみを許可する v1 設定例。モデルと課金経路は確認済みの値に置き換える。

```yaml
api-version: rei.delegation/v1
roles:
  - {id: inspect, name: Inspect, system-prompt: "渡された資料をレビューしてください"}
profiles:
  - id: personal-plan
    enabled: true
    type: plan-http
    auth: {method: plan-registration, ref: personal}
    billing-route: replace-with-verified-route
    model: {mode: explicit, id: replace-with-verified-model}
policies:
  - id: docs
    access: {data-mode: fixed-snapshot, paths: [docs/**]}
    approval: {external: per-run}
agents:
  - {id: inspect, role: inspect, policy: docs, backend: {default: personal-plan}}
```

運用者は別途、ホスト設定で `rei.chatgpt-plan.allowed-roles` に対象 Role を指定する。`registration` は既存登録の世代 ID、`provider-scope` はその登録の OAuth subject の UTF-8 SHA-256 に `plan-` を付けた値。証拠の照合は運用者の責任で、設定中のダイジェストの形式だけでプロバイダーによる検証完了とは扱わない。

```text
/subagent backend models --type plan-http --account personal --offline
/subagent backend models --type plan-http --account personal --refresh
/subagent config init profile personal-plan --type plan-http --account personal
/subagent config validate
/subagent config reload
/subagent backend status personal-plan
/subagent backend route activate personal-plan
/subagent plan inspect --profile personal-plan --task review --source docs/a.md --format json
/subagent attempt disclosure <plan> --source source-1 --format json
/approval approve <approval>
/subagent run --plan <plan> --format json
/subagent attempt show <plan> --format json
```

次のコマンドは人間の Shell で実行する。予算・曝露の scope はこの製品経路が作った自分の Attempt ID。変更は対象、理由、単位、量、期限に固定して `/approval` で承認し、同じコマンドを再度実行して適用する。

```text
/subagent grant list
/subagent grant apply docs-review --format json
/approval approve <approval>
/subagent grant apply docs-review
/subagent grant revoke docs-review
/subagent attempt stop <attempt>
/subagent attempt reconcile <attempt>
/subagent budget usage <attempt>
/subagent budget holds <attempt>
/subagent budget exposure <attempt>
/subagent budget release-hold <attempt> --reason "担当者が運用拘束を引き受ける"
/subagent budget add-budget <attempt> --limit 1 --unit llm-calls --until <UTC-instant> --reason "独立した再実行"
/subagent budget add-parallel <attempt> --limit 1 --until <UTC-instant> --reason "未停止の旧操作と重複する可能性を受け入れる"
/subagent attempt run-again <attempt> --format json
/approval approve <new-approval>
/subagent run --plan <new-plan>
/subagent backend route suspend personal-plan
/subagent backend route rollback personal-plan
/subagent safety disable account personal
/subagent safety show --format json
/subagent safety enable account personal --expect <safety-revision>
/subagent config prune-snapshots
```

U3 は前回の不明操作を維持し、すでに採用したグループを除いた独立計画に新しい人間承認と予約を要求する。Strict な外部並列制限がある場合は追加曝露を拒否する。Plan HTTP のリモート停止、状態照会、結果の再取得は未対応であり、CLI の照合はホストの台帳を読む。実使用量が未報告なら合計は `null`、その時点の既知分は別の小計に表示する。

## R25〜R32 の製品側の証跡

| 項目 | 実装と自己レビューで照合した境界 |
| --- | --- |
| R25 承認（PASS） | `ToolPermissionGuard` による資料読み取りと各回の現在権限検査、正規の `/approval`、承認取消と送信の直列化。親は許可済みの目的・資料だけを使い、人間用操作を呼べない。 |
| R26 共有予算（PASS） | 実在する親 Run の共有カウンターで競合する予約、同一 activation の receipt、Goal 終了後の未発行照合を試験。厳格に証明できる呼び出し数を事前予約し、厳格な token ceiling は受付拒否。既知使用量と不明使用量を区別する。 |
| R27 保護保存（PASS） | 承認後に元ファイルを書き換え、HTTP fixture に固定版だけが届くことを確認。成功、採用根拠、停止後の証拠を所有者別に保存する。保護上限・参照つき retention・両 SQLite 復元を検査。 |
| R28 発行所有権（PASS） | 資格登録の subject と課金スコープを固定する。旧状態の曝露を立証できない保存領域は新規受付を閉じる。管理対象口座の発行履歴が復元後の台帳から失われた場合、独立した証跡によって再発行を拒否する。 |
| R29 不明と復旧（PASS） | 停止と後着応答、通信断、通知保存後の配送中断、予算変更の再適用、U3 を fixture で確認。追加承認は元 Attempt の曝露や使用量を変更しない。 |
| R30 多段操作（PASS） | 成功したグループの結果を保持し、不正な既知の応答だけを承認済み回数・範囲内で修復する。各段に独立した claim と固定 payload がある。引用、Role スキーマ、期待値をホスト側で検査し、グループ間の推論は未検証と表示する。 |
| R31 管理（PASS） | v1 の登録、モデル、課金経路を解決する。管理と復旧は人間の Shell を使用する。製品 E2E は YAML・登録・正規承認・SPI・実 HTTP・SQLite・CLI の採否表示を通る。 |
| R32 検証（検証完了・全体ゲート FAIL） | 起点で再現していた Responses の 3 件について、単一 JVM のロガー復元を修正した。全体回帰、CLI、独立品質検査と製品契約を個別に判定する。 |

`PlanShellExecutionTest` の 5 ケースは、単一成功、単一切断、分割とスキーマ修復、分割途中の切断、停止との競合。個々のケースに事前承認拒否、再送拒否、別 DB の復元、親の許可・予算、U3 の確認を含めた。分割しても完了したグループを U3 に再投入しない。開始時の Red は v1 の登録と通常のローカル接続を混同する失敗、復旧の Red は切断時の予算・曝露の失敗を記録した（`target/phase5-initial-red.log`、`target/phase5-budget-red.log`）。

## 最終コードの検証結果

| 検査 | 結果 |
| --- | --- |
| Backend 全体 | 9,951 件のうち成功 9,928、失敗 11、エラー 0、スキップ 12。起点の 9,940 件・失敗 14 件とテスト名単位で比較した。 |
| 失敗分類 | `ActivityIntegrationTest` 1 件、`ResumeOverviewRepositoryTest` 9 件、`PackageArchitectureTest` 1 件はすべて既知。新規の失敗・エラーは 0 件。`ResponsesReasoningReplayTest` の旧失敗 3 件は全体実行でも成功した。 |
| 対象契約・移行・製品 E2E | 166/166 成功。実 HTTP を用いた製品 E2E 5 ケース、Goal 予約、2 worker、再起動とバックアップ、古い DB の拡張再利用・欠損拒否、既存 CLI の確認を含む。 |
| 軽量 CLI | `rei-cli` 218 件、`rei-launcher` 6 件の計 224/224 成功。途中の別 SHA で `DetachedBackendTest` が空の PID ファイルを読み一度失敗し、同じ SHA の再実行と最終実装の両方で成功した。 |
| ArchUnit | `PackageArchitectureTest` は既知の失敗。前回コードの分類 A、B、C（業務／配線）、D、E の診断と今回の 6 ファイルを行単位で比較し、追加・削除ともに 0。 |
| 静的解析 | Checkstyle は 0 件。変更 Java 全 53 ファイルの Spotless は成功。全体 Spotless の書式違反 22 ファイル、SpotBugs の 4 指摘（`AuxiliaryChatRequest` 3、`CheckpointController` 1）は起点から継続。 |
| package / verify | Spring Boot の `target/rei-0.0.1-SNAPSHOT.jar` を生成。全体 `verify` は Spotless で終了コード 1。 |
| Native 静的検証 | 本番・試験の reflection JSON 2 ファイルを解析。対象 46 クラスのバイトコードと CLI の注釈フィールド 68 件を照合し、登録不足 0。環境に `native-image` がなく、Native 実行物のビルドは未実施。 |

最終結果のログは専用 Worktree の `target/phase5-1af54df64-verify.log`、`-contracts.log`、`-terminal.log`、`-checkstyle.log`、`-spotbugs.log`、`-spotless.log`、`-format.log`（後六つも同じ SHA の接頭辞）。実装の修正前に成功した検査は最終集計に含めていない。

## 最終検証の再現

JDK 25、Windows、専用 Worktree のテスト用データ・ログを使用した。Maven は既存のローカルキャッシュからオフラインで実行した。ここでの `maven.repo.local` は `F:/project/rei/.m2/repository`、`REI_DATA_DIR` と `LOG_PATH` はこの Worktree の `target/phase5-test-data`、`target/phase5-test-logs` を指定した。`live` グループを除外し、Plan HTTP はループバック fixture に限定した。全体テストの `failure.ignore` は失敗後の集計を継続するための設定。

```powershell
.\mvnw.cmd -o -Pfull '-Dtest=PlanSseAssemblerTest,PlanHttpOperationTest,ManagedPlanPreparationTest,GoalDelegationReservationsTest,ResponsesAcceptanceApplicationIsolationTest,ResponsesReasoningReplayTest,ProtectedDelegationSnapshotsTest,SqliteDelegationLedgerTest,SqlitePlanDispatchOwnershipTest,DelegationConfigTest,PlanShellExecutionTest,DelegationCommandsTest,*MigrationTest,StoragePageLayoutTest,StorageReferenceProtectionTest' test
.\mvnw.cmd -o '-Pintegration,quality' '-Dmaven.test.failure.ignore=true' '-Dmaven.test.redirectTestOutputToFile=true' verify
.\mvnw.cmd -o -f terminal/pom.xml test
.\mvnw.cmd -o -Pquality checkstyle:check
.\mvnw.cmd -o -Pquality spotbugs:check
.\mvnw.cmd -o -Pquality spotless:check
```

自己レビューで追加した Red は、許可改名で累積 2 件が 0 件に戻るケースと、人間用の停止操作が CLI に存在しないケース。改名前の消費、別 Session、取消後の新規承認、口座停止直後の UNKNOWN、再有効化と後着応答の採否まで製品 E2E で再検証した。`target/phase5-grant-rename-red.log`、`target/phase5-managed-safety-red.log` が修正前。さらに全体試験がスキーマ 31 の再作成と Local CLI 試験の旧引数を検出した。完全な既存拡張の構造・通知トリガーを検証して再利用し、保護記録と旧経路の所有権を保存する。過去のバージョンからの更新時は既存拡張も新規領域として扱わない。欠落した通知トリガーを持つ現行 DB は起動を拒否する。Local の offline モデル取得では追加された Plan account 引数が `null` であることを検証する。

## 製品接続のコミット

- `ef44d994d` docs(delegation): track product admission, recovery and verification work
- `6848cd617` refactor(plan): share the existing role and frozen citation contract
- `a23602a61` feat(delegation): resolve Plan profile metadata through its pinned account
- `ffbea7832` feat(shell): expose scoped Plan discovery, attempt status, stop and reconciliation
- `e91a1a529` fix(goal): reconcile proven unissued slots after their owning run ends
- `873dab294` feat(storage): retain scoped activation quotas, recovery exposure and durable notices
- `f103b246d` feat(plan): dispatch human-approved frozen reviews and independently authorize recovery
- `0d673ef8f` feat(plan): fence each partition and bounded schema repair against the approved workflow
- `5cf352dab` feat(plan): show adopted results and reclaim unreferenced protected content
- `bf3ee05fd` feat: bind standing grant use to reviewed policy and lifetime quota
- `5f1bc66c4` feat: expose human-reviewed grants and scoped Plan rollout controls
- `ca1b3dc64` feat: retain Plan issuance witnesses across SQLite restores
- `784bb20e2` feat: reserve shared Run calls and persist recovery decisions
- `b7bbf0c41` feat: validate frozen expected results and preserve terminal provider evidence
- `899e61b8a` feat: enforce live host policy and expose approved budget controls
- `b3e768608` style: apply project formatting to Phase 5 Java changes
- `33772c9a7` fix(test): restore the root log level after the isolated Responses application
- `7fa685517` fix(storage): keep managed route witnesses outside the restored SQLite data
- `09f3bcc6a` feat: bind standing parent requests to the live Run and its existing budget
- `390696194` fix: serialize Plan policy admissions and address static analysis findings
- `fdfb29543` fix(delegation): enforce unresolved operator holds before ordinary Plan admission
- `3e2855065` fix(grants): preserve provider lifetime consumption across renames and renewed human decisions
- `8dfeabdb6` feat(delegation): fence managed dispatch on durable operator safety controls
- `16d539141` fix(storage): preserve retained Plan tables across historical schema upgrades
- `1af54df64` test(shell): verify the local catalog uses no Plan account

## 後続 Backend に渡す契約

Phase 6 は Phase 5 のレビュー後、対象 App Server 版・handshake を確認してから着手できる。Phase 7 は P4/P5 レビューと Codex・Claude それぞれの実行体・認証・版の棚卸しが条件。Phase 10-A は公式 SDK・配布条件・版を確認して依存／起動 fixture に進める。10-B の管理は A の固定環境、10-C の最小実行は B の登録・能力診断、principal と請求経路の別証拠を必要とする。各 Backend の live 有効化は個別に判定する。今回のブランチは Phase 5 まで。

各 Backend は発行前の operation claim、停止後の証拠受領と採用の分離、他 DB の承認・予約、現在の権限縮小、未確認曝露を保全すること。プロセス型や SDK 型では停止・照会・課金主体・上限の意味が異なるため、この HTTP の証跡から能力を引き継がない。Goal/Scheduler/Dot/DAG に対する自動受付、再開・継続の所有権移行と旧経路撤去は実施していない。

## 独立レビュー追記

製品接続ブランチの `4b73dcfd01388a67eec39dc90de6c19c2415426c` に対する独立レビューは、単一ホスト・固定 Snapshot の Plan HTTP 製品経路について **条件付き PASS**。R33 の既存領域・旧経路利用済み口座の有効化制限と、R34 の確認済み口座につき一系統の恒常許可は、Phase 5 の暫定的な安全制限として受け入れた。対応先はそれぞれ Phase 9 の移行実装と Phase 8 の設計レビューである。R35・R36 を含む判断は[独立レビュー記録](review-r33-r36.md)を参照。
