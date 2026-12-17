package dev.mikoto2000.rei.dot;

import static dev.mikoto2000.rei.dot.DotJob.hash;
import static dev.mikoto2000.rei.dot.DotJob.require;
import static dev.mikoto2000.rei.dot.DotRequestRepository.*;

import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.core.chat.AgentRunScope;
import dev.mikoto2000.rei.core.chat.ChatExecutionResult;
import dev.mikoto2000.rei.core.stagnation.RunExecutionContext;
import dev.mikoto2000.rei.storage.ParentBoot;
import dev.mikoto2000.rei.temporal.PersistentAgentScheduler;
import dev.mikoto2000.rei.toolcontract.ParentCommands;
import dev.mikoto2000.rei.toolcontract.ParentCommands.Member;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Explicit host capability, never auto-installed or exposed as an MCP/model action. */
public final class DotHost {
  private final DotDelegationService service;
  private final DotRequestRepository repo;
  private final DotResumeService resumes;
  private final ParentBoot boot;
  private final Map<String, Permit> permits = new ConcurrentHashMap<>();
  private final java.util.function.Consumer<String> probe;

  public DotHost(DotDelegationService service, DotResumeService resumes, ParentBoot boot) {
    this(service, resumes, boot, ignored -> {});
  }

  DotHost(
      DotDelegationService service,
      DotResumeService resumes,
      ParentBoot boot,
      java.util.function.Consumer<String> probe) {
    this.service = service;
    this.repo = service.repo;
    this.resumes = resumes;
    this.boot = boot;
    this.probe = probe;
    boot.dotFence(
        repo.db,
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
    final AgentRunContext owner;
    volatile long revision;
    volatile ParentCommands.Batch root;

    Permit(Member member, DotJob job, String policy, AgentRunContext owner) {
      this.member = member;
      identity = job.identity();
      this.policy = policy;
      this.owner = owner;
    }
  }

  public Map<String, Object> request(
      RunExecutionContext execution, Map<String, Object> input, String id, Member member) {
    var run = execution.runContext();
    require(
        run != null
            && member.installation() == boot
            && run.equals(member.review().owner())
            && run.requestSource() == AgentRunContext.RequestSource.SHELL);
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
    return boot.dotFence(
        repo.db,
        () -> {
          if (repo.hostRequest(run.projectId(), id)) {
            var old = DotJob.read(repo, run.projectId(), id);
            require(old.fixed().definition().equals(def));
            old.check(boot);
            return old.diagnostic("MATCHED");
          }
          boot.requireDotAbsent(id, "request");
          member.accepting().run();
          String generation = UUID.randomUUID().toString();
          var fixed =
              new Delivery(
                  generation,
                  hash(def, generation),
                  member.agent(),
                  member.role(),
                  def,
                  boot.dotEpoch());
          hosted(id, () -> service.requestParent(execution, input, id, fixed));
          var job = DotJob.read(repo, run.projectId(), id);
          require(
              job.fixed().equals(fixed)
                  && job.owner().dependency() != null
                  && job.owner().task() != null);
          boot.dotWitness(id, "request", job.identity(), true);
          require(permits.putIfAbsent(id, new Permit(member, job, policy, run)) == null);
          probe.accept("requested");
          return job.diagnostic("MATCHED");
        });
  }

  private Permit permit(DotJob job) {
    var permit = permits.get(job.owner().id());
    require(
        permit != null
            && !job.stopped()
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
    var checkpoint = resumes.waiting(job.owner(), false);
    require(permit.revision == 0 || checkpoint.revision() == permit.revision);
    if (decision) {
      job.check(boot);
      permit.member.accepting().run();
    }
    return permit;
  }

  private void current(String id, Permit permit) {
    boot.checkDotClaim(id, permit.identity, hash(permit.identity, permit.revision));
    var job = DotJob.read(repo, permit.owner.projectId(), id);
    require("CLAIMED".equals(job.owner().status()) && live(job, false) == permit);
  }

  /** Duplicate deliveries are history reads. Never derive a capability from a DB row. */
  public Map<String, Object> deliver(String id, Member member) {
    var permit = permits.get(id);
    require(permit != null && permit.member == member && !AgentRunContext.inExecutionScope());
    var project = permit.owner.projectId();
    boolean claimed =
        boot.dotFence(
            repo.db,
            () -> {
              var job = DotJob.read(repo, project, id);
              if (!job.owner().status().equals("PENDING")) return false;
              live(job, true);
              long revision = resumes.waiting(job.owner(), false).revision();
              boot.dotWitness(id, "claim", hash(job.identity(), revision), true);
              hosted(id, () -> repo.claim(project, id, job.fixed().receipt()));
              repo.db.transaction(c -> {
                require(
                    update(
                            c,
                            "UPDATE dot_members SET checkpoint=? WHERE request=? AND stopped=0 AND checkpoint IS NULL",
                            revision,
                            id)
                        == 1);
                return null;
              });
              permit.revision = revision;
              return true;
            });
    if (claimed) {
      try {
        probe.accept("claimed");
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
                hash(job.identity(), permit.revision),
                active);
        permit.root = root;
        try (var scope = AgentRunScope.open(permit.owner)) {
          root.registerNodes(List.of(review.input()));
          probe.accept("registered");
          root.invoke(0, () -> review.execute().run(permit.owner, root.childCommand(), active));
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
        } finally {
          root.stop();
        }
      } catch (RuntimeException error) {
        repo.db.transaction(c -> {
          update(c, "UPDATE dot_requests SET status='UNKNOWN' WHERE id=? AND status='CLAIMED'", id);
          repo.audit(c, id, project, "rei-dot", "DELIVERY", "HELD");
          return null;
        });
        throw error;
      }
    }
    return status(project, id);
  }

  private Object repoReceipt(String project, String id) {
    return hosted(id, () -> repo.result(project, id).get("receipt"));
  }

  private DotJob human(String project, String id) {
    var job = DotJob.read(repo, project, id);
    service.human(project, job.owner().session());
    return job;
  }

  Map<String, Object> status(String project, String id) {
    return boot.dotFence(
        repo.db,
        () -> {
          var job = human(project, id);
          String integrity;
          try {
            job.check(boot);
            integrity = job.proof() == null ? "UNVERIFIED" : "MATCHED";
          } catch (RuntimeException conflict) {
            integrity = "INCONSISTENT";
          }
          var result = job.diagnostic(integrity);
          if (job.proof() != null)
            result.put("resume_status", hosted(id, () -> repo.intent(project, id)).get("status"));
          return result;
        });
  }

  Map<String, Object> result(String project, String id) {
    return boot.dotFence(
        repo.db,
        () -> {
          var job = human(project, id);
          job.check(boot);
          require(job.proof() != null);
          var result = hosted(id, () -> repo.result(project, id));
          result.putAll(job.diagnostic("MATCHED"));
          return result;
        });
  }

  Map<String, Object> review(String project, String id, Map<String, Object> input) {
    boolean fresh =
        boot.dotFence(
            repo.db,
            () -> {
              var job = human(project, id);
              live(job, true);
              require(job.proof() != null);
              hosted(id, () -> resumes.verify(project, id, input));
              if ("VERIFIED".equals(job.owner().validation())) return false;
              if ("VERIFIED".equals(input.get("status"))) {
                var saved = DotJob.read(repo, project, id);
                boot.dotWitness(id, "review", hash(saved.proof(), saved.reviewed()), true);
              }
              return true;
            });
    if (fresh) probe.accept("reviewed");
    if ("VERIFIED".equals(input.get("status"))) {
      boolean adopted =
          boot.dotFence(
              repo.db,
              () -> {
                var job = human(project, id);
                live(job, true);
                require("VERIFIED".equals(job.owner().status()) && job.reviewed() != null);
                if (job.adopted() != null) return false;
                job.mark(repo, boot, false);
                return true;
              });
      if (adopted) probe.accept("adopted");
      boolean notified =
          boot.dotFence(
              repo.db,
              () -> {
                var job = human(project, id);
                live(job, true);
                require(job.adopted() != null);
                if (job.notified() != null) return false;
                job.mark(repo, boot, true);
                resumes.notifyParent(project, id, "VERIFIED", job.owner());
                return true;
              });
      if (notified) probe.accept("notified");
    }
    return status(project, id);
  }

  Map<String, Object> resume(String project, String id, Map<String, Object> input) {
    boot.dotFence(
        repo.db,
        () -> {
          var job = human(project, id);
          require(
              !job.stopped()
                  && job.notified() != null
                  && Boolean.TRUE.equals(input.get("confirmed")));
          job.check(boot);
          if ("NOT_REQUESTED".equals(hosted(id, () -> repo.intent(project, id)).get("status"))) {
            live(job, true);
            boot.dotWitness(id, "intent", job.notified(), true);
            hosted(id, () -> resumes.resume(project, id, input));
          }
          return null;
        });
    return status(project, id);
  }

  ChatExecutionResult dispatch(PersistentAgentScheduler.Entry entry, String id) {
    return boot.dotFence(
        repo.db,
        () -> {
          var job = DotJob.read(repo, entry.projectId(), id);
          live(job, true);
          require(job.notified() != null);
          boot.dotWitness(id, "intent", job.notified(), false);
          return hosted(id, () -> resumes.dispatchChecked(entry));
        });
  }

  void enter(Owner owner, String run) {
    boot.dotFence(
        repo.db,
        () -> {
          String id = owner.id();
          var job = DotJob.read(repo, owner.project(), id);
          var permit = permit(job);
          require(job.waiting() && job.notified() != null);
          job.check(boot);
          permit.member.accepting().run();
          boot.dotWitness(id, "intent", job.notified(), false);
          boot.dotWitness(id, "enter", hash(job.notified(), run), true);
          repo.db.transaction(c -> {
            require(
                parentAvailable(c, owner)
                    && update(
                            c,
                            "UPDATE dot_members SET resumed=? WHERE request=? AND stopped=0 AND resumed IS NULL AND EXISTS(SELECT 1 FROM dot_resume_intents WHERE request=? AND run=? AND status IN ('STARTED','ADMITTED'))",
                            run,
                            id,
                            id,
                            run)
                        == 1);
            return null;
          });
          return null;
        });
  }

  Map<String, Object> stop(String project, String id) {
    var root =
        boot.dotFence(
            repo.db,
            () -> {
              var job = human(project, id);
              if (!job.stopped()) {
                boot.dotWitness(id, "stop", job.identity(), true);
                repo.db.transaction(c -> {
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
