package dev.mikoto2000.rei.externalagent;

import static dev.mikoto2000.rei.externalagent.ExternalAgentResult.Status;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

/**
 * 外部エージェントへの委譲に必要な外部エージェントプロセス実行の担当を扱う。
 *
 * <p>A single owned process tree; streams are drained concurrently with a shared byte budget.
 */
public class ExternalAgentProcessRunner {
  /**
   * 外部エージェントへの委譲で受け渡す出力を表す。
   *
   * @param status 状態
   * @param stdout 標準出力
   * @param stderr 標準エラー出力
   * @param exitCode 終了コード
   * @param duration 継続時間
   * @param truncated 省略の有無
   */
  public record Output(
      Status status,
      String stdout,
      String stderr,
      Integer exitCode,
      long duration,
      boolean truncated) {}

  /** 外部エージェントへの委譲の操作を実行する。 */
  public Output run(
      List<String> command,
      Path root,
      String input,
      Duration total,
      Duration idle,
      int maxBytes,
      BooleanSupplier cancelled) {
    long start = System.nanoTime();
    AtomicLong activity = new AtomicLong(start);
    Capture capture = new Capture(maxBytes);
    Process process = null;
    Set<ProcessHandle> descendants = new LinkedHashSet<>();
    Status status = Status.SUCCESS;
    Integer exit = null;
    boolean interrupted = false;
    ExecutorService readers =
        Executors.newFixedThreadPool(
            3, Thread.ofPlatform().daemon().name("external-agent-io-", 0).factory());
    try {
      if (cancelled.getAsBoolean()) return new Output(Status.CANCELLED, "", "", null, 0, false);
      var builder = new ProcessBuilder(nativeArguments(command)).directory(root.toFile());
      configureEnvironment(builder.environment());
      process = builder.start();
      Process running = process;
      Future<?> stdout =
          readers.submit(() -> drain(running.getInputStream(), capture, false, activity));
      Future<?> stderr =
          readers.submit(() -> drain(running.getErrorStream(), capture, true, activity));
      Future<?> stdin =
          readers.submit(() -> {
            try (var writer = running.getOutputStream()) {
              writer.write(input.getBytes(StandardCharsets.UTF_8));
            } catch (IOException ignored) {
              /* Process may exit without consuming stdin. */
            }
          });
      while (true) {
        rememberDescendants(running, descendants);
        if (cancelled.getAsBoolean()) {
          status = Status.CANCELLED;
          break;
        }
        long now = System.nanoTime();
        if (now - start >= total.toNanos()) {
          status = Status.TOTAL_TIMEOUT;
          break;
        }
        if (now - activity.get() >= idle.toNanos()) {
          status = Status.INACTIVITY_TIMEOUT;
          break;
        }
        if (running.waitFor(25, TimeUnit.MILLISECONDS)) {
          exit = running.exitValue();
          status = exit == 0 ? Status.SUCCESS : Status.FAILED;
          break;
        }
      }
      cleanup(running, descendants);
      stdout.get(2, TimeUnit.SECONDS);
      stderr.get(2, TimeUnit.SECONDS);
      stdin.get(2, TimeUnit.SECONDS);
    } catch (InterruptedException error) {
      interrupted = true;
      status = Status.CANCELLED;
    } catch (IOException error) {
      status = Status.UNAVAILABLE;
      byte[] diagnostic =
          dev.mikoto2000.rei.event.CredentialRedactor.redact(error.getMessage())
              .getBytes(StandardCharsets.UTF_8);
      capture.add(diagnostic, diagnostic.length, true);
    } catch (ExecutionException | TimeoutException error) {
      if (status == Status.SUCCESS) status = Status.FAILED;
    } finally {
      if (process != null) {
        cleanup(process, descendants);
        try {
          process.getInputStream().close();
        } catch (IOException ignored) {
        }
        try {
          process.getErrorStream().close();
        } catch (IOException ignored) {
        }
        try {
          process.getOutputStream().close();
        } catch (IOException ignored) {
        }
      }
      readers.shutdownNow();
      try {
        readers.awaitTermination(2, TimeUnit.SECONDS);
      } catch (InterruptedException error) {
        interrupted = true;
      }
      if (interrupted) Thread.currentThread().interrupt();
    }
    return capture.snapshot(status, exit, start);
  }

  /**
   * 外部エージェントへの委譲に関する設定実行環境を処理する。
   *
   * <p>Per-adapter child environment only; never changes the host process or saved credentials.
   */
  protected void configureEnvironment(Map<String, String> environment) {}

