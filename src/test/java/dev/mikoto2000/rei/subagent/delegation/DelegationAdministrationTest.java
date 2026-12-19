package dev.mikoto2000.rei.subagent.delegation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.mikoto2000.rei.llm.ChatConnectionService;
import dev.mikoto2000.rei.llm.RunLlmConnection;
import dev.mikoto2000.rei.subagent.SubAgentToolPolicy;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DelegationAdministrationTest {
  @TempDir Path root;

  @Test
  void defaultUsesLocalMetadataThenCacheRefreshRequeriesAndOfflineNeverProbes() {
    var connections = mock(ChatConnectionService.class);
    var pinned = mock(RunLlmConnection.class);
    when(pinned.fingerprint()).thenReturn("fixed-binding");
    when(connections.captureLocalDelegation("local", null)).thenReturn(pinned);
    when(connections.bindLocalModel("local", null)).thenCallRealMethod();
    var endpoint = mock(dev.mikoto2000.rei.llm.ResolvedLlmEndpoint.class);
    when(pinned.endpoint()).thenReturn(endpoint);
    when(pinned.capabilities()).thenReturn(java.util.Map.of());
    when(connections.localDelegationModels(pinned))
        .thenReturn(List.of("one"))
        .thenReturn(List.of());
    var admin = admin(connections);
    assertThat(admin.models(null, "rei", "local", false, true).state()).isEqualTo("UNVERIFIED");
    org.mockito.Mockito.verify(connections, org.mockito.Mockito.never())
        .localDelegationModels(pinned);
    var first = admin.models(null, "rei", "local", false, false);
    assertThat(first.source()).isEqualTo("RUNTIME_METADATA");
    assertThat(first.models()).containsExactly("one");
    assertThat(first.fetchedAt()).isEqualTo(Instant.EPOCH);
    assertThat(admin.models(null, "rei", "local", false, false).source()).isEqualTo("CACHE");
    assertThat(admin.models(null, "rei", "local", false, true).models()).containsExactly("one");
    verify(connections).localDelegationModels(pinned);
    assertThat(admin.models(null, "rei", "local", true, false).state()).isEqualTo("EMPTY");
    verify(connections, times(2)).localDelegationModels(pinned);
    assertThatThrownBy(() -> admin.models(null, "rei", "local", true, true))
        .hasMessageContaining("MODEL_FLAGS_CONFLICT");
  }

  @Test
  void modelTemplatesAndValidationNeverContactTheConnectionService() {
    var connections = mock(ChatConnectionService.class);
    var admin = admin(connections);
    assertThat(admin.template("profile", "local-review", "local"))
        .contains("enabled: false", "connection-ref: 'local'")
        .doesNotContain("model-id");
    assertThat(admin.validate().valid()).isTrue();
    assertThat(admin.reload().valid()).isTrue();
    org.mockito.Mockito.verifyNoInteractions(connections);
  }

  @Test
  void initialAuthorityCannotRegisterOrReenterDuringAnUnboundConfigUpdate() {
    var admin = admin(mock(ChatConnectionService.class));
    var first = mock(dev.mikoto2000.rei.toolcontract.ParentCommands.Authority.class);
    var second = mock(dev.mikoto2000.rei.toolcontract.ParentCommands.Authority.class);
    when(first.installed()).thenReturn(true);
    when(second.installed()).thenReturn(true);
    admin.changeAuthority(() -> {
      assertThatThrownBy(() -> admin.registerParentAuthority(first))
          .hasMessageContaining("OWNERSHIP_UNAVAILABLE");
      assertThatThrownBy(() -> admin.changeAuthority(() -> true))
          .hasMessageContaining("OWNERSHIP_UNAVAILABLE");
      return true;
    });
    admin.registerParentAuthority(first);
    assertThatThrownBy(() -> admin.registerParentAuthority(second))
        .hasMessageContaining("OWNERSHIP_UNAVAILABLE");
    when(first.installed()).thenReturn(false);
    admin.registerParentAuthority(second);
    assertThatThrownBy(() -> admin.registerParentAuthority(first))
        .hasMessageContaining("OWNERSHIP_UNAVAILABLE");
  }

  private DelegationAdministration admin(ChatConnectionService connections) {
    return new DelegationAdministration(
        new DelegationConfiguration(
            new DelegationConfigLoader(
                root.resolve("config"), new SubAgentToolPolicy(Set.of()), "local"::equals)),
        mock(DelegationService.class),
        new BackendRegistry(List.of()),
        connections::bindLocalModel,
        Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
  }
}
