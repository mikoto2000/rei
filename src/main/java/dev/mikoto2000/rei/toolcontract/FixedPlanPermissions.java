package dev.mikoto2000.rei.toolcontract;

import dev.mikoto2000.rei.tooldelivery.ReadingRun;

/** Host permissions checked before capture and again at each approved send. */
public interface FixedPlanPermissions {
  void authorizeSource(String tool, String input, ReadingRun owner);

  void recheckPlan(String tool, String input, ReadingRun owner);
}
