package dev.mikoto2000.rei.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mikoto2000.rei.core.NativeTypeScriptIndex.Lifetime;
import dev.mikoto2000.rei.core.NativeTypeScriptIndex.Phase;
import dev.mikoto2000.rei.core.NativeTypeScriptIndex.Resource;
import dev.mikoto2000.rei.core.TreeSitterTypeScriptIndex.Budget;
import dev.mikoto2000.rei.core.TreeSitterTypeScriptIndex.Warning;
import dev.mikoto2000.rei.core.chat.RunCancellation;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.DisabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@Timeout(10)
@DisabledIfSystemProperty(named = "os.arch", matches = "(?i)aarch64|arm64")
class TreeSitterNativeLifetimeTest {
  private static final String SHORT = "type Synthetic = number; import './synthetic';";
  private static final String LONG =
      "import './early';\nconst list = [" + "0,".repeat(12_000) + "import('./late')];";

  @ParameterizedTest
  @CsvSource({"PARSE,false", "PARSE,true", "QUERY,false", "QUERY,true"})
  void stopInsideJniReturnsClosesAndAllowsFreshParsing(Phase phase, boolean interrupt) {
    var control = new Trace();
    var controlResult =
        extract(new NativeTypeScriptIndex(control, ignored -> {}), LONG, liveBudget());
    assertEquals(List.of("./early", "./late"), controlResult.parsed().imports());
    assertEquals(List.of(), controlResult.warnings());
    control.assertClosed();

    var trace = new Trace();
    var requestTime = new AtomicLong();
    var clock = new AtomicLong();
    var nativeIndex =
        new NativeTypeScriptIndex(
            trace,
            reached -> {
              if (reached != phase || !requestTime.compareAndSet(0, System.nanoTime())) return;
              // The hook runs on the parsing thread inside the binding's progress callback.
              if (interrupt) Thread.currentThread().interrupt();
              else clock.set(1);
            });
    var budget = new Budget(clock::get, 1, 32_768, RunCancellation::propagate);
    try {
      if (interrupt) {
        assertThrows(CancellationException.class, () -> extract(nativeIndex, LONG, budget));
        assertTrue(Thread.currentThread().isInterrupted());
      } else {
        var stopped = extract(nativeIndex, LONG, budget);
        assertEquals(List.of(Warning.DEADLINE), stopped.warnings());
        assertEquals(
            phase == Phase.QUERY ? List.of("./early") : List.of(), stopped.parsed().imports());
      }
      assertTrue(requestTime.get() != 0, "JNI must reach the progress callback");
      long elapsed = System.nanoTime() - requestTime.get();
      assertTrue(
          elapsed < Duration.ofSeconds(5).toNanos(),
          "JNI return and close must be bounded in this fixture");
      trace.assertClosed();
      assertTrue(trace.acquired.contains(Resource.PARSER));
      assertEquals(phase == Phase.QUERY, trace.acquired.contains(Resource.CURSOR));
      System.out.printf(
          "TypeScript JNI %s %s returned and closed in %.3f ms: %s%n",
          phase, interrupt ? "interrupt" : "deadline", elapsed / 1_000_000.0, trace.closed);
    } finally {
      Thread.interrupted();
    }
    assertHealthy();
  }

  @Test
  void scanReusesTheLanguageParserAndQueryAndClosesFileHandlesBeforeTheNextFile() {
    var trace = new Trace();
    try (var index = new NativeTypeScriptIndex(trace, ignored -> {})) {
      var first = index.extract(SHORT.getBytes(StandardCharsets.UTF_8), "first", "", liveBudget());
      var second =
          index.extract(
              "import './second';".getBytes(StandardCharsets.UTF_8), "second", "", liveBudget());

      assertEquals(List.of("./synthetic"), first.parsed().imports());
      assertEquals(List.of("./second"), second.parsed().imports());
      assertEquals(
          List.of(
              Resource.LANGUAGE,
              Resource.PARSER,
              Resource.QUERY,
              Resource.TREE,
              Resource.CURSOR,
              Resource.TREE,
              Resource.CURSOR),
          trace.acquired);
      assertEquals(
          List.of(Resource.CURSOR, Resource.TREE, Resource.CURSOR, Resource.TREE), trace.closed);
    }
    assertEquals(
        List.of(
            Resource.CURSOR,
            Resource.TREE,
            Resource.CURSOR,
            Resource.TREE,
            Resource.QUERY,
            Resource.PARSER,
            Resource.LANGUAGE),
        trace.closed);
  }

  @Test
  void parserStartsTheNextFileFromScratchAfterAnAbortedParse() {
    var trace = new Trace();
    var interruptParse = new AtomicBoolean(true);
    try (var index =
        new NativeTypeScriptIndex(
            trace,
            phase -> {
              if (phase == Phase.PARSE && interruptParse.getAndSet(false)) {
                Thread.currentThread().interrupt();
              }
            })) {
      try {
        assertThrows(
            CancellationException.class,
            () -> index.extract(LONG.getBytes(StandardCharsets.UTF_8), "first", "", liveBudget()));
        assertTrue(Thread.currentThread().isInterrupted());
      } finally {
        Thread.interrupted();
      }
      var result =
          index.extract(SHORT.getBytes(StandardCharsets.UTF_8), "second", "", liveBudget());
      assertEquals(List.of("./synthetic"), result.parsed().imports());
      assertEquals(List.of(), result.warnings());
      assertEquals(
          List.of(
              Resource.LANGUAGE, Resource.PARSER, Resource.QUERY, Resource.TREE, Resource.CURSOR),
          trace.acquired);
    }
    trace.assertClosed();
  }

