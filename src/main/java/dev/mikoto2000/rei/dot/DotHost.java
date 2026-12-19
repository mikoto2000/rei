package dev.mikoto2000.rei.dot;

import static dev.mikoto2000.rei.dot.DotJob.hash;
import static dev.mikoto2000.rei.dot.DotJob.require;
import static dev.mikoto2000.rei.dot.DotRequestRepository.Delivery;
import static dev.mikoto2000.rei.dot.DotRequestRepository.Owner;
import static dev.mikoto2000.rei.dot.DotRequestRepository.hosted;
import static dev.mikoto2000.rei.dot.DotRequestRepository.json;
import static dev.mikoto2000.rei.dot.DotRequestRepository.parentAvailable;
import static dev.mikoto2000.rei.dot.DotRequestRepository.update;

import dev.mikoto2000.rei.toolcontract.ParentCommands;
import dev.mikoto2000.rei.toolcontract.ParentCommands.DotInstallation;
import dev.mikoto2000.rei.toolcontract.ParentCommands.Member;
import dev.mikoto2000.rei.tooldelivery.ReadingRun;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Explicit host capability, never auto-installed or exposed as an MCP/model action. */
public final class DotHost {
  private final DotDelegationService service;
  private final DotRequestRepository repo;
  private final DotResumeService resumes;
  private final DotInstallation boot;
  private final Map<String, Permit> permits = new ConcurrentHashMap<>();
  private final java.util.function.Consumer<String> probe;

  public DotHost(DotDelegationService service, DotResumeService resumes, DotInstallation boot) {
    this(service, resumes, boot, ignored -> {});
  }

  DotHost(
      DotDelegationService service,
      DotResumeService resumes,
      DotInstallation boot,
      java.util.function.Consumer<String> probe) {
    this.service = service;
    this.repo = service.repo;
    this.resumes = resumes;
    this.boot = boot;
    this.probe = probe;
    repo.fenced(
        boot,
        () -> {
          service.install(this);
          return null;
        });
  }

  boolean installed() {
    return boot.installed();
  }

  private static final class Permit {
    final Member member;
    final String identity;
    final String policy;
    final ReadingRun owner;
    final long expires;
    volatile long revision;
    boolean confirmed;
    boolean booking;
    volatile String timer;
    volatile boolean revoked;
    volatile ParentCommands.Batch root;

    Permit(Member member, DotJob job, String policy, ReadingRun owner) {
      this.member = member;
      identity = job.identity();
      expires = job.owner().expires();
      this.policy = policy;
      this.owner = owner;
    }
  }

