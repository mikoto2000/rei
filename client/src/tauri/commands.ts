import { invoke } from "@tauri-apps/api/core";
import type { LlmEndpoint, LlmModels } from "../entities/llm";
import type {
  ArtifactPage,
  ArtifactPreview,
  ArtifactSaveReceipt,
  DeliveryArtifact,
} from "../entities/artifacts";
import type { ManagedTask, TaskAction, TaskPage } from "../entities/tasks";
import type {
  RunDiagnosticDetail,
  RunDiagnosticList,
  RunDiagnosticScope,
} from "../entities/runDiagnostics";
import type { WorkflowDefinition, WorkflowRun } from "../entities/workflows";
import type {
  Snapshot,
  Server,
  Project,
  Conversation,
  Run,
  RunMode,
  Connection,
  SessionSummary,
  SessionPage,
  TurnPage,
} from "../entities/models";
type RunArgs = { serverId: string; runId: string };
import type {
  WorkspaceOperation,
  BackgroundOperation,
  WorkspaceResult,
} from "../entities/workspace";
interface Commands {
  workflow_definitions: [
    { serverId: string; projectId: string; sessionId?: string | null },
    WorkflowDefinition[],
  ];
  workflow_propose: [
    {
      serverId: string;
      projectId: string;
      sessionId?: string | null;
      purpose: string;
    },
    WorkflowDefinition,
  ];
  workflow_save: [
    {
      serverId: string;
      projectId: string;
      sessionId?: string | null;
      sourceJson: string;
    },
    WorkflowDefinition,
  ];
  workflow_approve: [
    { serverId: string; id: string; by: string },
    WorkflowDefinition,
  ];
  workflow_reject: [
    { serverId: string; id: string; by: string },
    WorkflowDefinition,
  ];
  workflow_run: [
    { serverId: string; id: string; sessionId?: string | null },
    WorkflowRun,
  ];
  workflow_runs: [
    { serverId: string; projectId: string; sessionId?: string | null },
    WorkflowRun[],
  ];
  workflow_run_get: [{ serverId: string; id: string }, WorkflowRun];
  workflow_retry: [{ serverId: string; id: string }, WorkflowRun];
  workflow_cancel: [{ serverId: string; id: string }, WorkflowRun];
  run_diagnostic_list: [RunDiagnosticScope, RunDiagnosticList];
  run_diagnostic_detail: [
    RunDiagnosticScope & { runId: string },
    RunDiagnosticDetail,
  ];
  llm_endpoints: [{ serverId: string }, LlmEndpoint[]];
  llm_select: [{ serverId: string; endpoint: string }, LlmEndpoint];
  llm_models: [{ serverId: string }, LlmModels];
  llm_select_model: [
    { serverId: string; endpoint: string; model: string },
    LlmModels,
  ];
  artifacts_list: [
    {
      serverId: string;
      projectId?: string | null;
      sessionId?: string | null;
      runId?: string | null;
      limit?: number;
      cursor?: string | null;
    },
    ArtifactPage,
  ];
  artifact_preview: [
    {
      serverId: string;
      projectId: string;
      sessionId: string | null;
      artifactId: string;
    },
    ArtifactPreview,
  ];
  artifact_get: [
    {
      serverId: string;
      projectId: string;
      sessionId: string | null;
      artifactId: string;
    },
    DeliveryArtifact,
  ];
  artifact_save: [
    {
      serverId: string;
      projectId: string;
      sessionId: string | null;
      artifactId: string;
    },
    ArtifactSaveReceipt,
  ];
  tasks_list: [
    {
      serverId: string;
      projectId?: string | null;
      sessionId?: string | null;
      limit?: number;
      cursor?: string | null;
    },
    TaskPage,
  ];
  task_get: [
    {
      serverId: string;
      projectId: string;
      sessionId: string | null;
      taskId: string;
    },
    ManagedTask,
  ];
  task_submit: [
    {
      serverId: string;
      projectId: string;
      sessionId?: string | null;
      message: string;
    },
    ManagedTask,
  ];
  task_control: [
    {
      serverId: string;
      projectId: string;
      sessionId: string | null;
      taskId: string;
      expectedRunId: string | null;
      expectedRevision: number;
      action: TaskAction;
      message?: string;
    },
    ManagedTask,
  ];
  run_input: [RunArgs & { message: string }, null];
  goal_track: [{ serverId: string; projectId: string; goalId: string }, Run];
  schedule_track: [
    { serverId: string; projectId: string; scheduleId: string },
    Run,
  ];
  checkpoint_resume: [
    {
      serverId: string;
      projectId: string;
      taskId: string;
      expectedRevision: number;
    },
    Run,
  ];
  checkpoint_track: [
    { serverId: string; projectId: string; taskId: string },
    Run,
  ];
  workspace_execute: [
    { serverId: string; operation: WorkspaceOperation },
    WorkspaceResult,
  ];
  background_submit: [
    { serverId: string; projectId: string; operation: BackgroundOperation },
    Run,
  ];
  app_snapshot: [undefined, Snapshot];
  vault_unlock: [{ password: string }, void];
  server_list: [undefined, Server[]];
  server_save: [{ id: string | null; name: string; baseUrl: string }, string];
  server_select: [{ serverId: string }, void];
  server_remove: [{ serverId: string }, void];
  server_test: [{ serverId: string }, Connection];
  credential_set: [{ serverId: string; credential: string }, void];
  credential_delete: [{ serverId: string }, void];
  projects_list: [{ serverId: string }, Project[]];
  session_list: [
    {
      serverId: string;
      projectId?: string | null;
      limit?: number;
      cursor?: string | null;
    },
    SessionPage,
  ];
  session_get: [{ serverId: string; sessionId: string }, SessionSummary];
  session_turns: [
    {
      serverId: string;
      sessionId: string;
      limit?: number;
      cursor?: string | null;
    },
    TurnPage,
  ];
  session_open: [{ serverId: string; sessionId: string }, Conversation];
  conversation_list: [undefined, Conversation[]];
  conversation_create: [
    { serverId: string; projectId: string; title: string },
    Conversation,
  ];
  conversation_continue_new: [{ conversationId: string }, Conversation];
  conversation_delete: [{ conversationId: string }, void];
  conversation_select: [{ conversationId: string }, void];
  chat_guidance_targets: [{ conversationId: string }, string[]];
  chat_guidance: [
    {
      conversationId: string;
      runId: string;
      message: string;
      automatic?: boolean;
    },
    void,
  ];
  chat_submit: [
    { conversationId: string; message: string; mode?: RunMode },
    Run,
  ];
  run_get: [RunArgs, Run];
  run_cancel: [RunArgs, void];
  run_subscribe: [RunArgs, void];
  run_unsubscribe: [RunArgs, void];
  run_list_active: [undefined, Run[]];
  notification_settings: [{ enabled: boolean }, boolean];
}
export type Command = <K extends keyof Commands>(
  name: K,
  args: Commands[K][0],
) => Promise<Commands[K][1]>;
export const command: Command = (name, args) => invoke(name, args);
