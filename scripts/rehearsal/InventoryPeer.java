package dev.mikoto2000.rei.subagent.inventory;

import java.nio.file.Files;
import java.nio.file.Path;
import dev.mikoto2000.rei.storage.StoragePeer;
import static org.assertj.core.api.Assertions.assertThat;

/** Inspect a new private export, never seal the actual point. */
public final class InventoryPeer {
  public static void main(String[] args) throws Exception {
    Path root = StoragePeer.installation(args[0]);
    Path copy = root.resolve("export");
    int version = Integer.parseInt(args[1]);
    InventoryTest.seal(copy, version);
    var before = InventoryTest.fingerprint(copy);
    var data = InventoryTest.report(copy, version);
    assertThat(data.path("migration").asText()).isEqualTo("HOLD");
    assertThat(data.path("generation").asInt()).isEqualTo(version);
    assertThat(data.at("/metrics/migrationHistory").asInt()).isEqualTo(version);
    assertThat(data.at("/metrics/migrationAnomalies").asInt(-1)).isZero();
    assertThat(InventoryTest.fingerprint(copy)).isEqualTo(before);
    System.out.println(data);
  }
}