  Map<String, Object> request(
      Map<String, Object> input,
      String id,
      Member member,
      java.util.function.Consumer<Delivery> create) {
    var run = member.review().owner();
    require(member.installation() == boot);
    service.human(run.projectId(), run.conversationId());
    DotPayload.id(Map.of("request_id", id), "request_id");
    var snapshot = DotPayload.publication(input);
    require(
        member.task().equals(snapshot.get("instruction"))
            && member.expected().equals(snapshot.get("expected_output"))
            && "".equals(snapshot.get("context_summary"))
            && List.of().equals(snapshot.get("constraints"))
            && !List.of().equals(snapshot.get("acceptance_criteria")));
    String policy = service.policy();
    var def =
        json(
            List.of(
                "dot/v1",
                "local-shell",
                "rei-dot",
                run.runId(),
                run.projectId(),
                run.conversationId(),
                run.projectRoot().toString(),
                id,
                0,
                member.agent(),
                member.role(),
                member.backend(),
                member.profile(),
                member.review().binding(),
                hash(member.review().input()),
                hash(snapshot, input.get("timeout")),
                policy,
                1));
    return repo.fenced(
        boot,
        () -> {
          if (repo.hostRequest(run.projectId(), id)) {
            var old = DotJob.read(repo, run.projectId(), id);
            require(old.fixed().definition().equals(def));
            old.check(boot, resumes);
            if (old.proof() != null)
              return old.diagnostic(inspect(old).pending() ? "UNVERIFIED" : "MATCHED");
            return old.diagnostic("UNVERIFIED");
          }
          boot.requireDotAbsent(id, "request");
          boot.requireDotAbsent(id, "origin");
          boot.requireDotAbsent(hash("run", run.runId()), "issuance");
          require(member.accepts());
          String generation = UUID.randomUUID().toString();
          var fixed =
              new Delivery(
                  generation,
                  hash(def, generation),
                  member.agent(),
                  member.role(),
                  def,
                  boot.dotEpoch());
          hosted(
              id,
              () -> {
                create.accept(fixed);
                return null;
              });
          var job = DotJob.read(repo, run.projectId(), id);
          require(
              job.fixed().equals(fixed)
                  && job.owner().dependency() != null
                  && job.owner().task() != null);
          probe.accept("openOwner");
          boot.dotWitness(id, "owner", DotJob.ownerKey(job.owner()), true);
          probe.accept("openRequest");
          boot.dotWitness(id, "request", job.identity(), true);
          long now = repo.clock.millis();
          permits.values().removeIf(old -> old.expires <= now);
          probe.accept("openPermit");
          job.check(boot, resumes);
          require(!job.stopped() && "PENDING".equals(job.owner().status()) && member.accepts());
          require(permits.putIfAbsent(id, new Permit(member, job, policy, run)) == null);
          probe.accept("openPermitReady");
          probe.accept("requested");
          return job.diagnostic("UNVERIFIED");
        });
  }

  void boundary(String stage) {
    probe.accept(stage);
  }

  void origin(Owner owner, String receipt) {
    String key = DotJob.origin(owner, receipt);
    boot.dotWitness(hash("run", owner.run()), "issuance", key, true);
    boot.dotWitness(owner.id(), "origin", key, true);
  }

  boolean publish(String project, String id, java.util.function.Supplier<Boolean> suspend) {
    return repo.fenced(
        boot,
        () -> {
          var job = DotJob.read(repo, project, id);
          job.check(boot, resumes);
          require(
              !job.published()
                  && "PENDING".equals(job.owner().status())
                  && permit(job).member.accepts());
          boolean accepted = hosted(id, suspend);
          if (accepted) {
            probe.accept("openPublish");
            var saved = DotJob.read(repo, project, id);
            require(
                saved.published() && saved.identity().equals(job.identity()) && !saved.stopped());
            boot.dotWitness(id, "published", job.identity(), true);
          }
          return accepted;
        });
  }

  private Permit permit(DotJob job) {
    var permit = permits.get(job.owner().id());
    if (permit == null) throw new DotException("NO_LIVE_PERMIT");
    require(
        !job.stopped()
            && installed()
            && job.fixed().epoch().equals(boot.dotEpoch())
            && permit.identity.equals(job.identity())
            && permit.policy.equals(service.policy())
            && repo.clock.millis() < job.owner().expires());
    permit.member.review().current().run();
    return permit;
  }

  private Permit live(DotJob job, boolean decision) {
    var permit = permit(job);
    require(job.waiting() && permit.revision == job.revision());
    if ("PENDING".equals(job.owner().status()) || "CLAIMED".equals(job.owner().status()))
      resumes.awaiting(job.owner());
    long checkpoint = resumes.revision(job.owner(), false);
    require(permit.revision == 0 || checkpoint == permit.revision);
    if (decision) {
      job.check(boot, resumes);
      require(permit.member.accepts());
    }
    return permit;
  }

  private void current(String id, Permit permit) {
    var job = DotJob.read(repo, permit.owner.projectId(), id);
    boot.checkDotClaim(id, permit.identity, job.claim(resumes, permit.revision));
    require("CLAIMED".equals(job.owner().status()) && live(job, false) == permit);
  }

