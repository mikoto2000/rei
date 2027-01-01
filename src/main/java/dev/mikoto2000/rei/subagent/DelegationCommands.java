package dev.mikoto2000.rei.subagent;

import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import dev.mikoto2000.rei.toolcontract.DelegationProblem.Code;
import java.util.Map;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.ParentCommand;

/** Shell adapters for the explicitly authorized Local delegation application service. */
public final class DelegationCommands {
  private DelegationCommands() {}

  abstract static class RootAction implements Callable<Integer> {
    @ParentCommand SubAgentCommand root;
  }

  @Command(
      name = "wizard",
      description = "Open the manual delegation wizard in an interactive Shell")
  public static final class Wizard extends RootAction {
    @Override
    public Integer call() {
      return root.delegationOutput(() -> {
        throw new DelegationProblem(Code.WIZARD_INTERACTIVE_REQUIRED);
      });
    }
  }

  abstract static class Definitions extends RootAction {
    @Parameters(index = "0", arity = "0..1")
    String id;

    abstract String kind();

    @Override
    public Integer call() {
      return root.delegationOutput(() -> root.administration().definitions(kind(), id));
    }
  }

  @Command(name = "activation", description = "Show an owned durable parent activation or receipt")
  public static final class Activation extends RootAction {
    @Parameters(index = "0")
    String action;

    @Parameters(index = "1")
    String id;

    @Override
    public Integer call() {
      return root.delegationOutput(() -> {
        if (!"show".equals(action)) throw new DelegationProblem(Code.INVALID_INPUT);
        return root.fixedPlans().activation(root.manualDelegationOwner(), id);
      });
    }
  }

  @Command(name = "roles", description = "Show delegation roles")
  public static final class Roles extends Definitions {
    @Override
    String kind() {
      return "roles";
    }
  }

  @Command(name = "profiles", description = "Show delegation profiles")
  public static final class Profiles extends Definitions {
    @Override
    String kind() {
      return "profiles";
    }
  }

  @Command(name = "policies", description = "Show delegation policies")
  public static final class Policies extends Definitions {
    @Override
    String kind() {
      return "policies";
    }
  }

  @Command(name = "backends", description = "List installed delegation backends")
  public static final class Backends extends RootAction {
    @Override
    public Integer call() {
      return root.delegationOutput(() -> root.administration().types());
    }
  }

  @Command(
      name = "budget",
      description = "Inspect usage and exposure or propose a human-approved recovery allowance")
  public static final class Budget extends RootAction {
    @Parameters(index = "0")
    String action;

    @Parameters(index = "1")
    String attempt;

    @Option(names = "--limit")
    Integer limit;

    @Option(names = "--unit")
    String unit;

    @Option(names = "--until")
    java.time.Instant until;

    @Option(names = "--reason")
    String reason;

    public Integer call() {
      return root.delegationOutput(() ->
          root.fixedPlans()
              .budget(root.manualDelegationOwner(), action, attempt, limit, unit, until, reason));
    }
  }

  @Command(name = "safety", description = "Show, disable or re-enable managed Plan HTTP scopes")
  public static final class Safety extends RootAction {
    @Parameters(index = "0")
    String action;

    @Parameters(index = "1", arity = "0..1")
    String scope;

    @Parameters(index = "2", arity = "0..1")
    String id;

    @Option(names = "--expect")
    String revision;

    @Override
    public Integer call() {
      return root.delegationOutput(() ->
          root.fixedPlans().safety(root.manualDelegationOwner(), action, scope, id, revision));
    }
  }

  @Command(name = "grant", description = "Manage scoped standing Plan grants")
  public static final class Grants extends RootAction {
    @Parameters(index = "0")
    String action;

    @Parameters(index = "1", arity = "0..1")
    String id;

    @Option(names = "--expect")
    String revision;

    @Option(names = "--kind")
    String kind;

    @Option(names = "--purpose")
    String purpose;

    @Option(names = "--reason")
    String reason;

    @Option(names = "--serial")
    Long serial;

    @Option(names = "--grant-revision")
    Long version;

    @Option(names = "--review")
    String review;

    @Option(names = "--activation")
    String activation;

    @Option(names = "--limit")
    Integer limit;

    public Integer call() {
      return root.delegationOutput(() -> {
        if (!java.util.Set.of(
                    "list", "apply", "revoke", "review", "compare", "limit", "split", "merge")
                .contains(action)
            || ("list".equals(action) != (id == null)))
          throw new DelegationProblem(Code.INVALID_ARGUMENTS);
        return root.fixedPlans()
            .manageGrants(
                root.manualDelegationOwner(),
                action,
                id,
                new dev.mikoto2000.rei.toolcontract.FixedPlanShell.GrantChange(
                    revision, kind, purpose, reason, serial, version, review, activation, limit));
      });
    }
  }

