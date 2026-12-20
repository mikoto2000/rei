package dev.mikoto2000.rei.subagent;

import dev.mikoto2000.rei.output.CommandOutput;
import dev.mikoto2000.rei.subagent.delegation.DelegationAdministration;
import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import dev.mikoto2000.rei.toolcontract.DelegationProblem.Code;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Map;
import java.util.concurrent.Callable;
import org.springframework.stereotype.Component;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.ParentCommand;
import picocli.CommandLine.Spec;

/** サブエージェントの定義を管理しますを行うための利用者コマンド。 */
@Component
@Command(
    name = "subagent",
    description = "サブエージェントの定義を管理します",
    subcommands = {
      SubAgentCommand.ListCommand.class,
      SubAgentCommand.ShowCommand.class,
      SubAgentCommand.ReloadCommand.class,
      SubAgentCommand.RunCommand.class,
      SubAgentCommand.ValidateCommand.class,
      SubAgentCommand.InitCommand.class,
      DelegationCommands.Roles.class,
      DelegationCommands.Profiles.class,
      DelegationCommands.Policies.class,
      DelegationCommands.Backends.class,
      DelegationCommands.Config.class,
      DelegationCommands.Backend.class,
      DelegationCommands.Budget.class,
      DelegationCommands.Safety.class,
      DelegationCommands.Grants.class,
      DelegationCommands.Activation.class,
      DelegationCommands.Attempt.class,
      DelegationCommands.Plan.class
    })
public class SubAgentCommand implements Callable<Integer> {
  /** Spring や実行用サービスを初期化せず、明示された管理用コピーだけを診断する。 */
  public static java.util.OptionalInt offlineInventory(String[] args, java.io.PrintStream output)
      throws java.io.IOException {
    if (!dev.mikoto2000.rei.subagent.inventory.InventoryCommand.requested(args))
      return java.util.OptionalInt.empty();
    return java.util.OptionalInt.of(
        dev.mikoto2000.rei.subagent.inventory.InventoryCommand.run(args, output));
  }

  /** 登録台帳。 */
  private final SubAgentRegistry registry;

  /** 読み込みの窓口。 */
  private final SubAgentDefinitionLoader loader;

  /** 判断基準。 */
  private final SubAgentToolPolicy policy;

  /** 実行の担当。 */
  private LocalDelegation runLocal;

  private java.util.function.BiFunction<
          ChatGptSubAgentBackend.Request, OwnerSelection, ChatGptSubAgentBackend.Receipt>
      runExternal;

  private java.util.function.Supplier<OwnerSelection> selectedOwner;
  private DelegationAdministration administration;
  private dev.mikoto2000.rei.toolcontract.FixedPlanShell fixedPlans;

  @org.springframework.beans.factory.annotation.Autowired(required = false)
  public void configureFixedPlans(dev.mikoto2000.rei.toolcontract.FixedPlanShell service) {
    this.fixedPlans = service;
  }

  dev.mikoto2000.rei.toolcontract.FixedPlanShell fixedPlans() {
    if (fixedPlans == null) throw new DelegationProblem(Code.CAPABILITY_UNVERIFIED);
    return fixedPlans;
  }

  @Option(names = "--format", defaultValue = "text", scope = picocli.CommandLine.ScopeType.INHERIT)
  private String format = "text";

  @org.springframework.beans.factory.annotation.Autowired(required = false)
  public void configureDelegation(DelegationAdministration administration) {
    this.administration = administration;
  }

  DelegationAdministration administration() {
    if (administration == null) throw new DelegationProblem(Code.DELEGATION_UNAVAILABLE);
    return administration;
  }

  /** Give the delegation-only commands safe diagnostics even when parsing stops early. */
  public static void installInputDiagnostics(CommandLine command) {
    var previous = command.getParameterExceptionHandler();
    command.setParameterExceptionHandler((error, arguments) -> {
      var branch = error.getCommandLine();
      while (branch.getParent() != null
          && !(branch.getParent().getCommand() instanceof SubAgentCommand)) {
        branch = branch.getParent();
      }
      if (branch.getParent() == null
          || !(branch.getCommand() instanceof DelegationCommands.RootAction)) {
        return previous.handleParseException(error, arguments);
      }
      SubAgentCommand owner = branch.getParent().getCommand();
      boolean json = false;
      for (int i = 0; i < arguments.length && !"--".equals(arguments[i]); i++) {
        if (arguments[i].startsWith("--format=")) {
          json = "--format=json".equals(arguments[i]);
        } else if ("--format".equals(arguments[i]) && i + 1 < arguments.length) {
          json = "json".equals(arguments[++i]);
        }
      }
      return owner.writeDelegationResult(
          DelegationCliResult.failed(new DelegationProblem(Code.INVALID_ARGUMENTS)), json);
    });
  }

