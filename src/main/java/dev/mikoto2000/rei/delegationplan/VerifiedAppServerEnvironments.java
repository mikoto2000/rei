package dev.mikoto2000.rei.delegationplan;

import dev.mikoto2000.rei.chatgpt.PlanAppServerClient;
import dev.mikoto2000.rei.subagent.delegation.DelegationDefinitions;
import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import java.util.List;
import java.util.Objects;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Local operator evidence binds a specific managed launcher, provider account and explicit model.
 */
@ConfigurationProperties("rei.delegation.app-server-rollout")
public record VerifiedAppServerEnvironments(List<Environment> environments) {
  public VerifiedAppServerEnvironments {
    environments = environments == null ? List.of() : List.copyOf(environments);
  }

  public record Environment(
      String id,
      String installationRef,
      String launcherAuthority,
      String platform,
      String version,
      String account,
      String registration,
      String providerScope,
      String billingRoute,
      String model,
      String evidenceSha256) {}

  Environment require(
      DelegationDefinitions.Profile profile,
      String generation,
      String scope,
      PlanAppServerClient.Launcher launcher) {
    var environment =
        require(profile.environment(), profile.account(), generation, scope, launcher);
    if (!profile.billingRoute().equals(environment.billingRoute())
        || !profile.model().equals(environment.model())) throw unverified();
    return environment;
  }

  Environment require(
      String id,
      String account,
      String generation,
      String scope,
      PlanAppServerClient.Launcher launcher) {
    var matches = environments.stream().filter(e -> Objects.equals(e.id(), id)).toList();
    if (launcher == null || matches.size() != 1) throw unverified();
    var e = matches.getFirst();
    if (e.installationRef() == null
        || !e.installationRef().matches("[a-zA-Z0-9_-]{1,64}")
        || !launcher.authority().equals(e.launcherAuthority())
        || !launcher.platform().equals(e.platform())
        || !launcher.version().equals(e.version())
        || !account.equals(e.account())
        || !generation.equals(e.registration())
        || !scope.equals(e.providerScope())
        || e.billingRoute() == null
        || e.model() == null
        || e.evidenceSha256() == null
        || !e.evidenceSha256().matches("[a-f0-9]{64}")) throw unverified();
    return e;
  }

  private static DelegationProblem unverified() {
    return new DelegationProblem(DelegationProblem.Code.CAPABILITY_UNVERIFIED);
  }
}
