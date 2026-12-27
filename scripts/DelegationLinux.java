import java.io.PrintWriter;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.launcher.EngineFilter;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;
import org.junit.platform.launcher.listeners.SummaryGeneratingListener;

public class DelegationLinux {
  public static void main(String[] args) {
    var request = LauncherDiscoveryRequestBuilder.request()
        .filters(EngineFilter.includeEngines("junit-jupiter"));
    for (String test : java.util.List.of(
        "storage.DirectCutoverTest",
        "subagent.SubAgentManualCommandTest",
        "subagent.SubAgentCommandTest",
        "web.SubAgentControllerTest",
        "subagent.inventory.InventoryTest",
        "fixedreview.ReviewReportTest",
        "implementation.SelectionTest",
        "implementation.AssessmentTest",
        "implementation.ImplementationWorkflowTest",
        "fixedreview.ReviewIdentityTest",
        "subagent.delegation.PlanShellExecutionTest#acceptedReviewProceedsToIndependentImplementationAndMerge",
        "subagent.delegation.PlanShellExecutionTest#stoppingReviewFencesItsApprovedImplementation",
        "subagent.delegation.PlanShellExecutionTest#fixedReview(java.lang.String)",
        "chatgpt.HostToolRequestTest",
        "chatgpt.PlanAppServerRpcTest",
        "chatgpt.ManagedAppServerTurnTest",
        "storage.HostDisclosureTest",
        "subagent.delegation.PlanShellExecutionTest#oneFixedSource(java.lang.String)",
        "subagent.delegation.PlanShellExecutionTest#sourceStops(java.lang.String)",
        "subagent.delegation.PlanShellExecutionTest#sourceReview(java.lang.String)",
        "subagent.delegation.PlanShellExecutionTest#sourceAccounting(java.lang.String)",
        "dot.DotCapacityTest",
        "dot.DotCommandRequestTest",
        "dot.DotCreationReplayTest",
        "dot.DotHumanServiceTest",
        "dot.DotMcpToolsTest",
        "dot.DotParentDelegationTest",
        "dot.DotParentOwnershipTest",
        "dot.DotPersistenceConcurrencyTest",
        "dot.DotPolicyTest",
        "dot.DotRedactionTest",
        "dot.DotRequestRepositoryTest",
        "dot.DotResumeIntegrationTest",
        "dot.DotReviewTest",
        "dot.DotSnapshotRetentionTest",
        "storage.DotMigrationTest",
        "subagent.delegation.PlanShellExecutionTest#goalAndDotShareTheLastSlot",
        "subagent.delegation.PlanShellExecutionTest#dotFixedReview(java.lang.String)",
        "temporal.PersistentAgentSchedulerTest",
        "temporal.ScheduleWriterTest",
        "temporal.AgentScheduleDispatcherTest",
        "temporal.CronScheduleTest",
        "temporal.ScheduleRecoveryTest",
        "temporal.SchedulerToolsTest",
        "subagent.delegation.PlanShellExecutionTest#scheduledPlanPinsApprovedContentAndGrant(java.lang.String)",
        "subagent.SubAgentDagServiceTest",
        "subagent.SubAgentDagSpecTest",
        "subagent.ParallelSubAgentDelegatorTest",
        "subagent.delegation.PlanShellExecutionTest#dagUsesOneManagedGrantAndNoExtraExposure(java.lang.String)",
        "goal.GoalDelegationTest",
        "goal.GoalDelegationReservationsTest",
        "goal.GoalLoopServiceTest",
        "goal.GoalChatGatewayTest",
        "goal.GoalRecoveryTest",
        "goal.GoalBudgetChatIntegrationTest",
        "goal.GoalStageLoopTest",
        "goal.GoalResumeOwnershipTest",
        "goal.GoalWaitIntegrationTest",
        "subagent.delegation.PlanShellExecutionTest#goalAndTimerShareTheLastSlot",
        "subagent.delegation.PlanShellExecutionTest#goalNeedsExplicitSubjectAndOneDebit(java.lang.String)",
        "subagent.delegation.PlanShellExecutionTest#goalReservesOneOrdinalPerGroupAndRepair",
        "subagent.delegation.PlanShellExecutionTest#unmetGoalCanVerifyLaterWithoutAnotherDebit",
        "storage.ParentActivationTest",
        "storage.GrantBookTest",
        "subagent.delegation.PlanShellExecutionTest#twoReviewedPurposesShareManualAndParentCapacity",
        "subagent.delegation.PlanShellExecutionTest#changingProfileAndRecreatingGrantRetainsConsumption",
        "subagent.delegation.LocalStreamUsageTest",
        "subagent.delegation.DelegationAdministrationTest",
        "core.chat.ToolLoopSupportTest",
        "subagent.delegation.DelegationShellIntegrationTest",
        "subagent.delegation.PlanShellExecutionTest#durableParentUsesOriginalOrdinalsAndSingleGrant",
        "subagent.delegation.PlanShellExecutionTest#parentModelCommitsOrderedCommandsBeforePlanTransport",
        "subagent.delegation.PlanShellExecutionTest#parentStopAfterHandoffKeepsDebitAndDoesNotDispatchSibling",
        "subagent.delegation.PlanShellExecutionTest#expiredParentRetainsExactlyTheCommittedPrefix(java.lang.String)",
        "delegationplan.ClaudeCodeEventsTest",
        "externalagent.ClaudeCodeReviewsTest",
        "externalagent.ClaudeImplementationAdapterTest",
        "subagent.delegation.PlanShellExecutionTest#claudeCodeUsesApprovedSessionAndRetainsUncertainUsage(java.lang.String)",
        "subagent.delegation.PlanShellExecutionTest#claudeProfileBindsCredentialAndRefusesPlanRegistration",
        "externalagent.ExternalAgentProcessCleanupTest",
        "externalagent.ProcessAncestryTest",
        "externalagent.OwnedAgentProcessTest",
        "subagent.delegation.PlanShellExecutionTest#spawnedCodexProfileRequiresAnEnvironmentAndFixedSnapshot(java.lang.String)",
        "core.process.BackgroundProcessManagerTest#spawnReturnsImmediatelyAndCapturesOutput",
        "delegationplan.CodexCliProcessTest",
        "delegationplan.CodexCliEventsTest",
        "externalagent.CodexExternalAgentExecutorTest",
        "subagent.delegation.PlanShellExecutionTest#codexCliUsesOnlyItsApprovedProcess(java.lang.String)",
        "delegationplan.CopilotRetentionTest",
        "delegationplan.CopilotSnapshotAccountingTest",
        "copilot.CopilotRuntimeTest",
        "copilot.CopilotManagementTest",
        "subagent.delegation.PlanShellExecutionTest#copilotDisclosure(java.lang.String)",
        "subagent.delegation.PlanShellExecutionTest#copilotContinue(java.lang.String)",
        "subagent.delegation.PlanShellExecutionTest#copilotContinueRetentionFailure(java.lang.String)",
        "subagent.delegation.PlanShellExecutionTest#copilotParent(java.lang.String)",
        "subagent.delegation.PlanShellExecutionTest#copilotImplementation(java.lang.String)",
        "subagent.delegation.PlanShellExecutionTest#copilotDisconnectAfterIdleKeepsEvidenceAndExposure",
        "subagent.delegation.PlanShellExecutionTest#copilotUsesApprovedSnapshotAndRetainsUncertainCharges(java.lang.String)")) {
      String name = "dev.mikoto2000.rei." + test;
      if (name.contains("#")) request.selectors(DiscoverySelectors.selectMethod(name));
      else request.selectors(DiscoverySelectors.selectClass(name));
    }
    var result = new SummaryGeneratingListener();
    LauncherFactory.create().execute(request.build(), result);
    var summary = result.getSummary();
    var output = new PrintWriter(System.out, true);
    summary.printTo(output);
    summary.printFailuresTo(output);
    if (summary.getTestsFoundCount() == 0 || summary.getTotalFailureCount() != 0
        || summary.getTestsSucceededCount() != summary.getTestsFoundCount()) System.exit(1);
  }
}
