package dev.mikoto2000.rei.temporal;

import static dev.mikoto2000.rei.temporal.ScheduleReceipts.hash;
import static dev.mikoto2000.rei.temporal.ScheduleReceipts.require;

import dev.mikoto2000.rei.temporal.PersistentAgentScheduler.Entry;
import dev.mikoto2000.rei.temporal.ScheduleReceipts.Definition;
import dev.mikoto2000.rei.toolcontract.ParentCommands;
import dev.mikoto2000.rei.tooldelivery.ReadingRun;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.function.Function;
import java.util.function.Supplier;

/** An optional trusted Application binding. Never assembled from timer text or Tool arguments. */
public final class ScheduleDelegations {
  private static final String SERVICE = "rei-scheduler";

  /**
   * Recheck the registered project, session, delegator, service, policy and host capability.
   * Changes must use the same installation's authority fence. No I/O or re-entry here.
   */
  @FunctionalInterface
  public interface Authority {
    void check(ReadingRun delegator, String service, String policy);
  }

  private record Permit(
      ReadingRun owner,
      ParentCommands.Installation installation,
      ParentCommands.Review review,
      String id,
      Definition expected) {}

  @FunctionalInterface
  private interface Transition {
    void apply(String project, String id, String from, String to);
  }

  private final Transition transition;
  private final java.util.function.BiConsumer<Entry, String> completed;

  @FunctionalInterface
  private interface History {
    void append(String id, String state, String detail);
  }

  private final History recordHistory;
  private final ScheduleReceipts c;
  private final Supplier<? extends ReadingRun> authenticatedShell;
  private final Authority authority;
  private final Executor executor;
  private volatile ParentCommands.Installation reader;
  private final Map<String, Permit> permits = new ConcurrentHashMap<>();

  // This is an inert proposal, never a permit. It is retained only by the originating live Host.
  private record Handoff(Permit from, Firing completed, Definition next) {}

  private final Map<String, Handoff> proposed = new ConcurrentHashMap<>();
  // A live owner cannot forget a cancellation when its C history alone is rolled back.
  private final Map<String, String> cancelledRuns = new ConcurrentHashMap<>();
  private final Map<String, Delivery> active = new ConcurrentHashMap<>();

  public ScheduleDelegations(
      PersistentAgentScheduler timers,
      ParentCommands.Installation installation,
      Supplier<? extends ReadingRun> authenticatedShell,
      Authority authority,
      Executor executor) {
    transition = timers::transition;
    completed = (entry, receipt) -> timers.finish(entry, "COMPLETED", receipt);
    recordHistory = timers::history;
    c = timers.receipts;
    this.authenticatedShell = authenticatedShell;
    this.authority = authority;
    this.executor = executor;
    attach(installation);
    timers.install(this);
  }

  /** A replacement boot can only inspect the old receipts. */
  public synchronized void attach(ParentCommands.Installation next) {
    require(next.installed() && next.uses(c.source) && (reader == null || !reader.installed()));
    proposed.clear();
    cancelledRuns.clear();
    permits.clear();
    reader = next;
  }

  boolean available() {
    return reader.installed()
        && !org.springframework.transaction.support.TransactionSynchronizationManager
            .isActualTransactionActive();
  }

  private ReadingRun viewer() {
    var owner = authenticatedShell.get();
    require(
        PersistentAgentScheduler.outsideRun()
            && owner != null
            && "SHELL".equals(owner.sourceName())
            && "EXCLUSIVE".equals(owner.modeName())
            && !owner.conversationId().startsWith("subagent:"));
    return owner;
  }

  void verifyShell(String project, String session) {
    var caller = viewer();
    if (!caller.projectId().equals(project) || !caller.conversationId().equals(session))
      throw new dev.mikoto2000.rei.toolcontract.DelegationProblem(
          dev.mikoto2000.rei.toolcontract.DelegationProblem.Code.EXECUTION_OWNER_DENIED);
  }

  public List<String> list() {
    var caller = viewer();
    return c.db
        .sql(
            """
            SELECT a.id FROM agent_schedules a JOIN agent_schedule_bindings b USING(id)
            WHERE a.project=? AND a.session=? AND a.root=? AND b.delegator='local-shell'
            ORDER BY a.created DESC,a.id LIMIT 256
            """)
        .params(caller.projectId(), caller.conversationId(), caller.projectRoot().toString())
        .query(String.class)
        .list();
  }

