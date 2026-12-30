import type {
  RunDiagnosticDetail,
  RunDiagnosticState,
  RunDiagnosticTiming,
} from "../../entities/runDiagnostics";
import type { StreamState } from "../../entities/models";
import { runStatusLabel, streamLabel } from "../../shared/labels";

const phases = new Map(
  Object.entries({
    AGENT_RUN_STARTED: "Run 開始",
    EXECUTION_STARTED: "実行開始",
    AGENT_RUN_COMPLETED: "Run 完了",
    EXECUTION_COMPLETED: "実行完了",
    AGENT_RUN_FAILED: "Run 失敗イベント",
    EXECUTION_FAILED: "実行失敗イベント",
    RUN_OUTCOME_UNKNOWN: "実行結果不明の終端通知",
    AGENT_RUN_CANCELLED: "Run 取消",
    EXECUTION_CANCELLED: "実行取消",
    PROGRESS_DETECTED: "進捗を検出",
    LLM_REQUEST_STARTED: "LLM リクエスト開始",
    LLM_REQUEST_FAILED: "LLM リクエスト失敗",
    LLM_RESPONSE_FIRST_TOKEN: "LLM の応答を受信",
    LLM_RESPONSE_COMPLETED: "LLM の応答完了",
    TOOL_STARTED: "ツール処理開始",
    TOOL_COMPLETED: "ツール処理完了",
    TOOL_FAILED: "ツール処理失敗",
    MESSAGE_COMPLETED: "メッセージの生成完了",
    HISTORY_SEARCH_COMPLETED: "履歴検索完了",
    WORKING_SET_SEARCH_STARTED: "作業資料の検索開始",
    WORKING_SET_SEARCH_COMPLETED: "作業資料の検索完了",
    MEMORY_RETRIEVAL_COMPLETED: "記憶検索完了",
    TASK_COMPLETED: "工程完了",
    SUBAGENT_COMPLETED: "サブエージェントの処理完了",
  }),
);

const failures = new Map(
  Object.entries({
    output_limit: "出力の上限に達しました",
    context_hard_limit: "コンテキストの上限に達しました",
    stagnated: "進捗判定で停滞が記録されました",
    llm_call_budget_exceeded: "LLM 呼び出しの上限に達しました",
    tool_argument_repair_exhausted: "ツール引数の修正上限に達しました",
    token_budget_exceeded: "トークンの上限に達しました",
    token_usage_unknown: "トークン使用量を取得できませんでした",
    replan_budget_exceeded: "再計画の上限に達しました",
    resume_batch_commit_exhausted: "部分成果の保存試行が上限に達しました",
    review_partial: "レビュー対象の一部しか確認できませんでした",
    run_timeout: "Run のタイムアウトが記録されました",
    connection_lost: "実行時の通信切断が記録されました",
  }),
);

const categories = new Map(
  Object.entries({
    LLM: "LLM",
    TOOL: "ツール",
    SEARCH: "検索",
    APPROVAL_WAIT: "承認待ち",
    RETRY: "再試行",
    COMPLETION_VALIDATION: "完了条件の検証",
    OTHER: "その他",
  }),
);

export function diagnosticRunLabel(run: RunDiagnosticState) {
  return run.status === "WAITING"
    ? "待機中・理由不明"
    : runStatusLabel(run.status);
}

export function diagnosticTime(value: string | null) {
  if (!value) return "未取得";
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? "未取得" : date.toLocaleString("ja-JP");
}

function duration(millis: number) {
  if (millis > 0 && millis < 0.01) return "0.01 ms 未満";
  if (millis < 1000)
    return `${millis.toLocaleString("ja-JP", { maximumFractionDigits: 2 })} ms`;
  if (millis < 60_000)
    return `${(millis / 1000).toLocaleString("ja-JP", { maximumFractionDigits: 2 })} 秒`;
  const hours = Math.floor(millis / 3_600_000);
  const minutes = Math.floor((millis / 60_000) % 60);
  const seconds = Math.floor((millis / 1000) % 60);
  return `${hours ? `${hours}時間 ` : ""}${minutes}分 ${seconds}秒`;
}

const nanos = (value: number) => duration(value / 1_000_000);