  private boolean noClaim(String id) {
    try {
      boot.requireDotAbsent(id, "claim");
      return true;
    } catch (RuntimeException uncertain) {
      return false;
    }
  }

  private void rejectUnopened(DotJob job, Permit permit) {
    var owner = job.owner();
    if (!job.waiting()
        || job.stopped()
        || job.revision() != 0
        || permit.revision != 0
        || !permit.identity.equals(job.identity())) return;
    job.check(boot, resumes);
    boot.requireUnopenedDot(job.fixed().receipt(), owner.run());
    String outcome = owner.expires() <= repo.clock.millis() ? "EXPIRED" : "REJECTED";
    boot.dotWitness(owner.id(), "reject", hash(job.identity(), outcome), true);
    repo.transaction(c -> {
      require(
          update(
                  c,
                  "UPDATE dot_requests SET status=? WHERE id=? AND delivery='HOST' AND status IN ('PENDING','EXPIRED') AND published=2 AND claim IS NULL",
                  outcome,
                  owner.id())
              == 1);
      repo.audit(c, owner.id(), owner.project(), "rei-dot", "UNOPENED", outcome);
      return null;
    });
    permits.remove(owner.id(), permit);
    resumes.notifyParent(owner.project(), owner.id(), "FAILED", owner);
  }

  /** Duplicate deliveries are history reads. Never derive a capability from a DB row. */
  public Map<String, Object> deliver(String id, Member member) {
    var permit = permits.get(id);
    if (permit == null || permit.member != member || !DotDelegationService.standalone())
      throw new DotException("NO_LIVE_PERMIT");
    var project = permit.owner.projectId();
    boolean claimed =
        repo.fenced(
            boot,
            () -> {
              var job = DotJob.read(repo, project, id);
              if ("EXPIRED".equals(job.owner().status())) {
                rejectUnopened(job, permit);
                throw new DotException("REQUEST_EXPIRED");
              }
              if (!job.owner().status().equals("PENDING")) return false;
              try {
                live(job, true);
              } catch (RuntimeException denied) {
                rejectUnopened(job, permit);
                throw new DotException("MEMBER_DENIED");
              }
              long revision = resumes.revision(job.owner(), false);
              String claim = job.claim(resumes, revision);
              probe.accept("claimReady");
              try {
                hosted(
                    id,
                    () ->
                        repo.claim(
                            project,
                            id,
                            job.fixed().receipt(),
                            revision,
                            () -> {
                              boot.dotWitness(id, "claim", claim, true);
                              probe.accept("claimWitness");
                            }));
                probe.accept("claimCommit");
              } catch (RuntimeException failure) {
                var saved = DotJob.read(repo, project, id);
                // A known rollback with no independent claim can still close the parent.
                if ("PENDING".equals(saved.owner().status()) && noClaim(id)) {
                  rejectUnopened(saved, permit);
                } else {
                  repo.transaction(c -> {
                    if (update(
                            c,
                            "UPDATE dot_requests SET status='UNKNOWN' WHERE id=? AND delivery='HOST' AND status IN ('CLAIMED','PENDING')",
                            id)
                        == 1) repo.audit(c, id, project, "rei-dot", "CLAIM", "HELD");
                    return null;
                  });
                  permits.remove(id, permit);
                }
                throw new DotException("CLAIM_UNCONFIRMED");
              }
              permit.revision = revision;
              return true;
            });
    if (claimed) {
      try {
        probe.accept("claimed");
        current(id, permit);
        var job = DotJob.read(repo, project, id);
        var review = member.review();
        Runnable active = () -> current(id, permit);
        var root =
            boot.openDot(
                project,
                permit.owner.conversationId(),
                permit.owner.runId(),
                job.owner().task(),
                job.fixed().receipt(),
                job.claim(resumes, permit.revision),
                active);
        permit.root = root;
        try {
          resumes.withOwner(
              permit.owner,
              () -> {
                root.registerNodes(List.of(review.input()));
                probe.accept("registered");
                root.invoke(
                    0, () -> review.execute().run(permit.owner, root.childCommand(), active));
                probe.accept("candidate");
                root.project(
                    0,
                    output -> {
                      require(output.receipt().equals(root.receipt(0)));
                      var result =
                          DotPayload.result(
                              Map.of("summary", output.value(), "outcome", "COMPLETED"), List.of());
                      String fingerprint = hash(job.fixed(), json(result));
                      String proof = DotJob.proof(job.fixed(), output, fingerprint);
                      root.seal(proof);
                      hosted(
                          id,
                          () ->
                              repo.submit(
                                  project,
                                  id,
                                  job.fixed().receipt(),
                                  job.fixed().generation(),
                                  result,
                                  fingerprint,
                                  output,
                                  proof));
                      boot.dotWitness(
                          id, "submission", hash(proof, json(repoReceipt(project, id))), true);
                      probe.accept("submitted");
                    });
              });
        } finally {
          root.stop();
        }
      } catch (RuntimeException error) {
        repo.transaction(c -> {
          update(c, "UPDATE dot_requests SET status='UNKNOWN' WHERE id=? AND status='CLAIMED'", id);
          repo.audit(c, id, project, "rei-dot", "DELIVERY", "HELD");
          return null;
        });
        if (repo.clock.millis() >= permit.expires) permits.remove(id, permit);
        throw new DotException("DELIVERY_UNCONFIRMED");
      }
    }
    return status(project, id);
  }

