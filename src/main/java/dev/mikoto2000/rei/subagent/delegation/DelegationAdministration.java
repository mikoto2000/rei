package dev.mikoto2000.rei.subagent.delegation;

import dev.mikoto2000.rei.modeloptions.LocalDelegationModels;
import dev.mikoto2000.rei.subagent.SubAgentRunner;
import dev.mikoto2000.rei.toolcontract.CredentialMask;
import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import dev.mikoto2000.rei.toolcontract.DelegationProblem.Code;
import dev.mikoto2000.rei.tooldelivery.ReadingRun;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.function.BiFunction;

/** Management and explicit human-shell admission; no parent-tool or remote web execution entry. */
public final class DelegationAdministration {
  private static final Duration CACHE_TTL = Duration.ofMinutes(5);

  public record Catalog(
      String state,
      String source,
      String connection,
      Instant fetchedAt,
      boolean stale,
      List<String> models) {
    public Catalog {
      models = List.copyOf(models);
    }
  }

  public record Result(
      DelegationService.Summary plan,
      String runId,
      String state,
      String observedModel,
      String resultStatus,
      String output) {}

  private record Cached(Instant fetchedAt, List<String> models) {
    Cached {
      models = List.copyOf(models);
    }
  }

  private final DelegationConfiguration config;
  private final DelegationService executor;
  private final BackendRegistry backends;
  private final BiFunction<String, String, LocalDelegationModels.Bound> connections;
  private final Clock clock;
  private dev.mikoto2000.rei.modeloptions.PlanDelegationCatalog planCatalog;
  private dev.mikoto2000.rei.modeloptions.CopilotDelegationCatalog copilotCatalog;

  @org.springframework.beans.factory.annotation.Autowired(required = false)
  void configureCopilotCatalog(dev.mikoto2000.rei.modeloptions.CopilotDelegationCatalog catalog) {
    copilotCatalog = catalog;
  }

  public Catalog copilotModels(
      String environment, String account, boolean refresh, boolean offline) {
    if (environment == null || account == null)
      throw new DelegationProblem(Code.MODEL_TARGET_REQUIRED);
    if (copilotCatalog == null) throw new DelegationProblem(Code.DISABLED);
    var models = copilotCatalog.models(environment, account, refresh, offline);
    return new Catalog(
        models.state(),
        models.source(),
        environment,
        models.fetchedAt(),
        models.stale(),
        models.ids());
  }

  @org.springframework.beans.factory.annotation.Autowired(required = false)
  void configurePlanCatalog(dev.mikoto2000.rei.modeloptions.PlanDelegationCatalog catalog) {
    this.planCatalog = catalog;
  }

  private final Map<String, Cached> catalogs = new ConcurrentHashMap<>();
  private final java.util.Set<String> runningPolicies = ConcurrentHashMap.newKeySet();

  DelegationAdministration(
      DelegationConfiguration config,
      DelegationService executor,
      BackendRegistry backends,
      BiFunction<String, String, LocalDelegationModels.Bound> connections,
      Clock clock) {
    this(config, executor, backends, connections, clock, null);
  }

  DelegationAdministration(
      DelegationConfiguration config,
      DelegationService executor,
      BackendRegistry backends,
      BiFunction<String, String, LocalDelegationModels.Bound> connections,
      Clock clock,
      dev.mikoto2000.rei.modeloptions.PlanDelegationCatalog planCatalog) {
    this.planCatalog = planCatalog;
    this.config = config;
    this.executor = executor;
    this.backends = backends;
    this.connections = connections;
    this.clock = clock;
  }

  public DelegationConfiguration.Report validate() {
    return config.validate();
  }

  public String safetyRevision(boolean enabling) {
    synchronized (config) {
      String revision = config.snapshot().revision();
      if (enabling) {
        var checked = config.validate();
        if (!checked.valid() || !revision.equals(checked.candidateRevision()))
          throw new DelegationProblem(Code.CONFLICT);
      }
      return revision;
    }
  }

  private final Object registration = new Object();
  private dev.mikoto2000.rei.toolcontract.ParentCommands.Authority parents;

  public void registerParentAuthority(
      dev.mikoto2000.rei.toolcontract.ParentCommands.Authority authority) {
    if (Thread.holdsLock(registration)) throw new DelegationProblem(Code.OWNERSHIP_UNAVAILABLE);
    synchronized (registration) {
      if (!authority.installed()
          || (parents != null && parents != authority && parents.installed()))
        throw new DelegationProblem(Code.OWNERSHIP_UNAVAILABLE);
      parents = authority;
    }
  }

