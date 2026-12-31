package dev.mikoto2000.rei.chatgpt;

import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import dev.mikoto2000.rei.toolcontract.DelegationProblem.Reason;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** One runtime process and one tool-free turn on a host-owned, approved disclosure. */
public final class ManagedAppServerTurn {
  private ManagedAppServerTurn() {}

  public static PlanSseAssembler.Result execute(
      PlanClient client,
      PlanAppServerClient.Launcher launcher,
      String account,
      String registration,
      String scope,
      String model,
      String instructions,
      List<PlanClient.Input> input,
      Duration timeout,
      int receiveLimit,
      BooleanSupplier cancelled,
      Consumer<Runnable> claim,
      PlanAppServerRpc.Journal journal) {
    long deadline = System.nanoTime() + timeout.toNanos();
    if (!timeout.isPositive()) throw ChatGptException.of(ChatGptException.Code.TIMEOUT);
    if (cancelled.getAsBoolean()) throw ChatGptException.of(ChatGptException.Code.CANCELLED);
    try (var tracked = client.begin(account, registration, model)) {
      var invalidated = tracked.invalidated().toCompletableFuture();
      var lease = client.managedAppLease(account, registration, model, scope);
      BooleanSupplier stopped =
          () -> invalidated.isDone() || cancelled.getAsBoolean() || !lease.valid().getAsBoolean();
      var runtime = new AtomicReference<PlanAppServerClient.Started>();
      var secureJournal =
          new PlanAppServerRpc.Journal() {
            public HostToolRequest.Handler disclosure() {
              return journal.disclosure();
            }

            public void submit(String method, Runnable send) {
              journal.submit(
                  method,
                  () -> {
                    if (stopped.getAsBoolean())
                      throw ChatGptException.of(ChatGptException.Code.CANCELLED);
                    send.run();
                  });
            }

            public void accepted(String method, String id) {
              PlanAppServerClient.requireSafeId(id, lease.tokens());
              journal.accepted(method, id);
            }

            public void observe(Integer tokens, String terminal, String item) {
              if (item != null) PlanAppServerClient.requireSafeId(item, lease.tokens());
              journal.observe(tokens, terminal, item);
            }

            public void interrupt(String turn) {
              journal.interrupt(turn);
            }
          };
      boolean rpcOwnsSession = false;
      try {
        claim.accept(() ->
            journal.submit(
                "launch",
                () -> {
                  if (stopped.getAsBoolean())
                    throw ChatGptException.of(ChatGptException.Code.CANCELLED);
                  runtime.set(launcher.start(lease.tokens(), remaining(deadline), stopped));
                }));
        var started = runtime.get();
        if (started == null) throw ChatGptException.of(ChatGptException.Code.PERMISSION_DENIED);
        // launcher.start() detects the actual executable version; build the RPC with it.
        var rpc = new PlanAppServerRpc(launcher.version(), launcher.platform(), secureJournal);
        var left = remaining(deadline);
        rpcOwnsSession = true;
        var result =
            rpc.execute(
                    started.session(),
                    started.cwd(),
                    model,
                    instructions,
                    input,
                    left,
                    receiveLimit,
                    stopped,
                    () -> {},
                    path -> {
                      throw ChatGptException.of(ChatGptException.Code.PERMISSION_DENIED);
                    },
                    0,
                    tokens -> {})
                .result();
        // An interrupt acknowledgement and process exit do not prove provider billing stopped.
        if (result.state() != PlanSseAssembler.State.COMPLETED)
          return new PlanSseAssembler.Result(
              PlanSseAssembler.State.OUTCOME_UNKNOWN, "", null, null, result.error());
        return PlanAppServerClient.safeResult(result, lease.tokens());
      } catch (ChatGptException failure) {
        Reason reason =
            switch (failure.code()) {
              case ROUTE_UNAVAILABLE -> Reason.RUNTIME_UNAVAILABLE;
              case PROTOCOL ->
                  rpcOwnsSession ? Reason.HANDSHAKE_FAILED : Reason.RUNTIME_VERSION_MISMATCH;
              case AUTH_REQUIRED, AUTH_INVALID -> Reason.AUTHENTICATION_UNVERIFIED;
              case MODEL_UNAVAILABLE -> Reason.MODEL_UNAVAILABLE;
              case PERMISSION_DENIED -> Reason.CAPABILITY_UNVERIFIED;
              default -> null;
            };
        if (reason == null) throw failure;
        throw new DelegationProblem(DelegationProblem.Code.UNAVAILABLE, reason);
      } finally {
        if (!rpcOwnsSession && runtime.get() != null) runtime.get().session().close();
      }
    }
  }

  private static Duration remaining(long deadline) {
    long nanos = deadline - System.nanoTime();
    if (nanos <= 0) throw ChatGptException.of(ChatGptException.Code.TIMEOUT);
    return Duration.ofNanos(nanos);
  }
}
