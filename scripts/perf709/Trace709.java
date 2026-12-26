package dev.mikoto2000.rei.perf709;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.locks.LockSupport;

/** In-memory, opt-in probe used by the compiled overlays. One recorder per calling thread. */
public final class Trace709 {
  private static final ThreadLocal<Recorder> RECORDING = new ThreadLocal<>();
  private static final long DELAY_NS = Long.getLong("rei.perf709.delayMillis", 0) * 1_000_000L;
  private static final String DELAY_STAGE = System.getProperty("rei.perf709.delayStage", "");
  private static final Span INACTIVE = new Span(null, null, "", 0);

  private Trace709() {}

  public record Event(int id, int parent, String phase, long startNs, long elapsedNs,
      long selfNs, long bytes, int revision, long thread) {}

  public static final class Recorder implements AutoCloseable {
    private final List<Event> events = new ArrayList<>();
    private final long origin = System.nanoTime();
    private final long thread = Thread.currentThread().threadId();
    private Span current;
    private int sequence;

    private Recorder() {}

    public List<Event> events() {
      return List.copyOf(events);
    }

    @Override
    public void close() {
      RECORDING.remove();
      if (current != null) throw new IllegalStateException("Unclosed trace span");
    }
  }

  public static Recorder record() {
    if (RECORDING.get() != null) throw new IllegalStateException("Nested recorder");
    var recorder = new Recorder();
    RECORDING.set(recorder);
    return recorder;
  }

  public static Span enter(String phase) {
    var recorder = RECORDING.get();
    if (recorder == null) return INACTIVE;
    var span = new Span(recorder, recorder.current, phase, ++recorder.sequence);
    recorder.current = span;
    if (DELAY_NS != 0 && phase.equals(DELAY_STAGE)) {
      long end = System.nanoTime() + DELAY_NS;
      long remaining;
      while ((remaining = end - System.nanoTime()) > 0 && !Thread.currentThread().isInterrupted())
        LockSupport.parkNanos(remaining);
    }
    return span;
  }

  public static final class Span implements AutoCloseable {
    private final Recorder recorder;
    private final Span parent;
    private final String phase;
    private final int id;
    private final long start = System.nanoTime();
    private long children;
    private long bytes;
    private int revision;

    private Span(Recorder recorder, Span parent, String phase, int id) {
      this.recorder = recorder;
      this.parent = parent;
      this.phase = phase;
      this.id = id;
    }

    public void bytes(long count) {
      if (recorder != null) bytes += count;
    }

    public void revision(int value) {
      if (recorder != null) revision = value;
    }

    @Override
    public void close() {
      if (recorder == null) return;
      long duration = System.nanoTime() - start;
      if (recorder.current != this) throw new IllegalStateException("Out-of-order trace span");
      recorder.current = parent;
      if (parent != null) parent.children += duration;
      recorder.events.add(new Event(id, parent == null ? 0 : parent.id, phase,
          start - recorder.origin, duration, duration - children, bytes, revision, recorder.thread));
    }
  }
}
