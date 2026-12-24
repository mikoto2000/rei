# Phase 10-D〜F 変更一覧

[最終評価](phase-10-final-assessment.md) · [検証](phase-10-final-verification.md) · [独立判断](phase-10-final-review.md)

`codex/agent-delegation-phase10-def`。基準は `3f684c0c403547fab6904ba91ed8a37bad9bfee3`、全体再検証は `4d8406f040463512f6073520418de183c77e761c`。その後は文書のみ。最後の行はこの一覧自身を記録した提出コミット。完全 SHA は提出時の報告と `git rev-parse HEAD` で特定する。

## コミット（古い順）

|SHA|内容|
|---|---|
|`0567f49b2a7b620acb1159544e358ddefbc5df23`|Phase 10-D〜F の共通境界と独立した進行条件を設計|
|`6b0ece0ce7a4531bfc46e2fd4ac4e3ca6026ca1a`|10-D　追加開示の二操作と独立証跡を Copilot Session にも束縛|
|`cfdea87eaabcea7f15a9e3e8119a03fcafa8cdbd`|10-D　本人が追加承認した一件を元の SDK 要求へ一度だけ応答|
|`b928aad10da4cf883ffde57dc1eff8bcf882ab94`|10-D　制御 stdio で効果別の確定、失効、待機、片側復元を検査|
|`5ea49e00c073c4f0d9219cedc13ec5214bb72408`|Record isolated disclosure evidence and the independent D gate|
|`cb21bc33cefe10e68d6c7d599597bfced8a8f12b`|Bind one isolated SDK continuation to adopted history, a fresh approval and both live fences|
|`6342417d67092c387bbc5f809fb0496b75563560`|Exercise SDK resume, owner drift, stale delivery and cancellation over stdio|
|`67d96da124115b601c6deb4993b850503303346b`|Fence RPC stages and reject reused accounting identities, missing issue marks and tool evidence|
|`aa95aa687954ce938acefe8294f1a006a4dc7cf9`|Admit one isolated Copilot dispatch under the exact managed parent command and grant|
|`d26c7c05a268ec558d391d31304e09709f5390fd`|Verify parent replay, root debit and resume proof failures in isolated sessions|
|`7afae51b38b2e1dad46d7463f86e1a8a156d0bf5`|Document the isolated session and parent boundaries and the independent E decision|
|`55c78ee0788a7f95a6f9968086caafc02e275305`|10-F　提案の承認・発行枠を一度だけ結び、原資と Session の証跡を照合|
|`2e516a2d4fbda481240237e097833a850a07e863`|10-F　固定レビューから一件の Copilot 提案を受け、起点の現在権限を発行直前まで検査|
|`d881e3602043b826aca83a9b6ccd1b29ca63e502`|10-F　実 SDK と合成 Git で停止競合、片側復元、独立評価と個別公開を検証|
|`7e32ed0d3abf5a662ea67871c770cb5381520591`|Record synthetic implementation evidence and the independent F decision|
|`4d8406f040463512f6073520418de183c77e761c`|開示要求と効果の参照を同期し Host 証跡の SQL を固定|
|`6502272bd39ccf75d47fcbfd4e78dd96bcb86b5f`|Phase 10 の要求と台帳証拠、修正前後の全体回帰と品質検証を記録|
|`8d526b71bdedd05f996919cbf152ecf78b573165`|Phase 10 の限定範囲を評価し横断独立判定と Phase 11 の配備条件を記録|
|`HEAD`|Phase 10 の変更一覧と提出時の照合結果を記録|

## 変更ファイル

49件。A は追加、M は変更。基準との差分を `git diff --name-status 3f684c0c403547fab6904ba91ed8a37bad9bfee3 HEAD` で再現できる。実行対象は `git diff --exit-code 4d8406f040463512f6073520418de183c77e761c HEAD -- . ':(exclude)docs/**'` で照合する。

