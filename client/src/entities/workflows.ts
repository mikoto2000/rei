export interface WorkflowStepResult {
  stepId: string;
  state: string;
  assigneeKind: string | null;
  assigneeLabel: string | null;
  output: string | null;
  detail: string | null;
  attempts: number;
  startedAt: string | null;
  completedAt: string | null;
  teamRunId: string | null;
  subAgentRunId: string | null;
}
export interface WorkflowDefinition {
  id: string;
  projectId: string;
  sessionId: string | null;
  title: string;
  sourceJson: string;
  status: string;
  createdBy: string;
  createdAt: string;
  updatedAt: string;
  approvedBy: string | null;
  approvedAt: string | null;
}
export interface WorkflowRun {
  id: string;
  definitionId: string;
  projectId: string;
  sessionId: string | null;
  title: string;
  sourceJson: string;
  status: string;
  runId: string;
  ownerRunId: string | null;
  planHash: string | null;
  checkpointJson: string | null;
  attemptCount: number;
  createdAt: string;
  updatedAt: string;
  completedAt: string | null;
  steps: WorkflowStepResult[];
}