  private Object repoReceipt(String project, String id) {
    return hosted(id, () -> repo.result(project, id).get("receipt"));
  }

  private Owner recipient(String project, String id) {
    var owner = hosted(id, () -> repo.owner(project, id));
    service.human(project, owner.session());
    require(service.sameRoot(project, owner.root()));
    return owner;
  }

  private boolean proven(Owner owner) {
    try {
      boot.dotWitness(owner.id(), "owner", DotJob.ownerKey(owner), false);
      return true;
    } catch (RuntimeException incomplete) {
      try {
        boot.dotWitness(
            owner.id(), "origin", DotJob.origin(owner, repo.fixedReceipt(owner.id())), false);
        return true;
      } catch (RuntimeException unknown) {
        return false;
      }
    }
  }

  private boolean stopped(String id) {
    return repo.inspect(c ->
        DotRequestRepository.count(
                c, "SELECT count(*) FROM dot_members WHERE request=? AND stopped=1", id)
            == 1);
  }

  private DotJob human(String project, String id) {
    var job = DotJob.read(repo, project, id);
    service.human(project, job.owner().session());
    return job;
  }

  Map<String, Object> status(String project, String id) {
    return repo.fenced(
        boot,
        () -> {
          var owner = recipient(project, id);
          if (!proven(owner))
            return Map.of(
                "delivery",
                "HOST",
                "integrity",
                "INCONSISTENT",
                "diagnosis",
                "ADMIN_RECONCILIATION_REQUIRED");
          DotJob job;
          try {
            job = DotJob.read(repo, project, id);
          } catch (RuntimeException damaged) {
            return Map.of(
                "project_id",
                owner.project(),
                "request_id",
                id,
                "delivery",
                "HOST",
                "integrity",
                "INCONSISTENT",
                "status",
                owner.status(),
                "stopped",
                stopped(id));
          }
          String integrity;
          var resume = new java.util.LinkedHashMap<String, Object>();
          try {
            job.check(boot, resumes);
            integrity = "UNVERIFIED";
            if (job.proof() != null) {
              var state = inspect(job);
              resume.put("resume_status", state.status());
              resume.put("reservation", state.timer() == null ? "NONE" : state.timer().state());
              resume.put("resumed_run_id", state.run());
              if (!state.pending()) integrity = "MATCHED";
            }
          } catch (RuntimeException conflict) {
            integrity = "INCONSISTENT";
          }
          var result = job.diagnostic(integrity);
          result.putAll(resume);
          return result;
        });
  }

