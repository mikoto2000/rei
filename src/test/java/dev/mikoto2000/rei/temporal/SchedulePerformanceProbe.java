package dev.mikoto2000.rei.temporal;

import static net.bytebuddy.matcher.ElementMatchers.nameStartsWith;
import static net.bytebuddy.matcher.ElementMatchers.named;
import static net.bytebuddy.matcher.ElementMatchers.namedOneOf;

import java.util.concurrent.atomic.AtomicReference;
import net.bytebuddy.agent.ByteBuddyAgent;
import net.bytebuddy.agent.builder.AgentBuilder;
import net.bytebuddy.asm.Advice;
import net.bytebuddy.asm.AsmVisitorWrapper;
import net.bytebuddy.jar.asm.ClassWriter;
import net.bytebuddy.jar.asm.MethodVisitor;
import net.bytebuddy.jar.asm.Opcodes;
import net.bytebuddy.utility.JavaModule;
import org.sqlite.SQLiteConnection;
import org.sqlite.SQLiteException;

/**
 * JVM-local test instrumentation. Advice records timing and outcomes without SQL or bind values.
 */
public final class SchedulePerformanceProbe {
  private static final String REI = "dev.mikoto2000.rei.";
  private static final String RECEIPTS = REI + "temporal.ScheduleDelegations";
  private static final String STORAGE = REI + "storage.";
  private static final ThreadLocal<Boolean> IN_JDBC = new ThreadLocal<>();
  private static final ThreadLocal<java.util.ArrayDeque<long[]>> MONITORS = new ThreadLocal<>();
  private static volatile SchedulePerformance active;

  private SchedulePerformanceProbe() {}

  static void install(SchedulePerformance performance) {
    var error = new AtomicReference<Throwable>();
    var listener =
        new AgentBuilder.Listener.Adapter() {
          @Override
          public void onError(
              String name,
              ClassLoader loader,
              JavaModule module,
              boolean loaded,
              Throwable failure) {
            error.compareAndSet(null, failure);
          }
        };
    new AgentBuilder.Default()
        .disableClassFormatChanges()
        .with(AgentBuilder.RedefinitionStrategy.RETRANSFORMATION)
        .with(listener)
        .type(named(RECEIPTS))
        .transform(
            (b, t, l, m, d) ->
                b.visit(
                    Advice.to(Domain.class)
                        .on(namedOneOf("integrity", "finish", "history", "reconcile"))))
        .type(named(RECEIPTS + "$Delivery"))
        .transform(
            (b, t, l, m, d) ->
                b.visit(Advice.to(Domain.class).on(namedOneOf("verifyHistory", "receive"))))
        .type(named(STORAGE + "ParentBoot"))
        .transform(
            (b, t, l, m, d) ->
                b.visit(
                        Advice.to(Domain.class)
                            .on(
                                namedOneOf(
                                    "guard",
                                    "inspectFiring",
                                    "openFiring",
                                    "witness",
                                    "scheduleUsage",
                                    "verify")))
                    .visit(monitors("root", "guard", "inspectBatch", "openRoot"))
                    .visit(witnessReads()))
        .type(nameStartsWith(STORAGE + "ParentActivation$"))
        .transform((b, t, l, m, d) -> b.visit(Advice.to(Domain.class).on(named("adoptHeld"))))
        .type(named(STORAGE + "StorageDatabase"))
        .transform(
            (b, t, l, m, d) ->
                b.visit(Advice.to(Domain.class).on(named("transactionGuarded")))
                    .visit(monitors("S.writer", "transactionGuarded")))
        .type(named(STORAGE + "PlanRouteWitness"))
        .transform(
            (b, t, l, m, d) ->
                b.visit(Advice.to(Domain.class).on(named("recorded"))).visit(witnessReads()))
        .type(
            namedOneOf(
                "org.sqlite.jdbc3.JDBC3Statement", "org.sqlite.jdbc3.JDBC3PreparedStatement"))
        .transform((b, t, l, m, d) -> b.visit(Advice.to(Jdbc.class).on(nameStartsWith("execute"))))
        .type(named("org.sqlite.SQLiteConnection"))
        .transform(
            (b, t, l, m, d) ->
                b.visit(
                    Advice.to(Transaction.class)
                        .on(namedOneOf("setAutoCommit", "commit", "rollback"))))
        .installOn(ByteBuddyAgent.getInstrumentation());
    // Force verification of all targets before a timed sample.
    for (String type :
        new String[] {
          RECEIPTS,
          RECEIPTS + "$Delivery",
          STORAGE + "ParentBoot",
          STORAGE + "ParentActivation$Command",
          STORAGE + "StorageDatabase",
          STORAGE + "PlanRouteWitness",
          "org.sqlite.jdbc3.JDBC3Statement",
          "org.sqlite.jdbc3.JDBC3PreparedStatement",
          "org.sqlite.SQLiteConnection"
        }) {
      try {
        Class.forName(type, false, SchedulePerformanceProbe.class.getClassLoader());
      } catch (ClassNotFoundException failure) {
        throw new IllegalStateException("Missing probe target " + type, failure);
      }
    }
    if (error.get() != null)
      throw new IllegalStateException("Probe installation failed", error.get());
    active = performance;
  }

