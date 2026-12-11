package dev.mikoto2000.rei.toolcontract;

import dev.mikoto2000.rei.tooldelivery.ReadingRun;
import java.util.List;

/** The manual Shell creates a fixed proposal and later submits only its opaque id. */
public interface FixedPlanShell {
  record Review(String plan, String approval, String model, String billingRoute, String payloadDigest,
      List<String> sources) {
    public Review { sources = List.copyOf(sources); }
  }

  Review prepare(ReadingRun owner, String agent, String task, String profile, List<String> sources);
  Review runAgain(ReadingRun owner, String prior);
  Object execute(ReadingRun owner, String plan);
}
