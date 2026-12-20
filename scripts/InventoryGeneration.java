package dev.mikoto2000.rei.subagent.inventory;

import java.nio.file.Files;
import java.nio.file.Path;
import static org.assertj.core.api.Assertions.assertThat;

/** Only the script's new, empty export directory receives a private marker. */
public final class InventoryGeneration {
  public static void main(String[] args) throws Exception {
    Path copy = Path.of(args[0]);
    int version = Integer.parseInt(args[1]);
    if (!copy.getParent().getFileName().toString().startsWith("rei-grant-probe-")
        || !copy.getFileName().toString().equals("offline")
        || Files.exists(copy.resolve("inventory.scope"))) throw new IllegalArgumentException();
    InventoryTest.seal(copy, version);
    var before = InventoryTest.fingerprint(copy);
    var data = InventoryTest.report(copy, version);
    assertThat(data.path("generation").asInt()).isEqualTo(version);
    assertThat(data.path("migration").asText()).isEqualTo("HOLD");
    assertThat(data.path("storageOrigin").asText()).isEqualTo("FRESH_AT_31");
    assertThat(data.at("/metrics/migrationHistory").asInt(-1)).isEqualTo(version);
    assertThat(data.at("/metrics/unknownUsage").asInt(-1)).isZero();
    assertThat(data.at("/metrics/observedSubtotal").isMissingNode()).isTrue();
    if (version < 40) {
      assertThat(data.path("missing").toString()).contains("hostCalls");
      assertThat(data.at("/metrics/hostCalls").isMissingNode()).isTrue();
    } else {
      assertThat(data.at("/metrics/hostCalls").asInt(-1)).isZero();
    }
    assertThat(data.at("/metrics/contextSelections").isMissingNode()).isTrue();
    if (version == 36) {
      assertThat(data.path("holds").toString()).contains("ALL_PLAN");
      assertThat(data.path("missing").toString()).contains("legacyAllPlan", "lineageGaps");
    } else {
      assertThat(data.at("/metrics/legacyAllPlan").asInt(-1)).isZero();
      assertThat(data.at("/metrics/lineageGaps").asInt(-1)).isZero();
    }
    assertThat(data.at("/metrics/dotRequests").asInt(-1)).isZero();
    assertThat(data.at("/metrics/dotMembers").isMissingNode()).isEqualTo(version < 39);
    assertThat(InventoryTest.fingerprint(copy)).isEqualTo(before);
    System.out.println("S" + version + " official schema, versioned evidence and unchanged media OK");
  }
}
