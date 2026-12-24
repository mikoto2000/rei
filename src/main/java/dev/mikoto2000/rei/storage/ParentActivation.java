package dev.mikoto2000.rei.storage;

import static dev.mikoto2000.rei.storage.ParentBoot.require;
import static dev.mikoto2000.rei.storage.SqliteDelegationLedger.statement;
import static dev.mikoto2000.rei.storage.SqliteDelegationLedger.update;

import dev.mikoto2000.rei.toolcontract.ParentCommands;
import dev.mikoto2000.rei.toolcontract.ParentOrigin;
import dev.mikoto2000.rei.toolcontract.ParentOrigin.Key;
import dev.mikoto2000.rei.toolcontract.ParentOrigin.Slot;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Per-run authority. Only the ordered, individually dispatched callback receives the capability.
 */
public final class ParentActivation implements ParentCommands.Dag {
  private static final ScopedValue<Command> CURRENT = ScopedValue.newInstance();
  private final ParentBoot boot;
  private final Key key;
  private final Runnable authority;
  private final ProtectedDelegationSnapshots snapshots;
  private final java.util.concurrent.ConcurrentHashMap<String, Runnable> permissions =
      new java.util.concurrent.ConcurrentHashMap<>();
  private volatile boolean stopped;
  private volatile boolean transferPending;
  private volatile boolean usageFailed;

  public boolean transferPending() {
    return transferPending || usageFailed;
  }

  private final java.util.Set<String> cancelled = new java.util.HashSet<>();
  private final java.util.Map<String, String> claimed = new java.util.HashMap<>();
  private final java.util.Map<String, ParentOrigin.GraphEntry> graphEntries =
      new java.util.LinkedHashMap<>();
  private final java.util.Map<String, Saved> versions = new java.util.HashMap<>();

  private record Admission(
      String agent, String profile, String plan, String attempt, String lineage, String grant) {}

  private final java.util.Map<String, Admission> admissions = new java.util.HashMap<>();
  private final java.util.Set<String> reserved = new java.util.HashSet<>();
  private final java.util.Set<String> subscribed = new java.util.HashSet<>();
  private final java.util.Set<String> adopted = new java.util.HashSet<>();
  private long step;
  private List<Slot> slots = List.of();

  private final ParentCommands.Origin source;

  ParentActivation(ParentBoot boot, Key key, Runnable authority, ParentCommands.Origin source) {
    this.source = source;
    this.boot = boot;
    this.key = key;
    this.authority = authority;
    snapshots = new ProtectedDelegationSnapshots(boot.db);
  }

  static String digest(Object value) {
    try {
      return java.util.HexFormat.of()
          .formatHex(
              java.security.MessageDigest.getInstance("SHA-256")
                  .digest(StorageDatabase.JSON.writeValueAsBytes(value)));
    } catch (java.security.NoSuchAlgorithmException | java.io.IOException e) {
      throw new IllegalArgumentException(e);
    }
  }

  @Override
  public String parent() {
    return key.parent();
  }

  public String root() {
    return key.root();
  }

  @Override
  public void stop() {
    if (!stopped) {
      boot.stop(key);
      stopped = true;
    }
  }

  public boolean disclosureOwner(ParentBoot expected, String plan) {
    return boot == expected && key.authority().equals("source/v1/" + plan);
  }

  public void checkDisclosure() {
    require(key.authority().startsWith("source/v1/"));
    if (boot.inside()) boot.requireScope(key, authority);
    else guard(() -> null);
  }

  ParentBoot sourceBoot() {
    return boot;
  }

  <T> T disclosure(SqliteDelegationLedger.Scope scope, Supplier<T> work) {
    require(
        key.authority().startsWith("source/v1/")
            && scope.project().equals(key.project())
            && scope.session().equals(key.session())
            && scope.principal().equals(key.principal()));
    return guard(() -> {
      writeHeld(c -> null);
      return work.get();
    });
  }