function TimingBreakdown({ timing }: { timing: RunDiagnosticTiming }) {
  const summary = timing.summary;
  return (
    <>
      {timing.incomplete && (
        <p>
          暫定・不完全な計測です。実行中、終了未記録、または記録の省略が含まれます。
        </p>
      )}
      <dl className="diagnostic-facts">
        <dt>占有時間（全カテゴリの和集合）</dt>
        <dd>{nanos(summary.occupiedNanos)}</dd>
        <dt>延べ処理時間</dt>
        <dd>{nanos(summary.workNanos)}</dd>
        <dt>重複した区間</dt>
        <dd>{nanos(summary.overlapNanos)}</dd>
        <dt>異なるカテゴリが重複した区間</dt>
        <dd>{nanos(summary.crossCategoryOverlapNanos)}</dd>
        <dt>未計測</dt>
        <dd>{nanos(summary.unmeasuredNanos)}</dd>
      </dl>
      <table className="diagnostic-timing">
        <caption>
          カテゴリ別の占有時間。並列・入れ子では異なる行が同じ時間を占有します。
        </caption>
        <thead>
          <tr>
            <th scope="col">カテゴリ</th>
            <th scope="col">占有時間</th>
            <th scope="col">記録回数</th>
          </tr>
        </thead>
        <tbody>
          {timing.categories.map((row) => (
            <tr key={row.category}>
              <th scope="row">{categories.get(row.category) ?? "不明"}</th>
              <td>{nanos(row.occupiedNanos)}</td>
              <td>
                {row.spans}
                {row.category === "LLM" && " 試行"}
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </>
  );
}

export function DiagnosticDetail({
  detail,
  streamState,
}: {
  detail: RunDiagnosticDetail;
  streamState?: StreamState;
}) {
  if (detail.availability === "EXPIRED")
    return <p>Run の診断記録は保持期限切れです。</p>;
  const { run, lastProgress, activity, timing, timingAvailability } = detail;
  if (!run) return <p>Run の状態を取得できません。</p>;
  const elapsed = timing
    ? nanos(timing.elapsedNanos)
    : detail.wallElapsedMillis === null
      ? "未取得"
      : `${duration(detail.wallElapsedMillis)}（壁時計の参考値）`;
  return (
    <>
      <dl className="diagnostic-facts">
        <dt>Run ID</dt>
        <dd>
          <code>{run.runId}</code>
        </dd>
        <dt>Run 状態</dt>
        <dd>{diagnosticRunLabel(run)}</dd>
        <dt>状態の根拠</dt>
        <dd>
          {detail.stateSource === "LEDGER"
            ? "Run 台帳"
            : "保存済みの終端イベント"}
        </dd>
        {run.status === "FAILED" && (
          <>
            <dt>失敗理由</dt>
            <dd>{failures.get(detail.failureCode ?? "") ?? "理由不明"}</dd>
          </>
        )}
        <dt>実行開始</dt>
        <dd>{diagnosticTime(run.startedAt)}</dd>
        {run.completedAt && (
          <>
            <dt>実行終了</dt>
            <dd>{diagnosticTime(run.completedAt)}</dd>
          </>
        )}
        <dt>経過時間</dt>
        <dd>{elapsed}</dd>
        <dt>最終進捗</dt>
        <dd>
          {lastProgress
            ? `${diagnosticTime(lastProgress.at)} · ${phases.get(lastProgress.type) ?? "工程不明"}`
            : "未観測"}
        </dd>
        <dt>診断の取得時刻</dt>
        <dd>{diagnosticTime(detail.observedAt)}</dd>
        {run.sessionId !== null && (
          <>
            <dt>会話 SSE</dt>
            <dd>{streamState ? streamLabel(streamState) : "未観測"}</dd>
          </>
        )}
      </dl>
      <h3>記録済み工程</h3>
      <p className="muted">
        保存済みイベントに基づく表示です。無出力の間の活動は不明な場合があります。
      </p>
      {!detail.startObserved && detail.phases.length > 0 && (
        <p>開始イベントは未観測です。</p>
      )}
      {activity && (
        <>
          {(activity.awaitingLlm > 0 ||
            activity.receivingLlm > 0 ||
            activity.processingTools > 0) && (
            <ul>
              {activity.awaitingLlm > 0 && (
                <li>LLM 応答待ちの可能性 · {activity.awaitingLlm}件</li>
              )}
              {activity.receivingLlm > 0 && (
                <li>LLM 応答を受信済み · {activity.receivingLlm}件</li>
              )}
              {activity.processingTools > 0 && (
                <li>ツール処理の開始を観測 · {activity.processingTools}件</li>
              )}
            </ul>
          )}
          {activity.incomplete && (
            <p>
              観測が不完全な工程があります。その工程の現在の活動は不明です。
            </p>
          )}
        </>
      )}
      {detail.tasks && (
        <p>
          記録された工程 · 完了 {detail.tasks.completed}件、残り{" "}
          {detail.tasks.pending}件
        </p>
      )}
      {detail.phasesTruncated && (
        <p>表示上限に達したため、直近の工程だけを表示しています。</p>
      )}
      {detail.phases.length > 0 ? (
        <ol
          className="diagnostic-phases"
          aria-label="記録順の新しい工程から表示"
        >
          {detail.phases.map((phase, index) => (
            <li key={`${phase.type}/${phase.at}/${index}`}>
              {phases.get(phase.type) ?? "工程不明"}{" "}
              <time dateTime={phase.at}>{diagnosticTime(phase.at)}</time>
            </li>
          ))}
        </ol>
      ) : (
        <p>表示できる工程の記録がありません。</p>
      )}
      <h3>時間内訳</h3>
      {timing ? (
        <TimingBreakdown timing={timing} />
      ) : (
        <p>
          {timingAvailability === "DISABLED"
            ? "時間計測は無効です。"
            : timingAvailability === "EXPIRED"
              ? "計測記録は保持期限切れです。"
              : "計測記録なし・理由不明"}
        </p>
      )}
    </>
  );
}
