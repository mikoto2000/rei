import { describe, expect, it } from "vitest";
import { validatePlan } from "./validatePlan";

const step = (id: string, fields: object = {}) => ({
  id,
  title: id,
  description: "確認する",
  ...fields,
});
const plan = (steps = [step("draft")], fields: object = {}) => ({
  schemaVersion: "rei.workflow-plan/v1",
  title: "文書の確認 📝",
  steps,
  ...fields,
});
const port = { id: "draft", description: "草稿" };
const validate = (value: unknown) => validatePlan(JSON.stringify(value));
const paths = (result: ReturnType<typeof validatePlan>) => {
  expect(result.ok).toBe(false);
  if (!result.ok) return result.diagnostics.map(({ path }) => path);
};

describe("strict JSON", () => {
  it.each([
    ['{"title":0,"titl\\u0065":1}', "$.title"],
    ['{"steps":[{"id":"draft","id":"review"}]}', "$.steps[0].id"],
    [
      '{"steps":[{"inputs":[{"from":{"stepId":0,"stepId":1}}]}]}',
      "$.steps[0].inputs[0].from.stepId",
    ],
    ['{"title":"\\uD800"}', "$.title"],
    ['{"title":"\\uDC00"}', "$.title"],
    ['{"title":"' + String.fromCharCode(0xd800) + '"}', "$.title"],
    ['{"title":"' + String.fromCharCode(0xd800) + '\\uDC00"}', "$.title"],
    ['{"bad\\uD800":1}', "$"],
    ['{"title":"\\x20"}', "$.title"],
    ['{"title":"unterminated}', "$.title"],
    ['{"title":"raw\nnewline"}', "$.title"],
    ['{"title":"first",}', "$"],
    ['{"steps":[{},]}', "$.steps[1]"],
    ['{"title":/* comment */"x"}', "$.title"],
    ['{"title":01}', "$"],
    ["{} {}", "$"],
    ["\uFEFF{}", "$"],
  ])("rejects %j at %s", (source, path) => {
    expect(paths(validatePlan(source))).toEqual([path]);
  });

  it("reports syntax positions across CRLF, CR and LF", () => {
    expect(validatePlan('{\r\n"title": "草稿",\r"steps":\n[?]}')).toMatchObject(
      {
        ok: false,
        diagnostics: [{ path: "$.steps[0]", line: 4, column: 2 }],
      },
    );
  });

  it.each([65535, 65536, 65537])("checks %i UTF-8 bytes", (size) => {
    const json = JSON.stringify(plan());
    const padding = size - new TextEncoder().encode(json).length;
    const result = validatePlan(json + " ".repeat(padding));
    expect(result.ok).toBe(size <= 65536);
    if (!result.ok) expect(paths(result)).toEqual(["$"]);
  });

  it("counts Japanese and both escaped and literal supplementary characters correctly", () => {
    const source = JSON.stringify(plan([step("draft")], { title: "草稿📝" }));
    const padding = 65536 - new TextEncoder().encode(source).length;
    expect(validatePlan(source + " ".repeat(padding)).ok).toBe(true);
    expect(validatePlan(source + " ".repeat(padding + 1)).ok).toBe(false);
    expect(validatePlan(source.replace("📝", "\\ud83d\\udcdd"))).toEqual(
      validatePlan(source),
    );
  });

  it("handles a single string token close to the byte limit", () => {
    const value = plan([step("draft")], { description: "x" });
    const padding =
      65536 - new TextEncoder().encode(JSON.stringify(value)).length;
    expect(
      paths(validate({ ...value, description: "x".repeat(padding + 1) })),
    ).toEqual(["$.description"]);
  });

  it.each([7, 8, 9])(
    "checks depth %i before inspecting unknown fields",
    (depth) => {
      const path = '$["unknown.field"]';
      const result = validatePlan(
        '{"unknown.field":' +
          "[".repeat(depth - 1) +
          "0" +
          "]".repeat(depth - 1) +
          "}",
      );
      expect(paths(result)).toContain(
        depth > 8 ? path + "[0]".repeat(7) : path,
      );
      if (depth > 8)
        expect(result).toMatchObject({ diagnostics: [{ line: 1 }] });
    },
  );
});

