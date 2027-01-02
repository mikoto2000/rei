import { useState } from "react";
import { validatePlan, type Validation } from "./validatePlan";

export function PlanPreview() {
  const [source, setSource] = useState("");
  const [result, setResult] = useState<Validation | null>(null);

  return (
    <section className="page narrow">
      <div className="page-heading">
        <h1>手順プレビュー</h1>
      </div>
      <form
        className="card plan-preview-form"
        onSubmit={(event) => {
          event.preventDefault();
          setResult(validatePlan(source));
        }}
      >
        <label htmlFor="plan-source">手順書の JSON</label>
        <textarea
          id="plan-source"
          aria-describedby="plan-source-help"
          value={source}
          rows={9}
          spellCheck={false}
          autoCapitalize="off"
          autoComplete="off"
          onChange={(event) => {
            setSource(event.target.value);
            setResult(null);
          }}
        />
        <p id="plan-source-help">
          手順書を貼り付けて、この画面で確認できます。画面を離れると入力が消えます。
        </p>
        <button type="submit">検証してプレビュー</button>
      </form>
      <p className="sr-only" role="status" aria-atomic="true">
        {result?.ok
          ? `検証に成功しました。工程 ${result.plan.steps.length} 件を表示しました。`
          : ""}
      </p>
      {result?.ok === false && (
        <div className="card plan-preview-result" role="alert">
          <h2>手順書を確認してください</h2>
          <ul>
            {result.diagnostics.map(({ path, message, line, column }) => (
              <li key={path + message}>
                <code>{path}</code>
                {line !== undefined && (
                  <>
                    （{line} 行 {column} 列）
                  </>
                )}{" "}
                {message}
              </li>
            ))}
          </ul>
        </div>
      )}
      {result?.ok && <PlanDocument plan={result.plan} />}
    </section>
  );
}

function PlanDocument({
  plan,
}: {
  plan: Extract<Validation, { ok: true }>["plan"];
}) {
  return (
    <section className="plan-preview-result" aria-label="プレビュー">
      <h2 dir="auto">{plan.title}</h2>
      {plan.description && <p dir="auto">{plan.description}</p>}
      <ol className="plan-preview-steps">
        {plan.steps.map((step) => (
          <li key={step.id}>
            <article className="card">
              <h3 dir="auto">{step.title}</h3>
              <code>{step.id}</code>
              <p dir="auto">{step.description}</p>
              <dl>
                <dt>担当</dt>
                <dd>
                  {step.assignee ? (
                    <>
                      {step.assignee.kind === "agent" ? "Agent" : "Team"}{" "}
                      <bdi>{step.assignee.label}</bdi>
                    </>
                  ) : (
                    "担当の記載なし"
                  )}
                </dd>
                <dt>直接の依存</dt>
                <dd>
                  {step.dependsOn.length ? (
                    <ul>
                      {step.dependsOn.map((id) => (
                        <li key={id}>
                          <code>{id}</code>
                        </li>
                      ))}
                    </ul>
                  ) : (
                    "依存の記載なし"
                  )}
                </dd>
                <dt>入力</dt>
                <dd>
                  {step.inputs.length ? (
                    <ul>
                      {step.inputs.map(({ id, description, from }) => (
                        <li key={id}>
                          <code>{id}</code> <bdi>{description}</bdi>
                          {from && (
                            <>
                              （参照元{" "}
                              <code>
                                {from.stepId} / {from.outputId}
                              </code>
                              ）
                            </>
                          )}
                        </li>
                      ))}
                    </ul>
                  ) : (
                    "入力の記載なし"
                  )}
                </dd>
                <dt>出力</dt>
                <dd>
                  {step.outputs.length ? (
                    <ul>
                      {step.outputs.map(({ id, description }) => (
                        <li key={id}>
                          <code>{id}</code> <bdi>{description}</bdi>
                        </li>
                      ))}
                    </ul>
                  ) : (
                    "出力の記載なし"
                  )}
                </dd>
              </dl>
            </article>
          </li>
        ))}
      </ol>
    </section>
  );
}
