import {
  act,
  cleanup,
  fireEvent,
  render,
  screen,
  within,
} from "@testing-library/react";
import { afterEach, expect, it, vi } from "vitest";
import { App } from "../../App";
import type {
  RunDiagnosticDetail,
  RunDiagnosticState,
} from "../../entities/runDiagnostics";
import type { Command } from "../../tauri/commands";
import type { Events } from "../../tauri/events";

const marker = "DIAGNOSTICS_FIXTURE_SECRET";
const startedAt = "2026-10-06T12:00:00Z";
const state: RunDiagnosticState = {
  projectId: "p",
  sessionId: "session",
  runId: "synthetic",
  status: "RUNNING",
  startedAt,
  completedAt: null,
};
const detail: RunDiagnosticDetail = {
  projectId: state.projectId,
  sessionId: state.sessionId,
  runId: state.runId,
  availability: "AVAILABLE",
  observedAt: "2026-10-06T12:18:00Z",
  run: state,
  stateSource: "LEDGER",
  failureCode: null,
  lastProgress: null,
  phases: [{ type: "TOOL_STARTED", at: startedAt }],
  phasesTruncated: true,
  startObserved: false,
  activity: {
    awaitingLlm: 1,
    receivingLlm: 1,
    processingTools: 2,
    incomplete: true,
  },
  tasks: { completed: 1, pending: 2 },
  timingAvailability: "RECORDED",
  timing: {
    elapsedNanos: 100_000_000,
    incomplete: true,
    summary: {
      workNanos: 110_000_000,
      occupiedNanos: 80_000_000,
      overlapNanos: 25_000_000,
      crossCategoryOverlapNanos: 15_000_000,
      unmeasuredNanos: 20_000_000,
    },
    categories: [{ category: "LLM", spans: 2, occupiedNanos: 50_000_000 }],
  },
  wallElapsedMillis: null,
};
const events: Events = {
  runs: async () => () => {},
  connection: async () => () => {},
};

afterEach(() => {
  cleanup();
});

function fixture(loadDetail: () => Promise<unknown>) {
  let selectedServer = "s";
  const call = vi.fn(async (name: string, args?: Record<string, unknown>) => {
    switch (name) {
      case "app_snapshot":
        return {
          servers: ["s", "other"].map((id) => ({
            id,
            name: id,
            baseUrl: "http://localhost",
            hasCredential: true,
          })),
          selectedServer,
          unlocked: true,
          notifications: false,
          conversations: [],
          runs: [],
        };
      case "server_select":
        selectedServer = String(args?.serverId);
        return;
      case "projects_list":
        return [{ id: "p", name: "fixture project", path: "fixture" }];
      case "session_list":
        return {
          items: [
            {
              sessionId: "session",
              projectId: "p",
              title: "fixture conversation title",
              createdAt: startedAt,
              updatedAt: startedAt,
            },
          ],
          nextCursor: null,
        };
      case "workspace_execute":
        return { items: [] };
      case "run_diagnostic_list":
        return {
          projectId: "p",
          sessionId: args?.sessionId,
          runs: [{ ...state, sessionId: args?.sessionId }],
          truncated: false,
        };
      case "run_diagnostic_detail":
        return loadDetail();
      default:
        throw new Error(name);
    }
  });
  render(<App call={call as Command} subscriptions={events} />);
  return call;
}

async function openDiagnostics() {
  fireEvent.click(await screen.findByRole("button", { name: /実行中の作業/ }));
  fireEvent.click(screen.getByRole("button", { name: "Run 診断" }));
  await screen.findByRole("option", { name: /fixture project/ });
  fireEvent.change(screen.getByLabelText("プロジェクト"), {
    target: { value: "p" },
  });
  await screen.findByRole("option", { name: "session" });
  fireEvent.change(screen.getByLabelText("診断の範囲"), {
    target: { value: "session:session" },
  });
  fireEvent.click(await screen.findByRole("button", { name: /synthetic/ }));
}