  private static AsmVisitorWrapper witnessReads() {
    String owner = SchedulePerformanceProbe.class.getName().replace('.', '/');
    return new AsmVisitorWrapper.ForDeclaredMethods()
        .method(
            net.bytebuddy.matcher.ElementMatchers.any(),
            (type, method, visitor, context, pool, writer, reader) ->
                new MethodVisitor(Opcodes.ASM9, visitor) {
                  @Override
                  public void visitMethodInsn(
                      int opcode,
                      String target,
                      String name,
                      String descriptor,
                      boolean isInterface) {
                    if (opcode == Opcodes.INVOKESTATIC
                        && target.equals("java/nio/file/Files")
                        && name.equals("readString")
                        && descriptor.equals("(Ljava/nio/file/Path;)Ljava/lang/String;")) {
                      super.visitMethodInsn(opcode, owner, "readWitness", descriptor, false);
                    } else super.visitMethodInsn(opcode, target, name, descriptor, isInterface);
                  }
                });
  }

  public static String readWitness(java.nio.file.Path path) throws java.io.IOException {
    long start = enter();
    if (start == 0) return java.nio.file.Files.readString(path);
    String stage =
        path.getFileName().toString().endsWith(".schedule")
            ? "witness.schedule.read"
            : "witness.other.read";
    String outcome = "returned";
    try {
      return java.nio.file.Files.readString(path);
    } catch (java.nio.file.NoSuchFileException failure) {
      outcome = "missing";
      throw failure;
    } catch (java.io.IOException | RuntimeException failure) {
      outcome = "threw";
      throw failure;
    } finally {
      active.probe(stage, start, System.nanoTime(), outcome);
    }
  }

  // Insert observations at actual monitor instructions in the test JVM. The existing monitor,
  // exception table and critical section retain their original control flow.
  private static AsmVisitorWrapper monitors(String name, String... methods) {
    String owner = SchedulePerformanceProbe.class.getName().replace('.', '/');
    return new AsmVisitorWrapper.ForDeclaredMethods()
        .writerFlags(ClassWriter.COMPUTE_MAXS)
        .method(
            namedOneOf(methods),
            (type, method, visitor, context, pool, writer, reader) ->
                new MethodVisitor(Opcodes.ASM9, visitor) {
                  private void mark(String event) {
                    super.visitLdcInsn(name);
                    super.visitMethodInsn(
                        Opcodes.INVOKESTATIC, owner, event, "(Ljava/lang/String;)V", false);
                  }

                  @Override
                  public void visitInsn(int opcode) {
                    if (opcode == Opcodes.MONITORENTER) mark("monitorRequested");
                    if (opcode == Opcodes.MONITOREXIT) mark("monitorReleasing");
                    super.visitInsn(opcode);
                    if (opcode == Opcodes.MONITORENTER) mark("monitorAcquired");
                  }
                });
  }