  Map<String, Object> result(String project, String id) {
    return repo.fenced(
        boot,
        () -> {
          var job = human(project, id);
          job.check(boot, resumes);
          require(job.proof() != null);
          var state = inspect(job);
          var result = hosted(id, () -> repo.result(project, id));
          result.putAll(job.diagnostic(state.pending() ? "UNVERIFIED" : "MATCHED"));
          return result;
        });
  }

  Map<String, Object> review(String project, String id, Map<String, Object> input) {
    var decision = DotResumeService.decision(input);
    boolean fresh =
        repo.fenced(
            boot,
            () -> {
              var job = human(project, id);
              require(job.proof() != null && !job.stopped());
              job.check(boot, resumes);
              inspect(job);
              if (job.reviews().history().contains(decision.key())) return false;
              probe.accept("reviewReady");
              service.human(project, job.owner().session());
              resumes.awaiting(job.owner());
              live(job, true);
              var change = job.reviews().append(job, boot, decision);
              hosted(
                  id,
                  () ->
                      repo.review(
                          project,
                          id,
                          decision.status(),
                          decision.satisfied(),
                          decision.note(),
                          change));
              return true;
            });
    if (fresh) {
      probe.accept("reviewed");
      probe.accept("decisionStop");
    }
    if (decision.refused()) {
      if (fresh) probe.accept("negative");
      repo.fenced(
          boot,
          () -> {
            var job = human(project, id);
            job.check(boot, resumes);
            require(
                decision.status().equals(job.owner().validation())
                    && decision.key().equals(job.reviews().history().getLast()));
            inspect(job);
            if (!resumes.refusalNotified(job.owner())) {
              live(job, true);
              resumes.awaiting(job.owner());
              boot.requireDotAbsent(id, "negative");
              resumes.notifyParent(
                  project,
                  id,
                  decision.status(),
                  job.owner(),
                  () ->
                      boot.dotWitness(
                          id, "negative", resumes.notification(job.owner(), job.reviewed()), true));
              require(resumes.refusalNotified(job.owner()));
            }
            permits.remove(id);
            return null;
          });
    }
    if ("VERIFIED".equals(decision.status())) {
      boolean adopted =
          repo.fenced(
              boot,
              () -> {
                var job = human(project, id);
                live(job, true);
                require("VERIFIED".equals(job.owner().status()) && job.reviewed() != null);
                inspect(job);
                if (job.adopted() != null) return false;
                resumes.awaiting(job.owner());
                job.mark(repo, boot, false);
                return true;
              });
      if (adopted) probe.accept("adopted");
      boolean notified =
          repo.fenced(
              boot,
              () -> {
                var job = human(project, id);
                live(job, true);
                require(job.adopted() != null);
                inspect(job);
                if (job.notified() != null && resumes.notified(job.owner())) return false;
                resumes.awaiting(job.owner());
                if (job.notified() == null) job.mark(repo, boot, true);
                var saved = DotJob.read(repo, project, id);
                saved.check(boot, resumes);
                inspect(saved);
                resumes.notifyParent(
                    project,
                    id,
                    "VERIFIED",
                    saved.owner(),
                    () ->
                        boot.dotWitness(
                            id,
                            "completion",
                            resumes.notification(saved.owner(), saved.notified()),
                            true));
                require(resumes.notified(saved.owner()));
                return true;
              });
      if (notified) probe.accept("notified");
    }
    return status(project, id);
  }

  void cancelTimer(String id, String timer) {
    var permit = permits.get(id);
    if (permit != null && timer.equals(permit.timer)) permit.revoked = true;
  }

  private DotResumption inspect(DotJob job) {
    var state = DotResumption.inspect(job, repo, resumes, boot);
    var permit = permits.get(job.owner().id());
    if (permit != null && permit.revoked)
      require(state.timer() != null && "CANCELLED".equals(state.timer().state()));
    return state;
  }

