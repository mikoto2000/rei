import { useEffect, useRef, useState } from "react";
import type { Command } from "../../tauri/commands";
import { errorText, type Run } from "../../entities/models";
import type {
  WorkspaceResult,
  WorkspaceOperation,
} from "../../entities/workspace";
type Item = WorkspaceResult["items"][number];
type Action =
  "goalRun" | "goalVerify" | "goalCancel" | "goalReconcile" | "retryStop";

type StopIdentity = {
  requestId: string;
  generation: number;
  runId: string | null;
};

function generationValue(value: string): number | null {
  const number = Number(value);
  return value && Number.isSafeInteger(number) && number >= 0 ? number : null;
}

function stopStorageKey(owner: string, item: Item) {
  return (
    "rei.goal-stop." + JSON.stringify([owner, item.id, field(item, "Session")])
  );
}

// Keep the caller's identity across a lost response, until the server supplies a receipt.
function saveStop(owner: string, item: Item, identity: StopIdentity) {
  try {
    window.localStorage.setItem(
      stopStorageKey(owner, item),
      JSON.stringify(identity),
    );
  } catch {
    // Server receipts are still recoverable when client storage is unavailable.
  }
}

function forgetStop(owner: string, item: Item, requestId: string) {
  try {
    const key = stopStorageKey(owner, item);
    if (
      JSON.parse(window.localStorage.getItem(key) ?? "null")?.requestId ===
      requestId
    )
      window.localStorage.removeItem(key);
  } catch {
    // An unavailable local cache does not hide the server receipt.
  }
}

function withStopIdentity(item: Item, identity: StopIdentity): Item {
  const fields = new Map(item.fields);
  fields.set("Stop request", identity.requestId);
  fields.set("Stop request generation", String(identity.generation));
  fields.set("Stop request Run", identity.runId ?? "");
  fields.set("Stop acceptance", "UNCONFIRMED");
  fields.set("Stop result", "PENDING");
  return { ...item, fields: Array.from(fields) };
}

function recoverStop(owner: string, item: Item): Item {
  try {
    const saved = JSON.parse(
      window.localStorage.getItem(stopStorageKey(owner, item)) ?? "null",
    );
    if (
      !saved ||
      typeof saved.requestId !== "string" ||
      !saved.requestId ||
      !Number.isSafeInteger(saved.generation) ||
      saved.generation < 0 ||
      (saved.runId !== null && typeof saved.runId !== "string")
    )
      return item;
    const receiptId = field(item, "Stop request");
    if (
      receiptId === saved.requestId ||
      (receiptId && field(item, "Stop result") === "PENDING")
    ) {
      if (receiptId === saved.requestId) forgetStop(owner, item, receiptId);
      return item;
    }
    return withStopIdentity(item, saved);
  } catch {
    return item;
  }
}
const field = (item: Item, key: string) =>
  item.fields.find(([name]) => name === key)?.[1] ?? "";
