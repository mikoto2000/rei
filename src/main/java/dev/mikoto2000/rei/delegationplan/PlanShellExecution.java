package dev.mikoto2000.rei.delegationplan;

import dev.mikoto2000.rei.chatgpt.PlanClient;
import dev.mikoto2000.rei.copilot.CopilotDelegation;
import dev.mikoto2000.rei.storage.PlanShellActivations;
import dev.mikoto2000.rei.storage.ProtectedDelegationSnapshots;
import dev.mikoto2000.rei.storage.SqliteDelegationLedger;
import dev.mikoto2000.rei.storage.StorageDatabase;
import dev.mikoto2000.rei.storage.StorageObjectRegistry;
import dev.mikoto2000.rei.subagent.SubAgentRunner;
import dev.mikoto2000.rei.subagent.delegation.DelegationAdministration;
import dev.mikoto2000.rei.subagent.delegation.DelegationDefinitions;
import dev.mikoto2000.rei.toolcontract.DelegationApprovalPort;
import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import dev.mikoto2000.rei.toolcontract.DelegationProblem.Code;
import dev.mikoto2000.rei.toolcontract.FixedPlanPermissions;
import dev.mikoto2000.rei.toolcontract.FixedPlanShell;
import dev.mikoto2000.rei.toolcontract.ParentCommands;
import dev.mikoto2000.rei.tooldelivery.ReadingRun;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.stereotype.Service;

@Service
@org.springframework.boot.context.properties.EnableConfigurationProperties({
  VerifiedPlanRoutes.class,
  CodexCliInstallations.class,
  ClaudeCodeInstallations.class,
  VerifiedAppServerEnvironments.class,
  dev.mikoto2000.rei.chatgpt.PlanProperties.class,
  dev.mikoto2000.rei.chatgpt.PlanExecutionProperties.class,
  dev.mikoto2000.rei.chatgpt.PlanDelegationProperties.class
})
@org.springframework.boot.autoconfigure.condition.ConditionalOnExpression(
    "${rei.chatgpt-plan.enabled:false} or ${rei.delegation.copilot.enabled:false} or ${rei.delegation.claude-code.enabled:false}")
