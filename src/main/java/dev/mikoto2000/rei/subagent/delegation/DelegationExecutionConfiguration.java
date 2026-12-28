package dev.mikoto2000.rei.subagent.delegation;

import dev.mikoto2000.rei.subagent.LocalAgentBackend;
import dev.mikoto2000.rei.subagent.SubAgentProperties;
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
      SubAgentProperties properties, LocalAgentBackend backend, SubAgentToolPolicy tools) {
    var loader =
        new DelegationConfigLoader(
            properties.delegationDirectory(), tools, backend::knowsConnection);
    var configuration = new DelegationConfiguration(loader);
    var load = configuration.reload();
    if (!load.valid())
      org.slf4j.LoggerFactory.getLogger(getClass())
          .warn("Delegation configuration disabled: {}", load.problem());
    return configuration;
  }

  @Bean
  DelegationAdministration delegationAdministration(
      DelegationConfiguration configuration,
      DelegationService executor,
      BackendRegistry backends,
      LocalAgentBackend backend,
      Clock clock) {
    return new DelegationAdministration(
        configuration, executor, backends, backend::connection, clock);
  }

  @Bean
  TeamAdministration teamAdministration(
      SubAgentProperties properties,
      DelegationConfiguration configuration,
      DelegationAdministration delegation,
      dev.mikoto2000.rei.toolcontract.DelegationAccess access,
      dev.mikoto2000.rei.core.service.CommandCancellationService cancellation) {
    var teams =
        new TeamAdministration(
            properties.delegationDirectory().resolveSibling("teams"),
            configuration,
            delegation,
            access,
            cancellation,
            properties,
            java.time.Duration.ofMinutes(10));
    teams.reload();
    return teams;
  }

  @Bean
  BackendRegistry delegationBackends(List<AgentBackend<?>> installed) {
    return new BackendRegistry(installed);
  }

  @Bean
  DelegationService delegationService(
      BackendRegistry backends, LocalAgentBackend local, SubAgentToolPolicy policy) {
    return new DelegationService(backends, local::resolve, policy);
  }
}
