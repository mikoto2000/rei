package dev.mikoto2000.rei.workflow;

/** LLM が生成した定義案。検証結果と一緒に利用者へ提示する。 */
public record WorkflowProposal(
    String sourceJson,
    WorkflowPlanValidator.Result validation,
    String model,
    String prompt) {}