  private Entry owned(String id) {
    var owner = viewer();
    if (c.db
            .sql(
                """
                SELECT count(*) FROM agent_schedules WHERE id=? AND project=? AND session=? AND root=?
                """)
            .params(id, owner.projectId(), owner.conversationId(), owner.projectRoot().toString())
            .query(Integer.class)
            .single()
        != 1)
      throw new dev.mikoto2000.rei.toolcontract.DelegationProblem(
          dev.mikoto2000.rei.toolcontract.DelegationProblem.Code.EXECUTION_OWNER_DENIED);
    var e = c.entry(owner.projectId(), id);
    require(
        e.task().conversationId().equals(owner.conversationId())
            && e.projectRoot().equals(owner.projectRoot().toString())
            && "local-shell".equals(c.binding(id).delegator()));
    var def = c.binding(id);
    require(
        SERVICE.equals(def.service())
            && def.revision()
                .equals(c.revision(e, def.service(), def.policy(), def.expires(), def.total())));
    return e;
  }

  /**
   * The Host supplies one existing bounded cron or interval registration. Publication follows C
   * commit.
   */
  public String register(
      ParentCommands.Review review,
      String policy,
      Instant deadline,
      Function<String, ScheduledAgentTask> create) {
    var owner = viewer();
    var boot = reader;
    require(
        owner.equals(review.owner())
            && !policy.isBlank()
            && boot.installed()
            && deadline.isAfter(c.clock.instant())
            && !review.binding().isBlank());
    authority.check(owner, SERVICE, policy);
    review.current().run();
    String action =
        "review/v1/"
            + hash(
                review.input().name(),
                review.input().id(),
                review.input().arguments(),
                review.binding());
    var e =
        c.tx.execute(status -> {
          require(status.isNewTransaction());
          var task =
              PersistentAgentScheduler.inRun(
                  owner,
                  () -> ScopedValue.where(c.registering, true).call(() -> create.apply(action)));
          var entry = c.entry(owner.projectId(), task.id());
          require(
              entry.status().equals("PENDING")
                  && action.equals(entry.task().action())
                  && entry.task().conversationId().equals(owner.conversationId())
                  && entry.projectRoot().equals(owner.projectRoot().toString()));
          var rule = c.rule(task.id());
          var revision =
              c.revision(entry, SERVICE, policy, deadline.toEpochMilli(), rule.remaining());
          c.db
              .sql(
                  """
                  INSERT INTO agent_schedule_bindings(id,revision,service,delegator,policy,expires,zone,total,due)
                    VALUES(?,?,?,'local-shell',?,?,?,?,?)
                  """)
              .params(
                  task.id(),
                  revision,
                  SERVICE,
                  policy,
                  deadline.toEpochMilli(),
                  rule.zone(),
                  rule.remaining(),
                  entry.task().executeAt().toEpochMilli())
              .update();
          return new Permit(owner, boot, review, task.id(), c.binding(task.id()));
        });
    String id = e.id();
    require(permits.putIfAbsent(id, e) == null);
    return id;
  }

  public void activate(String id) {
    var entry = owned(id);
    var def = c.binding(id);
    var permit = permits.get(id);
    if (permit == null) throw new IllegalStateException("Host selection required");
    authorized(permit, def);
    c.tx.executeWithoutResult(status -> {
      c.check(entry, def);
      ScopedValue.where(c.internal, true)
          .run(() -> transition.apply(entry.projectId(), id, "PENDING", "ARMED"));
    });
  }

