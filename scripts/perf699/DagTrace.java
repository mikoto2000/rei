package dev.mikoto2000.rei.perf699;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;

/** In-memory instrumentation for one synthetic graph at a time. */
public final class DagTrace implements AutoCloseable {
  private static final int MAX_EVENTS_PER_THREAD = 100_000;
  private static volatile DagTrace active;
  private static final ThreadLocal<Buffer> local = new ThreadLocal<>();
  public record Event(String phase, String node, int wave, long thread, long startNs, long endNs,
                      long value, String outcome) {}

  private static final class Buffer {
    final DagTrace owner;
    final List<Event> events = new ArrayList<>();
    String node;
    int wave;
    int dropped;

    Buffer(DagTrace owner) { this.owner = owner; }
  }

  public interface Span extends AutoCloseable {
    @Override void close();
  }

  private static final Span DISABLED = () -> {};
  private final long origin = System.nanoTime();
  private final boolean inner;
  private final boolean detailed;
  private final ConcurrentLinkedQueue<Buffer> buffers = new ConcurrentLinkedQueue<>();

  private DagTrace(String mode) {
    inner = !mode.equals("outer");
    detailed = mode.equals("detailed");
  }

  public static DagTrace begin(String mode) {
    if (active != null) throw new IllegalStateException("Another graph is recording");
    var trace = new DagTrace(mode);
    active = trace;
    return trace;
  }

  private Buffer buffer() {
    var buffer = local.get();
    if (buffer == null || buffer.owner != this) {
      buffer = new Buffer(this);
      local.set(buffer);
      buffers.add(buffer);
    }
    return buffer;
  }

  public static boolean inner() {
    var trace = active;
    return trace != null && trace.inner;
  }

  public static boolean detailed() {
    var trace = active;
    return trace != null && trace.detailed;
  }

  public static long start() { return System.nanoTime(); }

  public static void record(String phase, long start, long end) {
    var trace = active;
    if (trace != null && trace.inner)
      trace.add(phase, null, start, end, 0, "returned");
  }

  public static void mark(String phase, String node, long start, long end, long value, String outcome) {
    var trace = active;
    if (trace != null) trace.add(phase, node, start, end, value, outcome);
  }

  private void add(String phase, String node, long start, long end, long value, String outcome) {
    var buffer = buffer();
    if (buffer.events.size() == MAX_EVENTS_PER_THREAD) {
      buffer.dropped++;
      return;
    }
    buffer.events.add(new Event(phase, node == null ? buffer.node : node, buffer.wave,
        Thread.currentThread().threadId(), start - origin, end - origin, value, outcome));
  }

  public static Span span(String phase) { return span(phase, null); }

  public static Span span(String phase, String node) {
    var trace = active;
    if (trace == null || !trace.inner) return DISABLED;
    long start = start();
    return () -> trace.add(phase, node, start, start(), 0, "exit");
  }

  public static void ready(int wave, List<String> nodes) {
    var trace = active;
    if (trace == null || !trace.inner) return;
    trace.buffer().wave = wave + 1;
    long now = start();
    for (String node : nodes) trace.add("node.ready", node, now, now, 0, "selected");
  }

  public record Queued(long at, int wave) {}

  public static Queued queued() {
    var trace = active;
    return trace == null || !trace.inner ? null : new Queued(start(), trace.buffer().wave);
  }

  public static Span worker(String node, Queued queued) {
    var trace = active;
    if (trace == null || queued == null) return DISABLED;
    var buffer = trace.buffer();
    buffer.wave = queued.wave();
    buffer.node = node;
    long start = start();
    trace.add("worker.queue", node, queued.at(), start, 0, "started");
    return () -> {
      trace.add("worker.run", node, start, start(), 0, "exit");
      buffer.wave = 0;
      buffer.node = null;
    };
  }

  public static String readWitness(Path path, String phase) throws IOException {
    if (!detailed()) return Files.readString(path);
    long begin = start();
    try {
      var value = Files.readString(path);
      long end = start();
      mark(phase, null, begin, end, value.getBytes(StandardCharsets.UTF_8).length, "read");
      return value;
    } catch (IOException e) {
      mark(phase, null, begin, start(), 0, "failed");
      throw e;
    }
  }

  public int dropped() {
    requireClosed();
    return buffers.stream().mapToInt(b -> b.dropped).sum();
  }

  public List<Event> events() {
    requireClosed();
    return buffers.stream().flatMap(b -> b.events.stream())
        .sorted(Comparator.comparingLong(Event::startNs).thenComparingLong(Event::endNs)).toList();
  }

  private void requireClosed() {
    if (active == this) throw new IllegalStateException("Graph is still recording");
  }

  @Override public void close() {
    if (active != this) throw new IllegalStateException("Graph recording ownership changed");
    active = null;
    local.remove();
  }
}
