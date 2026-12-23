import { cleanup, render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, it, expect, vi } from "vitest";
import type { Command } from "../../tauri/commands";
import { GoalControls } from "./GoalControls";
afterEach(cleanup);
it("restores a pending stop after Goal refresh and desktop remount", async () => {
  const pending = {
    ...goal,
    fields: [
      ...goal.fields.filter(([key]) => !key.startsWith("Stop ")),
      ["Stop generation", "2"],
      ["Stop Run", "new"],
      ["Stop request", "00000000-0000-4000-8000-000000000002"],
      ["Stop request generation", "1"],
      ["Stop request Run", "old"],
      ["Stop acceptance", "ACCEPTED"],
      ["Stop result", "PENDING"],
    ],
  };
  const call = vi.fn().mockImplementation((_name, { operation }) =>
    Promise.resolve({
      title: "Goal",
      items: [operation.operation === "goal" ? pending : goal],
    }),
  );
  const panel = (
    <GoalControls
      call={call as Command}
      serverId="s"
      projectId="p"
      onAccepted={vi.fn()}
    />
  );
  const current = render(panel);
  await userEvent.click(
    await screen.findByRole("button", { name: "Goalを確認" }),
  );
  await userEvent.click(screen.getByRole("button", { name: "Goalを更新" }));
  await userEvent.click(
    await screen.findByRole("button", { name: "Goalを確認" }),
  );
  await screen.findByRole("button", { name: "停止要求を照会" });
  current.unmount();
  render(panel);
  await userEvent.click(
    await screen.findByRole("button", { name: "Goalを確認" }),
  );
  await userEvent.click(
    await screen.findByRole("button", { name: "停止要求を照会" }),
  );
  expect(call).toHaveBeenCalledWith("workspace_execute", {
    serverId: "s",
    operation: {
      operation: "goalStopStatus",
      projectId: "p",
      id: "g",
      requestId: "00000000-0000-4000-8000-000000000002",
    },
  });
});

it("keeps the original stop target after a foreign status response and desktop remount", async () => {
  window.localStorage.clear();
  const foreignRequestId = "00000000-0000-4000-8000-000000000003";
  let returnForeignStatus = true;
  let target = [
    ["Stop generation", "1"],
    ["Stop Run", "old"],
  ];
  const call = vi.fn().mockImplementation((_name, { operation }) => {
    if (operation.operation === "goalCancelAt")
      return Promise.reject("ResponseLost");
    if (operation.operation === "goalStopStatus")
      return Promise.resolve({
        title: "Goal stop",
        items: [
          {
            id: "g",
            title: "Goal stop",
            fields: [
              ["Project", "p"],
              [
                "Stop request",
                returnForeignStatus ? foreignRequestId : operation.requestId,
              ],
              [
                "Stop acceptance",
                returnForeignStatus ? "ACCEPTED" : "UNCONFIRMED",
              ],
              [
                "Saved Goal state",
                returnForeignStatus ? "CANCELLED" : "RUNNING",
              ],
              ["Stop result", returnForeignStatus ? "CANCELLED" : "PENDING"],
            ],
          },
        ],
      });
    return Promise.resolve({
      title: "Goal",
      items: [
        {
          ...goal,
          fields: [
            ...goal.fields.filter(([key]) => !key.startsWith("Stop ")),
            ...target,
          ],
        },
      ],
    });
  });
  const panel = (
    <GoalControls
      call={call as Command}
      serverId="s"
      projectId="p"
      onAccepted={vi.fn()}
    />
  );
  const current = render(panel);
  await userEvent.click(
    await screen.findByRole("button", { name: "Goalを確認" }),
  );
  await userEvent.click(
    screen.getByRole("button", { name: "Goalの取消内容を確認" }),
  );
  await userEvent.click(
    screen.getByRole("button", { name: "このGoal操作を実行" }),
  );
  await screen.findByRole("alert");
  const original = call.mock.calls.find(
    ([, args]) => args.operation.operation === "goalCancelAt",
  )?.[1].operation;
  expect(original).toMatchObject({ generation: 1, runId: "old" });
  const savedStop = { ...window.localStorage };
  expect(Object.values(savedStop).join()).toContain(original.requestId);
  current.unmount();
  target = [
    ["Stop generation", "2"],
    ["Stop Run", "new"],
  ];
  const restored = render(panel);
  await userEvent.click(
    await screen.findByRole("button", { name: "Goalを確認" }),
  );
  await userEvent.click(
    await screen.findByRole("button", { name: "停止要求を照会" }),
  );
  expect((await screen.findByRole("alert")).textContent).toContain(
    "サーバーから想定外の応答がありました。",
  );
  expect(screen.queryByText("CANCELLED")).toBeNull();
  expect(screen.queryByText(foreignRequestId)).toBeNull();
  expect(screen.getByText(original.requestId)).not.toBeNull();
  expect({ ...window.localStorage }).toEqual(savedStop);

  restored.unmount();
  returnForeignStatus = false;
  render(panel);
  await userEvent.click(
    await screen.findByRole("button", { name: "Goalを確認" }),
  );
  expect(screen.getByText(original.requestId)).not.toBeNull();
  await userEvent.click(
    await screen.findByRole("button", { name: "停止要求を照会" }),
  );
  await screen.findByText("停止要求 UNCONFIRMED / PENDING");
  expect(call).toHaveBeenCalledWith("workspace_execute", {
    serverId: "s",
    operation: {
      operation: "goalStopStatus",
      projectId: "p",
      id: "g",
      requestId: original.requestId,
    },
  });
  await userEvent.click(
    screen.getByRole("button", { name: "同じ停止要求の再送内容を確認" }),
  );
  await userEvent.click(
    screen.getByRole("button", { name: "このGoal操作を実行" }),
  );
  expect(
    call.mock.calls
      .filter(([, args]) => args.operation.operation === "goalCancelAt")
      .map(([, args]) => args.operation),
  ).toEqual([original, original]);
  window.localStorage.clear();
});

