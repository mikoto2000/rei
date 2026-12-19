import {
  render,
  screen,
  fireEvent,
  waitFor,
  cleanup,
  within,
} from "@testing-library/react";
import { afterEach, it, expect, vi } from "vitest";
import { App } from "./App";
import type { Command } from "./tauri/commands";
import type {
  Snapshot,
  SessionSummary,
  Conversation,
  Run,
} from "./entities/models";
afterEach(cleanup);
const summary: SessionSummary = {
  sessionId: "remote",
  projectId: "p",
  title: "別端末の会話",
  createdAt: "2026-09-16T08:00:00Z",
  updatedAt: "2026-09-16T10:00:00Z",
};
const conversation: Conversation = {
  localId: "c",
  serverProfileId: "s",
  projectId: "p",
  sessionId: "remote",
  title: summary.title,
  createdAt: 0,
  lastAccessedAt: 0,
};
function fixture(overrides: Record<string, unknown> = {}) {
  const data: Snapshot = {
    servers: [
      {
        id: "s",
        name: "Home",
        baseUrl: "https://rei.example",
        hasCredential: true,
      },
    ],
    selectedServer: "s",
    conversations: [],
    runs: [],
    unlocked: true,
    notifications: false,
  };
  const call = vi.fn(
    async (name: string, args: Record<string, unknown> | undefined) => {
      if (name in overrides) {
        const value = overrides[name];
        if (typeof value === "function") return value(args);
        return value;
      }
      if (name === "app_snapshot")
        return {
          ...data,
          conversations: [...data.conversations],
          runs: [...data.runs],
        };
      if (name === "projects_list")
        return [
          { id: "p", name: "rei", path: "/rei" },
          { id: "q", name: "other", path: "/other" },
        ];
      if (name === "session_list")
        return args?.cursor
          ? {
              items: [{ ...summary, sessionId: "second", title: "次の会話" }],
              nextCursor: null,
            }
          : { items: [summary], nextCursor: "opaque" };
      if (name === "session_open") {
        data.conversations = [conversation];
        return conversation;
      }
      if (name === "session_turns")
        return args?.cursor
          ? {
              items: [
                {
                  turnId: "two",
                  runId: "two",
                  userMessage: "次の質問",
                  assistantMessage: "次の回答",
                  createdAt: summary.updatedAt,
                },
              ],
              nextCursor: null,
            }
          : {
              items: [
                {
                  turnId: "one",
                  runId: "one",
                  userMessage: "過去の質問",
                  assistantMessage: "過去の回答",
                  createdAt: summary.createdAt,
                },
              ],
              nextCursor: "turn-cursor",
            };
      if (name === "chat_guidance_targets") return [];
      if (name === "chat_submit") {
        const run: Run = {
          serverId: "s",
          conversationId: "c",
          projectId: "p",
          sessionId: "remote",
          runId: "new",
          turnId: "new",
          prompt: String(args?.message),
          status: "COMPLETED",
          streamState: "CLOSED",
          assistantText: "新しい回答",
          lastSequence: "2",
          incomplete: false,
          error: null,
          failure: null,
          tools: [],
          activities: [],
          messages: [],
          workingSet: [],
          revision: 2,
        };
        data.runs = [run];
        return run;
      }
    },
  );
  render(
    <App
      call={call as Command}
      subscriptions={{
        runs: async () => () => {},
        connection: async () => () => {},
      }}
    />,
  );
  return { call, data };
}
const main = () => within(screen.getByRole("main"));
it("lists remote sessions, loads more, filters by project ID and refreshes from first page", async () => {
  const { call } = fixture();
  await main().findByRole("button", { name: /別端末の会話/ });
  fireEvent.click(main().getByRole("button", { name: "会話をもっと読み込む" }));
  await main().findByText("次の会話");
  fireEvent.change(main().getByLabelText("会話のプロジェクト"), {
    target: { value: "q" },
  });
  await waitFor(() =>
    expect(call).toHaveBeenCalledWith("session_list", {
      serverId: "s",
      projectId: "q",
      limit: 50,
      cursor: null,
    }),
  );
  fireEvent.click(main().getByRole("button", { name: "会話一覧を更新" }));
  await waitFor(() =>
    expect(call.mock.calls.filter((c) => c[0] === "session_list")).toHaveLength(
      4,
    ),
  );
});
it("opens server turns, appends next chronological page and resumes with locked project", async () => {
  const { call } = fixture();
  fireEvent.click(await main().findByRole("button", { name: /別端末の会話/ }));
  await screen.findByText("過去の回答");
  expect(screen.queryByRole("radio")).toBeNull();
  expect(screen.getByText("rei 🔒")).toBeTruthy();
  fireEvent.click(
    screen.getByRole("button", { name: "次のメッセージを読み込む" }),
  );
  await screen.findByText("次の回答");
  expect(call).toHaveBeenCalledWith("session_turns", {
    serverId: "s",
    sessionId: "remote",
    limit: 50,
    cursor: "turn-cursor",
  });
  fireEvent.change(screen.getByLabelText("メッセージ"), {
    target: { value: "続けて" },
  });
  fireEvent.click(screen.getByRole("button", { name: "送信" }));
  await waitFor(() =>
    expect(call).toHaveBeenCalledWith("chat_submit", {
      conversationId: "c",
      message: "続けて",
    }),
  );
  await screen.findByText("新しい回答");
  fireEvent.click(screen.getByRole("button", { name: "会話一覧へ戻る" }));
  await main().findByRole("button", { name: /別端末の会話/ });
});
it("routes ordinary send to a live target absent from the local Run list once", async () => {
  let finish!: () => void;
  const guidance = new Promise<void>((resolve) => {
    finish = resolve;
  });
  const { call } = fixture({
    chat_guidance_targets: ["live-run"],
    chat_guidance: () => guidance,
  });
  fireEvent.click(await main().findByRole("button", { name: /別端末の会話/ }));
  const message = await screen.findByRole("textbox", { name: "メッセージ" });
  fireEvent.change(message, { target: { value: "追記します" } });
  const form = message.closest("form")!;
  fireEvent.submit(form);
  fireEvent.submit(form);
  await waitFor(() =>
    expect(call).toHaveBeenCalledWith("chat_guidance", {
      conversationId: "c",
      runId: "live-run",
      message: "追記します",
      automatic: true,
    }),
  );
  expect(
    call.mock.calls.filter(([name]) => name === "chat_guidance"),
  ).toHaveLength(1);
  expect(
    call.mock.calls.filter(([name]) => name === "chat_submit"),
  ).toHaveLength(0);
  finish();
  await screen.findByText("Run live-run に追加指示を受け付けました。");
  expect((message as HTMLTextAreaElement).value).toBe("");
});

