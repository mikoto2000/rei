package dev.mikoto2000.rei.subagent.delegation;

import dev.mikoto2000.rei.subagent.SubAgentDefinition;
import java.time.Duration;
import java.util.Map;
import java.util.Set;

/** Validated, immutable snapshot shared by execution and configuration management. */
public record DelegationDefinitions(
    String revision,
    Map<String, Role> roles,
    Map<String, Profile> profiles,
    Map<String, Policy> policies,
    Map<String, Agent> agents) {
  public DelegationDefinitions {
    roles = Map.copyOf(roles);
    profiles = Map.copyOf(profiles);
    policies = Map.copyOf(policies);
    agents = Map.copyOf(agents);
  }

  public record Role(
      SubAgentDefinition definition,
      Set<String> required,
      boolean enabled,
      boolean textResult,
      String completion) {
    public Role {
      required = Set.copyOf(required);
    }
  }

  public record Profile(
      String id,
      String type,
      String connection,
      String model,
      Set<String> allowedModels,
      boolean enabled,
      String account,
      String billingRoute,
      String environment) {
    public Profile(
        String id,
        String type,
        String connection,
        String model,
        Set<String> allowedModels,
        boolean enabled,
        String account,
        String billingRoute) {
      this(id, type, connection, model, allowedModels, enabled, account, billingRoute, null);
    }

    public boolean fixedExternal() {
      return "plan-http".equals(type) || spawned();
    }

    public boolean spawned() {
      return "copilot".equals(type)
          || "codex-app-server".equals(type)
          || "codex-cli".equals(type)
          || "claude-code".equals(type);
    }

    public Profile(
        String id,
        String type,
        String connection,
        String model,
        Set<String> allowedModels,
        boolean enabled) {
      this(id, type, connection, model, allowedModels, enabled, null, null);
    }

    public Profile {
      allowedModels = Set.copyOf(allowedModels);
    }
  }

  public enum DirectFilesystem {
    NONE,
    READ
  }

  public record Grant(
      String id,
      Set<String> subjects,
      Set<String> projects,
      Set<String> roles,
      Set<String> agents,
      Set<String> profiles,
      Set<String> accounts,
      Set<String> routes,
      Set<String> purposes,
      Set<String> paths,
      java.time.Instant expires,
      int perActivation,
      int lifetime) {
    public Grant {
      subjects = Set.copyOf(subjects);
      projects = Set.copyOf(projects);
      roles = Set.copyOf(roles);
      agents = Set.copyOf(agents);
      profiles = Set.copyOf(profiles);
      accounts = Set.copyOf(accounts);
      routes = Set.copyOf(routes);
      purposes = Set.copyOf(purposes);
      paths = Set.copyOf(paths);
    }
  }

  public record Policy(
      String id,
      Set<String> tools,
      int maxSteps,
      Duration timeout,
      boolean inheritApprovals,
      boolean enabled,
      DirectFilesystem filesystem,
      Set<String> sourcePaths,
      int maxSnapshotBytes,
      Map<String, Grant> grants,
      int callLimit,
      boolean strictConcurrency,
      boolean strictCalls,
      @com.fasterxml.jackson.annotation.JsonInclude(
              com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
          String evaluationRule) {
    public String diversity() {
      return evaluationRule == null ? "preferred" : evaluationRule;
    }

    public Policy(
        String id,
        Set<String> tools,
        int maxSteps,
        Duration timeout,
        boolean inheritApprovals,
        boolean enabled,
        DirectFilesystem filesystem,
        Set<String> sourcePaths,
        int maxSnapshotBytes,
        Map<String, Grant> grants,
        int callLimit,
        boolean strictConcurrency,
        boolean strictCalls) {
      this(
          id,
          tools,
          maxSteps,
          timeout,
          inheritApprovals,
          enabled,
          filesystem,
          sourcePaths,
          maxSnapshotBytes,
          grants,
          callLimit,
          strictConcurrency,
          strictCalls,
          null);
    }

    public Policy(
        String id,
        Set<String> tools,
        int maxSteps,
        Duration timeout,
        boolean inheritApprovals,
        boolean enabled,
        DirectFilesystem filesystem) {
      this(
          id,
          tools,
          maxSteps,
          timeout,
          inheritApprovals,
          enabled,
          filesystem,
          Set.of(),
          262144,
          Map.of(),
          16,
          false,
          false);
    }

    public boolean permitsSource(String relative) {
      return sourcePaths.stream()
          .anyMatch(rule ->
              rule.endsWith("/**")
                  ? relative.startsWith(rule.substring(0, rule.length() - 2))
                  : relative.equals(rule));
    }

    public Policy(
        String id,
        Set<String> tools,
        int maxSteps,
        Duration timeout,
        boolean inheritApprovals,
        boolean enabled) {
      this(id, tools, maxSteps, timeout, inheritApprovals, enabled, DirectFilesystem.NONE);
    }

    public Policy {
      sourcePaths = Set.copyOf(sourcePaths);
      grants = Map.copyOf(grants);
      tools = Set.copyOf(tools);
    }
  }

  public record Agent(
      String id,
      String role,
      String policy,
      String defaultProfile,
      Set<String> allowedProfiles,
      boolean modelOverride,
      boolean enabled,
      boolean autoSelect) {
    public Agent(
        String id,
        String role,
        String policy,
        String defaultProfile,
        Set<String> allowedProfiles,
        boolean modelOverride,
        boolean enabled) {
      this(id, role, policy, defaultProfile, allowedProfiles, modelOverride, enabled, false);
    }

    public Agent {
      allowedProfiles = Set.copyOf(allowedProfiles);
    }
  }
}
