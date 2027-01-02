import {
  fieldPath,
  readStrictJson,
  type Diagnostic,
  type JsonNode,
  type JsonObject,
} from "./strictJson";

type Output = { id: string; description: string };
type Input = Output & { from?: { stepId: string; outputId: string } };
type Assignee = { kind: "agent" | "team"; label: string };
type Step = {
  id: string;
  title: string;
  description: string;
  dependsOn: string[];
  inputs: Input[];
  outputs: Output[];
  assignee?: Assignee;
};
type Plan = { title: string; description?: string; steps: Step[] };
export type Validation =
  { ok: true; plan: Plan } | { ok: false; diagnostics: Diagnostic[] };

const schemaVersion = "rei.workflow-plan/v1";
const titleLimit = 120;
const descriptionLimit = 2000;
const stepPath = (index: number) => "$.steps[" + index + "]";

class PlanReader {
  private readonly offsets = new Map<string, number>();
  private readonly issues: { offset: number; diagnostic: Diagnostic }[] = [];

  validate(root: JsonNode): Validation {
    const fields = this.fields(
      root,
      "$",
      ["schemaVersion", "title", "steps"],
      ["description"],
    );
    if (
      fields.has("schemaVersion") &&
      fields.get("schemaVersion")?.value !== schemaVersion
    )
      this.issue(
        "$.schemaVersion",
        "schemaVersion は rei.workflow-plan/v1 が必要です。",
      );
    const title = this.text(fields.get("title"), "$.title", titleLimit);
    const description = fields.has("description")
      ? this.text(fields.get("description"), "$.description", descriptionLimit)
      : undefined;
    const steps = this.list(fields.get("steps"), "$.steps", 1, 32).map(
      (node, index) => this.step(node, stepPath(index)),
    );

    if (!this.issues.length) this.checkReferences(steps);
    if (this.issues.length)
      return {
        ok: false,
        diagnostics: this.issues
          .sort((a, b) => a.offset - b.offset)
          .map(({ diagnostic }) => diagnostic),
      };
    return { ok: true, plan: { title, description, steps } };
  }

  private step(node: JsonNode, path: string): Step {
    const fields = this.fields(
      node,
      path,
      ["id", "title", "description"],
      ["dependsOn", "inputs", "outputs", "assignee"],
    );
    return {
      id: this.id(fields.get("id"), path + ".id"),
      title: this.text(fields.get("title"), path + ".title", titleLimit),
      description: this.text(
        fields.get("description"),
        path + ".description",
        descriptionLimit,
      ),
      dependsOn: this.list(
        fields.get("dependsOn"),
        path + ".dependsOn",
        0,
        16,
      ).map((value, index) =>
        this.id(value, path + ".dependsOn[" + index + "]"),
      ),
      inputs: this.list(fields.get("inputs"), path + ".inputs", 0, 16).map(
        (value, index) =>
          this.port(value, path + ".inputs[" + index + "]", true),
      ),
      outputs: this.list(fields.get("outputs"), path + ".outputs", 0, 16).map(
        (value, index) =>
          this.port(value, path + ".outputs[" + index + "]", false),
      ),
      assignee: this.assignee(fields.get("assignee"), path + ".assignee"),
    };
  }

  private port(node: JsonNode, path: string, input: boolean): Input {
    const fields = this.fields(
      node,
      path,
      ["id", "description"],
      input ? ["from"] : [],
    );
    const port = {
      id: this.id(fields.get("id"), path + ".id"),
      description: this.text(
        fields.get("description"),
        path + ".description",
        descriptionLimit,
      ),
    };
    const from = fields.get("from");
    if (!input || from === undefined) return port;
    const reference = this.fields(from, path + ".from", ["stepId", "outputId"]);
    return {
      ...port,
      from: {
        stepId: this.id(reference.get("stepId"), path + ".from.stepId"),
        outputId: this.id(reference.get("outputId"), path + ".from.outputId"),
      },
    };
  }

  private assignee(
    node: JsonNode | undefined,
    path: string,
  ): Assignee | undefined {
    if (node === undefined) return undefined;
    const fields = this.fields(node, path, ["kind", "label"]);
    const label = this.text(fields.get("label"), path + ".label", titleLimit);
    const kind = fields.get("kind")?.value;
    if (kind === "agent" || kind === "team") return { kind, label };
    if (fields.has("kind"))
      this.issue(path + ".kind", "agent または team が必要です。");
  }

  private fields(
    node: JsonNode,
    path: string,
    required: string[],
    optional: string[] = [],
  ): JsonObject {
    if (!(node.value instanceof Map)) {
      this.issue(path, "オブジェクトが必要です。", node.offset);
      return new Map();
    }
    const allowed: JsonObject = new Map();
    for (const [key, value] of node.value) {
      const location = fieldPath(path, key);
      if (required.includes(key) || optional.includes(key)) {
        this.offsets.set(location, value.offset);
        allowed.set(key, value);
      } else {
        this.issue(
          location,
          "このフィールドは定義されていません。",
          value.offset,
        );
      }
    }
    for (const key of required) {
      if (!allowed.has(key))
        this.issue(fieldPath(path, key), "必須フィールドです。", node.end - 1);
    }
    return allowed;
  }