  public <T> T changeAuthority(java.util.function.Supplier<T> update) {
    if (Thread.holdsLock(registration)) throw new DelegationProblem(Code.OWNERSHIP_UNAVAILABLE);
    dev.mikoto2000.rei.toolcontract.ParentCommands.Authority bound;
    synchronized (registration) {
      bound = parents;
      if (bound == null || !bound.installed()) return update.get();
    }
    return bound.change(update);
  }

  public DelegationConfiguration.Report reload() {
    return changeAuthority(config::reload);
  }

  public boolean owns(String id) {
    try {
      return config.migratedIds().contains(id);
    } catch (dev.mikoto2000.rei.toolcontract.DelegationProblem unavailable) {
      return true;
    }
  }

  public List<String> agents() {
    return config.migratedIds().stream().sorted().toList();
  }

  public Map<String, String> agentRoutes() {
    var snapshot = config.snapshot();
    var result = new java.util.TreeMap<String, String>();
    for (String id : config.migratedIds()) {
      var agent = snapshot.agents().get(id);
      result.put(
          id, agent == null ? "unavailable" : agent.enabled() ? "delegation-v1" : "disabled");
    }
    return java.util.Collections.unmodifiableMap(result);
  }

  public List<String> types() {
    return backends.types();
  }

  public Object definitions(String kind, String id) {
    var snapshot = config.snapshot();
    if (id == null) {
      return switch (kind) {
        case "roles" -> keys(snapshot.roles());
        case "profiles" -> keys(snapshot.profiles());
        case "policies" -> keys(snapshot.policies());
        default -> throw new DelegationProblem(Code.DEFINITION_KIND_UNKNOWN);
      };
    }
    return switch (kind) {
      case "roles" -> {
        var role = require(snapshot.roles(), id, Code.ROLE_UNKNOWN);
        yield Map.of(
            "id",
            id,
            "name",
            role.definition().name(),
            "tools",
            role.definition().requestedTools(),
            "resultFormat",
            role.textResult() ? "text" : "envelope-json",
            "enabled",
            role.enabled());
      }
      case "profiles" -> require(snapshot.profiles(), id, Code.PROFILE_UNKNOWN);
      case "policies" -> require(snapshot.policies(), id, Code.POLICY_UNKNOWN);
      case "agents" -> requireAgent(snapshot, id);
      default -> throw new DelegationProblem(Code.DEFINITION_KIND_UNKNOWN);
    };
  }

  public DelegationDefinitions.Profile planProfile(String id) {
    var profile = require(config.snapshot().profiles(), id, Code.PROFILE_UNKNOWN);
    if (!profile.fixedExternal()) throw new DelegationProblem(Code.BACKEND_UNSUPPORTED);
    return profile;
  }

  public Map<String, Object> status(String id) {
    var profile = require(config.snapshot().profiles(), id, Code.PROFILE_UNKNOWN);
    if (profile.fixedExternal()) {
      var status = new java.util.LinkedHashMap<String, Object>();
      if (profile.environment() != null) status.put("environment", profile.environment());
      status.putAll(
          Map.of(
              "profile",
              id,
              "backend",
              profile.type(),
              "account",
              profile.account(),
              "model",
              profile.model(),
              "enabled",
              profile.enabled(),
              "authentication",
              "claude-code".equals(profile.type())
                  ? "UNVERIFIED"
                  : "copilot".equals(profile.type())
                      ? (copilotCatalog == null
                          ? "DISABLED"
                          : copilotCatalog.authentication(profile.environment(), profile.account()))
                      : planCatalog != null && planCatalog.registration(profile.account()) != null
                          ? "REGISTERED"
                          : "UNAVAILABLE",
              "billingRoute",
              profile.billingRoute(),
              "billingVerification",
              "UNVERIFIED",
              "dispatch",
              "DISABLED",
              "remoteStop",
              "UNSUPPORTED"));
      return Map.copyOf(status);
    }
    if (!profile.enabled()) throw new DelegationProblem(Code.PROFILE_DISABLED);
    config.requireProfileAllowed(id);
    var pin = connections.apply(profile.connection(), profile.model());
    return Map.of(
        "profile",
        id,
        "connection",
        pin.connection(),
        "state",
        "LOCAL_BINDING_VERIFIED",
        "authentication",
        "none",
        "model",
        pin.selectedModel(),
        "capabilities",
        pin.capabilities(),
        "runtimeFilesystem",
        "none");
  }

