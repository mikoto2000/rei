package dev.mikoto2000.rei.subagent.delegation;

import dev.mikoto2000.rei.subagent.LocalAgentBackend;
import dev.mikoto2000.rei.subagent.SubAgentDefinition;
import dev.mikoto2000.rei.subagent.SubAgentRequiredCall;
import dev.mikoto2000.rei.subagent.SubAgentResultSchema;
import dev.mikoto2000.rei.subagent.SubAgentToolPolicy;
import java.io.IOException;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.MarkedYAMLException;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.SequenceNode;
import org.yaml.snakeyaml.nodes.Tag;
import tools.jackson.databind.json.JsonMapper;

/** Loads one bounded, closed v1 snapshot without contacting a runtime. */
final class DelegationConfigLoader {
  private static final String VERSION = "rei.delegation/v1";
  private static final Set<String> BUNDLED = Set.of("researcher", "reviewer", "document-editor");
  private static final Set<String> BUILTIN_SCHEMAS =
      Set.of("researcher-result", "reviewer-result", "document-draft-result");
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private final Path directory;
  private final SubAgentToolPolicy tools;
  private final Predicate<String> knownConnection;
  private final boolean isolatedParent;

  DelegationConfigLoader(
      Path directory, SubAgentToolPolicy tools, Predicate<String> knownConnection) {
    this(directory, tools, knownConnection, false);
  }

  DelegationConfigLoader(
      Path directory,
      SubAgentToolPolicy tools,
      Predicate<String> knownConnection,
      boolean isolatedParent) {
    this.isolatedParent = isolatedParent;
    this.directory = directory.toAbsolutePath().normalize();
    this.tools = tools;
    this.knownConnection = knownConnection;
  }

  Path directory() {
    return directory;
  }

