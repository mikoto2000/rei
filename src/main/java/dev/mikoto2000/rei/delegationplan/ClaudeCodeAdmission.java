package dev.mikoto2000.rei.delegationplan;

/**
 * Deployment authority for effective isolation, single-issue and exclusive payer ownership. No live
 * implementation is installed until these properties are established on the target OS. User
 * configuration cannot grant this authority.
 */
@FunctionalInterface
public interface ClaudeCodeAdmission {
  void require(ClaudeCodeInstallations.Installation installation);
}
