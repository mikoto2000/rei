package dev.mikoto2000.rei.subagent;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.core.stagnation.RunExecutionContext;
import dev.mikoto2000.rei.llm.OutputLimitRunBudget.LlmCallReservation;
import dev.mikoto2000.rei.subagent.DurableSubAgentRepository.Checkpoint;
import dev.mikoto2000.rei.subagent.SubAgentDagService.Outcome;
import dev.mikoto2000.rei.subagent.SubAgentDagService.SavedPlan;
import dev.mikoto2000.rei.subagent.delegation.DelegationAdministration;
import dev.mikoto2000.rei.toolcontract.ParentCommands;
import dev.mikoto2000.rei.toolcontract.StandingPlanDispatch;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * One trusted standalone graph. Scheduling, concurrency and aggregation stay in the existing DAG.
 */
public final class DagDelegation {
  record Binding(
      String parent,
      String task,
      String generation,
      String config,
      long expires,
      Map<String, String> inputs,
      Map<String, String> backends) {}

  private record Receipt(
      String graph,
      String generation,
      String revision,
      String node,
      String root,
      String receipt,
      String child,
      String reference,
      String digest,
      int version,
      Map<String, String> required) {}

  private static final ObjectMapper JSON = new ObjectMapper();
  private final SubAgentDagService service;
  private final DurableSubAgentRepository memory;
  private final RunExecutionContext run;
  private final AgentRunContext owner;
  private final SubAgentDagSpec spec;
  private final ParentCommands.Installation installation;
  private final DelegationAdministration admin;
  private final StandingPlanDispatch external;
  private final Map<String, StandingPlanDispatch.Input> routes;
  private final Runnable authority;
  private final Clock clock;
  private final String graph = UUID.randomUUID().toString();
  private final List<ParentCommands.Call> calls = new ArrayList<>();
  private final Binding binding;
  private final AtomicBoolean started = new AtomicBoolean();
  private final AtomicBoolean closing = new AtomicBoolean();
  private volatile ParentCommands.Dag commands;
  private volatile Outcome outcome;
  private SavedPlan plan;
  private String execution;
  private String revision;
  private final Map<String, Checkpoint> expected = new LinkedHashMap<>();
  private final java.util.Set<String> pendingProjection =
      java.util.concurrent.ConcurrentHashMap.newKeySet();
  private final Map<String, Receipt> received = new LinkedHashMap<>();

  DagDelegation(
      SubAgentDagService service,
      DurableSubAgentRepository memory,
      RunExecutionContext run,
      SubAgentDagSpec spec,
      String task,
      ParentCommands.Installation installation,
      DelegationAdministration admin,
      StandingPlanDispatch external,
      Map<String, StandingPlanDispatch.Input> routes,
      Runnable authority,
      Clock clock,
      Duration timeout) {
    this.service = service;
    this.memory = memory;
    this.run = run;
    this.owner = run.runContext();
    this.spec = spec;
    this.installation = installation;
    this.admin = admin;
    this.authority = Objects.requireNonNull(authority);
    this.clock = clock;
    this.external = external;
    this.routes = Map.copyOf(routes);
    require(
        installation.installed()
            && !task.isBlank()
            && spec.nodes().stream()
                .map(SubAgentDagSpec.Node::id)
                .toList()
                .containsAll(this.routes.keySet()));
    authority.run();
    admin.registerParentAuthority(installation);
    String config = admin.safetyRevision(true);
    var inputs = new LinkedHashMap<String, String>();
    var backends = new LinkedHashMap<String, String>();
    for (var node : spec.nodes()) {
      require(node.context() == null);
      var route = this.routes.get(node.id());
      var args = new java.util.TreeMap<String, Object>();
      args.put("agent", node.agent());
      args.put("task", node.task());
      if (route == null) {
        var summary = admin.plan(node.agent(), node.task(), null, null);
        require(summary.backend().equals("rei") && summary.tools().isEmpty());
        args.put("backendId", "rei-local");
      } else {
        require(
            external != null
                && external.owns(node.agent())
                && route.agent().equals(node.agent())
                && route.task().equals(node.task()));
        var selected = admin.external(node.agent(), null);
        require(
            "plan-http".equals(selected.profile().type())
                && selected.profile().account().equals(route.account())
                && selected.profile().model().equals(route.model()));
        args.put("backendId", "chatgpt-plan");
        args.put("accountRef", route.account());
        args.put("modelId", route.model());
        args.put("sourceRefs", route.sources());
        args.put("expectedOutput", route.expected());
      }
      String input = json(args);
      calls.add(new ParentCommands.Call(node.id(), "delegateTask", input));
      inputs.put(node.id(), DurableSubAgentRepository.hash(input));
      backends.put(node.id(), (String) args.get("backendId"));
    }
    binding =
        new Binding(
            owner.runId(),
            task,
            UUID.randomUUID().toString(),
            config,
            clock.instant().plus(timeout).toEpochMilli(),
            inputs,
            backends);
  }