it("opens from Active Runs, shows measured overlap and retains saved state after a failed refresh", async () => {
  const loadDetail = vi
    .fn()
    .mockResolvedValueOnce({ ...detail, prompt: marker })
    .mockRejectedValueOnce("ServerUnreachable")
    .mockResolvedValueOnce({ ...detail, availability: "EXPIRED", run: null });
  const call = fixture(loadDetail);
  await openDiagnostics();
  expect(await screen.findByText("会話 SSE")).toBeTruthy();
  expect(screen.getAllByText("未観測")).toHaveLength(2);
  expect(screen.getByText("LLM 応答待ちの可能性 · 1件")).toBeTruthy();
  expect(screen.getByText("ツール処理の開始を観測 · 2件")).toBeTruthy();
  expect(screen.getByText("直近の工程", { exact: false })).toBeTruthy();
  expect(
    within(screen.getByRole("row", { name: /LLM/ })).getByText("2 試行"),
  ).toBeTruthy();
  for (const value of [100, 110, 80, 25, 15, 20])
    expect(screen.getByText(`${value} ms`)).toBeTruthy();
  expect(screen.queryByText(marker)).toBeNull();
  expect(
    within(
      document.querySelector<HTMLElement>(".run-diagnostics")!,
    ).queryByText("fixture conversation title"),
  ).toBeNull();
  fireEvent.click(screen.getByRole("button", { name: "詳細を更新" }));
  expect(
    await screen.findByText(/診断サーバーに接続できません。/),
  ).toBeTruthy();
  expect(screen.getAllByText("作業中")).toHaveLength(2);
  fireEvent.click(screen.getByRole("button", { name: "詳細を更新" }));
  expect(
    await screen.findByText("Run の診断記録は保持期限切れです。"),
  ).toBeTruthy();
  expect(screen.queryByRole("table")).toBeNull();
  expect(
    call.mock.calls
      .filter(([name]) => name.startsWith("run_diagnostic_"))
      .map(([name]) => name),
  ).toEqual([
    "run_diagnostic_list",
    "run_diagnostic_detail",
    "run_diagnostic_detail",
    "run_diagnostic_detail",
  ]);
  expect(
    call.mock.calls.filter(([name]) =>
      [
        "chat_submit",
        "run_cancel",
        "run_subscribe",
        "checkpoint_resume",
      ].includes(name),
    ),
  ).toHaveLength(0);
});

it("renders an uncertain terminal outcome and ambiguous activity without claiming failure or waiting", async () => {
  fixture(async () => ({
    ...detail,
    run: { ...state, status: "UNKNOWN", completedAt: detail.observedAt },
    stateSource: "TERMINAL_EVENT",
    phases: [{ type: "RUN_OUTCOME_UNKNOWN", at: detail.observedAt }],
    activity: {
      awaitingLlm: 0,
      receivingLlm: 0,
      processingTools: 0,
      incomplete: true,
    },
  }));
  await openDiagnostics();
  expect(await screen.findByText("結果不明", { exact: true })).toBeTruthy();
  expect(screen.getByText("実行結果不明の終端通知")).toBeTruthy();
  expect(screen.getByText(/その工程の現在の活動は不明/)).toBeTruthy();
  expect(screen.queryByText("失敗理由")).toBeNull();
  expect(screen.queryByText(/LLM 応答待ちの可能性/)).toBeNull();
});

it("discards a detail received after scope and server changes and stops polling when closed", async () => {
  const startPolling = vi.spyOn(window, "setInterval");
  const stopPolling = vi.spyOn(window, "clearInterval");
  let complete: (value: RunDiagnosticDetail) => void = () => {};
  const call = fixture(
    () =>
      new Promise((resolve) => {
        complete = resolve;
      }),
  );
  await openDiagnostics();
  fireEvent.change(screen.getByLabelText("診断の範囲"), {
    target: { value: "project" },
  });
  await act(async () => complete(detail));
  expect(screen.queryByRole("heading", { name: "Run の詳細" })).toBeNull();
  expect(call).toHaveBeenCalledWith("run_diagnostic_list", {
    serverId: "s",
    projectId: "p",
    sessionId: null,
  });
  fireEvent.change(screen.getByLabelText("診断の範囲"), {
    target: { value: "session:session" },
  });
  fireEvent.click(await screen.findByRole("button", { name: /synthetic/ }));
  fireEvent.change(screen.getByLabelText("選択中のサーバー"), {
    target: { value: "other" },
  });
  await act(async () => complete(detail));
  expect(screen.queryByRole("heading", { name: "Run 診断" })).toBeNull();
  expect(screen.queryByText("LLM 応答待ちの可能性 · 1件")).toBeNull();
  const pollers = startPolling.mock.results.filter(
    (_, index) => startPolling.mock.calls[index][1] === 10_000,
  );
  expect(pollers).toHaveLength(5);
  for (const { value } of pollers)
    expect(stopPolling).toHaveBeenCalledWith(value);
});
