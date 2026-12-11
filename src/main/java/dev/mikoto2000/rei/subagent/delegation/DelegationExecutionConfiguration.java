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
      Clock clock,
      java.util.Optional<dev.mikoto2000.rei.modeloptions.PlanDelegationCatalog> planCatalog) {
    return new DelegationAdministration(
        configuration, executor, backends, backend::connection, clock, planCatalog.orElse(null));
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
