package dev.mikoto2000.rei.workflow;

import dev.mikoto2000.rei.core.project.ProjectService;
import dev.mikoto2000.rei.output.CommandOutput;
import java.nio.file.Files;
import java.nio.file.Path;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

/** Workflow の定義案作成・承認・実行・状態確認を行う Shell コマンド。 */
@Component
@Command(name = "workflow", description = "Dynamic Workflow の定義案を確認し、承認後に実行します", mixinStandardHelpOptions = true)
public final class WorkflowCommand implements java.util.concurrent.Callable<Integer> {
  private WorkflowExecutionService workflows;
  private ProjectService projects;
  private CommandOutput output;

  /** picocli のテストと一時的な生成に必要な既定コンストラクター。 */
  public WorkflowCommand() {}

  /** 実行サービスと現在の Shell 所有情報を接続する。 */
  @Autowired
  @edu.umd.cs.findbugs.annotations.SuppressFBWarnings(value = "EI_EXPOSE_REP2", justification = "Shell command uses the shared injected service")
  void configure(WorkflowExecutionService workflows, ProjectService projects) {
    this.workflows = workflows;
    this.projects = projects;
  }

  @Spec picocli.CommandLine.Model.CommandSpec spec;

  /** 操作。 */
  @Parameters(index = "0", arity = "0..1", defaultValue = "list", paramLabel = "list|propose|show|approve|reject|run|runs|run-show|retry|cancel")
  String action;

  /** 対象 ID。 */
  @Parameters(index = "1", arity = "0..1")
  String value;

  @Option(names = "--purpose", description = "LLM に手順書案を作らせる目的")
  String purpose;

  @Option(names = "--source-file", description = "手動入力する手順書 JSON のファイル")
  String sourceFile;

  @Option(names = "--source-json", description = "手動入力する手順書 JSON")
  String sourceJson;

  /** 利用者向けの出力先を設定する。 */
  public void setShellOutput(java.io.PrintWriter writer) {
    this.output = CommandOutput.from(writer);
  }

  /** コマンドを実行する。 */
  @Override
  public Integer call() {
    var writer = output == null ? CommandOutput.from(spec.commandLine().getOut()) : output;
    try {
      if (!java.util.Set.of("propose","list","runs").contains(action) && (value == null || value.isBlank()))
        throw new WorkflowException("INVALID_REQUEST", "ID is required for " + action);
      var project = projects.currentContext();
      var sessionId = projects.currentSessionId();
      var result = switch (action) {
        case "propose" -> propose(project.id(), sessionId);
        case "show" -> workflows.listDefinitions(project.id(), sessionId).stream()
            .filter(definition -> definition.id().equals(value)).findFirst()
            .orElseThrow(() -> new WorkflowException("DEFINITION_NOT_FOUND", value));
        case "approve" -> workflows.approve(value, "user");
        case "reject" -> workflows.reject(value, "user");
        case "run" -> workflows.run(value, sessionId);
        case "runs" -> workflows.listRuns(project.id(), sessionId);
        case "run-show" -> workflows.getRun(value);
        case "retry" -> workflows.retry(value);
        case "cancel" -> workflows.cancel(value);
        default -> workflows.listDefinitions(project.id(), sessionId);
      };
      writer.println(tools.jackson.databind.json.JsonMapper.builder().build().writerWithDefaultPrettyPrinter().writeValueAsString(result));
      return 0;
    } catch (RuntimeException error) {
      writer.println("[workflow] " + (error instanceof WorkflowException workflow ? workflow.code() : error.getMessage()));
      return 1;
    }
  }

  private WorkflowDefinition propose(String projectId, String sessionId) {
    if (sourceJson != null && !sourceJson.isBlank()) return workflows.createDefinition(projectId, sessionId, sourceJson, "user");
    if (sourceFile != null && !sourceFile.isBlank()) {
      try {
        return workflows.createDefinition(projectId, sessionId, Files.readString(Path.of(sourceFile)), "user");
      } catch (java.io.IOException error) {
        throw new WorkflowException("INVALID_REQUEST", "Cannot read source file");
      }
    }
    if (purpose == null || purpose.isBlank()) throw new WorkflowException("INVALID_REQUEST", "Use --purpose or --source-json");
    return workflows.propose(projectId, sessionId, purpose, "llm");
  }
}
