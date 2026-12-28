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
  private final DelegationService.OperationGuard checkActive;

  AuthorizedRequest(
      P pinned,
      DelegationService.Plan plan,
      ReadingRun manualOwner,
      ReadingRun parent,
      ModelCallReservation reservation,
      DelegationService.OperationGuard checkActive) {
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

  public boolean reserve(java.util.function.BooleanSupplier reserve) {
    return checkActive.reserve(reserve);
  }

  public boolean allowModelRetries() {
    return checkActive.allowModelRetries();
  }

  public String childId() {
    return checkActive.childId();
  }

  public void subscribe(Runnable start) {
    checkActive.subscribe(start);
  }

  public void usage(String series, dev.mikoto2000.rei.modelmessage.ModelTokenUsage sample) {
    checkActive.usage(series, sample);
  }

  public void endUsage(boolean completed) {
    checkActive.endUsage(completed);
  }

  public void checkActive() {
    checkActive.check(java.util.List.of(), 0);
  }

  public void checkTool(String name) {
    checkActive.check(java.util.List.of(name), 0);
  }

  public void checkModel(java.util.List<String> replayedTools, int call) {
    checkActive.check(replayedTools, call);
  }
}