  public String id() {
    return graph;
  }

  Binding binding() {
    return binding;
  }

  int slots(SubAgentDagSpec.Node node) {
    return routes.containsKey(node.id()) ? 16 : 1;
  }

  static String baseline(String encoded) {
    return "dag/v2/" + DurableSubAgentRepository.hash(encoded);
  }

  private static String json(Object item) {
    try {
      return JSON.writeValueAsString(item);
    } catch (java.io.IOException e) {
      throw new IllegalArgumentException("DAG encoding failed", e);
    }
  }

  private static void require(boolean valid) {
    if (!valid) throw new IllegalStateException("DAG owner or evidence unavailable");
  }

  public Outcome execute() {
    if (!started.compareAndSet(false, true)) {
      require(outcome != null);
      return service.get(owner, graph);
    }
    try {
      current();
      outcome = service.submit(run, spec, this);
      return outcome;
    } finally {
      stop();
    }
  }

  public void stop() {
    closing.set(true);
    var active = commands;
    if (active != null) active.stop();
  }

  public void stopNode(String id) {
    var active = Objects.requireNonNull(commands);
    int i = index(id);
    active.stopNode(
        i,
        () -> {
          var row = child(id);
          if (row.status().equals("QUEUED"))
            memory.claim(owner, row.id(), row.revision(), active.receipt(i));
          if (child(id).status().equals("RUNNING")) {
            memory.complete(row.id(), active.receipt(i), "CANCELLED", null);
            remember(row.id());
          }
        });
  }

  void open(SavedPlan saved, String uuid) {
    plan = saved;
    execution = uuid;
    remember(graph);
    revision = expected.get(graph).baseline();
    require(revision.equals(baseline(expected.get(graph).context())));
    for (var node : spec.nodes()) {
      var row = child(node.id());
      verify(plan, node, row);
      require(
          row.status().equals("QUEUED") && revision.equals(row.baseline()) && row.revision() == 0);
      expected.put(row.id(), row);
    }
    var active =
        installation.openDag(
            owner.projectId(),
            owner.conversationId(),
            owner.runId(),
            binding.task(),
            graph,
            revision,
            this::current);
    commands = active;
    run.bindParent(active);
    active.registerNodes(calls);
  }

  // Only called under the parent's outer fence after publication. No M transaction spans C or S.
  private void current() {
    require(
        !closing.get()
            && clock.millis() < binding.expires()
            && run.runContext() == owner
            && installation.installed());
    run.checkActive();
    authority.run();
    require(admin.safetyRevision(false).equals(binding.config()));
    for (var entry : expected.entrySet())
      require(entry.getValue().equals(memory.get(owner, entry.getKey())));
  }

  private void remember(String id) {
    expected.put(id, memory.get(owner, id));
  }

  private Checkpoint child(String node) {
    return memory.get(owner, plan.children().get(node));
  }

  private int index(String id) {
    for (int i = 0; i < calls.size(); i++) if (id.equals(calls.get(i).id())) return i;
    throw new IllegalArgumentException("Unknown graph node");
  }

  static void verify(SavedPlan plan, SubAgentDagSpec.Node node, Checkpoint child) {
    require(
        child.id().equals(plan.children().get(node.id()))
            && plan.graphId().equals(child.graphId())
            && child.kind().equals("CHILD")
            && child.parentRun().equals(plan.binding().parent())
            && child.agent().equals(node.agent())
            && child.task().equals(node.task())
            && child.context() == null);
    if (child.status().equals("COMPLETED")) {
      var saved = read(child);
      require(
          plan.graphId().equals(saved.graph())
              && plan.binding().generation().equals(saved.generation())
              && child.baseline().equals(saved.revision())
              && node.id().equals(saved.node())
              && child.run().equals(saved.receipt())
              && saved.version() == 1
              && saved.required().keySet().equals(java.util.Set.copyOf(node.dependencies())));
    }
  }

  private static Receipt read(Checkpoint row) {
    try {
      return JSON.readValue(row.result(), Receipt.class);
    } catch (java.io.IOException e) {
      throw new IllegalStateException("Invalid node receipt", e);
    }
  }

  private Map<String, String> dependencies(SubAgentDagSpec.Node node) {
    var hashes = new LinkedHashMap<String, String>();
    for (String dep : node.dependencies()) {
      var row = child(dep);
      var receipt = received.get(dep);
      require("COMPLETED".equals(row.status()) && receipt != null && receipt.equals(read(row)));
      hashes.put(dep, receipt.digest());
    }
    return hashes;
  }

