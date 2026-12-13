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

  GoalDelegations(GoalRepository goals, Clock clock) {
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
    current.run();
    new GoalDelegationReservations(goals);
    var expected = List.copyOf(inputs);
    var fingerprint = definition(goal);
    String generation = java.util.UUID.randomUUID().toString();
    String revision =
        digest(
            List.of(
                fingerprint, principal, policy, deadline.toString(), generation, digest(expected)));
    var permit = new Permit(goal, installation, current, deadline, expected, fingerprint, revision);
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
      require(
          goals.get(goal.projectId(), goal.id()).equals(goal)
              && definition(goal).equals(fingerprint));
      return null;
    });
    require(selections.putIfAbsent(goal.id(), permit) == null);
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
    ParentCommands commands;
    boolean closing;

    Permit(
        GoalRepository.Goal goal,
        ParentCommands.Installation installation,
        Runnable current,
        Instant deadline,
        List<String> inputs,
        String fingerprint,
        String revision) {
      this.goal = goal;
      this.installation = installation;
      this.current = current;
      this.deadline = deadline;
      this.inputs = inputs;
      this.fingerprint = fingerprint;
      this.revision = revision;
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
    public String revision() {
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
        require(!permit.closing && permit.commands == null);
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

    @Override
    public void run() {
      permit.current.run();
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
                            AND coalesce(root,'')=? AND (root IS NULL OR (task=? AND stage=?))
                          """)
                      .params(goalId(), revision(), run, root == null ? "" : root, task, stage)
                      .query(Integer.class)
                      .single()
                  == 1);
    }
  }
}