  DelegationDefinitions load() {
    var roles = new LinkedHashMap<String, DelegationDefinitions.Role>();
    var profiles = new LinkedHashMap<String, DelegationDefinitions.Profile>();
    var policies = new LinkedHashMap<String, DelegationDefinitions.Policy>();
    var agents = new LinkedHashMap<String, DelegationDefinitions.Agent>();
    var digest = digest();
    try {
      if (Files.notExists(directory, LinkOption.NOFOLLOW_LINKS))
        return new DelegationDefinitions("empty", roles, profiles, policies, agents);
      DelegationConfigFiles.directory(directory);
      var paths = files(directory);
      var inputs = new LinkedHashMap<Path, byte[]>();
      for (Path file : paths) {
        String filename = filename(file);
        try {
          byte[] bytes = DelegationConfigFiles.read(file);
          inputs.put(file, digest().digest(bytes));
          update(digest, filename, bytes);
          var doc = parse(bytes);
          for (var item : doc.items("roles")) {
            var value = role(file, item, digest, inputs);
            put(roles, value.definition().id(), value);
          }
          for (var item : doc.items("profiles")) {
            var value = profile(item);
            put(profiles, value.id(), value);
          }
          for (var item : doc.items("policies")) {
            var value = policy(item);
            put(policies, value.id(), value);
          }
          for (var item : doc.items("agents")) {
            var value = agent(item);
            put(agents, value.id(), value);
          }
          if (roles.size() + profiles.size() + policies.size() + agents.size() > 500)
            throw invalid("DEFINITION_LIMIT", "definitions");
        } catch (MarkedYAMLException error) {
          var mark = error.getProblemMark();
          throw new Diagnostic(
              "INVALID_YAML",
              filename,
              mark == null ? 1 : mark.getLine() + 1,
              mark == null ? 1 : mark.getColumn() + 1,
              "yaml");
        } catch (Diagnostic error) {
          throw new Diagnostic(error.code(), filename, error.line(), error.column(), error.field());
        } catch (IOException | RuntimeException error) {
          throw new Diagnostic("INVALID_CONFIGURATION", filename, 1, 1, "document");
        }
      }
      if (!paths.equals(files(directory))) throw invalid("CONFIG_CHANGED_DURING_READ", "directory");
      for (var input : inputs.entrySet()) {
        if (!MessageDigest.isEqual(
            input.getValue(), digest().digest(DelegationConfigFiles.read(input.getKey()))))
          throw invalid("CONFIG_CHANGED_DURING_READ", "document");
      }
      for (var value : agents.values()) {
        var role = roles.get(value.role());
        var policy = policies.get(value.policy());
        var profile = profiles.get(value.defaultProfile());
        if (role == null
            || policy == null
            || profile == null
            || !profiles.keySet().containsAll(value.allowedProfiles()))
          throw invalid("REFERENCE_UNKNOWN", "agents." + value.id());
        for (var profileId : value.allowedProfiles()) {
          var candidate = profiles.get(profileId);
          if (candidate.spawned() && !role.definition().requestedTools().isEmpty())
            throw invalid(
                "copilot".equals(candidate.type())
                    ? "COPILOT_TOOLS_UNSUPPORTED"
                    : "claude-code".equals(candidate.type())
                        ? "CLAUDE_CODE_TOOLS_UNSUPPORTED"
                        : "codex-cli".equals(candidate.type())
                            ? "CODEX_CLI_TOOLS_UNSUPPORTED"
                            : "APP_SERVER_TOOLS_UNSUPPORTED",
                "agents." + value.id());
          boolean controlled =
              isolatedParent
                  && candidate.type().equals("copilot")
                  && value.autoSelect()
                  && policy.grants().size() == 1
                  && policy.grants().values().stream()
                      .allMatch(g ->
                          g.subjects().equals(java.util.Set.of("parent-run"))
                              && g.perActivation() == 1);
          if (candidate.spawned()
              && (policy.strictCalls()
                  || policy.strictConcurrency()
                  || !controlled && (!policy.grants().isEmpty() || value.autoSelect())))
            throw invalid("POLICY_UNSUPPORTED", "agents." + value.id());
          if (candidate.fixedExternal() != !policy.sourcePaths().isEmpty())
            throw invalid("POLICY_BACKEND_MISMATCH", "agents." + value.id());
        }
        if (value.enabled() && (!role.enabled() || !policy.enabled() || !profile.enabled()))
          throw invalid("DISABLED_DEFAULT", "agents." + value.id());
      }
      return new DelegationDefinitions(
          HexFormat.of().formatHex(digest.digest()), roles, profiles, policies, agents);
    } catch (IOException error) {
      throw invalid("UNSAFE_CONFIG_PATH", "directory");
    }
  }

  static String filename(Path path) {
    var name = path.getFileName();
    if (name == null) throw invalid("UNSAFE_CONFIG_PATH", "file");
    return name.toString();
  }

  static List<Path> files(Path directory) throws IOException {
    try (var entries = Files.list(directory)) {
      var result =
          entries.filter(path -> filename(path).endsWith(".yaml")).sorted().limit(257).toList();
      if (result.size() > 256) throw invalid("FILE_LIMIT", "directory");
      return result;
    }
  }

  private static Fields parse(byte[] bytes) throws IOException {
    var doc =
        Fields.of(
            readYaml(bytes), "document", "api-version", "roles", "profiles", "policies", "agents");
    if (!VERSION.equals(doc.required("api-version")))
      throw invalid("UNSUPPORTED_VERSION", "api-version");
    if (List.of("roles", "profiles", "policies", "agents").stream()
        .allMatch(name -> doc.items(name).isEmpty())) throw invalid("EMPTY_DOCUMENT", "document");
    return doc;
  }

  static Object readYaml(byte[] bytes) throws IOException {
    String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
    var options = new LoaderOptions();
    options.setAllowDuplicateKeys(false);
    options.setMaxAliasesForCollections(0);
    options.setNestingDepthLimit(16);
    options.setCodePointLimit(DelegationConfigFiles.MAX_BYTES);
    var yaml = new Yaml(new SafeConstructor(options));
    var node = yaml.compose(new StringReader(text));
    inspect(node);
    return yaml.load(text);
  }