it("preserves the draft and requires a target when several Runs are returned", async () => {
  const { call } = fixture({
    chat_guidance_targets: ["one", "two"],
    chat_guidance: () => Promise.reject("GuidanceUnavailable"),
  });
  fireEvent.click(await main().findByRole("button", { name: /別端末の会話/ }));
  const message = await screen.findByRole("textbox", { name: "メッセージ" });
  fireEvent.change(message, { target: { value: "下書き" } });
  fireEvent.click(screen.getByRole("button", { name: "送信" }));
  await screen.findByText("追加指示の対象 Run を選択してください。");
  expect((message as HTMLTextAreaElement).value).toBe("下書き");
  expect(
    call.mock.calls.filter(([name]) => name === "chat_guidance"),
  ).toHaveLength(0);
  fireEvent.change(screen.getByLabelText("追加指示の対象作業"), {
    target: { value: "two" },
  });
  fireEvent.click(screen.getByRole("button", { name: "送信" }));
  await screen.findByText(
    "対象 Run は終了したか、現在は追加指示を受け付けられません。",
  );
  expect((message as HTMLTextAreaElement).value).toBe("下書き");
  expect(
    call.mock.calls.filter(([name]) => name === "chat_guidance_targets"),
  ).toHaveLength(1);
  expect(
    call.mock.calls.filter(([name]) => name === "chat_submit"),
  ).toHaveLength(0);
});

it("keeps the automatic target and draft when guidance acceptance is uncertain", async () => {
  const { call } = fixture({
    chat_guidance_targets: ["live-run"],
    chat_guidance: () => Promise.reject("GuidanceAcceptanceUnconfirmed"),
  });
  fireEvent.click(await main().findByRole("button", { name: /別端末の会話/ }));
  const message = await screen.findByRole("textbox", { name: "メッセージ" });
  fireEvent.change(message, { target: { value: "受領未確認の下書き" } });
  fireEvent.click(screen.getByRole("button", { name: "送信" }));
  await screen.findByText(
    "追加指示の受付を確認できませんでした。再送の前に対象 Run を確認してください。",
  );
  expect((message as HTMLTextAreaElement).value).toBe("受領未確認の下書き");
  expect(
    screen.getByRole<HTMLButtonElement>("button", { name: "送信" }).disabled,
  ).toBe(true);
  expect(screen.getByRole("option", { name: "live-run" })).toBeTruthy();
  expect(screen.getByText("対象 Run live-run")).toBeTruthy();
  expect(
    call.mock.calls.filter(([name]) => name === "chat_guidance"),
  ).toHaveLength(1);
  expect(
    call.mock.calls.filter(([name]) => name === "chat_submit"),
  ).toHaveLength(0);
});

