import { useEffect, useRef, useState } from "react";
import type { Command } from "../../tauri/commands";
import { errorText, type Project } from "../../entities/models";
import { AutonomousNotices } from "../autonomous/AutonomousNotices";
import type {
  WorkspaceOperation,
  WorkspaceResult,
} from "../../entities/workspace";
type Item = WorkspaceResult["items"][number];
const field = (item: Item, key: string) =>
  item.fields.find(([name]) => name === key)?.[1] ?? "";
export function Attention({
  call,
  serverId,
  projects,
  sessionId,
  onOpenAutonomousDraft,
}: {
  sessionId?: string;
  call: Command;
  serverId: string | null;
  projects: Project[];
  onOpenAutonomousDraft?: (serverId: string, draftId: string) => void;
}) {
  const [project, setProject] = useState(projects[0]?.id ?? "");
  const [snapshot, setSnapshot] = useState<{
    owner: string;
    notices: Item[];
    approvals: Item[];
  } | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [pending, setPending] = useState(false);
  const [review, setReview] = useState<Item | null>(null);
  const [inference, setInference] = useState<{
    approval: Item;
    view: Item;
  } | null>(null);
  const [accepted, setAccepted] = useState<string | null>(null);
  const [refresh, setRefresh] = useState(0);
  const generation = useRef(0);
  const busy = useRef(false);
  const owner = JSON.stringify([serverId, project, sessionId]);
  useEffect(() => {
    generation.current++;
    setProject(projects[0]?.id ?? "");
    setSnapshot(null);
    setReview(null);
    setInference(null);
    setAccepted(null);
    busy.current = false;
    setPending(false);
  }, [serverId, projects]);
  useEffect(() => {
    const revision = ++generation.current;
    setSnapshot(null);
    setReview(null);
    setInference(null);
    setError(null);
    setPending(false);
    busy.current = false;
    if (!serverId || !projects.some((p) => p.id === project)) return;
    setPending(true);
    void Promise.allSettled([
      call("workspace_execute", {
        serverId,
        operation: { operation: "attention", projectId: project },
      }),
      call("workspace_execute", {
        serverId,
        operation: { operation: "approvals", projectId: project },
      }),
    ]).then((results) => {
      if (revision !== generation.current) return;
      const read = (index: number) => {
        const result = results[index];
        return result.status === "fulfilled"
          ? result.value.items.filter(
              (i) =>
                field(i, "Project") === project &&
                (!sessionId || field(i, "Session") === sessionId),
            )
          : [];
      };
      setSnapshot({ owner, notices: read(0), approvals: read(1) });
      setPending(false);
      const failure = results.find((r) => r.status === "rejected");
      if (failure?.status === "rejected") setError(errorText(failure.reason));
    });
    return () => {
      generation.current++;
    };
  }, [call, serverId, project, projects, owner, refresh, sessionId]);
  const mutate = async (operation: WorkspaceOperation) => {
    if (
      !serverId ||
      busy.current ||
      snapshot?.owner !== owner ||
      !projects.some((p) => p.id === project)
    )
      return;
    busy.current = true;
    setPending(true);
    setError(null);
    const revision = generation.current;
    try {
      await call("workspace_execute", { serverId, operation });
      if (revision === generation.current) {
        if (operation.operation === "approvalContinue") setAccepted(owner);
        setReview(null);
        setInference(null);
        setRefresh((value) => value + 1);
      }
    } catch (failure) {
      if (revision === generation.current) setError(errorText(failure));
    } finally {
      if (revision === generation.current) {
        busy.current = false;
        setPending(false);
      }
    }
  };
  const openReview = async (item: Item | undefined) => {
    if (!item?.id || !serverId || busy.current || snapshot?.owner !== owner)
      return;
    setReview(item);
    setInference(null);
    if (item.title !== "inferenceExport") return;
    busy.current = true;
    setPending(true);
    setError(null);
    const revision = generation.current;
    try {
      const response = await call("workspace_execute", {
        serverId,
        operation: {
          operation: "approvalInference",
          projectId: project,
          id: item.id,
        },
      });
      if (revision !== generation.current) return;
      const view = response.items[0];
      if (
        response.items.length !== 1 ||
        view.id !== item.id ||
        field(view, "Project") !== project ||
        !field(view, "Destination") ||
        !field(view, "Input") ||
        !field(view, "Tools") ||
        !/^[0-9a-f]{64}$/.test(field(view, "ContentFingerprint"))
      )
        throw "InvalidResponse";
      setInference({ approval: item, view });
    } catch {
      if (revision === generation.current)
        setError("送信先と入力を確認できないため、承認できません。");
    } finally {
      if (revision === generation.current) {
        busy.current = false;
        setPending(false);
      }
    }
  };
  const inferenceReview = review?.title === "inferenceExport";
  const preview = inference?.approval === review ? inference?.view : undefined;
  const reviewedInput = preview
    ? { reviewedContentFingerprint: field(preview, "ContentFingerprint") }
    : {};
  const visible =
    serverId &&
    projects.some((p) => p.id === project) &&
    snapshot?.owner === owner
      ? snapshot
      : null;
  return (
    <section className="page narrow attention-pane" aria-label="Inboxと承認">
      <h1>Inbox・承認</h1>
      {onOpenAutonomousDraft && (
        <AutonomousNotices
          call={call}
          serverId={serverId}
          onOpenDraft={onOpenAutonomousDraft}
        />
      )}
      <label>
        Project
        <select
          aria-label="InboxのProject"
          value={project}
          onChange={(event) => setProject(event.target.value)}
          disabled={!serverId}
        >
          {projects.map((p) => (
            <option key={p.id} value={p.id}>
              {p.name}
            </option>
          ))}
        </select>
      </label>
      <button
        disabled={!serverId || pending || !project}
        onClick={() => setRefresh((v) => v + 1)}
      >
        更新
      </button>
      {!serverId && <p>サーバーを選択し、認証を解除してください。</p>}
      {error && <p role="alert">{error}</p>}
      {accepted === owner && (
        <p role="status">
          続行を受け付けました。保存した呼び出しから再開します。
        </p>
      )}
      {pending && <p role="status">処理中…</p>}
      <h2>通知</h2>
      {visible?.notices.length === 0 && <p>未確認の通知はありません。</p>}
      {visible?.notices.map((item) => (
        <article className="card" key={item.id ?? item.title}>
          <h3>{item.title}</h3>
          <p style={{ whiteSpace: "pre-wrap" }}>{field(item, "Message")}</p>
          <p>
            Session: {field(item, "Session")} / Run:{" "}
            {field(item, "Run") || "なし"} / 対象: {field(item, "Reference")}
          </p>
          {item.title === "APPROVAL_REQUIRED" &&
            visible.approvals.some(
              (a) => a.id === field(item, "Reference"),
            ) && (
              <button
                disabled={pending}
                onClick={() =>
                  void openReview(
                    visible.approvals.find(
                      (a) => a.id === field(item, "Reference"),
                    ),
                  )
                }
              >
                承認内容の詳細
              </button>
            )}
          {item.id && field(item, "Status") === "OPEN" && (
            <button
              disabled={pending}
              onClick={() =>
                void mutate({
                  operation: "attentionAck",
                  projectId: project,
                  id: item.id!,
                })
              }
            >
              通知を確認済みにする
            </button>
          )}
        </article>
      ))}
      <h2>Toolの承認</h2>
      <p>
        「承認して続行」は、表示した呼び出しを一度だけ実行して作業を再開します。通知の確認や承認のみでは再開しません。
      </p>
      {visible?.approvals.length === 0 && <p>有効な承認要求はありません。</p>}
      {visible?.approvals.map((item) => (
        <article className="card" key={item.id ?? item.title}>
          <h3>{item.title}</h3>
          {item.title !== "inferenceExport" && (
            <pre>{field(item, "Arguments")}</pre>
          )}
          <p>
            Session: {field(item, "Session")} / Run: {field(item, "Run")} /
            期限: {field(item, "Expires")} / {field(item, "Status")}
          </p>
          {field(item, "Continuation") && (
            <p>続行状態: {field(item, "Continuation")}</p>
          )}
          {field(item, "Continuation") === "UNKNOWN" && (
            <p role="alert">
              実行結果が不明です。作業結果とチェックポイントを確認してください。自動再実行は行いません。
            </p>
          )}
          {field(item, "Continuation") === "EXPIRED" && (
            <p>承認期限が切れたため実行しませんでした。</p>
          )}
          {field(item, "Status") === "APPROVED" &&
            field(item, "Continuation") === "WAITING_APPROVAL" && (
              <button
                disabled={pending}
                onClick={() =>
                  item.title === "inferenceExport"
                    ? void openReview(item)
                    : void mutate({
                        operation: "approvalContinue",
                        projectId: project,
                        id: item.id!,
                      })
                }
              >
                承認済みの呼び出しから続行
              </button>
            )}
          {item.id && field(item, "Status") === "PENDING" && (
            <>
              <button disabled={pending} onClick={() => void openReview(item)}>
                承認内容を確認
              </button>
              <button
                disabled={pending}
                onClick={() =>
                  void mutate({
                    operation: "approvalDecision",
                    projectId: project,
                    id: item.id!,
                    approved: false,
                  })
                }
              >
                拒否
              </button>
            </>
          )}
        </article>
      ))}
      {review && visible?.approvals.includes(review) && (
        <aside className="card" aria-label="承認の確認">
          <h2>
            {inferenceReview
              ? "推論の送信内容を確認"
              : "このTool呼び出しを一回だけ承認しますか？"}
          </h2>
          {!inferenceReview && <pre>{field(review, "Arguments")}</pre>}
          {preview && (
            <>
              <h3>送信先</h3>
              <pre>{field(preview, "Destination")}</pre>
              <h3>送信する入力</h3>
              <pre>{field(preview, "Input")}</pre>
              <h3>ツール定義</h3>
              <pre>{field(preview, "Tools")}</pre>
            </>
          )}
          <p>
            Project: {project} / Session: {field(review, "Session")} / Run:{" "}
            {field(review, "Run")}
          </p>
          <button
            disabled={
              pending ||
              (inferenceReview && !preview) ||
              !["WAITING_APPROVAL", "QUEUED"].includes(
                field(review, "Continuation"),
              )
            }
            onClick={() =>
              void mutate({
                operation: "approvalContinue",
                projectId: project,
                id: review.id!,
                ...reviewedInput,
              })
            }
          >
            承認して続行
          </button>
          <button
            disabled={
              pending ||
              (inferenceReview &&
                (!preview || field(review, "Status") !== "PENDING"))
            }
            onClick={() =>
              void mutate({
                operation: "approvalDecision",
                projectId: project,
                id: review.id!,
                approved: true,
                ...reviewedInput,
              })
            }
          >
            一回だけ承認
          </button>
          <button disabled={pending} onClick={() => setReview(null)}>
            戻る
          </button>
        </aside>
      )}
    </section>
  );
}
