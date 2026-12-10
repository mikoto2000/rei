package dev.mikoto2000.rei.subagent.delegation;

import dev.mikoto2000.rei.modeloptions.LocalDelegationModels;
import dev.mikoto2000.rei.subagent.SubAgentRunner;
import dev.mikoto2000.rei.toolcontract.CredentialMask;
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
  private final Map<String, Cached> catalogs = new ConcurrentHashMap<>();
  private final java.util.Set<String> runningPolicies = ConcurrentHashMap.newKeySet();

  DelegationAdministration(
      DelegationConfiguration config,
      DelegationService executor,
      BackendRegistry backends,
      BiFunction<String, String, LocalDelegationModels.Bound> connections,
      Clock clock) {
    this.config = config;
    this.executor = executor;
    this.backends = backends;
    this.connections = connections;
    this.clock = clock;
  }

  public DelegationConfiguration.Report validate() {
    return config.validate();
  }

  public DelegationConfiguration.Report reload() {
    return config.reload();
  }

  public boolean owns(String id) {
    return config.snapshot().agents().containsKey(id);
  }

  public List<String> agents() {
    return keys(config.snapshot().agents());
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
        default -> throw new IllegalArgumentException("DEFINITION_KIND_UNKNOWN");
      };
    }
    return switch (kind) {
      case "roles" -> {
        var role = require(snapshot.roles(), id, "ROLE_UNKNOWN");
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
      case "profiles" -> require(snapshot.profiles(), id, "PROFILE_UNKNOWN");
      case "policies" -> require(snapshot.policies(), id, "POLICY_UNKNOWN");
      case "agents" -> require(snapshot.agents(), id, "AGENT_UNKNOWN");
      default -> throw new IllegalArgumentException("DEFINITION_KIND_UNKNOWN");
    };
  }

  public Map<String, Object> status(String id) {
    var profile = require(config.snapshot().profiles(), id, "PROFILE_UNKNOWN");
    if (!profile.enabled()) return Map.of("profile", id, "state", "DISABLED");
    try {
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
          pin.capabilities());
    } catch (RuntimeException error) {
      return Map.of("profile", id, "state", statusCode(error));
    }
  }

  public Catalog models(
      String profileId, String type, String connectionId, boolean refresh, boolean offline) {
    if (refresh && offline) throw new IllegalArgumentException("MODEL_FLAGS_CONFLICT");
    if (profileId != null && (type != null || connectionId != null))
      throw new IllegalArgumentException("MODEL_TARGET_CONFLICT");
    String connection;
    String model;
    if (profileId == null) {
      if (type == null || connectionId == null)
        throw new IllegalArgumentException("MODEL_TARGET_REQUIRED");
      if (!"rei".equals(type)) throw new IllegalArgumentException("BACKEND_UNSUPPORTED");
      connection = connectionId;
      model = null;
    } else {
      var profile = require(config.snapshot().profiles(), profileId, "PROFILE_UNKNOWN");
      if (!profile.enabled()) throw new IllegalArgumentException("PROFILE_DISABLED");
      config.requireProfileAllowed(profileId);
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
      if ("PROFILE_REVOKED".equals(error.getMessage()))
        throw new IllegalStateException("PROFILE_REVOKED");
      return new Catalog(
          "UNAVAILABLE",
          prior == null ? "NONE" : "CACHE",
          connection,
          prior == null ? null : prior.fetchedAt(),
          prior != null,
          prior == null ? List.of() : prior.models());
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
    config.setDenied(profileId, deny);
    catalogs.clear();
  }

  public DelegationService.Summary plan(String id, String task, String profile, String model) {
    return prepare(config.snapshot(), id, task, profile, model).summary();
  }

  public Result run(String id, String task, String profile, String model, ReadingRun owner) {
    SubAgentRunner.requireShellDelegationOwner(owner);
    var snapshot = config.snapshot();
    var plan = prepare(snapshot, id, task, profile, model);
    String policy = snapshot.agents().get(id).policy();
    if (!runningPolicies.add(policy)) throw new IllegalStateException("POLICY_BUSY");
    AgentBackend.Run run;
    try {
      run =
          executor
              .start(
                  plan,
                  owner,
                  null,
                  null,
                  () -> config.requireAllowed(id, plan.summary().profile()),
                  ignored -> {})
              .toCompletableFuture()
              .join();
    } catch (RuntimeException | Error error) {
      runningPolicies.remove(policy);
      throw error;
    }
    var resultStage =
        run.result()
            .whenComplete((ignored, error) -> {
              runningPolicies.remove(policy);
            });
    try {
      var result = resultStage.toCompletableFuture().get();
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
      throw new IllegalStateException("CANCEL_REQUESTED");
    } catch (ExecutionException error) {
      throw new IllegalStateException("LOCAL_EXECUTION_FAILED");
    }
  }

  private DelegationService.Plan prepare(
      DelegationDefinitions snapshot, String id, String task, String profile, String model) {
    var plan = executor.plan(snapshot, id, task, profile, model);
    config.requireAllowed(id, plan.summary().profile());
    return plan;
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
              throw new IllegalArgumentException("CONNECTION_UNKNOWN");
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
          default -> throw new IllegalArgumentException("DEFINITION_KIND_UNKNOWN");
        }
        + "\n";
  }

  private static String statusCode(RuntimeException error) {
    return "PROFILE_REVOKED".equals(error.getMessage()) ? "PROFILE_REVOKED" : "UNVERIFIED";
  }

  private static List<String> keys(Map<String, ?> map) {
    return map.keySet().stream().sorted().toList();
  }

  private static <T> T require(Map<String, T> map, String key, String code) {
    T value = map.get(key);
    if (value == null) throw new IllegalArgumentException(code);
    return value;
  }
}