  public static void monitorRequested(String name) {
    long start = enter();
    if (start == 0) return;
    var stack = MONITORS.get();
    if (stack == null) {
      stack = new java.util.ArrayDeque<>();
      MONITORS.set(stack);
    }
    stack.push(new long[] {start, 0});
  }

  public static void monitorAcquired(String name) {
    var stack = MONITORS.get();
    if (stack == null) return;
    long acquired = System.nanoTime();
    stack.peek()[1] = acquired;
    active.probe(name + ".wait", stack.peek()[0], acquired, "returned");
  }

  public static void monitorReleasing(String name) {
    var stack = MONITORS.get();
    if (stack == null) return;
    long end = System.nanoTime();
    long held = stack.pop()[1];
    if (stack.isEmpty()) MONITORS.remove();
    if (held != 0) active.probe(name + ".held", held, end, "returned");
  }

  public static long enter() {
    return active == null || !active.recording() ? 0 : System.nanoTime();
  }

  public static void exit(String stage, long start, Throwable failure) {
    if (start != 0 && active != null) {
      String result =
          failure == null
              ? "returned"
              : failure instanceof SQLiteException sqlite ? sqlite.getResultCode().name() : "threw";
      active.probe(stage, start, System.nanoTime(), result);
    }
  }

  public static long enterJdbc() {
    if (IN_JDBC.get() != null) return 0;
    long start = enter();
    if (start != 0) IN_JDBC.set(Boolean.TRUE);
    return start;
  }

  public static void exitJdbc(
      SQLiteConnection db, String sql, String method, long start, Throwable failure) {
    if (start == 0) return;
    IN_JDBC.remove();
    String fingerprint = sql == null ? "none" : Integer.toHexString(sql.hashCode());
    exit(store(db) + ".jdbc." + method + "." + fingerprint, start, failure);
  }

  public static String store(SQLiteConnection db) {
    String url = db.getUrl().split("\\?", 2)[0];
    if (url.endsWith("timer.db")) return "C";
    if (url.endsWith("storage.db")) return "S";
    return "other";
  }

  public static class Domain {
    @Advice.OnMethodEnter
    public static long enter() {
      return SchedulePerformanceProbe.enter();
    }

    @Advice.OnMethodExit(onThrowable = Throwable.class)
    public static void exit(
        @Advice.Origin("#t.#m") String stage,
        @Advice.Enter long start,
        @Advice.Thrown Throwable failure) {
      if (start != 0) SchedulePerformanceProbe.exit(stage, start, failure);
    }
  }

  public static class Jdbc {
    @Advice.OnMethodEnter
    public static long enter() {
      return SchedulePerformanceProbe.enterJdbc();
    }

    @Advice.OnMethodExit(onThrowable = Throwable.class)
    public static void exit(
        @Advice.FieldValue("conn") SQLiteConnection db,
        @Advice.FieldValue("sql") String sql,
        @Advice.Origin("#m") String method,
        @Advice.Enter long start,
        @Advice.Thrown Throwable failure) {
      SchedulePerformanceProbe.exitJdbc(db, sql, method, start, failure);
    }
  }

  public static class Transaction {
    @Advice.OnMethodEnter
    public static long enter() {
      return SchedulePerformanceProbe.enter();
    }

    @Advice.OnMethodExit(onThrowable = Throwable.class)
    public static void exit(
        @Advice.This SQLiteConnection db,
        @Advice.Origin("#m") String method,
        @Advice.Enter long start,
        @Advice.Thrown Throwable failure) {
      if (start != 0)
        SchedulePerformanceProbe.exit(
            SchedulePerformanceProbe.store(db) + ".transaction." + method, start, failure);
    }
  }
}
