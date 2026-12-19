import { runStatusLabel, modeLabel, streamLabel } from "../../shared/labels";
import { Answer, CopyText } from "../../shared/Answer";
import { RunActivity, RunTimeline } from "./RunActivity";
import { timeline } from "../history/timeline";
import { useCallback, useEffect, useRef, useState } from "react";
import { LlmControls } from "./LlmControls";
import { Avatar } from "../../shared/Avatar";
import {
  activeRuns,
  canSubmit,
  errorText,
  type Conversation,
  type Run,
  type RunMode,
  type ConversationTurn,
} from "../../entities/models";
import type { HistoryState } from "../history/pagination";
import type { ArtifactSelection } from "../../entities/artifacts";
import { emptyDraft, type Draft } from "./drafts";
import type { Command } from "../../tauri/commands";
interface Props {
  llmCall?: Command;
  draft?: Draft;
  onDraft?: (draft: Draft) => void;
  onArtifacts?: (selection: ArtifactSelection) => void;
  userAvatar?: string | null;
  conversation: Conversation;
  projectName: string;
  runs: Run[];
  pending: boolean;
  error: string | null;
  onSend: (message: string, mode?: RunMode) => Promise<boolean>;
  onInput?: (run: Run, message: string) => Promise<boolean>;
  onTargetInput?: (runId: string, message: string) => Promise<boolean>;
  guidanceChoices?: string[];
  guidanceAccepted?: string | null;
  onStop: (run: Run) => void;
  onContinue: () => void;
  onRefresh: (run: Run) => void;
  onSubscribe: (run: Run) => void;
  selectedRun?: string;
  history?: HistoryState<ConversationTurn>;
  onMoreHistory?: () => void;
  onRetryHistory?: () => void;
  onRefreshHistory?: () => void;
}
export function Chat({
  llmCall,
  draft,
  onDraft,
  userAvatar,
  conversation,
  projectName,
  runs,
  pending,
  error,
  onSend,
  onInput,
  onTargetInput,
  guidanceChoices,
  guidanceAccepted,
  onStop,
  onContinue,
  onRefresh,
  onSubscribe,
  selectedRun,
  history,
  onMoreHistory,
  onRetryHistory,
  onRefreshHistory,
  onArtifacts,
}: Props) {
  const [llmBusy, setLlmBusy] = useState(false);
  const llmBusyRef = useRef(false);
  const submitting = useRef(false);
  const selectionBusy = useCallback((busy: boolean) => {
    llmBusyRef.current = busy;
    setLlmBusy(busy);
  }, []);
  const messageRef = useRef<HTMLTextAreaElement>(null);
  const [advanced, setAdvanced] = useState(draft?.mode === "INTERVENTION");
  const [showEvents, setShowEvents] = useState(true);
  const [localDraft, setLocalDraft] = useState<Draft>(emptyDraft);
  const currentDraft = draft ?? localDraft;
  const { message, mode, targetRun } = currentDraft;
  const latestDraft = useRef(currentDraft);
  useEffect(() => {
    latestDraft.current = currentDraft;
  }, [currentDraft]);
  const updateDraft = (patch: Partial<Draft>) => {
    const next = { ...latestDraft.current, ...patch };
    latestDraft.current = next;
    setLocalDraft(next);
    onDraft?.(next);
  };
  const setMessage = (message: string) => updateDraft({ message });
  const setMode = (mode: Draft["mode"]) => updateDraft({ mode });
  const setTargetRun = (targetRun: string) =>
    updateDraft({ targetRun, mode: "INTERVENTION" });
  const inputTargets = runs.filter(
    (r) => r.conversationId === conversation.localId && r.status === "RUNNING",
  );
  const choiceRequired = mode === "AUTO" && !!guidanceChoices?.length;
  const guidanceMode = mode === "INTERVENTION" || choiceRequired;
  const targetIds = choiceRequired
    ? guidanceChoices!
    : [
        ...new Set([
          ...(guidanceChoices ?? []),
          ...inputTargets.map((run) => run.runId),
        ]),
      ];
  const inputTarget = inputTargets.find((r) => r.runId === targetRun);
  const targetKnown = targetIds.includes(targetRun);
  const submitDisabled =
    (mode !== "INTERVENTION" && llmBusy) ||
    !canSubmit(conversation.localId, message, runs, pending) ||
    error === "SessionNotFound" ||
    history?.error === "SessionNotFound" ||
    choiceRequired ||
    (mode === "INTERVENTION" &&
      (!targetKnown || (!onTargetInput && (!onInput || !inputTarget))));
  return (
    <section className="chat-page">
      <header className="page-heading">
        <div>
          <p className="eyebrow">CONVERSATION</p>
          <h1>{conversation.title}</h1>
          {conversation.sessionId && (
            <>
              <small>
                更新日時:{" "}
                {new Date(conversation.lastAccessedAt).toLocaleString()}
              </small>
              <details className="session-identity">
                <summary>会話の識別子</summary>
                <code>{conversation.sessionId}</code>
              </details>
            </>
          )}
        </div>
        <span className="pill">
          {projectName}
          {conversation.sessionId ? " 🔒" : ""}
        </span>
      </header>
      <LlmControls
        serverId={conversation.serverProfileId}
        call={llmCall}
        disabled={pending}
        onBusy={selectionBusy}
      />
      <div className="transcript">
        {conversation.sessionId && onRefreshHistory && (
          <button
            onClick={onRefreshHistory}
            disabled={history?.loadingInitial || history?.refreshing}
          >
            履歴を更新
          </button>
        )}
        {history?.loadingInitial && (
          <p role="status">メッセージを読み込んでいます…</p>
        )}
        {history?.error && (
          <div role="alert" className="notice">
            {errorText(history.error)}{" "}
            {history.stale && "最後に取得した履歴です（未同期）。"}
            <button onClick={onRetryHistory}>履歴を再試行</button>
          </div>
        )}
        {!runs.length &&
          !history?.items.length &&
          !history?.loadingInitial &&
          !history?.error && (
            <div className="empty">
              <Avatar role="assistant" className="welcome-avatar" />
              <h2>れいと、次の一歩へ。</h2>
              <p>コードの調査や作業を依頼してください。</p>
              <small>
                {conversation.sessionId
                  ? "この会話にはまだメッセージがありません。"
                  : "最初の送信で新しい会話を作成します。"}
              </small>
            </div>
          )}
        {timeline(history?.items ?? [], runs).map(({ turn, run }) =>
          run ? (
            <article
              key={run.runId}
              id={`run-${run.runId}`}
              className={`turn ${selectedRun === run.runId ? "highlight" : ""}`}
            >
              <div className="message user">
                <span className="message-label">
                  <Avatar role="user" src={userAvatar} />
                  YOU
                </span>
                <p>{run.prompt}</p>
              </div>
              <div className="message assistant">
                <div className="message-heading">
                  <span className="message-label">
                    <Avatar role="assistant" />
                    REI
                  </span>
                  <span className={`status ${run.status.toLowerCase()}`}>
                    {runStatusLabel(run.status)}
                  </span>
                  {run.mode && (
                    <span className="pill">{modeLabel(run.mode)}</span>
                  )}
                  <span className="muted">{streamLabel(run.streamState)}</span>
                </div>
                {run.incomplete && (
                  <p className="notice">
                    イベント履歴の一部を取得できませんでした。表示内容は不完全です。
                  </p>
                )}
                {run.timeline?.length ? (
                  <>
                    <button
                      className="quiet"
                      onClick={() => setShowEvents((current) => !current)}
                    >
                      {showEvents ? "作業ログを隠す" : "作業ログを表示"}
                    </button>
                    <RunTimeline run={run} showEvents={showEvents} />
                    <CopyText
                      text={turn?.assistantMessage ?? run.assistantText}
                      label="回答をコピー"
                    />
                    {run.incomplete &&
                      !activeRuns([run]).length &&
                      turn?.assistantMessage &&
                      turn.assistantMessage !== run.assistantText && (
                        <div className="answer">
                          <small>保存済みの最終回答</small>
                          <Answer text={turn.assistantMessage} />
                        </div>
                      )}
                  </>
                ) : (
                  <>
                    <Answer
                      text={
                        (turn?.assistantMessage != null &&
                        !activeRuns([run]).length
                          ? turn.assistantMessage
                          : run.assistantText) ||
                        (!activeRuns([run]).length
                          ? "回答テキストはありません。"
                          : "れいが作業しています…")
                      }
                    />
                    <RunActivity run={run} />
                  </>
                )}
                {!!run.workingSet.length && (
                  <details className="activity">
                    <summary>
                      参照中のファイル · {run.workingSet.length}
                    </summary>
                    {run.workingSet.map((item) => (
                      <p key={item.id} className="file-path">
                        {item.path || item.identifier}{" "}
                        <small>{item.kind}</small>
                      </p>
                    ))}
                  </details>
                )}
                {run.status === "UNKNOWN" && (
                  <p className="notice">
                    実行結果が不明です。自動では再実行しません。保存済み状態を確認してから再開してください。
                  </p>
                )}
                {run.failure && run.status !== "UNKNOWN" && (
                  <p className="notice">Run が失敗しました。</p>
                )}
                {run.error && <p className="muted">{errorText(run.error)}</p>}
                <div className="run-actions">
                  {onInput && run.status === "RUNNING" && (
                    <button
                      type="button"
                      onClick={() => {
                        updateDraft({
                          mode: "INTERVENTION",
                          targetRun: run.runId,
                        });
                        setAdvanced(true);
                        messageRef.current?.focus();
                      }}
                    >
                      この作業に追加指示
                    </button>
                  )}
                  <small>Run {run.runId.slice(0, 8)}</small>
                  {onArtifacts && (
                    <button
                      onClick={() =>
                        onArtifacts({
                          projectId: run.projectId,
                          sessionId: run.sessionId,
                          runId: run.runId,
                        })
                      }
                    >
                      この作業の生成物
                    </button>
                  )}
                  <button className="quiet" onClick={() => onRefresh(run)}>
                    状態を更新
                  </button>
                  {activeRuns([run]).length > 0 && (
                    <>
                      <button
                        className="danger"
                        disabled={run.cancelRequested}
                        onClick={() => onStop(run)}
                      >
                        {run.cancelRequested ? "キャンセル要求済み" : "停止"}
                      </button>
                      {run.streamState === "CLOSED" && (
                        <button onClick={() => onSubscribe(run)}>再接続</button>
                      )}
                    </>
                  )}
                </div>
              </div>
            </article>
          ) : turn ? (
            <article className="turn" key={turn.runId}>
              <time className="muted" dateTime={turn.createdAt}>
                {new Date(turn.createdAt).toLocaleString()}
              </time>
              {turn.userMessage && (
                <div className="message user">
                  <span className="message-label">
                    <Avatar role="user" src={userAvatar} />
                    YOU
                  </span>
                  <p>{turn.userMessage}</p>
                </div>
              )}
              <div className="message assistant">
                <span className="message-label">
                  <Avatar role="assistant" />
                  REI
                </span>
                <Answer
                  text={
                    turn.assistantMessage ?? "応答はまだ記録されていません。"
                  }
                />
                {onArtifacts && (
                  <button
                    onClick={() =>
                      onArtifacts({
                        projectId: conversation.projectId,
                        sessionId: conversation.sessionId,
                        runId: turn.runId,
                      })
                    }
                  >
                    この作業の生成物
                  </button>
                )}
              </div>
            </article>
          ) : null,
        )}
        {history?.nextCursor && (
          <button
            className="load-more"
            onClick={onMoreHistory}
            disabled={history.loadingMore || history.refreshing}
          >
            {history.loadingMore ? "読み込み中…" : "次のメッセージを読み込む"}
          </button>
        )}
        {history?.error === "SessionNotFound" && (
          <button onClick={onContinue}>新しい会話として続ける</button>
        )}
      </div>
      <div className="composer-area">
        {error && (
          <div className="notice" role="alert">
            {errorText(error)}
            {error === "GuidanceAcceptanceUnconfirmed" &&
              guidanceChoices?.length === 1 && (
                <div>対象 Run {guidanceChoices[0]}</div>
              )}
            {error === "SessionNotFound" && (
              <button onClick={onContinue}>新しい会話として続ける</button>
            )}
          </div>
        )}
        {guidanceAccepted && (
          <div role="status">
            Run {guidanceAccepted} に追加指示を受け付けました。
          </div>
        )}
        {choiceRequired && !error && (
          <div className="notice" role="status">
            追加指示の対象 Run を選択してください。
          </div>
        )}
        <form
          className="composer"
          onSubmit={async (e) => {
            e.preventDefault();
            if (
              submitDisabled ||
              submitting.current ||
              (mode !== "INTERVENTION" && llmBusyRef.current)
            )
              return;
            submitting.current = true;
            try {
              const accepted = await (mode === "INTERVENTION"
                ? onTargetInput
                  ? onTargetInput(targetRun, message)
                  : onInput!(inputTarget!, message)
                : mode === "AUTO"
                  ? onSend(message)
                  : onSend(message, mode));
              if (accepted && latestDraft.current.message === message)
                setMessage("");
            } finally {
              submitting.current = false;
            }
          }}
        >
          <details
            open={advanced || choiceRequired}
            onToggle={(event) => setAdvanced(event.currentTarget.open)}
          >
            <summary>
              送信オプション ·{" "}
              {mode === "INTERVENTION"
                ? "追加指示"
                : mode === "AUTO"
                  ? "通常送信"
                  : mode === "EXCLUSIVE"
                    ? "新規依頼"
                    : mode === "CONVERSATION"
                      ? "相談"
                      : "読み取り調査"}
            </summary>
            <label htmlFor="run-mode">送信方法</label>
            <select
              id="run-mode"
              value={mode}
              onChange={(e) => setMode(e.target.value as Draft["mode"])}
            >
              <option value="AUTO">通常送信</option>
              <option value="EXCLUSIVE">新規依頼</option>
              <option value="CONVERSATION">
                相談（Toolを使わず並行して回答）
              </option>
              <option value="READ_ONLY">
                読み取り（書き込みせず並行して調査）
              </option>
              {onInput && (
                <option value="INTERVENTION">実行中の作業への追加指示</option>
              )}
            </select>
            {guidanceMode && (
              <>
                <label htmlFor="input-run">追加指示の対象作業</label>
                <select
                  id="input-run"
                  value={choiceRequired ? "" : targetRun}
                  onChange={(e) => setTargetRun(e.target.value)}
                >
                  <option value="">対象Runを選択</option>
                  {targetIds.map((id) => (
                    <option key={id} value={id}>
                      {id}
                      {inputTargets
                        .find((run) => run.runId === id)
                        ?.prompt.slice(0, 80)
                        ? ` — ${inputTargets.find((run) => run.runId === id)!.prompt.slice(0, 80)}`
                        : ""}
                    </option>
                  ))}
                </select>
              </>
            )}
          </details>
          <label className="sr-only" htmlFor="message">
            メッセージ
          </label>
          <textarea
            id="message"
            ref={messageRef}
            value={message}
            onChange={(e) => setMessage(e.target.value)}
            onKeyDown={(e) => {
              if (
                e.key !== "Enter" ||
                e.shiftKey ||
                e.nativeEvent.isComposing ||
                e.nativeEvent.keyCode === 229
              )
                return;
              e.preventDefault();
              if (!e.repeat && !submitDisabled)
                e.currentTarget.form?.requestSubmit();
            }}
            placeholder="れいに依頼する…"
            rows={3}
          />
          <div className="composer-footer">
            <small>
              Enterで送信・Shift+Enterで改行
              <br />
              {conversation.sessionId
                ? "同じ会話で続けます"
                : "最初の送信で会話を作成します"}
            </small>
            <button className="primary" disabled={submitDisabled}>
              {pending ? "送信中…" : "送信"}
            </button>
          </div>
        </form>
      </div>
    </section>
  );
}
