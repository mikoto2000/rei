import { useCallback, useEffect, useRef, useState } from "react";
import { command, type Command } from "./tauri/commands";
import { events, type Events } from "./tauri/events";
import {
  activeRuns,
  errorText,
  mergeRun,
  type Snapshot,
  type Run,
  type RunMode,
  type Connection,
  type Project,
  type Conversation,
} from "./entities/models";
import { runStatusLabel, streamLabel } from "./shared/labels";
import { ConnectionStatus } from "./shared/ConnectionStatus";
import { ConversationControls } from "./features/chat/ConversationControls";
import { emptyDraft, type Draft } from "./features/chat/drafts";
import { Chat } from "./features/chat/Chat";
import { Settings } from "./features/settings/Settings";
import { useUserAvatar } from "./features/settings/userAvatar";
import { Avatar } from "./shared/Avatar";
import { SessionList } from "./features/history/SessionList";
import { Recovery } from "./features/recovery/Recovery";
import { RunCheckpointManager } from "./features/recovery/RunCheckpointManager";
import { RunDiagnostics } from "./features/diagnostics/RunDiagnostics";
import { Tasks } from "./features/tasks/Tasks";
import { PlanPreview } from "./features/plan-preview/PlanPreview";
import { Workflows } from "./features/workflows/Workflows";
import { Artifacts } from "./features/artifacts/Artifacts";
import type { ArtifactSelection } from "./entities/artifacts";
import { Attention } from "./features/attention/Attention";
import { AutonomousDrafts } from "./features/autonomous/AutonomousDrafts";
import { ActivityAnalysis } from "./features/activity/ActivityAnalysis";
import { Workspace } from "./features/workspace/Workspace";
import { WorkContextNotice } from "./features/workspace/WorkContextNotice";
import {
  useSessionList,
  useSessionSelection,
  useTurnHistory,
  useTerminalHistoryRefresh,
} from "./features/history/useHistory";
const initial: Snapshot = {
  servers: [],
  selectedServer: null,
  conversations: [],
  runs: [],
  unlocked: false,
  notifications: false,
};
type Page =
  | "conversations"
  | "new"
  | "chat"
  | "runs"
  | "runDiagnostics"
  | "settings"
  | "workspace"
  | "attention"
  | "autonomous"
  | "activity"
  | "recovery"
  | "tasks"
  | "planPreview"
  | "workflows"
  | "artifacts";