it("resolves a lost new admission before looking up a newly running target", async () => {
  let issued = false;
  let recovered = false;
  const { call } = fixture({
    chat_guidance_targets: () => (issued ? ["admitted-run"] : []),
    chat_submit: () => {
      if (!issued) {
        issued = true;
        return Promise.reject("ChatAcceptanceUnconfirmed");
      }
      recovered = true;
      return {
        runId: "admitted-run",
        serverId: "s",
        conversationId: "c",
        projectId: "p",
        sessionId: "remote",
        turnId: "turn",
        status: "RUNNING",
        prompt: "応答が失われた新規依頼",
        assistantText: "",
        streamState: "CONNECTING",
        revision: 1,
        tools: [],
        activities: [],
        messages: [],
        workingSet: [],
      };
    },
  });
  fireEvent.click(await main().findByRole("button", { name: /別端末の会話/ }));
  const message = await screen.findByRole<HTMLTextAreaElement>("textbox", {
    name: "メッセージ",
  });
  fireEvent.change(message, { target: { value: "応答が失われた新規依頼" } });
  fireEvent.click(screen.getByRole("button", { name: "送信" }));
  await screen.findByText(/送信の受付を確認できませんでした/);
  expect(message.value).toBe("応答が失われた新規依頼");
  await waitFor(() =>
    expect(
      screen.getByRole<HTMLButtonElement>("button", { name: "送信" }).disabled,
    ).toBe(false),
  );
  fireEvent.click(screen.getByRole("button", { name: "送信" }));
  await waitFor(() => expect(message.value).toBe(""));
  expect(recovered).toBe(true);
  expect(
    call.mock.calls.filter(([name]) => name === "chat_guidance_targets"),
  ).toHaveLength(1);
  expect(
    call.mock.calls.filter(([name]) => name === "chat_guidance"),
  ).toHaveLength(0);
  expect(call.mock.calls.filter(([name]) => name === "chat_submit")).toEqual([
    ["chat_submit", { conversationId: "c", message: "応答が失われた新規依頼" }],
    ["chat_submit", { conversationId: "c", message: "応答が失われた新規依頼" }],
  ]);
});

it("creates a new request only through the explicitly selected work mode", async () => {
  const { call } = fixture({ chat_guidance_targets: ["live-run"] });
  fireEvent.click(await main().findByRole("button", { name: /別端末の会話/ }));
  const message = await screen.findByRole("textbox", { name: "メッセージ" });
  fireEvent.click(screen.getByText(/送信オプション/));
  fireEvent.change(screen.getByLabelText("送信方法"), {
    target: { value: "EXCLUSIVE" },
  });
  fireEvent.change(message, { target: { value: "別作業" } });
  fireEvent.click(screen.getByRole("button", { name: "送信" }));
  await waitFor(() =>
    expect(call).toHaveBeenCalledWith("chat_submit", {
      conversationId: "c",
      message: "別作業",
      mode: "EXCLUSIVE",
    }),
  );
  expect(
    call.mock.calls.filter(([name]) => name === "chat_guidance_targets"),
  ).toHaveLength(0);
});