  int delegationOutput(java.util.function.Supplier<?> operation) {
    DelegationCliResult result;
    try {
      if (!java.util.Set.of("text", "json").contains(format))
        throw new DelegationProblem(Code.INVALID_FORMAT);
      var data = operation.get();
      if ("text".equals(format)
          && data instanceof String template
          && template.startsWith("api-version:")) {
        out(template);
        output().flush();
        return 0;
      }
      result = DelegationCliResult.completed(data);
    } catch (RuntimeException error) {
      result = DelegationCliResult.failed(error);
    }
    return writeDelegationResult(result, "json".equals(format));
  }

  private int writeDelegationResult(DelegationCliResult result, boolean json) {
    try {
      var envelope = result.envelope();
      if (json) {
        out(tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsString(envelope));
      } else {
        out(envelope.code() + " | " + envelope.message());
        if (!envelope.data().equals(Map.of()))
          out(dev.mikoto2000.rei.toolcontract.CredentialMask.redact(envelope.data().toString()));
        for (var diagnostic : envelope.diagnostics())
          out(dev.mikoto2000.rei.toolcontract.CredentialMask.redact(diagnostic.toString()));
        for (var action : envelope.actions()) out("Next: " + action);
      }
      return result.exitCode();
    } finally {
      output().flush();
    }
  }

  @FunctionalInterface
  private interface LocalDelegation {
    SubAgentResult run(String role, String task, String context);
  }

  private record OwnerSelection(String session, java.nio.file.Path root, String project) {}

  /** 補助エージェントへの委譲に関する設定実行を処理する。 */
  @org.springframework.beans.factory.annotation.Autowired
  public void configureExecution(
      SubAgentRunner runner, dev.mikoto2000.rei.core.project.ProjectService projects) {
    this.runLocal = runner == null ? null : runner::run;
    this.runExternal = (request, selection) -> RunCommand.runExternal(runner, request, selection);
    this.selectedOwner = () -> RunCommand.selectedOwner(projects);
  }

  dev.mikoto2000.rei.tooldelivery.ReadingRun manualDelegationOwner() {
    if (selectedOwner == null) throw new DelegationProblem(Code.MANUAL_SHELL_OWNER_REQUIRED);

    OwnerSelection selection;
    try {
      selection = selectedOwner.get();
    } catch (IllegalArgumentException unavailable) {
      throw new DelegationProblem(Code.MANUAL_SHELL_OWNER_REQUIRED);
    }
    return SubAgentRunner.shellDelegationOwner(
        java.util.UUID.randomUUID().toString(),
        selection.session(),
        selection.root(),
        selection.project());
  }

  private dev.mikoto2000.rei.toolcontract.DelegationAttemptControl attempts;

  @org.springframework.beans.factory.annotation.Autowired(required = false)
  public void configureAttempts(dev.mikoto2000.rei.toolcontract.DelegationAttemptControl attempts) {
    this.attempts = attempts;
  }

  Object profileStatus(String id) {
    var status = administration().status(id);
    if (fixedPlans == null
        || !java.util.Set.of("plan-http", "codex-app-server", "codex-cli", "claude-code", "copilot")
            .contains(status.getOrDefault("backend", ""))) return status;
    return fixedPlans.status(status);
  }

  Object pruneSnapshots() {
    if (attempts == null) throw new DelegationProblem(Code.DELEGATION_UNAVAILABLE);
    return Map.of("removed", attempts.prune(manualDelegationOwner()));
  }

  Object attempt(
      String id, dev.mikoto2000.rei.toolcontract.DelegationAttemptControl.Action action) {
    if (attempts == null) throw new DelegationProblem(Code.DELEGATION_UNAVAILABLE);
    return attempts.apply(manualDelegationOwner(), id, action);
  }

  /** ターミナルへの表示先。 */
  private CommandOutput shellOutput;

  /** 仕様。 */
  @Spec CommandSpec spec;

  /** 補助エージェントへの委譲を利用するため、指定を補って共通の初期化へ引き渡す。 */
  public SubAgentCommand() {
    this(null, null, null);
  }

  /** 指定された値や利用先を使って、SubAgentCommandを初期化する。 */
  @org.springframework.beans.factory.annotation.Autowired
  public SubAgentCommand(
      SubAgentRegistry registry, SubAgentDefinitionLoader loader, SubAgentToolPolicy policy) {
    this.registry = registry;
    this.loader = loader;
    this.policy = policy;
  }

