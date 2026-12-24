package dev.mikoto2000.rei.copilot;

import dev.mikoto2000.rei.modeloptions.CopilotDelegationCatalog;
import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import dev.mikoto2000.rei.toolcontract.DelegationProblem.Code;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Service;

@Service
@EnableConfigurationProperties(CopilotSettings.class)
public final class CopilotDelegation implements CopilotDelegationCatalog {
  public record Binding(
      String environment,
      String account,
      String registration,
      String scope,
      String billingRoute,
      String model,
      String identity) {}

  private record Target(
      CopilotSettings.Environment environment,
      CopilotSettings.Install install,
      CopilotSettings.Account account) {
    String generation() {
      return CopilotAccounts.key(
          "github.com",
          account.principal().toLowerCase(Locale.ROOT),
          account.generation(),
          account.credentialSha256());
    }

    String scope() {
      return "copilot-"
          + CopilotAccounts.key("github.com", account.billingOwner().toLowerCase(Locale.ROOT));
    }

    String key() {
      return CopilotAccounts.key(
          CopilotInstallation.SDK_VERSION,
          environment.id(),
          environment.account(),
          generation(),
          scope(),
          environment.billingRoute(),
          install.id(),
          install.distributionSha256(),
          install.runtime().directory().toString(),
          install.runtime().classifier(),
          install.runtime().version(),
          install.runtime().treeSha256());
    }
  }

  interface Launcher {
    CopilotRuntime open(
        CopilotInstallation installation,
        String token,
        Duration remaining,
        BooleanSupplier stopped);
  }

  interface Isolated extends Launcher {
    CopilotSource.Endpoint bind(CopilotRuntime runtime, CopilotSource.Request request);
  }

  public boolean isolated() {
    return launcher instanceof Isolated;
  }

  CopilotSource.Endpoint endpoint(CopilotRuntime runtime, CopilotSource.Request request) {
    if (!(launcher instanceof Isolated controlled)) throw unavailable();
    return controlled.bind(runtime, request);
  }

  private final CopilotSettings settings;
  private final Clock clock;
  private final Launcher launcher;

  private record Discovery(java.util.UUID generation, Models models) {}

  private final Map<String, Discovery> cache = new ConcurrentHashMap<>();

  @org.springframework.beans.factory.annotation.Autowired
  public CopilotDelegation(CopilotSettings settings, Clock clock) {
    this(settings, clock, CopilotRuntime::owned);
  }

  CopilotDelegation(CopilotSettings settings, Clock clock, Launcher launcher) {
    this.settings = settings;
    this.clock = clock;
    this.launcher = launcher;
  }

  public CopilotSettings settings() {
    return settings;
  }

  @Override
  public String authentication(String environment, String account) {
    try {
      var t = target(environment, account);
      CopilotAccounts.token(t.account());
      return "REGISTERED";
    } catch (DelegationProblem missing) {
      return missing.code().name();
    }
  }

  private static <T> T find(List<T> items, Function<T, String> id, String ref) {
    if (ref == null) throw unavailable();
    var found = items.stream().filter(item -> ref.equals(id.apply(item))).toList();
    if (found.size() != 1) throw unavailable();
    return found.getFirst();
  }

  private Target target(String environment, String account) {
    if (!settings.enabled()) throw new DelegationProblem(Code.DISABLED);
    var e = find(settings.environments(), CopilotSettings.Environment::id, environment);
    if (!java.util.Objects.equals(e.account(), account)) throw unavailable();
    var a = find(settings.accounts(), CopilotSettings.Account::id, account);
    var i = find(settings.installations(), CopilotSettings.Install::id, e.installRef());
    if (i.runtime() == null
        || i.runtime().directory() == null
        || !hash(i.distributionSha256())
        || !hash(i.runtime().treeSha256())
        || !id(a.generation())
        || !id(a.principal())
        || !id(a.billingOwner())
        || !id(e.billingRoute())
        || !hash(a.credentialSha256())) throw unavailable();
    return new Target(e, i, a);
  }

