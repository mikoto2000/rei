package dev.mikoto2000.rei.modeloptions;

import java.time.Instant;
import java.util.List;

/** Side-effect-free status and explicitly requested Copilot metadata for delegation management. */
public interface CopilotDelegationCatalog {
  record Models(String state, String source, Instant fetchedAt, boolean stale, List<String> ids) {
    public Models {
      ids = List.copyOf(ids);
    }
  }

  String authentication(String environment, String account);

  Models models(String environment, String account, boolean refresh, boolean offline);
}
