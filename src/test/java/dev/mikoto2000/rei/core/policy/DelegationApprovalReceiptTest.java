package dev.mikoto2000.rei.core.policy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.core.chat.AgentRunScope;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

@Tag("integration")
class DelegationApprovalReceiptTest {
  private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
  @TempDir Path root;

  @Test
  void shellDecisionPreparesOneExactReceiptAndRecoversAfterRepositoryReopen() {
    var repository = repository(NOW);
    var owner = owner("project", "session");
    var binding = binding("attempt", "1");
    var approval = repository.requestDelegation(owner, binding, "Fixed paths and limits");
    assertThat(repository.list("project")).isEmpty();
    assertThat(repository.shellDelegations("project", "session")).containsExactly(approval);
    assertThat(repository.shellDelegations("project", "other")).isEmpty();
    assertThatThrownBy(() -> repository.prepareDelegation(approval.id(), owner, binding))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> repository.decide("project", approval.id(), true))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () -> repository.decideShellDelegation("project", "other", approval.id(), true))
        .isInstanceOf(IllegalArgumentException.class);

    try (var ignored = AgentRunScope.open(owner)) {
      assertThatThrownBy(
              () -> repository.decideShellDelegation("project", "session", approval.id(), true))
          .isInstanceOf(IllegalStateException.class);
    }
    assertThat(repository.decideShellDelegation("project", "session", approval.id(), true).status())
        .isEqualTo("APPROVED");
    var receipt = repository.prepareDelegation(approval.id(), owner, binding);
    assertThat(reopen().prepareDelegation(approval.id(), owner, binding)).isEqualTo(receipt);
    assertThat(receipt.approver()).isEqualTo("local-shell");
    assertThatThrownBy(() ->
            repository.prepareDelegation(approval.id(), owner, binding("another-attempt", "1")))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(
            () -> repository.prepareDelegation(approval.id(), owner, binding("attempt", "2")))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(
            () -> repository.prepareDelegation(approval.id(), owner("other", "session"), binding))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> repository.prepareDelegation("forged-id", owner, binding))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(
            () -> repository(NOW.plusSeconds(62)).prepareDelegation(approval.id(), owner, binding))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void denyingAnApprovedRequestBeforePreparationPreventsReceiptRecovery() {
    var repository = reopen();
    var owner = owner("project", "session");
    var binding = binding("attempt", "1");
    var approval = repository.requestDelegation(owner, binding, "summary");
    repository.decideShellDelegation("project", "session", approval.id(), true);
    repository.decideShellDelegation("project", "session", approval.id(), false);
    assertThatThrownBy(() -> repository.prepareDelegation(approval.id(), owner, binding))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void revocationOfAPreparedApprovalBlocksLaterTransportHandoff() {
    var repo = reopen();
    var owner = owner("project", "session");
    var binding =
        new dev.mikoto2000.rei.toolcontract.DelegationApprovalPort.Binding(
            "attempt", "a".repeat(64), NOW.plusSeconds(50));
    String id = repo.requestFixed(owner, binding, "fixed summary");
    repo.decideShellDelegation("project", "session", id, true);
    repo.prepareFixed(owner, binding, id);
    assertThat(repo.decideShellDelegation("project", "session", id, false).status())
        .isEqualTo("DENIED");
    assertThatThrownBy(() ->
            reopen()
                .withPreparedFence(
                    owner,
                    binding,
                    id,
                    () -> {
                      throw new AssertionError("must not hand off after revocation");
                    }))
        .isInstanceOf(IllegalStateException.class);
  }

  private ToolApprovalRepository.DelegationBinding binding(String attempt, String hex) {
    return new ToolApprovalRepository.DelegationBinding(
        attempt, hex.repeat(64), NOW.plus(Duration.ofMinutes(1)));
  }

  private AgentRunContext owner(String project, String session) {
    return new AgentRunContext("run", session, root, project);
  }

  private ToolApprovalRepository reopen() {
    return repository(NOW);
  }

  private ToolApprovalRepository repository(Instant when) {
    return new ToolApprovalRepository(
        new DriverManagerDataSource("jdbc:sqlite:" + root.resolve("approvals.db")),
        Clock.fixed(when, ZoneOffset.UTC));
  }
}
