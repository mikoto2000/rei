package dev.mikoto2000.rei.storage;

import static dev.mikoto2000.rei.storage.GrantBook.count;
import static dev.mikoto2000.rei.storage.GrantBook.text;
import static dev.mikoto2000.rei.storage.ParentActivation.digest;
import static dev.mikoto2000.rei.storage.ParentBoot.require;
import static dev.mikoto2000.rei.storage.SqliteDelegationLedger.statement;
import static dev.mikoto2000.rei.storage.SqliteDelegationLedger.update;

import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** One dependent response on an existing, manually approved, managed Attempt. */
public final class HostDisclosure {
  private final ParentActivation root;
  private final String id;
  private final String payer;
  private final SqliteDelegationLedger.Lease lease;
  private final Clock clock;
  private final String binding;
  private final String instance;
  private final long until;
  private final long originalLease;
  private String parent;
  private String request;
  private String child;
  private String frame;
  private String decision;
  private String rpcHash;
  private Long waitUntil;
  private Integer included;
  private String stage = "RESERVED";
  private int sequence;
  private String previous = "";
  private String thread;
  private String turn;
  private String payload;

  static void configure(StorageDatabase db, String scope) {
    db.transaction(c -> {
      HostSchema.verify(c);
      require(GrantBook.limit(c, scope) == 0);
      if (count(c, "SELECT count(*) FROM delegation_host_limits WHERE scope=?", scope) == 0) {
        require(
            count(c, "SELECT count(*) FROM delegation_attempts WHERE exposure_scope=?", scope)
                == 0);
        require(
            update(c, "INSERT INTO delegation_exposure(scope,max_active) VALUES(?,2)", scope) == 1);
        require(
            update(c, "INSERT INTO delegation_host_limits(scope,ordinary) VALUES(?,1)", scope)
                == 1);
      }
      capacity(c, scope, false);
      return null;
    });
  }

  static boolean dedicated(Connection c, String scope) throws SQLException {
    if (count(c, "SELECT count(*) FROM delegation_host_limits WHERE scope=? AND ordinary=1", scope)
        == 1) return true;
    // A lost limit must never reclassify a historical source route as ordinary.
    require(
        count(
                c,
                """
                SELECT count(*) FROM delegation_attempts a WHERE a.exposure_scope=?
                  AND ((a.plan_ref LIKE 'app-v1:source:%' OR a.plan_ref LIKE 'copilot-v1:source:%')
                    OR a.id IN (SELECT attempt FROM delegation_host_calls)
                    OR a.admission IN (SELECT parent FROM delegation_parent_roots WHERE authority LIKE 'source/v1/%'))
                """,
                scope)
            == 0);
    return false;
  }

  static void capacity(Connection c, String scope, boolean started) throws SQLException {
    require(
        count(
                c,
                "SELECT count(*) FROM delegation_exposure e JOIN delegation_host_limits l USING(scope) WHERE scope=? AND denied=0 AND max_active=2 AND ordinary=1",
                scope)
            == 1);
    require(
        count(
                c,
                "SELECT count(*) FROM delegation_operations o JOIN delegation_attempts a ON o.attempt_id=a.id WHERE exposure_scope=? AND o.state='POSSIBLE'",
                scope)
            == (started ? 1 : 0));
  }

