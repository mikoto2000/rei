package dev.mikoto2000.rei.goal;

import dev.mikoto2000.rei.toolcontract.ParentCommands;
import dev.mikoto2000.rei.tooldelivery.ReadingRun;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Opt-in, single-start human Goal. Only the trusted application can supply a current permit. */
public final class GoalDelegations {
  private final GoalRepository goals;
  private final Clock clock;
  private final Map<String, Permit> selections = new ConcurrentHashMap<>();

  private final javax.sql.DataSource data;
  private volatile ParentCommands.Installation reader;

  /** Reattach the original evidence reader after boot without granting execution. */
  public synchronized void attach(ParentCommands.Installation installation) {
    require(
        installation.installed()
            && installation.uses(data)
            && (reader == null || reader == installation || !reader.installed()));
    reader = installation;
  }

  GoalDelegations(GoalRepository goals, Clock clock, javax.sql.DataSource data) {
    this.data = data;
    this.goals = goals;
    this.clock = clock;
    goals
        .jdbc()
        .sql(
            """
            CREATE TABLE IF NOT EXISTS goal_delegation_origins(
              goal TEXT PRIMARY KEY REFERENCES agent_goals(id), definition TEXT NOT NULL, revision TEXT NOT NULL,
              principal TEXT NOT NULL, deadline TEXT NOT NULL, required INTEGER NOT NULL,
              generation TEXT NOT NULL UNIQUE, attempt INTEGER, run TEXT UNIQUE, stage TEXT,
              root TEXT UNIQUE, task TEXT, frozen INTEGER NOT NULL DEFAULT 0
            ) STRICT
            """)
        .update();
    goals
        .jdbc()
        .sql(
            """
            CREATE TABLE IF NOT EXISTS goal_delegation_receipts(
              root TEXT NOT NULL,step INTEGER NOT NULL,receipt TEXT NOT NULL UNIQUE,
              version INTEGER NOT NULL CHECK(version=1),response TEXT NOT NULL,digest TEXT NOT NULL,
              revision INTEGER NOT NULL, PRIMARY KEY(root,step),
              FOREIGN KEY(root) REFERENCES goal_delegation_origins(root)
            ) STRICT
            """)
        .update();
  }

  /**
   * Only the physical Goal counter is replaced. The enclosing Run and repair limits still apply.
   */
  private final ScopedValue<Charge> charging = ScopedValue.newInstance();

  private final class Charge {
    private final GoalRepository.Claim owner;
    private final String run;
    private final GoalDelegationReservations reservations;
    private final GoalDelegationReservations.Binding binding;
    private final Thread worker = Thread.currentThread();
    private GoalDelegationReservations.Receipt receipt;
    private boolean attempted;

    Charge(
        GoalRepository.Claim owner,
        String run,
        GoalDelegationReservations reservations,
        GoalDelegationReservations.Binding binding) {
      this.owner = owner;
      this.run = run;
      this.reservations = reservations;
      this.binding = binding;
    }

    void transfer(GoalRepository.Claim claim, String parent) {
      require(
          Thread.currentThread() == worker && owner == claim && run.equals(parent) && !attempted);
      attempted = true;
      var prepared = reservations.prepare(claim, parent, binding);
      reservations.commit(claim, parent, prepared);
      receipt = prepared;
    }
  }

  boolean reserve(GoalRepository.Claim claim, String parent) {
    if (!charging.isBound()) return goals.reserveLlm(claim, parent);
    charging.get().transfer(claim, parent);
    return true;
  }

  private static void require(boolean ok) {
    if (!ok)
      throw new IllegalStateException("Goal delegation unavailable or requires reconciliation");
  }

  private static String digest(List<String> fields) {
    try {
      var hash = MessageDigest.getInstance("SHA-256");
      for (String field : fields) {
        byte[] bytes = field.getBytes(StandardCharsets.UTF_8);
        hash.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.length).array());
        hash.update(bytes);
      }
      return HexFormat.of().formatHex(hash.digest());
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private long planVersion(String id) {
    return goals
        .jdbc()
        .sql("SELECT coalesce(max(version),0) FROM agent_goal_stage_plans WHERE goal=?")
        .param(id)
        .query(Long.class)
        .single();
  }

  private String definition(GoalRepository.Goal goal) {
    return goals.secretaryDefinitionFingerprint(goal, planVersion(goal.id()));
  }

