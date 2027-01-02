package dev.mikoto2000.rei.workflow;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 手順書の検証。ドキュメント、工程、参照、循環、文書上限だけを検査する。 */
public final class WorkflowPlanValidator {
  private static final String SCHEMA_VERSION = "rei.workflow-plan/v1";
  private static final int TITLE_LIMIT = 120;
  private static final int DESCRIPTION_LIMIT = 2000;
  private static final int MAX_STEPS = 32;
  private static final int MAX_DEPENDS_ON_PER_STEP = 16;
  private static final int MAX_TOTAL_DEPENDENCIES = 128;
  private static final int MAX_PORTS_PER_STEP = 16;

  /** 外部から直接インスタンス化させないためのコンストラクター。 */
  private WorkflowPlanValidator() {}

  /** 検証結果。成功なら手順書、失敗なら問題の一覧を表す。 */
  public sealed interface Result permits Valid, Invalid {}

  /** 検証に成功した結果。 */
  public record Valid(WorkflowPlan plan) implements Result {}

  /** 検証に失敗した結果。 */
  public record Invalid(List<WorkflowDiagnostic> diagnostics) implements Result {
    /** 受け取った情報からInvalidを作成する。 */
    public Invalid {
      diagnostics = List.copyOf(diagnostics);
    }
  }

  /** JSON 文字列を厳格に読み取り、手順書として検証する。 */
  public static Result validate(String source) {
    try {
      var root = WorkflowJson.read(source);
      if (!(root.value() instanceof WorkflowJson.ObjectValue))
        return new Invalid(List.of(new WorkflowDiagnostic("$", "オブジェクトが必要です。")));
      return new Reader().read(root);
    } catch (WorkflowJson.Failure failure) {
      return new Invalid(List.of(failure.diagnostic()));
    }
  }

  private static final class Reader {
    private final Map<String, WorkflowDiagnostic> issues = new LinkedHashMap<>();

    Result read(WorkflowJson.Node root) {
      var fields = fields(root, "$", List.of("schemaVersion", "title", "steps"), List.of("description"));
      if (fields == null) return invalidResult();
      var schema = fields.get("schemaVersion");
      if (schema != null
          && (!(schema.value() instanceof WorkflowJson.Text text) || !SCHEMA_VERSION.equals(text.value())))
        issue("$.schemaVersion", "schemaVersion は rei.workflow-plan/v1 が必要です。");
      var title = text(fields.get("title"), "$.title", TITLE_LIMIT);
      var description = fields.containsKey("description")
          ? text(fields.get("description"), "$.description", DESCRIPTION_LIMIT)
          : null;
      var steps = new ArrayList<WorkflowPlan.Step>();
      var stepNodes = list(fields.get("steps"), "$.steps", 1, MAX_STEPS);
      if (stepNodes != null)
        for (int index = 0; index < stepNodes.size(); index++)
          steps.add(step(stepNodes.get(index), "$.steps[" + index + "]"));
      if (issues.isEmpty()) checkReferences(steps);
      if (!issues.isEmpty()) return invalidResult();
      return new Valid(new WorkflowPlan(SCHEMA_VERSION, title, description, steps));
    }

