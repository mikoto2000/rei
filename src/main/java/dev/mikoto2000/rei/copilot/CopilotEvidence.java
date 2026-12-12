package dev.mikoto2000.rei.copilot;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.time.Instant;
import java.util.Map;

/**
 * Matches operator-supplied, expiring deployment evidence against the effective SDK and account.
 */
final class CopilotEvidence {
  private static final JsonMapper JSON =
      JsonMapper.builder()
          .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
          .enable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .build();

  private CopilotEvidence() {}

  static Map<String, String> tuple(
      String environment,
      String model,
      CopilotSettings.Account account,
      String route,
      CopilotSettings.Install install) {
    return Map.ofEntries(
        Map.entry("environment", environment),
        Map.entry("model", model),
        Map.entry("account", account.id()),
        Map.entry("generation", account.generation()),
        Map.entry("credentialSha256", account.credentialSha256()),
        Map.entry("principal", account.principal()),
        Map.entry("billingOwner", account.billingOwner()),
        Map.entry("billingRoute", route),
        Map.entry("installRef", install.id()),
        Map.entry("distributionSha256", install.distributionSha256()),
        Map.entry("treeSha256", install.runtime().treeSha256()),
        Map.entry("installDirectory", install.runtime().directory().toString()),
        Map.entry("classifier", install.runtime().classifier()),
        Map.entry("runtimeVersion", install.runtime().version()),
        Map.entry("sdkVersion", CopilotInstallation.SDK_VERSION));
  }

  static final java.util.Set<String> REQUIRED =
      java.util.Set.of(
          "managed-read-only-install",
          "isolated-home-and-cwd",
          "tool-free",
          "fixed-context-only",
          "single-provider-issue",
          "no-model-fallback",
          "copilot-entitlement",
          "model-entitlement",
          "billing-owner",
          "network-isolation",
          "runtime-crash-recovery",
          "billing-lineage");

  static void require(
      CopilotSettings.Environment environment,
      CopilotDelegation.Binding binding,
      CopilotSettings.Install install,
      CopilotSettings.Account account,
      Instant now) {
    var file = environment.activationEvidence();
    try {
      if (file == null
          || !file.isAbsolute()
          || !file.equals(file.toRealPath())
          || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw missing();
      byte[] bytes;
      try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
        bytes = input.readNBytes(32769);
      }
      if (bytes.length > 32768
          || !CopilotAccounts.digest(bytes).equals(environment.activationEvidenceSha256()))
        throw missing();
      var doc = JSON.readTree(bytes);
      if (!doc.path("binding")
              .equals(
                  JSON.valueToTree(
                      tuple(
                          environment.id(),
                          binding.model(),
                          account,
                          binding.billingRoute(),
                          install)))
          || !Instant.parse(doc.path("expires").asText()).isAfter(now)) throw missing();
      for (var claim : REQUIRED)
        if (!doc.path("verified").path(claim).isBoolean()
            || !doc.path("verified").path(claim).booleanValue()) throw missing();
      if (!doc.path("reportSha256").asText().matches("[a-f0-9]{64}")) throw missing();
    } catch (IOException | java.time.DateTimeException error) {
      throw missing();
    }
  }

  private static DelegationProblem missing() {
    return new DelegationProblem(DelegationProblem.Code.CAPABILITY_UNVERIFIED);
  }
}
