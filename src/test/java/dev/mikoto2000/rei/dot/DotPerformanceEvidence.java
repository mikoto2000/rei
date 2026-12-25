package dev.mikoto2000.rei.dot;

import dev.mikoto2000.rei.storage.StorageDatabase;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Supplier;
import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;

/** Raw spans from synthetic fixtures. Nanotimes are comparable within one fork. */
final class DotPerformanceEvidence implements AutoCloseable {
  record Sample(
      String stage, long startNs, long endNs, String outcome, long count, String thread) {}

  @Name("rei.DotTrial")
  @Label("Synthetic Dot measurement")
  static final class TrialEvent extends Event {
    String trial;
    String stage;
  }

  private final Path output;
  private final BufferedWriter raw;
  private final BufferedWriter facts;

  DotPerformanceEvidence(Path output, Map<String, ?> run) throws IOException {
    this.output = output;
    Files.createDirectories(output);
    Files.writeString(
        output.resolve("manifest.json"), StorageDatabase.JSON.writeValueAsString(run));
    raw = Files.newBufferedWriter(output.resolve("spans.ndjson"));
    facts = Files.newBufferedWriter(output.resolve("facts.ndjson"));
  }

  Path output() {
    return output;
  }

  void fact(Map<String, ?> trial, String type, Object value) throws IOException {
    line(facts, Map.of("trial", trial, "type", type, "value", value));
  }

  void save(Trial trial) throws IOException {
    for (var sample : trial.samples) {
      line(raw, Map.of("trial", trial.metadata, "span", sample));
    }
    raw.flush();
    facts.flush();
  }

  private static void line(BufferedWriter output, Object value) throws IOException {
    output.write(StorageDatabase.JSON.writeValueAsString(value));
    output.newLine();
  }

  static final class Trial {
    private final Map<String, ?> metadata;
    private final ConcurrentLinkedQueue<Sample> samples = new ConcurrentLinkedQueue<>();

    Trial(Map<String, ?> metadata) {
      this.metadata = metadata;
    }

    void add(String stage, long start, long end, String outcome, long count) {
      samples.add(new Sample(stage, start, end, outcome, count, Thread.currentThread().getName()));
    }

    TrialEvent event(String stage) {
      var event = new TrialEvent();
      event.trial = metadata.get("id").toString();
      event.stage = stage;
      event.begin();
      return event;
    }

    void run(String stage, Runnable operation) {
      measure(
          stage,
          () -> {
            operation.run();
            return null;
          });
    }

    <T> T measure(String stage, Supplier<T> operation) {
      var event = event(stage);
      long start = System.nanoTime();
      String outcome = "OK";
      try {
        return operation.get();
      } catch (RuntimeException | Error failure) {
        outcome = outcome(failure);
        throw failure;
      } finally {
        add(stage, start, System.nanoTime(), outcome, 1);
        event.commit();
      }
    }

    private static String outcome(Throwable failure) {
      for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
        if (cause instanceof DotException dot) return dot.code;
        if (cause instanceof SQLException sql) return "SQLITE_" + sql.getErrorCode();
      }
      return failure.getClass().getSimpleName();
    }
  }

  @Override
  public void close() throws IOException {
    try (raw;
        facts) {
      raw.flush();
      facts.flush();
    }
  }
}
