package dev.mikoto2000.rei.copilot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CopilotManagementTest {
  @TempDir Path root;

  @Test
  void statusAndOfflineDiscoveryDoNotLaunchAndAnInvalidatedRegistrationCannotUseCachedModels()
      throws Exception {
    var provider = CopilotFixture.provider(root, Clock.systemUTC(), "product-success");
    assertThat(provider.authentication("fixture", "default")).isEqualTo("REGISTERED");
    assertThat(provider.models("fixture", "default", false, true).source()).isEqualTo("NONE");
    assertThatThrownBy(() -> provider.models("fixture", "default", true, true))
        .isInstanceOf(DelegationProblem.class);
    assertThat(provider.models("fixture", "default", false, false).ids())
        .containsExactly("fixture-model");
    assertThat(provider.models("fixture", "default", false, true).source()).isEqualTo("CACHE");
    var bound = provider.bind("fixture", "default", "fixture-plan", "fixture-model");
    assertThat(bound.scope()).startsWith("copilot-");
    assertThatThrownBy(() -> provider.bind("fixture", "default", "other", "fixture-model"))
        .isInstanceOf(DelegationProblem.class);
    Files.writeString(root.resolve("copilot-fixture-evidence.json"), "{}");
    assertThatThrownBy(() -> provider.bind("fixture", "default", "fixture-plan", "fixture-model"))
        .isInstanceOf(DelegationProblem.class);
    Files.writeString(root.resolve("copilot-test-token"), "rotated-fixture-token");
    assertThat(provider.authentication("fixture", "default")).isEqualTo("PROFILE_REVOKED");
    assertThatThrownBy(() -> provider.models("fixture", "default", false, true))
        .isInstanceOf(DelegationProblem.class);
  }

  @Test
  void payerScopeIsIndependentOfAccountProfileGenerationAndBillingRoute() throws Exception {
    var original = CopilotFixture.provider(root, Clock.systemUTC(), "product-success");
    var settings = original.settings();
    var a = settings.accounts().getFirst();
    var rotated =
        new CopilotSettings.Account(
            "second",
            a.credentialFile(),
            "c".repeat(64),
            "next-generation",
            "another-login",
            a.billingOwner().toUpperCase(java.util.Locale.ROOT));
    var profile =
        new CopilotSettings.Environment(
            "other", "local", "second", "other-route", false, java.util.Set.of(), null, null);
    var updated =
        new CopilotSettings(
            true,
            settings.allowedRoles(),
            settings.witnessDirectory(),
            settings.installations(),
            java.util.List.of(rotated),
            java.util.List.of(profile));
    assertThat(new CopilotDelegation(updated, Clock.systemUTC()).scope("other", "second"))
        .isEqualTo(original.scope("fixture", "default"));
  }

  @Test
  void explicitRefreshRequiresTheRegisteredPrincipal() throws Exception {
    var provider = CopilotFixture.provider(root, Clock.systemUTC(), "no-auth");
    assertThatThrownBy(() -> provider.models("fixture", "default", true, false))
        .isInstanceOf(DelegationProblem.class);
    assertThat(provider.models("fixture", "default", false, true).ids()).isEmpty();
  }

  @Test
  void cancellationDuringStartupReleasesTheIsolatedHome() {
    var stopped = new AtomicBoolean(true);
    Path home;
    try (var runtime = CopilotRuntimeTest.peer("success", stopped::get)) {
      home = runtime.home();
      assertThatThrownBy(runtime::start).isInstanceOf(IllegalStateException.class);
    }
    assertThat(home).doesNotExist();
  }

  @Test
  @org.junit.jupiter.api.condition.EnabledIfSystemProperty(
      named = "rei.test.copilot.runtime",
      matches = ".+")
  void provisionedRuntimeHandshakesWithoutCredentialsOrInference() {
    var path = Path.of(System.getProperty("rei.test.copilot.runtime"));
    var installation =
        new CopilotInstallation(
            path,
            System.getProperty("rei.test.copilot.tree"),
            CopilotInstallation.platform(),
            CopilotInstallation.RUNTIME_VERSION);
    try (var runtime =
        CopilotRuntime.owned(installation, null, java.time.Duration.ofSeconds(20), () -> false)) {
      runtime.start();
      assertThat(runtime.await(runtime.client().getAuthStatus()).isAuthenticated()).isFalse();
    }
  }
}
