package dev.mikoto2000.rei.subagent.delegation;

import dev.mikoto2000.rei.subagent.LocalAgentBackend;
import dev.mikoto2000.rei.subagent.SubAgentToolPolicy;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Local deployment wiring for the delegation application service. */
@Configuration(proxyBeanMethods = false)
class DelegationExecutionConfiguration {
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