    private WorkflowPlan.Step step(WorkflowJson.Node node, String path) {
      var fields =
          fields(
              node,
              path,
              List.of("id", "title", "description"),
              List.of(
                  "dependsOn", "inputs", "outputs", "assignee", "condition", "retry",
                  "checkpoint", "maxConcurrency", "parallel"));
      if (fields == null)
        return new WorkflowPlan.Step("", "", "", List.of(), List.of(), List.of(), null);
      var id = id(fields.get("id"), path + ".id");
      var title = text(fields.get("title"), path + ".title", TITLE_LIMIT);
      var description = text(fields.get("description"), path + ".description", DESCRIPTION_LIMIT);
      var dependsOn = new ArrayList<String>();
      var dependencyNodes = list(fields.get("dependsOn"), path + ".dependsOn", 0, MAX_DEPENDS_ON_PER_STEP);
      if (dependencyNodes != null)
        for (int index = 0; index < dependencyNodes.size(); index++)
          dependsOn.add(id(dependencyNodes.get(index), path + ".dependsOn[" + index + "]"));
      var inputs = new ArrayList<WorkflowPlan.Input>();
      var inputNodes = list(fields.get("inputs"), path + ".inputs", 0, MAX_PORTS_PER_STEP);
      if (inputNodes != null)
        for (int index = 0; index < inputNodes.size(); index++)
          inputs.add(input(inputNodes.get(index), path + ".inputs[" + index + "]"));
      var outputs = new ArrayList<WorkflowPlan.Output>();
      var outputNodes = list(fields.get("outputs"), path + ".outputs", 0, MAX_PORTS_PER_STEP);
      if (outputNodes != null)
        for (int index = 0; index < outputNodes.size(); index++)
          outputs.add(output(outputNodes.get(index), path + ".outputs[" + index + "]"));
      var condition = condition(fields.get("condition"), path + ".condition");
      var retry = retry(fields.get("retry"), path + ".retry");
      boolean checkpoint = bool(fields.get("checkpoint"), path + ".checkpoint", false);
      Integer maxConcurrency = maxConcurrency(fields.get("maxConcurrency"), path + ".maxConcurrency");
      if (fields.containsKey("parallel")) {
        boolean parallel = bool(fields.get("parallel"), path + ".parallel", false);
        if (parallel && maxConcurrency == null) maxConcurrency = 2;
      }
      return new WorkflowPlan.Step(
          id,
          title,
          description,
          dependsOn,
          inputs,
          outputs,
          assignee(fields.get("assignee"), path + ".assignee"),
          condition,
          retry,
          checkpoint,
          maxConcurrency);
    }

    private WorkflowPlan.Input input(WorkflowJson.Node node, String path) {
      var fields = fields(node, path, List.of("id", "description"), List.of("from"));
      if (fields == null) return new WorkflowPlan.Input("", "", null);
      var id = id(fields.get("id"), path + ".id");
      var description = text(fields.get("description"), path + ".description", DESCRIPTION_LIMIT);
      var from = fields.get("from");
      if (from == null) return new WorkflowPlan.Input(id, description, null);
      var reference = fields(from, path + ".from", List.of("stepId", "outputId"), List.of());
      if (reference == null) return new WorkflowPlan.Input(id, description, null);
      return new WorkflowPlan.Input(
          id,
          description,
          new WorkflowPlan.Source(
              id(reference.get("stepId"), path + ".from.stepId"),
              id(reference.get("outputId"), path + ".from.outputId")));
    }

    private WorkflowPlan.Output output(WorkflowJson.Node node, String path) {
      var fields = fields(node, path, List.of("id", "description"), List.of());
      if (fields == null) return new WorkflowPlan.Output("", "");
      return new WorkflowPlan.Output(
          id(fields.get("id"), path + ".id"),
          text(fields.get("description"), path + ".description", DESCRIPTION_LIMIT));
    }

    private WorkflowPlan.Assignee assignee(WorkflowJson.Node node, String path) {
      if (node == null) return null;
      var fields = fields(node, path, List.of("kind", "label"), List.of("id"));
      if (fields == null) return null;
      var label = text(fields.get("label"), path + ".label", TITLE_LIMIT);
      var kind = fields.get("kind");
      if (kind != null && kind.value() instanceof WorkflowJson.Text text) {
        if ("agent".equals(text.value())) return new WorkflowPlan.Assignee(WorkflowPlan.Assignee.Kind.AGENT, label);
        if ("team".equals(text.value())) return new WorkflowPlan.Assignee(WorkflowPlan.Assignee.Kind.TEAM, label);
      }
      if (kind != null) issue(path + ".kind", "agent または team が必要です。");
      if (kind == null) issue(path + ".kind", "必須フィールドです。");
      return null;
    }

