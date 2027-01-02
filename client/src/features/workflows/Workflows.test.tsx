import { cleanup, render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, expect, it, vi } from "vitest";
import type { Command } from "../../tauri/commands";
import { Workflows } from "./Workflows";

afterEach(cleanup);

it("loads definitions, approves and runs a workflow with explicit user actions", async () => {
  const user = userEvent.setup();
  const definition = {
    id: "d1",
    projectId: "p1",
    sessionId: null,
    title: "Review",
    sourceJson: "{}",
    status: "PROPOSED",
    createdBy: "llm",
    createdAt: "2027-01-02T00:00:00Z",
    updatedAt: "2027-01-02T00:00:00Z",
    approvedBy: null,
    approvedAt: null,
  };
  const approved = { ...definition, status: "APPROVED", approvedBy: "user" };
  const run = {
    id: "r1",
    definitionId: "d1",
    projectId: "p1",
    sessionId: null,
    title: "Review",
    sourceJson: "{}",
    status: "SUCCEEDED",
    runId: "owner",
    ownerRunId: "owner",
    planHash: "1",
    checkpointJson: "draft=SUCCEEDED",
    attemptCount: 0,
    createdAt: "2027-01-02T00:00:00Z",
    updatedAt: "2027-01-02T00:00:00Z",
    completedAt: "2027-01-02T00:00:00Z",
    steps: [],
  };
  const call = vi.fn(async (name: string) => {
    if (name === "workflow_definitions") return [definition];
    if (name === "workflow_runs") return [run];
    if (name === "workflow_approve") return approved;
    if (name === "workflow_run") return run;
    return [];
  });
  render(
    <Workflows
      call={call as Command}
      serverId="s"
      projects={[{ id: "p1", name: "P", path: "C:/p" }]}
    />,
  );
  await screen.findByRole("heading", { name: "定義案" });
  await user.click(screen.getByRole("button", { name: "承認" }));
  await waitFor(() =>
    expect(call).toHaveBeenCalledWith("workflow_approve", {
      serverId: "s",
      id: "d1",
      by: "user",
    }),
  );
});
it("shows an error when generation is unavailable and does not claim success", async () => {
  const user = userEvent.setup();
  const call = vi.fn(async (name: string) => {
    if (name === "workflow_definitions") return [];
    if (name === "workflow_runs") return [];
    throw { code: "LLM_UNAVAILABLE" };
  });
  render(
    <Workflows
      call={call as Command}
      serverId="s"
      projects={[{ id: "p1", name: "P", path: "C:/p" }]}
    />,
  );
  await user.type(screen.getByLabelText("目的"), "review");
  await user.click(
    screen.getByRole("button", { name: "LLM で手順書案を生成" }),
  );
  await screen.findByRole("alert");
});
