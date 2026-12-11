package dev.mikoto2000.rei.goal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.llm.LlmProperties;
import java.nio.file.Path;
import java.time.Clock;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

@Tag("integration")
class GoalDelegationReservationsTest {
  @TempDir Path root;

  @Test
  void durableReceiptChargesTheExistingGoalOnceAlongsideLegacyReservations() {
    var goals = goals(new LlmProperties());
    var goal = goals.create(owner(), "Review", "out.txt", "a".repeat(64), 2, 2);
    var claim = goals.claim("project", goal.id());
    var run = goals.beginAttempt(claim);
    assertThat(goals.reserveLlm(claim, run)).isTrue();
    var reservations = new GoalDelegationReservations(goals);
    var binding = binding("op-a", "1");
    var receipt = reservations.prepare(claim, run, binding);
    var reopenedGoals = goals(new LlmProperties());
    var reopened = new GoalDelegationReservations(reopenedGoals);
    assertThat(reopened.prepare(claim, run, binding)).isEqualTo(receipt);
    assertThat(reopenedGoals.reserveLlm(claim, run)).isFalse();
    assertThatThrownBy(() -> reopened.prepare(claim, run, binding("op-a", "2")))
        .isInstanceOf(IllegalStateException.class);
    reopened.commit(claim, run, receipt);
    reopened.commit(claim, run, receipt);
    assertThat(reopened.releaseBeforeCommit(claim, run, receipt)).isFalse();
    assertThat(reopenedGoals.get("project", goal.id()).llmCallsUsed()).isEqualTo(2);
    var unknown = reopened.observe(receipt, null);
    assertThat(unknown.reported()).isTrue();
    assertThat(unknown.tokens()).isNull();
    assertThat(reopened.observe(receipt, 9L).tokens()).isEqualTo(9);
    assertThat(reopened.observe(receipt, 9L).tokens()).isEqualTo(9);
    assertThatThrownBy(() -> reopened.observe(receipt, 10L))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void preparedButUntransferredReservationCanBeReleasedOnlyOnce() {
    var goals = goals(new LlmProperties());
    var goal = goals.create(owner(), "Review", "out.txt", "a".repeat(64), 2, 1);
    var claim = goals.claim("project", goal.id());
    var run = goals.beginAttempt(claim);
    var reservations = new GoalDelegationReservations(goals);
    var receipt = reservations.prepare(claim, run, binding("op-a", "1"));
    assertThat(reservations.releaseBeforeCommit(claim, run, receipt)).isTrue();
    assertThat(reservations.releaseBeforeCommit(claim, run, receipt)).isFalse();
    assertThatThrownBy(() -> reservations.commit(claim, run, receipt))
        .isInstanceOf(IllegalStateException.class);
    assertThat(goals.reserveLlm(claim, run)).isTrue();
    assertThat(goals.reserveLlm(claim, run)).isFalse();
  }

  @Test
  void strictTokenBudgetDoesNotSilentlyBecomeObserved() {
    var properties = new LlmProperties();
    properties.updateOutputLimit(limits -> limits.setMaxTotalTokensPerGoal(20));
    var goals = goals(properties);
    var goal = goals.create(owner(), "Review", "out.txt", "a".repeat(64), 2, 1);
    var claim = goals.claim("project", goal.id());
    var run = goals.beginAttempt(claim);
    assertThatThrownBy(
            () -> new GoalDelegationReservations(goals).prepare(claim, run, binding("op-a", "1")))
        .isInstanceOf(IllegalStateException.class);
    assertThat(goals.get("project", goal.id()).llmCallsUsed()).isZero();
  }

  private static GoalDelegationReservations.Binding binding(String key, String digit) {
    return new GoalDelegationReservations.Binding(key, "attempt", 1, digit.repeat(64));
  }

  private AgentRunContext owner() {
    return new AgentRunContext("run", "session", root, "project");
  }

  private GoalRepository goals(LlmProperties properties) {
    return new GoalRepository(
        new DriverManagerDataSource("jdbc:sqlite:" + root.resolve("goals.db")),
        Clock.systemUTC(),
        properties);
  }
}