  public Catalog models(
      String profileId, String type, String connectionId, boolean refresh, boolean offline) {
    return models(profileId, type, connectionId, null, refresh, offline);
  }

  public Catalog models(
      String profileId,
      String type,
      String connectionId,
      String account,
      boolean refresh,
      boolean offline) {
    if (refresh && offline) throw new DelegationProblem(Code.MODEL_FLAGS_CONFLICT);
    if (account != null && (profileId != null || connectionId != null || !"plan-http".equals(type)))
      throw new DelegationProblem(Code.MODEL_TARGET_CONFLICT);
    if ("plan-http".equals(type) && profileId == null) {
      if (connectionId != null || account == null)
        throw new DelegationProblem(Code.MODEL_TARGET_REQUIRED);
      return planModels(account, refresh, offline);
    }
    if (profileId != null && (type != null || connectionId != null))
      throw new DelegationProblem(Code.MODEL_TARGET_CONFLICT);
    String connection;
    String model;
    if (profileId == null) {
      if (type == null || connectionId == null)
        throw new DelegationProblem(Code.MODEL_TARGET_REQUIRED);
      if (!"rei".equals(type)) throw new DelegationProblem(Code.BACKEND_UNSUPPORTED);
      connection = connectionId;
      model = null;
    } else {
      var profile = require(config.snapshot().profiles(), profileId, Code.PROFILE_UNKNOWN);
      if (!profile.enabled()) throw new DelegationProblem(Code.PROFILE_DISABLED);
      config.requireProfileAllowed(profileId);
      if ("claude-code".equals(profile.type()) && refresh)
        throw new DelegationProblem(Code.CAPABILITY_UNVERIFIED);
      if (java.util.Set.of("codex-cli", "claude-code").contains(profile.type()) && !refresh)
        return new Catalog(
            "UNVERIFIED",
            "CONFIGURED_MODEL",
            profile.environment(),
            null,
            false,
            List.of(profile.model()));
      if ("copilot".equals(profile.type()))
        return copilotModels(profile.environment(), profile.account(), refresh, offline);
      if ("codex-app-server".equals(profile.type()) || "codex-cli".equals(profile.type())) {
        var provider = planModels(profile.account(), refresh, offline);
        return new Catalog(
            provider.state(),
            "PLAN_PROVIDER_" + provider.source(),
            profile.environment(),
            provider.fetchedAt(),
            provider.stale(),
            provider.models().stream().filter(profile.model()::equals).toList());
      }
      if ("plan-http".equals(profile.type()))
        return planModels(profile.account(), refresh, offline);
      connection = profile.connection();
      model = profile.model();
    }
    var pinned = connections.apply(connection, model);
    String key = pinned.fingerprint();
    if (!offline && catalogs.size() >= 256) {
      catalogs.entrySet().removeIf(entry -> !fresh(entry.getValue()));
      if (catalogs.size() >= 256 && !catalogs.containsKey(key))
        catalogs.keySet().stream().findFirst().ifPresent(catalogs::remove);
    }
    var prior = catalogs.get(key);
    if (offline || !refresh && fresh(prior)) return cacheView(connection, prior);
    try {
      var latest =
          catalogs.compute(
              key,
              (ignored, cached) -> {
                if (!refresh && fresh(cached)) return cached;
                if (profileId != null) config.requireProfileAllowed(profileId);
                return new Cached(clock.instant(), pinned.metadata().get());
              });
      return new Catalog(
          latest.models().isEmpty() ? "EMPTY" : "AVAILABLE",
          latest == prior ? "CACHE" : "RUNTIME_METADATA",
          connection,
          latest.fetchedAt(),
          false,
          latest.models());
    } catch (RuntimeException error) {
      var problem = DelegationProblem.find(error);
      if (problem != null) throw new DelegationProblem(problem.code());
      return new Catalog(
          "UNAVAILABLE",
          prior == null ? "NONE" : "CACHE",
          connection,
          prior == null ? null : prior.fetchedAt(),
          prior != null,
          prior == null ? List.of() : prior.models());
    }
  }

  private Catalog planModels(String account, boolean refresh, boolean offline) {
    if (!account.matches("[A-Za-z0-9_-]{1,64}"))
      throw new DelegationProblem(Code.INVALID_ARGUMENTS);
    if (planCatalog == null) throw new DelegationProblem(Code.CAPABILITY_UNVERIFIED);
    try {
      var view = planCatalog.discover(account, refresh, offline);
      return new Catalog(
          view.state(), view.source(), account, view.fetchedAt(), view.stale(), view.models());
    } catch (RuntimeException unavailable) {
      throw new DelegationProblem(Code.UNAVAILABLE);
    }
  }

