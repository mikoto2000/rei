package dev.mikoto2000.rei.subagent.delegation;

import dev.mikoto2000.rei.fixedreview.FixedReview709;
import java.nio.file.Files;
import java.nio.file.Path;

/** Entry point for the isolated benchmark JVM. */
public final class Run709 {
  private Run709() {}

  public static void main(String[] args) throws Exception {
    var root = Path.of(args[0]).toRealPath();
    var home = Path.of(System.getProperty("user.home")).toRealPath();
    if (!root.getParent().equals(home) || !Files.isRegularFile(home.resolve("synthetic-709")))
      throw new IllegalArgumentException("Expected a fresh fixture below the private lab");
    try (var entries = Files.list(root)) {
      if (entries.findAny().isPresent()) throw new IllegalArgumentException("Fixture root is not empty");
    }
    var scenario = args[1];
    var test = new PlanShellExecutionTest();
    if (scenario.equals("identity")) {
      FixedReview709.identityControls();
    } else if (scenario.startsWith("control:")) {
      String mode = scenario.substring("control:".length());
      if (!FixedReview709.CONTROLS.contains(mode)) throw new IllegalArgumentException("Unknown control");
      test.root = root;
      test.fixedReview(mode);
      FixedReview709.emit("control", java.util.Map.of("mode", mode, "outcome", "PASS"));
    } else {
      test.run709(root, new FixedReview709(scenario, Integer.parseInt(args[2]),
          Integer.parseInt(args[3]), Integer.parseInt(args[4]), Integer.parseInt(args[5]), args[6]));
    }
    FixedReview709.emit("done", java.util.Map.of("scenario", scenario));
  }
}
