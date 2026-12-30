import { useCallback, useEffect, useRef, useState } from "react";
import type { Project, StreamState } from "../../entities/models";
import type {
  RunDiagnosticScope,
  RunDiagnosticStream,
} from "../../entities/runDiagnostics";
import type { Command } from "../../tauri/commands";
import {
  DiagnosticDetail,
  diagnosticRunLabel,
  diagnosticTime,
} from "./DiagnosticDetail";

const REFRESH_MILLIS = 10_000;
const projectOnly = "project";
const sessionPrefix = "session:";

function useDiagnosticQuery<T>(load: () => Promise<T>) {
  const [data, setData] = useState<T>();
  const [error, setError] = useState<string>();
  const [pending, setPending] = useState(true);
  const refresh = useRef<() => void>(() => {});
  useEffect(() => {
    let disposed = false;
    let inFlight = false;
    const update = async () => {
      if (disposed || inFlight || document.visibilityState === "hidden") return;
      inFlight = true;
      setPending(true);
      try {
        const response = await load();
        if (!disposed) {
          setData(response);
          setError(undefined);
        }
      } catch (failure) {
        if (!disposed) {
          const code = typeof failure === "string" ? failure : "Unknown";
          setError(code);
          if (
            ![
              "ServerUnreachable",
              "RequestTimeout",
              "UnexpectedServerError",
            ].includes(code)
          )
            setData(undefined);
        }
      } finally {
        inFlight = false;
        if (!disposed) setPending(false);
      }
    };
    const run = () => void update();
    refresh.current = run;
    run();
    const interval = window.setInterval(run, REFRESH_MILLIS);
    document.addEventListener("visibilitychange", run);
    return () => {
      disposed = true;
      window.clearInterval(interval);
      document.removeEventListener("visibilitychange", run);
    };
  }, [load]);
  return { data, error, pending, refresh: () => refresh.current() };
}

function QueryStatus({
  error,
  pending,
  saved,
}: {
  error: string | undefined;
  pending: boolean;
  saved: boolean;
}) {
  if (error) {
    const messages: Record<string, string> = {
      ServerUnreachable: "診断サーバーに接続できません。",
      RequestTimeout: "診断の取得がタイムアウトしました。",
      NotFound: "選択した範囲の診断記録を取得できません。",
      AuthenticationFailed: "診断を取得するには認証が必要です。",
      PermissionDenied: "この診断へのアクセスが拒否されました。",
      VaultLocked: "Vault がロックされています。",
    };
    return (
      <p role="status">
        {messages[error] ?? "診断を取得できませんでした。"}
        {saved && " 前回取得した記録を表示しています。"}
      </p>
    );
  }
  return pending && !saved ? <p role="status">診断を取得中…</p> : null;
}

function SelectedRun({
  call,
  scope,
  runId,
  streamState,
}: {
  call: Command;
  scope: RunDiagnosticScope;
  runId: string;
  streamState?: StreamState;
}) {
  const { serverId, projectId, sessionId } = scope;
  const load = useCallback(
    () =>
      call("run_diagnostic_detail", { serverId, projectId, sessionId, runId }),
    [call, serverId, projectId, sessionId, runId],
  );
  const query = useDiagnosticQuery(load);
  return (
    <section className="card">
      <div className="page-heading">
        <h2>Run の詳細</h2>
        <button
          className="quiet"
          disabled={query.pending}
          onClick={query.refresh}
        >
          詳細を更新
        </button>
      </div>
      <QueryStatus
        error={query.error}
        pending={query.pending}
        saved={Boolean(query.data)}
      />
      {query.data && (
        <DiagnosticDetail detail={query.data} streamState={streamState} />
      )}
    </section>
  );
}

function ScopedRuns({
  call,
  scope,
  streams,
}: {
  call: Command;
  scope: RunDiagnosticScope;
  streams: RunDiagnosticStream[];
}) {
  const [runId, setRunId] = useState("");
  const { serverId, projectId, sessionId } = scope;
  const conversationStream =
    sessionId !== null
      ? streams.find(
          (stream) =>
            stream.serverId === serverId &&
            stream.projectId === projectId &&
            stream.sessionId === sessionId &&
            stream.runId === runId,
        )
      : undefined;
  const load = useCallback(
    () => call("run_diagnostic_list", { serverId, projectId, sessionId }),
    [call, serverId, projectId, sessionId],
  );
  const query = useDiagnosticQuery(load);
  return (
    <>
      <section className="card">
        <div className="page-heading">
          <h2>Run 一覧</h2>
          <button
            className="quiet"
            disabled={query.pending}
            onClick={query.refresh}
          >
            一覧を更新
          </button>
        </div>
        <p className="muted">
          終了した Run の概要は終了から30分間表示されます。
        </p>
        <QueryStatus
          error={query.error}
          pending={query.pending}
          saved={Boolean(query.data)}
        />
        {query.data && (
          <>
            {query.data.truncated && (
              <p>表示上限に達したため、一部の Run が省略されています。</p>
            )}
            {!query.data.runs.length && (
              <p>この範囲に表示できる Run はありません。</p>
            )}
            <ul className="diagnostic-runs">
              {query.data.runs.map((run) => (
                <li key={run.runId}>
                  <button
                    type="button"
                    aria-pressed={runId === run.runId}
                    onClick={() => setRunId(run.runId)}
                  >
                    <strong>{diagnosticRunLabel(run)}</strong>{" "}
                    <code>{run.runId}</code>
                    {(run.completedAt || run.startedAt) && (
                      <span>
                        {diagnosticTime(run.completedAt ?? run.startedAt)}
                      </span>
                    )}
                  </button>
                </li>
              ))}
            </ul>
          </>
        )}
      </section>
      {runId && (
        <SelectedRun
          key={runId}
          call={call}
          scope={scope}
          runId={runId}
          streamState={conversationStream?.streamState}
        />
      )}
    </>
  );
}