  private list(
    node: JsonNode | undefined,
    path: string,
    min: number,
    max: number,
  ): JsonNode[] {
    if (node === undefined) return [];
    if (!Array.isArray(node.value)) {
      this.issue(path, "配列が必要です。");
      return [];
    }
    if (node.value.length < min || node.value.length > max) {
      const range = min ? min + "〜" + max + " 件" : max + " 件以下";
      this.issue(path, "件数は " + range + " にしてください。");
      return [];
    }
    node.value.forEach((item, index) =>
      this.offsets.set(path + "[" + index + "]", item.offset),
    );
    return node.value;
  }

  private text(
    node: JsonNode | undefined,
    path: string,
    limit: number,
  ): string {
    if (node === undefined) return "";
    if (
      typeof node.value !== "string" ||
      /^[\p{White_Space}\uFEFF]*$/u.test(node.value)
    ) {
      this.issue(path, "空白以外の文字を含む文字列が必要です。");
      return "";
    }
    if ([...node.value].length > limit)
      this.issue(path, limit + " Unicode コードポイントまでです。");
    return node.value;
  }

  private id(node: JsonNode | undefined, path: string): string {
    if (node === undefined) return "";
    if (
      typeof node.value === "string" &&
      /^[a-z][a-z0-9_-]{0,63}$/.test(node.value)
    )
      return node.value;
    this.issue(
      path,
      "ID は小文字の英字で始まり、英小文字・数字・_・- を使って 64 文字以内にしてください。",
    );
    return "";
  }

  private checkReferences(steps: Step[]) {
    const byId = new Map<string, number>();
    steps.forEach(({ id }, index) => {
      if (byId.has(id))
        this.issue(stepPath(index) + ".id", "工程 ID が重複しています。");
      else byId.set(id, index);
    });

    let totalDependencies = 0;
    steps.forEach((step, index) => {
      const path = stepPath(index);
      const dependencies = new Set<string>();
      step.dependsOn.forEach((id, dependencyIndex) => {
        const location = path + ".dependsOn[" + dependencyIndex + "]";
        totalDependencies++;
        if (totalDependencies === 129)
          this.issue(location, "依存は文書全体で 128 件までです。");
        if (dependencies.has(id))
          this.issue(location, "依存先が重複しています。");
        else if (id === step.id)
          this.issue(location, "自分自身を依存先にできません。");
        else if (!byId.has(id))
          this.issue(location, "依存先の工程が見つかりません。");
        dependencies.add(id);
      });
      this.checkPortIds(step.inputs, path + ".inputs");
      this.checkPortIds(step.outputs, path + ".outputs");
      step.inputs.forEach(({ from }, inputIndex) => {
        if (!from) return;
        const location = path + ".inputs[" + inputIndex + "].from";
        const source = byId.get(from.stepId);
        if (from.stepId === step.id)
          this.issue(location + ".stepId", "自分自身の出力を参照できません。");
        else if (source === undefined)
          this.issue(location + ".stepId", "参照先の工程が見つかりません。");
        else if (!dependencies.has(from.stepId))
          this.issue(
            location + ".stepId",
            "参照する工程を dependsOn に記載してください。",
          );
        else if (!steps[source].outputs.some(({ id }) => id === from.outputId))
          this.issue(location + ".outputId", "参照先の出力が見つかりません。");
      });
    });
    this.checkCycles(steps, byId);
  }

  private checkPortIds(ports: Output[], path: string) {
    const ids = new Set<string>();
    ports.forEach(({ id }, index) => {
      if (ids.has(id))
        this.issue(
          path + "[" + index + "].id",
          "この一覧で ID が重複しています。",
        );
      ids.add(id);
    });
  }

  private checkCycles(steps: Step[], byId: Map<string, number>) {
    const state: ("visiting" | "visited" | undefined)[] = [];
    const visit = (index: number) => {
      state[index] = "visiting";
      const step = steps[index];
      step.dependsOn.forEach((id, dependencyIndex) => {
        const next = byId.get(id);
        if (next === undefined || id === step.id) return;
        if (state[next] === "visiting")
          this.issue(
            stepPath(index) + ".dependsOn[" + dependencyIndex + "]",
            "この依存関係をたどると循環します。",
          );
        else if (state[next] === undefined) visit(next);
      });
      state[index] = "visited";
    };
    steps.forEach((_, index) => {
      if (state[index] === undefined) visit(index);
    });
  }

  private issue(
    path: string,
    message: string,
    offset = this.offsets.get(path) ?? 0,
  ) {
    this.issues.push({ offset, diagnostic: { path, message } });
  }
}

export function validatePlan(source: string): Validation {
  const json = readStrictJson(source);
  if ("message" in json) return { ok: false, diagnostics: [json] };
  return new PlanReader().validate(json);
}