  public void cancel(String id) {
    var entry = owned(id);
    if ("RUNNING".equals(entry.status())) {
      c.tx.executeWithoutResult(status -> {
        require(status.isNewTransaction());
        // Serialize with finish on the C writer. The current firing retains its own R56 fence.
        require(
            c.db
                    .sql(
                        """
                        INSERT INTO agent_schedule_history(id,status,timestamp,detail)
                          SELECT id,'FUTURE_CANCELLED',?,run FROM agent_schedules
                          WHERE id=? AND run=? AND status='RUNNING'
                            AND NOT EXISTS(SELECT 1 FROM agent_schedule_history WHERE id=? AND status='FUTURE_CANCELLED')
                        """)
                    .params(c.clock.millis(), id, entry.runId(), id)
                    .update()
                == 1);
        cancelledRuns.put(id, entry.runId());
      });
      return;
    }
    require(List.of("PENDING", "ARMED").contains(entry.status()));
    c.tx.executeWithoutResult(status -> {
      require(status.isNewTransaction());
      ScopedValue.where(c.internal, true)
          .run(() -> transition.apply(entry.projectId(), id, entry.status(), "CANCELLED"));
      proposed.remove(id);
      permits.remove(id);
    });
  }

  // A cancellation can still be committing on another C connection. It stops only later runs.
  // The serialized finish below must also see its durable history before advancing.
  private boolean permitsCurrentRun(String id, String run) {
    String cancelled = cancelledRuns.get(id);
    return cancelled == null || cancelled.equals(run);
  }

  private boolean cancellationMatches(String id, String run) {
    var cancelled = cancelledRuns.get(id);
    return cancelled == null
        || (cancelled.equals(run)
            && c.db
                    .sql(
                        "SELECT count(*) FROM agent_schedule_history WHERE id=? AND status='FUTURE_CANCELLED' AND detail=?")
                    .params(id, run)
                    .query(Integer.class)
                    .single()
                == 1);
  }

  private void authorized(Permit permit, Definition def) {
    require(
        permit.installation() == reader
            && reader.installed()
            && SERVICE.equals(def.service())
            && permit.expected().equals(def)
            && c.clock.millis() < def.expires());
    authority.check(permit.owner(), SERVICE, def.policy());
    permit.review().current().run();
  }

  private record Firing(
      String id,
      int generation,
      long due,
      long started,
      String run,
      String revision,
      String receipt,
      String state,
      String root,
      String admission,
      String child,
      String response,
      String digest) {
    String proof() {
      return hash(
          id,
          generation,
          due,
          started,
          run,
          revision,
          receipt,
          root,
          admission,
          child,
          response,
          digest);
    }
  }

  private List<Firing> history(String id) {
    return c.db
        .sql("SELECT * FROM agent_schedule_firings WHERE id=? ORDER BY generation LIMIT 101")
        .param(id)
        .query(ScheduleDelegations::read)
        .list();
  }

  private static Firing read(java.sql.ResultSet r, int row) throws java.sql.SQLException {
    return new Firing(
        r.getString("id"),
        r.getInt("generation"),
        r.getLong("due"),
        r.getLong("started"),
        r.getString("run"),
        r.getString("revision"),
        r.getString("receipt"),
        r.getString("state"),
        r.getString("root"),
        r.getString("admission"),
        r.getString("child"),
        r.getString("response"),
        r.getString("digest"));
  }

  private Firing firing(String id, String run) {
    return c.db
        .sql("SELECT * FROM agent_schedule_firings WHERE id=? AND run=?")
        .params(id, run)
        .query(ScheduleDelegations::read)
        .single();
  }

  private boolean started(Firing f) {
    return c.db
            .sql(
                """
                SELECT count(*) FROM agent_schedule_history WHERE id=? AND status='RUNNING' AND detail=? AND timestamp=?
                """)
            .params(f.id(), f.run(), f.started())
            .query(Integer.class)
            .single()
        == 1;
  }