  @Command(
      name = "attempt",
      description = "Inspect and fence an owned Plan attempt",
      subcommands = {
        ShowAttempt.class,
        StopAttempt.class,
        ReconcileAttempt.class,
        RunAgain.class,
        Disclosure.class
      })
  public static final class Attempt extends RootAction {
    public Integer call() {
      return root.delegationOutput(() -> {
        throw new DelegationProblem(Code.INVALID_ARGUMENTS);
      });
    }
  }

  @Command(
      name = "disclosure",
      description = "Read the protected task, instructions and manifest, or one frozen source")
  public static final class Disclosure implements Callable<Integer> {
    @ParentCommand Attempt group;

    @Parameters(index = "0")
    String attempt;

    @Option(names = "--source")
    String source;

    public Integer call() {
      return group.root.delegationOutput(() ->
          group.root.fixedPlans().disclosure(group.root.manualDelegationOwner(), attempt, source));
    }
  }

  abstract static class AttemptAction implements Callable<Integer> {
    @ParentCommand Attempt group;

    @Parameters(index = "0")
    String id;

    abstract dev.mikoto2000.rei.toolcontract.DelegationAttemptControl.Action action();

    public Integer call() {
      return group.root.delegationOutput(() -> group.root.attempt(id, action()));
    }
  }

  @Command(name = "show", description = "Show saved operations and observed usage")
  public static final class ShowAttempt extends AttemptAction {
    @Override
    dev.mikoto2000.rei.toolcontract.DelegationAttemptControl.Action action() {
      return dev.mikoto2000.rei.toolcontract.DelegationAttemptControl.Action.SHOW;
    }
  }

  @Command(name = "stop", description = "Fence dispatch and result adoption")
  public static final class StopAttempt extends AttemptAction {
    @Override
    dev.mikoto2000.rei.toolcontract.DelegationAttemptControl.Action action() {
      return dev.mikoto2000.rei.toolcontract.DelegationAttemptControl.Action.STOP;
    }
  }

  @Command(name = "reconcile", description = "Reconcile the local ledger without resending")
  public static final class ReconcileAttempt extends AttemptAction {
    @Override
    dev.mikoto2000.rei.toolcontract.DelegationAttemptControl.Action action() {
      return dev.mikoto2000.rei.toolcontract.DelegationAttemptControl.Action.RECONCILE;
    }
  }

  @Command(
      name = "run-again",
      description = "Propose an independent human-approved execution after reconciliation")
  public static final class RunAgain implements Callable<Integer> {
    @ParentCommand Attempt group;

    @Parameters(index = "0")
    String id;

    public Integer call() {
      return group.root.delegationOutput(
          () -> group.root.fixedPlans().runAgain(group.root.manualDelegationOwner(), id));
    }
  }

  @Command(name = "plan", description = "Preview a Local delegation without executing")
  public static final class Plan extends RootAction {
    @Parameters(index = "0")
    String id;

    @Option(names = "--task", required = true)
    String task;

    @Option(names = "--profile")
    String profile;

    @Option(names = "--model")
    String model;

    @Option(names = "--expected-result")
    String expectedResult;

    @Option(names = "--source")
    java.util.List<String> sources = new java.util.ArrayList<>();

    @Override
    public Integer call() {
      return root.delegationOutput(() -> {
        if (sources.isEmpty()) {
          if (expectedResult != null) throw new DelegationProblem(Code.INVALID_ARGUMENTS);
          return root.administration().plan(id, task, profile, model);
        }
        if (model != null) throw new DelegationProblem(Code.MODEL_DENIED);
        return root.fixedPlans()
            .prepare(root.manualDelegationOwner(), id, task, profile, sources, expectedResult);
      });
    }
  }

  @Command(
      name = "config",
      description = "Manage v1 delegation YAML and Local profile controls",
      subcommands = {
        Init.class,
        Validate.class,
        Reload.class,
        DisableProfile.class,
        PruneSnapshots.class,
        EnableProfile.class
      })
  public static final class Config extends RootAction {
    @Override
    public Integer call() {
      return root.delegationOutput(
          () -> "Use config init, validate, reload, disable-profile or enable-profile");
    }
  }

  abstract static class ConfigAction implements Callable<Integer> {
    @ParentCommand Config group;
  }

  @Command(name = "init", description = "Write a disabled v1 YAML template to standard output")
  public static final class Init extends ConfigAction {
    @Parameters(index = "0")
    String kind;

    @Parameters(index = "1")
    String id;

    @Option(names = "--type", defaultValue = "rei")
    String type;

    @Option(names = "--connection")
    String connection;

    @Option(names = "--account")
    String account;

