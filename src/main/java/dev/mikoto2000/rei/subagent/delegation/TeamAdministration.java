package dev.mikoto2000.rei.subagent.delegation;

import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.core.service.CommandCancellationService;
import dev.mikoto2000.rei.subagent.LocalAgentBackend;
import dev.mikoto2000.rei.subagent.StandaloneSubAgentBudget;
import dev.mikoto2000.rei.subagent.SubAgentProperties;
import dev.mikoto2000.rei.subagent.SubAgentResult;
import dev.mikoto2000.rei.subagent.SubAgentRunner;
import dev.mikoto2000.rei.toolcontract.CredentialMask;
import dev.mikoto2000.rei.toolcontract.DelegationAccess;
import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import dev.mikoto2000.rei.toolcontract.DelegationProblem.Code;
import dev.mikoto2000.rei.tooldelivery.ReadingRun;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** A Shell-selected team runs its pinned default profiles sequentially. */
public final class TeamAdministration {
  public record Member(String id, String agent) {}

  public record Team(
      String id, String name, String description, String leader, List<Member> members) {
    public Team {
      members = List.copyOf(members);
    }
  }

  public record Progress(String teamRunId, String member, String runId, String state) {}

  public record MemberResult(
      String id,
      String agent,
      String profile,
      String model,
      String runId,
      String state,
      String observedModel,
      String resultStatus,
      String output,
      String detail) {}

  public record Result(
      String team,
      String teamRevision,
      String agentRevision,
      String teamRunId,
      String leader,
      Code code,
      int succeeded,
      List<MemberResult> members) {
    public Result {
      members = List.copyOf(members);
    }
  }

  private record Pin(
      TeamConfiguration.Snapshot teams, DelegationDefinitions agents, String epoch) {}

  private record Prepared(Member member, DelegationService.Plan plan) {}

  private record Outcome(MemberResult member, Code code) {}

  private final DelegationConfiguration agents;
  private final TeamConfiguration teams;
  private final DelegationAdministration delegation;
  private final DelegationAccess access;
  private final CommandCancellationService cancellation;
  private final SubAgentProperties properties;
  private final Duration timeout;

  TeamAdministration(
      Path directory,
      DelegationConfiguration agents,
      DelegationAdministration delegation,
      DelegationAccess access,
      CommandCancellationService cancellation,
      SubAgentProperties properties,
      Duration timeout) {
    this.agents = agents;
    this.teams = new TeamConfiguration(directory);
    this.delegation = delegation;
    this.access = access;
    this.cancellation = cancellation;
    this.properties = properties;
    this.timeout = timeout;
  }

  public String init(String id, List<String> agentIds) {
    synchronized (agents) {
      try {
        return teams.init(id, agentIds, agents.snapshot());
      } catch (DelegationConfigLoader.Diagnostic error) {
        throw new DelegationProblem(Code.INVALID_ARGUMENTS);
      }
    }
  }

  public DelegationConfiguration.Report validate() {
    synchronized (agents) {
      return teams.load(agents.snapshot(), false);
    }
  }

  public DelegationConfiguration.Report reload() {
    synchronized (agents) {
      return teams.load(agents.snapshot(), true);
    }
  }

  public List<String> list() {
    return teams.snapshot().teams().keySet().stream().sorted().toList();
  }

  public Team show(String id) {
    return require(teams.snapshot(), id);
  }

  private static Team require(TeamConfiguration.Snapshot snapshot, String id) {
    var team = snapshot.teams().get(id);
    if (team == null) throw new DelegationProblem(Code.DEFINITION_KIND_UNKNOWN);
    return team;
  }

