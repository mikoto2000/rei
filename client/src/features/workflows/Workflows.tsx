import { useEffect, useId, useState } from "react";
import type { Command } from "../../tauri/commands";
import { errorText, type Project } from "../../entities/models";
import type { WorkflowDefinition, WorkflowRun } from "../../entities/workflows";

export function Workflows({
  call,
  serverId,
  projects,
}: {
  call: Command;
  serverId: string | null;
  projects: Project[];
}) {
  const [project, setProject] = useState(projects[0]?.id ?? "");
  const [session, setSession] = useState("");
  const [definitions, setDefinitions] = useState<WorkflowDefinition[]>([]);
  const [runs, setRuns] = useState<WorkflowRun[]>([]);
  const [purpose, setPurpose] = useState("");
  const [source, setSource] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [status, setStatus] = useState("");
  const [expanded, setExpanded] = useState<string | null>(null);
  const sourceId = useId();

  const reload = async () => {
    if (!serverId || !project) return;
    setBusy(true);
    setError(null);
    try {
      const [nextDefinitions, nextRuns] = await Promise.all([
        call("workflow_definitions", {
          serverId,
          projectId: project,
          sessionId: session || null,
        }),
        call("workflow_runs", {
          serverId,
          projectId: project,
          sessionId: session || null,
        }),
      ]);
      setDefinitions(nextDefinitions);
      setRuns(nextRuns);
    } catch (e) {
      setError(errorText(e));
    } finally {
      setBusy(false);
    }
  };

  useEffect(() => {
    if (!project && projects.length) setProject(projects[0].id);
  }, [projects, project]);
  useEffect(() => {
    void reload();
  }, [serverId, project, session]);

  const act = async (action: () => Promise<unknown>, message: string) => {
    if (busy || !serverId) return;
    setBusy(true);
    setError(null);
    setStatus("");
    try {
      await action();
      setStatus(message);
      await reload();
    } catch (e) {
      setError(errorText(e));
    } finally {
      setBusy(false);
    }
  };

  if (!serverId)
    return (
      <p className="muted">サーバーを選択してワークフローを利用します。</p>
    );

  return (
    <section className="page">
      <div className="page-heading">
        <h1>ワークフロー</h1>
      </div>
      <div className="card">
        <label>
          Project{" "}
          <select
            value={project}
            onChange={(e) => setProject(e.target.value)}
            disabled={busy}
          >
            {projects.map((p) => (
              <option key={p.id} value={p.id}>
                {p.name}
              </option>
            ))}
          </select>
        </label>
        <label>
          Session ID{" "}
          <input
            value={session}
            onChange={(e) => setSession(e.target.value)}
            placeholder="任意"
          />
        </label>
        <button type="button" onClick={() => void reload()} disabled={busy}>
          更新
        </button>
      </div>
      <div className="card workflow-propose">
        <h2>手順書案を作る</h2>
        <label htmlFor="wf-purpose">目的</label>
        <textarea
          id="wf-purpose"
          rows={3}
          value={purpose}
          onChange={(e) => setPurpose(e.target.value)}
        />
        <button
          type="button"
          disabled={busy || !purpose.trim()}
          onClick={() =>
            void act(async () => {
              await call("workflow_propose", {
                serverId,
                projectId: project,
                sessionId: session || null,
                purpose,
              });
              setPurpose("");
            }, "手順書案を作成しました。内容を確認して承認してください。")
          }
        >
          LLM で手順書案を生成
        </button>
        <label htmlFor={sourceId}>または手順書 JSON を保存</label>
        <textarea
          id={sourceId}
          rows={5}
          value={source}
          onChange={(e) => setSource(e.target.value)}
        />
        <button
          type="button"
          disabled={busy || !source.trim()}
          onClick={() =>
            void act(async () => {
              await call("workflow_save", {
                serverId,
                projectId: project,
                sessionId: session || null,
                sourceJson: source,
              });
              setSource("");
            }, "手順書を保存しました。内容を確認して承認してください。")
          }
        >
          手順書を検証して保存
        </button>
      </div>
      <p role="status" aria-live="polite">
        {status}
      </p>
      {error && (
        <div className="card" role="alert">
          {error}
        </div>
      )}
      <div className="card">
        <h2>定義案</h2>
        {definitions.length === 0 ? (
          <p className="muted">定義案はありません。</p>
        ) : (
          <ul>
            {definitions.map((definition) => (
              <li key={definition.id}>
                <strong>{definition.title}</strong>{" "}
                <small>
                  {definition.status} / {definition.id}
                </small>
                <button
                  type="button"
                  onClick={() =>
                    setExpanded(
                      expanded === definition.id ? null : definition.id,
                    )
                  }
                >
                  詳細
                </button>
                {expanded === definition.id && (
                  <pre>{definition.sourceJson}</pre>
                )}
                {definition.status === "PROPOSED" && (
                  <>
                    <button
                      type="button"
                      disabled={busy}
                      onClick={() =>
                        void act(
                          () =>
                            call("workflow_approve", {
                              serverId,
                              id: definition.id,
                              by: "user",
                            }),
                          "手順書を承認しました。実行できます。",
                        )
                      }
                    >
                      承認
                    </button>
                    <button
                      type="button"
                      disabled={busy}
                      onClick={() =>
                        void act(
                          () =>
                            call("workflow_reject", {
                              serverId,
                              id: definition.id,
                              by: "user",
                            }),
                          "手順書を却下しました。",
                        )
                      }
                    >
                      却下
                    </button>
                  </>
                )}
                {definition.status === "APPROVED" && (
                  <button
                    type="button"
                    disabled={busy}
                    onClick={() =>
                      void act(
                        () =>
                          call("workflow_run", {
                            serverId,
                            id: definition.id,
                            sessionId: session || null,
                          }),
                        "手順書を実行しました。結果を確認してください。",
                      )
                    }
                  >
                    実行
                  </button>
                )}
              </li>
            ))}
          </ul>
        )}
      </div>
      <div className="card">
        <h2>実行と結果</h2>
        {runs.length === 0 ? (
          <p className="muted">実行はありません。</p>
        ) : (
          <ul>
            {runs.map((run) => (
              <li key={run.id}>
                <strong>{run.title}</strong>{" "}
                <small>
                  {run.status} / {run.id}
                </small>
                <ul>
                  {run.steps.map((step) => (
                    <li key={step.stepId}>
                      {step.stepId}: {step.state}
                      {step.detail ? ` (${step.detail})` : ""}
                      {step.output ? ` — ${step.output.slice(0, 120)}` : ""}
                    </li>
                  ))}
                </ul>
                {(run.status === "FAILED" || run.status === "CANCELLED") && (
                  <button
                    type="button"
                    disabled={busy}
                    onClick={() =>
                      void act(
                        () => call("workflow_retry", { serverId, id: run.id }),
                        "失敗した工程を再試行しました。",
                      )
                    }
                  >
                    再試行・チェックポイントから再開
                  </button>
                )}
                {run.status === "RUNNING" && (
                  <button
                    type="button"
                    disabled={busy}
                    onClick={() =>
                      void act(
                        () => call("workflow_cancel", { serverId, id: run.id }),
                        "停止を要求しました。",
                      )
                    }
                  >
                    停止
                  </button>
                )}
              </li>
            ))}
          </ul>
        )}
      </div>
    </section>
  );
}