  private boolean fresh(Cached cached) {
    return cached != null && cached.fetchedAt().plus(CACHE_TTL).isAfter(clock.instant());
  }

  private Catalog cacheView(String connection, Cached prior) {
    if (prior == null) return new Catalog("UNVERIFIED", "NONE", connection, null, false, List.of());
    return new Catalog(
        prior.models().isEmpty() ? "EMPTY" : "AVAILABLE",
        "CACHE",
        connection,
        prior.fetchedAt(),
        !fresh(prior),
        prior.models());
  }

  public void denyProfile(String profileId, boolean deny) {
    changeAuthority(() -> {
      config.setDenied(profileId, deny);
      return null;
    });
    catalogs.clear();
  }

  public record External(
      DelegationDefinitions snapshot,
      DelegationDefinitions.Profile profile,
      DelegationDefinitions.Role role,
      DelegationDefinitions.Policy policy,
      String agent) {}

  public boolean ownsPlanDefault(String id) {
    var snapshot = config.snapshot();
    var agent = snapshot.agents().get(id);
    return agent != null && snapshot.profiles().get(agent.defaultProfile()).fixedExternal();
  }

  public External external(String id, String requestedProfile) {
    var snapshot = config.snapshot();
    var agent = requireAgent(snapshot, id);
    String profileId = requestedProfile == null ? agent.defaultProfile() : requestedProfile;
    config.requireAllowed(id, profileId);
    var profile = snapshot.profiles().get(profileId);
    var role = snapshot.roles().get(agent.role());
    var policy = snapshot.policies().get(agent.policy());
    if (!profile.fixedExternal()
        || policy.sourcePaths().isEmpty()
        || role.textResult()
        || !role.definition().requestedTools().isEmpty()
        || !role.definition().requiredToolCalls().isEmpty()
        || !role.definition().evidenceTools().isEmpty())
      throw new DelegationProblem(Code.CAPABILITY_UNVERIFIED);
    return new External(snapshot, profile, role, policy, id);
  }

  void requireOperation(DelegationDefinitions snapshot, External external) {
    var profile = external.profile();
    if (!snapshot.revision().equals(external.snapshot().revision()))
      throw new DelegationProblem(Code.PROFILE_REVOKED);
    config.requireAllowed(external.agent(), profile.id());
    if (!external.policy().enabled() || !external.role().enabled() || !profile.enabled())
      throw new DelegationProblem(Code.DISABLED);
  }

  public java.util.List<String> configuredGrants() {
    return config.snapshot().policies().values().stream()
        .flatMap(p -> p.grants().keySet().stream())
        .distinct()
        .sorted()
        .toList();
  }

  public boolean grantForProject(String name, String project) {
    return config.snapshot().policies().values().stream()
        .anyMatch(
            p -> p.grants().containsKey(name) && p.grants().get(name).projects().contains(project));
  }

  public String grantEpoch() {
    return config.grantEpoch();
  }

  public External grantTarget(String id) {
    var snapshot = config.snapshot();
    if (snapshot.policies().values().stream().filter(p -> p.grants().containsKey(id)).count() != 1)
      throw new DelegationProblem(Code.INVALID_CONFIGURATION);
    var matches = new java.util.ArrayList<External>();
    for (var agent : snapshot.agents().values()) {
      var policy = snapshot.policies().get(agent.policy());
      var grant = policy.grants().get(id);
      if (grant == null || !grant.agents().contains(agent.id())) continue;
      for (var profile : agent.allowedProfiles())
        if (grant.profiles().contains(profile)) matches.add(external(agent.id(), profile));
    }
    if (matches.size() != 1) throw new DelegationProblem(Code.INVALID_CONFIGURATION);
    return matches.getFirst();
  }

  public void requireExternal(External fixed) {
    config.requireAllowed(fixed.agent(), fixed.profile().id());
    if (!config.snapshot().revision().equals(fixed.snapshot().revision()))
      throw new DelegationProblem(Code.PROFILE_REVOKED);
  }

  public void withExternalFence(External fixed, Runnable action) {
    synchronized (config) {
      requireExternal(fixed);
      action.run();
    }
  }