    private WorkflowPlan.Condition condition(WorkflowJson.Node node, String path) {
      if (node == null) return null;
      var fields = fields(node, path, List.of("on"), List.of("stepId", "outcome"));
      if (fields == null) return null;
      var on = fields.get("on");
      if (on == null || !(on.value() instanceof WorkflowJson.Text type)) {
        issue(path + ".on", "条件の種類が必要です。");
        return null;
      }
      return switch (type.value()) {
        case "always" -> new WorkflowPlan.Condition("always", null, null);
        case "depends_on_succeeded", "depends-on-succeeded" ->
            new WorkflowPlan.Condition("depends_on_succeeded", optionalStepId(fields.get("stepId"), path + ".stepId"), null);
        case "depends_on_failed", "depends-on-failed" ->
            new WorkflowPlan.Condition("depends_on_failed", optionalStepId(fields.get("stepId"), path + ".stepId"), null);
        case "step_succeeded", "step-succeeded" ->
            stepCondition(fields, path, WorkflowPlan.Condition.Outcome.SUCCEEDED);
        case "step_failed", "step-failed" ->
            stepCondition(fields, path, WorkflowPlan.Condition.Outcome.FAILED);
        default -> {
          issue(path + ".on", "条件の種類が不明です。");
          yield null;
        }
      };
    }

    private WorkflowPlan.Condition stepCondition(
        Map<String, WorkflowJson.Node> fields, String path, WorkflowPlan.Condition.Outcome outcome) {
      var stepId = fields.get("stepId");
      if (stepId == null) {
        issue(path + ".stepId", "参照先の工程 ID が必要です。");
        return null;
      }
      return new WorkflowPlan.Condition("step", id(stepId, path + ".stepId"), outcome.name());
    }

    private String optionalStepId(WorkflowJson.Node node, String path) {
      return node == null ? null : id(node, path);
    }

    private WorkflowPlan.Retry retry(WorkflowJson.Node node, String path) {
      if (node == null) return null;
      var fields = fields(node, path, List.of(), List.of("attempts", "maxAttempts"));
      if (fields == null) return null;
      var value = fields.get("attempts") != null ? fields.get("attempts") : fields.get("maxAttempts");
      if (value == null) {
        issue(path + ".attempts", "必須フィールドです。");
        return null;
      }
      if (!(value.value() instanceof WorkflowJson.NumberValue number)) {
        issue(path + ".attempts", "数値が必要です。");
        return null;
      }
      double raw = number.value();
      if (!Double.isFinite(raw) || Math.abs(raw - Math.rint(raw)) > 0.0) {
        issue(path + ".attempts", "整数が必要です。");
        return null;
      }
      int attempts = (int) raw;
      if (attempts < 1 || attempts > WorkflowPlan.Retry.MAX_ATTEMPTS) {
        issue(path + ".attempts", "試行回数は 1〜3 にしてください。");
        return null;
      }
      return new WorkflowPlan.Retry(attempts);
    }

    private Integer maxConcurrency(WorkflowJson.Node node, String path) {
      if (node == null) return null;
      if (!(node.value() instanceof WorkflowJson.NumberValue number)) {
        issue(path, "数値が必要です。");
        return null;
      }
      double raw = number.value();
      if (!Double.isFinite(raw) || Math.abs(raw - Math.rint(raw)) > 0.0) {
        issue(path, "整数が必要です。");
        return null;
      }
      int value = (int) raw;
      if (value < 1 || value > 2) {
        issue(path, "並列の上限は 1〜2 にしてください。");
        return null;
      }
      return value;
    }

    private boolean bool(WorkflowJson.Node node, String path, boolean fallback) {
      if (node == null) return fallback;
      if (node.value() instanceof WorkflowJson.Bool bool) return bool.value();
      issue(path, "true または false が必要です。");
      return fallback;
    }