  private static void inspect(Node node) {
    if (node == null) throw invalid("EMPTY_DOCUMENT", "yaml");
    if (node.getAnchor() != null
        || node.getTag().equals(Tag.MERGE)
        || !Set.of(Tag.MAP, Tag.SEQ, Tag.STR, Tag.INT, Tag.FLOAT, Tag.BOOL, Tag.NULL)
            .contains(node.getTag())) {
      var mark = node.getStartMark();
      throw new Diagnostic(
          "UNSAFE_YAML_NODE", "document", mark.getLine() + 1, mark.getColumn() + 1, "yaml");
    }
    if (node instanceof MappingNode mapping)
      mapping
          .getValue()
          .forEach(pair -> {
            inspect(pair.getKeyNode());
            inspect(pair.getValueNode());
          });
    else if (node instanceof SequenceNode sequence)
      sequence.getValue().forEach(DelegationConfigLoader::inspect);
  }

  private DelegationDefinitions.Role role(
      Path file, Object input, MessageDigest digest, Map<Path, byte[]> inputs) throws IOException {
    var role =
        Fields.of(
            input,
            "role",
            "id",
            "name",
            "description",
            "system-prompt",
            "tools",
            "requires",
            "optional-capabilities",
            "limits",
            "result",
            "enabled");
    var id = id(role.required("id"), "role.id");
    var name = role.required("name");
    var requested = role.strings("tools", 32);
    var required = role.strings("requires", 32);
    role.strings("optional-capabilities", 32);
    tools.validate(List.copyOf(requested));
    var result =
        role.mapping(
            "result",
            "format",
            "schema-ref",
            "evidence-tools",
            "required-tool-calls",
            "semantic-validation",
            "completion");
    var limits = role.mapping("limits", "max-steps", "max-repairs", "timeout");
    var format = result.text("format", "envelope-json");
    if (!Set.of("envelope-json", "text").contains(format))
      throw invalid("UNSUPPORTED_RESULT_FORMAT", "result.format");
    var evidence = List.copyOf(result.strings("evidence-tools", 16));
    var calls = new ArrayList<SubAgentRequiredCall>();
    for (var item : result.items("required-tool-calls")) {
      var call = Fields.of(item, "required-tool-calls", "tool", "arguments", "expected-output");
      calls.add(
          new SubAgentRequiredCall(
              call.required("tool"),
              call.jsonMap("arguments", true),
              call.jsonMap("expected-output", false)));
    }
    var semantic = result.flag("semantic-validation", false);
    int repairs = limits.number("max-repairs", 0, 0, 3);
    var ref = result.text("schema-ref", null);
    boolean text = format.equals("text");
    if (text
        && (BUNDLED.contains(id)
            || ref != null
            || !evidence.isEmpty()
            || !calls.isEmpty()
            || semantic
            || repairs != 0
            || required.contains("structured-result")))
      throw invalid("TEXT_RESULT_CONFLICT", "result");
    SubAgentResultSchema schema = null;
    if (ref != null) {
      if (BUILTIN_SCHEMAS.contains(ref))
        schema =
            SubAgentResultSchema.load(file, "classpath:/subagents/schemas/" + ref + ".schema.json");
      else {
        if (!ref.matches("(?:[A-Za-z0-9_-]+/)*[A-Za-z0-9_-][A-Za-z0-9_.-]*\\.json"))
          throw invalid("UNSAFE_SCHEMA_REF", "result.schema-ref");
        Path schemaPath = directory.resolve("schemas").resolve(ref);
        byte[] bytes = DelegationConfigFiles.read(schemaPath);
        inputs.put(schemaPath, digest().digest(bytes));
        update(digest, ref, bytes);
        schema = SubAgentResultSchema.fromLocalDocument(bytes);
      }
    }
    var prompt = role.required("system-prompt");
    if (prompt.getBytes(StandardCharsets.UTF_8).length > 32 * 1024)
      throw invalid("PROMPT_LIMIT", "system-prompt");
    var definition =
        new SubAgentDefinition(
            id,
            name,
            role.text("description", name),
            prompt,
            List.copyOf(requested),
            null,
            limits.number("max-steps", 8, 1, 1000),
            limits.duration("timeout", Duration.ofMinutes(2)),
            file,
            schema,
            evidence,
            repairs,
            calls,
            semantic,
            false);
    return new DelegationDefinitions.Role(
        definition, required, role.flag("enabled", true), text, result.text("completion", null));
  }

