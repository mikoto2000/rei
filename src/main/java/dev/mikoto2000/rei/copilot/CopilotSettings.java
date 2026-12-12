package dev.mikoto2000.rei.copilot;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Operator-owned registrations. User profiles can select references only. */
@ConfigurationProperties("rei.delegation.copilot")
public record CopilotSettings(
    boolean enabled,
    Set<String> allowedRoles,
    Path witnessDirectory,
    List<Install> installations,
    List<Account> accounts,
    List<Environment> environments) {
  public CopilotSettings {
    allowedRoles = allowedRoles == null ? Set.of() : Set.copyOf(allowedRoles);
    installations = installations == null ? List.of() : List.copyOf(installations);
    accounts = accounts == null ? List.of() : List.copyOf(accounts);
    environments = environments == null ? List.of() : List.copyOf(environments);
  }

  public record Install(String id, String distributionSha256, CopilotInstallation runtime) {}

  public record Account(
      String id,
      Path credentialFile,
      String credentialSha256,
      String generation,
      String principal,
      String billingOwner) {}

  public record Environment(
      String id,
      String installRef,
      String account,
      String billingRoute,
      boolean metadataAllowed,
      Set<String> models,
      Path activationEvidence,
      String activationEvidenceSha256) {
    public Environment {
      models = models == null ? Set.of() : Set.copyOf(models);
    }
  }
}
