package dev.mikoto2000.rei.workflow;

import dev.mikoto2000.rei.llm.LlmFeature;
import dev.mikoto2000.rei.llm.LlmModelProvider;
import dev.mikoto2000.rei.subagent.SubAgentRunner;
import dev.mikoto2000.rei.subagent.delegation.DelegationAdministration;
import dev.mikoto2000.rei.subagent.delegation.TeamAdministration;
import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import dev.mikoto2000.rei.tooldelivery.ReadingRun;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** 既存の TeamAdministration と LLM を Workflow の実行・生成へ接続する。 */
@Component
public final class WorkflowHostAdapter implements WorkflowHost {
  private final ObjectProvider<TeamAdministration> teams;
  private final ObjectProvider<LlmModelProvider> models;
  private final Supplier<String> selectedModel;
  private final ObjectProvider<DelegationAdministration> delegation;

  /** 指定された依存を使ってアダプターを初期化する。 */
  @Autowired
  public WorkflowHostAdapter(
      ObjectProvider<TeamAdministration> teams,
      ObjectProvider<LlmModelProvider> models,
      ObjectProvider<DelegationAdministration> delegation,
      @org.springframework.beans.factory.annotation.Value(
              "${rei.workflow.model:${spring.ai.openai.chat.options.model}}")
          String selectedModel) {
    this.teams = teams;
    this.models = models;
    this.delegation = delegation;
    this.selectedModel = () -> selectedModel;
  }

  /** Team が登録済みかを返す。 */
  @Override
  public boolean teamExists(String projectId, String id) {
    var service = teams.getIfAvailable();
    if (service == null) return false;
    try {
      service.show(id);
      return true;
    } catch (RuntimeException missing) {
      return false;
    }
  }

  /** Agent が登録済みかを返す。 */
  @Override
  public boolean agentExists(String id) {
    var service = delegation.getIfAvailable();
    if (service == null) return false;
    try {
      service.definitions("agents", id);
      return true;
    } catch (RuntimeException missing) {
      return false;
    }
  }

  /** 既存の Team 実行契約で担当を実行する。 */
  @Override
  public ExecutionResult execute(
      String projectId,
      Path projectRoot,
      String sessionId,
      String assigneeKind,
      String assigneeLabel,
      String task,
      String context) {
    try {
      if ("team".equalsIgnoreCase(assigneeKind)) {
        var service = teams.getIfAvailable();
        if (service == null) return new ExecutionResult(null, "DELEGATION_UNAVAILABLE", false);
        var owner = owner("workflow-" + java.util.UUID.randomUUID(), sessionId, projectRoot, projectId);
        var result =
            service.run(
                assigneeLabel,
                context == null || context.isBlank() ? task : task + "\n\n" + context,
                owner,
                new CompletableFuture<>(),
                ignored -> {});
        var output =
            result.members().stream()
                .map(TeamAdministration.MemberResult::output)
                .filter(value -> value != null && !value.isBlank())
                .reduce("", (left, right) -> left.isBlank() ? right : left + "\n" + right);
        return new ExecutionResult(output, result.code().name(), result.code() == DelegationProblem.Code.OK);
      }
      var delegationService = delegation.getIfAvailable();
      if (delegationService == null) return new ExecutionResult(null, "DELEGATION_UNAVAILABLE", false);
      var owner = owner("workflow-agent-" + java.util.UUID.randomUUID(), sessionId, projectRoot, projectId);
      var result = delegationService.run(assigneeLabel, task, null, null, owner);
      return new ExecutionResult(result.output(), result.state(), "COMPLETED".equals(result.state()));
    } catch (RuntimeException error) {
      var problem = DelegationProblem.find(error);
      return new ExecutionResult(null, problem == null ? error.getMessage() : problem.code().name(), false);
    }
  }

  /** LLM に定義案の JSON を生成させる。 */
  @Override
  public String generateProposal(String purpose, String availableAgents, String availableTeams) {
    var provider = models.getIfAvailable();
    if (provider == null) throw new IllegalStateException("LLM_UNAVAILABLE");
    ChatModel model = provider.chatModel(LlmFeature.CHAT);
    if (model == null) throw new IllegalStateException("LLM_UNAVAILABLE");
    var prompt =
        "目的から Dynamic Workflow の手順書を rei.workflow-plan/v1 の JSON 1 個だけで返す。"
            + "説明文やコードフェンスを付けない。工程 ID は英小文字の英数字と _ -。dependsOn は循環させない。"
            + "担当は assignee:{kind:agent|team,label:表示名}。利用可能な Agent は "
            + availableAgents
            + "、Team は "
            + availableTeams
            + "。目的: "
            + purpose;
    var options = provider.requestOptions(LlmFeature.CHAT, selectedModel.get(), false);
    var response = model.call(new Prompt(new UserMessage(prompt), options));
    if (response == null) return "";
    var generation = response.getResult();
    if (generation == null) return "";
    var output = generation.getOutput();
    if (output == null) return "";
    var text = output.getText();
    return text == null ? "" : text.strip();
  }

  /** 実行ごとの所有者 Run を作る。 */
  @Override
  public ReadingRun owner(String runId, String sessionId, Path projectRoot, String projectId) {
    return SubAgentRunner.shellDelegationOwner(runId, sessionId, projectRoot, projectId);
  }

  /** 実行契約で使う既存 Team を表示する。 */
  public java.util.List<String> teams() {
    var service = teams.getIfAvailable();
    return service == null ? java.util.List.of() : service.list();
  }
}
