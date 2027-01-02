package dev.mikoto2000.rei.workflow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 手順書の検証と工程スケジュールを確認するテスト。 */
class WorkflowPlanValidatorTest {
  private static final Path SAMPLE = Path.of("docs/testdata/review-plan-preview.json");

  /** 画面のサンプルを検証し、工程と担当を読み取れることを確認する。 */
  @Test
  void validatesGuideSampleAndKeepsAssigneeAsDisplayLabel() throws Exception {
    var result = WorkflowPlanValidator.validate(Files.readString(SAMPLE));
    var valid = assertInstanceOf(WorkflowPlanValidator.Valid.class, result);
    assertEquals("ガイド草稿のレビュー", valid.plan().title());
    assertEquals(4, valid.plan().steps().size());
    var spec = valid.plan().steps().get(1);
    assertEquals("spec-review", spec.id());
    assertEquals(WorkflowPlan.Assignee.Kind.AGENT, spec.assignee().kind());
    assertEquals("仕様レビュー係（例）", spec.assignee().label());
    assertEquals("draft", spec.inputs().getFirst().from().stepId());
    assertEquals(WorkflowPlan.Assignee.Kind.TEAM, valid.plan().steps().get(2).assignee().kind());
  }

  /** 文書全体の依存上限を超える定義を拒否する。 */
  @Test
  void rejectsTooManyStepsAndDependencies() {
    var steps = new StringBuilder();
    for (int i = 0; i < 33; i++) steps.append(i == 0 ? "" : ",").append(step("s" + i, List.of()));
    var result = WorkflowPlanValidator.validate(document(steps.toString()));
    var invalid = assertInstanceOf(WorkflowPlanValidator.Invalid.class, result);
    assertTrue(invalid.diagnostics().stream().anyMatch(d -> d.path().equals("$.steps") && d.message().contains("32")), () -> invalid.diagnostics().toString());
  }

  /** 同一工程内の依存数と説明の文字数を検査する。 */
  @Test
  void rejectsPerStepDependencyAndDescriptionLimits() {
    var many = new java.util.ArrayList<String>();
    for (int i = 0; i < 17; i++) many.add("d" + i);
    var deps = new StringBuilder();
    for (int i = 0; i < 17; i++) deps.append(i == 0 ? "" : ",").append("\"").append(many.get(i)).append("\"");
    var steps = new StringBuilder();
    for (int i = 0; i < 17; i++) steps.append(i == 0 ? "" : ",").append(step("d" + i, List.of()));
    steps.append(",").append(stepWithDeps("x", deps.toString()));
    var result = WorkflowPlanValidator.validate(document(steps.toString()));
    var invalid = assertInstanceOf(WorkflowPlanValidator.Invalid.class, result);
    assertTrue(invalid.diagnostics().stream().anyMatch(d -> d.path().equals("$.steps[17].dependsOn") && d.message().contains("16")), () -> invalid.diagnostics().toString());
  }

  /** 存在しない参照、自分自身、重複、循環を拒否する。 */
  @Test
  void rejectsUnknownDuplicateSelfAndCyclicDependencies() {
    var unknown = assertInstanceOf(
        WorkflowPlanValidator.Invalid.class,
        WorkflowPlanValidator.validate(document(step("a", List.of("missing")))));
    assertTrue(hasMessage(unknown, "$.steps[0].dependsOn[0]", "依存先の工程が見つかりません。"));
    var self = assertInstanceOf(
        WorkflowPlanValidator.Invalid.class,
        WorkflowPlanValidator.validate(document(step("a", List.of("a")))));
    assertTrue(hasMessage(self, "$.steps[0].dependsOn[0]", "自分自身を依存先にできません。"));
    var duplicate = assertInstanceOf(
        WorkflowPlanValidator.Invalid.class,
        WorkflowPlanValidator.validate(document(step("a", List.of()) + "," + step("b", List.of("a", "a")))));
    assertTrue(hasMessage(duplicate, "$.steps[1].dependsOn[1]", "依存先が重複しています。"));
    var cycle = assertInstanceOf(
        WorkflowPlanValidator.Invalid.class,
        WorkflowPlanValidator.validate(document(step("a", List.of("b")) + "," + step("b", List.of("a")))));
    assertTrue(cycle.diagnostics().stream().anyMatch(d -> d.message().contains("循環します")));
  }

