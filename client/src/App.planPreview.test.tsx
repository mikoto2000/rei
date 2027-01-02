import {
  cleanup,
  render,
  screen,
  waitFor,
  within,
} from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, expect, it, vi } from "vitest";
import { invoke } from "@tauri-apps/api/core";
import { App } from "./App";
import type { Snapshot } from "./entities/models";
import type { Command } from "./tauri/commands";

vi.mock("@tauri-apps/api/core", { spy: true });

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

const unconfigured: Snapshot = {
  servers: [],
  selectedServer: null,
  conversations: [],
  runs: [],
  unlocked: false,
  notifications: false,
};
const configured: Snapshot = {
  ...unconfigured,
  servers: [
    {
      id: "fixture",
      name: "Fixture",
      baseUrl: "https://rei.invalid",
      hasCredential: true,
    },
  ],
  selectedServer: "fixture",
  unlocked: true,
};
const literal = '<img src="https://preview.invalid/image" onerror="alert(1)">';
const url = "https://preview.invalid/label";
const documentText = JSON.stringify({
  schemaVersion: "rei.workflow-plan/v1",
  title: "草稿の確認",
  description: literal,
  steps: [
    {
      id: "review",
      title: "仕様を確認",
      description: "**記号をそのまま表示**",
      dependsOn: ["draft"],
      inputs: [
        {
          id: "copy",
          description: "草稿を読む",
          from: { stepId: "draft", outputId: "text" },
        },
      ],
      assignee: { kind: "team", label: url },
    },
    {
      id: "draft",
      title: "草稿を作る",
      description: "人手で草稿を書く",
      outputs: [{ id: "text", description: "確認用の草稿" }],
    },
  ],
});

it("keeps the selected preview when the unconfigured startup snapshot arrives", async () => {
  const user = userEvent.setup();
  let finishStartup!: (snapshot: Snapshot) => void;
  const snapshot = new Promise<Snapshot>((resolve) => {
    finishStartup = resolve;
  });
  render(
    <App
      call={vi.fn(() => snapshot) as Command}
      subscriptions={{
        runs: async () => () => {},
        connection: async () => () => {},
      }}
    />,
  );
  await user.click(screen.getByRole("button", { name: "手順プレビュー" }));
  finishStartup(unconfigured);
  await screen.findByRole("textbox", { name: "手順書の JSON" });
});

it.each([
  { mode: "unconfigured", snapshot: unconfigured, startup: ["app_snapshot"] },
  {
    mode: "configured",
    snapshot: configured,
    startup: ["app_snapshot", "session_list", "projects_list"],
  },
])(
  "opens, edits, validates and leaves the preview without extra side effects ($mode)",
  async ({ snapshot, startup }) => {
    const user = userEvent.setup();
    const call = vi.fn(async (name: string) => {
      if (name === "app_snapshot") return snapshot;
      if (name === "session_list") return { items: [], nextCursor: null };
      if (name === "projects_list") return [];
      throw new Error(`Unexpected native call: ${name}`);
    });
    const runs = vi.fn(async () => () => {});
    const connection = vi.fn(async () => () => {});
    const fetch = vi.fn();
    vi.stubGlobal("fetch", fetch);
    const openDatabase = vi.fn();
    vi.stubGlobal("indexedDB", { open: openDatabase });
    const xhr = vi.spyOn(XMLHttpRequest.prototype, "open");
    const writes = [
      vi.spyOn(Storage.prototype, "setItem"),
      vi.spyOn(Storage.prototype, "removeItem"),
      vi.spyOn(Storage.prototype, "clear"),
    ];

    render(<App call={call as Command} subscriptions={{ runs, connection }} />);
    const nav = within(screen.getByRole("navigation", { name: "メイン" }));
    await waitFor(() =>
      expect(call.mock.calls.map(([name]) => name).sort()).toEqual(
        [...startup].sort(),
      ),
    );
    await user.click(nav.getByRole("button", { name: "手順プレビュー" }));
    await screen.findByRole("heading", { name: "手順プレビュー" });
    const input = screen.getByRole("textbox", { name: "手順書の JSON" });
    const validate = screen.getByRole("button", { name: "検証してプレビュー" });
    const main = within(screen.getByRole("main"));
    const status = main.getByRole("status");
    const success = "検証に成功しました。工程 2 件を表示しました。";
    expect(status.textContent).toBe("");
    await user.click(input);
    await user.paste(documentText);
    expect(status.textContent).toBe("");
    await user.click(validate);

    expect(main.getByRole("status")).toBe(status);
    expect(status.textContent).toBe(success);
    const preview = screen.getByRole("region", { name: "プレビュー" });
    const view = within(preview);
    expect(
      view.getAllByRole("heading", { level: 3 }).map((h) => h.textContent),
    ).toEqual(["仕様を確認", "草稿を作る"]);
    const review = within(view.getAllByRole("article")[0]);
    expect(review.getByText("**記号をそのまま表示**")).toBeTruthy();
    expect(review.getByText("草稿を読む")).toBeTruthy();
    expect(review.getByText("draft / text")).toBeTruthy();
    expect(review.getByText(url)).toBeTruthy();
    expect(view.getByText("確認用の草稿")).toBeTruthy();
    expect(view.getByText("担当の記載なし")).toBeTruthy();
    expect(view.getByText("依存の記載なし")).toBeTruthy();
    expect(view.getByText(literal)).toBeTruthy();
    expect(preview.querySelector("a, img, strong, script")).toBeNull();

    await user.clear(input);
    expect(screen.queryByRole("region", { name: "プレビュー" })).toBeNull();
    expect(main.getByRole("status")).toBe(status);
    expect(status.textContent).toBe("");
    await user.paste('{"steps":[?]}');
    await user.click(validate);
    expect(screen.getByRole("alert").textContent).toContain("$.steps[0]");
    expect(screen.getByRole("alert").textContent).toContain("1 行 11 列");
    expect(status.textContent).toBe("");
    expect(screen.queryByRole("region", { name: "プレビュー" })).toBeNull();
    await user.clear(input);
    expect(screen.queryByRole("alert")).toBeNull();
    await user.paste(documentText);
    await user.click(validate);
    expect(screen.getByRole("region", { name: "プレビュー" })).toBeTruthy();
    expect(status.textContent).toBe(success);

    await user.click(nav.getByRole("button", { name: /設定/ }));
    await user.click(nav.getByRole("button", { name: "手順プレビュー" }));
    expect(
      (
        screen.getByRole("textbox", {
          name: "手順書の JSON",
        }) as HTMLTextAreaElement
      ).value,
    ).toBe("");
    expect(screen.queryByRole("region", { name: "プレビュー" })).toBeNull();
    expect(main.getByRole("status").textContent).toBe("");
    expect(call.mock.calls.map(([name]) => name).sort()).toEqual(
      [...startup].sort(),
    );
    expect(runs).toHaveBeenCalledTimes(1);
    expect(connection).toHaveBeenCalledTimes(1);
    for (const boundary of [invoke, fetch, xhr, openDatabase, ...writes]) {
      expect(boundary).not.toHaveBeenCalled();
    }
  },
);
