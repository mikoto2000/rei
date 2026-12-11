package dev.mikoto2000.rei.subagent;

import dev.mikoto2000.rei.core.policy.ActionCapability;
import dev.mikoto2000.rei.core.policy.InvalidToolArgumentsException;
import dev.mikoto2000.rei.core.policy.ToolPermissionPolicy;
import dev.mikoto2000.rei.toolcontract.ArgumentIssue;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 委譲ツール権限の指定を解決し、利用する対象を確定する。
 *
 * <p>Resolve host-controlled child definitions, never capabilities claimed in model arguments.
 */
@Component
public final class DelegationToolPermissionResolver {
  /** 登録台帳。 */
  private final ObjectProvider<SubAgentRegistry> registry;

  /** 子判断基準。 */
  private final ObjectProvider<SubAgentToolPolicy> childPolicy;

  /** 保存や受け渡しに用いるデータ形式の変換。 */
  private final JsonMapper json = JsonMapper.builder().build();

  /** 自動。 */
  private dev.mikoto2000.rei.chatgpt.PlanDelegationProperties automatic;

  /** 補助エージェントへの委譲で使用する自動を設定する。 */
  @org.springframework.beans.factory.annotation.Autowired(required = false)
  public void setAutomatic(dev.mikoto2000.rei.chatgpt.PlanDelegationProperties automatic) {
    this.automatic = automatic;
  }

  /** 指定された値や利用先を使って、DelegationToolPermissionResolverを初期化する。 */
  public DelegationToolPermissionResolver(
      ObjectProvider<SubAgentRegistry> registry, ObjectProvider<SubAgentToolPolicy> childPolicy) {
    this.registry = registry;
    this.childPolicy = childPolicy;
  }

  /** 補助エージェントへの委譲において、委譲ツール権限対象の解決への対応可否を返す。 */
  public static boolean supports(String tool) {
    return Set.of("delegateTask", "delegateTasks", "delegateTaskGraph", "judgeSubAgentAnswers")
        .contains(tool);
  }

  /** 利用条件に合わない指定を受け付けないよう、入力内容を検証する。 */
  public void validate(String tool, String input) {
    if (!Set.of("delegateTask", "delegateTasks").contains(tool)) return;
    var issues = new ArrayList<>(DelegationArguments.problems(tool, input));
    JsonNode root = null;
    try {
      root = json.readTree(input);
    } catch (RuntimeException invalid) {
      /* Report the safe syntax error collected above. */
    }
    Iterable<JsonNode> requests =
        root == null || !root.isObject()
            ? List.of()
            : "delegateTasks".equals(tool)
                ? (root.path("requests").isArray() && root.path("requests").size() <= 8
                    ? root.path("requests")
                    : List.of())
                : List.of(root);
    int index = 0;
    boolean modelSelection = false;
    for (var request : requests) {
      String prefix = "delegateTasks".equals(tool) ? "requests[" + (index++) + "]" : "arguments";
      if (!request.isObject() || !request.path("agent").isString()) continue;
      var definition = registry.getObject().findById(request.path("agent").asString());
      if (definition.isEmpty()) {
        issues.add(new ArgumentIssue(prefix + ".agent", "select an available registered role"));
        continue;
      }
      try {
        childPolicy.getObject().validate(definition.get().requestedTools());
      } catch (IllegalArgumentException invalid) {
        issues.add(
            new ArgumentIssue(prefix + ".agent", "select a role compatible with the tool policy"));
      }
      String backend =
          request.path("backendId").isString()
              ? DelegationArguments.optional(request.path("backendId").asString())
              : null;
      if (backend != null
          && !backend.equals("local")
          && request.path("expectedOutput").isString()
          && DelegationArguments.optional(request.path("expectedOutput").asString()) != null) {
        try {
          ExpectedOutputConditions.validate(
              request.path("expectedOutput").asString(), definition.get().resultSchema());
        } catch (IllegalArgumentException invalid) {
          var issue = new ArgumentIssue(prefix + ".expectedOutput", invalid.getMessage());
          if (!issues.contains(issue)) issues.add(issue);
        }
      }
      var models = dev.mikoto2000.rei.chatgpt.ChatGptModelChoices.models(automatic);
      String account =
          request.path("accountRef").isString()
              ? DelegationArguments.optional(request.path("accountRef").asString())
              : null;
      String model =
          request.path("modelId").isString()
              ? DelegationArguments.optional(request.path("modelId").asString())
              : null;
      // This is selection from an enabled, administrator-owned enum, never expansion of a grant.
      // Account denial, disabled delegation, missing choices and other backends stay policy
      // refusals.
      if ("chatgpt-plan".equals(backend)
          && !models.isEmpty()
          && account != null
          && automatic.allowedAccounts().contains(account)
          && model != null
          && !automatic.allowedModels().contains(model)) {
        modelSelection = true;
        issues.add(
            new ArgumentIssue(
                prefix + ".modelId",
                "choose an exact administrator-permitted ID from "
                    + json.writeValueAsString(models)
                    + "; use the ID, not a display name or guessed alias. If the human explicitly requested a different model, ask before proposing another. This validation does not authorize execution; normal policy and approval still apply."));
      }
    }
    if (!issues.isEmpty()) {
      String guidance = DelegationArguments.guidance(issues);
      if (modelSelection) {
        // Another request in the batch may have a real account/backend-policy refusal.
        // Do not mask that refusal with a repairable model selection from a different request.
        for (var request : requests)
          if (request.isObject()) {
            String backend =
                request.path("backendId").isString()
                    ? DelegationArguments.optional(request.path("backendId").asString())
                    : null;
            String account =
                request.path("accountRef").isString()
                    ? DelegationArguments.optional(request.path("accountRef").asString())
                    : null;
            String model =
                request.path("modelId").isString()
                    ? DelegationArguments.optional(request.path("modelId").asString())
                    : null;
            if (backend != null
                && !backend.equals("local")
                && account != null
                && (!automatic.allowedAccounts().contains(account)
                    || !backend.equals("chatgpt-plan")
                        && model != null
                        && !automatic.allowedModels().contains(model)))
              automatic.check(account, model);
          }
        throw new InvalidToolArgumentsException(
            guidance, issues, InvalidToolArgumentsException.Kind.MODEL_SELECTION);
      }
      throw new InvalidToolArgumentsException(guidance, issues);
    }
    if (automatic != null)
      for (var request : requests) {
        String backend = DelegationArguments.optional(request.path("backendId").asString(""));
        if (backend != null && !backend.equals("local"))
          automatic.check(
              request.path("accountRef").asString(), request.path("modelId").asString());
      }
  }