    private Map<String, WorkflowJson.Node> fields(
        WorkflowJson.Node node, String path, List<String> required, List<String> optional) {
      if (node == null || !(node.value() instanceof WorkflowJson.ObjectValue object)) {
        issue(path, "オブジェクトが必要です。");
        return null;
      }
      var allowed = new LinkedHashMap<String, WorkflowJson.Node>();
      for (var entry : object.fields().entrySet()) {
        String location = WorkflowJson.fieldPath(path, entry.getKey());
        if (required.contains(entry.getKey()) || optional.contains(entry.getKey())) allowed.put(entry.getKey(), entry.getValue());
        else issue(location, "このフィールドは定義されていません。");
      }
      for (var key : required)
        if (!allowed.containsKey(key)) issue(WorkflowJson.fieldPath(path, key), "必須フィールドです。");
      return allowed;
    }

    private List<WorkflowJson.Node> list(WorkflowJson.Node node, String path, int min, int max) {
      if (node == null) return List.of();
      if (!(node.value() instanceof WorkflowJson.ArrayValue array)) {
        issue(path, "配列が必要です。");
        return null;
      }
      if (array.items().size() < min || array.items().size() > max) {
        String range = min > 0 ? min + "〜" + max + " 件" : max + " 件以下";
        issue(path, "件数は " + range + " にしてください。");
        return null;
      }
      return array.items();
    }

    private String text(WorkflowJson.Node node, String path, int limit) {
      if (node == null) return "";
      if (!(node.value() instanceof WorkflowJson.Text text) || isBlank(text.value())) {
        issue(path, "空白以外の文字を含む文字列が必要です。");
        return "";
      }
      if (text.value().codePointCount(0, text.value().length()) > limit)
        issue(path, limit + " Unicode コードポイントまでです。");
      return text.value();
    }

    private String id(WorkflowJson.Node node, String path) {
      if (node == null) return "";
      if (node.value() instanceof WorkflowJson.Text text && text.value().matches("[a-z][a-z0-9_-]{0,63}")) return text.value();
      issue(path, "ID は小文字の英字で始まり、英小文字・数字・_・- を使って 64 文字以内にしてください。");
      return "";
    }

    private void checkReferences(List<WorkflowPlan.Step> steps) {
      Map<String, Integer> byId = new LinkedHashMap<>();
      for (int index = 0; index < steps.size(); index++) {
        var id = steps.get(index).id();
        if (byId.containsKey(id)) issue("$.steps[" + index + "].id", "工程 ID が重複しています。");
        else byId.put(id, index);
      }
      int totalDependencies = 0;
      for (int index = 0; index < steps.size(); index++) {
        var step = steps.get(index);
        var path = "$.steps[" + index + "]";
        var dependencies = new HashSet<String>();
        for (int dependencyIndex = 0; dependencyIndex < step.dependsOn().size(); dependencyIndex++) {
          var id = step.dependsOn().get(dependencyIndex);
          var location = path + ".dependsOn[" + dependencyIndex + "]";
          totalDependencies++;
          if (totalDependencies == MAX_TOTAL_DEPENDENCIES + 1) issue(location, "依存は文書全体で 128 件までです。");
          if (dependencies.contains(id)) issue(location, "依存先が重複しています。");
          else if (id.equals(step.id())) issue(location, "自分自身を依存先にできません。");
          else if (!byId.containsKey(id)) issue(location, "依存先の工程が見つかりません。");
          dependencies.add(id);
        }
        checkPortIds(step.inputs().stream().map(WorkflowPlan.Input::id).toList(), path + ".inputs");
        checkPortIds(step.outputs().stream().map(WorkflowPlan.Output::id).toList(), path + ".outputs");
        for (int inputIndex = 0; inputIndex < step.inputs().size(); inputIndex++) {
          var from = step.inputs().get(inputIndex).from();
          if (from == null) continue;
          var location = path + ".inputs[" + inputIndex + "].from";
          var source = byId.get(from.stepId());
          if (from.stepId().equals(step.id())) issue(location + ".stepId", "自分自身の出力を参照できません。");
          else if (source == null) issue(location + ".stepId", "参照先の工程が見つかりません。");
          else if (!dependencies.contains(from.stepId())) issue(location + ".stepId", "参照する工程を dependsOn に記載してください。");
          else if (steps.get(source).outputs().stream().noneMatch(output -> output.id().equals(from.outputId())))
            issue(location + ".outputId", "参照先の出力が見つかりません。");
        }
        checkCondition(step, path, byId);
      }
      checkCycles(steps, byId);
    }

