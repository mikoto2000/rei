package dev.mikoto2000.rei.modeloptions;

import java.time.Instant;
import java.util.List;

/** Read-only metadata for an explicitly named ChatGPT Plan registration. */
public interface PlanDelegationCatalog {
  record View(String state, String source, Instant fetchedAt, boolean stale, List<String> models) {
    public View {
      models = List.copyOf(models);
    }
  }

  String registration(String account);

  View discover(String account, boolean refresh, boolean offline);
}