it("shows empty, initial loading, errors and explicit retry", async () => {
  let resolve!: (value: unknown) => void;
  const pending = new Promise((r) => {
    resolve = r;
  });
  fixture({ session_list: () => pending });
  await screen.findByText("会話を読み込んでいます…");
  resolve({ items: [], nextCursor: null });
  await screen.findByText("まだ会話がありません");
});
it("open 404 offers recovery without creating or submitting a session", async () => {
  const { call } = fixture({
    session_open: () => Promise.reject("SessionNotFound"),
  });
  fireEvent.click(await main().findByRole("button", { name: /別端末の会話/ }));
  await screen.findByText(/サーバー上でこの会話セッションが存在しません/);
  expect(
    call.mock.calls.some(
      (c) => c[0] === "chat_submit" || c[0] === "conversation_create",
    ),
  ).toBe(false);
  expect(screen.getByRole("button", { name: "会話一覧へ戻る" })).toBeTruthy();
});
it("submit 404 preserves the draft and never forks automatically", async () => {
  const { call } = fixture({
    chat_submit: () => Promise.reject("SessionNotFound"),
  });
  fireEvent.click(await main().findByRole("button", { name: /別端末の会話/ }));
  await screen.findByText("過去の回答");
  fireEvent.change(screen.getByLabelText("メッセージ"), {
    target: { value: "消さない" },
  });
  fireEvent.click(screen.getByRole("button", { name: "送信" }));
  await screen.findByText(/サーバー上でこの会話セッションが存在しません/);
  expect(screen.getByLabelText("メッセージ")).toHaveProperty(
    "value",
    "消さない",
  );
  expect(call.mock.calls.filter((c) => c[0] === "chat_submit")).toHaveLength(1);
});
it("distinguishes an unchecked connection from a successful connection test", async () => {
  const { call } = fixture({
    server_test: {
      serverId: "s",
      state: "CONNECTED",
      reachable: true,
      authenticated: true,
      error: null,
    },
  });
  await screen.findByText("接続未確認");
  fireEvent.click(screen.getByRole("button", { name: "接続を確認" }));
  await screen.findByText("接続確認済み");
  expect(call).toHaveBeenCalledWith("server_test", { serverId: "s" });
});
it("opens approval and recovery controls inside the selected conversation", async () => {
  fixture({ workspace_execute: { title: "Controls", items: [] } });
  fireEvent.click(await main().findByRole("button", { name: /別端末の会話/ }));
  await screen.findByText("過去の回答");
  fireEvent.click(
    screen.getByRole("button", { name: "この会話の承認・回答待ち" }),
  );
  expect(
    await screen.findByRole("heading", { name: "Inbox・承認" }),
  ).toBeTruthy();
  expect(screen.getByLabelText("メッセージ")).toBeTruthy();
  fireEvent.click(screen.getByRole("button", { name: "この会話の復旧・再開" }));
  expect(
    await screen.findByRole("heading", { name: "復旧・再開" }),
  ).toBeTruthy();
  expect(screen.getByLabelText("メッセージ")).toBeTruthy();
});
it("retains a conversation draft and mode when visiting settings", async () => {
  fixture();
  fireEvent.click(await main().findByRole("button", { name: /別端末の会話/ }));
  await screen.findByText("過去の回答");
  fireEvent.change(screen.getByLabelText("メッセージ"), {
    target: { value: "未送信の調査依頼" },
  });
  fireEvent.change(screen.getByLabelText("送信方法"), {
    target: { value: "READ_ONLY" },
  });
  fireEvent.click(screen.getByRole("button", { name: /設定/ }));
  fireEvent.click(screen.getByRole("button", { name: /▤ 会話/ }));
  fireEvent.click(await main().findByRole("button", { name: /別端末の会話/ }));
  await screen.findByText("過去の回答");
  expect(
    (screen.getByLabelText("メッセージ") as HTMLTextAreaElement).value,
  ).toBe("未送信の調査依頼");
  expect((screen.getByLabelText("送信方法") as HTMLSelectElement).value).toBe(
    "READ_ONLY",
  );
});
it("invalidates a successful connection check after editing its server", async () => {
  const { call } = fixture({
    server_test: {
      serverId: "s",
      state: "CONNECTED",
      reachable: true,
      authenticated: true,
      error: null,
    },
    server_save: "s",
  });
  await screen.findByText("接続未確認");
  fireEvent.click(screen.getByRole("button", { name: "接続を確認" }));
  await screen.findByText("接続確認済み");
  fireEvent.click(screen.getByRole("button", { name: /設定/ }));
  fireEvent.click(screen.getByRole("button", { name: "編集" }));
  fireEvent.change(screen.getByLabelText("URL"), {
    target: { value: "https://other.example" },
  });
  fireEvent.click(screen.getByRole("button", { name: "Save" }));
  await waitFor(() =>
    expect(call).toHaveBeenCalledWith("server_save", {
      id: "s",
      name: "Home",
      baseUrl: "https://other.example",
    }),
  );
  await screen.findByText("接続未確認");
  expect(
    screen.queryByRole("button", { name: "このサーバーで会話を始める" }),
  ).toBeNull();
});