  private static boolean hash(String value) {
    return value != null && value.matches("[a-f0-9]{64}");
  }

  private static boolean id(String value) {
    return value != null && value.matches("[a-zA-Z0-9_.-]{1,128}");
  }

  private static DelegationProblem unavailable() {
    return new DelegationProblem(Code.CAPABILITY_UNVERIFIED);
  }

  @Override
  public Models models(String environment, String account, boolean refresh, boolean offline) {
    if (refresh && offline) throw new DelegationProblem(Code.MODEL_FLAGS_CONFLICT);
    var t = target(environment, account);
    var key = t.key();
    String token = CopilotAccounts.token(t.account());
    var cached = cache.get(key);
    var old = cached == null ? null : cached.models();
    boolean stale = old == null || !old.fetchedAt().plusSeconds(300).isAfter(clock.instant());
    if (offline || !refresh && !stale)
      return old == null
          ? new Models("UNVERIFIED", "NONE", null, true, List.of())
          : new Models(old.state(), "CACHE", old.fetchedAt(), stale, old.ids());
    if (!t.environment().metadataAllowed()) throw unavailable();
    var ticket = new Discovery(java.util.UUID.randomUUID(), null);
    cache.put(key, ticket);
    try (var runtime =
        launcher.open(t.install().runtime(), token, Duration.ofSeconds(15), () -> false)) {
      runtime.start();
      authenticate(runtime, t);
      var ids =
          runtime.await(runtime.client().listModels()).stream()
              .map(com.microsoft.copilot.generated.rpc.Model::id)
              .filter(CopilotDelegation::id)
              .distinct()
              .limit(1025)
              .sorted()
              .toList();
      if (ids.size() > 1024) throw unavailable();
      CopilotAccounts.token(t.account());
      var observed =
          new Models(
              ids.isEmpty() ? "EMPTY" : "AVAILABLE", "COPILOT_SDK", clock.instant(), false, ids);
      if (!cache.replace(key, ticket, new Discovery(ticket.generation(), observed)))
        throw new DelegationProblem(Code.PROFILE_REVOKED);
      return observed;
    } catch (IllegalStateException failure) {
      throw new DelegationProblem(Code.UNAVAILABLE);
    }
  }

  private static void authenticate(CopilotRuntime runtime, Target target) {
    var auth = runtime.await(runtime.client().getAuthStatus());
    if (!auth.isAuthenticated()
        || !"github.com".equalsIgnoreCase(auth.getHost())
        || !target.account().principal().equalsIgnoreCase(auth.getLogin()))
      throw CopilotAccounts.revoked();
  }

  public String scope(String environment, String account) {
    return target(environment, account).scope();
  }

  public Binding bind(String environment, String account, String route, String model) {
    var t = target(environment, account);
    if (!route.equals(t.environment().billingRoute())
        || !t.environment().models().contains(model)
        || !hash(t.environment().activationEvidenceSha256())) throw unavailable();
    var binding =
        new Binding(
            environment,
            account,
            t.generation(),
            t.scope(),
            route,
            model,
            CopilotAccounts.key(t.key(), t.environment().activationEvidenceSha256(), model));
    CopilotEvidence.require(t.environment(), binding, t.install(), t.account(), clock.instant());
    var observed = models(environment, account, false, true);
    if (observed.stale() || !observed.ids().contains(model))
      throw new DelegationProblem(Code.MODEL_DENIED);
    return binding;
  }

  CopilotRuntime open(Binding binding, Duration remaining, BooleanSupplier stopped) {
    if (!binding.equals(
        bind(binding.environment(), binding.account(), binding.billingRoute(), binding.model())))
      throw CopilotAccounts.revoked();
    var t = target(binding.environment(), binding.account());
    return launcher.open(
        t.install().runtime(), CopilotAccounts.token(t.account()), remaining, stopped);
  }

  void verifyStarted(CopilotRuntime runtime, Binding binding) {
    runtime.verifyStarted();
    authenticate(runtime, target(binding.environment(), binding.account()));
  }
}