  private String integrity(Entry entry, Firing f) {
    if (!started(f)) return "INCONSISTENT";
    if ("REJECTED".equals(f.state())
        && f.root() == null
        && f.admission() == null
        && "FAILED".equals(entry.status())
        && f.run().equals(entry.runId())
        && c.db
                .sql(
                    "SELECT count(*) FROM agent_schedule_history WHERE id=? AND status='REJECTED' AND detail=?")
                .params(f.id(), f.receipt())
                .query(Integer.class)
                .single()
            == 1) return "NOT_ISSUED";
    if (f.admission() == null) return "UNVERIFIED";
    var completed =
        c.db
            .sql(
                """
                SELECT count(*) FROM agent_schedule_history WHERE id=? AND status='COMPLETED' AND detail=?
                """)
            .params(f.id(), f.receipt())
            .query(Integer.class)
            .single();
    if (!List.of("RESULT", "ACK", "COMPLETED").contains(f.state())
        || completed != (f.state().equals("COMPLETED") ? 1 : 0)) return "INCONSISTENT";
    if (!f.receipt().equals(f.root())
        || !f.id().equals(entry.task().id())
        || !f.revision().equals(c.binding(f.id()).revision())) return "INCONSISTENT";
    return reader.inspectFiring(
        entry.projectId(), entry.task().conversationId(), f.root(), f.proof());
  }

  private boolean consistent(Entry entry, Definition def, List<Firing> firings, int count) {
    String id = entry.task().id();
    var rule = c.rule(id);
    int previous = def.generation() - 1;
    if (firings.size() != count
        || previous < 0
        || previous >= def.total()
        || def.total() > 100
        || !rule.zone().equals(def.zone())
        || entry.task().executeAt().toEpochMilli() != def.due()
        || rule.remaining() != def.total() - previous - ("COMPLETED".equals(entry.status()) ? 1 : 0)
        || !cancellationMatches(id, entry.runId())) return false;
    if (!def.previous().equals(previous == 0 ? "" : firings.get(previous - 1).receipt()))
      return false;
    for (int i = 0; i < count; i++) {
      var row = firings.get(i);
      if (row.generation() != i + 1
          || !row.revision().equals(def.revision())
          || !row.receipt().equals(hash("firing/v1", id, def.revision(), i + 1, row.due()))
          || (i < previous && (!"COMPLETED".equals(row.state()) || row.due() >= def.due()))
          || (i == previous && (row.due() != def.due() || !row.run().equals(entry.runId()))))
        return false;
    }
    return true;
  }

  public Map<String, Object> show(String id) {
    var entry = owned(id);
    var def = c.binding(id);
    var rows = new java.util.ArrayList<Map<String, Object>>();
    var firings = history(id);
    for (var f : firings) {
      var item = new java.util.LinkedHashMap<String, Object>();
      item.put("generation", f.generation());
      item.put("due", f.due());
      item.put("started", f.started());
      item.put("run", f.run());
      item.put("receipt", f.receipt());
      item.put("status", f.state());
      item.put("integrity", integrity(entry, f));
      item.put("admission", f.admission());
      item.put("digest", f.digest());
      if (f.root() != null) {
        try {
          item.put(
              "parent",
              reader.inspectGoal(entry.projectId(), entry.task().conversationId(), f.root()));
        } catch (RuntimeException unavailable) {
          item.put("parent", "UNVERIFIED");
        }
      }
      rows.add(item);
    }
    int count =
        def.generation()
            - (List.of("PENDING", "ARMED", "CANCELLED").contains(entry.status()) ? 1 : 0);
    boolean consistent = consistent(entry, def, firings, count);
    boolean held =
        !consistent
            || rows.stream()
                .anyMatch(row ->
                    !"NOT_ISSUED".equals(row.get("integrity"))
                        && (!"MATCHED".equals(row.get("integrity"))
                            || !"COMPLETED".equals(row.get("status"))));
    var report =
        new java.util.LinkedHashMap<String, Object>(
            Map.of(
                "held",
                held,
                "timer",
                id,
                "status",
                entry.status(),
                "due",
                def.due(),
                "zone",
                def.zone(),
                "service",
                def.service(),
                "delegator",
                def.delegator(),
                "revision",
                def.revision(),
                "firings",
                rows,
                "recovery",
                "RECONCILE_ONLY"));
    report.put("futureCancelled", "CANCELLED".equals(entry.status()) || c.cancelled(id));
    report.put("remaining", c.rule(id).remaining());
    var permit = permits.get(id);
    report.put(
        "selected",
        List.of("PENDING", "ARMED", "RUNNING").contains(entry.status())
            && consistent
            && permit != null
            && c.clock.millis() < def.expires()
            && permit.installation() == reader
            && reader.installed()
            && def.equals(permit.expected()));
    return report;
  }