  private String stage(String id, String run) {
    if (planVersion(id) == 0) return "none";
    return goals
        .jdbc()
        .sql(
            """
            SELECT a.id||':'||s.id||':'||s.version FROM agent_goal_stage_attempts a
            JOIN agent_goal_stages s ON s.goal=a.goal AND s.id=a.stage AND s.plan_version=a.plan_version
            WHERE a.goal=? AND a.run=? AND a.status='RUNNING' AND s.state='RUNNING'
            """)
        .params(id, run)
        .query(String.class)
        .single();
  }

  /** Each fixed delegateTask input authorizes one distinct, ordered purpose slot. */
  public void select(
      GoalRepository.Goal goal,
      String principal,
      String policy,
      Instant deadline,
      List<String> inputs,
      ParentCommands.Installation installation,
      Runnable current) {
    select(goal, principal, policy, deadline, inputs, installation, current, ignored -> {});
  }

  void select(
      GoalRepository.Goal goal,
      String principal,
      String policy,
      Instant deadline,
      List<String> inputs,
      ParentCommands.Installation installation,
      Runnable current,
      java.util.function.Consumer<String> probe) {
    require(
        "local-shell".equals(principal)
            && !policy.isBlank()
            && deadline.isAfter(clock.instant())
            && goal.status().equals("READY")
            && goal.attempts() == 0
            && goal.maxTotalTokens() == 0
            && !inputs.isEmpty()
            && inputs.size() <= 16
            && installation.installed());
    attach(installation);
    current.run();
    var reservations = new GoalDelegationReservations(goals);
    var expected = List.copyOf(inputs);
    var fingerprint = definition(goal);
    String generation = java.util.UUID.randomUUID().toString();
    String revision =
        digest(
            List.of(
                fingerprint, principal, policy, deadline.toString(), generation, digest(expected)));
    var permit =
        new Permit(
            goal,
            installation,
            current,
            deadline,
            expected,
            fingerprint,
            revision,
            generation,
            reservations);
    goals.atomic(() -> {
      goals
          .jdbc()
          .sql(
              """
              INSERT INTO goal_delegation_origins(goal,definition,revision,principal,deadline,required,generation)
              VALUES(?,?,?,?,?,?,?)
              """)
          .params(
              goal.id(),
              fingerprint,
              revision,
              principal,
              deadline.toString(),
              expected.size(),
              generation)
          .update();
      probe.accept("in-transaction");
      require(
          goals.get(goal.projectId(), goal.id()).equals(goal)
              && definition(goal).equals(fingerprint));
      return null;
    });
    probe.accept("committed");
    require(selections.putIfAbsent(goal.id(), permit) == null);
    try {
      probe.accept("published");
      current.run();
      require(installation.installed());
      synchronized (permit) {
        require(!permit.closing);
        // The INSERT alone does not grant a start. Serialize publication with other C writers.
        goals.atomic(() -> {
          require(
              goals
                      .jdbc()
                      .sql(
                          """
                          UPDATE goal_delegation_origins SET frozen=frozen
                          WHERE goal=? AND generation=? AND revision=? AND frozen=0 AND run IS NULL
                          """)
                      .params(goal.id(), generation, revision)
                      .update()
                  == 1);
          require(
              deadline.isAfter(clock.instant())
                  && goals.get(goal.projectId(), goal.id()).equals(goal)
                  && definition(goal).equals(fingerprint));
          return null;
        });
        permit.ready = true;
      }
    } finally {
      if (!permit.ready) selections.remove(goal.id(), permit);
    }
  }

  boolean hasPermit(String id) {
    return selections.containsKey(id);
  }

  boolean selected(String id) {
    return goals
            .jdbc()
            .sql("SELECT count(*) FROM goal_delegation_origins WHERE goal=?")
            .param(id)
            .query(Integer.class)
            .single()
        == 1;
  }

  // C remains readable after a restart. S and its witnesses are queried separately by activation
  // show.
  Map<String, Object> progress(String id) {
    var goal =
        goals
            .jdbc()
            .sql(
                """
                SELECT o.generation,o.revision,o.definition,o.attempt,o.run,o.root,o.stage,o.required,o.frozen,o.deadline,
                  a.project,a.session,a.max_calls-a.used AS remainingCalls,
                  (SELECT count(*) FROM goal_delegation_receipts r WHERE r.root=o.root) AS received
                FROM goal_delegation_origins o JOIN agent_goals a ON a.id=o.goal WHERE o.goal=?
                """)
            .param(id)
            .query()
            .singleRow();
    var result = new java.util.LinkedHashMap<>(goal);
    result.put(
        "transfers",
        goals
            .jdbc()
            .sql(
                """
                SELECT b.id AS receipt,b.ordinal,b.attempt AS childOrAttempt,b.state,
                    CASE WHEN b.reported=0 THEN 'UNREPORTED' WHEN b.observed_tokens IS NULL THEN 'UNKNOWN'
                      ELSE 'OBSERVED' END AS usage,b.observed_tokens AS tokens
                FROM goal_delegation_reservations b JOIN goal_delegation_origins g USING(goal,run)
                WHERE g.goal=? ORDER BY b.attempt,b.ordinal LIMIT 256
                """)
            .param(id)
            .query()
            .listOfRows());
    result.remove("definition");
    var integrity = integrity(id, goal);
    result.put("integrity", integrity);
    String recovery = "RECEIVED";
    if (!integrity.equals("MATCHED")) {
      if (goal.get("run") == null && Integer.valueOf(0).equals(goal.get("frozen")))
        recovery = "NOT_STARTED";
      else recovery = "RECONCILE_ONLY";
    }
    result.put("recovery", recovery);
    return result;
  }

