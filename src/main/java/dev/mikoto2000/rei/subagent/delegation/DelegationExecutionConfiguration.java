package dev.mikoto2000.rei.subagent.delegation;

import dev.mikoto2000.rei.core.datasource.ReiDataDirectory;
import dev.mikoto2000.rei.event.AgentEventBus;
import dev.mikoto2000.rei.llm.ChatConnectionService;
import dev.mikoto2000.rei.llm.ChatEndpointCatalog;
import dev.mikoto2000.rei.subagent.LocalAgentBackend;
import dev.mikoto2000.rei.subagent.SubAgentToolPolicy;
import java.time.Clock;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Local deployment wiring for the delegation application service. */
@Configuration(proxyBeanMethods = false)
class DelegationExecutionConfiguration {
  @Bean
  DelegationConfiguration localDelegationConfiguration(
      ChatEndpointCatalog catalog, SubAgentToolPolicy tools) {
    var loader = new DelegationConfigLoader(
        ReiDataDirectory.current().resolve("config/delegation"), tools,
        id -> catalog.profiles().stream().anyMatch(profile -> profile.id().equals(id)));
    var configuration = new DelegationConfiguration(loader);
    var load = configuration.reload();
    if (!load.valid())
      org.slf4j.LoggerFactory.getLogger(getClass()).warn(
          "Delegation configuration disabled: {}", load.problem());
    return configuration;
  }

  @Bean
  DelegationAdministration delegationAdministration(
      DelegationConfiguration configuration, DelegationService executor,
      BackendRegistry backends, ChatConnectionService connections, AgentEventBus events, Clock clock) {
    return new DelegationAdministration(configuration, executor, backends, connections, events, clock);
  }

  @Bean
  BackendRegistry delegationBackends(LocalAgentBackend backend) {
    return new BackendRegistry(List.of(backend));
  }

  @Bean
  DelegationService delegationService(
      BackendRegistry backends, LocalAgentBackend local, SubAgentToolPolicy policy) {
    return new DelegationService(backends, local::resolve, policy);
  }
}
