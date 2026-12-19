# R63〜R67 の検証と自己レビュー

[対応記録](review-r63-r67.md)と[Host 契約](../parent-host-contract.md)を参照。過去の[初回検証](phase-08-a-verification.md)とは集計を分けた。

## 対象

- 着手時に `git fetch origin --prune`。origin/main は `9b03489773f2cb086d784c41b8b70c06789c2497`（[PR #695](https://github.com/mikoto2000/rei/pull/695)）。レビュー対象のリモートと作業基準は `52d019e9b225d9dd568810b93fafd12b6d2b82c0` で一致。main に対し遅れ 0、先行 14。初回の検証対象 `b625b9c20fda48779679a13128e3bd1720348ea8` との差は文書 6 件だけ。二重適用・main の変更なし。
- 専用ブランチ `codex/agent-delegation-review-r63-r67`。既存 Worktree は読取だけ。修正の区切り、最終検証前に fetch して追加変更なし。提出前の SHA、文書コミットを含む最終 HEAD と行数は提出報告で照合する。
- 最終検証対象 `1ffa593aa4ac51783ccdc8d93a009ed339745487`。この後の提出用変更は docs 内だけ。新規 migration なし。全 DB は試験用。
- Windows 11 x64 build 26300、NTFS、OpenJDK 25+36、JNA 5.19.1、Spring AI 2.1.0。WSL2 Ubuntu 24.04 x86_64、Linux 6.18.58.1、/tmp は ext4、OpenJDK 25.0.5.1。Java の版と OS ごとの実体検査を分けて確認した。

## 修正前と修正後

| 項目 | Red または現行特性 | Green の根拠 |
|---|---|---|
| 基準 | ParentActivationTest、DelegationShellIntegrationTest、ToolLoopSupportTest 計 47 成功 | 初回実装の限定経路を固定 |
| R63 | Windows、Linux とも対象 27 件中 2 件失敗。保持中の両名置換後に別 JVM の boot が成立し、close 後も同内容の新しいペアを受理 | 新規 replacingOwnershipNamesDoesNotTransferTheLiveLock、evenWithMatchingBytesANewPairIsNotTheInstalledOwner、anotherJvmCannotAcquireTheBootLock。独立 JVM は最大 20 秒、二重取得を拒否 |
| R64 | callbacksCannotBorrowAnotherRootOrReplaceTheAuthority と stopProbeAndFailedAuthorityUpdateCannotDispatchOrRevive が失敗 | 再入拒否、変更失敗後も旧 root の step 発行なし。初回修正の関連 46 件成功 |
| R65 | 対象 4 件中 3 件失敗。0 → 5 → 40 → 40 → 80 の末尾が台帳に反映されず、停止後の 5 → 17 でも途中値で確定 | 親経由と明示 bind の両方で一子 80、二子 160。停止後も 17 と不明を保持。関連 67 件成功 |
| 追加の自己レビュー | 子 witness の消失、同じ root の別 authority、初回設定更新中の再入で 10 件中 3 件失敗 | 元 callback 参照、使用時の witness、未登録時の再入を検査。関連 56 件成功。追加の非対応 FS・Local エラー等の 24 件成功 |

これらは途中の試験数。最終集計には加算しない。

- Windows は owner、owner-copy、both の移動を FileSystemException で拒否。identity 単独の移動・差替えは可能で、不整合時は閉鎖。WSL2 は全五パターンで移動可能。both は同内容の B に二つの名前が一致しても別 JVM の取得と元 JVM の callback を拒否した。
- 新規 unrelatedCloseOfSameInodeCannotLeaveAnApparentlyValidAuthority は Linux で別 channel close 後のカーネルロック喪失、Windows で保持継続を検査。doesNotAcceptAnUnverifiedFileSystemProvider は ZIP FS を拒否。replacedIdentityFencesAdoptionButKeepsUsage は installation、世代、ディレクトリと root・子の独立証跡を変更し、変更可能時に採用拒否と後着 14 の保存を確認する。OS が移動を拒否した場合は元の lock を確認する。
- 既存 aMissingOwnershipFileCannotBeReinitializedOverAnInstallation と partialRestoreNeverRecreatesAuthority が再初期化と片側復元、upgradeFrom35BacksUpAndRetainsProtectedSnapshotAndUnresolvedOperation が旧 DB の移行・バックアップ・既存保護資料と未確定操作を検査する。
- R64 の初回登録・交代は新規 DelegationAdministrationTest.initialAuthorityCannotRegisterOrReenterDuringAnUnboundConfigUpdate。既存 authorityChangeFencesRegisteredChildrenBeforePublishingAndPreventsNewRoots が停止確定、handle 取消後の公開、設定変更中の起票拒否を確認する。外側の排他内で別 thread の停止完了を待つ試験は追加していない。
- R65 の新規 LocalStreamUsageTest は最終値、累積、既定 0 と実証済み 0、欠損、不明方式、差分 ID なし、重複、古い値、別系列、不正値、取消、遅着、親転記の応答消失を区別。新規 incompleteStreamRetainsKnownParentCostWithoutCertifyingUsage は実際の Flux 経由で、正常終了でも最終報告欠損なら小計と不明を保持し、エラーなら一購読・80・不明・採用 0 を確認する。二子がそれぞれ 80 のため、同じ使用量を別 child 間で重複排除しない。

## 必須障害試験

全て [ParentActivationTest](../../../src/test/java/dev/mikoto2000/rei/storage/ParentActivationTest.java) に追加。通常のテスト探索に含まれ、旧 Matrix8.java のコンパイルは不要。

| 旧補助試験 | 正式な試験 | 注入と期待する永続状態 |
|---|---|---|
| beforePending | missingPendingWriteCannotMintAReceiptOrReopen | pending 書込先をディレクトリに変え、停止成功なし、receipt 0、登録済み子保持、予約・購読・採用と兄弟 callback 拒否。障害除去後は元 root を閉鎖 |
| enumerate | recoveryUsesTheSameFenceAndOnlyPendingChildren（enumerating） | S の二行目の INSERT を trigger で拒否。列挙 0、停止版 1。再起動で同じ request に二行補完 |
| partial | 同上（delivered） | 一行反映後に例外。PENDING と FENCED 各一行、再起動で残り一行だけを処理。両ケースで新規予約・購読・採用・外部操作 0。FENCED は外部停止の証明にしない |
| lateHandle | lateHandleIsCancelledExactlyOnceWithoutSubscription | admission 登録後に親停止。遅延 handle の取消 1 回、再停止後も同じ。local_calls と採用 0 |
| lostResponse | replayRepairsOnlyCheckpointAfterSavedResponse | C の応答更新を拒否。S 版 1・C 未補記が残り、再配送で SAVED を補完。予約と購読各 1、7 tokens、外部操作・debit 0。再生成 ID、変更 prefix、失効後の投影を拒否 |

## 初回受け入れ条件との対応

| 条件 | 既存試験と補強内容 |
|---|---|
| A1・R57c | PlanShellExecutionTest の parentModelCommitsOrderedCommandsBeforePlanTransport、durableParentUsesOriginalOrdinalsAndSingleGrant で元 root、二つの child・Attempt、予約、debit、Operation、保護検証、採用・応答版 1、独立 op witness を照合。既存手動送信 2 件を除く親送信は 2、合計 68 tokens、POSSIBLE 0。ParentFixture が同一 batch と prefix 再配送、親 ACK 2 を検査。Local は localFromParentModelUsesCheckpointAndSharesFourSlots 等で親 2 + 子 2 の枠、子の予約・購読各 1、外部操作・debit 0 |
| A2・R56a〜c | parentStopAfterHandoffKeepsDebitAndDoesNotDispatchSibling と expiredParentRetainsExactlyTheCommittedPrefix の六段階で元の発行済み prefix、停止後の追加送信なし、採用済み版、証拠と曝露を検査。SqliteDelegationLedgerTest が旧 worker、期限、二重 claim、停止後採用、未確定操作を検査。R56b の不足分は上表 |
| R56d | stopBetweenWorkerAndSubscriptionFencesAdoptionAndLeavesUsageWritable、earlierChildMayReportUsageButCannotAdoptAfterStop。停止後は成果と会計を分ける |
| A3・R57a〜b | lostStepAndPartialBatchCannotBeReplaced、faultAfterChildRegistrationIsNeverASecondCallbackOrReservation、interruptedReservationCannotChargeTheParentAgain、duplicateDeliveryAndTwoChildrenContendForOneParentSlot と上表の補記障害。予約途中、同一枠競合、再送禁止、再起動を照合 |
| R57d | projectionRechecksOriginalAuthorityAndNeverSubstitutesAnotherAnswer、repeatsOnlyIdenticalAdmissionsAndKeepsOwnerScopedReads、ToolLoopSupportTest の durableParentContinuationCannotFallThroughToLegacyDispatch 等。元 ID・入力・owner、停止、所有者限定照会、通常継続への混入を検査 |

## 再現手順

クリーンな Windows checkout で PowerShell、JDK 25、Maven Wrapper、Python 3.11 以上を使用。対象版の [Codex CLI](../../agent-delegation-phase1/implementation-progress/phase-07-a-codex-cli.md) 0.162.1 x64 と [Copilot SDK Runtime](../../agent-delegation-phase1/implementation-progress/phase-10-a-sdk-and-runtime.md) 2.0.12（Runtime 1.0.125）を検証済みの場所に配置する。前者の exe と後者の展開済み native/win32-x64 ディレクトリを次の変数に与える。試験は無認証。実アカウントや本番 DB の設定を与えない。

```powershell
$env:REI_TEST_WINDOWS_CODEX = $verifiedCodexExe
if ((Get-FileHash $verifiedCodexExe).Hash -ne 'dd13bdb162a184fa04039488b234a8258ef9b76f84e926c505d5742b19249a6a') { throw 'Codex hash' }
$tree='bde303c41534a0390cd9d6562d7d85b037f3af651d64832fadd8775f56d716ce'
.\mvnw.cmd '-Pfull,quality' "-Drei.test.copilot.runtime=$verifiedCopilotDirectory" "-Drei.test.copilot.tree=$tree" verify
.\.github\ci\static-analysis-gate.ps1
.\mvnw.cmd -f terminal/pom.xml verify
```

限定再実行と classpath の作成。全体 verify を実行済みなら二行目からでよい。

```powershell
.\mvnw.cmd -Pfull '-Dtest=ParentActivationTest,DelegationShellIntegrationTest,DelegationAdministrationTest,LocalStreamUsageTest,ToolLoopSupportTest,SqliteDelegationLedgerTest,PlanShellExecutionTest#parentModelCommitsOrderedCommandsBeforePlanTransport+parentStopAfterHandoffKeepsDebitAndDoesNotDispatchSibling+durableParentUsesOriginalOrdinalsAndSingleGrant+expiredParentRetainsExactlyTheCommittedPrefix' test
.\mvnw.cmd -Pfull dependency:build-classpath '-Dmdep.outputFile=target/parent-cp.txt'
if (!$env:JAVA_HOME) { throw 'Set JAVA_HOME to the JDK 25 directory' }
$cp="target/classes;"+(Get-Content target/parent-cp.txt -Raw).Trim()
Set-Content target/native.args ('-cp "'+$cp.Replace('\','/')+'"') -Encoding utf8NoBOM
& "$env:JAVA_HOME\bin\java.exe" '@target/native.args' scripts/DelegationNative.java
if ($LASTEXITCODE){throw 'Native metadata'}
```

WSL2 は Ubuntu-24.04、標準の /mnt ドライブ割当て、/usr/bin/java が JDK 25、python3 が 3.11 以上であること。Linux 用 SDK JAR と JUnit Platform Launcher 6.1.3 を Maven Central の正規配布物から取得する。下記は既定の Maven リポジトリの例。ローカルキャッシュが異なる場合はそのパスを wslpath に渡す。

```powershell
.\mvnw.cmd dependency:get '-Dartifact=com.microsoft:copilot-sdk-runtime:2.0.12:jar:linux-x64'
.\mvnw.cmd dependency:get '-Dartifact=org.junit.platform:junit-platform-launcher:6.1.3'
$repo=Join-Path $HOME '.m2/repository'
$artifact=wsl.exe -d Ubuntu-24.04 -- wslpath -a (Join-Path $repo 'com/microsoft/copilot-sdk-runtime/2.0.12/copilot-sdk-runtime-2.0.12-linux-x64.jar')
$launcher=wsl.exe -d Ubuntu-24.04 -- wslpath -a (Join-Path $repo 'org/junit/platform/junit-platform-launcher/6.1.3/junit-platform-launcher-6.1.3.jar')
python scripts/delegation-wsl.py bundle
wsl.exe -d Ubuntu-24.04 -- python3 scripts/delegation-wsl.py linux $artifact $launcher
```

Linux 側の /tmp に classes、test-classes、Fixture、依存 JAR、選択用 Java ソース、SDK を配置し、home と一時領域を分離して Jupiter を実行する。SDK JAR SHA-256 は `8b18fbe9b69a2e635923c212121be0a5446257ea362fdc4211d29542034f5c76`、展開ツリーは `93f92741e22b56c57172fe1d63e3875011fccfe0fa97cd25c20ba4b2d372defd` と照合する。ZIP 自体の SHA はビルド時刻でも変わる。以前の個人用スクリプト、ログ、集計 DB は不要。

## 最終検証

| 2026-12-13 JST | 合計 | 成功 | 失敗 | エラー | Skip |
|---|---:|---:|---:|---:|---:|
| Windows Backend | 10,217 | 10,207 | 0 | 0 | 10 |
| うち製品 Shell | 125 | 125 | 0 | 0 | 0 |
| うち親 Activation | 42 | 42 | 0 | 0 | 0 |
| うち Local 含む Shell 統合 | 5 | 5 | 0 | 0 | 0 |
| うち使用量の系列試験 | 18 | 18 | 0 | 0 | 0 |
| うち管理・権限登録 | 3 | 3 | 0 | 0 | 0 |
| うち ToolLoopSupport | 22 | 22 | 0 | 0 | 0 |
| うち移行 coordinator | 27 | 27 | 0 | 0 | 0 |
| うち SQLite 委譲台帳 | 13 | 13 | 0 | 0 | 0 |
| うちアーキテクチャ検査 | 7 | 7 | 0 | 0 | 0 |
| 軽量 CLI（218 + launcher 6） | 224 | 224 | 0 | 0 | 0 |
| WSL2 Linux x64 関連 Jupiter | 296 | 296 | 0 | 0 | 0 |

- Windows の Skip は WslPlanAppServerProcessTest 1、DocumentRendererProcessTest 1、FileWriteBenchmarkTest 2、ReadingEfficiencyBenchmarkTest 2、StructuredHttpBenchmarkTest 1、AnswerGenerationIoBenchmarkTest 1、StorageReadReuseTest 1、OfficialHolidayCsvTest 1。WSL2 集計とは独立。
- 前の 038c8b706 での全体回帰は 10,216 件、失敗・エラー 0。続く Checkstyle がテストの一括 import を検出した。修正後の静的解析で SpotBugs が authority の null 経路と汎用 RuntimeException の再送出を指摘。非 null の明示、原因付きの確定失敗例外、親の不明維持と再転記防止試験を追加した。68 件と静的解析を先に確認し、上表を最終コードで全て再実行した。中間 WSL2 の 287 件は合算しない。
- 最終コードの Maven package / verify、ArchUnit、Spotless（全 3,554 ファイル、修正対象 0）、Checkstyle、SpotBugs、CI static-analysis-gate は PASS。解析所見は各 0。除外追加なし。Native 用 reflect-config の main 292 / test 16 エントリを読み、38 command 型、71 picocli フィールド、15 関連型を静的照合。実バイナリの動作保証は含まない。
- WSL2 へ渡した classes ZIP の SHA-256 は `c4163551d71f958dd853f650e223a64e5190bbd4dfbd212a2b7924290c2313e1`。確認に使ったログは専用 Worktree の target/release67.log、releaseCLI67.log、releaseLinux67.log。ログと実行物を Git に含めない。

文書検査は 42 ファイル、相対リンク 881 件、見出し参照 90 件、依頼書 9 件でエラー 0。既存のテスト戦略の 44 ケースと対応する参照も照合した。

## 自己レビューと判定

| 項目 | 判定と残る条件 |
|---|---|
| R63・R64 | PASS。Windows NTFS と WSL2 ext4 で現在の実体、別 JVM、同一 JVM 内の追加 close、別 authority、停止中の再入を検証した。所有記録を証明できない旧 installation は閉じる |
| R65 | PASS。一回の購読、系列・完全性、元子への遅着、親への正味増分を突合した。未実証の一意差分や実料金を推定しない |
| R66・R67 | PASS。五障害を通常回帰に組み込み、検証入口をバージョン管理した。Host の正本と 9 件の依頼書を照合。通常配布に有効化 Bean はない |
| R56・R57、Plan HTTP、Rei Local、永続化 | 限定構成で PASS。停止、再配送、親 ACK、単一 Grant、保護結果、S / C と独立領域を維持。通常チャット、/resume、旧入口、既存六 Backend の非回帰は全体回帰で確認した |
| 全体回帰・品質・Phase 8-A | 限定製品経路で PASS。最終独立レビューに提出可能。追加の利用者判断なし。レビュー承認と main 統合後に 8-B へ進める。push、PR、merge、後続実装は未実施 |
| 実環境 | NOT READY。管理 Host の実配備、実接続の発行・停止・retry・会計、権限と実資格・実課金、強制終了・電断、他ホスト・共有 FS、Native、ARM64 / DGX Spark は未検証。実アカウントや本番 DB は利用していない |

既知の限界は[対応記録](review-r63-r67.md)と[Host 契約](../parent-host-contract.md)を参照。権限失効、ロックの喪失、使用量の矛盾を同じ失敗状態に丸めず、発行可否と照会・証拠保全を分離した。

## 変更履歴

基準からこの検証記録を追加する直前までのコミット。この記録自身の SHA は提出報告に記載する。

- `1629c17e2` test: reproduce a second JVM taking over a replaced pair of owner links
- `fb1d3c578` fix(storage): pin the boot lock to the installed file and verify kernel ownership
- `6b4d2a633` fix(storage): restrict parent fence reuse to checked internal continuations
- `d15dde71d` fix(delegation): reconcile Local stream evidence and shared parent usage once
- `bcfd55117` test(storage): reproduce five parent interruption windows and reconcile HTTP witnesses
- `da2e59b3c` fix(storage): bind the original authority and recheck child witnesses at use
- `ddd76fd5d` test(delegation): reconcile partial usage on failed and incomplete Local streams
- `038c8b706` test: make Linux delegation regressions and native metadata checks reproducible
- `19fe6cd11` docs: define the trusted parent Host lifecycle and Local capability evidence
- `e6fb173ff` docs: gate each future caller on original ownership and admission evidence
- `9e44921b2` docs: audit ownership, reentrant paths and Local stream accounting for R63–R66
- `cd7eaff19` test: import only the Mockito methods used by Local stream tests
- `1ffa593aa` fix(delegation): require a bound authority and preserve failed usage confirmation

## 変更ファイル

`src/main/java/dev/mikoto2000/rei/` 以下

- [core/stagnation/RunExecutionContext.java](../../../src/main/java/dev/mikoto2000/rei/core/stagnation/RunExecutionContext.java)
- [llm/OutputLimitRunBudget.java](../../../src/main/java/dev/mikoto2000/rei/llm/OutputLimitRunBudget.java)
- [modeloptions/ModelCallReservation.java](../../../src/main/java/dev/mikoto2000/rei/modeloptions/ModelCallReservation.java)
- [storage/ParentActivation.java](../../../src/main/java/dev/mikoto2000/rei/storage/ParentActivation.java)
- [storage/ParentBoot.java](../../../src/main/java/dev/mikoto2000/rei/storage/ParentBoot.java)
- [storage/ParentDiagnostics.java](../../../src/main/java/dev/mikoto2000/rei/storage/ParentDiagnostics.java)
- [storage/ParentOwnerLock.java](../../../src/main/java/dev/mikoto2000/rei/storage/ParentOwnerLock.java)
- [storage/PlanShellActivations.java](../../../src/main/java/dev/mikoto2000/rei/storage/PlanShellActivations.java)
- [storage/SqliteDelegationLedger.java](../../../src/main/java/dev/mikoto2000/rei/storage/SqliteDelegationLedger.java)
- [subagent/LocalAgentBackend.java](../../../src/main/java/dev/mikoto2000/rei/subagent/LocalAgentBackend.java)
- [subagent/SubAgentRunner.java](../../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentRunner.java)
- [subagent/delegation/AuthorizedRequest.java](../../../src/main/java/dev/mikoto2000/rei/subagent/delegation/AuthorizedRequest.java)
- [subagent/delegation/DelegationAdministration.java](../../../src/main/java/dev/mikoto2000/rei/subagent/delegation/DelegationAdministration.java)
- [subagent/delegation/DelegationService.java](../../../src/main/java/dev/mikoto2000/rei/subagent/delegation/DelegationService.java)
- [subagent/delegation/LocalStreamUsage.java](../../../src/main/java/dev/mikoto2000/rei/subagent/delegation/LocalStreamUsage.java)
- [toolcontract/ParentCommands.java](../../../src/main/java/dev/mikoto2000/rei/toolcontract/ParentCommands.java)

`src/test/java/dev/mikoto2000/rei/` 以下

- [storage/ParentActivationTest.java](../../../src/test/java/dev/mikoto2000/rei/storage/ParentActivationTest.java)
- [subagent/delegation/DelegationAdministrationTest.java](../../../src/test/java/dev/mikoto2000/rei/subagent/delegation/DelegationAdministrationTest.java)
- [subagent/delegation/DelegationShellIntegrationTest.java](../../../src/test/java/dev/mikoto2000/rei/subagent/delegation/DelegationShellIntegrationTest.java)
- [subagent/delegation/LocalStreamUsageTest.java](../../../src/test/java/dev/mikoto2000/rei/subagent/delegation/LocalStreamUsageTest.java)
- [subagent/delegation/PlanShellExecutionTest.java](../../../src/test/java/dev/mikoto2000/rei/subagent/delegation/PlanShellExecutionTest.java)

`scripts/` 以下

- [DelegationLinux.java](../../../scripts/DelegationLinux.java)
- [DelegationNative.java](../../../scripts/DelegationNative.java)
- [delegation-wsl.py](../../../scripts/delegation-wsl.py)

`docs/agent-delegation-phase8/` 以下

- [README.md](../../../docs/agent-delegation-phase8/README.md)
- [backend-capability-matrix.md](../../../docs/agent-delegation-phase8/backend-capability-matrix.md)
- [cli-and-tool-contract.md](../../../docs/agent-delegation-phase8/cli-and-tool-contract.md)
- [goal-dag-scheduler-dot-integration.md](../../../docs/agent-delegation-phase8/goal-dag-scheduler-dot-integration.md)
- [implementation-briefs/phase-08-a.md](../../../docs/agent-delegation-phase8/implementation-briefs/phase-08-a.md)
- [implementation-briefs/phase-08-b.md](../../../docs/agent-delegation-phase8/implementation-briefs/phase-08-b.md)
- [implementation-briefs/phase-08-c1.md](../../../docs/agent-delegation-phase8/implementation-briefs/phase-08-c1.md)
- [implementation-briefs/phase-08-c2.md](../../../docs/agent-delegation-phase8/implementation-briefs/phase-08-c2.md)
- [implementation-briefs/phase-08-c3.md](../../../docs/agent-delegation-phase8/implementation-briefs/phase-08-c3.md)
- [implementation-briefs/phase-08-c4.md](../../../docs/agent-delegation-phase8/implementation-briefs/phase-08-c4.md)
- [implementation-briefs/phase-08-d.md](../../../docs/agent-delegation-phase8/implementation-briefs/phase-08-d.md)
- [implementation-briefs/phase-08-e.md](../../../docs/agent-delegation-phase8/implementation-briefs/phase-08-e.md)
- [implementation-briefs/phase-08-f.md](../../../docs/agent-delegation-phase8/implementation-briefs/phase-08-f.md)
- [implementation-progress/README.md](../../../docs/agent-delegation-phase8/implementation-progress/README.md)
- [implementation-progress/phase-08-a.md](../../../docs/agent-delegation-phase8/implementation-progress/phase-08-a.md)
- [implementation-progress/review-r63-r67-verification.md](../../../docs/agent-delegation-phase8/implementation-progress/review-r63-r67-verification.md)
- [implementation-progress/review-r63-r67.md](../../../docs/agent-delegation-phase8/implementation-progress/review-r63-r67.md)
- [implementation-roadmap.md](../../../docs/agent-delegation-phase8/implementation-roadmap.md)
- [parent-host-contract.md](../../../docs/agent-delegation-phase8/parent-host-contract.md)
- [persistence-and-recovery.md](../../../docs/agent-delegation-phase8/persistence-and-recovery.md)
- [phase-boundaries.md](../../../docs/agent-delegation-phase8/phase-boundaries.md)
- [test-strategy.md](../../../docs/agent-delegation-phase8/test-strategy.md)
- [upper-execution-and-activation.md](../../../docs/agent-delegation-phase8/upper-execution-and-activation.md)