public final class PlanShellExecution
    implements FixedPlanShell, dev.mikoto2000.rei.toolcontract.StandingPlanDispatch {
  private VerifiedAppServerEnvironments environments = new VerifiedAppServerEnvironments(List.of());
  private java.util.Optional<dev.mikoto2000.rei.chatgpt.PlanAppServerClient.Launcher> runtime =
      java.util.Optional.empty();

  private record RouteActivation(String identity, String generation) {}

  private final java.util.concurrent.ConcurrentMap<String, RouteActivation> activeBackend =
      new java.util.concurrent.ConcurrentHashMap<>();

  @org.springframework.beans.factory.annotation.Autowired
  public void configureAppServer(
      VerifiedAppServerEnvironments configured,
      java.util.Optional<dev.mikoto2000.rei.chatgpt.PlanAppServerClient.Launcher> runtime) {
    this.environments = configured;
    this.runtime = runtime;
  }

  private SourceDisclosure.Authority sourceHost;
  private final java.util.concurrent.ConcurrentMap<String, SourceDisclosure> responses =
      new java.util.concurrent.ConcurrentHashMap<>();

  // Only the isolated composition root can select this managed channel. No YAML/CLI opt-in.
  void installSource(SourceDisclosure.Authority trusted) {
    SourceDisclosure.require(
        sourceHost == null
            && (trusted.launcher() == null
                ? copilot != null && copilot.isolated() && !trusted.preapproved()
                : runtime.orElseThrow() == trusted.launcher()
                    && dev.mikoto2000.rei.chatgpt.PlanAppServerVersions.supported(
                        trusted.launcher().version())));
    administration.registerParentAuthority(trusted.authority());
    sourceHost = trusted;
  }

  private boolean limited(DelegationDefinitions.Profile yaml) {
    if (sourceHost == null || !sourceHost.profile().equals(yaml.id())) return false;
    SourceDisclosure.require(
        sourceHost.launcher() == null
            ? isCopilot(yaml) && copilot.isolated() && !sourceHost.preapproved()
            : "codex-app-server".equals(yaml.type())
                && sourceHost.launcher() == runtime.orElseThrow());
    return true;
  }

  private CodexCliInstallations cliInstalls = new CodexCliInstallations(List.of());
  private java.util.Optional<CodexCliAdmission> cliAdmission = java.util.Optional.empty();

  @org.springframework.beans.factory.annotation.Autowired
  public void configureCodexCli(
      CodexCliInstallations installs, java.util.Optional<CodexCliAdmission> admission) {
    cliInstalls = installs;
    cliAdmission = admission;
  }

  private CodexCliInstallations.Installation cliInstall(
      DelegationDefinitions.Profile yaml, String registration, String scope) {
    var install = cliInstalls.match(yaml, registration, scope);
    cliAdmission.orElseThrow(CodexCliInstallations::unavailable).require(install);
    return install;
  }

  private static boolean cli(DelegationDefinitions.Profile profile) {
    return "codex-cli".equals(profile.type());
  }

  private ClaudeCodeInstallations claudeInstalls =
      new ClaudeCodeInstallations(false, null, java.util.Set.of(), List.of());
  private java.util.Optional<ClaudeCodeAdmission> claudeAdmission = java.util.Optional.empty();
  private boolean claudeWitness;

  @org.springframework.beans.factory.annotation.Autowired
  public void configureClaudeCode(
      ClaudeCodeInstallations installs, java.util.Optional<ClaudeCodeAdmission> admission) {
    claudeInstalls = installs;
    claudeAdmission = admission;
    claudeWitness =
        installs.enabled() && database.usePlanCredentialDirectory(installs.witnessDirectory());
  }

  private static boolean claude(DelegationDefinitions.Profile p) {
    return "claude-code".equals(p.type());
  }

  private ClaudeCodeInstallations.Installation claudeInstall(DelegationDefinitions.Profile yaml) {
    if (System.getProperty("org.graalvm.nativeimage.imagecode") != null)
      throw ClaudeCodeInstallations.unavailable();
    var install = claudeInstalls.match(yaml);
    claudeAdmission.orElseThrow(ClaudeCodeInstallations::unavailable).require(install);
    return install;
  }

  private final CopilotDelegation copilot;

  private CopilotDelegation.Binding copilotBinding(DelegationDefinitions.Profile profile) {
    if (copilot == null) throw new DelegationProblem(Code.DISABLED);
    return copilot.bind(
        profile.environment(), profile.account(), profile.billingRoute(), profile.model());
  }

  private static boolean isCopilot(DelegationDefinitions.Profile profile) {
    return "copilot".equals(profile.type());
  }

  private PlanClient.AccountBinding account(DelegationDefinitions.Profile profile) {
    if (claude(profile)) {
      var install = claudeInstall(profile);
      install.credential();
      return new PlanClient.AccountBinding(install.registration(), ClaudeCodeInstallations.SCOPE);
    }
    if (isCopilot(profile)) {
      var bound = copilotBinding(profile);
      return new PlanClient.AccountBinding(bound.registration(), bound.scope());
    }
    if (client == null || !settings.enabled() || !client.enforcesDelegationOwnership())
      throw new DelegationProblem(Code.CAPABILITY_UNVERIFIED);
    return client.delegationBinding(profile.account());
  }

  private static boolean app(DelegationAdministration.External resolved) {
    return "codex-app-server".equals(resolved.profile().type());
  }

  private static String tool(DelegationAdministration.External resolved) {
    if (claude(resolved.profile())) return "requestClaudeCodeSubAgent";
    if (cli(resolved.profile())) return "requestCodexCliSubAgent";
    if (isCopilot(resolved.profile())) return "requestCopilotSubAgent";
    return app(resolved) ? "requestCodexAppServerSubAgent" : "requestChatGptPlanSubAgent";
  }

  private final DelegationAdministration administration;
  private final PlanClient client;
  private final SqliteDelegationLedger ledger;
  private final StorageDatabase database;
  private final ProtectedDelegationSnapshots snapshots;
  private final PlanDisclosure disclosure;
  private final PlanShellActivations activations;
  private final boolean independentWitness;
  private final dev.mikoto2000.rei.storage.PlanSafetyControls safety;
  private final DelegationApprovalPort approvals;
  private final FixedPlanPermissions permissions;
  private final PlanStandingGrants grants;
  private final PlanBudgetManagement management;
  private final dev.mikoto2000.rei.chatgpt.PlanProperties settings;
  private final dev.mikoto2000.rei.chatgpt.PlanExecutionProperties execution;
  private final dev.mikoto2000.rei.chatgpt.PlanDelegationProperties automatic;
  private final java.util.List<VerifiedPlanRoutes.Route> verifiedRoutes;
  private final Clock clock;
  private final java.util.function.IntSupplier callCeiling;
  private final java.util.function.LongSupplier tokenCeiling;

  @org.springframework.beans.factory.annotation.Autowired
  public PlanShellExecution(
      DelegationAdministration administration,
      @org.jspecify.annotations.Nullable PlanClient client,
      java.util.Optional<CopilotDelegation> copilot,
      SqliteDelegationLedger ledger,
      StorageObjectRegistry storage,
      DelegationApprovalPort approvals,
      FixedPlanPermissions permissions,
      Clock clock,
      dev.mikoto2000.rei.subagent.SubAgentProperties budgets,
      dev.mikoto2000.rei.chatgpt.PlanProperties settings,
      VerifiedPlanRoutes verifiedRoutes,
      dev.mikoto2000.rei.chatgpt.PlanExecutionProperties execution,
      dev.mikoto2000.rei.chatgpt.PlanDelegationProperties automatic) {
    this(
        administration,
        client,
        copilot,
        ledger,
        storage,
        approvals,
        permissions,
        clock,
        budgets,
        settings,
        verifiedRoutes,
        execution,
        automatic,
        new CopilotRetention(clock));
  }

  PlanShellExecution(
      DelegationAdministration administration,
      @org.jspecify.annotations.Nullable PlanClient client,
      java.util.Optional<CopilotDelegation> copilot,
      SqliteDelegationLedger ledger,
      StorageObjectRegistry storage,
      DelegationApprovalPort approvals,
      FixedPlanPermissions permissions,
      Clock clock,
      dev.mikoto2000.rei.subagent.SubAgentProperties budgets,
      dev.mikoto2000.rei.chatgpt.PlanProperties settings,
      VerifiedPlanRoutes verifiedRoutes,
      dev.mikoto2000.rei.chatgpt.PlanExecutionProperties execution,
      dev.mikoto2000.rei.chatgpt.PlanDelegationProperties automatic,
      CopilotRetention retention) {
    this.automatic = automatic;
    this.execution = execution;
    this.settings = settings;
    this.verifiedRoutes = verifiedRoutes.routes();
    this.callCeiling = budgets::getStandaloneMaxLlmCalls;
    this.tokenCeiling = budgets::getStandaloneMaxTotalTokens;
    this.administration = administration;
    this.client = client;
    this.copilot = copilot.orElse(null);
    this.ledger = ledger;
    this.database = new StorageDatabase(storage.root());
    this.snapshots = new ProtectedDelegationSnapshots(database);
    this.disclosure = new PlanDisclosure(snapshots);
    this.independentWitness =
        settings.enabled()
            ? database.usePlanCredentialDirectory(settings.credentialDirectory())
            : copilot
                .filter(service -> service.settings().enabled())
                .map(service ->
                    database.usePlanCredentialDirectory(service.settings().witnessDirectory()))
                .orElse(false);
    this.activations = new PlanShellActivations(database);
    this.safety = new dev.mikoto2000.rei.storage.PlanSafetyControls(database);
    this.approvals = approvals;
    this.retention = retention;
    this.management =
        new PlanBudgetManagement(
            database,
            ledger,
            approvals,
            clock,
            this.copilot != null && this.copilot.isolated() ? retention : null);
    this.grants =
        new PlanStandingGrants(
            ledger,
            approvals,
            clock,
            new dev.mikoto2000.rei.storage.GrantBook(database),
            scope -> administration.grantEpoch() + activeBackend.get(scope).generation());
    this.permissions = permissions;
    this.clock = clock;
  }

  @Override
  public Review prepare(
      ReadingRun selected,
      String agent,
      String task,
      String profileId,
      List<String> paths,
      String expectedResult) {
    SubAgentRunner.requireShellDelegationOwner(selected);
    return prepare(selected, agent, task, profileId, paths, expectedResult, false);
  }

  @Override
  public void checkWizardTarget(ReadingRun owner, String agent, String profile, String revision) {
    SubAgentRunner.requireShellDelegationOwner(owner);
    wizardBinding(owner, administration.external(agent, profile), revision);
  }

  private PlanDisclosure.Profile wizardBinding(
      ReadingRun owner, DelegationAdministration.External resolved, String revision) {
    if (!resolved.snapshot().revision().equals(revision))
      throw new DelegationProblem(Code.PROFILE_REVOKED);
    if (!resolved.policy().grants().isEmpty())
      throw new DelegationProblem(Code.WIZARD_STANDING_GRANT);
    if (limited(resolved.profile())) throw new DelegationProblem(Code.WIZARD_ADDITIONAL_DISCLOSURE);
    PlanDisclosure.Profile bound;
    try {
      bound = binding(resolved, owner);
    } catch (dev.mikoto2000.rei.chatgpt.ChatGptException unavailable) {
      throw new DelegationProblem(
          Code.CAPABILITY_UNVERIFIED, DelegationProblem.Reason.AUTHENTICATION_UNVERIFIED);
    }
    ledger.requireAdmission(PlanDisclosure.scope(owner), bound.billingScope());
    if (app(resolved) || "plan-http".equals(resolved.profile().type())) {
      try {
        client.requireVisibleDelegationModel(bound.account(), bound.registration(), bound.model());
      } catch (dev.mikoto2000.rei.chatgpt.ChatGptException unavailable) {
        throw new DelegationProblem(
            Code.CAPABILITY_UNVERIFIED, DelegationProblem.Reason.MODEL_UNAVAILABLE);
      }
    }
    return bound;
  }

  @Override
  public Review prepareWizard(
      ReadingRun owner,
      String agent,
      String task,
      String profile,
      List<String> sources,
      String expectedResult,
      String revision) {
    SubAgentRunner.requireShellDelegationOwner(owner);
    var resolved = administration.external(agent, profile);
    var bound = wizardBinding(owner, resolved, revision);
    PlanDisclosure.Frozen frozen;
    try {
      frozen = freeze(owner, resolved, bound, task, sources, expectedResult, "manual");
    } catch (IllegalStateException failure) {
      if (failure.getCause() instanceof java.io.IOException)
        throw new DelegationProblem(Code.INVALID_INPUT);
      throw failure;
    }
    return offer(owner, resolved, bound, frozen, null, null, true);
  }

  @Override
  public WizardLimits wizardLimits(ReadingRun owner, String id) {
    SubAgentRunner.requireShellDelegationOwner(owner);
    var scope = PlanDisclosure.scope(owner);
    if (!owner.runId().equals(activations.get(scope, id).run()))
      throw new DelegationProblem(Code.EXECUTION_OWNER_DENIED);
    var plan = ledger.protectedPlan(scope, id);
    return new WizardLimits(plan.deadline(), plan.payloadDigests().size());
  }

  @Override
  public DelegationApprovalPort.WizardApproval wizardApproval(ReadingRun owner, String id) {
    SubAgentRunner.requireShellDelegationOwner(owner);
    return approvals.wizardApproval(owner, id);
  }

  @Override
  public String decideWizardApproval(ReadingRun owner, String id, boolean approved) {
    SubAgentRunner.requireShellDelegationOwner(owner);
    return approvals.decideWizardApproval(owner, id, approved);
  }

  private final CopilotRetention retention;

  /** Restricted host API. Only a new owner approval can send on the retained session. */
  public Review continueCopilot(ReadingRun selected, String prior, String task) {
    SubAgentRunner.requireShellDelegationOwner(selected);
    var scope = PlanDisclosure.scope(selected);
    var old = activations.get(scope, prior);
    var candidate = retention.candidate(prior);
    if (copilot == null
        || !copilot.isolated()
        || candidate == null
        || task == null
        || task.isBlank()
        || task.length() > 1024
        || dev.mikoto2000.rei.subagent.ExternalDelegationContentGuard.hasUnmaskedCredentials(task)
        || dev.mikoto2000.rei.storage.ParentActivation.current() != null)
      throw new DelegationProblem(Code.PROFILE_DENIED);
    var saved = candidate.value();
    saved.verify(ledger, scope);
    var plan = ledger.protectedPlan(scope, prior);
    var doc =
        disclosure.restore(
            selected,
            new ProtectedDelegationSnapshots.Ref(plan.snapshotRef(), plan.snapshotDigest()));
    var resolved = administration.external(old.agent(), old.profile());
    var profile = binding(resolved, selected);
    if (!doc.goal().equals("manual")
        || !profile.equals(doc.profile())
        || !isCopilot(resolved.profile())
        || limited(resolved.profile())
        || !resolved.policy().grants().isEmpty()
        || !plan.payloadDigests().equals(rules(resolved, doc).slots()))
      throw new DelegationProblem(Code.PROFILE_REVOKED);
    for (var source : doc.sources()) {
      if (!resolved.policy().permitsSource(source.path()))
        throw new DelegationProblem(Code.PROFILE_DENIED);
      permissions.authorizeSource(
          "readFile", selected.projectRoot().resolve(source.path()).toString(), selected);
    }
    permissions.recheckPlan(tool(resolved), profile.model(), selected);
    requireOrigin(selected, candidate);
    var copy =
        new PlanDisclosure.Document(
            doc.root(),
            selected.runId(),
            saved.goal(),
            profile,
            doc.agent(),
            doc.instructions(),
            task,
            doc.sources(),
            doc.expectedResult());
    retention.begin(prior, candidate);
    try {
      var next =
          offer(selected, resolved, profile, disclosure.save(selected, copy), null, candidate);
      retention.bind(prior, candidate, next.plan());
      return next;
    } finally {
      retention.release(prior, candidate);
    }
  }

  private void requireOrigin(ReadingRun selected, CopilotRetention.Entry entry) {
    var saved = entry.value();
    var scope = PlanDisclosure.scope(selected);
    saved.verify(ledger, scope);
    String id = saved.original().id();
    var original = activations.get(scope, id);
    var plan = ledger.protectedPlan(scope, id);
    entry.restrict(plan.deadline());
    try {
      approvals.requirePrepared(
          SubAgentRunner.shellDelegationOwner(selected, original.run()),
          approval(saved.original(), plan),
          original.approval());
    } catch (IllegalStateException missing) {
      entry.invalidate();
      throw missing;
    }
  }

  private static String parentSubject() {
    var command = dev.mikoto2000.rei.storage.ParentActivation.current();
    return command == null ? "parent-run" : command.subject();
  }

  private Review prepare(
      ReadingRun owner,
      String agent,
      String task,
      String profileId,
      List<String> paths,
      String expectedResult,
      boolean parent) {
    var resolved = administration.external(agent, profileId);
    var profile = binding(resolved, owner);
    var frozen =
        freeze(
            owner,
            resolved,
            profile,
            task,
            paths,
            expectedResult,
            parent ? parentSubject() : "manual");
    return offer(owner, resolved, profile, frozen, null);
  }

  private PlanDisclosure.Frozen freeze(
      ReadingRun owner,
      DelegationAdministration.External resolved,
      PlanDisclosure.Profile profile,
      String task,
      List<String> paths,
      String expectedResult,
      String subject) {
    boolean parent =
        !"manual".equals(subject)
            && !subject.startsWith("review/v1/")
            && !subject.startsWith("proposal/v1/");
    String agent = resolved.agent();
    if (parent
        && (!resolved.snapshot().agents().get(agent).autoSelect()
            || resolved.policy().grants().isEmpty()))
      throw new DelegationProblem(Code.PROFILE_DENIED);
    ledger.requireAdmission(PlanDisclosure.scope(owner), profile.billingScope());
    var role = resolved.role();
    String instructions =
        role.definition().systemPrompt()
            + "\n"
            + (role.completion() == null ? "" : role.completion())
            + "\nReturn a JSON review wrapper with subagent, conclusion, findings, proposals, "
            + "references, unverified and scope. Cite each supplied source by referenceId, path, sha256 and literal quote.";
    if (role.definition().resultSchema() != null)
      instructions += "\nResult schema: " + role.definition().resultSchema().json();
    if (expectedResult != null) {
      if (dev.mikoto2000.rei.subagent.ExternalDelegationContentGuard.hasUnmaskedCredentials(
          expectedResult)) throw new DelegationProblem(Code.INVALID_INPUT);
      expectedResult =
          dev.mikoto2000.rei.subagent.ExpectedOutputConditions.validate(
                  expectedResult, role.definition().resultSchema())
              .toString();
      // A parent may assert local acceptance criteria, but cannot include them in a standing
      // disclosure.
      if (!parent) instructions += "\nExact expected result conditions: " + expectedResult;
    }
    permissions.recheckPlan(tool(resolved), profile.model(), owner);
    return disclosure.freeze(
        owner,
        subject,
        profile,
        agent,
        instructions,
        task,
        paths,
        (tool, input) -> {
          String relative =
              owner
                  .projectRoot()
                  .toAbsolutePath()
                  .normalize()
                  .relativize(java.nio.file.Path.of(input))
                  .toString()
                  .replace('\\', '/');
          if (!resolved.policy().permitsSource(relative))
            throw new DelegationProblem(Code.PROFILE_DENIED);
          permissions.authorizeSource(tool, input, owner);
        },
        expectedResult);
  }

  @Override
  public Object disclosure(ReadingRun selected, String id, String sourceId) {
    SubAgentRunner.requireShellDelegationOwner(selected);
    var scope = PlanDisclosure.scope(selected);
    if ("response".equals(sourceId)) {
      var additional = responses.get(id);
      if (additional == null) throw new DelegationProblem(Code.PROFILE_DENIED);
      return additional.inspect(selected);
    }
    var old = activations.previous(scope, id);
    var plan = ledger.protectedPlan(scope, id);
    var snapshot =
        disclosure.restore(
            selected,
            new ProtectedDelegationSnapshots.Ref(plan.snapshotRef(), plan.snapshotDigest()));
    if (sourceId != null)
      return snapshot.sources().stream()
          .filter(s -> s.referenceId().equals(sourceId))
          .findFirst()
          .orElseThrow(() -> new DelegationProblem(Code.INVALID_ARGUMENTS));
    return Map.of(
        "attempt",
        id,
        "agent",
        old.agent(),
        "task",
        snapshot.task(),
        "instructions",
        snapshot.instructions(),
        "model",
        plan.model(),
        "snapshotSha256",
        plan.snapshotDigest(),
        "operations",
        plan.payloadDigests(),
        "sources",
        snapshot.sources().stream()
            .map(entry ->
                Map.of(
                    "referenceId",
                    entry.referenceId(),
                    "path",
                    entry.path(),
                    "sha256",
                    entry.sha256()))
            .toList());
  }

  @Override
  public Object appModels(String environment, String account, boolean refresh, boolean offline) {
    if (refresh && offline) throw new DelegationProblem(Code.MODEL_FLAGS_CONFLICT);
    if (environment == null || account == null)
      throw new DelegationProblem(Code.MODEL_TARGET_REQUIRED);
    if (client == null) throw new DelegationProblem(Code.DISABLED);
    var registration = client.delegationBinding(account);
    var allowed =
        environments.require(
            environment,
            account,
            registration.registration(),
            registration.billingScope(),
            runtime.orElse(null));
    var provider = client.discover(account, refresh, offline);
    return new DelegationAdministration.Catalog(
        provider.state(),
        "PLAN_PROVIDER_" + provider.source(),
        environment,
        provider.fetchedAt(),
        provider.stale(),
        provider.models().stream().filter(allowed.model()::equals).toList());
  }

  @Override
  public Object status(Map<String, Object> profile) {
    var result = new java.util.LinkedHashMap<>(profile);
    if ("claude-code".equals(profile.get("backend"))) {
      result.put("expectedVersion", ClaudeCodeInstallations.VERSION);
      result.put("activation", "NOT_READY");
      result.put("catalog", "CONFIGURED_MODEL");
      result.put("remoteStop", "LOCAL_PROCESS_ONLY");
      result.put("lookup", "UNSUPPORTED");
      if (claudeInstalls.enabled() && Boolean.TRUE.equals(profile.get("enabled"))) {
        var yaml = administration.planProfile((String) profile.get("profile"));
        try {
          var install = claudeInstalls.match(yaml);
          result.put("authentication", "REGISTERED");
          var active = activeBackend.get(ClaudeCodeInstallations.SCOPE);
          if (claudeAdmission.isPresent()
              && active != null
              && active
                  .identity()
                  .equals("claude-code/" + ClaudeCodeSnapshot.digestValue(install))) {
            activations.requireVerified(
                ClaudeCodeInstallations.SCOPE, install.registration(), yaml.billingRoute());
            result.put("dispatch", "MANAGED");
          }
        } catch (DelegationProblem unavailable) {
          result.put("dispatch", "DISABLED");
        }
      }
      return result;
    }
    if ("codex-cli".equals(profile.get("backend"))) {
      result.put("runtimeAvailability", "UNVERIFIED");
      result.put("expectedVersion", CodexCliInstallations.VERSION);
      result.put("activation", "NOT_READY");
      result.put("catalog", "CONFIGURED_MODEL");
      result.put("remoteStop", "LOCAL_PROCESS_ONLY");
      result.put("lookup", "UNSUPPORTED");
      if (cliAdmission.isEmpty()
          || client == null
          || !Boolean.TRUE.equals(profile.get("enabled"))
          || !"REGISTERED".equals(profile.get("authentication"))) return result;
      var yaml = administration.planProfile((String) profile.get("profile"));
      var binding = account(yaml);
      var active = activeBackend.get(binding.billingScope());
      if (active != null && active.identity().equals(evidence(yaml, binding))) {
        activations.requireVerified(
            binding.billingScope(), binding.registration(), yaml.billingRoute());
        result.put("dispatch", "MANAGED");
      }
      return result;
    }
    if ("copilot".equals(profile.get("backend"))) {
      result.put("sdkVersion", dev.mikoto2000.rei.copilot.CopilotInstallation.SDK_VERSION);
      result.put(
          "expectedRuntimeVersion", dev.mikoto2000.rei.copilot.CopilotInstallation.RUNTIME_VERSION);
      result.put("handshake", "CHECKED_ON_LAUNCH");
      result.put("remoteStop", "BEST_EFFORT");
      result.put("lookup", "UNSUPPORTED");
      result.put("tools", "DENIED");
      if (!Boolean.TRUE.equals(profile.get("enabled"))
          || !"REGISTERED".equals(profile.get("authentication"))) return result;
      try {
        var binding = copilotBinding(administration.planProfile((String) profile.get("profile")));
        result.put("billingVerification", "OPERATOR_ATTESTED");
        var active = activeBackend.get(binding.scope());
        if (active != null && active.identity().equals(binding.identity())) {
          activations.requireVerified(
              binding.scope(), binding.registration(), binding.billingRoute());
          result.put("dispatch", "MANAGED");
        }
      } catch (DelegationProblem issue) {
        result.put("reason", issue.code().name());
      }
      return result;
    }
    if ("codex-app-server".equals(profile.get("backend"))) {
      result.put("runtimeAvailability", runtime.isEmpty() ? "UNAVAILABLE" : "CONFIGURED");
      result.put("handshake", "CHECKED_ON_APPROVED_LAUNCH");
      result.put("snapshotTools", "UNSUPPORTED");
      result.put("lookup", "UNSUPPORTED_EPHEMERAL_THREAD");
      if (runtime.isPresent()) {
        result.put("launcherAuthority", runtime.orElseThrow().authority());
        result.put("expectedVersion", runtime.orElseThrow().version());
      }
    }
    if (!Boolean.TRUE.equals(profile.get("enabled"))
        || !"REGISTERED".equals(profile.get("authentication"))) return result;
    var account = client.delegationBinding((String) profile.get("account"));
    var yaml = administration.planProfile((String) profile.get("profile"));
    try {
      String route = evidence(yaml, account);
      result.put("billingVerification", "OPERATOR_ATTESTED");
      if ("codex-app-server".equals(yaml.type())) {
        result.put("runtimeVersion", runtime.orElseThrow().version());
        result.put("platform", runtime.orElseThrow().platform());
        result.put(
            "installationRef",
            environments
                .require(yaml, account.registration(), account.billingScope(), runtime.orElse(null))
                .installationRef());
      }
      var active = activeBackend.get(account.billingScope());
      if (active == null || !route.equals(active.identity())) return result;
      activations.requireVerified(
          account.billingScope(), account.registration(), yaml.billingRoute());
      result.put("dispatch", "MANAGED");
    } catch (DelegationProblem unavailable) {
      if (unavailable.code() != Code.CAPABILITY_UNVERIFIED) throw unavailable;
    }
    return result;
  }

  @Override
  public Object route(ReadingRun selected, String action, String id) {
    SubAgentRunner.requireShellDelegationOwner(selected);
    return administration.changeAuthority(() -> changeRoute(action, id));
  }

  private Object changeRoute(String action, String id) {
    var yaml = administration.planProfile(id);
    if (claude(yaml) && !"activate".equals(action)) {
      database.withWriterLock(() -> {
        activeBackend.remove(ClaudeCodeInstallations.SCOPE);
        activations.suspend(ClaudeCodeInstallations.SCOPE, false);
      });
      return Map.of("profile", id, "action", action);
    }
    if (isCopilot(yaml) && !"activate".equals(action)) {
      if (copilot == null) throw new DelegationProblem(Code.DISABLED);
      var scope = copilot.scope(yaml.environment(), yaml.account());
      database.withWriterLock(() -> {
        activeBackend.remove(scope);
        activations.suspend(scope, false);
      });
      return Map.of("profile", id, "action", action);
    }
    var account = account(yaml);
    database.withWriterLock(() -> {
      if ("activate".equals(action)) {
        if (!(claude(yaml) ? claudeWitness : independentWitness))
          throw new DelegationProblem(Code.OWNERSHIP_UNAVAILABLE);
        String identity = evidence(yaml, account);
        if (claude(yaml)) claudeInstall(yaml).verify();
        if (cli(yaml)) cliInstall(yaml, account.registration(), account.billingScope()).verify();
        if (isCopilot(yaml))
          activations.activateCopilot(
              account.billingScope(), account.registration(), yaml.billingRoute());
        else
          activations.activate(account.billingScope(), account.registration(), yaml.billingRoute());
        if (limited(yaml)) ledger.registerResponseScope(account.billingScope());
        else ledger.registerExposureLimit(account.billingScope(), 1);
        activeBackend.compute(
            account.billingScope(),
            (scope, previous) ->
                previous != null && previous.identity().equals(identity)
                    ? previous
                    : new RouteActivation(identity, UUID.randomUUID().toString()));
      } else {
        activeBackend.remove(account.billingScope());
        activations.suspend(account.billingScope(), "rollback".equals(action));
      }
    });
    return Map.of("profile", id, "action", action);
  }

  @Override
  public Object budget(
      ReadingRun owner,
      String action,
      String id,
      Integer limit,
      String unit,
      java.time.Instant until,
      String reason) {
    SubAgentRunner.requireShellDelegationOwner(owner);
    boolean strict = false;
    if ("add-parallel".equals(action)) {
      var old = activations.previous(PlanDisclosure.scope(owner), id);
      strict = administration.external(old.agent(), old.profile()).policy().strictConcurrency();
    }
    return management.handle(
        owner, new PlanBudgetManagement.Request(action, id, limit, unit, until, reason), strict);
  }

  @Override
  public Object safety(
      ReadingRun owner, String action, String scope, String id, String expectedRevision) {
    SubAgentRunner.requireShellDelegationOwner(owner);
    if ("project".equals(scope) && !owner.projectId().equals(id))
      throw new DelegationProblem(Code.EXECUTION_OWNER_DENIED);
    java.util.function.Supplier<Object> operation =
        () ->
            safety.manage(
                action,
                scope,
                id,
                expectedRevision,
                () -> administration.safetyRevision("enable".equals(action)));
    return "disable".equals(action) || "enable".equals(action)
        ? administration.changeAuthority(operation)
        : operation.get();
  }

  /**
   * Installed only by an exclusive Host with a verified all-writer deployment. No default reviewer.
   */
  public record GrantManager(String actor, int maximum) {}

  /** Trusted Host only. The manager's maximum controls edits, never execution. */
  public void publishGrantPolicy(String billingScope, long revision, int maximum) {
    if (reviewer == null) throw new DelegationProblem(Code.CAPABILITY_UNVERIFIED);
    administration.changeAuthority(() -> {
      grants.book.publishPolicy(billingScope, revision, maximum, clock.instant());
      return null;
    });
  }

  @FunctionalInterface
  public interface GrantReviewer {
    GrantManager authenticate(ReadingRun selected, String billingScope);
  }

  private volatile GrantReviewer reviewer;

  public synchronized void installGrantReviewer(GrantReviewer verified) {
    if (reviewer != null || !independentWitness)
      throw new DelegationProblem(Code.OWNERSHIP_UNAVAILABLE);
    reviewer = java.util.Objects.requireNonNull(verified);
  }

  @Override
  public Object manageGrants(ReadingRun selected, String action, String id, GrantChange change) {
    SubAgentRunner.requireShellDelegationOwner(selected);
    var scope = PlanDisclosure.scope(selected);
    if ("list".equals(action)) {
      var entries = grants.book.list(scope, change.activation(), clock.instant());
      var names = administration.configuredGrants();
      for (var entry : entries) {
        String name = (String) entry.get("grant");
        if (name == null || !names.contains(name)) entry.put("configuration", "REMOVED");
        else
          try {
            var target = administration.grantTarget(name);
            var profile = binding(target, selected);
            var candidate =
                grants.candidate(selected, target, profile, target.policy().grants().get(name));
            entry.put(
                "configuration",
                grants.book.matches(candidate, (String) entry.get("lineage"))
                    ? "MATCHED"
                    : "REVIEW_REQUIRED");
          } catch (IllegalArgumentException | IllegalStateException unavailable) {
            entry.put("configuration", "UNAVAILABLE");
          }
      }
      for (String name : names) {
        if (!grants.book.unassigned(scope.project(), name)) continue;
        if (administration.grantForProject(name, scope.project()))
          entries.add(
              Map.of(
                  "grant",
                  name,
                  "mode",
                  names.size() > 1 ? "review-required" : "single",
                  "record",
                  Map.of("state", "APPROVAL_REQUIRED")));
      }
      return entries;
    }
    if ("split".equals(action) || "merge".equals(action))
      throw new DelegationProblem(Code.CAPABILITY_UNVERIFIED);
    if ("compare".equals(action)) return manageHeld(selected, action, id, change);
    return administration.changeAuthority(
        () -> database.withWriterLock(() -> manageHeld(selected, action, id, change)));
  }

  private Object manageHeld(ReadingRun owner, String action, String id, GrantChange change) {
    if ("revoke".equals(action)) {
      ledger.revokeGrant(
          grants.book.cancellable(
              PlanDisclosure.scope(owner), id, change.config(), change.version()));
      return Map.of("grant", id, "state", "REVOKED");
    }
    var target = administration.grantTarget(id);
    String config = target.snapshot().revision();
    if (change.config() != null && !change.config().equals(config))
      throw new DelegationProblem(Code.CONFLICT);
    var grant = target.policy().grants().get(id);
    var profile = binding(target, owner);
    if ("apply".equals(action)) {
      boolean managed = grants.book.managed(profile.billingScope());
      if (managed && reviewer == null || !managed && administration.configuredGrants().size() > 1)
        throw new DelegationProblem(Code.CAPABILITY_UNVERIFIED);
      if (change.review() != null && change.config() == null)
        throw new DelegationProblem(Code.CONFLICT);
      return grants.apply(
          grants.prepare(
              owner, target, profile, grant, true, PlanDisclosure.PRINCIPAL, change.review()));
    }
    var installed = reviewer;
    if (installed == null) throw new DelegationProblem(Code.CAPABILITY_UNVERIFIED);
    var manager = installed.authenticate(owner, profile.billingScope());
    if (manager == null
        || manager.actor() == null
        || manager.actor().isBlank()
        || manager.actor().equals(PlanDisclosure.PRINCIPAL))
      throw new DelegationProblem(Code.PROFILE_DENIED);
    var candidate = grants.candidate(owner, target, profile, grant);
    if ("compare".equals(action)) {
      var result = new java.util.LinkedHashMap<>(grants.book.compare(candidate));
      result.put("config", config);
      result.put("maximum", manager.maximum());
      return result;
    }
    if (change.serial() == null || change.config() == null)
      throw new DelegationProblem(Code.CONFLICT);
    if ("limit".equals(action) && change.limit() != null)
      return grants.book.changeLimit(
          candidate,
          change.serial(),
          change.limit(),
          manager.maximum(),
          manager.actor(),
          change.reason(),
          clock.instant());
    if (!"review".equals(action)
        || change.kind() == null
        || change.purpose() != null && change.version() == null)
      throw new DelegationProblem(Code.INVALID_ARGUMENTS);
    var prior = (Number) grants.book.compare(candidate).get("ceiling");
    if (prior.intValue() > manager.maximum()) throw new DelegationProblem(Code.PROFILE_DENIED);
    return grants.book.review(
        candidate,
        change.kind(),
        change.purpose(),
        change.serial(),
        change.version() == null ? 0 : change.version(),
        manager.actor(),
        change.reason(),
        prior.intValue() > 0 ? prior.intValue() : manager.maximum(),
        clock.instant());
  }

  @Override
  public Review runAgain(ReadingRun selected, String prior) {
    SubAgentRunner.requireShellDelegationOwner(selected);
    var owner = selected;
    var scope = PlanDisclosure.scope(owner);
    if (ledger.fixedReview(prior)) throw new DelegationProblem(Code.PROFILE_DENIED);
    var old = activations.previous(scope, prior);
    ledger.recoverExpired(scope, prior, clock.instant());
    var attempt = ledger.inspect(scope, prior).orElseThrow();
    if (attempt.state() != SqliteDelegationLedger.State.UNKNOWN
        || attempt.operations().stream().noneMatch(op -> !op.terminal()))
      throw new DelegationProblem(Code.CONFLICT);
    var plan = ledger.protectedPlan(scope, prior);
    var document =
        disclosure.restore(
            owner, new ProtectedDelegationSnapshots.Ref(plan.snapshotRef(), plan.snapshotDigest()));
    var resolved = administration.external(old.agent(), old.profile());
    if (document.goal().startsWith("continue/")) throw new DelegationProblem(Code.PROFILE_DENIED);
    if (document.goal().startsWith("proposal/v1/"))
      throw new DelegationProblem(Code.PROFILE_DENIED);
    if (resolved.policy().strictConcurrency())
      throw new DelegationProblem(Code.CAPABILITY_UNVERIFIED);
    var profile = binding(resolved, owner);
    if (!profile.equals(document.profile())) throw new DelegationProblem(Code.PROFILE_REVOKED);
    for (var source : document.sources()) {
      if (!resolved.policy().permitsSource(source.path()))
        throw new DelegationProblem(Code.PROFILE_DENIED);
      permissions.authorizeSource(
          "readFile", owner.projectRoot().resolve(source.path()).toString(), owner);
    }
    permissions.recheckPlan(tool(resolved), profile.model(), owner);
    var oldRules = rules(resolved, document);
    if (plan.planRef().startsWith("review-v1:") && !oldRules.slots().equals(plan.payloadDigests()))
      throw new DelegationProblem(Code.PROFILE_REVOKED);
    var completed = activations.adoptedGroups(scope, prior);
    var remaining =
        new java.util.ArrayList<dev.mikoto2000.rei.subagent.ChatGptSubAgentBackend.Source>();
    for (int i = 0; i < oldRules.groups().size(); i++) {
      if (!completed.contains(i + 1)) remaining.addAll(oldRules.groups().get(i).sources());
    }
    if (remaining.isEmpty()) throw new DelegationProblem(Code.CONFLICT);
    var copy =
        new PlanDisclosure.Document(
            document.root(),
            owner.runId(),
            "manual-retry-" + prior,
            profile,
            document.agent(),
            document.instructions(),
            document.task(),
            remaining,
            document.expectedResult());
    return offer(owner, resolved, profile, disclosure.save(owner, copy), prior);
  }

  @Override
  public Object activation(ReadingRun owner, String id) {
    SubAgentRunner.requireShellDelegationOwner(owner);
    return dev.mikoto2000.rei.storage.ParentDiagnostics.show(
        database, PlanDisclosure.scope(owner), id);
  }

  private Review offer(
      ReadingRun owner,
      DelegationAdministration.External resolved,
      PlanDisclosure.Profile profile,
      PlanDisclosure.Frozen frozen,
      String predecessor) {
    return offer(owner, resolved, profile, frozen, predecessor, null);
  }

  private Review offer(
      ReadingRun owner,
      DelegationAdministration.External resolved,
      PlanDisclosure.Profile profile,
      PlanDisclosure.Frozen frozen,
      String predecessor,
      CopilotRetention.Entry continuation) {
    return offer(owner, resolved, profile, frozen, predecessor, continuation, false);
  }

  private Review offer(
      ReadingRun owner,
      DelegationAdministration.External resolved,
      PlanDisclosure.Profile profile,
      PlanDisclosure.Frozen frozen,
      String predecessor,
      CopilotRetention.Entry continuation,
      boolean requireHumanApproval) {
    String agent = resolved.agent();
    var ref = frozen.reference();
    var document = disclosure.restore(owner, ref);
    var standing =
        predecessor == null && !resolved.policy().grants().isEmpty()
            ? grants.matching(owner, resolved, profile, document)
            : null;
    var rules = rules(resolved, document);
    boolean nativeTurn = resolved.profile().spawned();
    String payload = nativeTurn ? rules.slots().getFirst() : frozen.payloadDigest();
    boolean workflow = rules.slots().size() > 1;
    boolean limited = limited(resolved.profile());
    if (requireHumanApproval && limited)
      throw new DelegationProblem(Code.WIZARD_ADDITIONAL_DISCLOSURE);
    if (limited) SourceDisclosure.require(predecessor == null && standing == null);
    var created =
        isCopilot(resolved.profile())
                && copilot.isolated()
                && (continuation != null || document.goal().equals("manual"))
            ? retention.wallTime()
            : clock.instant();
    var expires = created.plusSeconds(300);
    if (continuation != null)
      expires = continuation.restrict(Instant.ofEpochMilli(expires.toEpochMilli()));
    var plan =
        new SqliteDelegationLedger.Plan(
            owner.runId(),
            nativeTurn
                ? (claude(resolved.profile())
                        ? "claude-v1:"
                        : cli(resolved.profile())
                            ? "cli-v1:"
                            : isCopilot(resolved.profile())
                                ? (limited
                                    ? "copilot-v1:source:"
                                    : document.goal().startsWith("proposal/v1/")
                                        ? "copilot-v1:proposal:"
                                        : "copilot-v1:")
                                : limited ? "app-v1:source:" : "app-v1:")
                    + ref.id()
                : document.goal().startsWith("review/v1/")
                    ? "fixed-review:" + ref.id()
                    : workflow ? "review-v1:" + ref.id() : ref.id(),
            ref.sha256(),
            ref.id(),
            profile.revision(),
            profile.registration(),
            profile.billingScope(),
            profile.model(),
            expires,
            workflow ? rules.slots() : List.of(payload));
    var command = dev.mikoto2000.rei.storage.ParentActivation.current();
    if (command != null
        && (standing == null
            || nativeTurn && !isCopilot(resolved.profile())
            || !command.child().equals(owner.runId())))
      throw new DelegationProblem(Code.PROFILE_DENIED);
    var saved =
        command != null
            ? ledger
                .forParent(command)
                .prepareParent(
                    PlanDisclosure.scope(owner),
                    plan,
                    agent,
                    resolved.profile().id(),
                    standing.lineage(),
                    standing.digest())
            : workflow
                ? ledger.prepareReview(PlanDisclosure.scope(owner), plan)
                : ledger.prepareProtected(PlanDisclosure.scope(owner), plan);
    var sources =
        frozen.manifest().stream()
            .map(entry -> entry.path() + " [" + entry.sha256() + "]")
            .toList();
    var summary =
        String.join(
            " | ",
            nativeTurn
                ? resolved.profile().type() + " / " + resolved.profile().environment()
                : "Plan HTTP",
            nativeTurn
                ? limited
                    ? "Manifest only. Request and execute one rei_read_source(source-1). One separately approved response only. Two operation slots. Internal calls and billing unknown."
                    : "One isolated process and turn. Internal calls and billing are unobservable. No tools. Usage may be unknown."
                : "Maximum "
                    + rules.slots().size()
                    + " strict calls; "
                    + rules.groups().size()
                    + " frozen groups; at most "
                    + rules.repairs()
                    + " schema repairs using the same group's sources and its previous response; "
                    + "token usage and cost are observed and may be unknown; no token or cost ceiling",
            agent,
            profile.account(),
            resolved.profile().billingRoute(),
            profile.model(),
            payload,
            sources.toString());
    if (nativeTurn)
      summary +=
          " | Host limit " + configuredTimeout(resolved) + "; plan expires " + plan.deadline();
    if (document.goal().startsWith("proposal/v1/"))
      summary +=
          " | Copilot single replacement proposal for note.txt. Disclose fixed specification, baseline text and reference. No editing or Git. "
              + document.goal();
    if (document.goal().startsWith("continue/"))
      summary +=
          " | Resume with prior conversation and one NEW turn: "
              + document.goal()
              + " | "
              + document.task();
    if (predecessor != null)
      summary +=
          " | INDEPENDENT NEW EXECUTION: previous attempt "
              + predecessor
              + " may still be running or billed. Accept duplicate execution and ONE additional observed exposure; previous usage stays unknown.";
    String approval =
        standing == null
            ? approvals.requestFixed(owner, approval(saved, plan), summary)
            : "standing-" + saved.id();
    if (standing != null)
      grants.book.pin(
          saved.id(),
          standing.lineage(),
          standing.decision(),
          command == null ? owner.runId() : command.rootId());
    activations.record(
        new PlanShellActivations.Activation(
            saved.id(), owner.runId(), agent, resolved.profile().id(), approval),
        predecessor);
    if (limited) {
      var selected =
          new SourceDisclosure(
              sourceHost,
              clock,
              owner,
              approvals,
              saved,
              plan,
              snapshots,
              document,
              resolved.profile().billingRoute(),
              execution.maxInputBytes());
      SourceDisclosure.require(responses.putIfAbsent(saved.id(), selected) == null);
    }
    return new Review(
        saved.id(),
        standing == null ? approval : standing.decision(),
        profile.model(),
        resolved.profile().billingRoute(),
        payload,
        sources);
  }

  private PlanReviewWorkflow.Rules rules(
      DelegationAdministration.External resolved, PlanDisclosure.Document doc) {
    if (tokenCeiling.getAsLong() > 0) throw new DelegationProblem(Code.CAPABILITY_UNVERIFIED);
    var role = resolved.role().definition();
    if (doc.sources().stream().mapToLong(s -> s.rawBytes()).sum()
        > resolved.policy().maxSnapshotBytes()) throw new DelegationProblem(Code.PROFILE_DENIED);
    if (resolved.profile().spawned()) {
      if (callCeiling.getAsInt() > 0
          || resolved.policy().strictCalls()
          || resolved.policy().strictConcurrency()
          || !resolved.policy().grants().isEmpty()
              && !(isCopilot(resolved.profile())
                  && copilot.isolated()
                  && "parent-run".equals(doc.goal())
                  && !limited(resolved.profile())))
        throw new DelegationProblem(Code.CAPABILITY_UNVERIFIED);
      if (claude(resolved.profile())) {
        String digest =
            ClaudeCodeSnapshot.digest(
                doc, claudeInstall(resolved.profile()), execution.maxInputBytes());
        return new PlanReviewWorkflow.Rules(
            List.of(doc),
            List.of(digest),
            0,
            execution.maxInputBytes(),
            execution.maxOutputBytes());
      }
      if (cli(resolved.profile())) {
        var install =
            cliInstall(
                resolved.profile(), doc.profile().registration(), doc.profile().billingScope());
        String digest = CodexCliSnapshot.digest(doc, install, execution.maxInputBytes());
        return new PlanReviewWorkflow.Rules(
            List.of(doc),
            List.of(digest),
            0,
            execution.maxInputBytes(),
            execution.maxOutputBytes());
      }
      if (isCopilot(resolved.profile())) {
        String digest =
            limited(resolved.profile())
                ? SourceDisclosure.copilotCommitment(
                    sourceHost, doc, copilotBinding(resolved.profile()), execution.maxInputBytes())
                : CopilotSnapshot.digest(
                    doc, copilotBinding(resolved.profile()), execution.maxInputBytes());
        return new PlanReviewWorkflow.Rules(
            List.of(doc),
            List.of(digest),
            0,
            execution.maxInputBytes(),
            execution.maxOutputBytes());
      }
      var environment =
          environments.require(
              resolved.profile(),
              doc.profile().registration(),
              doc.profile().billingScope(),
              runtime.orElse(null));
      String digest =
          limited(resolved.profile())
              ? SourceDisclosure.commitment(sourceHost, doc, environment, execution.maxInputBytes())
              : AppServerSnapshot.digest(doc, environment, execution.maxInputBytes());
      return new PlanReviewWorkflow.Rules(
          List.of(doc), List.of(digest), 0, execution.maxInputBytes(), execution.maxOutputBytes());
    }
    if (doc.goal().startsWith("review/v1/")) {
      if (!resolved.policy().grants().isEmpty() || !"plan-http".equals(resolved.profile().type()))
        throw new DelegationProblem(Code.PROFILE_DENIED);
      return PlanReviewWorkflow.rules(
          doc, 1, 0, execution.maxInputBytes(), execution.maxOutputBytes());
    }
    int cap =
        Math.min(
            resolved.policy().callLimit(), Math.min(role.maxSteps(), resolved.policy().maxSteps()));
    if (callCeiling.getAsInt() > 0) cap = Math.min(cap, callCeiling.getAsInt());
    int iterations = execution.enabled() ? execution.maxIterations() : 1;
    int repairs = execution.enabled() ? Math.min(role.maxRepairs(), execution.maxRepairs()) : 0;
    if (execution.enabled() && execution.refinementRounds() > 0)
      throw new DelegationProblem(Code.CAPABILITY_UNVERIFIED);
    return PlanReviewWorkflow.rules(
        doc,
        Math.min(cap, iterations),
        repairs,
        execution.maxInputBytes(),
        execution.maxOutputBytes());
  }

  private String evidence(
      dev.mikoto2000.rei.subagent.delegation.DelegationDefinitions.Profile yaml,
      PlanClient.AccountBinding account) {
    if (claude(yaml)) return "claude-code/" + ClaudeCodeSnapshot.digestValue(claudeInstall(yaml));
    if (cli(yaml))
      return CodexCliSnapshot.identity(
          cliInstall(yaml, account.registration(), account.billingScope()));
    if (isCopilot(yaml)) return copilotBinding(yaml).identity();
    if ("codex-app-server".equals(yaml.type())) {
      var environment =
          environments.require(
              yaml, account.registration(), account.billingScope(), runtime.orElse(null));
      return "codex-app-server/" + yaml.id() + "/" + environment.evidenceSha256();
    }
    if (verifiedRoutes.stream()
        .noneMatch(r ->
            r.matches(
                yaml.account(),
                account.registration(),
                account.billingScope(),
                yaml.billingRoute()))) throw new DelegationProblem(Code.CAPABILITY_UNVERIFIED);
    return "plan-http";
  }

  private PlanDisclosure.Profile binding(
      DelegationAdministration.External resolved, ReadingRun owner) {
    boolean allowed =
        claude(resolved.profile())
            ? claudeInstalls.enabled()
                && claudeInstalls.allowedRoles().contains(resolved.role().definition().id())
            : isCopilot(resolved.profile())
                ? copilot != null
                    && copilot.settings().enabled()
                    && copilot.settings().allowedRoles().contains(resolved.role().definition().id())
                : settings.enabled()
                    && settings.allowedRoles().contains(resolved.role().definition().id());
    if (!allowed) throw new DelegationProblem(Code.PROFILE_DENIED);
    var yaml = resolved.profile();
    var account = account(yaml);
    activations.requireVerified(
        account.billingScope(), account.registration(), yaml.billingRoute());
    var active = activeBackend.get(account.billingScope());
    if (active == null || !evidence(yaml, account).equals(active.identity()))
      throw new DelegationProblem(Code.CAPABILITY_UNVERIFIED);
    return new PlanDisclosure.Profile(
        yaml.account(),
        account.registration(),
        yaml.model(),
        safety.bind(
            resolved.profile().spawned()
                ? resolved.snapshot().revision() + "." + active.generation()
                : resolved.snapshot().revision(),
            yaml.id(),
            yaml.account(),
            owner.projectId()),
        account.billingScope());
  }

  @Override
  public Object execute(ReadingRun selected, String id) {
    SubAgentRunner.requireShellDelegationOwner(selected);
    return execute(selected, id, null, () -> {}, null);
  }

  @Override
  public boolean owns(String agent) {
    return administration.ownsPlanDefault(agent);
  }

  /** Pin the human decision, immutable disclosure and host slot before arming a timer. */
  public ParentCommands.Review scheduled(
      ReadingRun owner,
      ParentCommands.Installation boot,
      dev.mikoto2000.rei.toolcontract.StandingPlanDispatch.Input input) {
    return fixedReview(owner, boot, input, "scheduler").review();
  }

  public ParentCommands.Member dot(
      ReadingRun owner,
      ParentCommands.Installation boot,
      dev.mikoto2000.rei.toolcontract.StandingPlanDispatch.Input input) {
    return fixedReview(owner, boot, input, "dot");
  }

  private ParentCommands.Member fixedReview(
      ReadingRun owner,
      ParentCommands.Installation boot,
      dev.mikoto2000.rei.toolcontract.StandingPlanDispatch.Input input,
      String subject) {
    SubAgentRunner.requireShellDelegationOwner(owner);
    administration.registerParentAuthority(boot);
    var target = administration.external(input.agent(), null);
    automatic.check(input.account(), input.model());
    if (!"plan-http".equals(target.profile().type())
        || !target.profile().account().equals(input.account())
        || !target.profile().model().equals(input.model())
        || input.expected() == null) throw new DelegationProblem(Code.PROFILE_DENIED);
    var profile = binding(target, owner);
    var frozen =
        freeze(owner, target, profile, input.task(), input.sources(), input.expected(), subject);
    var doc = disclosure.restore(owner, frozen.reference());
    if (rules(target, doc).slots().size() != 1)
      throw new DelegationProblem(Code.CAPABILITY_UNVERIFIED);
    var grant = grants.matching(owner, target, profile, doc);
    grants.withFence(grant, () -> {});
    String arguments;
    try {
      arguments =
          StorageDatabase.JSON.writeValueAsString(
              Map.of(
                  "agent",
                  input.agent(),
                  "task",
                  input.task(),
                  "backendId",
                  "chatgpt-plan",
                  "accountRef",
                  input.account(),
                  "modelId",
                  input.model(),
                  "sourceRefs",
                  input.sources(),
                  "expectedOutput",
                  input.expected()));
    } catch (java.io.IOException error) {
      throw new IllegalArgumentException(error);
    }
    String binding =
        String.join(
            "/", frozen.reference().encoded(), grant.lineage(), grant.digest(), grant.decision());
    var selectedReview =
        new ParentCommands.Review(
            owner,
            new ParentCommands.Call("review", "delegateTask", arguments),
            binding,
            () -> {
              if (!boot.installed()
                  || !target.snapshot().revision().equals(administration.safetyRevision(false)))
                throw new DelegationProblem(Code.PROFILE_REVOKED);
            },
            (run, child, current) -> {
              SubAgentRunner.requireStandingParent(run);
              var command = dev.mikoto2000.rei.storage.ParentActivation.current();
              if (command == null
                  || child != command
                  || !subject.equals(command.subject())
                  || !owner.projectId().equals(run.projectId())
                  || !owner.conversationId().equals(run.conversationId())
                  || !owner.projectRoot().equals(run.projectRoot()))
                throw new DelegationProblem(Code.PROFILE_DENIED);
              command.verify(run.runId(), run.projectId(), run.conversationId());
              current.run();
              automatic.check(input.account(), input.model());
              administration.requireExternal(target);
              if (!profile.equals(binding(target, run)))
                throw new DelegationProblem(Code.PROFILE_REVOKED);
              var saved = disclosure.restore(run, frozen.reference());
              var now = grants.matching(run, target, profile, saved);
              if (!grant.lineage().equals(now.lineage())
                  || !grant.digest().equals(now.digest())
                  || !grant.decision().equals(now.decision()))
                throw new DelegationProblem(Code.PROFILE_REVOKED);
              grants.withFence(grant, () -> {});
              var selected = SubAgentRunner.standingChild(run, command.child());
              var copy =
                  new PlanDisclosure.Document(
                      saved.root(),
                      selected.runId(),
                      subject,
                      profile,
                      saved.agent(),
                      saved.instructions(),
                      saved.task(),
                      saved.sources(),
                      saved.expectedResult());
              var review = offer(selected, target, profile, disclosure.save(selected, copy), null);
              var budget = dev.mikoto2000.rei.subagent.delegation.ScheduledReview.budget();
              var result = execute(selected, review.plan(), budget, current, run);
              if (!(result instanceof Map<?, ?> response)
                  || !"COMPLETED".equals(response.get("state"))
                  || budget.remaining() != 0) throw new DelegationProblem(Code.CONFLICT);
              try {
                return StorageDatabase.JSON.writeValueAsString(result);
              } catch (java.io.IOException error) {
                throw new IllegalStateException(error);
              }
            });
    return ParentCommands.Member.fixed(
        boot,
        selectedReview,
        input.agent(),
        target.role().definition().id(),
        target.profile().id(),
        "plan-http",
        input.task(),
        input.expected(),
        () -> {
          selectedReview.current().run();
          automatic.check(input.account(), input.model());
          administration.requireExternal(target);
          if (!profile.equals(binding(target, owner))
              || !grants.book.managed(profile.billingScope()))
            throw new DelegationProblem(Code.PROFILE_REVOKED);
          grants.withFence(grant, () -> {});
        });
  }

  @Override
  public Object dispatch(
      ReadingRun parent,
      dev.mikoto2000.rei.modeloptions.ModelCallReservation reservation,
      Runnable active,
      dev.mikoto2000.rei.toolcontract.StandingPlanDispatch.Input input) {
    SubAgentRunner.requireStandingParent(parent);
    var command = dev.mikoto2000.rei.storage.ParentActivation.current();
    if (command != null) {
      if (java.util.Set.of("scheduler", "dot").contains(command.subject()))
        throw new DelegationProblem(Code.PROFILE_DENIED);
      command.verify(parent.runId(), parent.projectId(), parent.conversationId());
      administration.registerParentAuthority(command.authority());
    }
    automatic.check(input.account(), input.model());
    if (reservation == null || reservation.tokenLimitEnabled() || input.expected() == null)
      throw new DelegationProblem(Code.PROFILE_DENIED);
    active.run();
    var target = administration.external(input.agent(), null);
    if (!target.profile().account().equals(input.account())
        || !target.profile().model().equals(input.model()))
      throw new DelegationProblem(Code.PROFILE_DENIED);
    if (isCopilot(target.profile())) {
      if (command == null || copilot == null || !copilot.isolated() || limited(target.profile()))
        throw new DelegationProblem(Code.PROFILE_DENIED);
      command.requireCopilot(input);
    }
    var selected = command == null ? parent : SubAgentRunner.standingChild(parent, command.child());
    var review =
        prepare(
            selected,
            input.agent(),
            input.task(),
            target.profile().id(),
            input.sources(),
            input.expected(),
            true);
    return execute(selected, review.plan(), reservation, active, parent);
  }

  /** The selected host alone connects this immutable manual plan to a parent slot. */
  public record ReviewTicket(
      Review plan, String snapshot, String digest, String role, String account) {}

  public record ReviewSource(String id, String path, String digest, String text) {
    @Override
    public String toString() {
      return "protected review source";
    }
  }

  public void installReviewHost(
      dev.mikoto2000.rei.storage.ParentBoot boot, javax.sql.DataSource source) {
    if (!boot.manages(database) || !boot.uses(source) || !approvals.usesReviewSource(source))
      throw new DelegationProblem(Code.CAPABILITY_UNVERIFIED);
    administration.registerParentAuthority(boot);
  }

  public record ProposalIdentity(
      String agent,
      String profile,
      String role,
      String model,
      String registration,
      String scope,
      String revision,
      String runtime,
      String route) {}

  public ProposalIdentity proposalIdentity(ReadingRun owner, String agent, String profile) {
    var resolved = administration.external(agent, profile);
    if (copilot == null
        || !copilot.isolated()
        || !isCopilot(resolved.profile())
        || limited(resolved.profile())
        || !resolved.policy().grants().isEmpty()
        || !resolved.profile().id().equals(profile)
        || !resolved.role().definition().requestedTools().isEmpty())
      throw new DelegationProblem(Code.PROFILE_DENIED);
    var fixed = binding(resolved, owner);
    var install = copilotBinding(resolved.profile());
    return new ProposalIdentity(
        agent,
        profile,
        resolved.role().definition().id(),
        fixed.model(),
        fixed.registration(),
        fixed.billingScope(),
        fixed.revision(),
        install.identity(),
        install.billingRoute());
  }

  public ReviewTicket planProposal(
      ReadingRun selected,
      ProposalIdentity identity,
      String slot,
      String input,
      String path,
      String baseline) {
    SubAgentRunner.requireShellDelegationOwner(selected);
    if (!identity.equals(proposalIdentity(selected, identity.agent(), identity.profile()))
        || !slot.matches("[0-9a-f]{64}")
        || dev.mikoto2000.rei.storage.ParentActivation.current() != null
        || dev.mikoto2000.rei.subagent.ExternalDelegationContentGuard.hasUnmaskedCredentials(input))
      throw new DelegationProblem(Code.PROFILE_DENIED);
    var owner =
        SubAgentRunner.shellDelegationOwner(
            selected, dev.mikoto2000.rei.storage.ParentActivation.proposalChild(slot));
    var resolved = administration.external(identity.agent(), identity.profile());
    var profile = binding(resolved, owner);
    var frozen =
        freeze(owner, resolved, profile, input, List.of(path), null, "proposal/v1/" + slot);
    var doc = disclosure.restore(owner, frozen.reference());
    if (doc.sources().size() != 1
        || doc.sources().getFirst().redacted()
        || !doc.sources().getFirst().sha256().equals(baseline)
        || !doc.task().equals(input)) throw new DelegationProblem(Code.CONFLICT);
    var review = offer(owner, resolved, profile, frozen, null);
    return new ReviewTicket(
        review,
        frozen.reference().encoded(),
        ledger.inspect(PlanDisclosure.scope(owner), review.plan()).orElseThrow().digest(),
        identity.role(),
        profile.account());
  }

  public ParentCommands.Call proposalCall(
      ReviewTicket ticket, ProposalIdentity identity, String input) {
    try {
      return new ParentCommands.Call(
          "implementation",
          "delegateTask",
          dev.mikoto2000.rei.storage.StorageDatabase.JSON.writeValueAsString(
              Map.of(
                  "backendId",
                  "copilot",
                  "agent",
                  identity.agent(),
                  "task",
                  input,
                  "modelId",
                  identity.model(),
                  "accountRef",
                  ticket.account(),
                  "sourceRefs",
                  List.of(ticket.snapshot()),
                  "expectedOutput",
                  ticket.digest())));
    } catch (java.io.IOException failure) {
      throw new DelegationProblem(Code.CONFLICT);
    }
  }

  public String submitProposal(
      ReadingRun owner,
      String slot,
      ReviewTicket ticket,
      ProposalIdentity identity,
      String input,
      Runnable current,
      java.util.function.Consumer<String> validate) {
    var command = dev.mikoto2000.rei.storage.ParentActivation.current();
    if (command == null
        || !identity.equals(proposalIdentity(owner, identity.agent(), identity.profile())))
      throw new DelegationProblem(Code.PROFILE_DENIED);
    command.requireProposal(slot, proposalCall(ticket, identity, input));
    var scope = PlanDisclosure.scope(owner);
    var id = ticket.plan().plan();
    var plan = ledger.protectedPlan(scope, id);
    var saved = activations.get(scope, id);
    var ref = ProtectedDelegationSnapshots.Ref.parse(ticket.snapshot());
    var document = disclosure.restore(owner, ref);
    if (!saved.agent().equals(identity.agent())
        || !saved.profile().equals(identity.profile())
        || !saved.approval().equals(ticket.plan().approval())
        || !plan.snapshotDigest().equals(ref.sha256())
        || !plan.snapshotRef().equals(ref.id())
        || !plan.payloadDigests().equals(List.of(ticket.plan().payloadDigest()))
        || !document.task().equals(input)
        || !("proposal/v1/" + slot).equals(document.goal()))
      throw new DelegationProblem(Code.CONFLICT);
    current.run();
    ledger
        .forParent(command)
        .bindProposal(scope, id, saved.agent(), saved.profile(), ticket.digest());
    var body = new java.util.concurrent.atomic.AtomicReference<String>();
    execute(
        owner,
        id,
        null,
        current,
        null,
        text -> {
          validate.accept(text);
          body.set(text);
        });
    return java.util.Objects.requireNonNull(body.get());
  }

  public ReviewTicket planReview(
      ReadingRun owner,
      String subject,
      String agent,
      String profile,
      String task,
      List<String> paths,
      java.util.function.Consumer<List<ReviewSource>> verify) {
    SubAgentRunner.requireShellDelegationOwner(owner);
    var resolved = administration.external(agent, profile);
    if (!subject.matches("review/v1/[0-9a-f]{64}")
        || !profile.equals(resolved.profile().id())
        || !"plan-http".equals(resolved.profile().type())
        || !resolved.policy().grants().isEmpty()
        || dev.mikoto2000.rei.storage.ParentActivation.current() != null)
      throw new DelegationProblem(Code.PROFILE_DENIED);
    var binding = binding(resolved, owner);
    var frozen = freeze(owner, resolved, binding, task, paths, null, subject);
    verify.accept(reviewSources(disclosure.restore(owner, frozen.reference())));
    var review = offer(owner, resolved, binding, frozen, null);
    var attempt = ledger.inspect(PlanDisclosure.scope(owner), review.plan()).orElseThrow();
    return new ReviewTicket(
        review,
        frozen.reference().encoded(),
        attempt.digest(),
        resolved.role().definition().id(),
        binding.account());
  }

  private static List<ReviewSource> reviewSources(PlanDisclosure.Document document) {
    return document.sources().stream()
        .map(s -> new ReviewSource(s.referenceId(), s.path(), s.sha256(), s.content()))
        .toList();
  }

  public List<ReviewSource> reviewSources(
      ReadingRun owner,
      String subject,
      ReviewTicket ticket,
      String agent,
      String profile,
      boolean current,
      boolean prepare) {
    SubAgentRunner.requireShellDelegationOwner(owner);
    var scope = PlanDisclosure.scope(owner);
    String id = ticket.plan().plan();
    var plan = ledger.protectedPlan(scope, id);
    var saved = activations.previous(scope, id);
    var attempt = ledger.inspect(scope, id).orElseThrow();
    var ref = ProtectedDelegationSnapshots.Ref.parse(ticket.snapshot());
    var doc = disclosure.restore(owner, ref);
    if (!subject.startsWith("review/v1/")
        || !ledger.fixedReview(id)
        || !ticket.digest().equals(attempt.digest())
        || !ticket.plan().approval().equals(saved.approval())
        || !plan.snapshotRef().equals(ref.id())
        || !plan.snapshotDigest().equals(ref.sha256())
        || !doc.goal().equals(subject)
        || !doc.agent().equals(agent)
        || !saved.agent().equals(agent)
        || !saved.profile().equals(profile)
        || !owner.runId().equals(saved.run())
        || !doc.run().equals(owner.runId())
        || !plan.admissionKey().equals(owner.runId())
        || !plan.payloadDigests().equals(List.of(ticket.plan().payloadDigest())))
      throw new DelegationProblem(Code.CONFLICT);
    if (current) {
      var resolved = administration.external(agent, profile);
      if (!doc.profile().equals(binding(resolved, owner))
          || !ticket.role().equals(resolved.role().definition().id())
          || !resolved.policy().grants().isEmpty()
          || !"plan-http".equals(resolved.profile().type()))
        throw new DelegationProblem(Code.PROFILE_REVOKED);
      for (var source : doc.sources()) {
        if (!resolved.policy().permitsSource(source.path()))
          throw new DelegationProblem(Code.PROFILE_REVOKED);
        permissions.recheckPlan(
            "readFile", owner.projectRoot().resolve(source.path()).toString(), owner);
      }
      permissions.recheckPlan(tool(resolved), ticket.plan().payloadDigest(), owner);
      if (prepare) {
        try {
          approvals.prepareFixed(owner, approval(attempt, plan), saved.approval());
        } catch (IllegalStateException e) {
          throw new DelegationProblem(Code.APPROVAL_REQUIRED);
        }
      } else approvals.requirePrepared(owner, approval(attempt, plan), saved.approval());
    }
    return reviewSources(doc);
  }

  public void withReviewDecision(ReadingRun owner, ReviewTicket ticket, Runnable action) {
    var scope = PlanDisclosure.scope(owner);
    var id = ticket.plan().plan();
    approvals.withPreparedFence(
        owner,
        approval(ledger.inspect(scope, id).orElseThrow(), ledger.protectedPlan(scope, id)),
        ticket.plan().approval(),
        action);
  }

  public String runReview(
      ReadingRun owner,
      ReviewTicket ticket,
      Runnable current,
      java.util.function.Consumer<String> validate) {
    var command = dev.mikoto2000.rei.storage.ParentActivation.current();
    if (command == null
        || !command.subject().startsWith("review/v1/")
        || !command.child().equals(owner.runId())) throw new DelegationProblem(Code.PROFILE_DENIED);
    var scope = PlanDisclosure.scope(owner);
    String id = ticket.plan().plan();
    var activation = activations.get(scope, id);
    current.run();
    ledger
        .forParent(command)
        .bindFixedReview(scope, id, activation.agent(), activation.profile(), ticket.digest());
    var body = new java.util.concurrent.atomic.AtomicReference<String>();
    execute(
        owner,
        id,
        null,
        current,
        null,
        text -> {
          validate.accept(text);
          body.set(text);
        });
    return java.util.Objects.requireNonNull(body.get());
  }

  public SqliteDelegationLedger.Attempt reviewAttempt(
      ReadingRun owner, ReviewTicket ticket, boolean cancel) {
    var scope = PlanDisclosure.scope(owner);
    String id = ticket.plan().plan();
    if (!ledger.fixedReview(id)
        || !owner.runId().equals(activations.previous(scope, id).run())
        || !ledger.inspect(scope, id).orElseThrow().digest().equals(ticket.digest()))
      throw new DelegationProblem(Code.CONFLICT);
    if (cancel) ledger.stop(scope, id);
    return ledger.inspect(scope, id).orElseThrow();
  }

  private Object execute(
      ReadingRun selected,
      String id,
      dev.mikoto2000.rei.modeloptions.ModelCallReservation parentBudget,
      Runnable active,
      ReadingRun parent) {
    return execute(selected, id, parentBudget, active, parent, null);
  }

  private Object execute(
      ReadingRun selected,
      String id,
      dev.mikoto2000.rei.modeloptions.ModelCallReservation parentBudget,
      Runnable active,
      ReadingRun parent,
      java.util.function.Consumer<String> validateReview) {
    var scope = PlanDisclosure.scope(selected);
    var command = dev.mikoto2000.rei.storage.ParentActivation.current();
    var ledger = command == null ? this.ledger : this.ledger.forParent(command);
    var activation = activations.get(scope, id);
    var owner =
        parentBudget == null
            ? SubAgentRunner.shellDelegationOwner(selected, activation.run())
            : selected;
    var plan = ledger.protectedPlan(scope, id);
    var attempt = ledger.inspect(scope, id).orElseThrow();
    if (attempt.state() != SqliteDelegationLedger.State.PREPARED
        && attempt.state() != SqliteDelegationLedger.State.READY)
      throw new DelegationProblem(Code.CONFLICT);
    var resolved = administration.external(activation.agent(), activation.profile());
    var frozen =
        disclosure.restore(
            owner, new ProtectedDelegationSnapshots.Ref(plan.snapshotRef(), plan.snapshotDigest()));
    boolean business = validateReview != null;
    boolean proposal = plan.planRef().startsWith("copilot-v1:proposal:");
    if (proposal || frozen.goal().startsWith("proposal/v1/")) {
      if (!proposal
          || !business
          || !frozen.goal().startsWith("proposal/v1/")
          || !isCopilot(resolved.profile())
          || !copilot.isolated()
          || limited(resolved.profile())
          || command == null
          || !"implementation".equals(command.subject())
          || !command.child().equals(owner.runId())
          || parentBudget != null
          || !resolved.policy().grants().isEmpty())
        throw new DelegationProblem(Code.PROFILE_DENIED);
    } else if (business != frozen.goal().startsWith("review/v1/")
        || business != plan.planRef().startsWith("fixed-review:")
        || business && (command == null || !command.subject().equals(frozen.goal())))
      throw new DelegationProblem(Code.PROFILE_DENIED);
    if ((parentBudget == null
            ? java.util.Set.of("parent-run", "goal", "dag", "scheduler", "dot")
                .contains(frozen.goal())
            : !frozen.goal().equals(parentSubject()))
        || !frozen.run().equals(owner.runId())
        || !frozen.agent().equals(activation.agent())
        || !frozen.profile().equals(binding(resolved, owner)))
      throw new DelegationProblem(Code.PROFILE_REVOKED);
    var request = PlanDisclosure.fixed(frozen);
    var rules = rules(resolved, frozen);
    boolean workflow = plan.planRef().startsWith("review-v1:");
    boolean nativeTurn = resolved.profile().spawned();
    if (claude(resolved.profile()) != plan.planRef().startsWith("claude-v1:")
        || cli(resolved.profile()) != plan.planRef().startsWith("cli-v1:")
        || app(resolved) != plan.planRef().startsWith("app-v1:")
        || isCopilot(resolved.profile()) != plan.planRef().startsWith("copilot-v1:"))
      throw new DelegationProblem(Code.PROFILE_REVOKED);
    var expectedSlots = workflow || nativeTurn ? rules.slots() : List.of(request.payloadDigest());
    if (!plan.payloadDigests().equals(expectedSlots)) throw new DelegationProblem(Code.CONFLICT);
    var extra = limited(resolved.profile()) ? responses.get(id) : null;
    boolean sourcePlan =
        plan.planRef().startsWith("app-v1:source:")
            || plan.planRef().startsWith("copilot-v1:source:");
    if (limited(resolved.profile()) || sourcePlan)
      SourceDisclosure.require(
          extra != null && parentBudget == null && command == null && sourcePlan);
    var pendingResume = copilot != null && copilot.isolated() ? retention.waiting(id) : null;
    var resume = pendingResume == null ? null : pendingResume.value();
    if (frozen.goal().startsWith("continue/") || resume != null) {
      if (resume == null
          || !isCopilot(resolved.profile())
          || !copilot.isolated()
          || !resume.goal().equals(frozen.goal())
          || command != null
          || extra != null
          || parentBudget != null) throw new DelegationProblem(Code.PROFILE_DENIED);
    }
    var capture =
        isCopilot(resolved.profile())
                && copilot.isolated()
                && extra == null
                && command == null
                && !business
                && frozen.goal().equals("manual")
                && resolved.policy().grants().isEmpty()
            ? new dev.mikoto2000.rei.copilot.CopilotHistory()
            : null;
    var captureAccounting =
        capture == null
            ? null
            : new java.util.concurrent.atomic.AtomicReference<CopilotSnapshot.ObservedAccounting>();
    int slots = extra == null ? expectedSlots.size() : 2;
    var decision = approval(attempt, plan);
    Runnable recheck =
        () -> {
          active.run();
          if (pendingResume != null) requireOrigin(owner, pendingResume);
          if (!frozen.goal().startsWith("manual-retry-"))
            ledger.requireAdmission(scope, frozen.profile().billingScope());
          administration.requireExternal(resolved);
          if (extra != null) SourceDisclosure.require(limited(resolved.profile()));
          if (tokenCeiling.getAsLong() > 0
              || (callCeiling.getAsInt() > 0 && callCeiling.getAsInt() < slots))
            throw new DelegationProblem(Code.PROFILE_DENIED);
          if (!frozen.profile().equals(binding(resolved, owner)))
            throw new DelegationProblem(Code.PROFILE_REVOKED);
          for (var source : frozen.sources()) {
            if (!resolved.policy().permitsSource(source.path()))
              throw new DelegationProblem(Code.PROFILE_DENIED);
            permissions.recheckPlan(
                "readFile", owner.projectRoot().resolve(source.path()).toString(), owner);
          }
          permissions.recheckPlan(
              tool(resolved),
              nativeTurn ? expectedSlots.getFirst() : request.payloadDigest(),
              owner);
        };
    recheck.run();
    var standing =
        activation.approval().equals("standing-" + id)
            ? grants.matching(owner, resolved, frozen.profile(), frozen)
            : null;
    if (isCopilot(resolved.profile())
        && (parentBudget != null || standing != null)
        && (command == null
            || !command.subject().equals("parent-run")
            || !copilot.isolated()
            || !frozen.goal().equals("parent-run")))
      throw new DelegationProblem(Code.PROFILE_DENIED);
    if (parentBudget != null && standing == null) throw new DelegationProblem(Code.PROFILE_DENIED);
    var parentSession = new java.util.concurrent.atomic.AtomicReference<Map<String, String>>();
    if (command != null)
      command.requireProjection(() -> {
        if (isCopilot(resolved.profile()))
          ledger.requireCopilotIssue(scope, id, ledger.copilotSession(scope, id).get("operation"));
        if (isCopilot(resolved.profile())
            && !ledger.copilotSession(scope, id).equals(parentSession.get()))
          throw new DelegationProblem(Code.CONFLICT);
        recheck.run();
        if (business) approvals.requirePrepared(owner, decision, activation.approval());
        else grants.withFence(standing, () -> {});
      });
    var counters =
        parentBudget != null
            ? parentBudget
            : dev.mikoto2000.rei.subagent.StandaloneSubAgentBudget.forFixedPlan(
                slots, callCeiling.getAsInt(), tokenCeiling.getAsLong());
    Instant authorizedUntil = plan.deadline();
    if (standing == null) {
      DelegationApprovalPort.Receipt receipt;
      try {
        receipt = approvals.prepareFixed(owner, decision, activation.approval());
      } catch (IllegalStateException failure) {
        if (pendingResume != null) pendingResume.requireLive();
        throw new DelegationProblem(Code.APPROVAL_REQUIRED);
      }
      if (!PlanDisclosure.PRINCIPAL.equals(receipt.approver()))
        throw new DelegationProblem(Code.APPROVAL_REQUIRED);
      if (receipt.deadline().isBefore(authorizedUntil)) authorizedUntil = receipt.deadline();
      if (pendingResume != null) pendingResume.restrict(authorizedUntil);
      if (extra != null) extra.beforeReservation();
      String reservation = activations.reserve(activation, slots, counters);
      ledger.approveProtected(
          scope,
          id,
          attempt.digest(),
          receipt.id(),
          reservation,
          receipt.deadline(),
          clock.instant());
    } else {
      if (nativeTurn && standing.grant().expires().isBefore(authorizedUntil))
        authorizedUntil = standing.grant().expires();
      approvals.prepareFixed(standing.approver(), standing.binding(), standing.decision());
      var reservation = activations.reserve(activation, slots, counters);
      ledger.prepareGranted(
          scope,
          id,
          attempt.digest(),
          standing.lineage(),
          standing.digest(),
          activation.run(),
          reservation,
          clock.instant());
    }
    var now = clock.instant();
    var timeout = configuredTimeout(resolved);
    if (nativeTurn) {
      var remaining = Duration.between(now, authorizedUntil);
      if (remaining.isNegative() || remaining.isZero()) throw new DelegationProblem(Code.TIMEOUT);
      timeout = java.util.Collections.min(List.of(timeout, remaining, Duration.ofMinutes(5)));
    } else if (timeout.compareTo(Duration.ofSeconds(25)) > 0) {
      timeout = Duration.ofSeconds(25);
    }
    var deadline = now.plus(timeout);
    long monotonicDeadline = System.nanoTime() + timeout.toNanos();
    java.util.function.Supplier<Duration> remaining =
        () -> {
          Duration wall = Duration.between(clock.instant(), deadline);
          Duration monotonic = Duration.ofNanos(monotonicDeadline - System.nanoTime());
          return wall.compareTo(monotonic) < 0 ? wall : monotonic;
        };
    var lease = ledger.acquire(scope, id, UUID.randomUUID().toString(), now, timeout);
    java.util.function.Consumer<Runnable> fence =
        start ->
            administration.withExternalFence(
                resolved,
                () -> {
                  recheck.run();
                  Runnable current =
                      () -> {
                        ledger.requireLiveLease(lease, clock.instant());
                        start.run();
                      };
                  if (resume != null) {
                    var original = activations.get(scope, resume.original().id());
                    approvals.withPreparedFence(
                        SubAgentRunner.shellDelegationOwner(owner, original.run()),
                        approval(
                            resume.original(), ledger.protectedPlan(scope, resume.original().id())),
                        original.approval(),
                        () ->
                            approvals.withPreparedFence(
                                owner, decision, activation.approval(), current));
                  } else if (standing == null)
                    approvals.withPreparedFence(owner, decision, activation.approval(), current);
                  else grants.withFence(standing, current);
                });
    var outcomes =
        new ProtectedPlanOutcomes(
            snapshots, scope, id, frozen, resolved.role().definition(), clock, validateReview);
    Runnable currentPolicy =
        () -> {
          recheck.run();
          if (standing == null) approvals.requirePrepared(owner, decision, activation.approval());
          else grants.withFence(standing, () -> {});
        };
    if (extra != null) {
      boolean ready = false;
      try {
        extra.bind(
            ledger,
            lease,
            attempt.digest(),
            plan.exposureScope(),
            remaining,
            () ->
                disclosure.restore(
                    owner,
                    new ProtectedDelegationSnapshots.Ref(
                        plan.snapshotRef(), plan.snapshotDigest())),
            currentPolicy,
            fence);
        ready = true;
      } finally {
        if (!ready) {
          responses.remove(id, extra);
          try {
            ledger.stop(scope, id);
          } finally {
            extra.close();
          }
        }
      }
    }
    FixedSnapshotBackend.Operation operation =
        claude(resolved.profile())
            ? ClaudeCodeSnapshot.operation(
                claudeInstall(resolved.profile()),
                frozen,
                expectedSlots.getFirst(),
                database,
                ledger,
                lease,
                outcomes,
                clock,
                remaining,
                Math.min(
                    execution.maxOutputBytes(), ProtectedDelegationSnapshots.MAX_PAYLOAD_BYTES),
                fence,
                currentPolicy)
            : cli(resolved.profile())
                ? CodexCliSnapshot.operation(
                    client,
                    cliInstall(
                        resolved.profile(),
                        frozen.profile().registration(),
                        frozen.profile().billingScope()),
                    frozen,
                    expectedSlots.getFirst(),
                    database,
                    ledger,
                    lease,
                    outcomes,
                    clock,
                    remaining,
                    Math.min(
                        execution.maxOutputBytes(), ProtectedDelegationSnapshots.MAX_PAYLOAD_BYTES),
                    fence,
                    currentPolicy)
                : isCopilot(resolved.profile())
                    ? CopilotSnapshot.operation(
                        copilot,
                        copilotBinding(resolved.profile()),
                        database,
                        extra == null ? ledger : extra.ledger(),
                        lease,
                        frozen,
                        expectedSlots.getFirst(),
                        outcomes,
                        clock,
                        remaining,
                        execution.maxOutputBytes(),
                        extra == null ? fence : extra::gated,
                        extra == null ? currentPolicy : extra::check,
                        extra,
                        capture,
                        captureAccounting,
                        pendingResume)
                    : nativeTurn
                        ? AppServerSnapshot.operation(
                            client,
                            runtime.orElseThrow(),
                            ledger,
                            lease,
                            frozen,
                            expectedSlots.getFirst(),
                            outcomes,
                            clock,
                            remaining,
                            Math.min(
                                execution.maxOutputBytes(),
                                ProtectedDelegationSnapshots.MAX_PAYLOAD_BYTES),
                            fence,
                            currentPolicy,
                            extra)
                        : workflow
                            ? new PlanReviewWorkflow(
                                client,
                                ledger,
                                snapshots,
                                lease,
                                owner,
                                resolved.role().definition(),
                                rules,
                                clock,
                                timeout,
                                fence)
                            : new PlanHttpOperation(
                                client,
                                request,
                                ledger,
                                lease,
                                outcomes,
                                clock,
                                timeout,
                                Math.min(
                                    execution.maxOutputBytes(),
                                    ProtectedDelegationSnapshots.MAX_PAYLOAD_BYTES),
                                fence);
    var bound =
        new FixedSnapshotBackend.Binding(
            plan.model(),
            activation.agent(),
            frozen.task(),
            scope.project(),
            scope.session(),
            operation,
            resolved.profile().type());
    dev.mikoto2000.rei.subagent.delegation.AgentBackend.Run running;
    try {
      running =
          administration.startExternal(
              resolved, frozen.task(), parent == null ? owner : parent, bound, parentBudget);
    } catch (RuntimeException | Error refused) {
      if (pendingResume != null) retention.release(id, pendingResume);
      if (extra != null) {
        responses.remove(id, extra);
        extra.close();
      }
      operation.stop();
      throw refused;
    }
    try {
      if (command != null) command.cancelWith(running.cancel());
      var pending = running.result().toCompletableFuture();
      var result =
          nativeTurn
              ? pending.get(Math.max(0, remaining.get().toNanos()), TimeUnit.NANOSECONDS)
              : pending.get();
      if (command != null) {
        recheck.run();
        if (isCopilot(resolved.profile())) {
          var proof = ledger.copilotSession(scope, id);
          if (proof.containsKey("observationAfterClose")
              || !proof.containsKey("idle_event")
              || !"RECEIVED".equals(proof.get("stage"))) throw new DelegationProblem(Code.CONFLICT);
          ledger.requireCopilotIssue(scope, id, proof.get("operation"));
          parentSession.set(proof);
        }
        command.adopt();
      }
      if (extra != null) extra.requireDelivery();
      if (capture != null) {
        boolean retained = false;
        if (capture.complete()) {
          var saved =
              ledger.inspect(scope, id).orElseThrow(() -> new DelegationProblem(Code.CONFLICT));
          if (saved.state() == SqliteDelegationLedger.State.UNKNOWN)
            throw new DelegationProblem(Code.OUTCOME_UNKNOWN);
          if (saved.state() == SqliteDelegationLedger.State.STOPPED
              || Thread.currentThread().isInterrupted())
            throw new DelegationProblem(Code.CANCEL_REQUESTED);
          var journal = ledger.copilotSession(scope, id);
          var candidate =
              new CopilotContinuation(
                  saved, journal, capture, new java.util.concurrent.atomic.AtomicBoolean());
          candidate.verify(ledger, scope);
          var adopted = saved.operations().getFirst();
          outcomes.requireCommittedSummary(adopted, result);
          ledger.requireManualCopilotAccounting(scope, id);
          var accounting = captureAccounting.get();
          if (accounting == null) throw new DelegationProblem(Code.CONFLICT);
          accounting.requirePreserved(journal, adopted.observedTokens());
          retained = retention.keep(candidate, authorizedUntil);
        }
        return Map.of(
            "attempt",
            id,
            "state",
            result.status().name(),
            "summary",
            result.output(),
            "continuationRetention",
            retained ? "CANDIDATE" : "NOT_RETAINED",
            "continuationLimit",
            CopilotRetention.LIMIT);
      }
      return Map.of("attempt", id, "state", result.status().name(), "summary", result.output());
    } catch (TimeoutException elapsed) {
      running.cancel().run();
      var state = ledger.inspect(scope, id).orElseThrow().state();
      if (extra == null && state == SqliteDelegationLedger.State.COMPLETE) {
        // Adoption committed just before timeout, but the future has not yet been delivered.
        var report =
            new PlanAttemptAdministration(ledger, clock)
                .apply(
                    selected,
                    id,
                    dev.mikoto2000.rei.toolcontract.DelegationAttemptControl.Action.SHOW);
        return Map.of(
            "attempt",
            id,
            "state",
            "COMPLETED",
            "summary",
            report.operations().getFirst().summary());
      }
      throw new DelegationProblem(
          state == SqliteDelegationLedger.State.UNKNOWN ? Code.OUTCOME_UNKNOWN : Code.TIMEOUT);
    } catch (InterruptedException stopped) {
      running.cancel().run();
      Thread.currentThread().interrupt();
      throw new DelegationProblem(Code.CANCEL_REQUESTED);
    } catch (java.util.concurrent.ExecutionException failed) {
      var saved = ledger.inspect(scope, id).orElseThrow();
      var cause = DelegationProblem.find(failed);
      if (extra != null && extra.failure() != null && saved.operations().size() == 1)
        throw new DelegationProblem(extra.failure());
      throw new DelegationProblem(
          saved.state() == SqliteDelegationLedger.State.UNKNOWN
              ? Code.OUTCOME_UNKNOWN
              : Code.UNAVAILABLE,
          cause == null ? null : cause.reason());
    } finally {
      if (pendingResume != null) retention.release(id, pendingResume);
      if (extra != null) {
        extra.close();
        responses.remove(id, extra);
      }
      if (command != null) command.finished();
      if (parentBudget != null || business)
        activations.reportParentUsage(
            activation, ledger.inspect(scope, id).orElseThrow(), counters);
    }
  }

  private Duration configuredTimeout(DelegationAdministration.External resolved) {
    return java.util.Collections.min(
        List.of(
            execution.timeout(),
            resolved.role().definition().timeout(),
            resolved.policy().timeout()));
  }

  private static DelegationApprovalPort.Binding approval(
      SqliteDelegationLedger.Attempt attempt, SqliteDelegationLedger.Plan plan) {
    return new DelegationApprovalPort.Binding(attempt.id(), attempt.digest(), plan.deadline());
  }
}