  HostDisclosure(
      StorageDatabase db,
      ParentActivation root,
      SqliteDelegationLedger.Lease lease,
      Clock clock,
      String instance,
      String payer,
      String plan,
      long until) {
    this.root = root;
    this.lease = lease;
    this.clock = clock;
    this.instance = instance;
    this.payer = payer;
    this.until = until;
    id = lease.attempt();
    originalLease =
        db.read(c ->
            count(
                c,
                "SELECT lease_until FROM delegation_attempts WHERE id=? AND state='ACTIVE' AND worker=? AND epoch=?",
                id,
                lease.worker(),
                lease.epoch()));
    require(originalLease > clock.millis());
    binding =
        digest(
            List.of(
                "disclosure-v1",
                root.root(),
                root.parent(),
                lease,
                instance,
                payer,
                plan,
                until,
                originalLease));
    require(db.ownsInstallation(root.sourceBoot()));
    guard(() ->
        db.transaction(c -> {
          capacity(c, payer, false);
          require(
              count(
                      c,
                      """
                      SELECT count(*) FROM delegation_attempts a JOIN delegation_shell_activations s ON s.attempt=a.id
                      WHERE a.id=? AND a.digest=? AND a.exposure_scope=? AND (a.plan_ref LIKE 'app-v1:source:%' OR a.plan_ref LIKE 'copilot-v1:source:%')
                      AND a.project=? AND a.session=? AND a.principal=? AND a.admission=? AND a.approval=s.approval AND a.grant_lineage IS NULL
                      AND s.reserved=1 AND s.call_slots=2 AND s.predecessor IS NULL
                      """,
                      id,
                      plan,
                      payer,
                      lease.scope().project(),
                      lease.scope().session(),
                      lease.scope().principal(),
                      root.parent())
                  == 1);
          require(
              count(
                      c,
                      "SELECT count(*) FROM delegation_attempts a JOIN delegation_shell_activations s ON a.id=s.attempt WHERE a.id<>? AND a.exposure_scope=? AND (s.reserved=2 OR (s.reserved=1 AND a.state IN ('PREPARED','READY','ACTIVE')))",
                      id,
                      payer)
                  == 0);
          require(
              update(
                      c,
                      "INSERT INTO delegation_host_calls(attempt,root,boot,binding,payer,stage,until_ms) VALUES(?,?,?,?,?,?,?)",
                      id,
                      root.root(),
                      root.sourceBoot().id,
                      binding,
                      payer,
                      stage,
                      until)
                  == 1);
          append(c, stage, plan);
          HostState.start(root.sourceBoot(), c, id, root.root());
          return null;
        }));
  }

  <T> T guard(Supplier<T> work) {
    return root.disclosure(lease.scope(), work);
  }

  public void run(Runnable work) {
    guard(() -> {
      work.run();
      return null;
    });
  }

  private String image() {
    return digest(
        java.util.Arrays.asList(
            id,
            root.root(),
            binding,
            payer,
            stage,
            parent,
            request,
            frame,
            decision,
            child,
            until,
            included,
            rpcHash,
            waitUntil));
  }

  private void append(Connection c, String next, String detail) throws SQLException {
    append(c, next, detail, next);
  }

  private void append(Connection c, String next, String detail, String event) throws SQLException {
    require(
        update(
                c,
                """
                UPDATE delegation_host_calls SET stage=?,parent=?,request=?,frame=?,decision=?,child=?,included=?,rpc=?,wait_until=?
                WHERE attempt=? AND stage=?
                """,
                next,
                parent,
                request,
                frame,
                decision,
                child,
                included,
                rpcHash,
                waitUntil,
                id,
                stage)
            == 1);
    stage = next;
    String data = image() + digest(detail);
    previous = digest(List.of(previous, ++sequence, event, data));
    require(
        update(
                c,
                "INSERT INTO delegation_host_events VALUES(?,?,?,?,?)",
                id,
                event,
                data,
                previous,
                sequence)
            == 1);
    root.sourceBoot().sourceProof(root.root(), sequence, previous, true);
  }