  public AgentBackend.Run startExternal(
      External fixed,
      String task,
      ReadingRun owner,
      AgentBackend.BackendConfig binding,
      dev.mikoto2000.rei.modeloptions.ModelCallReservation parentBudget) {
    if (parentBudget == null) SubAgentRunner.requireShellDelegationOwner(owner);
    else SubAgentRunner.requireStandingParent(owner);
    requireExternal(fixed);
    var plan =
        executor.plan(
            fixed.snapshot(),
            fixed.agent(),
            task,
            fixed.profile().id(),
            null,
            (profile, model) -> binding);
    String policy = fixed.policy().id();
    if (!runningPolicies.add(policy)) throw new DelegationProblem(Code.POLICY_BUSY);
    try {
      var run =
          executor
              .start(
                  plan,
                  parentBudget == null ? owner : null,
                  parentBudget == null ? null : owner,
                  parentBudget,
                  () -> requireExternal(fixed),
                  ignored -> {})
              .toCompletableFuture()
              .join();
      return new AgentBackend.Run(
          run.result().whenComplete((result, failure) -> runningPolicies.remove(policy)),
          run.cancel(),
          run.observedModel());
    } catch (RuntimeException | Error failure) {
      runningPolicies.remove(policy);
      throw failure;
    }
  }

  String dotRole(String id) {
    return requireAgent(config.snapshot(), id).role();
  }

  public DelegationService.Summary plan(String id, String task, String profile, String model) {
    return prepare(config.snapshot(), id, task, profile, model).summary();
  }

  public record WizardAgent(String id, String role, String name, String revision, Code problem) {}

  public record WizardLocal(
      DelegationService.Summary summary,
      String task,
      String connection,
      String fingerprint,
      int callLimit,
      Duration timeout) {}

  public List<WizardAgent> wizardAgents() {
    var snapshot = config.snapshot();
    return agents().stream()
        .map(id -> {
          var agent = snapshot.agents().get(id);
          if (agent == null)
            return new WizardAgent(
                id, "", id, snapshot.revision(), Code.MIGRATED_AGENT_UNAVAILABLE);
          var role = snapshot.roles().get(agent.role());
          var policy = snapshot.policies().get(agent.policy());
          return new WizardAgent(
              id,
              agent.role(),
              role.definition().name(),
              snapshot.revision(),
              agent.enabled() && role.enabled() && policy.enabled() ? null : Code.DISABLED);
        })
        .toList();
  }

  public List<DelegationDefinitions.Profile> wizardProfiles(WizardAgent target) {
    var snapshot = wizardSnapshot(target);
    return snapshot.profiles().values().stream()
        .sorted(java.util.Comparator.comparing(DelegationDefinitions.Profile::id))
        .toList();
  }

  public void checkWizardProfile(WizardAgent target, String profile) {
    var snapshot = wizardSnapshot(target);
    var agent = requireAgent(snapshot, target.id());
    if (!agent.allowedProfiles().contains(profile))
      throw new DelegationProblem(Code.PROFILE_DENIED);
    config.requireAllowed(target.id(), profile);
  }

  public List<String> wizardOverrides(WizardAgent target, DelegationDefinitions.Profile profile) {
    var agent = requireAgent(wizardSnapshot(target), target.id());
    return agent.modelOverride() ? profile.allowedModels().stream().sorted().toList() : List.of();
  }

  public WizardLocal previewWizardLocal(
      WizardAgent target, String task, String profile, String model) {
    var snapshot = wizardSnapshot(target);
    return wizardLocal(snapshot, prepare(snapshot, target.id(), task, profile, model));
  }

  private DelegationDefinitions wizardSnapshot(WizardAgent target) {
    var snapshot = config.snapshot();
    if (!snapshot.revision().equals(target.revision()))
      throw new DelegationProblem(Code.PROFILE_REVOKED);
    return snapshot;
  }

