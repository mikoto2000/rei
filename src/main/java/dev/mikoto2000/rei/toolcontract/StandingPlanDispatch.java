package dev.mikoto2000.rei.toolcontract;

import dev.mikoto2000.rei.modeloptions.ModelCallReservation;
import dev.mikoto2000.rei.tooldelivery.ReadingRun;
import java.util.List;

/** Bound by the host tool adapter. The parent receives no approval or budget administration API. */
public interface StandingPlanDispatch {
  boolean owns(String agent);

  record Input(
      String agent,
      String task,
      String account,
      String model,
      List<String> sources,
      String expected) {
    public Input {
      sources = List.copyOf(sources);
    }
  }

  Object dispatch(
      ReadingRun parent, ModelCallReservation reservation, Runnable checkActive, Input input);
}