export function GoalControls({
  call,
  serverId,
  projectId,
  onAccepted,
}: {
  call: Command;
  serverId: string | null;
  projectId: string;
  onAccepted: (run: Run) => void;
}) {
  const owner = JSON.stringify([serverId, projectId]);
  const generation = useRef(0);
  const busy = useRef(false);
  const [snapshot, setSnapshot] = useState<{
    owner: string;
    items: Item[];
  } | null>(null);
  const [detail, setDetail] = useState<{ owner: string; item: Item } | null>(
    null,
  );
  const [review, setReview] = useState<{
    owner: string;
    item: Item;
    action: Action;
  } | null>(null);
  const [ack, setAck] = useState(false);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [message, setMessage] = useState<string | null>(null);
  const [refresh, setRefresh] = useState(0);
  useEffect(() => {
    const revision = ++generation.current;
    setSnapshot(null);
    setDetail(null);
    setReview(null);
    setAck(false);
    setError(null);
    setMessage(null);
    busy.current = false;
    setPending(false);
    if (!serverId || !projectId) return;
    setPending(true);
    void call("workspace_execute", {
      serverId,
      operation: { operation: "goals", projectId },
    })
      .then((result) => {
        if (revision === generation.current)
          setSnapshot({
            owner,
            items: result.items.filter(
              (item) => item.id && field(item, "Project") === projectId,
            ),
          });
      })
      .catch((failure) => {
        if (revision === generation.current) setError(errorText(failure));
      })
      .finally(() => {
        if (revision === generation.current) setPending(false);
      });
    return () => {
      generation.current++;
    };
  }, [call, serverId, projectId, owner, refresh]);
  const visible = snapshot?.owner === owner ? snapshot : null;
  const selected = detail?.owner === owner ? detail.item : null;
  const confirmation = review?.owner === owner ? review : null;
  const valid = (item: Item | undefined, id: string, session?: string) =>
    !!item &&
    item.id === id &&
    field(item, "Project") === projectId &&
    !!field(item, "Session") &&
    (!session || field(item, "Session") === session);
  const inspect = async (id: string) => {
    if (!serverId || busy.current || !visible) return;
    busy.current = true;
    setPending(true);
    setReview(null);
    setDetail(null);
    setError(null);
    const revision = generation.current;
    try {
      const [state, history] = await Promise.all([
        call("workspace_execute", {
          serverId,
          operation: { operation: "goal", projectId, id },
        }),
        call("workspace_execute", {
          serverId,
          operation: { operation: "goalHistory", projectId, id },
        }),
      ]);
      if (revision !== generation.current) return;
      const item = state.items[0];
      if (
        !valid(item, id) ||
        !valid(history.items[0], id, field(item, "Session"))
      )
        throw "InvalidResponse";
      setDetail({
        owner,
        item: recoverStop(owner, {
          ...item,
          fields: [
            ...item.fields,
            ...history.items[0].fields.filter(
              ([key]) => key === "History" || key === "Attempts",
            ),
          ],
        }),
      });
    } catch (failure) {
      if (revision === generation.current) setError(errorText(failure));
    } finally {
      if (revision === generation.current) {
        busy.current = false;
        setPending(false);
      }
    }
  };
  const act = async (action: Action | "track" | "stopStatus") => {
    if (!serverId || busy.current || !visible || !selected) return;
    if (
      action !== "track" &&
      action !== "stopStatus" &&
      confirmation?.action !== action
    )
      return;
    if (action === "goalReconcile" && !ack) return;
    busy.current = true;
    setPending(true);
    setError(null);
    const revision = generation.current;
    const id = selected.id!;
    const observed = confirmation?.item ?? selected;
    const stopRequestId = field(observed, "Stop request");
    const retryStop = action === "retryStop";
    const stopGeneration = generationValue(
      field(
        observed,
        retryStop ? "Stop request generation" : "Stop generation",
      ),
    );
    const submittedStop =
      (action === "goalCancel" || retryStop) && stopGeneration !== null
        ? {
            requestId: retryStop ? stopRequestId : window.crypto.randomUUID(),
            generation: stopGeneration,
            runId:
              field(observed, retryStop ? "Stop request Run" : "Stop Run") ||
              null,
          }
        : null;
    if (submittedStop) saveStop(owner, selected, submittedStop);
    try {
      let saved = selected;
      if (action !== "track") {
        const observedGeneration = generationValue(
          field(observed, "Stop generation"),
        );
        if (action === "goalReconcile" && observedGeneration === null)
          throw "InvalidResponse";
        if (action === "retryStop" && !submittedStop) throw "InvalidResponse";
        const operation: WorkspaceOperation =
          action === "goalReconcile"
            ? {
                operation: action,
                projectId,
                id,
                expectedRunId: field(observed, "Stop Run") || "none",
                expectedGeneration: observedGeneration!,
                acknowledgeUncertainSideEffects: true,
              }
            : action === "stopStatus"
              ? {
                  operation: "goalStopStatus",
                  projectId,
                  id,
                  requestId: stopRequestId,
                }
              : action === "retryStop" ||
                  (action === "goalCancel" && submittedStop)
                ? {
                    operation: "goalCancelAt",
                    projectId,
                    id,
                    ...submittedStop!,
                  }
                : { operation: action, projectId, id };
        const result = await call("workspace_execute", { serverId, operation });
        saved = result.items[0];
        if (
          action === "stopStatus" &&
          (!stopRequestId ||
            !saved ||
            field(saved, "Stop request") !== stopRequestId)
        )
          throw "InvalidResponse";
        if (
          (action === "goalCancel" || retryStop || action === "stopStatus") &&
          saved?.id === id &&
          field(saved, "Project") === projectId &&
          field(saved, "Stop request")
        ) {
          const fields = new Map([...selected.fields, ...saved.fields]);
          if (fields.get("Saved Goal state"))
            fields.set("Status", fields.get("Saved Goal state")!);
          saved = { ...selected, fields: Array.from(fields) };
          if (
            ["ACCEPTED", "REJECTED"].includes(field(saved, "Stop acceptance"))
          )
            forgetStop(owner, selected, field(saved, "Stop request"));
        }
        if (!valid(saved, id, field(selected, "Session")))
          throw "InvalidResponse";
        if (revision === generation.current) {
          setDetail({ owner, item: saved });
          setSnapshot({
            owner,
            items: visible.items.map((item) => (item.id === id ? saved : item)),
          });
          setMessage(
            field(saved, "Stop acceptance") === "REJECTED"
              ? "停止要求 REJECTED"
              : field(saved, "Stop request")
                ? `停止要求 ${field(saved, "Stop acceptance")} / ${field(saved, "Stop result")}`
                : "Goalの状態を更新しました。",
          );
        }
      }
      if (action === "track" || (action === "goalRun" && field(saved, "Run"))) {
        const run = await call("goal_track", {
          serverId,
          projectId,
          goalId: id,
        });
        if (
          run.serverId !== serverId ||
          run.projectId !== projectId ||
          run.sessionId !== field(selected, "Session")
        )
          throw "InvalidResponse";
        onAccepted(run);
        if (revision === generation.current)
          setMessage(`接続したGoal Run: ${run.runId}`);
      }
    } catch (failure) {
      if (revision === generation.current) {
        setError(
          errorText(failure) +
            " 自動再送は行いません。Goalを更新して状態と履歴を確認し、受け付けられたRunは既存Runの追跡で確認してください。",
        );
        if (submittedStop) {
          setDetail({
            owner,
            item: withStopIdentity(selected, submittedStop),
          });
        } else if (action !== "stopStatus") {
          setDetail(null);
          setSnapshot(null);
        }
      }
    } finally {
      if (revision === generation.current) {
        setReview(null);
        setAck(false);
        busy.current = false;
        setPending(false);
      }
    }
  };
  const startReview = (action: Action) => {
    if (selected) {
      setReview({ owner, item: selected, action });
      setAck(false);
    }
  };
  return (
    <section className="attention-pane" aria-label="Goalの管理">
      <h2>Goal</h2>
      <p>
        保存したGoalの完了条件・予算・履歴を確認して操作します。不確定Runの照合は予算を回復せず、再実行も行いません。
      </p>
      <button
        disabled={!serverId || !projectId || pending}
        onClick={() => setRefresh((value) => value + 1)}
      >
        Goalを更新
      </button>
      {pending && <p role="status">Goalを処理中…</p>}
      {error && <p role="alert">{error}</p>}
      {message && <p role="status">{message}</p>}
      {visible?.items.length === 0 && <p>保存されたGoalはありません。</p>}
      {visible?.items.map((item) => (
        <article className="card" key={item.id!}>
          <h3>{item.title}</h3>
          <p>
            {field(item, "Status")} / Session: {field(item, "Session")} / Runs:{" "}
            {field(item, "Runs")} / LLM calls: {field(item, "LLM calls")}
          </p>
          <button disabled={pending} onClick={() => void inspect(item.id!)}>
            Goalを確認
          </button>
        </article>
      ))}
      {selected && (
        <article className="card">
          <h3>Goalの現在状態と履歴</h3>
          <p>{selected.title}</p>
          {selected.fields.map(([key, value], index) => (
            <div key={`${key}:${index}`}>
              <h4>{key}</h4>
              <pre>{value}</pre>
            </div>
          ))}
          {!["RUNNING", "CANCELLED", "COMPLETED"].includes(
            field(selected, "Status"),
          ) && (
            <button disabled={pending} onClick={() => startReview("goalRun")}>
              Goalの実行内容を確認
            </button>
          )}
          <button disabled={pending} onClick={() => startReview("goalVerify")}>
            完了条件の検証内容を確認
          </button>
          {!["CANCELLED", "COMPLETED"].includes(field(selected, "Status")) &&
            !(
              field(selected, "Stop acceptance") === "ACCEPTED" &&
              field(selected, "Stop result") === "PENDING" &&
              field(selected, "Stop request generation") ===
                field(selected, "Stop generation")
            ) && (
              <button
                disabled={pending}
                onClick={() => startReview("goalCancel")}
              >
                Goalの取消内容を確認
              </button>
            )}
          {field(selected, "Status") === "RUNNING" &&
            field(selected, "Stop generation") && (
              <button
                disabled={pending}
                onClick={() => startReview("goalReconcile")}
              >
                不確定Runの照合内容を確認
              </button>
            )}
          {field(selected, "Run") && (
            <button disabled={pending} onClick={() => void act("track")}>
              Goalの既存Runを追跡
            </button>
          )}
          {field(selected, "Stop request") &&
            field(selected, "Stop acceptance") !== "REJECTED" && (
              <button disabled={pending} onClick={() => void act("stopStatus")}>
                停止要求を照会
              </button>
            )}
          {field(selected, "Stop request") &&
            field(selected, "Stop acceptance") !== "REJECTED" &&
            field(selected, "Stop request generation") &&
            field(selected, "Stop result") === "PENDING" && (
              <button
                disabled={pending}
                onClick={() => startReview("retryStop")}
              >
                同じ停止要求の再送内容を確認
              </button>
            )}
        </article>
      )}
      {confirmation && (
        <aside className="card" aria-label="Goal操作の確認">
          <h3>
            {
              {
                goalRun: "保存したSessionでGoalを実行しますか？",
                goalVerify:
                  "完了条件を検証しますか？一致したGoalは完了状態になります。",
                goalCancel: "Goalを取り消しますか？",
                retryStop: "同じ停止要求を再送しますか？",
                goalReconcile:
                  "結果不明のRunを照合し、Goalを一時停止しますか？",
              }[confirmation.action]
            }
          </h3>
          <p>{confirmation.item.title}</p>
          <p>
            Project: {projectId} / Session:{" "}
            {field(confirmation.item, "Session")} / Run:{" "}
            {field(
              confirmation.item,
              confirmation.action === "goalReconcile"
                ? "Stop Run"
                : confirmation.action === "retryStop"
                  ? "Stop request Run"
                  : confirmation.action === "goalCancel" &&
                      field(confirmation.item, "Stop generation")
                    ? "Stop Run"
                    : "Run",
            ) || "未着手"}
          </p>
          {confirmation.action === "retryStop" && (
            <p>
              停止要求の世代{" "}
              {field(confirmation.item, "Stop request generation")}
            </p>
          )}
          {confirmation.action === "goalReconcile" && (
            <p>照合対象の世代 {field(confirmation.item, "Stop generation")}</p>
          )}
          <pre>{field(confirmation.item, "Criteria")}</pre>
          <p>
            Runs: {field(confirmation.item, "Runs")} / LLM calls:{" "}
            {field(confirmation.item, "LLM calls")}
          </p>
          {confirmation.action === "goalReconcile" && (
            <label>
              <input
                type="checkbox"
                checked={ack}
                disabled={pending}
                onChange={(event) => setAck(event.target.checked)}
              />
              現在の成果物と履歴を確認し、不明な副作用を確認したうえで照合します。実行中Runは先に通常のRun操作で停止してください。
            </label>
          )}
          <button
            disabled={
              pending || (confirmation.action === "goalReconcile" && !ack)
            }
            onClick={() => void act(confirmation.action)}
          >
            このGoal操作を実行
          </button>
          <button disabled={pending} onClick={() => setReview(null)}>
            Goal操作に戻る
          </button>
        </aside>
      )}
    </section>
  );
}
