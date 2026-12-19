# R88〜R92 検証記録

[判断と状態対応表](review-r88-r92.md)・[初回検証](phase-08-c4-verification.md)

## 基準と再現

開始時と最終検証前の origin/main は b870b673c08601cb9566078e68a388137f9c6cd9。Phase 8-C4 の 4e195e594f2b1f51a93d07d84fb3dd0ba0a38061 は同じ main を祖先とし、ローカルと origin が一致。初回検証 e09cf1f31857ada1df1b9810c914ff271441e912 の後は文書だけ。専用ブランチ codex/agent-delegation-review-r88-r92、Worktree は C:/Users/mikoto/.codex/worktrees/review-r88-r92/rei。

最終実装 SHA は 78d55dafbd99d74596b4e5c063e886a8a4638bfb。[再現コマンド](phase-08-c4-verification.md#再現手順) の旧 JVM 生成、JDK 25、固定した Windows Codex / Copilot、Maven profile、CLI、静的ゲート、writer、Native 設定と WSL2 の手順を再利用する。今回は vc3、vc2、v37、v36 と実行体を初回の検証用領域から複製した。専用 target の classes、test-classes、surefire-reports を退避して再コンパイル。旧版との比較は次の通り。

~~~powershell
.\mvnw.cmd -Pfull '-Dtest=DelegationShellIntegrationTest#dot*,PlanShellExecutionTest#dot*+goalAndDotShareTheLastSlot,Dot*Test,PackageArchitectureTest' test
git diff --check b870b673c08601cb9566078e68a388137f9c6cd9 HEAD
git diff --exit-code 78d55dafbd99d74596b4e5c063e886a8a4638bfb HEAD -- . ':(exclude)docs/**'
git log --reverse --oneline b870b673c08601cb9566078e68a388137f9c6cd9..HEAD
git diff --name-status b870b673c08601cb9566078e68a388137f9c6cd9 HEAD
~~~

## 反例と TDD

追加は DelegationShellIntegrationTest → DotJobFixture の実経路 80 件。実 SQLite、同一設置の別 Connection、制御 clock、キューと Future を使用。プローブは保存前後の失敗・応答消失を注入する。旧版では未実装の注入点まで到達しない場合も Red に含む。既存の停止競合、loopback、直接 SQL の rollback・内容変更も別途照合した。

| 検査 | 追加 | 修正前の失敗 / エラー | 直接確認したこと |
|---|---:|---:|---|
| dotAdmission | 7 | 7 / 0 | POLL 一枠を別接続が確保、満枠・期限・rollback・独立保存後の障害・応答消失。未発行側は root、子受付、提出、モデル呼出し各 0。確定済みの場合のみ checkpoint 1 |
| dotResumeProof | 19 | 13 / 0 | ADMITTED 先行、同数の内容差、別 run、履歴・両 checkpoint、復元、取消、重複、応答消失、入場競合。正常は予約・キュー・READ_ONLY 入場各 1、矛盾時の追加入場 0 |
| dotHumanEvidence | 14 | 7 / 4 | 2 回の部分検証と肯定で 3 版・採用 1・通知 1。過去の部分検証の再提示で 2 版のまま。終端再提示で検証 1・親通知 1。通知失敗・否定復元・別証跡・権限失効・停止 |
| dotOpening | 19 | 9 / 3 | S / C 保存点、owner・request、permit、WAITING・公開・checkpoint、別 Session と再起動。元 request・member・CREATE 各 1、本人停止 1、権限不明時の停止 0、子起動 0 |
| dotContinuity | 6 | 5 / 0 | 取消直後の片側復元、依存の終了・理由・版、Session 交代、head 不一致。確認失敗時の新規検証・再開を拒否 |
| dotBoundary | 3 | 3 / 0 | 依存取消後の起動 0、予定時刻を変えた配送の投入 0、停止後は ADMITTED を保全し入場 0 |
| dotLease | 3 | 3 / 0 | 待機版の別 lease で予約 0。入場前に解放・他者取得すると resumed 0、head の進行 0、別 Run の lease を維持 |
| dotFacts | 6 | 6 / 0 | 肯定・否定通知の監査失敗と C 復元後の新規終端 fact 0。event 差替・早過ぎる依存完了・意図改変で再開 0。fact 挿入前 rollback から同じ通知を補完し NOTIFY 1 |
| dotRouteFence | 3 | 3 / 0 | CREATE 監査 rollback または S 行消失後も同じ依頼と元親からの POLL 新規起票 0、claim 不可。別依頼は可 |

初回の増分 javac は基準版 testCompile の完了前で参照先が未生成だったため、完了後に再実行。基準試験 19 件成功。R89 の最初の修正後、afterEntry で意図的に STARTED に戻した行を末尾で ADMITTED と期待していた。復元状態を保持したことを検査して 19 件成功。事前の既存関連回帰 109 件成功。SpotBugs の EI_EXPOSE_REP2 は checkpoint repository 自体の保持を版照合関数のみに変更し、再解析で Checkstyle・SpotBugs ともに 0 件。既存の除外条件・閾値・Skip は変更していない。

## 独立レビュー後の再検証

061ed514c80693bd6121a410159852aa20a8f69b の初回全体回帰は Windows 10,648 件中成功 10,638、既存 Skip 10、WSL2 888 件と軽量 CLI 224 件成功。独立静的レビューは **NO GO**。同じ revision の lease 交代、依存確定と S 監査の間の障害、S 復元後の POLL 切替、判断の再提示時の不一致を検出した。上表末尾の 12 件を追加してすべて失敗することを確認。配送の排他、入場時の所有権、依存の fact 証明と検証再提示時の照合を修正。増分コンパイル時に不足した LifecycleAccess の委譲も追加した。再実行で 12 件と PackageArchitectureTest が成功。以下は修正後に全体を再実行した結果。

## 全体回帰

Windows では Surefire XML 1,535 ファイル、軽量 CLI 39 ファイルを testcase 単位で集計。WSL2 は Linux 側へ同じコンパイル結果と試験資材を展開して実行した。Skip は Windows のみ。対象は初回 C4 検証と同じ。

| 対象 | 合計 | 成功 | 失敗 | エラー | Skip | 実行時間 | 初回 C4 比 |
|---|---:|---:|---:|---:|---:|---|---|
| Windows x64 Backend | 10,660 | 10,650 | 0 | 0 | 10 | verify 51 分 03 秒 | +80 |
| WSL2 Linux x64 | 900 | 900 | 0 | 0 | 0 | JUnit 15 分 02.728 秒 | +80 |
| 軽量 CLI | 224 | 224 | 0 | 0 | 0 | verify 22.982 秒 | 0 |

既存の 10 Skip は REI_TEST_WSL_CODEX、PlantUML 外部 jar、休日 CSV の未指定各 1、FileWrite 2、ReadingEfficiency 2、StructuredHttp、AnswerGenerationIo、StorageReadReuse の任意 benchmark 7 件。新規 Skip なし。WSL2 の関連試験成功を Windows 上の WSL App Server 起動試験の代わりに計上していない。

| 対象 | 直接照合した内訳。集計に重複あり |
|---|---|
| C4 と A3 | Dot パッケージ 47（MCP 3、既存再開 6、親委譲 6、永続競合 4 を含む）、Dot HTTP 1、Dot migration 3。DelegationShellIntegrationTest 242 中 Dot Local 129。新規 80 は上の九系列 |
| B3 と CX | PlanShellExecutionTest 170 中 Dot HTTP 7、Goal 対 Dot の最終一枠 1。GrantBook 67、ParentActivation 52、SqliteDelegationLedger 14、StorageMigrationCoordinator 27 |
| その他の Caller | Goal パッケージ 224、GoalDelegation 66、DAG 関連 3 クラス 27、Scheduler Local 72、Scheduler Plan 11、temporal 157 中 156 成功、休日 CSV のみ Skip |
| 6 Backend | Local、Plan HTTP、App Server、Copilot、Codex CLI、Claude Code の既存試験を含む全体回帰。Dot の製品試験は Local と loopback Plan HTTP に限定。実推論、実課金、本番 DB を使わない |
| 品質 | Maven package / verify、ArchUnit 関連 7、Spotless 3,580 ファイルで要変更 0（キャッシュ利用）。Checkstyle、SpotBugs と CI 用静的ゲート各 0 件。Native 設定照合 main 292、test 16、commands 39、fields 86、records 15。実 Native バイナリ未検証 |
| writer と復元 | 予定 7 状態で gateway 0、旧 JVM と保持済み statement を拒否。Grant は 36→37 の既知の raw 制約を区別し 36/37→39 で旧 claim・観測・書込み・raw を拒否。Dot 38→39 は旧 repository、MCP、保持済み statement、raw DML を拒否、既存 receipt・review を保全。schema 39 からの追加 migration はない |

四 Caller の判定対象は個別の限定経路。Goal 配下 DAG や複数 member、実配備での同時負荷を含まない。長期性能は [#704](https://github.com/mikoto2000/rei/issues/704)。Phase 8-D、Phase 9 への反映は文書のみ。

## 完了判定

最終実装に対する全体検証後の独立静的再レビューは **GO**。初回の四指摘について lease と拒否後の更新、通知確定前の独立保存、検証の再提示と採用・通知前の双方向照合、元の配送の排他を確認した。R88 の発行権公開、既存 POLL、人間検証、四 Caller、旧 writer の累積差分にも新たな阻害事項なし。

R88〜R91、8-A・8-B と 6 Backend の非回帰、8-C4 と四 Caller は限定提供範囲で PASS。R92 は後続登録済み。Markdown 57 文書の相対リンク 1,103 件（見出し参照 191 件を含む）と git diff --check は問題なし。検証後のコミットは文書のみ。統合は PR と統合後の CI を別に確認する。

実環境 **NOT READY**。同じ Session の本番受付、旧 Host の停止、配送の印を含む実配備での復元、電源断耐性、長期性能は未確認。追加の利用者判断なし。8-D は次の指示から着手可能。

## Git の内訳

開始時の main から今回の最終実装までを古い順に示す。集計と再レビュー結果を記録する文書コミット自身を除く。最終 HEAD は PR 側のコミット一覧で確認できる。

~~~text
ed3dcf6b8 Characterize Dot polling receipt replay and record C4 acceptance plan
5f5e682aa Guard Dot and shared delegation writes against retained schema 38 connections
04681bafb Bind one fixed member to the request transaction and exclude mismatched polling deliveries
7911bdac3 Bind Dot to the waiting checkpoint, one protected parent slot and a dedicated Plan subject
73c64b373 Connect explicit Dot host admission to fixed Local and Plan reviews, verification and parent resumption
06248249a Fence C3 timer writers and probe schema 38 peers, retained DML and restoration
87e753def Race a Dot reservation against the last physical slot and late usage
4315730ba Validate fixed receipts across lost replies and stop at each Dot acceptance boundary
a4397cabd Reconcile the original Dot timer across lost replies and fence checkpoint worker entry
bf0baeaa5 Exercise the last shared slot with competing Goal and Dot reviews
68726cb3c Bind the original Role to the reviewed member and prove side-effect-free rejection before closing a job
dd0043a85 Index payload retention and measure polling against closed Dot history
32822a42f Isolate web polling, preserve owner stop on corrupt results and verify Dot restore boundaries
670996d7a Include Dot, HTTP product review and competing Goal coverage on Linux
1c9215d36 Document fixed Dot delivery, recovery, four caller contracts and review evidence
e09cf1f31 Reject incomplete writer metadata before exercising the pre-guard Scheduler upgrade
4e195e594 Record final C4 verification, initial upgrade failure and regression measurements
6f312fd0a Dot の満枠・rollback を未起動確認後に終了し claim と親版を同時に確定する (R88)
c0a59c08b Dot 再開の timer 履歴・親版・受付版を worker 入場まで内容照合する (R89)
7aa63c426 固定提出の全検証版を独立証跡に結び付け、否定と再判定の再配送を区別する (R90)
f4a191955 Dot 起票の最初の確定から本人照合を可能にし待機と公開を停止フェンスで守る (R91)
d2b5bbf4d 取消済み timer の復元と人間検証中の所有者・依存版の変化を拒否する (R89, R90)
061ed514c Dot 子起動時の依存取消、配送された予定内容、停止後の受付履歴を照合する
bb4759830 Dot の照合・保留条件と四 Caller の限定範囲、運用と長期評価 #704 を記録する (R88〜R92)
5fd903bf2 fix(dot): preserve host delivery exclusion across request rollback
78d55dafb fix(dot): fence resume leases and seal exact notification facts before commit
~~~

### 累積変更ファイル

今回の検証記録を含む 58 ファイル。R88〜R92 の追加 migration は 0 件。累積差分には C4 の schema 38 → 39 を含む。

~~~text
M	docs/agent-delegation-phase1/phase1-f/implementation-briefs/phase-09.md
M	docs/agent-delegation-phase8/README.md
M	docs/agent-delegation-phase8/backend-capability-matrix.md
M	docs/agent-delegation-phase8/cli-and-tool-contract.md
M	docs/agent-delegation-phase8/goal-dag-scheduler-dot-integration.md
M	docs/agent-delegation-phase8/implementation-briefs/phase-08-c4.md
M	docs/agent-delegation-phase8/implementation-briefs/phase-08-d.md
M	docs/agent-delegation-phase8/implementation-progress/README.md
A	docs/agent-delegation-phase8/implementation-progress/phase-08-c4-verification.md
A	docs/agent-delegation-phase8/implementation-progress/phase-08-c4.md
A	docs/agent-delegation-phase8/implementation-progress/review-r88-r92-verification.md
A	docs/agent-delegation-phase8/implementation-progress/review-r88-r92.md
M	docs/agent-delegation-phase8/implementation-roadmap.md
M	docs/agent-delegation-phase8/parent-host-contract.md
M	docs/agent-delegation-phase8/persistence-and-recovery.md
M	docs/agent-delegation-phase8/test-strategy.md
M	docs/dot-polling-delegation.md
M	scripts/DelegationLinux.java
A	scripts/DotWriterProbe.java
A	scripts/dot-writers.py
M	src/main/java/dev/mikoto2000/rei/checkpoint/CheckpointParentOrigin.java
M	src/main/java/dev/mikoto2000/rei/checkpoint/PersistentCheckpointRepository.java
M	src/main/java/dev/mikoto2000/rei/checkpoint/PersistentCheckpointService.java
M	src/main/java/dev/mikoto2000/rei/core/dependency/PersistentDependencyRepository.java
M	src/main/java/dev/mikoto2000/rei/delegationplan/PlanShellExecution.java
M	src/main/java/dev/mikoto2000/rei/delegationplan/PlanStandingGrants.java
M	src/main/java/dev/mikoto2000/rei/dot/DotCommand.java
M	src/main/java/dev/mikoto2000/rei/dot/DotDelegationService.java
A	src/main/java/dev/mikoto2000/rei/dot/DotHost.java
A	src/main/java/dev/mikoto2000/rei/dot/DotJob.java
M	src/main/java/dev/mikoto2000/rei/dot/DotRequestRepository.java
M	src/main/java/dev/mikoto2000/rei/dot/DotResumeService.java
A	src/main/java/dev/mikoto2000/rei/dot/DotResumption.java
A	src/main/java/dev/mikoto2000/rei/dot/DotReviews.java
A	src/main/java/dev/mikoto2000/rei/storage/DotWriter.java
M	src/main/java/dev/mikoto2000/rei/storage/GrantReservations.java
M	src/main/java/dev/mikoto2000/rei/storage/GrantWriter.java
M	src/main/java/dev/mikoto2000/rei/storage/ParentActivation.java
M	src/main/java/dev/mikoto2000/rei/storage/ParentAdmissionProof.java
M	src/main/java/dev/mikoto2000/rei/storage/ParentBoot.java
M	src/main/java/dev/mikoto2000/rei/storage/ParentDiagnostics.java
M	src/main/java/dev/mikoto2000/rei/storage/StorageDatabase.java
M	src/main/java/dev/mikoto2000/rei/storage/StorageMigrationCoordinator.java
M	src/main/java/dev/mikoto2000/rei/subagent/delegation/DelegationAdministration.java
M	src/main/java/dev/mikoto2000/rei/subagent/delegation/ScheduledReview.java
M	src/main/java/dev/mikoto2000/rei/temporal/PersistentAgentScheduler.java
M	src/main/java/dev/mikoto2000/rei/temporal/ScheduleWriter.java
M	src/main/java/dev/mikoto2000/rei/toolcontract/ParentCommands.java
M	src/main/java/dev/mikoto2000/rei/web/DotController.java
M	src/test/java/dev/mikoto2000/rei/core/chat/GoalParentFixture.java
M	src/test/java/dev/mikoto2000/rei/dot/DotCreationReplayTest.java
A	src/test/java/dev/mikoto2000/rei/dot/DotJobFixture.java
M	src/test/java/dev/mikoto2000/rei/dot/DotPersistenceConcurrencyTest.java
M	src/test/java/dev/mikoto2000/rei/storage/DotMigrationTest.java
M	src/test/java/dev/mikoto2000/rei/storage/GrantBookTest.java
M	src/test/java/dev/mikoto2000/rei/subagent/delegation/DelegationShellIntegrationTest.java
M	src/test/java/dev/mikoto2000/rei/subagent/delegation/PlanShellExecutionTest.java
M	src/test/java/dev/mikoto2000/rei/temporal/ScheduleFixture.java
~~~
