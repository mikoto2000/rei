package dev.mikoto2000.rei.subagent.delegation;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/** Explicit entry points for the synthetic Scheduler fixtures. */
class SchedulerMeasurement {
  @Test
  @EnabledIfSystemProperty(named = "rei.perf701.route", matches = "(local|ordinary-local)")
  void localScheduler() throws Exception {
    new DelegationShellIntegrationTest().measureLocalScheduler();
  }

  @Test
  @EnabledIfSystemProperty(named = "rei.perf701.route", matches = "(http|ordinary-http)")
  void planScheduler() throws Exception {
    new PlanShellExecutionTest().measurePlanScheduler();
  }

  @Test
  @EnabledIfSystemProperty(named = "rei.perf701.contract", matches = "(cSnapshot|sSnapshot)")
  void schedulerSnapshot() throws Exception {
    new DelegationShellIntegrationTest().measureSchedulerSnapshot();
  }
}