    @Override
    public Integer call() {
      return group.root.delegationOutput(() -> {
        if (java.util.Set.of("copilot", "codex-app-server", "codex-cli", "claude-code")
                .contains(type)
            && "profile".equals(kind)
            && connection == null)
          return group
              .root
              .administration()
              .planProfileTemplate(id, account)
              .replace(
                  "type: plan-http",
                  "type: " + type + "\n    settings: {environment-ref: replace-environment}")
              .replace(
                  "method: plan-registration",
                  java.util.Set.of("copilot", "claude-code").contains(type)
                      ? "method: credential-ref"
                      : "method: plan-registration");
        if ("plan-http".equals(type) && "profile".equals(kind) && connection == null)
          return group.root.administration().planProfileTemplate(id, account);
        if (account != null) throw new DelegationProblem(Code.INVALID_ARGUMENTS);
        if (!"rei".equals(type)) throw new DelegationProblem(Code.BACKEND_UNSUPPORTED);
        return group.root.administration().template(kind, id, connection);
      });
    }
  }

  @Command(
      name = "prune-snapshots",
      description = "Remove old unreferenced material from the selected settled session")
  public static final class PruneSnapshots extends ConfigAction {
    public Integer call() {
      return group.root.delegationOutput(group.root::pruneSnapshots);
    }
  }

  @Command(name = "validate", description = "Validate v1 YAML without runtime I/O")
  public static final class Validate extends ConfigAction {
    @Override
    public Integer call() {
      return group.root.delegationOutput(() -> group.root.administration().validate());
    }
  }

  @Command(
      name = "reload",
      description = "Replace the effective snapshot only after complete validation")
  public static final class Reload extends ConfigAction {
    @Override
    public Integer call() {
      return group.root.delegationOutput(() -> group.root.administration().reload());
    }
  }

  abstract static class ProfileControl extends ConfigAction {
    @Parameters(index = "0")
    String id;

    abstract boolean deny();

    @Override
    public Integer call() {
      return group.root.delegationOutput(() -> {
        group.root.administration().denyProfile(id, deny());
        return Map.of("profile", id, "denied", deny());
      });
    }
  }

  @Command(name = "disable-profile", description = "Persist an independent Local profile denial")
  public static final class DisableProfile extends ProfileControl {
    @Override
    boolean deny() {
      return true;
    }
  }

  @Command(name = "enable-profile", description = "Remove an independent Local profile denial")
  public static final class EnableProfile extends ProfileControl {
    @Override
    boolean deny() {
      return false;
    }
  }

  @Command(
      name = "backend",
      description = "Inspect Local profiles and model metadata",
      subcommands = {Models.class, Status.class, Route.class})
  public static final class Backend extends RootAction {
    @Override
    public Integer call() {
      return root.delegationOutput(() -> root.administration().types());
    }
  }

  @Command(name = "models", description = "List metadata from one Local connection")
  public static final class Models implements Callable<Integer> {
    @ParentCommand Backend group;

    @Parameters(index = "0", arity = "0..1")
    String profile;

    @Option(names = "--type")
    String type;

    @Option(names = "--connection")
    String connection;

    @Option(names = "--account")
    String account;

    @Option(names = "--environment")
    String environment;

    @Option(names = "--refresh")
    boolean refresh;

    @Option(names = "--offline")
    boolean offline;

    @Override
    public Integer call() {
      return group.root.delegationOutput(() -> {
        if ("copilot".equals(type)) {
          if (profile != null || connection != null)
            throw new DelegationProblem(Code.MODEL_TARGET_CONFLICT);
          return group.root.administration().copilotModels(environment, account, refresh, offline);
        }
        if ("codex-app-server".equals(type) || environment != null) {
          if (!"codex-app-server".equals(type) || profile != null || connection != null)
            throw new DelegationProblem(Code.MODEL_TARGET_CONFLICT);
          return group.root.fixedPlans().appModels(environment, account, refresh, offline);
        }
        return group
            .root
            .administration()
            .models(profile, type, connection, account, refresh, offline);
      });
    }
  }

  @Command(
      name = "route",
      description = "Activate an attested new account, suspend admissions or drain to legacy")
  public static final class Route implements Callable<Integer> {
    @ParentCommand Backend group;

    @Parameters(index = "0")
    String action;

    @Parameters(index = "1")
    String profile;

    public Integer call() {
      return group.root.delegationOutput(() -> {
        if (!java.util.Set.of("activate", "suspend", "rollback").contains(action))
          throw new DelegationProblem(Code.INVALID_ARGUMENTS);
        return group.root.fixedPlans().route(group.root.manualDelegationOwner(), action, profile);
      });
    }
  }

  @Command(name = "status", description = "Inspect a profile without probing its Runtime")
  public static final class Status implements Callable<Integer> {
    @ParentCommand Backend group;

    @Parameters(index = "0")
    String profile;

    @Override
    public Integer call() {
      return group.root.delegationOutput(() -> group.root.profileStatus(profile));
    }
  }
}