  private WizardLocal wizardLocal(DelegationDefinitions snapshot, DelegationService.Plan plan) {
    var summary = plan.summary();
    if (!(plan.pinned() instanceof dev.mikoto2000.rei.subagent.LocalAgentBackend.Config local))
      throw new DelegationProblem(Code.BACKEND_UNSUPPORTED);
    var bound = local.connection();
    if (summary.model() == null
        || summary.model().isBlank()
        || dev.mikoto2000.rei.modeloptions.LlmModelName.UNKNOWN.equals(summary.model())
        || bound.fingerprint() == null)
      throw new DelegationProblem(
          Code.CAPABILITY_UNVERIFIED, DelegationProblem.Reason.MODEL_UNAVAILABLE);
    var profile = snapshot.profiles().get(summary.profile());
    if (profile.model() != null || summary.requestedModel() != null) {
      var defaultModel = connections.apply(profile.connection(), null);
      if (!summary.model().equals(defaultModel.selectedModel())) {
        var configured = connections.apply(profile.connection(), profile.model());
        var cached = catalogs.get(configured.fingerprint());
        if (!fresh(cached) || !cached.models().contains(summary.model()))
          throw new DelegationProblem(
              Code.CAPABILITY_UNVERIFIED, DelegationProblem.Reason.MODEL_UNAVAILABLE);
      }
    }
    var limits = plan.definition();
    return new WizardLocal(
        summary,
        plan.task(),
        bound.connection(),
        bound.fingerprint(),
        limits.maxSteps(),
        limits.timeout());
  }

  public Result runWizardLocal(WizardLocal reviewed, ReadingRun owner) {
    SubAgentRunner.requireShellDelegationOwner(owner);
    var expected = reviewed.summary();
    var snapshot = config.snapshot();
    if (!snapshot.revision().equals(expected.revision()))
      throw new DelegationProblem(Code.PROFILE_REVOKED);
    var plan =
        prepare(
            snapshot,
            expected.agent(),
            reviewed.task(),
            expected.profile(),
            expected.requestedModel());
    if (!reviewed.equals(wizardLocal(snapshot, plan)))
      throw new DelegationProblem(Code.PROFILE_REVOKED);
    if (Thread.currentThread().isInterrupted()) throw new DelegationProblem(Code.CANCEL_REQUESTED);
    return run(plan, snapshot, owner);
  }

  /**
   * Explicit v1 Local only. The host must attest single, nonblocking subscription without retries.
   */
  public record ImplementationBinding(
      String agent,
      String revision,
      String role,
      String profile,
      String policy,
      String evaluationRule,
      String model,
      String fingerprint) {}

  public ImplementationBinding implementationBinding(String id) {
    var snapshot = config.snapshot();
    return binding(snapshot, id, prepare(snapshot, id, "Fixed document", null, null));
  }

  private static ImplementationBinding binding(
      DelegationDefinitions snapshot, String id, DelegationService.Plan plan) {
    var summary = plan.summary();
    var agent = snapshot.agents().get(id);
    var policy = snapshot.policies().get(agent.policy());
    var profile = snapshot.profiles().get(summary.profile());
    if (!(plan.pinned() instanceof dev.mikoto2000.rei.subagent.LocalAgentBackend.Config local)
        || !"rei".equals(summary.backend())
        || !summary.tools().isEmpty()
        || policy.filesystem() != DelegationDefinitions.DirectFilesystem.NONE
        || !policy.tools().isEmpty()
        || !local.capabilities().contains("parent-model-proof")
        || !local.capabilities().contains("parent-single-subscription")
        || local.connection().fingerprint() == null
        || profile.model() == null
        || !profile.model().equals(summary.model()))
      throw new DelegationProblem(Code.CAPABILITY_UNVERIFIED);
    return new ImplementationBinding(
        id,
        snapshot.revision(),
        agent.role(),
        summary.profile(),
        agent.policy(),
        policy.evaluationRule(),
        summary.model(),
        local.connection().fingerprint());
  }

  public Result parentLocal(
      String id,
      String task,
      ReadingRun parent,
      dev.mikoto2000.rei.modeloptions.ModelCallReservation budget,
      Runnable active,
      dev.mikoto2000.rei.toolcontract.ParentCommands.Child child) {
    return parentLocal(id, task, parent, budget, active, child, null);
  }

