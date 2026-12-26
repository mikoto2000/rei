package dev.mikoto2000.rei.subagent.delegation;

import dev.mikoto2000.rei.checkpoint.CheckpointProperties;
import dev.mikoto2000.rei.checkpoint.PersistentCheckpoint;
import dev.mikoto2000.rei.checkpoint.PersistentCheckpointRepository;
import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.core.service.CommandCancellationService;
import dev.mikoto2000.rei.core.stagnation.RunExecutionContext;
import dev.mikoto2000.rei.event.AgentEventFactory;
import dev.mikoto2000.rei.llm.OutputLimitRunBudget;
import dev.mikoto2000.rei.modeloptions.LocalDelegationModels;
import dev.mikoto2000.rei.perf699.DagJdbc;
import dev.mikoto2000.rei.perf699.DagTrace;
import dev.mikoto2000.rei.storage.DagHistory;
import dev.mikoto2000.rei.storage.ParentBoot;
import dev.mikoto2000.rei.storage.StorageDatabase;
import dev.mikoto2000.rei.storage.StorageMigrationCoordinator;
import dev.mikoto2000.rei.subagent.DurableSubAgentRepository;
import dev.mikoto2000.rei.subagent.LocalAgentBackend;
import dev.mikoto2000.rei.subagent.ParallelSubAgentDelegator;
import dev.mikoto2000.rei.subagent.SubAgentDagService;
import dev.mikoto2000.rei.subagent.SubAgentDagSpec;
import dev.mikoto2000.rei.subagent.SubAgentDefinitionLoader;
import dev.mikoto2000.rei.subagent.SubAgentProperties;
import dev.mikoto2000.rei.subagent.SubAgentRegistry;
import dev.mikoto2000.rei.subagent.SubAgentRunner;
import dev.mikoto2000.rei.subagent.SubAgentToolPolicy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