  /**
   * Only copy an already sealed result. No lease, parent, callback, budget or grant is acquired.
   */
  public Map<String, Object> reconcile(String id, String run) {
    var entry = owned(id);
    var f = firing(id, run);
    if (List.of("RESULT", "ACK").contains(f.state()) && "MATCHED".equals(integrity(entry, f)))
      finish(entry, f);
    if ("COMPLETED".equals(f.state()) && f.receipt().equals(c.binding(id).previous())) publish(id);
    return show(id);
  }

  /** Owner acknowledgement ends a held timer without releasing any S reservation or exposure. */
  void acknowledge(String id, String run) {
    var entry = owned(id);
    var f = firing(id, run);
    require(
        "RUNNING".equals(entry.status()) && run.equals(entry.runId()) && !active.containsKey(run));
    if ("UNKNOWN".equals(f.state())) {
      require(f.receipt().equals(f.root()));
      var prior = reader.inspectGoal(entry.projectId(), entry.task().conversationId(), f.root());
      require(
          "COMMITTED".equals(prior.get("stopFence")) && f.root().equals(prior.get("activation")));
    } else {
      require("STOPPED".equals(f.state()) && f.root() == null);
      reader.rejectUnopenedFiring(
          f.receipt(),
          run,
          () -> {
            require(started(f));
            closeHeld(id, run, f);
          });
      return;
    }
    closeHeld(id, run, f);
  }

  private void closeHeld(String id, String run, Firing f) {
    c.tx.executeWithoutResult(status -> {
      require(
          c.db
                  .sql(
                      "UPDATE agent_schedules SET status='FAILED',outcome='uncertain_run_reconciled' WHERE id=? AND run=? AND status='RUNNING'")
                  .params(id, run)
                  .update()
              == 1);
      require(f.equals(firing(id, run)));
      recordHistory.append(id, "FAILED", "uncertain_run_reconciled");
    });
    proposed.remove(id);
    permits.remove(id);
  }

  private void finish(Entry entry, Firing f) {
    require(f.run().equals(entry.runId()) && "MATCHED".equals(integrity(entry, f)));
    var original = c.binding(f.id());
    var selected = permits.get(f.id());
    var next =
        c.tx.execute(status -> {
          require(status.isNewTransaction());
          require(
              c.db
                      .sql(
                          "UPDATE agent_schedule_firings SET state='COMPLETED' WHERE run=? AND state IN ('RESULT','ACK')")
                      .param(f.run())
                      .update()
                  == 1);
          require(original.equals(c.binding(f.id())));
          c.check(entry, original);
          require(firing(f.id(), f.run()).proof().equals(f.proof()));
          require(cancellationMatches(f.id(), f.run()));
          ScopedValue.where(c.internal, true).run(() -> completed.accept(entry, f.receipt()));
          var candidate = c.binding(f.id());
          if (selected != null
              && selected.expected().equals(original)
              && selected.installation() == reader
              && candidate.generation() == original.generation() + 1) {
            proposed.put(f.id(), new Handoff(selected, firing(f.id(), f.run()), candidate));
          }
          return candidate;
        });
    if (next.equals(original)) {
      if (selected != null) permits.remove(f.id(), selected);
      cancelledRuns.remove(f.id(), f.run());
    } else publish(f.id());
  }

  // The finishing worker, reconcile and a racing next delivery use the same comparison.
  // Never inspect a candidate through the transaction that wrote it.
  private void publish(String id) {
    var pending = proposed.get(id);
    if (pending == null) return;
    var old = pending.from();
    if (old != permits.get(id) || old.installation() != reader || !reader.installed()) return;
    require(
        !org.springframework.transaction.support.TransactionSynchronizationManager
            .isActualTransactionActive());
    var def = c.binding(id);
    if (!pending.next().equals(def)) return;
    var prior = pending.completed();
    var entry = c.entry(old.owner().projectId(), id);
    if (!List.of("ARMED", "RUNNING").contains(entry.status())) return;
    c.check(entry, def);
    require(permitsCurrentRun(id, entry.runId()));
    require(
        "COMPLETED".equals(prior.state())
            && prior.equals(firing(id, prior.run()))
            && prior.receipt().equals(def.previous())
            && prior.generation() + 1 == def.generation()
            && "MATCHED".equals(integrity(entry, prior)));
    var next = new Permit(old.owner(), old.installation(), old.review(), id, def);
    try {
      authorized(next, def);
    } catch (RuntimeException denied) {
      permits.remove(id, old);
      proposed.remove(id, pending);
      return;
    }
    if (permits.replace(id, old, next)) proposed.remove(id, pending);
  }