  @Test
  void wrappedCancellationKeepsItsCauseAndClosesTheScan() {
    var trace = new Trace();
    var wrapped = new IllegalStateException("synthetic query failure", new CancellationException());
    var index =
        new NativeTypeScriptIndex(
            (resource, lifetime) -> {
              trace.accept(resource, lifetime);
              if (resource == Resource.CURSOR && lifetime == Lifetime.ACQUIRED) throw wrapped;
            },
            ignored -> {});

    var cancellation =
        assertThrows(CancellationException.class, () -> extract(index, SHORT, liveBudget()));
    assertSame(wrapped, cancellation.getCause());
    trace.assertClosed();
    assertHealthy();
  }

  @Test
  void initializationAndQueryFailureCloseOnlyAcquiredResources() {
    var startup = new Trace();
    var broken =
        new NativeTypeScriptIndex(
            (resource, lifetime) -> {
              startup.accept(resource, lifetime);
              if (resource == Resource.PARSER && lifetime == Lifetime.ACQUIRED) {
                throw new UnsatisfiedLinkError("synthetic native initialization failure");
              }
            },
            ignored -> {});
    try (broken) {
      for (int file = 0; file < 2; file++) {
        var result =
            broken.extract(SHORT.getBytes(StandardCharsets.UTF_8), "example", "", liveBudget());
        assertEquals(List.of(Warning.INITIALIZATION), result.warnings());
      }
    }
    assertEquals(List.of(Resource.LANGUAGE, Resource.PARSER), startup.acquired);
    startup.assertClosed();

    var query = new Trace();
    var badQuery = new NativeTypeScriptIndex("(synthetic_unknown_node)", query, ignored -> {});
    assertEquals(List.of(Warning.QUERY_SETUP), extract(badQuery, SHORT, liveBudget()).warnings());
    assertEquals(List.of(Resource.LANGUAGE, Resource.PARSER), query.acquired);
    query.assertClosed();
    assertHealthy();
  }

  @Test
  void workLimitCommitsOnlyCompletedUnitsAndCloses() {
    var trace = new Trace();
    var result =
        extract(
            new NativeTypeScriptIndex(trace, ignored -> {}),
            "import './early';\n" + SHORT.repeat(50),
            new Budget(System::nanoTime, deadline(), 3, RunCancellation::propagate));
    assertEquals(List.of(Warning.WORK_LIMIT), result.warnings());
    assertEquals(List.of("./early"), result.parsed().imports());
    assertTrue(result.parsed().symbols().isEmpty());
    trace.assertClosed();
    assertHealthy();
  }

  @Test
  void outputLimitPreservesFirstUniqueEntries() {
    var source = new StringBuilder("import './same';\n");
    for (int i = 0; i < 135; i++) {
      source
          .append("type Type")
          .append(i)
          .append(" = number;\n")
          .append("import './same';\n")
          .append("import './file")
          .append(i)
          .append("';\n");
    }
    var trace = new Trace();
    var result =
        extract(new NativeTypeScriptIndex(trace, ignored -> {}), source.toString(), liveBudget());
    assertEquals(List.of(Warning.OUTPUT_LIMIT), result.warnings());
    assertEquals(64, result.parsed().symbols().size());
    assertEquals("example.Type63", result.parsed().symbols().getLast().name());
    assertEquals(128, result.parsed().imports().size());
    assertEquals("./file126", result.parsed().imports().getLast());
    trace.assertClosed();
    assertHealthy();
  }

  private static void assertHealthy() {
    var trace = new Trace();
    var result = extract(new NativeTypeScriptIndex(trace, ignored -> {}), SHORT, liveBudget());
    assertEquals(List.of(), result.warnings());
    assertEquals(List.of("./synthetic"), result.parsed().imports());
    assertEquals(
        List.of(Resource.LANGUAGE, Resource.PARSER, Resource.QUERY, Resource.TREE, Resource.CURSOR),
        trace.acquired);
    trace.assertClosed();
  }

  private static TreeSitterTypeScriptIndex.Result extract(
      NativeTypeScriptIndex index, String source, Budget budget) {
    try (index) {
      return index.extract(source.getBytes(StandardCharsets.UTF_8), "example", "", budget);
    }
  }

  private static long deadline() {
    return System.nanoTime() + Duration.ofSeconds(5).toNanos();
  }

  private static Budget liveBudget() {
    return new Budget(System::nanoTime, deadline(), 32_768, RunCancellation::propagate);
  }

  private static final class Trace implements BiConsumer<Resource, Lifetime> {
    private final List<Resource> acquired = new ArrayList<>();
    private final List<Resource> closed = new ArrayList<>();

    @Override
    public void accept(Resource resource, Lifetime lifetime) {
      (lifetime == Lifetime.ACQUIRED ? acquired : closed).add(resource);
    }

    void assertClosed() {
      assertFalse(acquired.isEmpty());
      assertEquals(acquired.reversed(), closed);
    }
  }
}