  private String integrity(String id, Map<String, Object> entry) {
    int received = ((Number) entry.get("received")).intValue();
    if (entry.get("root") == null) return received == 0 ? "NONE" : "INCONSISTENT";
    var proof = reader;
    if (proof == null || !proof.installed()) return "UNVERIFIED";
    try {
      require(
          entry.get("definition").equals(definition(goals.get((String) entry.get("project"), id))));
      proof
          .goalReceipts(
              (String) entry.get("project"),
              (String) entry.get("session"),
              id,
              (String) entry.get("root"),
              received,
              false)
          .run();
      if (received == 0) return "NONE";
      return received == ((Number) entry.get("required")).intValue() ? "MATCHED" : "PARTIAL";
    } catch (RuntimeException inconsistent) {
      return "INCONSISTENT";
    }
  }

  // Read immutable S evidence before taking the C writer. Run the final C comparison inside it.
  Runnable completion(String id) {
    var entry =
        goals
            .jdbc()
            .sql(
                """
                SELECT a.project,a.session,g.root,g.required,g.definition FROM goal_delegation_origins g
                JOIN agent_goals a ON a.id=g.goal WHERE g.goal=?
                """)
            .param(id)
            .query()
            .listOfRows();
    if (entry.isEmpty()) return () -> require(!selected(id));
    var row = entry.getFirst();
    var proof = reader;
    if (proof == null || row.get("root") == null)
      throw new IllegalStateException("Goal receipt proof unavailable");
    String project = (String) row.get("project");
    var verify =
        proof.goalReceipts(
            project,
            (String) row.get("session"),
            id,
            (String) row.get("root"),
            ((Number) row.get("required")).intValue(),
            true);
    return () -> {
      require(row.get("definition").equals(definition(goals.get(project, id))));
      verify.run();
    };
  }

  boolean pending(String id) {
    try {
      completion(id).run();
      return false;
    } catch (RuntimeException unavailable) {
      return true;
    }
  }

  void close(GoalRepository.Goal goal) {
    requestClosure(goal);
    if (selected(goal.id())) {
      goals.stopWrite(() -> {
        recordClosure(goal.id());
        return null;
      });
      releaseClosure(goal.id());
    }
  }

  // The accepted request may fence this permit and notify its parent once. Database retries
  // use recordClosure alone, including when the parent already persisted its stop proof.
  void requestClosure(GoalRepository.Goal goal) {
    var permit = selections.get(goal.id());
    if (permit != null) {
      ParentCommands commands;
      synchronized (permit) {
        commands = permit.stopDispatched ? null : permit.commands;
        permit.stopDispatched = true;
        permit.closing = true;
      }
      if (commands != null) commands.stop();
    }
  }

  void releaseClosure(String id) {
    var permit = selections.get(id);
    if (permit != null && permit.closing) selections.remove(id, permit);
  }

  // Called only by the SQLite writer. An unbound origin has no Parent Root to confirm.
  void recordClosure(String id) {
    if (goals
            .jdbc()
            .sql("UPDATE goal_delegation_origins SET frozen=frozen WHERE goal=?")
            .param(id)
            .update()
        == 0) return;
    var bound =
        goals
            .jdbc()
            .sql("SELECT coalesce(root,'') FROM goal_delegation_origins WHERE goal=?")
            .param(id)
            .query(String.class)
            .single();
    if (!bound.isEmpty()) {
      require(
          goals
                  .jdbc()
                  .sql(
                      """
                      SELECT count(*) FROM checkpoint_parent_origins p JOIN goal_delegation_origins g USING(root)
                      WHERE g.goal=? AND p.root=? AND p.parent=g.run
                      AND (p.authority='goal/v1/'||g.revision OR p.authority='goal/v2/'||g.revision||'/'||g.generation||'/'||g.required||'/'||g.goal||'/'||g.definition)
                      AND p.intent IS NOT NULL AND p.confirmed=p.intent
                      """)
                  .params(id, bound)
                  .query(Integer.class)
                  .single()
              == 1);
    }
    require(
        goals
                .jdbc()
                .sql(
                    "UPDATE goal_delegation_origins SET frozen=1 WHERE goal=? AND coalesce(root,'')=?")
                .params(id, bound)
                .update()
            == 1);
  }

