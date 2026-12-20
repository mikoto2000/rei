package dev.mikoto2000.rei.dot;

import java.nio.file.Path;
import java.time.*;
import java.util.Map;
import static org.assertj.core.api.Assertions.*;

public final class DotCheck {
  public static void redeliver(Path site) {
    // Just after submission and admission, before the lease or the old POLL request expires.
    var requests = new DotRequestRepository(site, Clock.fixed(Instant.ofEpochMilli(63000), ZoneOffset.UTC));
    assertThat(requests.owner("project", "old").run()).isEqualTo("old-run");
    assertThatThrownBy(() -> requests.owner("project", "req"))
        .isInstanceOf(DotException.class).hasMessage("NOT_FOUND");
    DotRequestRepository.hosted("req", () -> {
      var o = requests.owner("project", "req");
      assertThat(o.status()).isEqualTo("SUBMITTED");
      assertThat(o.session()).isEqualTo("session");
      assertThat(o.run()).isEqualTo("parent");
      assertThat(o.root()).isEqualTo("root");
      assertThat(requests.intent("project", "req")).containsEntry("status", "ADMITTED")
          .containsEntry("revision", 1L);
      assertThatThrownBy(() -> requests.replayReceipt("project", "req", "other", "hash"))
          .isInstanceOf(DotException.class).hasMessage("SUBMISSION_CONFLICT");
      // Historical literal is not a current receipt document.
      assertThatThrownBy(() -> requests.replayReceipt("project", "req", "submission", "hash"))
          .hasMessage("Cannot read SQLite storage").cause()
          .isInstanceOf(IllegalStateException.class).hasMessage("Invalid saved Dot document");
      assertThatThrownBy(() -> requests.submit("project", "req", "claim-1", "submission", Map.of(), "hash"))
          .isInstanceOf(DotException.class).hasMessage("CLAIM_MISMATCH");
      assertThatThrownBy(() -> requests.startResume("project", "req", "timer-managed-one", "parent"))
          .isInstanceOf(DotException.class).hasMessage("VERIFIED_RESULT_REQUIRED");
      return true;
    });
  }
}