  void verify(Connection c, String expected) throws SQLException, IOException {
    require(stage.equals(expected) && sequence > 0);
    if (!"COVERAGE".equals(expected)) HostState.verify(root.sourceBoot(), c, id, root.root(), null);
    require(
        count(
                c,
                """
                SELECT count(*) FROM delegation_host_calls h JOIN delegation_attempts a ON h.attempt=a.id
                JOIN delegation_shell_activations s ON s.attempt=h.attempt
                JOIN delegation_preparations p ON p.attempt_id=h.attempt
                JOIN delegation_exposure e ON e.scope=h.payer JOIN delegation_host_limits l ON l.scope=e.scope
                WHERE h.attempt=? AND h.root=? AND h.boot=? AND h.binding=? AND h.payer=? AND h.stage=? AND h.until_ms=?
                AND h.included IS ? AND h.rpc IS ? AND h.wait_until IS ? AND h.parent IS ? AND h.request IS ? AND h.frame IS ? AND h.decision IS ? AND h.child IS ?
                AND e.max_active=2 AND e.denied=0 AND l.ordinary=1
                AND a.exposure_scope=h.payer AND a.state='ACTIVE' AND a.worker=? AND a.epoch=? AND a.lease_until>? AND a.lease_until=?
                AND p.valid_until>? AND p.approval_receipt=a.approval AND s.approval=a.approval AND s.reserved=1 AND s.call_slots=2
                """,
                id,
                root.root(),
                root.sourceBoot().id,
                binding,
                payer,
                stage,
                until,
                included,
                rpcHash,
                waitUntil,
                parent,
                request,
                frame,
                decision,
                child,
                lease.worker(),
                lease.epoch(),
                clock.millis(),
                originalLease,
                clock.millis())
            == 1);
    String hash = "";
    int seen = 0;
    try (var q =
            statement(
                c,
                "SELECT seq,stage,detail,proof FROM delegation_host_events WHERE attempt=? AND seq>0 ORDER BY seq",
                id);
        var r = q.executeQuery()) {
      while (r.next()) {
        require(++seen == r.getInt(1));
        if (seen == sequence) require(r.getString(3).startsWith(image()));
        hash = digest(List.of(hash, seen, r.getString(2), r.getString(3)));
        require(hash.equals(r.getString(4)));
        root.sourceBoot().sourceProof(root.root(), seen, hash, false);
      }
    }
    require(seen == sequence && hash.equals(previous));
    root.sourceBoot().sourceProof(root.root(), seen + 1, null, false);
    if (parent != null) {
      require(
          count(
                  c,
                  """
                  SELECT count(*) FROM (
                    SELECT operation,instance,thread,turn,stage,interrupt_requested,0 sdk FROM delegation_app_sessions
                    UNION ALL
                    SELECT operation,instance,session,turn,'TURN',abort_requested,1 FROM delegation_copilot_sessions WHERE stage='RECEIVED'
                  ) s JOIN delegation_operations o ON s.operation=o.id JOIN delegation_attempts a ON o.attempt_id=a.id
                  WHERE s.sdk=(a.plan_ref LIKE 'copilot-v1:source:%') AND o.attempt_id=? AND o.epoch=? AND o.ordinal=1 AND s.operation=? AND s.instance=? AND s.thread=? AND s.turn=? AND s.stage='TURN' AND s.interrupt_requested=0
                  """,
                  id,
                  lease.epoch(),
                  parent,
                  instance,
                  thread,
                  turn)
              == 1);
      var witness = new PlanRouteWitness(root.sourceBoot().db.planWitnessDirectory(), payer);
      witness.requireIssued(parent);
      if (child != null) {
        witness.requireIssued(child);
        require(
            count(
                    c,
                    "SELECT count(*) FROM delegation_operations WHERE attempt_id=? AND id=? AND epoch=? AND ordinal=2 AND payload_digest=?",
                    id,
                    child,
                    lease.epoch(),
                    payload)
                == 1);
      }
    }
    if (frame != null)
      ProtectedDelegationSnapshots.load(
          c, lease.scope(), ProtectedDelegationSnapshots.Ref.parse(frame));
  }

  public String commitment() {
    return binding;
  }

  public String receive(String threadId, String turnId, String call, String rpc, String args) {
    return guard(() ->
        root.sourceBoot()
            .db
            .transaction(c -> {
              verify(c, "RESERVED");
              parent =
                  text(
                      c,
                      "SELECT id FROM delegation_operations WHERE attempt_id=? AND state='POSSIBLE' AND ordinal=1",
                      id);
              thread = threadId;
              turn = turnId;
              rpcHash = digest(rpc);
              request = digest(List.of(parent, instance, thread, turn, call));
              append(c, "RECEIVED", digest(List.of(request, rpc, args)));
              verify(c, "RECEIVED");
              return request;
            }));
  }

  public void waiting(String approval, String details, long expires) {
    run(() ->
        root.sourceBoot()
            .db
            .transaction(c -> {
              verify(c, "FROZEN");
              require(expires <= until && clock.millis() < expires);
              decision = approval;
              waitUntil = expires;
              append(c, "WAITING", details);
              return null;
            }));
  }

  public void narrow(long expiry) {
    if (waitUntil == null || expiry >= waitUntil) return;
    run(() ->
        root.sourceBoot()
            .db
            .transaction(c -> {
              verify(c, stage);
              require("WAITING".equals(stage) || "APPROVED".equals(stage));
              waitUntil = expiry;
              append(c, stage, digest(List.of("shorten", expiry)), "SHORTER_" + (sequence + 1));
              return null;
            }));
  }

  public void step(String before, String next, String detail) {
    step(before, next, detail, () -> {});
  }

  public void step(String before, String next, String detail, Runnable check) {
    run(() ->
        root.sourceBoot()
            .db
            .transaction(c -> {
              check.run();
              verify(c, before);
              if ("FROZEN".equals(next)) frame = detail;
              if ("APPROVED".equals(next)) require(detail.equals(decision));
              append(c, next, detail);
              return null;
            }));
  }