  // A business writer cannot close a managed Goal ahead of its root stop receipt.
  void requireClosed(String id) {
    require(
        goals
                .jdbc()
                .sql("SELECT count(*) FROM goal_delegation_origins WHERE goal=? AND frozen=0")
                .param(id)
                .query(Integer.class)
                .single()
            == 0);
  }

  // Called by the Goal writer. No monitor or parent lock may be acquired here.
  void requireStartable(GoalRepository.Goal goal) {
    var permit = selections.get(goal.id());
    require(
        permit != null
            && permit.ready
            && !permit.closing
            && goal.attempts() == 0
            && permit.goal.equals(goal)
            && permit.deadline.isAfter(clock.instant())
            && goals
                    .jdbc()
                    .sql(
                        "SELECT count(*) FROM goal_delegation_origins WHERE goal=? AND revision=? AND run IS NULL AND frozen=0")
                    .params(goal.id(), permit.revision)
                    .query(Integer.class)
                    .single()
                == 1);
  }

  void begin(GoalRepository.Goal goal, String run) {
    if (!selected(goal.id())) return;
    require(
        goal.attempts() == 1
            && goals
                    .jdbc()
                    .sql(
                        """
                        UPDATE goal_delegation_origins SET run=?,attempt=? WHERE goal=? AND run IS NULL AND frozen=0
                        """)
                    .params(run, goal.attempts(), goal.id())
                    .update()
                == 1);
  }

  ParentCommands.Host host(GoalRepository.Claim claim, String run) {
    var permit = selections.get(claim.goal().id());
    if (permit == null) {
      require(!selected(claim.goal().id()));
      return null;
    }
    require(
        permit.ready
            && !permit.closing
            && permit.installation.installed()
            && goals.active(claim, run));
    return new Dispatch(permit, claim, run);
  }

  private static final class Permit {
    final GoalRepository.Goal goal;
    final ParentCommands.Installation installation;
    final Runnable current;
    final Instant deadline;
    final List<String> inputs;
    final String fingerprint;
    final String revision;
    final String generation;
    final GoalDelegationReservations reservations;
    ParentCommands commands;
    volatile boolean closing;
    boolean stopDispatched;
    volatile boolean ready;

    Permit(
        GoalRepository.Goal goal,
        ParentCommands.Installation installation,
        Runnable current,
        Instant deadline,
        List<String> inputs,
        String fingerprint,
        String revision,
        String generation,
        GoalDelegationReservations reservations) {
      this.reservations = reservations;
      this.goal = goal;
      this.installation = installation;
      this.current = current;
      this.deadline = deadline;
      this.inputs = inputs;
      this.fingerprint = fingerprint;
      this.revision = revision;
      this.generation = generation;
    }
  }

  private final class Dispatch implements ParentCommands.Host, ParentCommands.Origin {
    private final Permit permit;
    private final GoalRepository.Claim claim;
    private final String run;
    private final String stage;
    private String task;
    private String root;

    Dispatch(Permit permit, GoalRepository.Claim claim, String run) {
      this.permit = permit;
      this.claim = claim;
      this.run = run;
      this.stage = stage(goalId(), run);
    }

    @Override
    public String goalId() {
      return permit.goal.id();
    }

    @Override
    public String authority() {
      return String.join(
          "/",
          "goal/v2",
          revision(),
          permit.generation,
          Integer.toString(permit.inputs.size()),
          goalId(),
          permit.fingerprint);
    }

    private String revision() {
      return permit.revision;
    }

    @Override
    public String expected(long step) {
      require(step > 0 && step <= permit.inputs.size());
      return permit.inputs.get((int) step - 1);
    }

    @Override
    public ParentCommands open(ReadingRun owner, String checkpoint, Runnable active) {
      require(
          run.equals(owner.runId())
              && owner.projectId().equals(permit.goal.projectId())
              && owner.conversationId().equals(permit.goal.sessionId())
              && owner.projectRoot().toString().equals(permit.goal.projectRoot())
              && "WEB".equals(owner.sourceName())
              && "EXCLUSIVE".equals(owner.modeName())
              && checkpoint != null
              && !checkpoint.isBlank());
      synchronized (permit) {
        require(permit.ready && !permit.closing && permit.commands == null);
        task = checkpoint;
        permit.commands =
            permit.installation.openGoal(
                owner.projectId(), owner.conversationId(), run, checkpoint, this, active);
        return permit.commands;
      }
    }