  /** 入力の参照先が依存に無い、または出力に無いことを拒否する。 */
  @Test
  void rejectsInputReferenceOutsideDependenciesAndOutputs() {
    var steps = step("a", List.of()) + "," + stepWithInput("b", List.of(), "a", "guide");
    var result = assertInstanceOf(
        WorkflowPlanValidator.Invalid.class, WorkflowPlanValidator.validate(document(steps)));
    assertTrue(hasMessage(result, "$.steps[1].inputs[0].from.stepId", "参照する工程を dependsOn に記載してください。"));
    var wrongOutput = step("a", List.of()) + "," + stepWithInput("b", List.of("a"), "a", "missing");
    var result2 = assertInstanceOf(
        WorkflowPlanValidator.Invalid.class, WorkflowPlanValidator.validate(document(wrongOutput)));
    assertTrue(hasMessage(result2, "$.steps[1].inputs[0].from.outputId", "参照先の出力が見つかりません。"));
  }

  /** 厳格な JSON、文字数、ID の規則を検査する。 */
  @Test
  void rejectsMalformedJsonAndSchemaViolations() {
    assertTrue(invalidMessage("not json").contains("JSON"));
    assertTrue(invalidMessage("{\"schemaVersion\":\"rei.workflow-plan/v1\",\"title\":\"t\",\"steps\":[],\"title\":\"u\"}").contains("重複"));
    String longTitle = "a".repeat(121);
    var longResult = assertInstanceOf(
        WorkflowPlanValidator.Invalid.class,
        WorkflowPlanValidator.validate("{\"schemaVersion\":\"rei.workflow-plan/v1\",\"title\":\"" + longTitle + "\",\"steps\":[" + step("a", List.of()) + "]}"));
    assertTrue(hasMessage(longResult, "$.title", "120 Unicode コードポイントまでです。"));
    var badId = assertInstanceOf(
        WorkflowPlanValidator.Invalid.class,
        WorkflowPlanValidator.validate(document(step("A", List.of()))));
    assertTrue(hasMessage(badId, "$.steps[0].id", "ID は小文字の英字で始まり、英小文字・数字・_・- を使って 64 文字以内にしてください。"));
    var unknownField = assertInstanceOf(
        WorkflowPlanValidator.Invalid.class,
        WorkflowPlanValidator.validate(document("{\"id\":\"a\",\"title\":\"t\",\"description\":\"d\",\"extra\":1}")));
    assertTrue(hasMessage(unknownField, "$.steps[0].extra", "このフィールドは定義されていません。"));
    var badKind = assertInstanceOf(
        WorkflowPlanValidator.Invalid.class,
        WorkflowPlanValidator.validate(document("{\"id\":\"a\",\"title\":\"t\",\"description\":\"d\",\"assignee\":{\"kind\":\"person\",\"label\":\"x\"}}")));
    assertTrue(hasMessage(badKind, "$.steps[0].assignee.kind", "agent または team が必要です。"));
    assertTrue(invalidMessage("{\"schemaVersion\":\"rei.workflow-plan/v2\",\"title\":\"t\",\"steps\":[" + step("a", List.of()) + "]}")
        .contains("schemaVersion"));
  }

  /** BOM と入れ子の上限を拒否する。 */
  @Test
  void rejectsBomAndTooDeepNesting() {
    assertTrue(invalidMessage("\uFEFF" + document(step("a", List.of()))).contains("BOM"));
    String deep = "{\"schemaVersion\":\"rei.workflow-plan/v1\",\"title\":\"t\",\"steps\":[" + step("a", List.of()) + "],\"description\":\"d\"}";
    assertFalse(deep.isEmpty());
    String nested = "[[[[[[[[[]]]]]]]]]";
    assertTrue(invalidMessage(nested).contains("入れ子"));
  }