  void dispatch(Entry entry, Runnable released) {
    if (!available()) {
      released.run();
      return;
    }
    var d = new Delivery(entry);
    if (active.putIfAbsent(entry.runId(), d) != null) {
      released.run();
      return;
    }
    try {
      executor.execute(() -> {
        try {
          d.run();
        } catch (RuntimeException uncertain) {
          org.slf4j.LoggerFactory.getLogger(getClass())
              .warn("Managed timer held: {}", uncertain.getClass().getSimpleName());
        } finally {
          active.remove(entry.runId(), d);
          released.run();
        }
      });
    } catch (RuntimeException failure) {
      active.remove(entry.runId(), d);
      throw new IllegalStateException("Schedule delivery unavailable", failure);
    }
  }

  public void stop(String id, String run) {
    var entry = owned(id);
    require(run.equals(entry.runId()) && entry.status().equals("RUNNING"));
    var d = active.get(run);
    // Before delivery, close the claim itself. An already dispatched worker owns its R56 stop.
    int changed =
        c.db
            .sql(
                "UPDATE agent_schedule_firings SET state='STOPPED' WHERE id=? AND run=? AND state='CLAIMED'")
            .params(id, run)
            .update();
    if (d == null) d = active.get(run);
    if (d != null) d.stop();
    require(changed == 1 || d != null);
  }

  private final class Delivery {
    private final Entry entry;
    private final String id;
    private volatile Permit permit;
    private final Definition def;
    private volatile boolean closing;
    private volatile ParentCommands.Batch parent;
    private Firing expected;

    Delivery(Entry entry) {
      this.entry = entry;
      id = entry.task().id();
      def = c.binding(id);
      expected = firing(id, entry.runId());
    }

    private void current() {
      require(!closing && permit != null && permit == permits.get(id));
      verifyHistory();
      require(
          def.equals(c.binding(id))
              && expected.equals(firing(id, entry.runId()))
              && expected.receipt().equals(expected.root())
              && started(expected));
      c.check(entry, def);
      require(permitsCurrentRun(id, entry.runId()));
      authorized(permit, def);
      require(!closing && permit == permits.get(id));
    }

    void stop() {
      ParentCommands.Batch target;
      synchronized (this) {
        closing = true;
        target = parent;
      }
      if (target != null) target.stop();
    }

    private void verifyHistory() {
      require(
          expected.generation() == def.generation()
              && expected.due() == def.due()
              && expected.revision().equals(def.revision())
              && expected
                  .receipt()
                  .equals(hash("firing/v1", id, def.revision(), def.generation(), def.due())));
      var rows = history(id);
      require(rows.size() == def.generation() && rows.getLast().equals(expected));
      if (rows.size() == 1) require(def.previous().isEmpty());
      else {
        require(rows.get(rows.size() - 2).receipt().equals(def.previous()));
        int generation = 1;
        for (var prior : rows.subList(0, rows.size() - 1)) {
          require(
              prior.generation() == generation++
                  && prior
                      .receipt()
                      .equals(
                          hash("firing/v1", id, def.revision(), prior.generation(), prior.due()))
                  && "COMPLETED".equals(prior.state())
                  && "MATCHED".equals(integrity(entry, prior)));
        }
      }
    }