    @Override
    public void registered(String activation) {
      require(
          goals
                  .jdbc()
                  .sql(
                      """
                      UPDATE goal_delegation_origins SET root=?,task=?,stage=? WHERE goal=? AND run=? AND revision=? AND root IS NULL AND frozen=0
                      """)
                  .params(activation, task, stage, goalId(), run, revision())
                  .update()
              == 1);
      root = activation;
    }

    private final Map<String, GoalDelegationReservations.Receipt> charges =
        new ConcurrentHashMap<>();

    @Override
    public boolean reserve(
        String receipt,
        String attempt,
        int ordinal,
        String plan,
        java.util.function.BooleanSupplier parent) {
      String key = receipt + "." + ordinal;
      var binding = new GoalDelegationReservations.Binding(key, attempt, ordinal, plan);
      var charge = new Charge(claim, run, permit.reservations, binding);
      require(!charging.isBound() && !charges.containsKey(key));
      if (!ScopedValue.where(charging, charge).call(parent::getAsBoolean)) return false;
      require(charge.receipt != null && charges.putIfAbsent(key, charge.receipt) == null);
      return true;
    }

    @Override
    public void observe(String receipt, int ordinal, Long total) {
      var original = charges.get(receipt + "." + ordinal);
      require(original != null);
      permit.reservations.observe(original, total);
    }

    /** Called inside the original raw-results checkpoint transaction on C. */
    @Override
    public void receive(long step) {
      require(
          org.springframework.transaction.support.TransactionSynchronizationManager
                  .isActualTransactionActive()
              && org.springframework.transaction.support.TransactionSynchronizationManager
                  .hasResource(data));
      require(
          goals
                  .jdbc()
                  .sql(
                      """
                      INSERT INTO goal_delegation_receipts(root,step,receipt,version,response,digest,revision)
                      SELECT c.root,c.step,c.receipt,c.version,c.response,c.digest,s.ack
                      FROM checkpoint_parent_commands c JOIN checkpoint_parent_steps s USING(root,step)
                      JOIN goal_delegation_origins g USING(root) JOIN agent_goals a ON a.id=g.goal
                      WHERE g.goal=? AND g.run=? AND g.revision=? AND g.frozen=0 AND c.root=? AND c.step=?
                        AND c.ordinal=0 AND c.state='ACK' AND c.admission=c.receipt AND c.version=1
                        AND a.run=g.run AND a.status='RUNNING' AND a.token=?
                        AND NOT EXISTS(SELECT 1 FROM agent_goal_stops pending WHERE pending.goal=a.id
                          AND pending.generation=a.execution_generation AND pending.result IS NULL)
                        AND (SELECT count(*) FROM goal_delegation_receipts WHERE root=g.root)=c.step-1
                      """)
                  .params(goalId(), run, revision(), root, step, claim.token())
                  .update()
              == 1);
    }

    @Override
    public void run() {
      boolean current = false;
      try {
        checkAuthority();
        current = true;
      } finally {
        // Revocation is sticky. Retain the handle until root stop can be confirmed.
        if (!current) permit.closing = true;
      }
    }

    private void checkAuthority() {
      require(
          permit.ready
              && !permit.closing
              && selections.get(goalId()) == permit
              && permit.installation.installed());
      permit.current.run();
      goals.atomic(() -> {
        for (var receipt : charges.values()) permit.reservations.requireCommitted(receipt);
        var goal = goals.get(permit.goal.projectId(), goalId());
        require(
            permit.deadline.isAfter(clock.instant())
                && goal.attempts() == 1
                && goalId().equals(claim.goal().id())
                && permit.fingerprint.equals(definition(goal))
                && stage.equals(stage(goalId(), run))
                && goals.active(claim, run)
                && goals
                        .jdbc()
                        .sql(
                            """
                            SELECT count(*) FROM goal_delegation_origins WHERE goal=? AND revision=? AND run=? AND attempt=1 AND frozen=0
                              AND generation=? AND required=? AND definition=? AND coalesce(root,'')=? AND (root IS NULL OR (task=? AND stage=?))
                            """)
                        .params(
                            goalId(),
                            revision(),
                            run,
                            permit.generation,
                            permit.inputs.size(),
                            permit.fingerprint,
                            root == null ? "" : root,
                            task,
                            stage)
                        .query(Integer.class)
                        .single()
                    == 1);
        return null;
      });
    }
  }
}
