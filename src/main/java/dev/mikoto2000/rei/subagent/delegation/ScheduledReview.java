package dev.mikoto2000.rei.subagent.delegation;

import dev.mikoto2000.rei.subagent.StandaloneSubAgentBudget;
import dev.mikoto2000.rei.toolcontract.ParentCommands;
import dev.mikoto2000.rei.tooldelivery.ReadingRun;
import java.util.Map;

/** Host registration only. A firing consumes at most one parent slot. */
public final class ScheduledReview {
  private ScheduledReview() {}

  /** One root and one physical reservation. S retains the intent even if the callback fails. */
  public static dev.mikoto2000.rei.modeloptions.ModelCallReservation budget() {
    return StandaloneSubAgentBudget.forFixedPlan(1, 1, 0);
  }

  public static ParentCommands.Member dot(
      ReadingRun owner,
      DelegationAdministration admin,
      ParentCommands.Installation boot,
      String agent,
      String task) {
    dev.mikoto2000.rei.subagent.SubAgentRunner.requireShellDelegationOwner(owner);
    var review = local(owner, admin, boot, agent, task);
    var plan = admin.plan(agent, task, null, null);
    String role = admin.dotRole(agent);
    review.current().run();
    return ParentCommands.Member.fixed(
        boot, review, agent, role, plan.profile(), "rei", task, "", review.current());
  }

  public static ParentCommands.Review local(
      ReadingRun owner,
      DelegationAdministration admin,
      ParentCommands.Installation boot,
      String agent,
      String task) {
    admin.registerParentAuthority(boot);
    var revision = admin.safetyRevision(true);
    var plan = admin.plan(agent, task, null, null);
    if (!"rei".equals(plan.backend()) || !plan.tools().isEmpty())
      throw new IllegalArgumentException("Expected a tool-free Local profile");
    String args;
    try {
      args =
          new com.fasterxml.jackson.databind.ObjectMapper()
              .writeValueAsString(Map.of("agent", agent, "task", task, "backendId", "rei-local"));
    } catch (java.io.IOException e) {
      throw new IllegalArgumentException(e);
    }
    return new ParentCommands.Review(
        owner,
        new ParentCommands.Call("review", "delegateTask", args),
        revision,
        () -> {
          if (!boot.installed() || !revision.equals(admin.safetyRevision(false)))
            throw new IllegalStateException("Local profile changed");
        },
        (run, child, current) -> {
          var parent = budget();
          var result = admin.parentLocal(agent, task, run, parent, current, child);
          if (!"COMPLETED".equals(result.state())
              || !"SUCCESS".equals(result.resultStatus())
              || parent.remaining() != 0)
            throw new IllegalStateException("Local review not accepted");
          return result.output();
        });
  }
}