  public Result run(
      String id,
      String task,
      ReadingRun owner,
      CompletableFuture<Boolean> shellStop,
      Consumer<Progress> progress) {
    SubAgentRunner.requireShellDelegationOwner(owner);
    Pin pin;
    synchronized (agents) {
      pin = new Pin(teams.snapshot(), agents.snapshot(), agents.grantEpoch());
    }
    var team = require(pin.teams(), id);
    var scope = new Batch(owner, pin, () -> shellStop.getNow(false));
    var planned = new ArrayList<Prepared>();
    var results = new ArrayList<MemberResult>();
    cancellation.prepare((AgentRunContext) owner);
    try {
      shellStop.thenAccept(requested -> {
        if (requested) cancellation.cancelRegisteredRun(owner.runId());
      });
      progress.accept(new Progress(owner.runId(), null, null, "PREFLIGHT"));
      for (var member : team.members()) {
        try {
          planned.add(prepare(scope, member, task));
        } catch (RuntimeException error) {
          var code = problem(error, Code.LOCAL_EXECUTION_FAILED);
          for (var candidate : team.members())
            results.add(
                memberResult(
                    candidate,
                    null,
                    null,
                    candidate.equals(member) && code != Code.CANCEL_REQUESTED
                        ? "BLOCKED"
                        : "NOT_RUN",
                    candidate.equals(member) ? code.name() : null));
          return result(team, scope, code, results);
        }
      }

      int plannedCalls =
          planned.stream().mapToInt(value -> value.plan().definition().maxSteps()).sum();
      var budget =
          StandaloneSubAgentBudget.forFixedPlan(
              plannedCalls,
              properties.getStandaloneMaxLlmCalls(),
              properties.getStandaloneMaxTotalTokens());

      Code code = Code.OK;
      for (var entry : planned) {
        Outcome outcome;
        if (code != Code.OK) {
          outcome = stopped(entry, null, "NOT_RUN", code, null);
        } else if (budget.remaining() == 0 || budget.tokenExhausted()) {
          outcome =
              stopped(
                  entry,
                  null,
                  "NOT_RUN",
                  Code.UNAVAILABLE,
                  budget.usageUnknown() ? "TOKEN_USAGE_UNKNOWN" : "SHARED_BUDGET_EXHAUSTED");
        } else {
          outcome = execute(scope, entry, budget, progress);
        }
        code = outcome.code();
        var member = outcome.member();
        results.add(member);
        progress.accept(new Progress(owner.runId(), member.id(), member.runId(), member.state()));
      }
      return result(team, scope, code, results);
    } finally {
      cancellation.finish(owner.runId());
    }
  }

  private Prepared prepare(Batch batch, Member member, String task) {
    synchronized (agents) {
      batch.check(null);
      var definition = batch.pin.agents().agents().get(member.agent());
      if (definition == null) throw new DelegationProblem(Code.AGENT_UNKNOWN);
      if (!"rei".equals(batch.pin.agents().profiles().get(definition.defaultProfile()).type()))
        throw new DelegationProblem(Code.BACKEND_UNSUPPORTED);
      var plan = delegation.prepare(batch.pin.agents(), member.agent(), task, null, null);
      if (!(plan.pinned() instanceof LocalAgentBackend.Config)
          || !plan.summary().tools().stream().allMatch(LocalAgentBackend::supportsLocalTool))
        throw new DelegationProblem(Code.CAPABILITY_UNVERIFIED);
      delegation.requirePolicyAvailable(definition.policy());
      agents.requireOperation(batch.pin.agents(), plan.summary(), List.of(), 0, Duration.ZERO);
      return new Prepared(member, plan);
    }
  }

  private Outcome execute(
      Batch batch,
      Prepared entry,
      dev.mikoto2000.rei.modeloptions.ModelCallReservation budget,
      Consumer<Progress> progress) {
    var owner = SubAgentRunner.shellDelegationOwner(batch.owner, UUID.randomUUID().toString());
    String runId = owner.runId();
    long started = System.nanoTime();
    var guard =
        new DelegationService.OperationGuard() {
          @Override
          public void check(List<String> names, int call) {
            synchronized (agents) {
              batch.check(runId);
              agents.requireOperation(
                  batch.pin.agents(),
                  entry.plan().summary(),
                  names,
                  call,
                  Duration.ofNanos(System.nanoTime() - started));
            }
          }

          @Override
          public boolean allowModelRetries() {
            return false;
          }
        };

    AgentBackend.Run run;
    try {
      guard.check(List.of(), 0);
      progress.accept(new Progress(batch.owner.runId(), entry.member().id(), runId, "STARTING"));
      run = delegation.startManual(entry.plan(), batch.pin.agents(), owner, budget, guard);
    } catch (RuntimeException error) {
      var code = problem(error, Code.OUTCOME_UNKNOWN);
      return stopped(
          entry, code == Code.OUTCOME_UNKNOWN ? runId : null, state(code, "NOT_RUN"), code, null);
    }

    var stop = new CompletableFuture<Void>();
    var onCancel = cancellation.onCancel(batch.owner.runId(), () -> stop.complete(null));
    try {
      var completed = run.result().toCompletableFuture();
      CompletableFuture.anyOf(completed, stop).get(batch.remaining(), TimeUnit.NANOSECONDS);
      if (stop.isDone()) throw new DelegationProblem(Code.CANCEL_REQUESTED);
      var adopted = project(entry, run, runId, completed.join());
      guard.check(List.of(), 0);
      return adopted;
    } catch (InterruptedException error) {
      run.cancel().run();
      Thread.currentThread().interrupt();
      return stopped(entry, runId, "CANCELLED", Code.CANCEL_REQUESTED, null);
    } catch (TimeoutException error) {
      run.cancel().run();
      return stopped(entry, runId, "TIMEOUT", Code.TIMEOUT, null);
    } catch (ExecutionException | RuntimeException error) {
      var code = stop.isDone() ? Code.CANCEL_REQUESTED : problem(error, Code.OUTCOME_UNKNOWN);
      run.cancel().run();
      return stopped(entry, runId, state(code, "FAILED"), code, null);
    } finally {
      onCancel.dispose();
    }
  }

