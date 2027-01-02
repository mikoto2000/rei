package dev.mikoto2000.rei.workflow;

import dev.mikoto2000.rei.toolcontract.CredentialMask;
import dev.mikoto2000.rei.tooldelivery.ReadingRun;
import java.nio.file.Path;

/** Workflow の実行に必要な外部依存。既存の委譲・LLM・永続化の窓口だけを使う。 */
public interface WorkflowHost {
  /** 実行する Team の確認。 */
  boolean teamExists(String projectId, String id);

  /** 実行する Agent の確認。 */
  boolean agentExists(String id);

  /** Team がある場合は Team、なければ Agent を実行する。 */
  ExecutionResult execute(
      String projectId,
      Path projectRoot,
      String sessionId,
      String assigneeKind,
      String assigneeLabel,
      String task,
      String context);

  /** 利用可能な Agent の ID 一覧。 */
  default java.util.List<String> availableAgents() { return java.util.List.of(); }

  /** 利用可能な Team の ID 一覧。 */
  default java.util.List<String> availableTeams() { return java.util.List.of(); }

  /** LLM による定義案生成。 */
  String generateProposal(String purpose, String availableAgents, String availableTeams);

  /** 実行ごとの所有者 Run を作る。 */
  ReadingRun owner(String runId, String sessionId, Path projectRoot, String projectId);

  /** 実行結果。 */
  record ExecutionResult(String output, String detail, boolean success) {
    /** 受け取った情報からExecutionResultを作成する。 */
    public ExecutionResult {
      output = output == null ? null : CredentialMask.redact(output);
      detail = detail == null ? null : CredentialMask.redact(detail);
    }
  }
}
