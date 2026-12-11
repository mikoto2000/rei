package dev.mikoto2000.rei.chatgpt;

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
    try (var tracked = client.begin(account, registration, model)) {
      var invalidated = tracked.invalidated().toCompletableFuture();
      var lease = client.managedAppLease(account, registration, model, scope);
      BooleanSupplier stopped =
          () -> invalidated.isDone() || cancelled.getAsBoolean() || !lease.valid().getAsBoolean();
      var runtime = new AtomicReference<PlanAppServerClient.Started>();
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
      var secureJournal =
          new PlanAppServerRpc.Journal() {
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
              if (id.contains(lease.tokens().accessToken())
                  || !dev.mikoto2000.rei.event.CredentialRedactor.redact(id).equals(id))
                throw ChatGptException.of(ChatGptException.Code.PROTOCOL);
              journal.accepted(method, id);
            }

            public void interrupt(String turn) {
              journal.interrupt(turn);
            }
          };
      Duration left;
      try {
        left = remaining(deadline);
      } catch (RuntimeException expired) {
        started.session().close();
        throw expired;
      }
      var rpc = new PlanAppServerRpc(launcher.version(), launcher.platform(), secureJournal);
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
      if (result.text().contains(lease.tokens().accessToken())
          || dev.mikoto2000.rei.subagent.ExternalDelegationContentGuard.hasUnmaskedCredentials(
              result.text()))
        return new PlanSseAssembler.Result(
            PlanSseAssembler.State.FAILED,
            "",
            result.totalTokens(),
            result.responseId(),
            ChatGptException.Code.PERMISSION_DENIED);
      return result;
    }
  }

  private static Duration remaining(long deadline) {
    long nanos = deadline - System.nanoTime();
    if (nanos <= 0) throw ChatGptException.of(ChatGptException.Code.TIMEOUT);
    return Duration.ofNanos(nanos);
  }
}