  /** 指定や設定を照合し、実際に利用する対象を確定する。 */
  public Set<ActionCapability> resolve(
      String tool, String input, Function<String, Set<ActionCapability>> capabilities) {
    try {
      var root = json.readTree(input);
      if (root == null || !root.isObject()) return all();
      var required = EnumSet.of(ActionCapability.READ);
      if ("delegateTasks".equals(tool)) {
        var requests = root.path("requests");
        // 扱える量を超える要求を検出し、上限に応じた扱いを選ぶ。
        if (!requests.isArray() || requests.isEmpty() || requests.size() > 8) return all();
        for (var request : requests) required.addAll(child(request, capabilities));
      } else if ("delegateTaskGraph".equals(tool)) {
        var nodes = root.path("spec").path("nodes");
        if (!nodes.isArray() || nodes.isEmpty() || nodes.size() > 16) return all();
        required.add(ActionCapability.LOCAL_WRITE);
        for (var node : nodes) {
          if (!node.path("backendId").isMissingNode()) return all();
          required.addAll(child(node, capabilities));
        }
      } else {
        if ("judgeSubAgentAnswers".equals(tool) && !root.path("backendId").isMissingNode())
          return all();
        required.addAll(child(root, capabilities));
      }
      return Set.copyOf(required);
    } catch (RuntimeException error) {
      // Unavailable definitions, malformed JSON and unknown destinations never gain a read grant.
      return all();
    }
  }

  /** 補助エージェントへの委譲で用いる子を返す。 */
  private Set<ActionCapability> child(
      JsonNode request, Function<String, Set<ActionCapability>> capabilities) {
    if (!request.isObject() || !request.path("agent").isString()) return all();
    var definition = registry.getObject().findById(request.path("agent").asString()).orElseThrow();
    var policy = childPolicy.getObject();
    policy.validate(definition.requestedTools());
    var required = EnumSet.of(ActionCapability.READ);
    for (var tool : policy.effectiveTools(definition.requestedTools())) {
      required.addAll(ToolPermissionPolicy.intrinsicCapabilities(tool));
      required.addAll(capabilities.apply(tool));
    }
    var backend = request.path("backendId");
    if (!backend.isMissingNode() && !backend.isNull() && !backend.isString()) return all();
    switch (backend.isMissingNode() || backend.isNull() || backend.asString().isBlank()
        ? "local"
        : backend.asString()) {
      case "local" -> {}
      case "chatgpt-plan" -> {
        required.add(ActionCapability.NETWORK_WRITE);
        required.add(ActionCapability.EXTERNAL_SIDE_EFFECT);
        required.addAll(capabilities.apply("requestChatGptPlanSubAgent"));
      }
      case "codex-app-server", "copilot" -> {
        required.add(ActionCapability.NETWORK_WRITE);
        required.add(ActionCapability.EXTERNAL_SIDE_EFFECT);
        required.add(ActionCapability.EXECUTE);
        required.addAll(
            capabilities.apply(
                "copilot".equals(backend.asString())
                    ? "requestCopilotSubAgent"
                    : "requestCodexAppServerSubAgent"));
      }
      default -> {
        return all();
      }
    }
    return required;
  }

  /** 補助エージェントへの委譲で用いる全対象を返す。 */
  private static Set<ActionCapability> all() {
    return Set.copyOf(EnumSet.allOf(ActionCapability.class));
  }
}