it("shows a rejected stop without restoring it as a pending request", async () => {
  const call = vi.fn().mockImplementation((_name, { operation }) =>
    Promise.resolve({
      title: "Goal",
      items: [
        operation.operation === "goalCancelAt"
          ? {
              id: "g",
              title: "Goal stop",
              fields: [
                ["Project", "p"],
                ["Stop request", operation.requestId],
                ["Stop request generation", String(operation.generation)],
                ["Stop acceptance", "REJECTED"],
                ["Stop result", "PENDING"],
              ],
            }
          : goal,
      ],
    }),
  );
  const panel = (
    <GoalControls
      call={call as Command}
      serverId="reject-fixture"
      projectId="p"
      onAccepted={vi.fn()}
    />
  );
  const current = render(panel);
  await userEvent.click(
    await screen.findByRole("button", { name: "Goalを確認" }),
  );
  await userEvent.click(
    screen.getByRole("button", { name: "Goalの取消内容を確認" }),
  );
  await userEvent.click(
    screen.getByRole("button", { name: "このGoal操作を実行" }),
  );
  await screen.findByText("停止要求 REJECTED", { exact: true });
  expect(screen.queryByRole("button", { name: "停止要求を照会" })).toBeNull();
  current.unmount();
  render(panel);
  await userEvent.click(
    await screen.findByRole("button", { name: "Goalを確認" }),
  );
  await screen.findByRole("button", { name: "Goalの取消内容を確認" });
  expect(screen.queryByRole("button", { name: "停止要求を照会" })).toBeNull();
});