  public Result parentLocal(
      String id,
      String task,
      ReadingRun parent,
      dev.mikoto2000.rei.modeloptions.ModelCallReservation budget,
      Runnable active,
      dev.mikoto2000.rei.toolcontract.ParentCommands.Child child,
      ImplementationBinding expected) {
    SubAgentRunner.requireStandingParent(parent);
    child.verify(parent.runId(), parent.projectId(), parent.conversationId());
    registerParentAuthority(child.authority());
    active.run();
    var snapshot = config.snapshot();
    var plan = prepare(snapshot, id, task, null, null);
    if (expected != null && !expected.equals(binding(snapshot, id, plan)))
      throw new DelegationProblem(Code.PROFILE_REVOKED);
    var summary = plan.summary();
    if (!(plan.pinned() instanceof dev.mikoto2000.rei.subagent.LocalAgentBackend.Config local)
        || !"rei".equals(summary.backend())
        || !summary.tools().isEmpty()
        || !local.capabilities().contains("parent-single-subscription")
        || local.connection().fingerprint() == null
        || budget == null
        || budget.remaining() < 1) throw new DelegationProblem(Code.CAPABILITY_UNVERIFIED);
    long started = System.nanoTime();
    var usage = new LocalStreamUsage(local.capabilities(), child, budget);
    var guard =
        new DelegationService.OperationGuard() {
          @Override
          public String childId() {
            return child.child();
          }

          @Override
          public void check(List<String> names, int call) {
            active.run();
            if (!names.isEmpty()
                || call > 1
                || !snapshot.revision().equals(config.snapshot().revision()))
              throw new DelegationProblem(Code.PROFILE_REVOKED);
            config.requireOperation(
                snapshot, summary, names, call, Duration.ofNanos(System.nanoTime() - started));
          }

          @Override
          public void subscribe(Runnable start) {
            child.startLocal(() -> {
              synchronized (config) {
                check(List.of(), 1);
                usage.begin();
                start.run();
              }
            });
          }

          @Override
          public boolean reserve(java.util.function.BooleanSupplier reserve) {
            return child.reserveLocal(
                () -> budget.remaining() > 0,
                () -> {
                  check(List.of(), 1);
                  return reserve.getAsBoolean();
                });
          }

          @Override
          public void usage(String series, dev.mikoto2000.rei.modelmessage.ModelTokenUsage sample) {
            usage.observe(series, sample);
          }

          @Override
          public void endUsage(boolean completed) {
            usage.end(completed);
          }
        };
    String policy = snapshot.agents().get(id).policy();
    if (!runningPolicies.add(policy)) throw new DelegationProblem(Code.POLICY_BUSY);
    try {
      child.requireProjection(() -> guard.check(List.of(), 1));
      child.local(
          id,
          summary.profile(),
          "usage-v2/" + summary.revision() + "/" + local.connection().fingerprint());
      var running =
          executor
              .startGuarded(plan, null, parent, budget, guard, ignored -> {})
              .toCompletableFuture()
              .join();
      child.cancelWith(running.cancel());
      try {
        var result = running.result().toCompletableFuture().get();
        if (!"COMPLETED".equals(result.status().name())
            || !child.child().equals(result.subAgentRunId())
            || child.requiresSuccess()
                && (result.structuredOutput() == null
                    || !"SUCCESS".equals(result.structuredOutput().status().name())))
          throw new DelegationProblem(Code.LOCAL_EXECUTION_FAILED);
        child.adoptLocal(config, () -> guard.check(List.of(), 1));
        return new Result(
            summary,
            result.subAgentRunId(),
            result.status().name(),
            running.observedModel().get(),
            result.structuredOutput() == null ? null : result.structuredOutput().status().name(),
            CredentialMask.redact(result.output()));
      } catch (InterruptedException stopped) {
        running.cancel().run();
        Thread.currentThread().interrupt();
        throw new DelegationProblem(Code.CANCEL_REQUESTED);
      } catch (ExecutionException failed) {
        throw new DelegationProblem(Code.LOCAL_EXECUTION_FAILED);
      }
    } finally {
      try {
        usage.end(false);
      } finally {
        child.finished();
        runningPolicies.remove(policy);
      }
    }
  }

  public Result run(String id, String task, String profile, String model, ReadingRun owner) {
    SubAgentRunner.requireShellDelegationOwner(owner);
    var snapshot = config.snapshot();
    var plan = prepare(snapshot, id, task, profile, model);
    return run(plan, snapshot, owner);
  }

  private Result run(
      DelegationService.Plan plan, DelegationDefinitions snapshot, ReadingRun owner) {
    long started = System.nanoTime();
    var run =
        startManual(
            plan,
            snapshot,
            owner,
            null,
            (names, call) ->
                config.requireOperation(
                    snapshot,
                    plan.summary(),
                    names,
                    call,
                    Duration.ofNanos(System.nanoTime() - started)));
    try {
      var result = run.result().toCompletableFuture().get();
      return new Result(
          plan.summary(),
          result.subAgentRunId(),
          result.status().name(),
          run.observedModel().get(),
          result.structuredOutput() == null ? null : result.structuredOutput().status().name(),
          CredentialMask.redact(result.output()));
    } catch (InterruptedException stopped) {
      run.cancel().run();
      Thread.currentThread().interrupt();
      throw new DelegationProblem(Code.CANCEL_REQUESTED);
    } catch (ExecutionException error) {
      var problem = DelegationProblem.find(error);
      throw new DelegationProblem(problem == null ? Code.LOCAL_EXECUTION_FAILED : problem.code());
    }
  }

