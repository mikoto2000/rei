import { cleanup, render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, it, expect, vi } from "vitest";
import type { Command } from "../../tauri/commands";
import { Recovery } from "./Recovery";
afterEach(cleanup);
const item = {
  id: "task",
  title: "Expected outcome",
  fields: [
    ["Project", "p"],
    ["Session", "session"],
    ["Run", "old"],
    ["Status", "INTERRUPTED"],
    ["Revision", "3"],
  ],
};
it.each(["HANDOFF_APPROVAL_REQUIRED", "RESTORE_ACCEPTED"])(
  "inspects before explicit resume and labels the accepted route (%s)",
  async (route) => {
    const accepted = vi.fn();
    const openRun = vi.fn();
    const call = vi.fn().mockImplementation((name, args) =>
      name === "checkpoint_resume"
        ? Promise.resolve({
            runId: "new",
            serverId: "s",
            projectId: "p",
            sessionId: "session",
            checkpointRecovery: {
              route,
              reason:
                route === "RESTORE_ACCEPTED"
                  ? "COMPATIBLE_CONNECTION"
                  : "MISSING_CONNECTION_PROOF",
              previousRunId: "old",
              checkpointRevision: 3,
            },
          })
        : Promise.resolve({
            title: "Checkpoint",
            items:
              args.operation.operation === "checkpointInspect"
                ? [
                    {
                      id: "task",
                      title: "Reconciliation",
                      fields: [
                        ["Project", "p"],
                        ["Decision", "CONTINUE"],
                        ["Next", "verify"],
                      ],
                    },
                  ]
                : [item],
          }),
    );
    render(
      <Recovery
        call={call as Command}
        serverId="s"
        projects={[{ id: "p", name: "rei", path: "/project" }]}
        onAccepted={accepted}
        onOpenRun={openRun}
      />,
    );
    await userEvent.click(
      await screen.findByRole("button", { name: "状態を照合" }),
    );
    expect(await screen.findByText("verify")).toBeTruthy();
    expect(call.mock.calls.some(([name]) => name === "checkpoint_resume")).toBe(
      false,
    );
    await userEvent.click(
      screen.getByRole("button", { name: "再開内容を確認" }),
    );
    await userEvent.click(
      screen.getByRole("button", { name: "このTaskを再開" }),
    );
    await waitFor(() =>
      expect(call).toHaveBeenCalledWith("checkpoint_resume", {
        serverId: "s",
        projectId: "p",
        taskId: "task",
        expectedRevision: 3,
      }),
    );
    expect(accepted).toHaveBeenCalled();
    if (route === "RESTORE_ACCEPTED") {
      expect(
        await screen.findByText(/再開する要求を受け付けました/),
      ).toBeTruthy();
      expect(screen.queryByText(/復元しました/)).toBeNull();
    } else {
      expect(
        await screen.findByText(/保存時の接続を確認できませんでした/),
      ).toBeTruthy();
      expect(screen.getByText(/送信する前に承認が必要です/)).toBeTruthy();
    }
    await userEvent.click(
      await screen.findByRole("button", { name: "再開した作業を開く" }),
    );
    expect(openRun).toHaveBeenCalledWith(
      expect.objectContaining({ runId: "new", sessionId: "session" }),
    );
  },
);
it("does not resume a blocked checkpoint", async () => {
  const call = vi.fn().mockImplementation((_name, args) =>
    Promise.resolve({
      title: "Checkpoint",
      items:
        args.operation.operation === "checkpointInspect"
          ? [
              {
                id: "task",
                title: "Reconciliation",
                fields: [
                  ["Project", "p"],
                  ["Decision", "BLOCKED"],
                  ["Blockers", "Task already executing"],
                ],
              },
            ]
          : [item],
    }),
  );
  render(
    <Recovery
      call={call as Command}
      serverId="s"
      projects={[{ id: "p", name: "rei", path: "/project" }]}
      onAccepted={vi.fn()}
    />,
  );
  await userEvent.click(
    await screen.findByRole("button", { name: "状態を照合" }),
  );
  expect(await screen.findByText("Task already executing")).toBeTruthy();
  expect(screen.queryByRole("button", { name: "再開内容を確認" })).toBeNull();
});
