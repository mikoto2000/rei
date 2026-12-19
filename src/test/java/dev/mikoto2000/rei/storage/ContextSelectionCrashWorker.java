package dev.mikoto2000.rei.storage;

import java.nio.file.Path;
import java.util.Map;

/** Child JVM exits without shutdown handlers at an actual selection SQL transition boundary. */
public final class ContextSelectionCrashWorker {
  public static void main(String[] arguments) throws Exception {
    Path root = Path.of(arguments[0]);
    String phase = arguments[1];
    if (phase.equals("startup")) {
      try (var gate =
          new StorageMigrationCoordinator(
              root,
              (stage, backup) -> {
                if (stage == StorageMigrationCoordinator.Stage.ROWS_IMPORTED)
                  Runtime.getRuntime().halt(23);
              })) {
        gate.prepare();
      }
      throw new AssertionError("startup did not reach reconciliation");
    }
    try (var gate = new StorageMigrationCoordinator(root)) {
      gate.prepare();
      var db = new StorageDatabase(root);
      String record =
          "{\"scope\":\"chat\",\"revision\":2,\"throughSequence\":6,\"marker\":\"NEW\"}";
      if (phase.equals("during")) {
        db.transaction(connection -> {
          ContextSelectionStorage.writeRecord(
              connection, "chat", 1, 2, 6, record, "fixture", "COMPLETE", Map.of());
          Runtime.getRuntime().halt(23);
          return null;
        });
      } else {
        db.commitContextSelection(
            "chat",
            1,
            2,
            6,
            record,
            "fixture",
            "COMPLETE",
            Map.of(),
            () -> {
              if (phase.equals("before")) Runtime.getRuntime().halt(23);
            });
        Runtime.getRuntime().halt(23);
      }
    }
  }
}
