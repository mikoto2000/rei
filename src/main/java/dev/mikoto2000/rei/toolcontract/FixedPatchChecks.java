package dev.mikoto2000.rei.toolcontract;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/** The verifier may request only the sealed data check, never a command. */
@FunctionalInterface
public interface FixedPatchChecks {
  record Result(String status, String currentVersion, List<String> changedFiles) {
    public Result {
      changedFiles = List.copyOf(changedFiles);
    }
  }

  @FunctionalInterface
  interface Recipe {
    int check() throws IOException;
  }

  Result verify(Path directory, Recipe recipe) throws IOException;
}
