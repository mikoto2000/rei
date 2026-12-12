package dev.mikoto2000.rei.delegationplan;

import dev.mikoto2000.rei.subagent.delegation.DelegationDefinitions;
import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Administrator-owned installation inventory. A matching inventory is necessary for admission. */
@ConfigurationProperties("rei.delegation.codex-cli")
public record CodexCliInstallations(List<Installation> installations) {
  public static final String VERSION = "0.162.1";

  public CodexCliInstallations {
    installations = installations == null ? List.of() : List.copyOf(installations);
  }

  public record Installation(
      String id,
      String installRef,
      Path directory,
      String treeSha256,
      String binarySha256,
      String platform,
      String version,
      String account,
      String registration,
      String providerScope,
      String billingRoute,
      String model) {
    Path verify() {
      return VerifiedCliExecutable.verify(
          directory, installRef, treeSha256, binarySha256, platform, version, VERSION, "codex");
    }
  }

  Installation match(DelegationDefinitions.Profile p, String generation, String scope) {
    var candidates =
        installations.stream().filter(i -> Objects.equals(i.id(), p.environment())).toList();
    if (candidates.size() != 1) throw unavailable();
    var i = candidates.getFirst();
    if (!p.account().equals(i.account())
        || !generation.equals(i.registration())
        || !scope.equals(i.providerScope())
        || !p.billingRoute().equals(i.billingRoute())
        || !p.model().equals(i.model())) throw unavailable();
    return i;
  }

  static DelegationProblem unavailable() {
    return new DelegationProblem(DelegationProblem.Code.CAPABILITY_UNVERIFIED);
  }
}
