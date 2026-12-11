package dev.mikoto2000.rei.toolcontract;

/** Durable ownership of the provider account's delegation lane, independent of chat. */
public interface PlanDispatchOwnership {
  void requireLegacy(String billingScope);

  void requireManaged(String billingScope);
}