  private DotResumption continuing(DotJob job) {
    job.check(boot, resumes);
    var state = inspect(job);
    String id = job.owner().id();
    if (state.timer() != null
        && java.util.Set.of("CANCELLED", "FAILED").contains(state.timer().state())) {
      boot.dotWitness(id, "closed", DotResumption.reservation(job, state.timer()), true);
      throw new DotException("TIMER_CLOSED");
    }
    boot.requireDotAbsent(id, "closed");
    return state;
  }

  private Permit resumable(DotJob job) {
    var permit = live(job, true);
    resumes.enabled();
    require(job.notified() != null && resumes.revision(job.owner(), true) == job.revision());
    return permit;
  }

  Map<String, Object> resume(String project, String id, Map<String, Object> input) {
    DotPayload.keys(input, java.util.Set.of("confirmed"));
    require(Boolean.TRUE.equals(input.get("confirmed")));
    boolean accepted =
        repo.fenced(
            boot,
            () -> {
              var job = human(project, id);
              require(!job.stopped() && job.notified() != null);
              var saved = continuing(job);
              if (!"NOT_REQUESTED".equals(saved.status())) return false;
              var permit = resumable(job);
              require(!permit.confirmed);
              boot.dotWitness(id, "intent", hash(job.notified(), job.revision()), true);
              require(hosted(id, () -> repo.requestResume(project, id, job.revision())));
              permit.confirmed = true;
              return true;
            });
    if (accepted) probe.accept("intent");
    boolean reserved =
        repo.fenced(
            boot,
            () -> {
              var job = human(project, id);
              require(!job.stopped());
              var saved = continuing(job);
              if (!"REQUESTED".equals(saved.status())) return false;
              var permit = resumable(job);
              require(permit.confirmed);
              if (saved.timer() != null) return false;
              require(!permit.booking);
              permit.booking = true;
              String schedule = resumes.reserve(job.owner());
              permit.timer = schedule;
              var timer = java.util.Objects.requireNonNull(resumes.timer(job.owner()));
              require(schedule.equals(timer.id()) && "PENDING".equals(timer.state()));
              boot.dotWitness(id, "timer", DotResumption.reservation(job, timer), true);
              return true;
            });
    if (reserved) probe.accept("timer");
    repo.fenced(
        boot,
        () -> {
          var job = human(project, id);
          require(!job.stopped());
          var saved = continuing(job);
          if (!"REQUESTED".equals(saved.status())) return null;
          require(resumable(job).booking);
          var timer = java.util.Objects.requireNonNull(saved.timer());
          if (saved.schedule() == null) {
            require("PENDING".equals(timer.state()));
            boot.dotWitness(id, "linked", DotResumption.reservation(job, timer), true);
            hosted(
                id,
                () -> {
                  repo.attachSchedule(project, id, timer.id());
                  return null;
                });
          }
          if ("PENDING".equals(timer.state())) {
            resumes.activate(project, timer.id());
            var active = java.util.Objects.requireNonNull(resumes.timer(job.owner()));
            require(
                active.id().equals(timer.id())
                    && java.util.Set.of("SCHEDULED", "RUNNING").contains(active.state()));
            boot.dotWitness(id, "activated", DotResumption.activated(job, active), true);
            probe.accept("activated");
          } else require(java.util.Set.of("SCHEDULED", "RUNNING").contains(timer.state()));
          return null;
        });
    return status(project, id);
  }

  <T> T dispatch(String project, String id, java.util.function.Supplier<T> work) {
    return repo.fenced(
        boot,
        () -> {
          var job = DotJob.read(repo, project, id);
          require(resumable(job).booking);
          var saved = continuing(job);
          require(
              "REQUESTED".equals(saved.status())
                  && saved.schedule() != null
                  && saved.timer() != null
                  && "RUNNING".equals(saved.timer().state()));
          return hosted(id, work);
        });
  }