  void requirePolicyAvailable(String policy) {
    if (runningPolicies.contains(policy)) throw new DelegationProblem(Code.POLICY_BUSY);
  }

  AgentBackend.Run startManual(
      DelegationService.Plan plan,
      DelegationDefinitions snapshot,
      ReadingRun owner,
      dev.mikoto2000.rei.modeloptions.ModelCallReservation budget,
      DelegationService.OperationGuard guard) {
    SubAgentRunner.requireShellDelegationOwner(owner);
    if (budget != null && !"rei".equals(plan.summary().backend()))
      throw new DelegationProblem(Code.BACKEND_UNSUPPORTED);
    String policy = snapshot.agents().get(plan.summary().agent()).policy();
    if (!runningPolicies.add(policy)) throw new DelegationProblem(Code.POLICY_BUSY);
    try {
      var run =
          executor
              .startGuarded(plan, owner, null, budget, guard, ignored -> {})
              .toCompletableFuture()
              .join();
      var result = run.result().whenComplete((ignored, error) -> runningPolicies.remove(policy));
      return new AgentBackend.Run(result, run.cancel(), run.observedModel());
    } catch (RuntimeException | Error error) {
      runningPolicies.remove(policy);
      throw error;
    }
  }

  DelegationService.Plan prepare(
      DelegationDefinitions snapshot, String id, String task, String profile, String model) {
    requireAgent(snapshot, id);
    var plan = executor.plan(snapshot, id, task, profile, model);
    config.requireAllowed(id, plan.summary().profile());
    return plan;
  }

  private DelegationDefinitions.Agent requireAgent(DelegationDefinitions snapshot, String id) {
    var owned = config.migratedIds().contains(id);
    var agent = snapshot.agents().get(id);
    if (agent == null && owned)
      throw new dev.mikoto2000.rei.toolcontract.DelegationProblem(
          dev.mikoto2000.rei.toolcontract.DelegationProblem.Code.MIGRATED_AGENT_UNAVAILABLE);
    return require(snapshot.agents(), id, Code.AGENT_UNKNOWN);
  }

  public String planProfileTemplate(String id, String account) {
    DelegationConfigLoader.id(id, "id");
    String ref = account == null ? "replace-account" : DelegationConfigLoader.accountRef(account);
    return """
    api-version: rei.delegation/v1
    profiles:
      - id: PROFILE_ID
        enabled: false
        type: plan-http
        auth: {method: plan-registration, ref: 'ACCOUNT_REF'}
        billing-route: replace-route
        model: {mode: explicit, id: replace-model}
    """
        .replace("PROFILE_ID", id)
        .replace("ACCOUNT_REF", ref);
  }

  public String template(String kind, String id, String connection) {
    DelegationConfigLoader.id(id, "id");
    var header = "api-version: rei.delegation/v1\n";
    return header
        + switch (kind) {
          case "role" ->
              "roles:\n  - id: "
                  + id
                  + "\n    name: '"
                  + id
                  + "'\n    enabled: false"
                  + "\n    system-prompt: 'Replace with instructions.'\n    result: {format: envelope-json}";
          case "profile" -> {
            if (connection != null && !connection.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,63}"))
              throw new DelegationProblem(Code.CONNECTION_UNKNOWN);
            yield "profiles:\n  - id: "
                + id
                + "\n    enabled: false\n    type: rei"
                + "\n    settings: {connection-ref: '"
                + (connection == null ? "replace-connection" : connection)
                + "'}\n    model: {mode: backend-default}";
          }
          case "policy" ->
              "policies:\n  - id: "
                  + id
                  + "\n    enabled: false"
                  + "\n    access: {data-mode: local-only, tool-allow: []}";
          case "agent" ->
              "agents:\n  - id: "
                  + id
                  + "\n    enabled: false"
                  + "\n    role: replace-role\n    policy: replace-policy\n    backend: {default: replace-profile}";
          default -> throw new DelegationProblem(Code.DEFINITION_KIND_UNKNOWN);
        }
        + "\n";
  }

  private static List<String> keys(Map<String, ?> map) {
    return map.keySet().stream().sorted().toList();
  }

  private static <T> T require(Map<String, T> map, String key, Code code) {
    T value = map.get(key);
    if (value == null) throw new DelegationProblem(code);
    return value;
  }
}
