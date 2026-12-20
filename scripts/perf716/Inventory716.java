package dev.mikoto2000.rei.subagent.inventory;

import dev.mikoto2000.rei.storage.StoragePeer;
import java.nio.file.Files;

/** Export only. Keep refused inventories distinct from successful read-only reports. */
public final class Inventory716 {
  public static void main(String[] args) throws Exception {
    var copy = StoragePeer.installation(args[0]).resolve("export");
    InventoryTest.seal(copy, 43);
    var before = InventoryTest.fingerprint(copy);
    for (int i = 0; i < 3; i++) {
      long t = System.nanoTime();
      var result = InventoryCommand.inspect("--delegation-inventory", copy.toString(), "43", "--json");
      long elapsed = System.nanoTime() - t;
      if (result.exitCode() == 0) {
        if (!(result.envelope().data() instanceof Inventory inv)
            || inv.generation() != 43 || !"HOLD".equals(inv.migration())) throw new AssertionError();
      } else if (Files.size(copy.resolve("storage.db")) <= 64L*1024*1024
          || !"OWNERSHIP_UNAVAILABLE".equals(result.envelope().code().toString())) {
        throw new AssertionError(result.envelope().code());
      }
      System.out.println("REPORT " + elapsed + "," + result.exitCode() + "," + result.envelope().code());
    }
    if (!before.equals(InventoryTest.fingerprint(copy))) throw new AssertionError("write");
    System.out.println("DONE");
  }
}