  ParallelSubAgentDelegator.Batch wave(
      ParallelSubAgentDelegator parallel,
      List<ParallelSubAgentDelegator.Request> requests,
      LlmCallReservation budget,
      Duration timeout,
      boolean failFast) {
    for (var request : requests) {
      for (String dep : spec.nodes().get(index(request.id())).dependencies()) project(dep);
    }
    commands.locked(() -> {
      require(requests.size() <= spec.maxConcurrency());
      memory.atomic(() -> {
        for (var request : requests) {
          int i = index(request.id());
          dependencies(spec.nodes().get(i));
          var row = child(request.id());
          require(row.status().equals("QUEUED"));
          memory.claim(owner, row.id(), row.revision(), commands.receipt(i));
        }
        return null;
      });
      for (var request : requests) remember(plan.children().get(request.id()));
    });
    var batch = parallel.managed(requests, budget, this, timeout, failFast);
    // A saved S response can outlive the M write. Retry only that projection, under all
    // original guards, while the graph is still live. No callback or budget entry here.
    if (batch.status() != ParallelSubAgentDelegator.Status.TIMEOUT
        && batch.status() != ParallelSubAgentDelegator.Status.CANCELLED)
      for (var request : requests)
        if (pendingProjection.contains(request.id())) project(request.id());
    return batch;
  }

  private void project(String id) {
    int i = index(id);
    commands.project(
        i,
        response -> {
          var row = child(id);
          require(response.receipt().equals(row.run()));
          var receipt =
              new Receipt(
                  graph,
                  binding.generation(),
                  revision,
                  id,
                  commands.root(),
                  response.receipt(),
                  response.child(),
                  response.reference(),
                  response.digest(),
                  1,
                  dependencies(spec.nodes().get(i)));
          if (row.status().equals("COMPLETED")) require(receipt.equals(read(row)));
          else {
            if (row.status().equals("UNKNOWN") && pendingProjection.contains(id))
              memory.projectDag(row, json(receipt));
            else {
              require(row.status().equals("RUNNING"));
              memory.complete(row.id(), row.run(), "COMPLETED", json(receipt));
            }
            remember(row.id());
            require(receipt.equals(read(child(id))));
          }
          var old = received.putIfAbsent(id, receipt);
          require(old == null || old.equals(receipt));
        });
  }

  SubAgentResult dispatch(ParallelSubAgentDelegator.Request request, LlmCallReservation budget) {
    String id = request.id();
    var start = clock.instant();
    var costs = new Costs(id, budget);
    try {
      commands.invoke(
          index(id),
          () -> {
            var route = routes.get(id);
            if (route != null) {
              Object result = external.dispatch(owner, costs, run::checkActive, route);
              require(
                  result instanceof Map<?, ?> response
                      && "COMPLETED".equals(response.get("state")));
              return json(result);
            }
            var result =
                admin.parentLocal(
                    request.agent(),
                    request.task(),
                    owner,
                    costs,
                    run::checkActive,
                    commands.childCommand());
            require("COMPLETED".equals(result.state()) && "SUCCESS".equals(result.resultStatus()));
            return result.output();
          });
      pendingProjection.add(id);
      project(id);
      pendingProjection.remove(id);
      return new SubAgentResult(
          request.agent(),
          commands.receipt(index(id)),
          SubAgentResult.Status.COMPLETED,
          "",
          start,
          clock.instant());
    } finally {
      commands.locked(() -> {
        var row = child(id);
        if ("RUNNING".equals(row.status())) {
          memory.complete(row.id(), row.run(), "UNKNOWN", null);
          remember(row.id());
        }
      });
    }
  }

  // Called by the existing Local reservation or Plan activation while the parent fence is held.
  private final class Costs implements LlmCallReservation {
    private final String node;
    private final LlmCallReservation budget;

    Costs(String node, LlmCallReservation budget) {
      this.node = node;
      this.budget = budget;
    }

    public int remaining() {
      var row = child(node);
      return Math.min(row.maxCalls() - row.consumedCalls(), budget.remaining());
    }

    public boolean tryReserve() {
      var row = child(node);
      require(row.run().equals(commands.receipt(index(node))) && row.status().equals("RUNNING"));
      if (remaining() < 1) return false;
      boolean reserved =
          memory.atomic(() -> {
            require(memory.reserve(row.id(), row.run()));
            return budget.tryReserve();
          });
      remember(graph);
      remember(row.id());
      return reserved;
    }

    public void recordTotalTokens(Integer total) {
      run.sharedLlmReservation().recordTotalTokens(total);
    }

    public void recordLocalTokens(Integer amount) {
      run.sharedLlmReservation().recordLocalTokens(amount);
    }
  }

  void aggregate(Outcome result, Runnable complete) {
    for (var node : result.nodes()) if (node.status().equals("COMPLETED")) project(node.id());
    commands.locked(complete);
  }
}
