package dev.mikoto2000.rei.delegationplan;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Separate installation-level evidence attested by the operator after provider verification. */
@ConfigurationProperties("rei.delegation.plan-rollout")
public record VerifiedPlanRoutes(List<Route> routes) {
  public VerifiedPlanRoutes {
    routes = routes == null ? List.of() : List.copyOf(routes);
  }

  public record Route(
      String account,
      String registration,
      String providerScope,
      String billingRoute,
      String evidenceSha256) {
    boolean matches(String ref, String generation, String scope, String route) {
      return ref.equals(account)
          && generation.equals(registration)
          && scope.equals(providerScope)
          && route.equals(billingRoute)
          && evidenceSha256 != null
          && evidenceSha256.matches("[a-f0-9]{64}");
    }
  }
}