    // Only this live delivery can prove that it never obtained a parent. A replay of
    // DISPATCHING or UNKNOWN cannot reach this path, even when a store has been restored.
    private boolean rejectedBeforeOpen(Firing result) {
      if (parent != null || !result.equals(expected)) return false;
      try {
        reader.rejectUnopenedFiring(
            result.receipt(),
            result.run(),
            () -> {
              verifyHistory();
              c.tx.executeWithoutResult(status -> {
                require(
                    result.equals(firing(id, result.run()))
                        && started(result)
                        && result.receipt().equals(result.root())
                        && result.admission() == null
                        && result.child() == null
                        && result.response() == null
                        && result.digest() == null
                        && def.equals(c.binding(id)));
                c.check(entry, def);
                require(
                    c.db
                            .sql(
                                "UPDATE agent_schedule_firings SET state='REJECTED',root=NULL WHERE run=? AND state='DISPATCHING'")
                            .param(result.run())
                            .update()
                        == 1);
                require(
                    c.db
                            .sql(
                                "UPDATE agent_schedules SET status='FAILED',outcome='rejected_before_open' WHERE id=? AND run=? AND status='RUNNING'")
                            .params(id, result.run())
                            .update()
                        == 1);
                recordHistory.append(id, "REJECTED", result.receipt());
              });
            });
        proposed.remove(id);
        permits.remove(id);
        return true;
      } catch (RuntimeException unverified) {
        return false;
      }
    }

    void run() {
      if (!available()) return;
      if (c.db
              .sql(
                  """
                  UPDATE agent_schedule_firings SET state='DISPATCHING',root=receipt
                  WHERE id=? AND run=? AND state='CLAIMED' AND root IS NULL
                  """)
              .params(id, entry.runId())
              .update()
          != 1) return;
      try {
        expected = firing(id, entry.runId());
        publish(id);
        permit = permits.get(id);
        current();
        var review = permit.review();
        var run = AgentScheduleDispatcher.managedRun(entry, permit.owner().projectRoot());
        ParentCommands.Batch root;
        synchronized (this) {
          current();
          root =
              permit
                  .installation()
                  .openFiring(
                      entry.projectId(),
                      run.conversationId(),
                      entry.runId(),
                      expected.receipt(),
                      "scheduler/v1/"
                          + hash(
                              expected.receipt(),
                              def.service(),
                              def.revision(),
                              expected.run(),
                              expected.started()),
                      this::current);
          parent = root;
        }
        PersistentAgentScheduler.inRun(
            run,
            () -> {
              root.registerNodes(List.of(review.input()));
              root.invoke(0, () -> review.execute().run(run, root.childCommand(), this::current));
              root.project(0, output -> receive(root, output));
              return null;
            });
      } finally {
        stop();
        var result = firing(id, entry.runId());
        if (result.state().equals("ACK")) finish(entry, result);
        else if (result.state().equals("DISPATCHING") && !rejectedBeforeOpen(result))
          c.tx.executeWithoutResult(status -> {
            require(
                c.db
                        .sql(
                            "UPDATE agent_schedule_firings SET state='UNKNOWN' WHERE run=? AND state='DISPATCHING'")
                        .param(entry.runId())
                        .update()
                    == 1);
            recordHistory.append(id, "UNKNOWN", result.receipt());
          });
      }
    }

    private void receive(ParentCommands.Batch root, ParentCommands.Projection output) {
      current();
      require(root.receipt(0).equals(output.receipt()));
      var staged =
          new Firing(
              id,
              expected.generation(),
              expected.due(),
              expected.started(),
              expected.run(),
              expected.revision(),
              expected.receipt(),
              "RESULT",
              root.root(),
              output.receipt(),
              output.child(),
              output.reference(),
              output.digest());
      // Persist only the original projection. This row alone never authorizes finish.
      c.tx.executeWithoutResult(status -> {
        require(
            c.db
                    .sql(
                        """
                        UPDATE agent_schedule_firings SET state='RESULT',admission=?,child=?,response=?,digest=?
                        WHERE run=? AND receipt=? AND state='DISPATCHING' AND admission IS NULL
                        """)
                    .params(
                        output.receipt(),
                        output.child(),
                        output.reference(),
                        output.digest(),
                        entry.runId(),
                        root.root())
                    .update()
                == 1);
        require(staged.equals(firing(id, entry.runId())));
      });
      expected = staged;
      current();
      root.seal(staged.proof());
      require(
          c.db
                  .sql(
                      "UPDATE agent_schedule_firings SET state='ACK' WHERE run=? AND state='RESULT'")
                  .param(entry.runId())
                  .update()
              == 1);
    }
  }
}
