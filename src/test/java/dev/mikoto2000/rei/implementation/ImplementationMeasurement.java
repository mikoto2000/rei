package dev.mikoto2000.rei.implementation;

import static dev.mikoto2000.rei.implementation.Evidence.json;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/** An explicitly selected timing run of the existing synthetic CLI fixture. */
@EnabledIfSystemProperty(named = "rei.measurement713", matches = "true")
class ImplementationMeasurement {
  @Test
  @Timeout(value = 2, unit = TimeUnit.MINUTES)
  void oneSyntheticDelivery() throws Exception {
    var target = Path.of("target").toAbsolutePath().normalize();
    if (!target.equals(target.toRealPath()) || !Files.isDirectory(target)) {
      throw new IllegalStateException("The reproduction needs a private local checkout and target");
    }
    var run = Files.createDirectory(target.resolve("issue-713-reproduction"));
    var fixture = new ImplementationWorkflowTest();
    fixture.temp = Files.createDirectory(run.resolve("fixture"));
    var timings = new ArrayList<ImplementationWorkflowTest.Timing>();
    fixture.timings = timings::add;
    try {
      fixture.setup();
      fixture.independentReceiptAndSeparateGitDecisions();
    } finally {
      fixture.close();
    }
    Files.writeString(
        run.resolve("samples.json"), json(timings) + "\n", StandardOpenOption.CREATE_NEW);
  }
}
