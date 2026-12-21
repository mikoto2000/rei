package dev.mikoto2000.rei.core;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/** TypeScript indexing policy for one bounded repository scan. */
final class TreeSitterTypeScriptIndex implements AutoCloseable {
  private static final int MAX_WORK = 32_768;

  enum Warning {
    INITIALIZATION("native initialization failed"),
    ABI("incompatible grammar ABI"),
    PARSE_FAILURE("native parsing failed"),
    QUERY_SETUP("native query initialization failed"),
    QUERY_FAILURE("native query failed"),
    INVALID_UTF8("invalid UTF-8"),
    SYNTAX_ERROR("syntax errors; damaged top-level constructs skipped"),
    OUTPUT_LIMIT("declaration or import output limit reached"),
    WORK_LIMIT("query work limit reached"),
    DEADLINE("index deadline reached");

    private final String reason;

    Warning(String reason) {
      this.reason = reason;
    }

    String message() {
      return "TypeScript tree-sitter-ng: " + reason;
    }

    boolean preventsFurtherAttempts() {
      return this == INITIALIZATION || this == ABI || this == QUERY_SETUP;
    }
  }

  record Result(HeuristicSourceIndex.Parsed parsed, List<Warning> warnings) {}

  private final long deadline;
  private final Consumer<Throwable> cancellation;
  private NativeTypeScriptIndex nativeIndex;

  TreeSitterTypeScriptIndex(long deadline, Consumer<Throwable> cancellation) {
    this.deadline = deadline;
    this.cancellation = cancellation;
  }

  Result parse(String path, byte[] utf8, HeuristicSourceIndex.Boundary boundary) {
    String namespace = HeuristicSourceIndex.namespace(path, boundary);
    String pkg = namespace.contains(".") ? namespace.substring(0, namespace.lastIndexOf('.')) : "";
    if (nativeIndex == null) nativeIndex = new NativeTypeScriptIndex();
    return nativeIndex.extract(
        utf8, namespace, pkg, new Budget(System::nanoTime, deadline, MAX_WORK, cancellation));
  }

  @Override
  public void close() {
    if (nativeIndex != null) nativeIndex.close();
  }

  static Result empty(String status, Warning warning) {
    return new Result(
        new HeuristicSourceIndex.Parsed("", status, List.of(), List.of()), List.of(warning));
  }

  static final class Budget {
    private final LongSupplier clock;
    private final long deadline;
    private final Consumer<Throwable> cancellation;
    private int work;

    Budget(LongSupplier clock, long deadline, int work, Consumer<Throwable> cancellation) {
      this.clock = clock;
      this.deadline = deadline;
      this.work = work;
      this.cancellation = cancellation;
    }

    void propagateCancellation(Throwable failure) {
      cancellation.accept(failure);
    }

    boolean expired() {
      return clock.getAsLong() - deadline >= 0;
    }

    boolean stopRequested() {
      return Thread.currentThread().isInterrupted() || expired();
    }

    void check() {
      if (Thread.currentThread().isInterrupted()) propagateCancellation(null);
      if (expired()) throw new DeadlineReached();
    }

    void visit() {
      check();
      if (work == 0) throw new WorkLimitReached();
      work--;
    }
  }

  static final class DeadlineReached extends RuntimeException {}

  static final class WorkLimitReached extends RuntimeException {}
}