|種別|パス|
|---|---|
|M|[`docs/agent-delegation-phase1/README.md`](../../../docs/agent-delegation-phase1/README.md)|
|M|[`docs/agent-delegation-phase1/implementation-progress/README.md`](../../../docs/agent-delegation-phase1/implementation-progress/README.md)|
|A|[`docs/agent-delegation-phase1/implementation-progress/phase-10-changes.md`](../../../docs/agent-delegation-phase1/implementation-progress/phase-10-changes.md)|
|A|[`docs/agent-delegation-phase1/implementation-progress/phase-10-d.md`](../../../docs/agent-delegation-phase1/implementation-progress/phase-10-d.md)|
|A|[`docs/agent-delegation-phase1/implementation-progress/phase-10-def-design.md`](../../../docs/agent-delegation-phase1/implementation-progress/phase-10-def-design.md)|
|A|[`docs/agent-delegation-phase1/implementation-progress/phase-10-e.md`](../../../docs/agent-delegation-phase1/implementation-progress/phase-10-e.md)|
|A|[`docs/agent-delegation-phase1/implementation-progress/phase-10-evidence.md`](../../../docs/agent-delegation-phase1/implementation-progress/phase-10-evidence.md)|
|A|[`docs/agent-delegation-phase1/implementation-progress/phase-10-f.md`](../../../docs/agent-delegation-phase1/implementation-progress/phase-10-f.md)|
|A|[`docs/agent-delegation-phase1/implementation-progress/phase-10-final-assessment.md`](../../../docs/agent-delegation-phase1/implementation-progress/phase-10-final-assessment.md)|
|A|[`docs/agent-delegation-phase1/implementation-progress/phase-10-final-review.md`](../../../docs/agent-delegation-phase1/implementation-progress/phase-10-final-review.md)|
|A|[`docs/agent-delegation-phase1/implementation-progress/phase-10-final-verification.md`](../../../docs/agent-delegation-phase1/implementation-progress/phase-10-final-verification.md)|
|A|[`docs/agent-delegation-phase1/implementation-progress/phase-10-to-11.md`](../../../docs/agent-delegation-phase1/implementation-progress/phase-10-to-11.md)|
|M|[`docs/agent-delegation-phase1/phase1-f/implementation-briefs/phase-10.md`](../../../docs/agent-delegation-phase1/phase1-f/implementation-briefs/phase-10.md)|
|M|[`docs/agent-delegation-phase1/phase1-f/implementation-briefs/phase-11.md`](../../../docs/agent-delegation-phase1/phase1-f/implementation-briefs/phase-11.md)|
|M|[`docs/agent-delegation-phase1/phase1-f/implementation-roadmap.md`](../../../docs/agent-delegation-phase1/phase1-f/implementation-roadmap.md)|
|M|[`docs/agent-delegation-phase1/phase1-f/live-and-copilot.md`](../../../docs/agent-delegation-phase1/phase1-f/live-and-copilot.md)|
|M|[`scripts/DelegationLinux.java`](../../../scripts/DelegationLinux.java)|
|M|[`src/main/java/dev/mikoto2000/rei/copilot/CopilotDelegation.java`](../../../src/main/java/dev/mikoto2000/rei/copilot/CopilotDelegation.java)|
|A|[`src/main/java/dev/mikoto2000/rei/copilot/CopilotHistory.java`](../../../src/main/java/dev/mikoto2000/rei/copilot/CopilotHistory.java)|
|A|[`src/main/java/dev/mikoto2000/rei/copilot/CopilotSource.java`](../../../src/main/java/dev/mikoto2000/rei/copilot/CopilotSource.java)|
|M|[`src/main/java/dev/mikoto2000/rei/copilot/CopilotTurn.java`](../../../src/main/java/dev/mikoto2000/rei/copilot/CopilotTurn.java)|
|A|[`src/main/java/dev/mikoto2000/rei/delegationplan/CopilotContinuation.java`](../../../src/main/java/dev/mikoto2000/rei/delegationplan/CopilotContinuation.java)|
|M|[`src/main/java/dev/mikoto2000/rei/delegationplan/CopilotSnapshot.java`](../../../src/main/java/dev/mikoto2000/rei/delegationplan/CopilotSnapshot.java)|
|M|[`src/main/java/dev/mikoto2000/rei/delegationplan/FixedSnapshotBackend.java`](../../../src/main/java/dev/mikoto2000/rei/delegationplan/FixedSnapshotBackend.java)|
|M|[`src/main/java/dev/mikoto2000/rei/delegationplan/PlanAttemptAdministration.java`](../../../src/main/java/dev/mikoto2000/rei/delegationplan/PlanAttemptAdministration.java)|
|M|[`src/main/java/dev/mikoto2000/rei/delegationplan/PlanBudgetManagement.java`](../../../src/main/java/dev/mikoto2000/rei/delegationplan/PlanBudgetManagement.java)|
|M|[`src/main/java/dev/mikoto2000/rei/delegationplan/PlanShellExecution.java`](../../../src/main/java/dev/mikoto2000/rei/delegationplan/PlanShellExecution.java)|
|M|[`src/main/java/dev/mikoto2000/rei/delegationplan/PlanStandingGrants.java`](../../../src/main/java/dev/mikoto2000/rei/delegationplan/PlanStandingGrants.java)|
|M|[`src/main/java/dev/mikoto2000/rei/delegationplan/SourceDisclosure.java`](../../../src/main/java/dev/mikoto2000/rei/delegationplan/SourceDisclosure.java)|
|M|[`src/main/java/dev/mikoto2000/rei/fixedreview/ReviewService.java`](../../../src/main/java/dev/mikoto2000/rei/fixedreview/ReviewService.java)|
|M|[`src/main/java/dev/mikoto2000/rei/implementation/ImplementationHost.java`](../../../src/main/java/dev/mikoto2000/rei/implementation/ImplementationHost.java)|
|M|[`src/main/java/dev/mikoto2000/rei/implementation/ImplementationService.java`](../../../src/main/java/dev/mikoto2000/rei/implementation/ImplementationService.java)|
|M|[`src/main/java/dev/mikoto2000/rei/implementation/LocalAttempt.java`](../../../src/main/java/dev/mikoto2000/rei/implementation/LocalAttempt.java)|
|M|[`src/main/java/dev/mikoto2000/rei/storage/GrantReservations.java`](../../../src/main/java/dev/mikoto2000/rei/storage/GrantReservations.java)|
|M|[`src/main/java/dev/mikoto2000/rei/storage/HostDisclosure.java`](../../../src/main/java/dev/mikoto2000/rei/storage/HostDisclosure.java)|
|M|[`src/main/java/dev/mikoto2000/rei/storage/HostReceipts.java`](../../../src/main/java/dev/mikoto2000/rei/storage/HostReceipts.java)|
|M|[`src/main/java/dev/mikoto2000/rei/storage/HostState.java`](../../../src/main/java/dev/mikoto2000/rei/storage/HostState.java)|
|M|[`src/main/java/dev/mikoto2000/rei/storage/ParentActivation.java`](../../../src/main/java/dev/mikoto2000/rei/storage/ParentActivation.java)|
|M|[`src/main/java/dev/mikoto2000/rei/storage/ParentAdmissionProof.java`](../../../src/main/java/dev/mikoto2000/rei/storage/ParentAdmissionProof.java)|
|M|[`src/main/java/dev/mikoto2000/rei/storage/SqliteDelegationLedger.java`](../../../src/main/java/dev/mikoto2000/rei/storage/SqliteDelegationLedger.java)|
|M|[`src/main/java/dev/mikoto2000/rei/subagent/delegation/DelegationConfigLoader.java`](../../../src/main/java/dev/mikoto2000/rei/subagent/delegation/DelegationConfigLoader.java)|
|M|[`src/test/java/dev/mikoto2000/rei/copilot/CopilotFixture.java`](../../../src/test/java/dev/mikoto2000/rei/copilot/CopilotFixture.java)|
|M|[`src/test/java/dev/mikoto2000/rei/copilot/CopilotRuntimePeer.java`](../../../src/test/java/dev/mikoto2000/rei/copilot/CopilotRuntimePeer.java)|
|M|[`src/test/java/dev/mikoto2000/rei/copilot/CopilotRuntimeTest.java`](../../../src/test/java/dev/mikoto2000/rei/copilot/CopilotRuntimeTest.java)|
|M|[`src/test/java/dev/mikoto2000/rei/delegationplan/SourceFixture.java`](../../../src/test/java/dev/mikoto2000/rei/delegationplan/SourceFixture.java)|
|M|[`src/test/java/dev/mikoto2000/rei/fixedreview/ReviewFixture.java`](../../../src/test/java/dev/mikoto2000/rei/fixedreview/ReviewFixture.java)|
|M|[`src/test/java/dev/mikoto2000/rei/implementation/ImplementationWorkflowTest.java`](../../../src/test/java/dev/mikoto2000/rei/implementation/ImplementationWorkflowTest.java)|
|M|[`src/test/java/dev/mikoto2000/rei/subagent/delegation/ParentFixture.java`](../../../src/test/java/dev/mikoto2000/rei/subagent/delegation/ParentFixture.java)|
|M|[`src/test/java/dev/mikoto2000/rei/subagent/delegation/PlanShellExecutionTest.java`](../../../src/test/java/dev/mikoto2000/rei/subagent/delegation/PlanShellExecutionTest.java)|

## 提出時の照合

2026-12-24 の最終 fetch で origin/main は作業基準と一致。製品・試験・検証用 Java の変更は `4d8406f04` まで。提出版と最終検証対象の差分は文書12件。基準以降に変更した文書16件で相対リンク370件、そのうち見出し25件に不一致なし。Phase 10 関連の変更文書内の表12件と保存結果17点も照合した。`git diff --check` は基準からの全差分で問題なし。ローカルの提出ブランチと専用 Worktree を維持し、push、PR、main への統合、実配備は行っていない。