  /** サブエージェントの定義を管理しますを行う。 */
  public Integer call() {
    if (administration != null) {
      return delegationOutput(() -> {
        var local = administration.agentRoutes();
        return Map.of(
            "delegation",
            local,
            "legacy",
            registry.list().stream()
                .map(SubAgentDefinition::id)
                .filter(id -> !local.containsKey(id))
                .toList());
      });
    }
    return execute(() -> {
      if (registry.list().isEmpty()) out("SubAgents: none");
      for (var d : registry.list()) out(d.id() + " | " + d.name() + " | " + d.description());
    });
  }

  /**
   * 利用者へ結果を案内するターミナルの出力先を設定する。
   *
   * <p>Keep JLine's encoding even when picocli rebinds the shared command's @Spec.
   */
  public void setShellOutput(java.io.PrintWriter output) {
    this.shellOutput = CommandOutput.from(output);
  }

  /** 補助エージェントへの委譲で用いるレポートを返す。 */
  private String report(java.util.function.Consumer<SubAgentCommand> action) {
    var text = new java.io.StringWriter();
    var command = new SubAgentCommand(registry, loader, policy);
    command.setShellOutput(new java.io.PrintWriter(text, true));
    action.accept(command);
    return text.toString();
  }

  /** 利用者が内容を確認できるよう、一覧を表示する。 */
  public String renderList() {
    return report(SubAgentCommand::call);
  }

  /** 利用者が内容を確認できるよう、表示を表示する。 */
  public String renderShow(String id) {
    return report(parent -> {
      var command = new ShowCommand();
      command.parent = parent;
      command.id = id;
      command.call();
    });
  }

  /** 利用者が内容を確認できるよう、再読み込みを表示する。 */
  public String renderReload() {
    return report(parent -> {
      var command = new ReloadCommand();
      command.parent = parent;
      command.call();
    });
  }

  /** 利用者が内容を確認できるよう、検証を表示する。 */
  public String renderValidate(Path file) {
    return report(parent -> {
      var command = new ValidateCommand();
      command.parent = parent;
      command.file = file;
      command.call();
    });
  }

  /** 利用者が内容を確認できるよう、初期化を表示する。 */
  public String renderInitialize(String id) {
    return report(parent -> {
      var command = new InitCommand();
      command.parent = parent;
      command.id = id;
      command.call();
    });
  }

  /** 補助エージェントへの委譲で用いる出力を返す。 */
  private CommandOutput output() {
    return shellOutput == null ? CommandOutput.from(spec.commandLine().getOut()) : shellOutput;
  }

  /** 補助エージェントへの委譲に関する出力先を処理する。 */
  private void out(String text) {
    output().println(text);
  }

  /** 要求された処理を実行する。 */
  private int execute(Action action) {
    try {
      if (registry == null) throw new IllegalArgumentException("SubAgent runtime unavailable");
      action.run();
      return 0;
    } catch (java.io.IOException | RuntimeException e) {
      out("[error] " + dev.mikoto2000.rei.event.FailureMessages.describe(e));
      return 2;
    } finally {
      output().flush();
    }
  }

  /** 補助エージェントへの委譲に必要な操作を扱う。 */
  @FunctionalInterface
  private interface Action {
    /** 補助エージェントへの委譲の操作を実行する。 */
    void run() throws java.io.IOException;
  }

  /** 補助エージェントへの委譲のうち、実行の操作を利用者コマンドとして受け付ける。 */
  @Command(
      name = "run",
      description = "Run a role manually; chatgpt-plan consumes ChatGPT plan usage")
  public static class RunCommand implements Callable<Integer> {
    private static OwnerSelection selectedOwner(
        dev.mikoto2000.rei.core.project.ProjectService projects) {
      projects.currentContext();
      synchronized (projects.currentClient()) {
        var project = projects.currentContext();
        var session = projects.currentSessionId();
        if (session == null)
          throw new IllegalArgumentException("Select a Session before external delegation");
        return new OwnerSelection(session, project.root(), project.id());
      }
    }

    private static ChatGptSubAgentBackend.Receipt runExternal(
        SubAgentRunner runner, ChatGptSubAgentBackend.Request request, OwnerSelection selection) {
      var owner =
          new dev.mikoto2000.rei.core.chat.AgentRunContext(
              java.util.UUID.randomUUID().toString(),
              selection.session(),
              selection.root(),
              selection.project());
      return runner.runManualBackend(request, owner, true, null);
    }

