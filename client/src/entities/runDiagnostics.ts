import type { Run, RunStatus } from "./models";

export type RunDiagnosticScope = {
  serverId: string;
  projectId: string;
  sessionId: string | null;
};

type Scope = Pick<RunDiagnosticScope, "projectId" | "sessionId">;

export type RunDiagnosticStream = Pick<
  Run,
  "serverId" | "projectId" | "sessionId" | "runId" | "streamState"
>;

export type RunDiagnosticState = Scope & {
  runId: string;
  status: RunStatus;
  startedAt: string | null;
  completedAt: string | null;
};

export type RunDiagnosticList = Scope & {
  runs: RunDiagnosticState[];
  truncated: boolean;
};

type Phase = { type: string; at: string };

export type RunDiagnosticTiming = {
  elapsedNanos: number;
  incomplete: boolean;
  summary: {
    workNanos: number;
    occupiedNanos: number;
    overlapNanos: number;
    crossCategoryOverlapNanos: number;
    unmeasuredNanos: number;
  };
  categories: { category: string; occupiedNanos: number; spans: number }[];
};

export type RunDiagnosticDetail = Scope & {
  runId: string;
  availability: "AVAILABLE" | "EXPIRED";
  observedAt: string;
  run: RunDiagnosticState | null;
  stateSource: "LEDGER" | "TERMINAL_EVENT" | null;
  failureCode: string | null;
  lastProgress: Phase | null;
  phases: Phase[];
  phasesTruncated: boolean;
  startObserved: boolean;
  activity: {
    awaitingLlm: number;
    receivingLlm: number;
    processingTools: number;
    incomplete: boolean;
  } | null;
  tasks: { completed: number; pending: number } | null;
  timingAvailability: "RECORDED" | "DISABLED" | "EXPIRED" | "MISSING" | null;
  timing: RunDiagnosticTiming | null;
  wallElapsedMillis: number | null;
};