const noProjects: Project[] = [];
export function App({
  call = command,
  subscriptions = events,
}: {
  call?: Command;
  subscriptions?: Events;
}) {
  const [data, setData] = useState(initial);
  const sidebarRef = useRef<HTMLElement>(null);
  const [navigationHeight, setNavigationHeight] = useState(0);
  const [moreNavigation, setMoreNavigation] = useState(false);
  useEffect(() => {
    const element = sidebarRef.current;
    if (!element || typeof ResizeObserver === "undefined") return;
    const observer = new ResizeObserver(() =>
      setNavigationHeight(element.getBoundingClientRect().height),
    );
    observer.observe(element);
    return () => observer.disconnect();
  }, []);
  const [drafts, setDrafts] = useState<Record<string, Draft>>({});
  const workContextSeen = useRef(new Set<string>());
  const [userAvatar, setUserAvatar] = useUserAvatar();
  const [page, setPage] = useState<Page>("conversations");
  const [artifactSelection, setArtifactSelection] =
    useState<ArtifactSelection | null>(null);
  const [autonomousSelection, setAutonomousSelection] = useState<{
    serverId: string;
    draftId: string;
  } | null>(null);
  const [ready, setReady] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [chatErrors, setChatErrors] = useState<Record<string, string | null>>(
    {},
  );
  const [pending, setPending] = useState(false);
  const [sending, setSending] = useState<string[]>([]);
  const submitting = useRef(new Set<string>());
  const unconfirmedChats = useRef(new Set<string>());
  const [guidanceChoices, setGuidanceChoices] = useState<
    Record<string, string[]>
  >({});
  const [guidanceAccepted, setGuidanceAccepted] = useState<
    Record<string, string | null>
  >({});
  const [selected, setSelected] = useState<string | null>(null);
  const [selectedRun, setSelectedRun] = useState<string>();
  const [connections, setConnections] = useState<Record<string, Connection>>(
    {},
  );
  const forgetConnection = (serverId: string) =>
    setConnections((current) => {
      const next = { ...current };
      delete next[serverId];
      return next;
    });
  const [projects, setProjects] = useState<Record<string, Project[]>>({});
  const [project, setProject] = useState("");
  const [loadingProjects, setLoadingProjects] = useState(false);
  const history = useSessionList(call, data.selectedServer, data.unlocked);
  const opening = useSessionSelection(call);
  const navigate = (destination: Page) => {
    opening.selection.clear();
    setAutonomousSelection(null);
    setPage(destination);
    setMoreNavigation(false);
  };
  const accept = useCallback(
    (snapshot: Snapshot) =>
      setData((current) => ({
        ...snapshot,
        runs: current.runs.reduce(mergeRun, snapshot.runs),
      })),
    [],
  );
  const reload = useCallback(
    async () => accept(await call("app_snapshot", undefined)),
    [call, accept],
  );
  useEffect(() => {
    let disposed = false;
    const stops: (() => void)[] = [];
    const retain = (stop: () => void) => {
      if (disposed) stop();
      else stops.push(stop);
    };
    void (async () => {
      try {
        retain(
          await subscriptions.runs((run) => {
            if (!disposed)
              setData((d) => ({ ...d, runs: mergeRun(d.runs, run) }));
          }),
        );
        retain(
          await subscriptions.connection((connection) => {
            if (!disposed)
              setConnections((c) => ({
                ...c,
                [connection.serverId]: connection,
              }));
          }),
        );
        const snapshot = await call("app_snapshot", undefined);
        if (!disposed) {
          accept(snapshot);
          setReady(true);
          if (!snapshot.servers.length || !snapshot.unlocked)
            setPage((current) =>
              current === "planPreview" ? current : "settings",
            );
        }
      } catch {
        if (!disposed) {
          setError("NativeUnavailable");
          setReady(true);
        }
      }
    })();
    return () => {
      disposed = true;
      stops.forEach((stop) => stop());
    };
  }, [call, subscriptions, accept]);
  useEffect(() => {
    const serverId = data.selectedServer;
    let disposed = false;
    setProject("");
    if (!serverId || !data.unlocked) return;
    setLoadingProjects(true);
    void call("projects_list", { serverId })
      .then((list) => {
        if (!disposed) {
          setProjects((p) => ({ ...p, [serverId]: list }));
          setProject(list[0]?.id ?? "");
        }
      })
      .catch((e) => {
        if (!disposed) setError(typeof e === "string" ? e : "Unknown");
      })
      .finally(() => {
        if (!disposed) setLoadingProjects(false);
      });
    return () => {
      disposed = true;
    };
  }, [data.selectedServer, data.unlocked, call]);
  const perform = async (action: () => Promise<unknown>) => {
    setPending(true);
    setError(null);
    try {
      await action();
      await reload();
    } catch (e) {
      setError(typeof e === "string" ? e : "Unknown");
    } finally {
      setPending(false);
    }
  };
  const openConversation = (conversation: Conversation, runId?: string) => {
    opening.selection.clear();
    setSelected(conversation.localId);
    setSelectedRun(runId);
    setPage("chat");
    void perform(() =>
      call("conversation_select", { conversationId: conversation.localId }),
    );
  };
  const openSession = async (sessionId: string) => {
    if (!data.selectedServer) return;
    setSelected(null);
    setSelectedRun(undefined);
    setPage("chat");
    const conversation = await opening.selection.open(
      data.selectedServer,
      sessionId,
    );
    if (!conversation) return;
    setData((d) => ({
      ...d,
      conversations: [
        ...d.conversations.filter((c) => c.localId !== conversation.localId),
        conversation,
      ],
    }));
    setSelected(conversation.localId);
  };
  const projectName = (server: string, id: string) =>
    projects[server]?.find((p) => p.id === id)?.name ?? id;
  const selectedConversation = data.conversations.find(
    (c) => c.localId === selected,
  );
  const turns = useTurnHistory(
    call,
    page === "chat" ? selectedConversation : undefined,
  );
  const refreshMetadata = useCallback(async () => {
    if (selectedConversation?.sessionId) {
      await call("session_open", {
        serverId: selectedConversation.serverProfileId,
        sessionId: selectedConversation.sessionId,
      });
    }
    await reload();
  }, [
    call,
    selectedConversation?.serverProfileId,
    selectedConversation?.sessionId,
    reload,
  ]);
  useTerminalHistoryRefresh(
    data.runs,
    data.selectedServer,
    page === "chat" ? selectedConversation : undefined,
    history.pager,
    turns.pager,
    refreshMetadata,
  );
  const active = activeRuns(data.runs);
  const runAction = (
    name: "run_cancel" | "run_get" | "run_subscribe",
    run: Run,
  ) =>
    void perform(() =>
      call(name, { serverId: run.serverId, runId: run.runId }),
    );
  const send = async (
    message: string,
    mode?: RunMode,
    targetRun?: string,
  ): Promise<boolean> => {
    if (!selectedConversation) return false;
    const id = selectedConversation.localId;
    if (submitting.current.has(id)) return false;
    submitting.current.add(id);
    setSending((s) => [...s, id]);
    setChatErrors((e) => ({ ...e, [id]: null }));
    setGuidanceAccepted((results) => ({ ...results, [id]: null }));
    let automatic = false;
    let submittingChat = false;
    try {
      if (
        !mode &&
        !targetRun &&
        selectedConversation.sessionId &&
        !unconfirmedChats.current.has(id)
      ) {
        const targets = await call("chat_guidance_targets", {
          conversationId: id,
        });
        if (targets.length > 1) {
          setGuidanceChoices((choices) => ({ ...choices, [id]: targets }));
          return false;
        }
        targetRun = targets[0];
        automatic = !!targetRun;
      }
      if (targetRun) {
        const fixedTarget = targetRun;
        await call("chat_guidance", {
          conversationId: id,
          runId: fixedTarget,
          message,
          ...(automatic ? { automatic: true } : {}),
        });
        setGuidanceAccepted((results) => ({ ...results, [id]: fixedTarget }));
        setGuidanceChoices((choices) => ({ ...choices, [id]: [] }));
        void reload().catch(() => {});
        return true;
      }
      submittingChat = true;
      const run = await call("chat_submit", {
        conversationId: id,
        message,
        ...(mode ? { mode } : {}),
      });
      unconfirmedChats.current.delete(id);
      setData((d) => ({ ...d, runs: mergeRun(d.runs, run) }));
      setGuidanceChoices((choices) => ({ ...choices, [id]: [] }));
      await reload().catch(() => {});
      void history.pager.refresh();
      void turns.pager.refresh();
      return true;
    } catch (e) {
      if (e === "ChatAcceptanceUnconfirmed" || e === "ChatReceiptExpired") {
        // An outstanding new request takes precedence over any Run chosen by lookup.
        if (submittingChat || automatic) unconfirmedChats.current.add(id);
      } else if (targetRun) {
        const fixedTarget = targetRun;
        setGuidanceChoices((choices) => ({ ...choices, [id]: [fixedTarget] }));
      }
      setChatErrors((errors) => ({
        ...errors,
        [id]: typeof e === "string" ? e : "Unknown",
      }));
      await reload().catch(() => {});
      return false;
    } finally {
      submitting.current.delete(id);
      setSending((s) => s.filter((c) => c !== id));
    }
  };
  return (
    <div
      className="app-shell"
      style={
        {
          "--navigation-height": `${navigationHeight}px`,
        } as React.CSSProperties
      }
    >
      <aside className="sidebar" ref={sidebarRef}>
        <a
          className="brand"
          href="#"
          onClick={(e) => {
            e.preventDefault();
            navigate("conversations");
          }}
        >
          <Avatar role="assistant" className="brand-avatar" />
          <div>
            rei<span>WORKSPACE CLIENT</span>
          </div>
        </a>
        <button
          className="new-chat"
          aria-label="新しい会話"
          onClick={() => {
            setError(null);
            navigate("new");
          }}
        >
          ＋ 新しい会話
        </button>
        <nav aria-label="メイン" className={moreNavigation ? "expanded" : ""}>
          <button
            className={page === "artifacts" ? "selected" : ""}
            onClick={() => {
              setArtifactSelection(null);
              navigate("artifacts");
            }}
          >
            生成物
          </button>
          <button
            className={page === "tasks" ? "selected" : ""}
            onClick={() => navigate("tasks")}
          >
            作業一覧
          </button>
          <button
            className={page === "planPreview" ? "selected" : ""}
            aria-current={page === "planPreview" ? "page" : undefined}
            onClick={() => navigate("planPreview")}
          >
            手順プレビュー
          </button>
          <button
            className={page === "workflows" ? "selected" : ""}
            aria-current={page === "workflows" ? "page" : undefined}
            onClick={() => navigate("workflows")}
          >
            ワークフロー
          </button>
          <button
            className={page === "activity" ? "selected" : ""}
            onClick={() => navigate("activity")}
          >
            活動の分析
          </button>
          <button
            className={page === "recovery" ? "selected" : ""}
            onClick={() => navigate("recovery")}
          >
            復旧・再開
          </button>
          <button
            className={page === "attention" ? "selected" : ""}
            onClick={() => navigate("attention")}
          >
            Inbox・承認
          </button>
          <button
            className={page === "autonomous" ? "selected" : ""}
            onClick={() => navigate("autonomous")}
          >
            投稿案
          </button>
          <button
            className={page === "workspace" ? "selected" : ""}
            onClick={() => navigate("workspace")}
          >
            ツール
          </button>
          <button
            className={
              page === "conversations" || page === "chat" ? "selected" : ""
            }
            onClick={() => navigate("conversations")}
          >
            ▤ 会話 <span>{history.state.items.length}</span>
          </button>
          <button
            className={
              page === "runs" || page === "runDiagnostics" ? "selected" : ""
            }
            onClick={() => navigate("runs")}
          >
            ◉ 実行中の作業 <span>{active.length}</span>
          </button>
          <button
            className={page === "settings" ? "selected" : ""}
            onClick={() => navigate("settings")}
          >
            ⚙ 設定
          </button>
          <button
            className="mobile-more"
            aria-expanded={moreNavigation}
            onClick={() => setMoreNavigation((current) => !current)}
          >
            その他
          </button>
        </nav>
        <div className="sidebar-recent">
          <p className="eyebrow">RECENT CONVERSATIONS</p>
          {history.state.items.slice(0, 7).map((c) => (
            <button
              key={c.sessionId}
              onClick={() => void openSession(c.sessionId)}
              className={
                selectedConversation?.sessionId === c.sessionId &&
                page === "chat"
                  ? "selected"
                  : ""
              }
            >
              {c.title}
              <small>
                {projectName(data.selectedServer ?? "", c.projectId)}
              </small>
            </button>
          ))}
        </div>
        <div className="server-switch">
          <label>
            REI SERVER
            <select
              aria-label="選択中のサーバー"
              value={data.selectedServer ?? ""}
              disabled={pending}
              onChange={(e) => {
                opening.selection.clear();
                setSelected(null);
                setPage("conversations");
                void perform(() =>
                  call("server_select", { serverId: e.target.value }),
                );
              }}
            >
              <option value="" disabled>
                サーバーを選択
              </option>
              {data.servers.map((s) => (
                <option key={s.id} value={s.id}>
                  {s.name}
                </option>
              ))}
            </select>
          </label>
          <ConnectionStatus
            connection={connections[data.selectedServer ?? ""]}
            configured={Boolean(data.selectedServer)}
            unlocked={data.unlocked}
          />
          {data.selectedServer && data.unlocked && (
            <button
              className="quiet"
              disabled={pending}
              onClick={() => {
                const serverId = data.selectedServer!;
                void perform(async () => {
                  const result = await call("server_test", { serverId });
                  setConnections((current) => ({
                    ...current,
                    [serverId]: result,
                  }));
                });
              }}
            >
              接続を確認
            </button>
          )}
        </div>
      </aside>
      <main>
        <div className="topbar">
          <span>
            Rei{" "}
            <span className="muted">
              /{" "}
              {
                {
                  conversations: "会話",
                  new: "新しい会話",
                  chat: "会話",
                  runs: "実行中の作業",
                  runDiagnostics: "Run 診断",
                  settings: "設定",
                  workspace: "ツール",
                  attention: "通知・承認",
                  autonomous: "投稿案",
                  activity: "活動の分析",
                  recovery: "復旧・再開",
                  tasks: "作業一覧",
                  planPreview: "手順プレビュー",
                  workflows: "ワークフロー",
                  artifacts: "生成物",
                }[page]
              }
            </span>
          </span>
          <span className="muted">
            {active.length
              ? `${active.length}件の作業が実行中`
              : "依頼を受け付けています"}
          </span>
        </div>
        {error && (
          <div className="global-error" role="alert">
            {error === "NativeUnavailable"
              ? "ネイティブ接続を開始できませんでした。Tauri アプリとして起動してください。"
              : errorText(error)}
            <button
              className="quiet"
              onClick={() => setError(null)}
              aria-label="エラーを閉じる"
            >
              ×
            </button>
          </div>
        )}
        {!ready ? (
          <div className="empty">Rei Client を準備しています…</div>
        ) : (
          <>
            {page === "planPreview" && <PlanPreview />}
            {page === "workflows" && (
              <Workflows
                call={call}
                serverId={data.unlocked ? data.selectedServer : null}
                projects={projects[data.selectedServer ?? ""] ?? noProjects}
              />
            )}
            {page === "tasks" && (
              <Tasks
                call={call}
                serverId={data.unlocked ? data.selectedServer : null}
                projects={projects[data.selectedServer ?? ""] ?? noProjects}
                onArtifacts={(selection) => {
                  setArtifactSelection(selection);
                  navigate("artifacts");
                }}
              />
            )}
            {page === "artifacts" && (
              <Artifacts
                call={call}
                serverId={data.unlocked ? data.selectedServer : null}
                projects={projects[data.selectedServer ?? ""] ?? noProjects}
                selection={artifactSelection}
              />
            )}
            {page === "recovery" && (
              <Recovery
                call={call}
                serverId={data.unlocked ? data.selectedServer : null}
                projects={projects[data.selectedServer ?? ""] ?? noProjects}
                onAccepted={(run) =>
                  setData((d) => ({ ...d, runs: mergeRun(d.runs, run) }))
                }
              />
            )}
            {page === "attention" && (
              <Attention
                call={call}
                serverId={data.unlocked ? data.selectedServer : null}
                projects={projects[data.selectedServer ?? ""] ?? noProjects}
                onOpenAutonomousDraft={(serverId, draftId) => {
                  if (!data.unlocked || serverId !== data.selectedServer)
                    return;
                  navigate("autonomous");
                  setAutonomousSelection({ serverId, draftId });
                }}
              />
            )}
            {page === "autonomous" && (
              <AutonomousDrafts
                call={call}
                serverId={data.unlocked ? data.selectedServer : null}
                initialDraftId={
                  data.unlocked &&
                  autonomousSelection?.serverId === data.selectedServer
                    ? autonomousSelection.draftId
                    : undefined
                }
              />
            )}
            {page === "activity" && (
              <ActivityAnalysis
                call={call}
                serverId={data.unlocked ? data.selectedServer : null}
                projects={projects[data.selectedServer ?? ""] ?? noProjects}
              />
            )}
            {page === "workspace" && (
              <Workspace
                initialProjectId={
                  selectedConversation?.serverProfileId === data.selectedServer
                    ? selectedConversation.projectId
                    : undefined
                }
                initialSessionId={
                  selectedConversation?.serverProfileId === data.selectedServer
                    ? (selectedConversation.sessionId ?? undefined)
                    : undefined
                }
                onArtifacts={(selection) => {
                  setArtifactSelection(selection);
                  navigate("artifacts");
                }}
                call={call}
                serverId={data.unlocked ? data.selectedServer : null}
                projects={projects[data.selectedServer ?? ""] ?? noProjects}
                runs={data.runs}
                onAccepted={(run) =>
                  setData((d) => ({ ...d, runs: mergeRun(d.runs, run) }))
                }
              />
            )}
            {page === "settings" && (
              <Settings
                onStart={(serverId) =>
                  void perform(async () => {
                    await call("server_select", { serverId });
                    navigate("new");
                  })
                }
                userAvatar={userAvatar}
                onUserAvatar={setUserAvatar}
                servers={data.servers}
                connections={connections}
                unlocked={data.unlocked}
                notifications={data.notifications}
                pending={pending}
                onUnlock={(password) =>
                  void perform(() => call("vault_unlock", { password }))
                }
                onSave={(id, name, baseUrl, key) =>
                  void perform(async () => {
                    const serverId = await call("server_save", {
                      id,
                      name,
                      baseUrl,
                    });
                    forgetConnection(serverId);
                    if (key)
                      await call("credential_set", {
                        serverId,
                        credential: key,
                      });
                  })
                }
                onRemove={(serverId) =>
                  void perform(async () => {
                    await call("server_remove", { serverId });
                    forgetConnection(serverId);
                  })
                }
                onDeleteKey={(serverId) =>
                  void perform(async () => {
                    await call("credential_delete", { serverId });
                    forgetConnection(serverId);
                  })
                }
                onTest={(serverId) =>
                  void perform(async () => {
                    const result = await call("server_test", { serverId });
                    setConnections((c) => ({ ...c, [serverId]: result }));
                    if (result.authenticated) {
                      const list = await call("projects_list", { serverId });
                      setProjects((p) => ({ ...p, [serverId]: list }));
                    }
                  })
                }
                onNotifications={(enabled) =>
                  void perform(async () => {
                    const granted = await call("notification_settings", {
                      enabled,
                    });
                    if (!granted) setError("NotificationDenied");
                  })
                }
              />
            )}
            {page === "new" && (
              <section className="page narrow">
                <p className="eyebrow">START SOMETHING</p>
                <h1>新しい会話</h1>
                <p className="muted">
                  サーバーとプロジェクトを選択してください。
                </p>
                <form
                  className="card"
                  onSubmit={(e) => {
                    e.preventDefault();
                    void perform(async () => {
                      if (!data.selectedServer) return;
                      const c = await call("conversation_create", {
                        serverId: data.selectedServer,
                        projectId: project,
                        title: "",
                      });
                      setSelected(c.localId);
                      setSelectedRun(undefined);
                      setPage("chat");
                    });
                  }}
                >
                  <label>
                    Server
                    <select
                      value={data.selectedServer ?? ""}
                      onChange={(e) =>
                        void perform(() =>
                          call("server_select", { serverId: e.target.value }),
                        )
                      }
                    >
                      <option value="" disabled>
                        サーバーを選択
                      </option>
                      {data.servers.map((s) => (
                        <option key={s.id} value={s.id}>
                          {s.name}
                        </option>
                      ))}
                    </select>
                  </label>
                  <h2>Projects</h2>
                  {loadingProjects ? (
                    <p>取得中…</p>
                  ) : (
                    data.selectedServer &&
                    (projects[data.selectedServer] ?? []).map((p) => (
                      <label className="project-choice" key={p.id}>
                        <input
                          type="radio"
                          name="project"
                          checked={project === p.id}
                          onChange={() => setProject(p.id)}
                        />
                        <span>
                          <strong>{p.name}</strong>
                          <small>{p.path}</small>
                        </span>
                      </label>
                    ))
                  )}
                  {!loadingProjects &&
                    !projects[data.selectedServer ?? ""]?.length && (
                      <p className="muted">
                        プロジェクトがありません。Settings
                        で接続を確認してください。
                      </p>
                    )}
                  <button
                    className="primary"
                    disabled={
                      !project || !data.unlocked || pending || loadingProjects
                    }
                  >
                    会話を開始
                  </button>
                </form>
              </section>
            )}
            {page === "conversations" && (
              <SessionList
                key={data.selectedServer}
                serverId={data.selectedServer}
                call={call}
                state={history.state}
                projects={projects[data.selectedServer ?? ""] ?? []}
                projectId={history.projectId}
                onProject={history.setProject}
                onMore={() => void history.pager.more()}
                onRefresh={() => void history.pager.refresh()}
                onRetry={() => void history.pager.retry()}
                onOpen={(id) => void openSession(id)}
                onNew={() => navigate("new")}
                enabled={!!data.selectedServer && data.unlocked}
              />
            )}
            {page === "runs" && (
              <section className="page">
                <header className="page-heading">
                  <div>
                    <p className="eyebrow">LIVE ACTIVITY</p>
                    <h1>実行中の作業</h1>
                  </div>
                  <button
                    className="quiet"
                    onClick={() => navigate("runDiagnostics")}
                  >
                    Run 診断
                  </button>
                </header>
                {data.selectedServer && data.unlocked && (
                  <RunCheckpointManager
                    call={call}
                    serverId={data.selectedServer}
                  />
                )}
                {!active.length ? (
                  <div className="empty">
                    <h2>実行中の Run はありません</h2>
                    <p>会話から依頼すると、ここで進行状況を確認できます。</p>
                  </div>
                ) : (
                  <div className="run-list">
                    {active.map((r) => (
                      <article
                        className="card active-run"
                        key={`${r.serverId}/${r.runId}`}
                      >
                        <button
                          className="run-link"
                          onClick={() => {
                            const c = data.conversations.find(
                              (c) => c.localId === r.conversationId,
                            );
                            if (c) openConversation(c, r.runId);
                            else if (!r.conversationId) {
                              void perform(async () => {
                                if (data.selectedServer !== r.serverId)
                                  await call("server_select", {
                                    serverId: r.serverId,
                                  });
                                navigate("workspace");
                              });
                            }
                          }}
                        >
                          <span className="status running">
                            {runStatusLabel(r.status)}
                          </span>
                          <h2>{r.prompt}</h2>
                          <p>
                            {projectName(r.serverId, r.projectId)} ·{" "}
                            {streamLabel(r.streamState)}
                          </p>
                        </button>
                        <button
                          className="danger"
                          disabled={r.cancelRequested}
                          onClick={() => runAction("run_cancel", r)}
                        >
                          {r.cancelRequested ? "キャンセル要求済み" : "停止"}
                        </button>
                      </article>
                    ))}
                  </div>
                )}
              </section>
            )}
            {page === "runDiagnostics" && (
              <RunDiagnostics
                key={JSON.stringify([data.selectedServer, data.unlocked])}
                call={call}
                serverId={data.unlocked ? data.selectedServer : null}
                projects={projects[data.selectedServer ?? ""] ?? noProjects}
                streams={data.runs.map(
                  ({ serverId, projectId, sessionId, runId, streamState }) => ({
                    serverId,
                    projectId,
                    sessionId,
                    runId,
                    streamState,
                  }),
                )}
                onBack={() => navigate("runs")}
              />
            )}
            {page === "chat" && selectedConversation && (
              <>
                <WorkContextNotice
                  call={call}
                  serverId={selectedConversation.serverProfileId}
                  projectId={selectedConversation.projectId}
                  conversationId={selectedConversation.localId}
                  seen={workContextSeen.current}
                />
                <button
                  className="history-back"
                  onClick={() => navigate("conversations")}
                >
                  会話一覧へ戻る
                </button>
                {selectedConversation.sessionId && (
                  <ConversationControls
                    key={`controls-${selectedConversation.localId}`}
                    call={call}
                    conversation={selectedConversation}
                    projects={
                      projects[selectedConversation.serverProfileId] ??
                      noProjects
                    }
                    runs={data.runs}
                    onAccepted={(run) =>
                      setData((d) => ({ ...d, runs: mergeRun(d.runs, run) }))
                    }
                    onOpenRun={(run) => {
                      void (async () => {
                        const conversation = await call("session_open", {
                          serverId: run.serverId,
                          sessionId: run.sessionId!,
                        });
                        setData((d) => ({
                          ...d,
                          conversations: [
                            ...d.conversations.filter(
                              (c) => c.localId !== conversation.localId,
                            ),
                            conversation,
                          ],
                        }));
                        openConversation(conversation, run.runId);
                      })().catch((e) =>
                        setError(typeof e === "string" ? e : "Unknown"),
                      );
                    }}
                  />
                )}
                <Chat
                  llmCall={call}
                  onArtifacts={(selection) => {
                    setArtifactSelection(selection);
                    navigate("artifacts");
                  }}
                  draft={
                    drafts[
                      JSON.stringify([
                        selectedConversation.serverProfileId,
                        selectedConversation.sessionId ??
                          selectedConversation.localId,
                      ])
                    ] ?? emptyDraft
                  }
                  onDraft={(draft) =>
                    setDrafts((current) => ({
                      ...current,
                      [JSON.stringify([
                        selectedConversation.serverProfileId,
                        selectedConversation.sessionId ??
                          selectedConversation.localId,
                      ])]: draft,
                    }))
                  }
                  userAvatar={userAvatar}
                  key={selectedConversation.localId}
                  conversation={selectedConversation}
                  projectName={projectName(
                    selectedConversation.serverProfileId,
                    selectedConversation.projectId,
                  )}
                  runs={data.runs.filter(
                    (r) => r.conversationId === selectedConversation.localId,
                  )}
                  pending={sending.includes(selectedConversation.localId)}
                  error={chatErrors[selectedConversation.localId] ?? null}
                  selectedRun={selectedRun}
                  history={turns.state}
                  onMoreHistory={() => void turns.pager.more()}
                  onRetryHistory={() => void turns.pager.retry()}
                  onRefreshHistory={() => {
                    void turns.pager.refresh();
                    void refreshMetadata().catch(() => {});
                  }}
                  onSend={send}
                  onInput={(run, message) =>
                    send(message, undefined, run.runId)
                  }
                  onTargetInput={(run, message) =>
                    send(message, undefined, run)
                  }
                  guidanceChoices={
                    guidanceChoices[selectedConversation.localId]
                  }
                  guidanceAccepted={
                    guidanceAccepted[selectedConversation.localId]
                  }
                  onStop={(r) => runAction("run_cancel", r)}
                  onRefresh={(r) => runAction("run_get", r)}
                  onSubscribe={(r) => runAction("run_subscribe", r)}
                  onContinue={() =>
                    void perform(async () => {
                      const c = await call("conversation_continue_new", {
                        conversationId: selectedConversation.localId,
                      });
                      setSelected(c.localId);
                      setSelectedRun(undefined);
                    })
                  }
                />
              </>
            )}
            {page === "chat" && !selectedConversation && (
              <section className="page">
                <button onClick={() => navigate("conversations")}>
                  会話一覧へ戻る
                </button>
                {opening.state.loading && (
                  <p role="status">会話を開いています…</p>
                )}
                {opening.state.error && (
                  <div className="notice" role="alert">
                    {errorText(opening.state.error)}
                  </div>
                )}
                <button onClick={() => navigate("new")}>
                  新しい会話を開始
                </button>
              </section>
            )}
          </>
        )}
      </main>
    </div>
  );
}
