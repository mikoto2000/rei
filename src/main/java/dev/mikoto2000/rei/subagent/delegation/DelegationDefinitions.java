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
      String billingRoute) {
    public Profile(String id, String type, String connection, String model,
        Set<String> allowedModels, boolean enabled) {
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

  public record Policy(
      String id,
      Set<String> tools,
      int maxSteps,
      Duration timeout,
      boolean inheritApprovals,
      boolean enabled,
      DirectFilesystem filesystem,
      Set<String> sourcePaths) {
    public Policy(String id, Set<String> tools, int maxSteps, Duration timeout,
        boolean inheritApprovals, boolean enabled, DirectFilesystem filesystem) {
      this(id, tools, maxSteps, timeout, inheritApprovals, enabled, filesystem, Set.of());
    }

    public boolean permitsSource(String relative) {
      return sourcePaths.stream().anyMatch(rule -> rule.endsWith("/**")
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
      boolean enabled) {
    public Agent {
      allowedProfiles = Set.copyOf(allowedProfiles);
    }
  }
}