function SessionScope({
  call,
  serverId,
  projectId,
  streams,
}: {
  call: Command;
  serverId: string;
  projectId: string;
  streams: RunDiagnosticStream[];
}) {
  const [choice, setChoice] = useState("");
  const [sessions, setSessions] = useState<{
    ids: string[];
    nextCursor: string | null;
  }>();
  const [pending, setPending] = useState(true);
  const [failed, setFailed] = useState(false);
  const [request, setRequest] = useState<{ cursor?: string }>({});
  useEffect(() => {
    let disposed = false;
    setFailed(false);
    setPending(true);
    void call("session_list", {
      serverId,
      projectId,
      limit: 50,
      cursor: request.cursor,
    })
      .then((result) => {
        if (!disposed) {
          const ids = result.items
            .filter((session) => session.projectId === projectId)
            .map((session) => session.sessionId);
          setSessions((previous) => ({
            ids: request.cursor
              ? [...new Set([...(previous?.ids ?? []), ...ids])]
              : ids,
            nextCursor: result.nextCursor,
          }));
        }
      })
      .catch(() => {
        if (!disposed) setFailed(true);
      })
      .finally(() => {
        if (!disposed) setPending(false);
      });
    return () => {
      disposed = true;
    };
  }, [call, serverId, projectId, request]);
  return (
    <>
      <div className="diagnostic-scope">
        <label>
          診断の範囲
          <select
            value={choice}
            onChange={(event) => setChoice(event.target.value)}
          >
            <option value="">範囲を選択</option>
            <option value={projectOnly}>セッションなし</option>
            {sessions?.ids.map((sessionId) => (
              <option key={sessionId} value={sessionPrefix + sessionId}>
                {sessionId}
              </option>
            ))}
          </select>
        </label>
        {(sessions?.nextCursor || failed) && (
          <button
            className="quiet"
            disabled={pending}
            onClick={() =>
              setRequest({
                cursor: failed
                  ? request.cursor
                  : (sessions?.nextCursor ?? undefined),
              })
            }
          >
            {failed ? "セッション一覧を再取得" : "さらにセッションを表示"}
          </button>
        )}
        {pending && <span role="status">セッション一覧を取得中…</span>}
        {failed && (
          <span role="status">セッション一覧を取得できませんでした。</span>
        )}
      </div>
      {choice && (
        <ScopedRuns
          key={choice}
          call={call}
          streams={streams}
          scope={{
            serverId,
            projectId,
            sessionId:
              choice === projectOnly
                ? null
                : choice.slice(sessionPrefix.length),
          }}
        />
      )}
    </>
  );
}

export function RunDiagnostics({
  call,
  serverId,
  projects,
  streams,
  onBack,
}: {
  call: Command;
  serverId: string | null;
  projects: Project[];
  streams: RunDiagnosticStream[];
  onBack: () => void;
}) {
  const [projectId, setProjectId] = useState("");
  return (
    <section className="page run-diagnostics">
      <header className="page-heading">
        <h1>Run 診断</h1>
        <button className="quiet" onClick={onBack}>
          実行中の作業に戻る
        </button>
      </header>
      {!serverId ? (
        <p>サーバーを選択し、Vault を解除してください。</p>
      ) : (
        <>
          <div className="diagnostic-scope">
            <label>
              プロジェクト
              <select
                value={projectId}
                onChange={(event) => setProjectId(event.target.value)}
              >
                <option value="">プロジェクトを選択</option>
                {projects.map((project) => (
                  <option key={project.id} value={project.id}>
                    {project.name} · {project.id}
                  </option>
                ))}
              </select>
            </label>
          </div>
          {projects.some((project) => project.id === projectId) && (
            <SessionScope
              key={projectId}
              call={call}
              serverId={serverId}
              projectId={projectId}
              streams={streams}
            />
          )}
        </>
      )}
    </section>
  );
}