  private DelegationDefinitions.Profile profile(Object input) {
    var p =
        Fields.of(
            input,
            "profile",
            "id",
            "type",
            "settings",
            "model",
            "enabled",
            "auth",
            "billing-route");
    var id = id(p.required("id"), "profile.id");
    String type = p.required("type");
    String connection = null;
    String environment = null;
    String account = null;
    String route = null;
    switch (type) {
      case "rei" -> {
        if (p.values().containsKey("auth") || p.values().containsKey("billing-route"))
          throw invalid("INVALID_FIELDS", "profile");
        connection = p.mapping("settings", "connection-ref").required("connection-ref");
        if (!connection.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,63}")
            || !knownConnection.test(connection))
          throw invalid("CONNECTION_UNKNOWN", "settings.connection-ref");
      }
      case "plan-http", "codex-app-server", "codex-cli", "claude-code", "copilot" -> {
        if (!"plan-http".equals(type)) {
          environment =
              id(
                  p.mapping("settings", "environment-ref").required("environment-ref"),
                  "settings.environment-ref");
        } else if (!p.mapping("settings").values().isEmpty())
          throw invalid("INVALID_FIELDS", "settings");
        var auth = p.mapping("auth", "method", "ref");
        if (!auth.required("method")
            .equals(
                Set.of("copilot", "claude-code").contains(type)
                    ? "credential-ref"
                    : "plan-registration")) throw invalid("INVALID_AUTH_METHOD", "auth.method");
        account = accountRef(auth.required("ref"));
        route = id(p.required("billing-route"), "billing-route");
      }
      default -> throw invalid("BACKEND_UNSUPPORTED", "profile.type");
    }
    var model = p.mapping("model", "mode", "id", "allowed-ids");
    var mode = model.required("mode");
    var chosen = model.text("id", null);
    if (!(mode.equals("explicit") && chosen != null
        || mode.equals("backend-default") && chosen == null))
      throw invalid("INVALID_MODEL_MODE", "model.mode");
    if (!"rei".equals(type)
        && (!"explicit".equals(mode) || !chosen.matches("[A-Za-z0-9_.-]{1,128}")))
      throw invalid("INVALID_MODEL_MODE", "model.mode");
    Set<String> allowed = model.strings("allowed-ids", 32);
    if (chosen != null && !allowed.isEmpty() && !allowed.contains(chosen))
      throw invalid("MODEL_DENIED", "model.id");
    return new DelegationDefinitions.Profile(
        id,
        type,
        connection,
        chosen,
        allowed,
        p.flag("enabled", true),
        account,
        route,
        environment);
  }

  private static DelegationDefinitions.Policy policy(Object input) {
    var p =
        Fields.of(
            input,
            "policy",
            "id",
            "enabled",
            "access",
            "limits",
            "approval",
            "budget",
            "evaluation",
            "standing-grants");
    var access =
        p.mapping(
            "access",
            "data-mode",
            "paths",
            "max-snapshot-bytes",
            "tool-allow",
            "filesystem",
            "shell",
            "network",
            "redelegate",
            "inherit-approvals");
    String mode = access.text("data-mode", "local-only");
    boolean fixed = "fixed-snapshot".equals(mode);
    Set<String> paths = access.strings("paths", 32);
    if (fixed != !paths.isEmpty()
        || paths.stream()
            .anyMatch(path ->
                !path.matches(
                        "(?:[A-Za-z0-9_-][A-Za-z0-9_.-]*/)*(?:[A-Za-z0-9_-][A-Za-z0-9_.-]*|\\*\\*)")
                    || path.equals("**"))) throw invalid("INVALID_SOURCE_PATHS", "access.paths");
    if ((!fixed && !"local-only".equals(mode))
        || !Set.of("none", "read").contains(access.text("filesystem", "none"))
        || access.flag("shell", false)
        || access.flag("network", false)
        || access.flag("redelegate", false)) throw invalid("POLICY_UNSUPPORTED", "policy.access");
    var approval = p.mapping("approval", "external", "side-effects");
    String external = approval.text("external", "deny");
    if (!(fixed ? Set.of("standing", "per-run").contains(external) : "deny".equals(external))
        || !"deny".equals(approval.text("side-effects", "deny")))
      throw invalid("POLICY_UNSUPPORTED", "policy.approval");
    var tools = access.strings("tool-allow", 32);
    if (fixed
        && (!tools.isEmpty()
            || access.flag("inherit-approvals", false)
            || !"none".equals(access.text("filesystem", "none"))))
      throw invalid("POLICY_UNSUPPORTED", "policy.access");
    if (!tools.stream().allMatch(LocalAgentBackend::supportsLocalTool))
      throw invalid("LOCAL_TOOL_DENIED", "access.tool-allow");
    var limits = p.mapping("limits", "timeout", "max-steps", "max-attempts", "host-parallel");
    limits.number("max-attempts", 1, 1, 1);
    limits.number("host-parallel", 1, 1, 1);
    var grants = new LinkedHashMap<String, DelegationDefinitions.Grant>();
    for (var entry : p.items("standing-grants")) {
      var grant = readGrant(entry, paths);
      put(grants, grant.id(), grant);
    }
    if (external.equals("standing") != !grants.isEmpty())
      throw invalid("INVALID_GRANT_POLICY", "standing-grants");
    int snapshotBytes = access.number("max-snapshot-bytes", 262144, 1, 1048576);
    if (!fixed
        && (access.values().containsKey("max-snapshot-bytes") || p.values().containsKey("budget")))
      throw invalid("POLICY_UNSUPPORTED", "policy");
    var units =
        p.mapping("budget", "units")
            .mapping("units", "llm-calls", "tokens", "attempts", "external-concurrency");
    int calls = 16;
    for (var name : units.values().keySet()) {
      String unit = (String) name;
      var budget = units.mapping(unit, "mode", "limit");
      if ("tokens".equals(unit)) {
        if (!budget.required("mode").equals("observed") || budget.values().containsKey("limit"))
          throw invalid("BUDGET_UNSUPPORTED", "tokens");
      } else {
        if (!budget.required("mode").equals("strict") || !budget.values().containsKey("limit"))
          throw invalid("BUDGET_UNSUPPORTED", unit);
        int limit = budget.number("limit", 1, 1, "llm-calls".equals(unit) ? 16 : 1);
        if ("llm-calls".equals(unit)) calls = limit;
      }
    }
    String rule = null;
    if (p.values().containsKey("evaluation")) {
      rule = p.mapping("evaluation", "model-diversity").required("model-diversity");
      if (!Set.of("allowed", "preferred", "required").contains(rule))
        throw invalid("POLICY_UNSUPPORTED", "evaluation.model-diversity");
    }
    return new DelegationDefinitions.Policy(
        id(p.required("id"), "policy.id"),
        tools,
        limits.number("max-steps", 1000, 1, 1000),
        limits.duration("timeout", Duration.ofMinutes(2)),
        access.flag("inherit-approvals", false),
        p.flag("enabled", true),
        "read".equals(access.text("filesystem", "none"))
            ? DelegationDefinitions.DirectFilesystem.READ
            : DelegationDefinitions.DirectFilesystem.NONE,
        paths,
        Math.min(snapshotBytes, 262144),
        grants,
        calls,
        units.values().containsKey("external-concurrency"),
        units.values().containsKey("llm-calls"),
        rule);
  }

  private static DelegationDefinitions.Grant readGrant(Object input, Set<String> policyPaths) {
    var grant =
        Fields.of(
            input, "standing-grant", "id", "scope", "paths", "operations", "expires-at", "limits");
    var scope =
        grant.mapping(
            "scope",
            "subjects",
            "projects",
            "roles",
            "agents",
            "profiles",
            "auth-refs",
            "model-modes",
            "billing-routes",
            "purposes");
    for (String field :
        List.of(
            "subjects",
            "projects",
            "roles",
            "agents",
            "profiles",
            "auth-refs",
            "billing-routes",
            "purposes"))
      if (scope.strings(field, 32).isEmpty()) throw invalid("EMPTY_GRANT_SCOPE", field);
    var paths = grant.strings("paths", 32);
    if (!scope.strings("model-modes", 1).equals(Set.of("explicit"))
        || paths.isEmpty()
        || !policyPaths.containsAll(paths)
        || !grant.strings("operations", 2).equals(Set.of("dispatch", "snapshot-send")))
      throw invalid("GRANT_SCOPE_UNSUPPORTED", "scope");
    var limits = grant.mapping("limits", "per-activation-attempts", "lifetime-attempts");
    if (!limits.values().containsKey("lifetime-attempts"))
      throw invalid("REQUIRED_FIELD", "lifetime-attempts");
    int lifetime = limits.number("lifetime-attempts", 1, 1, 10000);
    return new DelegationDefinitions.Grant(
        id(grant.required("id"), "grant.id"),
        scope.strings("subjects", 32),
        scope.strings("projects", 32),
        scope.strings("roles", 32),
        scope.strings("agents", 32),
        scope.strings("profiles", 32),
        scope.strings("auth-refs", 32),
        scope.strings("billing-routes", 32),
        scope.strings("purposes", 32),
        paths,
        java.time.Instant.parse(grant.required("expires-at")),
        limits.number("per-activation-attempts", 1, 1, lifetime),
        lifetime);
  }

  private static DelegationDefinitions.Agent agent(Object input) {
    var a = Fields.of(input, "agent", "id", "role", "policy", "backend", "enabled", "auto-select");
    var backend = a.mapping("backend", "default", "allowed", "allow-model-override");
    var def = id(backend.required("default"), "backend.default");
    var entries = backend.strings("allowed", 32);
    if (!backend.values().containsKey("allowed")) entries = Set.of(def);
    if (!entries.contains(def)) throw invalid("INVALID_DEFAULT", "backend.default");
    entries.forEach(it -> id(it, "backend.allowed"));
    return new DelegationDefinitions.Agent(
        id(a.required("id"), "agent.id"),
        id(a.required("role"), "role"),
        id(a.required("policy"), "policy"),
        def,
        entries,
        backend.flag("allow-model-override", false),
        a.flag("enabled", true),
        a.flag("auto-select", false));
  }

  static String accountRef(String value) {
    if (!value.matches("[A-Za-z0-9_-]{1,64}")) throw invalid("INVALID_AUTH_REF", "auth.ref");
    return value;
  }

  static String id(String value, String field) {
    if (!value.matches("[a-z][a-z0-9-]{0,62}")) throw invalid("INVALID_ID", field);
    return value;
  }

  private static <T> void put(Map<String, T> map, String id, T value) {
    if (map.putIfAbsent(id, value) != null) throw invalid("DUPLICATE_ID", "id");
  }

  static MessageDigest digest() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException error) {
      throw new IllegalStateException(error);
    }
  }

  static void update(MessageDigest digest, String label, byte[] bytes) {
    digest.update(label.getBytes(StandardCharsets.UTF_8));
    digest.update((byte) 0);
    digest.update(ByteBuffer.allocate(4).putInt(bytes.length).array());
    digest.update(bytes);
  }

  static Diagnostic invalid(String code, String field) {
    return new Diagnostic(code, "delegation", 1, 1, field);
  }

  static final class Diagnostic extends IllegalArgumentException {
    private final String code;
    private final String file;
    private final int line;
    private final int column;
    private final String field;

    Diagnostic(String code, String file, int line, int column, String field) {
      super(code);
      this.code = code;
      this.file = file;
      this.line = line;
      this.column = column;
      this.field = field;
    }

    String code() {
      return code;
    }

    String file() {
      return file;
    }

    int line() {
      return line;
    }

    int column() {
      return column;
    }

    String field() {
      return field;
    }
  }

  record Fields(Map<?, ?> values, String name) {
    static Fields of(Object value, String name, String... allowed) {
      if (!(value instanceof Map<?, ?> mapping) || !Set.of(allowed).containsAll(mapping.keySet()))
        throw invalid("INVALID_FIELDS", name);
      return new Fields(mapping, name);
    }

    Fields mapping(String key, String... allowed) {
      return of(values.containsKey(key) ? values.get(key) : Map.of(), name + "." + key, allowed);
    }

    String required(String key) {
      String value = text(key, null);
      if (value == null) throw invalid("REQUIRED_FIELD", name + "." + key);
      return value;
    }

    String text(String key, String fallback) {
      if (!values.containsKey(key)) return fallback;
      if (!(values.get(key) instanceof String value)
          || value.isBlank()
          || value.contains("${")
          || value.indexOf(0) >= 0) throw invalid("INVALID_STRING", name + "." + key);
      return value;
    }

    boolean flag(String key, boolean fallback) {
      if (!values.containsKey(key)) return fallback;
      if (values.get(key) instanceof Boolean value) return value;
      throw invalid("INVALID_BOOLEAN", name + "." + key);
    }

    int number(String key, int fallback, int min, int max) {
      if (!values.containsKey(key)) return fallback;
      if (values.get(key) instanceof Integer value && value >= min && value <= max) return value;
      throw invalid("INVALID_INTEGER", name + "." + key);
    }

    Duration duration(String key, Duration fallback) {
      var value = text(key, null);
      if (value == null) return fallback;
      if (!value.matches("[1-9][0-9]{0,4}[smh]"))
        throw invalid("INVALID_DURATION", name + "." + key);
      int amount = Integer.parseInt(value.substring(0, value.length() - 1));
      Duration duration =
          switch (value.charAt(value.length() - 1)) {
            case 'h' -> Duration.ofHours(amount);
            case 'm' -> Duration.ofMinutes(amount);
            default -> Duration.ofSeconds(amount);
          };
      if (duration.compareTo(Duration.ofHours(24)) > 0)
        throw invalid("INVALID_DURATION", name + "." + key);
      return duration;
    }

    List<?> items(String key) {
      if (!values.containsKey(key)) return List.of();
      if (values.get(key) instanceof List<?> result && result.size() <= 500) return result;
      throw invalid("INVALID_LIST", name + "." + key);
    }

    Set<String> strings(String key, int limit) {
      var list = items(key);
      var result = new LinkedHashSet<String>();
      if (list.size() > limit) throw invalid("LIST_LIMIT", name + "." + key);
      for (var item : list) {
        if (!(item instanceof String value)
            || value.isBlank()
            || value.length() > 1024
            || value.codePoints().anyMatch(Character::isISOControl)
            || !result.add(value)) throw invalid("INVALID_LIST_ENTRY", name + "." + key);
      }
      return java.util.Collections.unmodifiableSet(result);
    }

    String jsonMap(String key, boolean required) {
      if (!values.containsKey(key) && !required) return null;
      if (!(values.get(key) instanceof Map<?, ?>))
        throw invalid("INVALID_OBJECT", name + "." + key);
      return JSON.writeValueAsString(values.get(key));
    }
  }
}