/** One fresh synthetic installation per arm. The only model is the in-process Fake below. */
public final class DagSample {
  static final Clock CLOCK = Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC);
  static final JsonMapper JSON = JsonMapper.builder().build();
  private static final Pattern TASK = Pattern.compile("PERF699-([a-z0-9]+)-(N[0-9]+)");
  private static final String PROJECT = "fixture-project";
  private static final String SESSION = "fixture-session";
  private static final String AGENT = "review";
  private static final String SIBLING = "sibling";
  private static final String LEGACY_CONFIG = """
      id: review
      name: Fixture
      description: Inspect fixture inputs
      systemPrompt: Inspect this fixture.
      tools: []
      maxSteps: 1
      timeout: 120s
      """;
  private static final String MANAGED_CONFIG = """
      api-version: rei.delegation/v1
      roles:
        - id: role
          name: Fixture
          system-prompt: Inspect this fixture.
          tools: []
      profiles:
        - id: local
          type: rei
          settings: {connection-ref: fixture}
          model: {mode: backend-default}
      policies:
        - id: localonly
          access: {data-mode: local-only, tool-allow: []}
        - id: localother
          access: {data-mode: local-only, tool-allow: []}
      agents:
        - id: review
          role: role
          policy: localonly
          backend: {default: local}
        - id: sibling
          role: role
          policy: localother
          backend: {default: local}
      """;

  record Sample(String version, int nodes, String shape, int workers, int delayMs, String trace,
                String axis, int history, String distribution, String control) {}

  static void require(boolean ok, String message) {
    if (!ok) throw new IllegalStateException(message);
  }

  private static class Source extends DriverManagerDataSource {
    final String medium;

    Source(Path file, String medium) {
      super("jdbc:sqlite:" + file);
      this.medium = medium;
    }

    @Override protected Connection getConnectionFromDriverManager(String url, java.util.Properties info)
        throws SQLException {
      long start = DagTrace.detailed() ? DagTrace.start() : 0;
      var connection = super.getConnectionFromDriverManager(url, info);
      if (start != 0) DagTrace.mark(medium + ".jdbc.connect", null, start, DagTrace.start(), 1, "ok");
      return DagJdbc.fixture(connection, medium);
    }
  }

  private static final class Fake implements ChatModel {
    final int delayMs;
    final AtomicReference<SubAgentDagSpec> current = new AtomicReference<>();
    final Map<String, String> issued = new ConcurrentHashMap<>();

    Fake(int delayMs) { this.delayMs = delayMs; }

    @Override public ChatResponse call(Prompt prompt) {
      throw new AssertionError("Fake expects streaming");
    }

    @Override public Flux<ChatResponse> stream(Prompt prompt) {
      return Flux.defer(() -> {
        long begin = DagTrace.start();
        var input = prompt.getUserMessage().getText();
        var match = TASK.matcher(input);
        require(match.find(), "Missing synthetic task in model prompt");
        String prefix = match.group(1);
        String node = match.group(2);
        var selected = current.get().nodes().stream()
            .filter(n -> n.id().equals(node)).findFirst().orElseThrow();
        for (String dep : selected.dependencies())
          require(input.contains("OBS-" + prefix + "-" + dep), "Missing received dependency " + dep);
        String summary = "OBS-" + prefix + "-" + node;
        require(issued.putIfAbsent(node, summary) == null, "Duplicate Fake subscription: " + node);
        String answer = "{\"status\":\"SUCCESS\",\"summary\":\"" + summary
            + "\",\"result\":{},\"warnings\":[]}";
        var response = new ChatResponse(List.of(new Generation(new AssistantMessage(answer))),
            ChatResponseMetadata.builder().id("fake-series").usage(new DefaultUsage(0, 8)).build());
        Mono<ChatResponse> terminal = delayMs == 0 ? Mono.just(response)
            : Mono.delay(Duration.ofMillis(delayMs)).thenReturn(response);
        return terminal.doOnNext(ignored ->
            DagTrace.mark("fake.response", node, begin, DagTrace.start(), 1, "received"));
      });
    }
  }

  public static void main(String[] args) throws Exception {
    if (args.length == 1) {
      Path cwd = Path.of("").toAbsolutePath().normalize();
      boolean gateArms = Boolean.getBoolean("rei.perf699.armGate");
      for (String line : Files.readAllLines(cwd.resolve(args[0]))) {
        var row = line.split("\t", -1);
        var sampleRoot = cwd.resolve(row[0]).normalize();
        require(sampleRoot.getParent().equals(cwd) && sampleRoot.equals(sampleRoot.toRealPath()),
            "Sample escaped the isolated run");
        if (gateArms) {
          var gate = cwd.resolve("arm-gates").resolve(sampleRoot.getFileName().toString());
          Files.createFile(gate.resolveSibling(gate.getFileName() + ".ready"));
          var approval = gate.resolveSibling(gate.getFileName() + ".go");
          while (!Files.isRegularFile(approval)) Thread.sleep(50);
        }
        row[0] = sampleRoot.toString();
        launch(row);
      }
      return;
    }
    launch(args);
  }

  private static void launch(String[] args) throws Exception {
    require(args.length == 11, "Expected isolated root and ten sample fields");
    Path root = Path.of(args[0]).toAbsolutePath().normalize();
    var cwd = Path.of("").toAbsolutePath().normalize();
    require(root.equals(root.toRealPath()) && (root.equals(cwd) || root.getParent().equals(cwd)),
        "Expected a dedicated sample working directory");
    var sample = new Sample(args[1], Integer.parseInt(args[2]), args[3], Integer.parseInt(args[4]),
        Integer.parseInt(args[5]), args[6], args[7], Integer.parseInt(args[8]), args[9], args[10]);
    run(root, sample);
  }

  private static void run(Path root, Sample sample) throws Exception {
    var storage = Files.createDirectory(root.resolve("storage"));
    var independent = Files.createDirectory(root.resolve("independent"));
    var grantProof = Files.createDirectory(root.resolve("grant-proof"));
    var project = Files.createDirectory(root.resolve("project"));
    var config = Files.createDirectory(root.resolve("delegation"));
    var legacy = Files.createDirectory(root.resolve("legacy"));
    Files.writeString(config.resolve("fixture.yaml"), MANAGED_CONFIG);
    Files.writeString(legacy.resolve("fixture.yaml"), LEGACY_CONFIG);
    Files.writeString(legacy.resolve("sibling.yaml"), LEGACY_CONFIG.replace("id: review", "id: sibling"));
    var toolPolicy = new SubAgentToolPolicy(Set.of());
    var registry = new SubAgentRegistry(legacy, new SubAgentDefinitionLoader(toolPolicy, ignored -> false));
    require(registry.reload().isEmpty() && registry.findById(AGENT).isPresent(), "Legacy fixture load failed");
    var md = new Source(root.resolve("m.db"), "M");
    var cd = new Source(root.resolve("c.db"), "C");
    var memory = new DurableSubAgentRepository(md, CLOCK);
    var checkpoints = new PersistentCheckpointRepository(cd, new CheckpointProperties());
    var cancellation = new CommandCancellationService(CLOCK);
    var events = new AgentEventFactory(CLOCK);
    var fake = new Fake(sample.delayMs());
    var runner = new SubAgentRunner(registry, toolPolicy, ignored -> fake, ignored -> options(),
        List::of, cancellation, events, ignored -> {}, CLOCK);
    var properties = new SubAgentProperties();
    properties.setDurableEnabled(true);
    properties.setDagEnabled(true);
    runner.configureDurable(properties, memory);
    var models = new LocalDelegationModels() {
      @Override public boolean knowsConnection(String id) { return id.equals("fixture"); }
      @Override public Bound bindLocalModel(String id, String model) {
        require(knowsConnection(id), "Unexpected fixture model route");
        return new Bound(id, "fixed", "fixture",
            Set.of("local-only", "cancel", "structured-result", "parent-single-subscription",
                "parent-usage-cumulative"), () -> fake, ignored -> options(), List::of);
      }
    };
    var backend = new LocalAgentBackend(runner, models);
    var backends = new BackendRegistry(List.of(backend));
    var admin = new DelegationAdministration(
        new DelegationConfiguration(new DelegationConfigLoader(config, toolPolicy, models::knowsConnection)),
        new DelegationService(backends, backend::resolve, toolPolicy), backends, models::bindLocalModel, CLOCK);
    require(admin.reload().valid() && admin.owns(AGENT), "Managed fixture load failed");
    try (var migration = new StorageMigrationCoordinator(storage)) {
      migration.prepare();
      var database = new StorageDatabase(storage);
      require(database.usePlanCredentialDirectory(grantProof), "Independent Grant witness path refused");
      DagHistory.seed(database, sample.axis(), sample.history());
      try (var parallel = new ParallelSubAgentDelegator(runner, registry, cancellation);
           var boot = new ParentBoot(database, checkpoints.parentOrigin(), independent)) {
        var graphs = new SubAgentDagService(properties, memory, runner, registry, parallel, CLOCK);
        for (int i = 0; sample.axis().equals("graph") && i < sample.history(); i++) {
          String key = "seed" + i;
          var historyRun = owner(project, events, key, sample.distribution().equals("spread")
              ? SESSION + "-history-" + i : SESSION, 1);
          var spec = spec(1, "chain", 1, key);
          prepare(checkpoints, historyRun);
          var outcome = execute(graphs, boot, admin, historyRun, spec, fake, true, false);
          verifyCompleted(outcome, spec, fake, historyRun, true);
        }
        var run = owner(project, events, "measured", SESSION, sample.nodes());
        prepare(checkpoints, run);
        var spec = spec(sample.nodes(), sample.shape(), sample.workers(), "measure");
        var before = DagCapacity.snapshot(root, database, md, cd);
        var trace = DagTrace.begin(sample.trace());
        SubAgentDagService.Outcome outcome;
        boolean managed = sample.version().equals("v2");
        boolean stop = sample.control().equals("stop-before");
        long start = DagTrace.start();
        try (trace) {
          outcome = execute(graphs, boot, admin, run, spec, fake, managed, stop);
          DagTrace.mark("graph.wall", null, start, DagTrace.start(), 0, stop ? "denied" : "returned");
        } finally {
          try (var writer = Files.newBufferedWriter(root.resolve("events.ndjson"))) {
            for (var event : trace.events()) {
              writer.write(JSON.writeValueAsString(event));
              writer.newLine();
            }
          }
        }
        var after = DagCapacity.snapshot(root, database, md, cd);
        require(trace.dropped() == 0, "Trace buffer overflow");
        if (stop) {
          require(outcome == null && fake.issued.isEmpty() && run.sharedLlmReservation().remaining() == sample.nodes(),
              "Stopped graph issued work or consumed a call");
          require(delta(before, after, "M.graphs") == 0
              && delta(before, after, "S.admissions") == 0
              && delta(before, after, "S.operations") == 0, "Stopped graph created an effect");
        } else {
          verifyCompleted(outcome, spec, fake, run, managed);
          require(delta(before, after, "M.graphs") == 1 && delta(before, after, "M.children") == sample.nodes(),
              "Unexpected M projection");
          require(delta(before, after, "S.adopted") == (managed ? sample.nodes() : 0)
              && delta(before, after, "S.version1") == (managed ? sample.nodes() : 0)
              && delta(before, after, "S.operations") == 0
              && delta(before, after, "S.debits") == 0, "Unexpected Local accounting or adoption");
        }
        var info = new HashMap<String, Object>();
        info.put("sample", sample);
        info.put("spec", spec);
        info.put("edgeCount", spec.nodes().stream().mapToInt(n -> n.dependencies().size()).sum());
        info.put("before", before);
        info.put("after", after);
        info.put("dropped", trace.dropped());
        info.put("calls", fake.issued.size());
        info.put("remaining", run.sharedLlmReservation().remaining());
        info.put("integrity", stop ? "DENIED" : outcome.integrity());
        info.put("usageUnknown", !stop && (managed
            ? outcome.progress().usageUnknown()
            : memory.get(run.runContext(), outcome.graphId()).usageUnknown()));
        info.put("status", stop ? "DENIED" : outcome.status());
        info.put("outputs", fake.issued);
        info.put("environment", DagCapacity.environment(database, md, cd));
        JSON.writeValue(root.resolve("sample.json").toFile(), info);
      }
      JSON.writeValue(root.resolve("closed-files.json").toFile(), DagCapacity.files(root));
    }
  }

  private static long delta(Map<String, Long> before, Map<String, Long> after, String key) {
    return after.get(key) - before.get(key);
  }

  private static ToolCallingChatOptions options() {
    return ToolCallingChatOptions.builder().model("fixed").build();
  }

  private static RunExecutionContext owner(Path project, AgentEventFactory events, String id,
                                            String session, int calls) {
    var owner = new AgentRunContext(id, session, project, PROJECT);
    var run = new RunExecutionContext(id, new OutputLimitRunBudget(0, calls), null, events, ignored -> {});
    run.setRunContext(owner);
    run.setUserRequest("delegate a bounded child graph");
    return run;
  }

  private static void prepare(PersistentCheckpointRepository checkpoints, RunExecutionContext run) {
    var owner = run.runContext();
    String task = task(run);
    checkpoints.save(PersistentCheckpoint.initial(task, owner.projectId(), owner.conversationId(),
        owner.runId(), owner.projectRoot(), "fixture"), 0, "start");
    require(checkpoints.acquire(owner.projectId(), task, owner.runId()), "C owner did not acquire");
  }

  private static String task(RunExecutionContext run) { return "task-" + run.runContext().runId(); }

  private static SubAgentDagService.Outcome execute(SubAgentDagService graphs, ParentBoot boot,
      DelegationAdministration admin, RunExecutionContext run, SubAgentDagSpec spec, Fake fake,
      boolean managed, boolean stop) {
    fake.issued.clear();
    fake.current.set(spec);
    if (!managed) return graphs.submit(run, spec);
    var selected = graphs.select(run, spec, task(run), boot, admin, null, Map.of(), () -> {});
    if (!stop) return selected.execute();
    selected.stop();
    try {
      selected.execute();
    } catch (IllegalStateException expected) {
      return null;
    }
    throw new IllegalStateException("Stopped DAG was executed");
  }

  private static void verifyCompleted(SubAgentDagService.Outcome outcome, SubAgentDagSpec spec,
      Fake fake, RunExecutionContext run, boolean managed) {
    var ids = spec.nodes().stream().map(SubAgentDagSpec.Node::id).toList();
    require(outcome.status().equals("COMPLETED"), "Graph outcome: " + outcome);
    require(outcome.nodes().stream().map(SubAgentDagService.NodeResult::id).toList().equals(ids),
        "Graph did not preserve plan order");
    require(outcome.nodes().stream().allMatch(n -> n.status().equals("COMPLETED"))
        && fake.issued.keySet().equals(Set.copyOf(ids)) && run.sharedLlmReservation().remaining() == 0,
        "Unexpected completion, issue count or call consumption");
    require(!managed || "MATCHED".equals(outcome.integrity()), "Managed graph integrity was not MATCHED");
  }

  private static SubAgentDagSpec spec(int size, String shape, int workers, String prefix) {
    var nodes = new ArrayList<SubAgentDagSpec.Node>();
    for (int i = 0; i < size; i++) {
      List<String> dependencies = switch (shape) {
        case "independent" -> List.of();
        case "chain" -> i == 0 ? List.of() : List.of("N" + (i - 1));
        case "fan-in" -> i < 2 ? List.of()
            : List.of("N" + (i / 2 * 2 - 2), "N" + (i / 2 * 2 - 1));
        default -> throw new IllegalArgumentException("Unknown graph shape");
      };
      nodes.add(new SubAgentDagSpec.Node("N" + i, i % 2 == 0 ? AGENT : SIBLING,
          "PERF699-" + prefix + "-N" + i, null,
          dependencies));
    }
    return new SubAgentDagSpec(nodes, SubAgentDagSpec.FailurePolicy.CONTINUE_INDEPENDENT, workers);
  }
}