    /** 親。 */
    @ParentCommand SubAgentCommand parent;

    /** 役割。 */
    @Parameters(index = "0", arity = "0..1")
    String role;

    @Option(names = "--plan")
    String approvedPlan;

    /** バックエンド。 */
    @Option(names = "--backend", defaultValue = "local")
    String backend;

    /** モデル。 */
    @Option(names = "--model")
    String model;

    @Option(names = "--profile")
    String profile;

    /** アカウント。 */
    @Option(names = "--account", defaultValue = "default")
    String account;

    /** タスク。 */
    @Option(names = "--task")
    String task;

    /** 取得元一覧。 */
    @Option(names = "--source")
    java.util.List<String> sources = new java.util.ArrayList<>();

    /** 期待する内容。 */
    @Option(names = "--expected-result")
    String expected;

    /** 文脈。 */
    @Option(names = "--context")
    String context;

    /** 補助エージェントへの委譲の要求を実行し、呼び出し元へ結果を返す。 */
    public Integer call() {
      if (approvedPlan != null || role == null || task == null) {
        return parent.delegationOutput(() -> {
          if (approvedPlan == null
              || role != null
              || task != null
              || profile != null
              || model != null
              || !"local".equals(backend)
              || !"default".equals(account)
              || !sources.isEmpty()
              || expected != null
              || context != null) throw new DelegationProblem(Code.INVALID_ARGUMENTS);
          return parent.fixedPlans().execute(parent.manualDelegationOwner(), approvedPlan);
        });
      }
      if (profile != null
          || "local".equals(backend)
              && parent.administration != null
              && parent.administration.owns(role)) {
        return parent.delegationOutput(() -> {
          if (!"local".equals(backend)
              || !"default".equals(account)
              || !sources.isEmpty()
              || expected != null
              || context != null) throw new DelegationProblem(Code.LOCAL_OPTIONS_CONFLICT);
          return parent
              .administration()
              .run(role, task, profile, model, parent.manualDelegationOwner());
        });
      }
      return parent.execute(() -> {
        if (parent.runLocal == null)
          throw new IllegalArgumentException("SubAgent runtime unavailable");
        if (backend.equals("local")) {
          if (model != null)
            throw new IllegalArgumentException(
                "Local model is selected by the existing role definition");
          var result = parent.runLocal.run(role, task, context);
          parent.out(
              result.status()
                  + " | "
                  + dev.mikoto2000.rei.event.CredentialRedactor.redact(result.output()));
          if (result.status() != SubAgentResult.Status.COMPLETED)
            throw new IllegalArgumentException("SubAgent did not complete");
          return;
        }
        if (!java.util.Set.of("chatgpt-plan", "codex-app-server").contains(backend)
            || model == null
            || expected == null
            || context != null)
          throw new IllegalArgumentException(
              "External backend requires --model and --expected-result; material is supplied by --source");
        var selection = parent.selectedOwner.get();
        var request =
            new ChatGptSubAgentBackend.Request(
                role, backend, model, account, task, sources, expected);
        var receipt = parent.runExternal.apply(request, selection);
        parent.out(
            "ChatGPT plan usage | "
                + receipt.backendId()
                + " | "
                + receipt.requestId()
                + " | "
                + receipt.state()
                + " | tokens="
                + receipt.totalTokens()
                + " | error="
                + receipt.error());
        if (!receipt.result().output().isBlank())
          parent.out(dev.mikoto2000.rei.event.CredentialRedactor.redact(receipt.result().output()));
        if (receipt.state() != ChatGptSubAgentBackend.State.COMPLETED)
          throw new IllegalArgumentException(
              "SubAgent did not complete; inspect Run status before retrying");
      });
    }
  }

  /** 補助エージェントへの委譲のうち、一覧の操作を利用者コマンドとして受け付ける。 */
  @Command(name = "list", description = "登録済み SubAgent を一覧表示します")
  public static class ListCommand implements Callable<Integer> {
    /** 親。 */
    @ParentCommand SubAgentCommand parent;

    /** 補助エージェントへの委譲の要求を実行し、呼び出し元へ結果を返す。 */
    public Integer call() {
      return parent.call();
    }
  }

  private static SubAgentCommand requireParent(SubAgentCommand command) {
    if (command == null) throw new IllegalStateException("Missing parent command");
    return command;
  }

