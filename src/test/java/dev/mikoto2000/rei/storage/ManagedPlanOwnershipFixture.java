package dev.mikoto2000.rei.storage;

/**
 * Provisions only a fixture-owned account without exposing rollout through product entry points.
 */
public final class ManagedPlanOwnershipFixture {
  private ManagedPlanOwnershipFixture() {}

  public static void provision(SqlitePlanDispatchOwnership ownership, String billingScope) {
    ownership.provisionManaged(billingScope);
  }
}