  /** 依存順に工程を引き受け、並列候補を ID 順に返す。 */
  @Test
  void schedulerFollowsDependenciesAndDeterministicOrder() throws Exception {
    var valid = assertInstanceOf(
        WorkflowPlanValidator.Valid.class, WorkflowPlanValidator.validate(Files.readString(SAMPLE)));
    var scheduler = new WorkflowScheduler(valid.plan());
    assertEquals(List.of("draft"), scheduler.readySteps());
    assertEquals("draft", scheduler.claimNext());
    assertEquals(WorkflowStepState.RUNNING, scheduler.state("draft"));
    assertNull(scheduler.claimNext());
    scheduler.complete("draft", WorkflowScheduler.Outcome.SUCCEEDED);
    assertEquals(List.of("spec-review", "test-review"), scheduler.readySteps());
    assertEquals("spec-review", scheduler.claimNext());
    assertEquals("test-review", scheduler.claimNext());
    scheduler.complete("spec-review", WorkflowScheduler.Outcome.SUCCEEDED);
    assertEquals(WorkflowStepState.PENDING, scheduler.state("summarize"));
    scheduler.complete("test-review", WorkflowScheduler.Outcome.SUCCEEDED);
    assertEquals(List.of("summarize"), scheduler.readySteps());
    assertEquals("summarize", scheduler.claimNext());
    scheduler.complete("summarize", WorkflowScheduler.Outcome.SUCCEEDED);
    assertEquals(WorkflowScheduler.Status.SUCCEEDED, scheduler.status());
  }

  /** 失敗や停止で残りの工程が実行されないことを確認する。 */
  @Test
  void schedulerStopsDependentsOnFailureAndCancellation() throws Exception {
    var valid = assertInstanceOf(
        WorkflowPlanValidator.Valid.class, WorkflowPlanValidator.validate(Files.readString(SAMPLE)));
    var failed = new WorkflowScheduler(valid.plan());
    failed.claimNext();
    failed.complete("draft", WorkflowScheduler.Outcome.FAILED);
    assertEquals(WorkflowStepState.FAILED, failed.state("draft"));
    assertEquals(WorkflowStepState.NOT_RUN, failed.state("spec-review"));
    assertEquals(WorkflowStepState.NOT_RUN, failed.state("summarize"));
    assertEquals(WorkflowScheduler.Status.FAILED, failed.status());
    assertEquals(List.of(), failed.readySteps());
    assertThrows(IllegalStateException.class, () -> failed.complete("spec-review", WorkflowScheduler.Outcome.SUCCEEDED));
    var cancelled = new WorkflowScheduler(valid.plan());
    cancelled.claimNext();
    cancelled.cancel("draft");
    assertEquals(WorkflowStepState.CANCELLED, cancelled.state("draft"));
    assertEquals(WorkflowStepState.NOT_RUN, cancelled.state("spec-review"));
    assertEquals(WorkflowScheduler.Status.CANCELLED, cancelled.status());
  }

  private static String document(String steps) {
    return "{\"schemaVersion\":\"rei.workflow-plan/v1\",\"title\":\"t\",\"steps\":[" + steps + "]}";
  }

  private static String step(String id, List<String> dependsOn) {
    var deps = new StringBuilder();
    for (int i = 0; i < dependsOn.size(); i++) deps.append(i == 0 ? "" : ",").append("\"").append(dependsOn.get(i)).append("\"");
    return "{\"id\":\"" + id + "\",\"title\":\"t\",\"description\":\"d\"" + (dependsOn.isEmpty() ? "" : ",\"dependsOn\":[" + deps + "]") + "}";
  }

  private static String stepWithDeps(String id, String dependsJson) {
    return "{\"id\":\"" + id + "\",\"title\":\"t\",\"description\":\"d\",\"dependsOn\":[" + dependsJson + "]}";
  }

  private static String stepWithInput(String id, List<String> dependsOn, String fromStep, String fromOutput) {
    var deps = new StringBuilder();
    for (int i = 0; i < dependsOn.size(); i++) deps.append(i == 0 ? "" : ",").append("\"").append(dependsOn.get(i)).append("\"");
    return "{\"id\":\"" + id + "\",\"title\":\"t\",\"description\":\"d\""
        + (dependsOn.isEmpty() ? "" : ",\"dependsOn\":[" + deps + "]")
        + ",\"inputs\":[{\"id\":\"in\",\"description\":\"d\",\"from\":{\"stepId\":\"" + fromStep + "\",\"outputId\":\"" + fromOutput + "\"}}]}";
  }

  private static boolean hasMessage(WorkflowPlanValidator.Invalid result, String path, String message) {
    return result.diagnostics().stream().anyMatch(d -> d.path().equals(path) && d.message().equals(message));
  }

  private static String invalidMessage(String source) {
    var result = assertInstanceOf(WorkflowPlanValidator.Invalid.class, WorkflowPlanValidator.validate(source));
    return result.diagnostics().stream().map(WorkflowDiagnostic::message).reduce("", (a, b) -> a + b);
  }
}