  private void touch(Connection db) throws SQLException {
    boot.requireScope(key, authority);
    require(
        update(
                db,
                """
                UPDATE delegation_parent_roots SET revision=revision+1 WHERE root=? AND project=? AND session=? AND principal=?
                AND parent=? AND authority=? AND owner=? AND boot=? AND epoch=1 AND stop_version=0 AND state='OPEN'
                """,
                key.root(),
                key.project(),
                key.session(),
                key.principal(),
                parent(),
                key.authority(),
                key.task(),
                boot.id)
            == 1);
  }

  private <T> T guard(Supplier<T> work) {
    return boot.guard(
        key,
        authority,
        () -> {
          if (batch() && !slots.isEmpty()) {
            require(!transferPending());
            verifyNodes();
          }
          return work.get();
        });
  }

  // Compare to the original batch, not just the number of rows in a possibly restored DB.
  private void verifyNodes() {
    require(
        boot.origin.graphEntries(key, digest(slots)).equals(List.copyOf(graphEntries.values())));
    for (var e : graphEntries.values())
      if (e.admission() != null) boot.childWitness(key, e.admission());
    boot.db.read(c -> {
      int count = 0;
      try (var query =
              statement(
                  c,
                  """
                  SELECT a.receipt,a.slot,a.input,a.child,a.version,a.response,a.digest,a.adopted,
                       a.agent,a.profile,a.plan,a.attempt,a.lineage,a.grant_digest,
                       coalesce(s.reserved,a.local_reserved) held,a.local_calls
                    FROM delegation_parent_admissions a LEFT JOIN delegation_shell_activations s ON s.attempt=a.attempt
                    WHERE a.root=? AND a.path=?
                  """,
                  root(),
                  path());
          var r = query.executeQuery()) {
        while (r.next()) {
          var id = r.getString(1);
          var entry = graphEntries.get(id);
          require(
              entry != null
                  && id.equals(entry.admission())
                  && entry.slot().key().equals(r.getString(2))
                  && entry.slot().input().equals(r.getString(3))
                  && r.getString(4).equals(claimed.get(id)));
          require(
              new Admission(
                          r.getString("agent"),
                          r.getString("profile"),
                          r.getString("plan"),
                          r.getString("attempt"),
                          r.getString("lineage"),
                          r.getString("grant_digest"))
                      .equals(admissions.get(id))
                  && r.getInt("held") == (reserved.contains(id) ? 1 : 0)
                  && r.getInt("local_calls") == (subscribed.contains(id) ? 1 : 0)
                  && r.getInt("adopted") == (adopted.contains(id) ? 1 : 0));
          var saved = versions.get(id);
          require(
              saved == null
                  ? r.getInt(5) == 0
                  : r.getInt(5) == 1
                      && r.getInt(8) == 1
                      && saved.equals(new Saved(r.getString(6), r.getString(7))));
          count++;
        }
      }
      require(count == graphEntries.values().stream().filter(e -> e.admission() != null).count());
      return null;
    });
  }

  private <T> T write(StorageDatabase.Work<T> work) {
    return guard(() -> writeHeld(work));
  }

  private <T> T writeHeld(StorageDatabase.Work<T> work) {
    boot.requireScope(key, authority);
    return boot.db.transaction(c -> {
      touch(c);
      return work.run(c);
    });
  }

  @Override
  public void beforeModel() {
    require(!batch());
    begin();
  }

  private void begin() {
    guard(() -> {
      boot.db.transaction(c -> {
        touch(c);
        return null;
      });
      if (source != null) boot.checkGoal(key);
      step = boot.origin.begin(key);
      slots = List.of();
      return null;
    });
  }