describe("document structure and limits", () => {
  it("reports unknown and invalid fields in input order, then missing fields", () => {
    expect(
      paths(
        validate({
          ["__proto__"]: {},
          schemaVersion: "v2",
          steps: [
            {
              id: "Draft",
              description: " \t　",
              dependsOn: null,
              inputs: [{ id: "input", from: { stepId: 1 } }],
              outputs: [{ ...port, from: {} }],
              assignee: { kind: "person", label: "" },
            },
          ],
          description: false,
        }),
      ),
    ).toEqual([
      "$.__proto__",
      "$.schemaVersion",
      "$.steps[0].id",
      "$.steps[0].description",
      "$.steps[0].dependsOn",
      "$.steps[0].inputs[0].from.stepId",
      "$.steps[0].inputs[0].from.outputId",
      "$.steps[0].inputs[0].description",
      "$.steps[0].outputs[0].from",
      "$.steps[0].assignee.kind",
      "$.steps[0].assignee.label",
      "$.steps[0].title",
      "$.description",
      "$.title",
    ]);
  });

  it.each([null, [], true, 1, "文書"])(
    "requires an object root (%j)",
    (value) => {
      expect(paths(validate(value))).toEqual(["$"]);
    },
  );

  it.each([0, 1, 31, 32, 33])("checks %i steps", (count) => {
    expect(
      validate(plan(Array.from({ length: count }, (_, i) => step(`s${i}`)))).ok,
    ).toBe(count > 0 && count <= 32);
  });

  it.each([15, 16, 17])(
    "checks %i dependencies, inputs and outputs per step",
    (count) => {
      const sources = Array.from({ length: count }, (_, i) => step(`s${i}`));
      const ports = sources.map(({ id }) => ({ ...port, id }));
      const result = validate(
        plan([
          ...sources,
          step("reader", {
            dependsOn: sources.map(({ id }) => id),
            inputs: ports,
            outputs: ports,
          }),
        ]),
      );
      if (count <= 16) expect(result.ok).toBe(true);
      else
        expect(paths(result)).toEqual([
          "$.steps[17].dependsOn",
          "$.steps[17].inputs",
          "$.steps[17].outputs",
        ]);
    },
  );

  it.each([127, 128, 129])(
    "checks %i dependencies across the document",
    (count) => {
      const sources = Array.from({ length: 16 }, (_, i) => step(`s${i}`));
      const ids = sources.map(({ id }) => id);
      const readers = Array.from({ length: 9 }, (_, i) =>
        step(`r${i}`, { dependsOn: ids.slice(0, Math.max(0, count - 16 * i)) }),
      );
      const result = validate(plan([...sources, ...readers]));
      if (count <= 128) expect(result.ok).toBe(true);
      else expect(paths(result)).toEqual(["$.steps[24].dependsOn[0]"]);
    },
  );

  it.each([-1, 0, 1])("checks character limits at limit %+i", (delta) => {
    const title = "📝".repeat(120 + delta);
    const description = "草".repeat(2000 + delta);
    const result = validate(
      plan(
        [
          step("a".repeat(64 + delta), {
            title,
            description,
            assignee: { kind: "team", label: title },
          }),
        ],
        { title, description },
      ),
    );
    if (delta <= 0) expect(result.ok).toBe(true);
    else
      expect(paths(result)).toEqual([
        "$.title",
        "$.steps[0].id",
        "$.steps[0].title",
        "$.steps[0].description",
        "$.steps[0].assignee.label",
        "$.description",
      ]);
  });
});

describe("document references", () => {
  it("retains written order, forward references, descriptions and optional fields", () => {
    const input = { ...port, from: { stepId: "draft", outputId: "draft" } };
    const result = validate(
      plan([
        step("review", {
          dependsOn: ["draft"],
          inputs: [input],
          outputs: [port],
          assignee: { kind: "agent", label: "未登録の表示名" },
        }),
        step("draft", { outputs: [port] }),
        step("independent"),
      ]),
    );
    expect(result).toMatchObject({
      ok: true,
      plan: {
        steps: [
          {
            id: "review",
            inputs: [input],
            outputs: [port],
            dependsOn: ["draft"],
            assignee: { kind: "agent", label: "未登録の表示名" },
          },
          { id: "draft", dependsOn: [], inputs: [] },
          { id: "independent", dependsOn: [], inputs: [], outputs: [] },
        ],
      },
    });
  });

  it("checks unique IDs within their own lists and directly declared dependencies", () => {
    const value = plan([
      step("draft", { outputs: [port, port] }),
      step("review", {
        dependsOn: ["draft", "draft", "absent"],
        inputs: [
          { ...port, from: { stepId: "draft", outputId: "absent" } },
          { ...port, from: { stepId: "absent", outputId: "draft" } },
        ],
      }),
      step("report", {
        dependsOn: ["review"],
        inputs: [{ ...port, from: { stepId: "draft", outputId: "draft" } }],
      }),
      step("report"),
    ]);
    const result = validate(value);
    expect(paths(result)).toEqual([
      "$.steps[0].outputs[1].id",
      "$.steps[1].dependsOn[1]",
      "$.steps[1].dependsOn[2]",
      "$.steps[1].inputs[0].from.outputId",
      "$.steps[1].inputs[1].id",
      "$.steps[1].inputs[1].from.stepId",
      "$.steps[2].inputs[0].from.stepId",
      "$.steps[3].id",
    ]);
    expect(validate(value)).toEqual(result);
  });

  it("rejects self-dependencies, self-references and cycles in disconnected steps", () => {
    expect(
      paths(
        validate(
          plan([
            step("draft"),
            step("review", {
              dependsOn: ["review"],
              outputs: [port],
              inputs: [
                { ...port, from: { stepId: "review", outputId: "draft" } },
              ],
            }),
            step("a", { dependsOn: ["b"] }),
            step("b", { dependsOn: ["c"] }),
            step("c", { dependsOn: ["a"] }),
          ]),
        ),
      ),
    ).toEqual([
      "$.steps[1].dependsOn[0]",
      "$.steps[1].inputs[0].from.stepId",
      "$.steps[4].dependsOn[0]",
    ]);
  });
});