  /** 外部エージェントへの委譲で用いるOSの機能引数を返す。 */
  private static List<String> nativeArguments(List<String> command) {
    // JDK Windows legacy mode preserves shell-style quotes verbatim in the command line;
    // the native argv parser then consumes them. Encode literal quotes for the native parser.
    // Safe mode already performs this encoding. Never apply Windows encoding on Unix.
    if (!System.getProperty("os.name", "").startsWith("Windows")
        || "false".equalsIgnoreCase(System.getProperty("jdk.lang.Process.allowAmbiguousCommands")))
      return command;
    List<String> encoded = new ArrayList<>(command);
    for (int i = 1; i < encoded.size(); i++) {
      String argument = encoded.get(i);
      if (!argument.contains("\"")) continue;
      StringBuilder quoted = new StringBuilder("\"");
      int backslashes = 0;
      for (char ch : argument.toCharArray()) {
        if (ch == '\\') {
          backslashes++;
          continue;
        }
        quoted.append("\\".repeat(ch == '"' ? backslashes * 2 + 1 : backslashes)).append(ch);
        backslashes = 0;
      }
      encoded.set(i, quoted.append("\\".repeat(backslashes * 2)).append('"').toString());
    }
    return encoded;
  }

  /** 外部エージェントへの委譲に関する残っている対象の処理を処理する。 */
  private static void drain(
      InputStream stream, Capture capture, boolean stderr, AtomicLong activity) {
    try (stream) {
      byte[] buffer = new byte[8192];
      int read;
      while ((read = stream.read(buffer)) != -1) {
        activity.set(System.nanoTime());
        capture.add(buffer, read, stderr);
      }
    } catch (IOException ignored) {
      /* Closing the owned process closes its pipes. */
    }
  }

  /** 外部エージェントへの委譲に関する後片付けを処理する。 */
  private static void cleanup(Process process, Set<ProcessHandle> known) {
    cleanup(process, known, Long.MAX_VALUE, process::destroyForcibly);
  }

  /** Tracks descendants only while the owned root and its start time can be verified. */
  public static final class OwnedTree implements AutoCloseable {
    private final Process process;
    private final Set<ProcessHandle> children = new LinkedHashSet<>();

    public OwnedTree(Process process) {
      this.process = process;
    }

    public boolean hasDescendants() {
      rememberDescendants(process, children);
      return !children.isEmpty();
    }

    @Override
    public void close() {
      try {
        // Process.destroyForcibly() can synchronously close a pipe held by a blocked writer.
        cleanup(
            process,
            children,
            System.nanoTime() + TimeUnit.SECONDS.toNanos(1),
            process.toHandle()::destroyForcibly);
      } finally {
        if (process.isAlive()) process.toHandle().destroyForcibly();
      }
      if (process.isAlive() || children.stream().anyMatch(ProcessHandle::isAlive))
        throw new IllegalStateException("Owned process cleanup incomplete");
    }
  }

  private static void cleanup(
      Process process, Set<ProcessHandle> known, long waitUntil, Runnable terminateRoot) {
    rememberDescendants(process, known);
    // Kill children while their parent can still reap them; retain handles across parent exit.
    List<ProcessHandle> children = new ArrayList<>(known);
    Set<Long> protectedIds = protectedProcessIds();
    children.removeIf(child ->
        protectedIds.contains(child.pid())
            || !child.isAlive()
            || child.info().startInstant().isEmpty());
    Collections.reverse(children);
    for (var child : children) if (child.isAlive()) child.destroyForcibly();
    boolean interrupted = false;
    for (var child : children) {
      try {
        long wait =
            waitUntil == Long.MAX_VALUE
                ? TimeUnit.MILLISECONDS.toNanos(500)
                : Math.min(TimeUnit.MILLISECONDS.toNanos(500), waitUntil - System.nanoTime());
        if (wait <= 0) break;
        child.onExit().get(wait, TimeUnit.NANOSECONDS);
      } catch (InterruptedException failure) {
        interrupted = true;
        break;
      } catch (ExecutionException | TimeoutException | RuntimeException failure) {
        org.slf4j.LoggerFactory.getLogger(ExternalAgentProcessRunner.class)
            .debug("Child process shutdown wait failed ({})", failure.getClass().getSimpleName());
      }
    }
    try {
      if (process.isAlive()) terminateRoot.run();
      process.waitFor(1, TimeUnit.SECONDS);
    } catch (InterruptedException failure) {
      interrupted = true;
    } finally {
      if (interrupted) Thread.currentThread().interrupt();
    }
  }