  void claim(Connection c, String digest, long now) throws SQLException, IOException {
    verify(c, "APPROVED");
    HostReceipts.requireScope(root.sourceBoot().db, c, payer);
    capacity(c, payer, true);
    require(
        now < until
            && waitUntil != null
            && now < waitUntil
            && decision != null
            && frame != null
            && ProtectedDelegationSnapshots.Ref.parse(frame).sha256().equals(digest));
    require(
        count(
                c,
                "SELECT count(*) FROM delegation_operations WHERE id=? AND state='POSSIBLE'",
                parent)
            == 1);
    child = UUID.randomUUID().toString();
    payload = digest;
    require(
        update(
                c,
                "INSERT INTO delegation_operations(id,attempt_id,ordinal,epoch,payload_digest,intent_at,state) VALUES(?,?,2,?,?,?,'POSSIBLE')",
                child,
                id,
                lease.epoch(),
                payload,
                now)
            == 1);
    var installation =
        text(
            c,
            "SELECT installation FROM delegation_verified_plan_routes v JOIN delegation_shell_activations s ON v.boot=s.boot WHERE s.attempt=? AND v.scope=? AND v.enabled=1",
            id,
            payer);
    require(installation != null);
    new PlanRouteWitness(root.sourceBoot().db.planWitnessDirectory(), payer)
        .issue(installation, child);
    append(c, "CLAIMED", digest(List.of(request, 1, decision, payload)));
  }

  public void requireInitial() {
    root.sourceBoot()
        .db
        .read(c -> {
          verify(c, "RESERVED");
          HostReceipts.requireScope(root.sourceBoot().db, c, payer);
          return null;
        });
  }

  public void requireWriting() {
    root.sourceBoot()
        .db
        .read(c -> {
          verify(c, "WRITING");
          HostReceipts.requireScope(root.sourceBoot().db, c, payer);
          return null;
        });
  }

  public void send(
      SqliteDelegationLedger ledger,
      String digest,
      Consumer<Runnable> fence,
      Runnable current,
      Runnable claimed,
      Supplier<Boolean> submit) {
    run(() ->
        root.sourceBoot()
            .db
            .withWriterLock(() ->
                fence.accept(() -> {
                  current.run();
                  ledger.claimResponse(this, lease, digest, clock.instant());
                  current.run();
                  root.sourceBoot()
                      .db
                      .read(c -> {
                        verify(c, "CLAIMED");
                        return null;
                      });
                  current.run();
                  require(clock.millis() < until);
                  claimed.run();
                  root.sourceBoot()
                      .db
                      .transaction(c -> {
                        verify(c, "CLAIMED");
                        append(c, "WRITING", child);
                        return null;
                      });
                  boolean sent = submit.get();
                  root.sourceBoot()
                      .db
                      .transaction(c -> {
                        verify(c, "WRITING");
                        append(c, sent ? "WRITTEN" : "REFUSED", child);
                        return null;
                      });
                  require(sent);
                })));
  }

  private boolean parentCovered;
  private boolean childCovered;

  boolean owns(SqliteDelegationLedger.Lease owner, String runtime) {
    return instance.equals(runtime) && lease.equals(owner) && root.sourceBoot().installed();
  }

  void requireEffect(SqliteDelegationLedger.Lease owner, String operation) {
    require(
        lease.equals(owner)
            && "COVERAGE".equals(stage)
            && ((operation.equals(parent) && parentCovered)
                || (operation.equals(child) && childCovered)));
  }

  public void terminal(SqliteDelegationLedger ledger, boolean p, boolean d, Integer tokens) {
    run(() ->
        root.sourceBoot()
            .db
            .transaction(c -> {
              verify(c, "ACCEPTED");
              included = tokens;
              append(c, "COVERAGE", List.of(p, d).toString());
              return null;
            }));
    parentCovered = p;
    childCovered = d;
    if (d) ledger.observeTerminal(lease, child, frame, null, clock.instant());
    require(p);
  }

  void adopt(Connection c, String operation) throws SQLException, IOException {
    verify(c, "COVERAGE");
    require(
        parentCovered
            && childCovered
            && parent.equals(operation)
            && count(
                    c,
                    "SELECT count(*) FROM delegation_operations WHERE attempt_id=? AND state='TERMINAL' AND (id=? OR (id=? AND result_ref=?))",
                    id,
                    parent,
                    child,
                    frame)
                == 2);
    append(c, "ADOPTED", operation);
  }
}