  /** 補助エージェントへの委譲のうち、表示の操作を利用者コマンドとして受け付ける。 */
  @Command(name = "show", description = "指定 SubAgent の設定と利用可能なツールを表示します")
  public static class ShowCommand implements Callable<Integer> {
    /** 親。 */
    @ParentCommand SubAgentCommand parent;

    /** 識別子。 */
    @Parameters(index = "0")
    String id;

    /** 補助エージェントへの委譲の要求を実行し、呼び出し元へ結果を返す。 */
    public Integer call() {
      var root = requireParent(parent);
      if (root.administration != null && root.administration.owns(id))
        return root.delegationOutput(() -> root.administration().definitions("agents", id));
      return root.execute(() -> {
        var command = root;
        var d =
            command
                .registry
                .findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Unknown SubAgent: " + id));
        command.out(
            "id: "
                + d.id()
                + "\nname: "
                + d.name()
                + "\ndescription: "
                + d.description()
                + "\nrequested tools: "
                + d.requestedTools()
                + "\neffective tools: "
                + command.policy.effectiveTools(d.requestedTools())
                + "\nmodel: "
                + (d.model() == null ? "(current chat model)" : d.model())
                + "\nmaxSteps: "
                + d.maxSteps()
                + "\ntimeout: "
                + d.timeout()
                + "\nresultSchema: "
                + (d.resultSchema() == null ? "(envelope only)" : "compiled")
                + "\nsource config file: "
                + d.source());
      });
    }
  }

  /** 補助エージェントへの委譲のうち、再読み込みの操作を利用者コマンドとして受け付ける。 */
  @Command(name = "reload", description = "SubAgent の設定ファイルを再読み込みします")
  public static class ReloadCommand implements Callable<Integer> {
    /** 親。 */
    @ParentCommand SubAgentCommand parent;

    /** 補助エージェントへの委譲の要求を実行し、呼び出し元へ結果を返す。 */
    public Integer call() {
      return requireParent(parent)
          .execute(() -> {
            var command = requireParent(parent);
            var errors = command.registry.reload();
            if (!errors.isEmpty()) throw new IllegalArgumentException(String.join("\n", errors));
            command.out("SubAgents reloaded: " + command.registry.list().size());
          });
    }
  }

  /** 補助エージェントへの委譲のうち、検証の操作を利用者コマンドとして受け付ける。 */
  @Command(name = "validate", description = "指定した SubAgent 設定ファイルを検証します")
  public static class ValidateCommand implements Callable<Integer> {
    /** 親。 */
    @ParentCommand SubAgentCommand parent;

    /** ファイル。 */
    @Parameters(index = "0")
    Path file;

    /** 補助エージェントへの委譲の要求を実行し、呼び出し元へ結果を返す。 */
    public Integer call() {
      return requireParent(parent)
          .execute(() -> {
            var command = requireParent(parent);
            var d = command.loader.load(file);
            command.out(
                "valid: "
                    + d.id()
                    + "\nprompt: valid\nmaxSteps: "
                    + d.maxSteps()
                    + "\ntimeout: "
                    + d.timeout());
            for (String tool : d.requestedTools()) command.out(tool + ": allowed");
          });
    }
  }

  /** 補助エージェントへの委譲のうち、初期化の操作を利用者コマンドとして受け付ける。 */
  @Command(name = "init", description = "指定 ID の SubAgent 設定ファイルの雛形を作成します")
  public static class InitCommand implements Callable<Integer> {
    /** 親。 */
    @ParentCommand SubAgentCommand parent;

    /** 識別子。 */
    @Parameters(index = "0")
    String id;

    /** 補助エージェントへの委譲の要求を実行し、呼び出し元へ結果を返す。 */
    public Integer call() {
      return requireParent(parent)
          .execute(() -> {
            var command = requireParent(parent);
            if (id == null || !id.matches("[a-z][a-z0-9-]{0,63}"))
              throw new IllegalArgumentException("id: expected [a-z][a-z0-9-]{0,63}");
            Path directory = command.registry.directory();
            Files.createDirectories(directory);
            Path target = directory.resolve(id + ".yaml").normalize();
            if (!directory.equals(target.getParent()))
              throw new IllegalArgumentException("id: invalid path");
            Files.writeString(
                target,
                "id: "
                    + id
                    + "\nname: "
                    + id
                    + """

                    description: TODO
                    systemPrompt: |
                      TODO
                    tools: []
                    maxSteps: 10
                    timeout:\s\
                    """
                    + (id.equals("reviewer") ? "30m" : "120s")
                    + "\n",
                StandardOpenOption.CREATE_NEW);
            command.out("Created: " + target + " (edit, validate, then reload)");
          });
    }
  }
}