  private static Object input(Call call) {
    try {
      var parsed =
          StorageDatabase.JSON
              .readerFor(Object.class)
              .with(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
              .with(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
              .readValue(call.arguments());
      if (!(parsed instanceof java.util.Map<?, ?> args)) throw new IllegalArgumentException();
      require("delegateTask".equals(call.name()) && call.id() != null && !call.id().isBlank());
      require(
          args.get("agent") instanceof String a
              && !a.isBlank()
              && args.get("task") instanceof String t
              && !t.isBlank());
      var required =
          java.util.Set.of("chatgpt-plan", "copilot").contains(args.get("backendId"))
              ? java.util.Set.of(
                  "agent",
                  "task",
                  "backendId",
                  "accountRef",
                  "modelId",
                  "sourceRefs",
                  "expectedOutput")
              : java.util.Set.of("agent", "task", "backendId");
      require(
          required.equals(args.keySet())
              && ("rei-local".equals(args.get("backendId"))
                  || "chatgpt-plan".equals(args.get("backendId"))
                  || "copilot".equals(args.get("backendId"))));
      for (var field : required) {
        Object value = args.get(field);
        if (field.equals("sourceRefs"))
          require(
              value instanceof List<?> refs
                  && !refs.isEmpty()
                  && refs.stream().allMatch(v -> v instanceof String s && !s.isBlank()));
        else require(value instanceof String s && !s.isBlank());
      }
      if ("copilot".equals(args.get("backendId"))) {
        var ordered = new java.util.TreeMap<String, Object>();
        for (String field : required) ordered.put(field, args.get(field));
        return ordered;
      }
      return args;
    } catch (java.io.IOException e) {
      throw new IllegalArgumentException("Ambiguous delegation arguments", e);
    }
  }

  @Override
  public void accept(String reference, List<Call> calls, List<String> completed) {
    require(!batch());
    register(reference, calls, completed);
  }

  private boolean batch() {
    return key.authority().startsWith("dag/v1/") || single();
  }

  private boolean single() {
    return ParentAdmissionProof.single(key);
  }

  public static String reviewChild(String parent) {
    return UUID.nameUUIDFromBytes(("fixed-review/v1/" + parent).getBytes(StandardCharsets.UTF_8))
        .toString();
  }

  private boolean review() {
    return key.authority().startsWith("review/v1/");
  }

  private String path() {
    if (review()) return "review";
    if (single()) return ParentAdmissionProof.path(key);
    return batch() ? "dag" : source == null ? "parent" : "goal";
  }

  private String proposalChild;

  public static String proposalChild(String task) {
    return UUID.nameUUIDFromBytes(("copilot-proposal/v1/" + task).getBytes(StandardCharsets.UTF_8))
        .toString();
  }

  public void registerProposal(Call call) {
    require(ParentAdmissionProof.implementation(key) && step == 0 && proposalChild == null);
    proposalChild = proposalChild(key.task());
    registerNodes(List.of(call));
  }

  public void registerNodes(List<Call> calls) {
    require(batch() && step == 0 && calls.size() <= (single() ? 1 : 16));
    begin();
    register(key.authority(), calls, List.of());
  }

  public String receipt(int index) {
    require(batch());
    return slots.get(index).receipt();
  }

  public void seal(String memoryDigest) {
    require(batch());
    boot.requireScope(key, authority);
    boot.sealBatch(key, memoryDigest);
  }

  public void locked(Runnable action) {
    require(batch());
    guard(() -> {
      writeHeld(c -> null);
      action.run();
      return null;
    });
  }

  public void stopNodes(Supplier<List<Integer>> close) {
    require(batch() && !single());
    var stopped =
        guard(() -> {
          writeHeld(c -> null);
          var receipts = close.get().stream().map(this::receipt).toList();
          cancelled.addAll(receipts);
          return receipts;
        });
    // No ledger cancellation or handle delivery under the parent fence.
    for (String receipt : stopped) boot.stopChild(key, receipt);
  }

  private void available(Slot slot) {
    require(!cancelled.contains(slot.receipt()));
  }

  private void register(String reference, List<Call> calls, List<String> completed) {
    require(
        step > 0
            && reference != null
            && !reference.isBlank()
            && !calls.isEmpty()
            && completed.size() <= calls.size());
    if (review()) require(step == 1 && calls.size() == 1 && reference.equals(key.authority()));
    if (source != null) {
      require(calls.size() == 1);
      var expected = new Call("expected", "delegateTask", source.expected(step));
      require(input(expected).equals(input(calls.getFirst())));
    }
    var batch = new ArrayList<Slot>();
    var ids = new java.util.HashSet<String>();
    for (var call : calls) {
      require(ids.add(call.id()));
      String slot =
          batch()
              ? single() ? path() + "/v1/0" : ParentCommands.Dag.slot(batch.size(), call.id())
              : "v1:" + step + ":" + batch.size();
      String receipt = digest(List.of(root(), path(), slot));
      batch.add(
          new Slot(slot, receipt, digest(List.of(key, "delegateTask/v1", input(call))), call.id()));
    }
    guard(() -> {
      boot.origin.accept(key, step, reference, digest(batch), batch);
      slots = List.copyOf(batch);
      if (batch())
        for (var entry : slots)
          graphEntries.put(
              entry.receipt(), new ParentOrigin.GraphEntry(entry, "READY", null, null, null));
      return null;
    });
    for (int i = 0; i < completed.size(); i++)
      require(replay(batch.get(i)).equals(completed.get(i)));
  }

  private record Saved(String id, String sha) {}

  private void checkProjection(Connection c, String receipt)
      throws SQLException, java.io.IOException {
    try (var q =
            statement(
                c,
                """
                SELECT a.id,a.exposure_scope FROM delegation_parent_admissions p
                JOIN delegation_attempts a ON a.id=p.attempt WHERE p.receipt=?
                """,
                receipt);
        var r = q.executeQuery()) {
      if (r.next()) GrantReservations.enforce(boot.db, c, r.getString(2), r.getString(1), true);
    }
  }

  public void project(int index, java.util.function.Consumer<Projection> receive) {
    require(batch());
    replay(slots.get(index), receive);
  }

  private String replay(Slot s) {
    return replay(s, null);
  }

  private String replay(Slot s, java.util.function.Consumer<Projection> receive) {
    var result =
        write(c -> {
          available(s);
          checkProjection(c, s.receipt());
          try (var query =
                  statement(
                      c,
                      """
                      SELECT response,digest FROM delegation_parent_admissions WHERE root=? AND receipt=? AND input=? AND slot=? AND adopted=1 AND version=1
                      """,
                      root(),
                      s.receipt(),
                      s.input(),
                      s.key());
              var row = query.executeQuery()) {
            require(row.next());
            return new Saved(row.getString(1), row.getString(2));
          }
        });
    var ref = new ProtectedDelegationSnapshots.Ref(result.id(), result.sha());
    String value =
        new String(
            snapshots.read(
                new SqliteDelegationLedger.Scope(key.project(), key.session(), key.principal()),
                ref),
            StandardCharsets.UTF_8);
    return guard(() -> {
      boot.childWitness(key, s.receipt());
      java.util.Objects.requireNonNull(permissions.get(s.receipt()), "Unverified projection").run();
      if (source != null) boot.checkGoal(key);
      available(s);
      boot.origin.response(key, s, ref.encoded(), digest(value));
      if (batch())
        graphEntries.put(
            s.receipt(),
            new ParentOrigin.GraphEntry(s, "SAVED", s.receipt(), ref.encoded(), digest(value)));
      if (review()) ReviewEvidence.seal(boot, key, s.receipt());
      if (receive != null)
        receive.accept(
            new Projection(
                s.receipt(),
                java.util.Objects.requireNonNull(claimed.get(s.receipt())),
                ref.encoded(),
                ref.sha256(),
                value));
      return value;
    });
  }

  @Override
  public void waitForApproval(int ordinal) {
    require(!batch());
    guard(() -> {
      var slot = slots.get(ordinal);
      require(boot.unissued(slot.receipt()));
      boot.origin.waitForApproval(key, slot);
      return null;
    });
  }

  @Override
  public String invoke(int ordinal, Supplier<String> callback) {
    var slot = slots.get(ordinal);
    var command = new Command(slot);
    if (!guard(
        () -> {
          if (source != null) boot.checkGoal(key);
          available(slot);
          if (batch() && claimed.containsKey(slot.receipt())) return false;
          if (!boot.origin.claim(key, slot)) return false;
          if (batch()) {
            claimed.put(slot.receipt(), command.child());
            graphEntries.put(
                slot.receipt(), new ParentOrigin.GraphEntry(slot, "CLAIMED", null, null, null));
          }
          return true;
        })) return replay(slot);
    String value = ScopedValue.where(CURRENT, command).call(callback::get);
    var ref =
        snapshots.save(
            new SqliteDelegationLedger.Scope(key.project(), key.session(), key.principal()),
            value.getBytes(StandardCharsets.UTF_8));
    write(c -> {
      available(slot);
      require(
          update(
                  c,
                  """
                  UPDATE delegation_parent_admissions SET version=1,response=?,digest=? WHERE receipt=? AND root=? AND child=? AND version=0 AND adopted=1
                  """,
                  ref.id(),
                  ref.sha256(),
                  slot.receipt(),
                  root(),
                  command.child)
              == 1);
      if (batch()) versions.put(slot.receipt(), new Saved(ref.id(), ref.sha256()));
      return null;
    });
    return replay(slot);
  }

  @Override
  public void checkpoint(List<String> responses, Runnable save) {
    require(!batch() && responses.size() == slots.size() && !slots.isEmpty());
    var ack =
        new ParentOrigin.Ack(
            root(),
            step,
            responses.stream().map(ParentActivation::digest).toList(),
            source != null,
            () -> {
              if (source != null) source.receive(step);
            });
    guard(() -> {
      boot.db.transaction(c -> {
        touch(c);
        return null;
      });
      for (var slot : slots) {
        boot.childWitness(key, slot.receipt());
        java.util.Objects.requireNonNull(permissions.get(slot.receipt())).run();
      }
      if (source != null) boot.checkGoal(key);
      ScopedValue.where(ParentOrigin.ACK, ack).run(save);
      return null;
    });
  }

  public static Command current() {
    return CURRENT.isBound() ? CURRENT.get() : null;
  }

  @Override
  public Command childCommand() {
    var command = current();
    require(command != null && command.activation() == this);
    return command;
  }

  public final class Command implements ParentCommands.Child {
    private ParentActivation activation() {
      return ParentActivation.this;
    }

    private final String child =
        review()
            ? reviewChild(key.parent())
            : proposalChild != null ? proposalChild : UUID.randomUUID().toString();
    private final Slot slot;
    private String budgetAttempt;
    private String budgetPlan;

    // Only changed inside the root's outer fence. Any exceptional exit between
    // intent and acknowledgement must block the next guard, including another slot.
    void transferring(boolean pending) {
      requireScope();
      if (batch()) {
        if (!pending) require(reserved.add(slot.receipt()));
        transferPending = pending;
      }
    }

    boolean reserve(int ordinal, java.util.function.BooleanSupplier parent) {
      return source == null
          ? parent.getAsBoolean()
          : source.reserve(slot.receipt(), budgetAttempt, ordinal, budgetPlan, parent);
    }

    void observe(int ordinal, Long tokens) {
      if (source != null) source.observe(slot.receipt(), ordinal, tokens);
    }

    private Command(Slot slot) {
      this.slot = slot;
    }

    @Override
    public ParentCommands.Authority authority() {
      return boot;
    }

    public String child() {
      return child;
    }

    public String subject() {
      if (review()) return key.authority();
      return batch() ? path() : source == null ? "parent-run" : "goal";
    }

    public void requireCopilot(dev.mikoto2000.rei.toolcontract.StandingPlanDispatch.Input input) {
      require(current() == this && subject().equals("parent-run"));
      var bound =
          new java.util.TreeMap<>(
              java.util.Map.of(
                  "backendId",
                  "copilot",
                  "agent",
                  input.agent(),
                  "task",
                  input.task(),
                  "modelId",
                  input.model(),
                  "accountRef",
                  input.account(),
                  "sourceRefs",
                  input.sources(),
                  "expectedOutput",
                  input.expected()));
      require(slot.input().equals(digest(List.of(key, "delegateTask/v1", bound))));
    }

    public void requireProposal(String task, Call call) {
      require(
          current() == this
              && ParentAdmissionProof.implementation(key)
              && child.equals(proposalChild)
              && task.equals(key.task())
              && slot.input().equals(digest(List.of(key, "delegateTask/v1", input(call)))));
    }

    public String rootId() {
      return root();
    }

    public void verify(String parentId, String project, String session) {
      require(
          parent().equals(parentId)
              && key.project().equals(project)
              && key.session().equals(session));
    }

    <T> T fenced(Supplier<T> start) {
      return guard(start);
    }

    private <T> T guard(Supplier<T> work) {
      return ParentActivation.this.guard(() -> {
        available(slot);
        return work.get();
      });
    }

    public void cancelWith(Runnable cancel) {
      try {
        guard(() -> {
          boot.children.put(slot.receipt(), cancel);
          return null;
        });
      } catch (RuntimeException e) {
        cancel.run();
        throw new IllegalStateException("Parent closed before handle registration", e);
      }
    }

    public void finished() {
      boot.children.remove(slot.receipt());
    }

    void check(Connection c, String id) throws SQLException {
      touch(c);
      boot.childWitness(key, slot.receipt());
      require(
          update(
                  c,
                  "UPDATE delegation_parent_admissions SET plan=plan WHERE receipt=? AND root=? AND child=? AND attempt=? AND adopted=0",
                  slot.receipt(),
                  root(),
                  child,
                  id)
              == 1);
    }

    void bind(
        Connection c,
        String agent,
        String profile,
        String plan,
        String attempt,
        String lineage,
        String grant)
        throws SQLException {
      require(
          update(
                  c,
                  """
                  INSERT INTO delegation_parent_admissions(receipt,root,path,slot,input,agent,profile,plan,child,attempt,lineage,grant_digest)
                  VALUES(?,?,?,?,?,?,?,?,?,?,?,?)
                  """,
                  slot.receipt(),
                  root(),
                  path(),
                  slot.key(),
                  slot.input(),
                  agent,
                  profile,
                  plan,
                  child,
                  attempt,
                  lineage,
                  grant)
              == 1);
      if (batch())
        require(
            admissions.putIfAbsent(
                    slot.receipt(), new Admission(agent, profile, plan, attempt, lineage, grant))
                == null);
      budgetAttempt = attempt == null ? child : attempt;
      budgetPlan = attempt == null ? digest(List.of(slot.input(), agent, profile, plan)) : plan;
    }

    void debit(Connection c, String id, String lineage, String grant) throws SQLException {
      require(
          update(
                  c,
                  "UPDATE delegation_parent_admissions SET plan=plan WHERE receipt=? AND attempt=? AND lineage=? AND grant_digest=?",
                  slot.receipt(),
                  id,
                  lineage,
                  grant)
              == 1);
    }

    void intent() {
      boot.issue(key, slot.receipt());
    }

    // Claim is durable. Recheck the live Goal without recursively entering the root fence.
    void beforeHandoff() {
      requireScope();
      if (source != null || batch() || review()) {
        if (review()) {
          boot.childWitness(key, slot.receipt());
          require(
              boot.origin
                  .graphEntries(key, digest(slots))
                  .equals(
                      List.of(
                          new ParentOrigin.GraphEntry(
                              slot, "CLAIMED", slot.receipt(), null, null))));
        }
        available(slot);
        authority.run();
        boot.verify();
      }
    }

    void requireScope() {
      boot.requireScope(key, authority);
    }

    void opening(Connection c) throws SQLException {
      touch(c);
    }

    void bound() {
      boot.origin.bind(key, slot);
      if (batch())
        graphEntries.put(
            slot.receipt(),
            new ParentOrigin.GraphEntry(slot, "CLAIMED", slot.receipt(), null, null));
    }

    public void local(String agent, String profile, String plan) {
      guard(() -> {
        intent();
        writeHeld(c -> {
          bind(c, agent, profile, plan, null, null, null);
          return null;
        });
        bound();
        return null;
      });
    }

    public void startLocal(Runnable subscribe) {
      guard(() -> {
        boot.childWitness(key, slot.receipt());
        boot.db.transaction(c -> {
          touch(c);
          require(
              update(
                      c,
                      "UPDATE delegation_parent_admissions SET local_calls=1,local_unknown=1 WHERE receipt=? AND child=? AND attempt IS NULL AND local_calls=0 AND local_reserved=1 AND adopted=0",
                      slot.receipt(),
                      child)
                  == 1);
          return null;
        });
        if (batch()) require(subscribed.add(slot.receipt()));
        beforeHandoff();
        subscribe.run();
        return null;
      });
    }

    private void recordUsage(StorageDatabase.Work<Void> write) {
      try {
        boot.db.transaction(write);
      } catch (RuntimeException | Error problem) {
        if (batch()) usageFailed = true;
        throw problem;
      }
    }

    public void usage(Integer tokens) {
      if (tokens != null && tokens >= 0)
        recordUsage(c -> {
          require(
              update(
                      c,
                      """
                      UPDATE delegation_parent_admissions SET
                        local_tokens=MAX(coalesce(local_tokens,0),?),
                        local_unknown=CASE WHEN local_tokens=? THEN local_unknown ELSE 1 END
                      WHERE root=? AND receipt=? AND child=? AND attempt IS NULL AND local_calls=1
                      """,
                      tokens,
                      tokens,
                      root(),
                      slot.receipt(),
                      child)
                  == 1);
          return null;
        });
    }

    public void confirmUsage(int total) {
      recordUsage(c -> {
        require(
            update(
                    c,
                    """
                    UPDATE delegation_parent_admissions SET local_unknown=0
                    WHERE root=? AND receipt=? AND child=? AND attempt IS NULL AND local_calls=1
                      AND plan GLOB 'usage-v2/*' AND local_tokens=? AND local_unknown=1
                    """,
                    root(),
                    slot.receipt(),
                    child,
                    total)
                == 1);
        return null;
      });
      observe(1, (long) total);
    }

    public void requireProjection(Runnable check) {
      require(permissions.putIfAbsent(slot.receipt(), check) == null);
    }

    public boolean reserveLocal(
        java.util.function.BooleanSupplier available, java.util.function.BooleanSupplier reserve) {
      return guard(() -> {
        if (batch() && !available.getAsBoolean()) return false;
        boot.childWitness(key, slot.receipt());
        boot.db.transaction(c -> {
          touch(c);
          require(
              update(
                      c,
                      "UPDATE delegation_parent_admissions SET local_reserved=2 WHERE receipt=? AND child=? AND local_reserved=0 AND local_calls=0 AND attempt IS NULL",
                      slot.receipt(),
                      child)
                  == 1);
          transferring(true);
          return null;
        });
        if (!reserve(1, reserve)) return false;
        boot.db.transaction(c -> {
          touch(c);
          require(
              update(
                      c,
                      "UPDATE delegation_parent_admissions SET local_reserved=1 WHERE receipt=? AND child=? AND local_reserved=2",
                      slot.receipt(),
                      child)
                  == 1);
          return null;
        });
        transferring(false);
        return true;
      });
    }

    public void adopt() {
      guard(() -> {
        adoptHeld();
        return null;
      });
    }

    @Override
    public boolean requiresSuccess() {
      return batch();
    }

    @Override
    public void adoptLocal(Object configuration, Runnable check) {
      guard(() -> {
        synchronized (configuration) {
          check.run();
          adoptHeld();
        }
        return null;
      });
    }

    private void adoptHeld() {
      boot.childWitness(key, slot.receipt());
      writeHeld(c -> {
        checkProjection(c, slot.receipt());
        require(
            update(
                    c,
                    """
                    UPDATE delegation_parent_admissions SET adopted=1 WHERE receipt=? AND root=? AND child=? AND adopted=0 AND
                    ((attempt IS NULL AND local_calls=1) OR EXISTS(SELECT 1 FROM delegation_attempts WHERE id=attempt AND state='COMPLETE'))
                    """,
                    slot.receipt(),
                    root(),
                    child)
                == 1);
        return null;
      });
      if (batch()) require(adopted.add(slot.receipt()));
    }
  }
}
