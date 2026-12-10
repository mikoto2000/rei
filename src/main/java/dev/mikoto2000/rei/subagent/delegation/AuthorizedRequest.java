package dev.mikoto2000.rei.subagent.delegation;

import dev.mikoto2000.rei.modeloptions.ModelCallReservation;
import dev.mikoto2000.rei.subagent.SubAgentDefinition;
import dev.mikoto2000.rei.tooldelivery.ReadingRun;

/** Constructed only by the host dispatcher after validation, never from model input. */
public final class AuthorizedRequest<P extends AgentBackend.BackendConfig> {
  private final P pinned;
  private final SubAgentDefinition definition;
  private final String task;
  private final ReadingRun manualOwner;
  private final ReadingRun parent;
  private final ModelCallReservation reservation;
  private final boolean textResult;
  private final Runnable checkActive;

  AuthorizedRequest(
      P pinned,
      DelegationService.Plan plan,
      ReadingRun manualOwner,
      ReadingRun parent,
      ModelCallReservation reservation,
      Runnable checkActive) {
    this.pinned = pinned;
    this.definition = plan.definition();
    this.task = plan.task();
    this.manualOwner = manualOwner;
    this.parent = parent;
    this.reservation = reservation;
    this.textResult = plan.textResult();
    this.checkActive = checkActive;
  }

  public P pinned() {
    return pinned;
  }

  public SubAgentDefinition definition() {
    return definition;
  }

  public String task() {
    return task;
  }

  public ReadingRun manualOwner() {
    return manualOwner;
  }

  public ReadingRun parent() {
    return parent;
  }

  public ModelCallReservation reservation() {
    return reservation;
  }

  public boolean textResult() {
    return textResult;
  }

  public void checkActive() {
    checkActive.run();
  }
}