    private void checkCondition(WorkflowPlan.Step step, String path, Map<String, Integer> byId) {
      var condition = step.condition();
      if (condition == null || condition.type() == null || condition.type().equals("always")) return;
      var target = condition.stepId();
      if (condition.type().equals("depends_on_succeeded") || condition.type().equals("depends_on_failed")) {
        if (target == null) target = step.dependsOn().size() == 1 ? step.dependsOn().getFirst() : null;
        if (target == null) {
          issue(path + ".condition.stepId", "条件の参照先の工程 ID が必要です。");
          return;
        }
        if (!step.dependsOn().contains(target)) {
          issue(path + ".condition.stepId", "条件の参照先を dependsOn に記載してください。");
          return;
        }
        if (!byId.containsKey(target)) {
          issue(path + ".condition.stepId", "条件の参照先の工程が見つかりません。");
          return;
        }
        return;
      }
      if (target == null || !byId.containsKey(target)) {
        issue(path + ".condition.stepId", "条件の参照先の工程が見つかりません。");
        return;
      }
      if (target.equals(step.id())) issue(path + ".condition.stepId", "自分自身の結果を条件にできません。");
      else if (!step.dependsOn().contains(target))
        issue(path + ".condition.stepId", "条件の工程を dependsOn に記載してください。");
    }

    private static boolean isBlank(String value) {
      return value.codePoints()
          .allMatch(
              cp ->
                  Character.isWhitespace(cp)
                      || cp == 0x85
                      || cp == 0xA0
                      || cp == 0x2007
                      || cp == 0x202F
                      || cp == 0xFEFF);
    }

    private void checkPortIds(List<String> ids, String path) {
      var seen = new HashSet<String>();
      for (int index = 0; index < ids.size(); index++)
        if (!seen.add(ids.get(index))) issue(path + "[" + index + "].id", "この一覧で ID が重複しています。");
    }

    private void checkCycles(List<WorkflowPlan.Step> steps, Map<String, Integer> byId) {
      var state = new int[steps.size()];
      for (int index = 0; index < steps.size(); index++) if (state[index] == 0) visit(index, steps, byId, state);
    }

    private void visit(int index, List<WorkflowPlan.Step> steps, Map<String, Integer> byId, int[] state) {
      state[index] = 1;
      var step = steps.get(index);
      for (int dependencyIndex = 0; dependencyIndex < step.dependsOn().size(); dependencyIndex++) {
        var id = step.dependsOn().get(dependencyIndex);
        var next = byId.get(id);
        if (next == null || id.equals(step.id())) continue;
        if (state[next] == 1)
          issue("$.steps[" + index + "].dependsOn[" + dependencyIndex + "]", "この依存関係をたどると循環します。");
        else if (state[next] == 0) visit(next, steps, byId, state);
      }
      state[index] = 2;
    }

    private void issue(String path, String message) {
      issues.putIfAbsent(path + "\u0000" + message, new WorkflowDiagnostic(path, message));
    }

    private Result invalidResult() {
      var diagnostics = new ArrayList<>(issues.values());
      diagnostics.sort(Comparator.comparing(WorkflowDiagnostic::path).thenComparing(WorkflowDiagnostic::message));
      return new Invalid(diagnostics);
    }
  }
}
