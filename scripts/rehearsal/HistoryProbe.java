package dev.mikoto2000.rei.implementation;

import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.externalagent.ImplementationRequestRepository;
import dev.mikoto2000.rei.storage.*;
import java.nio.file.Path;
import java.time.Clock;
import java.util.*;
import javax.sql.DataSource;
import static org.assertj.core.api.Assertions.*;

/** Genuine protected payloads and independent event witnesses, synthetic business decisions. */
public final class HistoryProbe {
  public static void exercise(Path root, StorageDatabase db, ParentBoot boot, DataSource c,
      Clock clock, boolean seed) {
    var history = new ImplementationHistory(new ImplementationRequestRepository(c, clock), db, boot, clock);
    var owner = new AgentRunContext("run", "session", root, "project");
    var other = new AgentRunContext("run", "different", root, "project");
    boot.reviewFence(() -> {
      for (String state : List.of("ACCEPTED", "COMMIT_CLAIMED", "MERGE_CLAIMED")) {
        String id = Evidence.hash("lab", state);
        var h = history.load(owner, id);
        if (seed) {
          assertThat(h.seq()).isZero();
          for (String action : List.of("REQUESTED", "REJECTED", "REQUESTED", "EVALUATED",
              "ACCEPTED", "COMMIT_CLAIMED", "COMMITTED", "MERGE_CLAIMED")) {
            h = history.append(owner, h, action, Map.of("stage", action));
            if (action.equals(state)) break;
          }
        } else {
          assertThat(h.rev()).isEqualTo(2);
          assertThat(h.through(1).last().state()).isEqualTo("REJECTED");
          assertThat(h.last().as(Map.class).get("stage")).isEqualTo(state);
          h.expect(state);
          // Same guards as accept and publication. Never append or resolve a partial claim.
          assertThatThrownBy(() -> history.load(owner, id).expect("EVALUATED"))
              .isInstanceOfSatisfying(Evidence.Failure.class, e -> assertThat(e.code).isEqualTo(6));
          assertThatThrownBy(() -> history.live(id, 2))
              .isInstanceOfSatisfying(Evidence.Failure.class, e -> assertThat(e.code).isEqualTo(6));
          assertThatThrownBy(() -> history.load(other, id))
              .isInstanceOfSatisfying(Evidence.Failure.class, e -> assertThat(e.code).isEqualTo(3));
          if (state.endsWith("_CLAIMED")) {
            String published = state.startsWith("COMMIT") ? "COMMITTED" : "MERGED";
            assertThatThrownBy(() -> history.load(owner, id).expect(published))
                .isInstanceOfSatisfying(Evidence.Failure.class, e -> assertThat(e.code).isEqualTo(6));
          }
        }
      }
      return true;
    });
  }
}