  void dispatched(Owner owner, String timer, String run) {
    var job = DotJob.read(repo, owner.project(), owner.id());
    require(job.notified() != null && !job.stopped());
    var active = java.util.Objects.requireNonNull(resumes.timer(owner));
    require(
        timer.equals(active.id()) && run.equals(active.run()) && "RUNNING".equals(active.state()));
    boot.dotWitness(owner.id(), "dispatch", DotResumption.dispatchKey(job, active), true);
  }

  void queued(Owner owner, String run) {
    var job = DotJob.read(repo, owner.project(), owner.id());
    var state = continuing(job);
    require(
        "STARTED".equals(state.status())
            && run.equals(state.run())
            && permit(job).member.accepts());
    resumes.entering(owner, run, job.revision());
    boot.dotWitness(owner.id(), "queue", DotResumption.queueKey(job, state.timer(), resumes), true);
  }

  void admitted(Owner owner, String run) {
    var job = DotJob.read(repo, owner.project(), owner.id());
    var timer = java.util.Objects.requireNonNull(resumes.timer(owner));
    require(run.equals(timer.run()));
    String key = DotResumption.queueKey(job, timer, resumes);
    boot.dotWitness(owner.id(), "queue", key, false);
    boot.dotWitness(owner.id(), "admitted", hash(key, "ADMITTED"), true);
  }

  void enter(Owner owner, String run) {
    repo.fenced(
        boot,
        () -> {
          String id = owner.id();
          var job = DotJob.read(repo, owner.project(), id);
          var permit = permit(job);
          require(job.waiting() && job.notified() != null);
          require(permit.member.accepts());
          require(permit.booking && job.revision() == permit.revision);
          var saved = continuing(job);
          resumes.entering(owner, run, job.revision());
          require(
              "ADMITTED".equals(saved.status())
                  && run.equals(saved.run())
                  && saved.schedule() != null
                  && saved.timer() != null);
          boot.dotWitness(
              id,
              "enter",
              hash(DotResumption.queueKey(job, saved.timer(), resumes), "ENTER"),
              true);
          repo.transaction(c -> {
            require(
                parentAvailable(c, owner)
                    && update(
                            c,
                            "UPDATE dot_members SET resumed=? WHERE request=? AND stopped=0 AND resumed IS NULL AND EXISTS(SELECT 1 FROM dot_resume_intents WHERE request=? AND run=? AND status='ADMITTED')",
                            run,
                            id,
                            id,
                            run)
                        == 1);
            return null;
          });
          permits.remove(id, permit);
          return null;
        });
  }

  Map<String, Object> stop(String project, String id) {
    var root =
        repo.fenced(
            boot,
            () -> {
              var owner = recipient(project, id);
              if (!proven(owner)) throw new DotException("ADMIN_RECONCILIATION_REQUIRED");
              if (!stopped(id)) {
                try {
                  boot.dotWitness(id, "stop", DotJob.ownerKey(owner), true);
                } catch (RuntimeException uncertain) {
                  boot.dotWitness(id, "stop", DotJob.ownerKey(owner), false);
                }
                repo.transaction(c -> {
                  require(
                      update(
                              c,
                              "UPDATE dot_members SET stopped=1 WHERE request=? AND stopped=0",
                              id)
                          == 1);
                  update(
                      c,
                      "UPDATE dot_requests SET status='CANCELLED' WHERE id=? AND status IN ('PENDING','CLAIMED','RESULT_RECEIVED')",
                      id);
                  update(
                      c,
                      "UPDATE dot_resume_intents SET status='CANCELLED' WHERE request=? AND status IN ('REQUESTED','NOT_REQUESTED')",
                      id);
                  repo.audit(c, id, project, "human", "STOP", "CLOSED");
                  return null;
                });
              }
              var permit = permits.remove(id);
              return permit == null ? null : permit.root;
            });
    if (root != null) root.stop();
    return status(project, id);
  }
}