  private static Outcome project(
      Prepared entry, AgentBackend.Run run, String runId, SubAgentResult result) {
    if (result == null
        || !runId.equals(result.subAgentRunId())
        || !entry.member().agent().equals(result.agentId()))
      return stopped(entry, runId, "UNKNOWN", Code.OUTCOME_UNKNOWN, null);
    if (result.status() != SubAgentResult.Status.COMPLETED) {
      var code =
          switch (result.status()) {
            case CANCELLED -> Code.CANCEL_REQUESTED;
            case TIMEOUT -> Code.TIMEOUT;
            default -> Code.LOCAL_EXECUTION_FAILED;
          };
      return stopped(
          entry, runId, result.status().name(), code, CredentialMask.redact(result.output()));
    }
    var output = result.structuredOutput();
    if (output == null && !entry.plan().textResult())
      return stopped(
          entry, runId, "FAILED", Code.LOCAL_EXECUTION_FAILED, "RESULT_VALIDATION_FAILED");
    var summary = entry.plan().summary();
    boolean success =
        output == null
            || output.status() == dev.mikoto2000.rei.subagent.SubAgentOutput.Status.SUCCESS;
    return new Outcome(
        new MemberResult(
            entry.member().id(),
            entry.member().agent(),
            summary.profile(),
            summary.model(),
            runId,
            "COMPLETED",
            CredentialMask.redact(run.observedModel().get()),
            output == null ? "TEXT" : output.status().name(),
            CredentialMask.redact(result.output()),
            null),
        success ? Code.OK : Code.LOCAL_EXECUTION_FAILED);
  }

  private static MemberResult memberResult(
      Member member, DelegationService.Summary summary, String runId, String state, String detail) {
    return new MemberResult(
        member.id(),
        member.agent(),
        summary == null ? null : summary.profile(),
        summary == null ? null : summary.model(),
        runId,
        state,
        null,
        null,
        null,
        detail);
  }

  private static Outcome stopped(
      Prepared entry, String runId, String state, Code code, String detail) {
    return new Outcome(
        memberResult(
            entry.member(),
            entry.plan().summary(),
            runId,
            state,
            detail == null ? code.name() : detail),
        code);
  }

  private static String state(Code code, String fallback) {
    return switch (code) {
      case OUTCOME_UNKNOWN -> "UNKNOWN";
      case CANCEL_REQUESTED -> "CANCELLED";
      case TIMEOUT -> "TIMEOUT";
      default -> fallback;
    };
  }

  private static Code problem(Throwable error, Code fallback) {
    var problem = DelegationProblem.find(error);
    return problem == null ? fallback : problem.code();
  }

  private static Result result(Team team, Batch batch, Code code, List<MemberResult> members) {
    return new Result(
        team.id(),
        batch.pin.teams().revision(),
        batch.pin.agents().revision(),
        batch.owner.runId(),
        team.leader(),
        code,
        (int)
            members.stream()
                .filter(member ->
                    "SUCCESS".equals(member.resultStatus()) || "TEXT".equals(member.resultStatus()))
                .count(),
        members);
  }

  private final class Batch {
    private final ReadingRun owner;
    private final Pin pin;
    private final BooleanSupplier shellStopped;
    private final long started = System.nanoTime();

    private Batch(ReadingRun owner, Pin pin, BooleanSupplier shellStopped) {
      this.owner = owner;
      this.pin = pin;
      this.shellStopped = shellStopped;
    }

    private long remaining() {
      return Math.max(0, timeout.toNanos() - (System.nanoTime() - started));
    }

    private void check(String memberRun) {
      if (Thread.currentThread().isInterrupted()
          || shellStopped.getAsBoolean()
          || cancellation.isCancellationRequested(owner.runId())
          || memberRun != null && cancellation.isCancellationRequested(memberRun))
        throw new DelegationProblem(Code.CANCEL_REQUESTED);
      if (remaining() == 0) throw new DelegationProblem(Code.TIMEOUT);
      if (pin.teams() != teams.snapshot() || !pin.epoch().equals(agents.grantEpoch()))
        throw new DelegationProblem(Code.CONFLICT);
      access.requireLocal();
    }
  }
}
