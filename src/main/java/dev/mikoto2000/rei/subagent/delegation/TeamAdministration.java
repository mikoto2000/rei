package dev.mikoto2000.rei.subagent.delegation;

import dev.mikoto2000.rei.subagent.LocalAgentBackend;
import dev.mikoto2000.rei.subagent.StandaloneSubAgentBudget;
import dev.mikoto2000.rei.subagent.SubAgentProperties;
import dev.mikoto2000.rei.subagent.SubAgentResult;
import dev.mikoto2000.rei.subagent.SubAgentRunner;
import dev.mikoto2000.rei.toolcontract.CredentialMask;
import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import dev.mikoto2000.rei.toolcontract.DelegationProblem.Code;
import dev.mikoto2000.rei.toolcontract.FixedPlanShell;
import dev.mikoto2000.rei.tooldelivery.ReadingRun;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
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

  private record Prepared(
      Member member, DelegationService.Plan plan, DelegationAdministration.External external) {}

  private record Outcome(MemberResult member, Code code) {}

  private final DelegationConfiguration agents;
  private final TeamConfiguration teams;
  private final DelegationAdministration delegation;
  private final LocalAgentBackend backend;
  private final SubAgentProperties properties;
  private final Duration timeout;
  private FixedPlanShell fixedPlans;

  TeamAdministration(
      Path directory,
      DelegationConfiguration agents,
      DelegationAdministration delegation,
      LocalAgentBackend backend,
      SubAgentProperties properties,
      Duration timeout) {
    this.agents = agents;
    this.teams = new TeamConfiguration(directory);
    this.delegation = delegation;
    this.backend = backend;
    this.properties = properties;
    this.timeout = timeout;
  }

  public void configureFixedPlans(FixedPlanShell fixedPlans) {
    this.fixedPlans = fixedPlans;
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
    var planned = new ArrayList<Prepared>();
    var results = new ArrayList<MemberResult>();
    try (var cancellation = backend.prepareShellCancellation(owner)) {
      var scope = new Batch(owner, pin, task, () -> shellStop.getNow(false), cancellation);
      shellStop.thenAccept(requested -> {
        if (requested) cancellation.requestStop().getAsBoolean();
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
                    summary(scope, candidate),
                    null,
                    candidate.equals(member) && code != Code.CANCEL_REQUESTED
                        ? "BLOCKED"
                        : "NOT_RUN",
                    candidate.equals(member) ? code.name() : null));
          return result(team, scope, code, results);
        }
      }

      int plannedCalls =
          planned.stream()
              .mapToInt(value ->
                  value.plan() == null
                      ? value.external().role().definition().maxSteps()
                      : value.plan().definition().maxSteps())
              .sum();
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
        } else if (entry.plan() == null) {
          outcome = executeExternal(scope, entry, progress);
        } else {
          outcome = execute(scope, entry, budget, progress);
        }
        code = outcome.code();
        var member = outcome.member();
        results.add(member);
        progress.accept(new Progress(owner.runId(), member.id(), member.runId(), member.state()));
      }
      return result(team, scope, code, results);
    }
  }

  private Prepared prepare(Batch batch, Member member, String task) {
    synchronized (agents) {
      batch.check(null);
      var definition = batch.pin.agents().agents().get(member.agent());
      if (definition == null) throw new DelegationProblem(Code.AGENT_UNKNOWN);
      if (!"rei".equals(batch.pin.agents().profiles().get(definition.defaultProfile()).type())) {
        if (fixedPlans == null) throw new DelegationProblem(Code.BACKEND_UNSUPPORTED);
        var external = delegation.external(member.agent(), null);
        delegation.requirePolicyAvailable(definition.policy());
        delegation.requireOperation(batch.pin.agents(), external);
        return new Prepared(member, null, external);
      }
      var plan = delegation.prepare(batch.pin.agents(), member.agent(), task, null, null);
      if (!(plan.pinned() instanceof LocalAgentBackend.Config)
          || !plan.summary().tools().stream().allMatch(LocalAgentBackend::supportsLocalTool))
        throw new DelegationProblem(Code.CAPABILITY_UNVERIFIED);
      delegation.requirePolicyAvailable(definition.policy());
      agents.requireOperation(batch.pin.agents(), plan.summary(), List.of(), 0, Duration.ZERO);
      return new Prepared(member, plan, null);
    }
  }

  private DelegationService.Summary summary(Batch batch, Member member) {
    var definition = batch.pin.agents().agents().get(member.agent());
    if (definition == null) return null;
    var profile = batch.pin.agents().profiles().get(definition.defaultProfile());
    if (profile == null || "rei".equals(profile.type())) return null;
    return new DelegationService.Summary(
        batch.pin.agents().revision(),
        member.agent(),
        profile.id(),
        profile.type(),
        null,
        profile.model(),
        List.of(),
        "none");
  }

  private Outcome executeExternal(Batch batch, Prepared entry, Consumer<Progress> progress) {
    String runId = UUID.randomUUID().toString();
    var memberOwner = SubAgentRunner.shellDelegationOwner(batch.owner, runId);
    progress.accept(new Progress(batch.owner.runId(), entry.member().id(), runId, "STARTING"));
    try {
      batch.check(runId);
      if (fixedPlans == null) throw new DelegationProblem(Code.BACKEND_UNSUPPORTED);
      String policy = entry.external().policy().id();
      delegation.requirePolicyAvailable(policy);
      var sourcePaths =
          fixedSources(batch.owner.projectRoot(), entry.external().policy().sourcePaths());
      var review =
          fixedPlans.prepare(
              memberOwner,
              entry.member().agent(),
              batch.task,
              entry.external().profile().id(),
              sourcePaths,
              null);
      batch.check(runId);
      var result = fixedPlans.execute(memberOwner, review.plan());
      batch.check(runId);
      String summary =
          result instanceof Map<?, ?> map && map.get("summary") != null
              ? String.valueOf(map.get("summary"))
              : null;
      return new Outcome(
          new MemberResult(
              entry.member().id(),
              entry.member().agent(),
              entry.external().profile().id(),
              review.model(),
              runId,
              "COMPLETED",
              review.model(),
              "SUCCESS",
              CredentialMask.redact(summary),
              null),
          Code.OK);
    } catch (RuntimeException error) {
      var code = problem(error, Code.OUTCOME_UNKNOWN);
      return stoppedExternal(entry, runId, state(code, "FAILED"), code, code.name());
    }
  }

  private static List<String> fixedSources(Path root, Set<String> patterns) {
    var base = root.toAbsolutePath().normalize();
    return patterns.stream()
        .sorted()
        .flatMap(pattern -> matchingSourcePaths(base, pattern).stream())
        .distinct()
        .limit(16)
        .toList();
  }

  private static List<String> matchingSourcePaths(Path base, String pattern) {
    if (!pattern.contains("*")) return List.of(pattern);
    var prefix = pattern.substring(0, pattern.indexOf('*')).replaceAll("/+$", "");
    var explicit = prefix.isEmpty() ? "" : prefix;
    if (explicit.contains("..") || explicit.startsWith("/"))
      throw new DelegationProblem(Code.PROFILE_DENIED);
    return matchingSourcePaths(base.resolve(explicit), explicit, pattern);
  }

  private static List<String> matchingSourcePaths(Path directory, String prefix, String pattern) {
    if (!directory.toFile().isDirectory()) return List.of();
    races:
    for (int attempt = 0; attempt < 64; attempt++)
      try (var paths = java.nio.file.Files.walk(directory)) {
        return paths
            .filter(java.nio.file.Files::isRegularFile)
            .map(path -> baseRelative(directory, prefix, path))
            .filter(path -> path != null && path.matches(sourceRegex(pattern)))
            .sorted()
            .toList();
      } catch (java.io.IOException race) {
        // A directory can change while walking. Start a fresh walk instead of accepting a partial
        // list.
      }
    throw new DelegationProblem(Code.PROFILE_DENIED);
  }

  private static String baseRelative(Path directory, String prefix, Path path) {
    try {
      var relative = directory.relativize(path).toString().replace('\\', '/');
      return prefix.isEmpty() ? relative : prefix + "/" + relative;
    } catch (IllegalArgumentException outside) {
      return null;
    }
  }

  private static String sourceRegex(String pattern) {
    var parts = pattern.split("\\*\\*", -1);
    var regex = new StringBuilder();
    for (int i = 0; i < parts.length; i++) {
      if (i > 0) regex.append(".*");
      regex.append(java.util.regex.Pattern.quote(parts[i]));
    }
    return regex.toString();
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
    var onCancel = batch.cancellation.onStop().apply(() -> stop.complete(null));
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
            entry.plan() == null ? null : entry.plan().summary(),
            runId,
            state,
            detail == null ? code.name() : detail),
        code);
  }

  private static Outcome stoppedExternal(
      Prepared entry, String runId, String state, Code code, String detail) {
    return new Outcome(
        new MemberResult(
            entry.member().id(),
            entry.member().agent(),
            entry.external().profile().id(),
            entry.external().profile().model(),
            runId,
            state,
            null,
            null,
            null,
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
    private final String task;
    private final BooleanSupplier shellStopped;
    private final SubAgentRunner.ShellCancellation cancellation;
    private final long started = System.nanoTime();

    private Batch(
        ReadingRun owner,
        Pin pin,
        String task,
        BooleanSupplier shellStopped,
        SubAgentRunner.ShellCancellation cancellation) {
      this.owner = owner;
      this.pin = pin;
      this.task = task;
      this.shellStopped = shellStopped;
      this.cancellation = cancellation;
    }

    private long remaining() {
      return Math.max(0, timeout.toNanos() - (System.nanoTime() - started));
    }

    private void check(String memberRun) {
      if (Thread.currentThread().isInterrupted()
          || shellStopped.getAsBoolean()
          || cancellation.stopped().test(memberRun))
        throw new DelegationProblem(Code.CANCEL_REQUESTED);
      if (remaining() == 0) throw new DelegationProblem(Code.TIMEOUT);
      if (pin.teams() != teams.snapshot() || !pin.epoch().equals(agents.grantEpoch()))
        throw new DelegationProblem(Code.CONFLICT);
    }
  }
}