it("attaches the accepted Run through the existing application callback", async () => {
  const accepted = vi.fn();
  const ready = {
    ...goal,
    fields: goal.fields.map(([key, value]) => [
      key,
      key === "Status" ? "READY" : value,
    ]),
  };
  const run = {
    serverId: "s",
    projectId: "p",
    sessionId: "session",
    runId: "goal-run",
  };
  const call = vi.fn().mockImplementation((name, args) =>
    Promise.resolve(
      name === "goal_track"
        ? run
        : {
            title: "Goal",
            items: [args.operation.operation === "goalRun" ? goal : ready],
          },
    ),
  );
  render(
    <GoalControls
      call={call as Command}
      serverId="s"
      projectId="p"
      onAccepted={accepted}
    />,
  );
  await userEvent.click(
    await screen.findByRole("button", { name: "Goalを確認" }),
  );
  await userEvent.click(
    screen.getByRole("button", { name: "Goalの実行内容を確認" }),
  );
  await userEvent.click(
    screen.getByRole("button", { name: "このGoal操作を実行" }),
  );
  await waitFor(() => expect(accepted).toHaveBeenCalledExactlyOnceWith(run));
});
it("ignores late reads from the previously selected Project", async () => {
  let resolveOld!: (value: unknown) => void;
  const call = vi.fn().mockImplementation((_name, args) =>
    args.operation.projectId === "p"
      ? new Promise((resolve) => {
          resolveOld = resolve;
        })
      : Promise.resolve({ title: "Goals", items: [] }),
  );
  const view = render(
    <GoalControls
      call={call as Command}
      serverId="s"
      projectId="p"
      onAccepted={vi.fn()}
    />,
  );
  view.rerender(
    <GoalControls
      call={call as Command}
      serverId="s"
      projectId="other"
      onAccepted={vi.fn()}
    />,
  );
  await screen.findByText("保存されたGoalはありません。");
  resolveOld({ title: "Goals", items: [goal] });
  await waitFor(() =>
    expect(screen.queryByRole("button", { name: "Goalを確認" })).toBeNull(),
  );
});
const goal = {
  id: "g",
  title: "Produce result",
  fields: [
    ["Project", "p"],
    ["Session", "session"],
    ["Status", "RUNNING"],
    ["Run", "old"],
    ["Stop generation", "1"],
    ["Stop Run", "old"],
    ["Criteria", "out.txt digest"],
    ["Runs", "1 / 3"],
    ["LLM calls", "2 / 20"],
  ],
};
it("requires fresh inspection, review and explicit unknown-effect acknowledgement before reconciliation", async () => {
  const call = vi
    .fn()
    .mockImplementation(() =>
      Promise.resolve({ title: "Goal", items: [goal] }),
    );
  render(
    <GoalControls
      call={call as Command}
      serverId="s"
      projectId="p"
      onAccepted={vi.fn()}
    />,
  );
  await userEvent.click(
    await screen.findByRole("button", { name: "Goalを確認" }),
  );
  await userEvent.click(
    screen.getByRole("button", { name: "不確定Runの照合内容を確認" }),
  );
  const confirm = screen.getByRole("button", { name: "このGoal操作を実行" });
  expect((confirm as HTMLButtonElement).disabled).toBe(true);
  expect(
    call.mock.calls.every(
      ([name, args]) =>
        name === "workspace_execute" &&
        !args.operation.operation.includes("Reconcile"),
    ),
  ).toBe(true);
  await userEvent.click(
    screen.getByRole("checkbox", { name: /現在の成果物と履歴を確認/ }),
  );
  await userEvent.click(confirm);
  await waitFor(() =>
    expect(call).toHaveBeenCalledWith("workspace_execute", {
      serverId: "s",
      operation: {
        operation: "goalReconcile",
        projectId: "p",
        id: "g",
        expectedRunId: "old",
        expectedGeneration: 1,
        acknowledgeUncertainSideEffects: true,
      },
    }),
  );
});
it("explicit execution attaches the accepted current Run and never resends after tracking fails", async () => {
  const ready = {
    ...goal,
    fields: goal.fields.map(([key, value]) => [
      key,
      key === "Status" ? "READY" : value,
    ]),
  };
  const call = vi.fn().mockImplementation((name, args) =>
    name === "goal_track"
      ? Promise.reject("RunNotFound")
      : Promise.resolve({
          title: "Goal",
          items: [args.operation.operation === "goalRun" ? goal : ready],
        }),
  );
  render(
    <GoalControls
      call={call as Command}
      serverId="s"
      projectId="p"
      onAccepted={vi.fn()}
    />,
  );
  await userEvent.click(
    await screen.findByRole("button", { name: "Goalを確認" }),
  );
  await userEvent.click(
    screen.getByRole("button", { name: "Goalの実行内容を確認" }),
  );
  await userEvent.click(
    screen.getByRole("button", { name: "このGoal操作を実行" }),
  );
  await screen.findByRole("alert");
  expect(
    call.mock.calls.filter(
      ([, args]) => args.operation?.operation === "goalRun",
    ),
  ).toHaveLength(1);
  expect(
    call.mock.calls.filter(([name]) => name === "goal_track"),
  ).toHaveLength(1);
});
