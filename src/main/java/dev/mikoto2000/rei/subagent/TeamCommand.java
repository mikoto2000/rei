package dev.mikoto2000.rei.subagent;

import dev.mikoto2000.rei.subagent.delegation.DelegationConfiguration;
import dev.mikoto2000.rei.subagent.delegation.TeamAdministration;
import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import dev.mikoto2000.rei.toolcontract.DelegationProblem.Code;
import dev.mikoto2000.rei.toolcontract.FixedPlanShell;
import dev.mikoto2000.rei.tooldelivery.ReadingRun;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.IntSupplier;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;
import tools.jackson.databind.json.JsonMapper;

/** Explicit team definition management and execution in the Shell. */
@Component
@Command(
    name = "team",
    description = "Agent Team の定義を管理し、明示的に実行します",
    mixinStandardHelpOptions = true)
public final class TeamCommand {
  @Spec private CommandSpec spec;

  private static final ScopedValue<CompletableFuture<Boolean>> STOP = ScopedValue.newInstance();

  /** One stop request slot for a Shell dispatch, including its time on the command queue. */
  public static final class Invocation {
    private final CompletableFuture<Boolean> stop = new CompletableFuture<>();

    public int execute(IntSupplier command) {
      try {
        return ScopedValue.where(STOP, stop).call(command::getAsInt);
      } finally {
        stop.complete(false);
      }
    }

    public boolean cancel() {
      return stop.complete(true);
    }
  }

  private TeamAdministration teams;
  private FixedPlanShell pendingFixedPlans;
  private Supplier<ReadingRun> owner =
      () -> {
        throw new DelegationProblem(Code.MANUAL_SHELL_OWNER_REQUIRED);
      };

  @Autowired
  public void configure(TeamAdministration teams, SubAgentCommand owners) {
    this.teams = teams;
    this.owner = owners::manualDelegationOwner;
    if (pendingFixedPlans != null) {
      teams.configureFixedPlans(pendingFixedPlans);
      pendingFixedPlans = null;
    }
  }

  @Autowired(required = false)
  public void configureFixedPlans(FixedPlanShell fixedPlans) {
    if (fixedPlans != null && teams != null) teams.configureFixedPlans(fixedPlans);
    else if (fixedPlans != null) pendingFixedPlans = fixedPlans;
  }

  @Command(name = "init", description = "登録済み Agent を参照する Team YAML を作成します")
  public int init(
      @Parameters(index = "0", paramLabel = "TEAM") String id,
      @Parameters(index = "1..*", arity = "1..*", paramLabel = "AGENT") List<String> agents) {
    return report(() -> Map.of("file", teams().init(id, agents)));
  }

  @Command(name = "validate", description = "Team YAML と有効な Agent 定義の参照を検証します")
  public int validate() {
    return report(() -> teams().validate());
  }

  @Command(name = "list", description = "有効な Team の ID を一覧表示します")
  public int list() {
    return report(() -> teams().list());
  }

  @Command(name = "show", description = "有効な Team の定義を表示します")
  public int show(@Parameters(paramLabel = "TEAM") String id) {
    return report(() -> teams().show(id));
  }

  @Command(name = "reload", description = "検証に成功した Team 定義を有効にします")
  public int reload() {
    return report(() -> teams().reload());
  }

  @Command(name = "run", description = "選択した Team を YAML の順序で実行します")
  public int run(
      @Parameters(paramLabel = "TEAM") String id,
      @Option(names = "--task", required = true, paramLabel = "TASK") String task) {
    return report(() -> {
      var stop = STOP.orElse(CompletableFuture.completedFuture(false));
      if (stop.getNow(false)) throw new DelegationProblem(Code.CANCEL_REQUESTED);
      return teams().run(id, task, owner.get(), stop, this::progress);
    });
  }

  private TeamAdministration teams() {
    if (teams == null) throw new DelegationProblem(Code.DELEGATION_UNAVAILABLE);
    return teams;
  }

  private void progress(TeamAdministration.Progress event) {
    var err = spec.commandLine().getErr();
    err.printf(
        "[team] %s %s%s%n",
        event.teamRunId(),
        event.state(),
        event.member() == null
            ? ""
            : " " + event.member() + (event.runId() == null ? "" : " run=" + event.runId()));
    err.flush();
  }

  private int report(Supplier<?> operation) {
    var out = spec.commandLine().getOut();
    try {
      var data = operation.get();
      var json = JsonMapper.builder().build().writerWithDefaultPrettyPrinter();
      out.println(json.writeValueAsString(data));
      if (data instanceof TeamAdministration.Result result) return result.code().exitCode();
      if (data instanceof DelegationConfiguration.Report report && !report.valid())
        return Code.INVALID_CONFIGURATION.exitCode();
      return 0;
    } catch (RuntimeException error) {
      var problem = DelegationProblem.find(error);
      var code = problem == null ? Code.INTERNAL_ERROR : problem.code();
      out.println("[team] " + code);
      return code.exitCode();
    } finally {
      out.flush();
    }
  }
}