  /** 外部エージェントへの委譲で用いる保護されたプロセス識別子一覧を返す。 */
  private static Set<Long> protectedProcessIds() {
    if (com.sun.jna.Platform.isWindows()) {
      var kernel = com.sun.jna.platform.win32.Kernel32.INSTANCE;
      var snapshot =
          kernel.CreateToolhelp32Snapshot(
              com.sun.jna.platform.win32.Tlhelp32.TH32CS_SNAPPROCESS,
              new com.sun.jna.platform.win32.WinDef.DWORD(0));
      if (com.sun.jna.platform.win32.WinBase.INVALID_HANDLE_VALUE.equals(snapshot))
        throw new IllegalStateException("Cannot verify process ancestry");
      try {
        var parents = new HashMap<Long, Long>();
        var entry = new com.sun.jna.platform.win32.Tlhelp32.PROCESSENTRY32();
        long deadline = System.nanoTime() + java.time.Duration.ofSeconds(1).toNanos();
        if (!kernel.Process32First(snapshot, entry))
          throw new IllegalStateException("Cannot verify process ancestry");
        do {
          if (parents.size() >= 65536 || System.nanoTime() > deadline)
            throw new IllegalStateException("Process ancestry limit");
          parents.put(entry.th32ProcessID.longValue(), entry.th32ParentProcessID.longValue());
        } while (kernel.Process32Next(snapshot, entry));
        if (kernel.GetLastError() != com.sun.jna.platform.win32.WinError.ERROR_NO_MORE_FILES)
          throw new IllegalStateException("Incomplete process ancestry snapshot");
        return ancestorIds(parents, ProcessHandle.current().pid());
      } finally {
        kernel.CloseHandle(snapshot);
      }
    }
    Set<Long> ids = new HashSet<>();
    ProcessHandle current = ProcessHandle.current();
    ids.add(current.pid());
    for (var parent = current.parent(); parent.isPresent(); parent = parent.get().parent()) {
      if (!ids.add(parent.get().pid())) break;
    }
    return ids;
  }

  /** 外部エージェントへの委譲で用いるancestor識別子一覧を返す。 */
  static Set<Long> ancestorIds(Map<Long, Long> parents, long current) {
    var ids = new HashSet<Long>();
    while (current != 0 && ids.add(current)) {
      // 扱える量を超える要求を検出し、上限に応じた扱いを選ぶ。
      if (ids.size() > 64) throw new IllegalStateException("Process ancestry limit");
      current = parents.getOrDefault(current, 0L);
    }
    return Set.copyOf(ids);
  }

  /** 外部エージェントへの委譲に関するrememberDescendantsを処理する。 */
  private static void rememberDescendants(Process process, Set<ProcessHandle> known) {
    // Windows can retain a stale parent PID after exit. Never infer ownership from
    // an exited root, an older process, or a snapshot taken across root exit.
    if (!process.isAlive()) return;
    var started = process.info().startInstant();
    if (started.isEmpty()) return;
    List<ProcessHandle> snapshot;
    try (var descendants = process.descendants()) {
      snapshot = descendants.toList();
    }
    if (!process.isAlive() || !started.equals(process.info().startInstant())) return;
    Set<Long> protectedIds = protectedProcessIds();
    for (var child : snapshot) {
      if (child.isAlive()
          && !protectedIds.contains(child.pid())
          && child.pid() != process.pid()
          && ownedDescendant(process.toHandle(), child)) known.add(child);
    }
  }

  static boolean ownedDescendant(ProcessHandle root, ProcessHandle child) {
    // A newer leaf can descend from an older, unrelated process whose parent PID was reused.
    // Verify every live link before retaining the handle for cleanup, even on Windows.
    var born = child.info().startInstant();
    for (int depth = 0; depth < 64 && born.isPresent(); depth++) {
      var parent = child.parent();
      if (parent.isEmpty()) return false;
      child = parent.get();
      var parentBorn = child.info().startInstant();
      if (parentBorn.isEmpty() || parentBorn.get().isAfter(born.get()) || !child.isAlive())
        return false;
      if (child.equals(root)) return true;
      born = parentBorn;
    }
    return false;
  }

  /** 外部エージェントへの委譲に必要な取得記録を扱う。 */
  private static final class Capture {
    /** 標準出力。 */
    private final ByteArrayOutputStream stdout = new ByteArrayOutputStream();

    /** 標準エラー出力。 */
    private final ByteArrayOutputStream stderr = new ByteArrayOutputStream();

    /** 残量。 */
    private int remaining;

    /** 省略の有無。 */
    private boolean truncated;

    /** 指定された値や利用先を使って、Captureを初期化する。 */
    Capture(int bytes) {
      if (bytes < 1) throw new IllegalArgumentException("Output limit must be positive");
      remaining = bytes;
    }

    /** 新たな対象を登録し、後から利用できるようにする。 */
    synchronized void add(byte[] bytes, int size, boolean err) {
      int keep = Math.min(size, remaining);
      (err ? stderr : stdout).write(bytes, 0, keep);
      remaining -= keep;
      truncated |= keep < size;
    }

    /** 標準出力、標準エラー出力、省略状態を同時に取得する。 */
    synchronized Output snapshot(Status status, Integer exit, long start) {
      return new Output(
          status,
          stdout.toString(StandardCharsets.UTF_8),
          stderr.toString(StandardCharsets.UTF_8),
          exit,
          Duration.ofNanos(System.nanoTime() - start).toMillis(),
          truncated);
    }
  }
}
