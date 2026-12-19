package dev.mikoto2000.rei.implementation;

import static dev.mikoto2000.rei.implementation.Evidence.*;

import dev.mikoto2000.rei.externalagent.ImplementationProposal;
import dev.mikoto2000.rei.externalagent.ImplementationRequestRepository;
import dev.mikoto2000.rei.externalagent.ImplementationRequestService;
import dev.mikoto2000.rei.externalagent.ImplementationSpecification;
import dev.mikoto2000.rei.fixedreview.ReviewService;
import dev.mikoto2000.rei.implementation.ImplementationHistory.History;
import dev.mikoto2000.rei.implementation.ImplementationHistory.Turn;
import dev.mikoto2000.rei.implementation.ImplementationHost.Registration;
import dev.mikoto2000.rei.storage.ParentBoot;
import dev.mikoto2000.rei.storage.StorageDatabase;
import dev.mikoto2000.rei.subagent.SubAgentRunner;
import dev.mikoto2000.rei.subagent.delegation.DelegationAdministration;
import dev.mikoto2000.rei.tooldelivery.ReadingRun;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/** Manual, fixed-input workflow. A phase receipt never grants authority for another phase. */
public final class ImplementationService {
  private final ImplementationHistory history;
  private final LocalAttempt local;
  private final ImplementationHost host;
  private final ReviewService reviews;
  private final DelegationAdministration admin;
  private final ParentBoot boot;
  java.util.function.Consumer<String> probe = ignored -> {};

  public ImplementationService(
      ImplementationRequestRepository repository,
      StorageDatabase storage,
      ParentBoot boot,
      Clock clock,
      DelegationAdministration admin,
      ImplementationHost host,
      ReviewService reviews) {
    this.boot = boot;
    this.host = host;
    this.reviews = reviews;
    this.admin = admin;
    local = new LocalAttempt(boot, storage, admin);
    history = new ImplementationHistory(repository, storage, boot, clock);
  }

  record Request(
      String delivery,
      String origin,
      ImplementationSpecification spec,
      String canonical,
      Registration host,
      ReviewService.ImplementationCandidate from) {}

  record Plan(
      String request,
      int revision,
      String requestProof,
      ManagedGit.Base base,
      String area,
      String forbidden,
      String input,
      Selection selection,
      String budget,
      String expected) {}

  record Decision(
      String action, String human, String subject, String previous, long epoch, long deadline) {}

  record Artifact(
      String request,
      int revision,
      String plan,
      ManagedGit.Base base,
      LocalAttempt.Result author,
      WorkArea.Patch patch,
      WorkArea.Tests tests) {}

  record Evaluation(String artifact, String input, Selection selection, String approval) {}

  record FindingOrigin(String id, int revision, String result, String finding) {}

  Object execute(ReadingRun owner, String op, String id, int revision, List<String> args) {
    SubAgentRunner.requireShellDelegationOwner(owner);
    check(revision > 0 && revision <= 24, 2);
    allowed(host.permits(owner, op));
    if (op.equals("request")) {
      check(valid(id) && (args.size() == 1 || args.size() == 5), 2);
      String key = hash("implementation-request/v1", owner.projectId(), owner.conversationId(), id);
      return boot.reviewFence(() -> new Session(owner, key, revision, op).request(id, args));
    }
    var session = new Session(owner, id, revision, op);
    return switch (op) {
      case "run" -> session.run(args);
      case "evaluate" -> session.evaluate(args);
      case "cancel" -> session.cancel(args);
      case "test" -> session.test(args);
      case "commit", "merge" -> session.publish(args);
      default -> session.fenced(() -> session.dispatch(args));
    };
  }

  private final class Session {
    final ReadingRun owner;
    final String id;
    final int revision;
    final String op;
    History h;

    Session(ReadingRun owner, String id, int revision, String op) {
      this.owner = owner;
      this.id = id;
      this.revision = revision;
      this.op = op;
    }

    <T> T fenced(Supplier<T> operation) {
      return boot.reviewFence(() -> {
        var saved = history.load(owner, id);
        same(saved.rev() == revision && (h == null || saved.previous().equals(h.previous())));
        h = saved;
        allowed(host.permits(owner, op));
        return operation.get();
      });
    }

    void append(String state, Object value) {
      h = history.append(owner, h, state, value);
    }

    Request request() {
      return h.event("REQUESTED").as(Request.class);
    }

    Plan plan() {
      return h.event("PLANNED").as(Plan.class);
    }

    WorkArea.Patch patch() {
      return h.event("PATCHED").as(WorkArea.Patch.class);
    }

    Artifact artifact() {
      return h.event("TESTED").as(Artifact.class);
    }

    String artifactId() {
      return hash(artifact());
    }

    Assessment assessment() {
      return h.event("EVALUATED").as(Assessment.class);
    }

    Decision decision(String subject) {
      return new Decision(
          op,
          owner.runId(),
          subject,
          h.previous(),
          request().host().epoch(),
          request().host().expires());
    }

    ReviewService.ImplementationCandidate candidate(FindingOrigin from) {
      capable(reviews != null);
      return reviews.implementationCandidate(
          boot, owner, from.id(), from.revision(), from.result(), from.finding());
    }

    Object request(String delivery, List<String> args) {
      h = history.load(owner, id);
      var reg = host.current(owner);
      capable(reg != null);
      reg.verify(owner, history.clock.millis());
      var git = new ManagedGit(reg, () -> {});
      var input = parse(args.getFirst(), ImplementationSpecification.class);
      var spec =
          git.locked(() -> {
            ManagedGit.identity(git.seed, true);
            ManagedGit.read(git.seed.resolve("note.txt"));
            try {
              return ImplementationRequestService.fixedSpecification(git.seed, input);
            } catch (IllegalArgumentException invalid) {
              throw new Failure(2);
            }
          });
      var from =
          args.size() == 1
              ? null
              : candidate(
                  new FindingOrigin(
                      args.get(1), Integer.parseInt(args.get(2)), args.get(3), args.get(4)));
      var r = new Request(delivery, owner.runId(), spec.specification(), spec.sha256(), reg, from);
      if (h.rev() == revision) {
        same(h.event("REQUESTED").body().equals(json(r)));
        return summary();
      }
      same(
          revision == h.rev() + 1
              && (h.rev() == 0
                  || Set.of("REQUESTED", "PLANNED", "APPROVED", "REJECTED", "TEST_FAILED")
                      .contains(h.last().state())));
      append("REQUESTED", r);
      return summary();
    }

    void live() {
      var r = request().host();
      history.live(id, h.seq());
      allowed(
          host.permits(owner, op)
              && host.permits(owner, "request")
              && r.equals(host.current(owner)));
      r.verify(owner, history.clock.millis());
      same(boot.installed() && admin.safetyRevision(false).equals(r.author().binding().revision()));
      if (h.has("APPROVED")) allowed(host.permits(owner, "approve-run"));
      if (h.has("EVALUATING")) allowed(host.permits(owner, "evaluate"));
      if (h.has("ACCEPTED")) allowed(host.permits(owner, "accept"));
    }

    void current() {
      allowed(!h.has("STOPPED"));
      live();
      var r = request();
      same(admin.safetyRevision(true).equals(r.host().author().binding().revision()));
      local.checkActor(r.host().author());
      if (r.from() != null) {
        var f = r.from();
        same(
            candidate(new FindingOrigin(f.request(), f.revision(), f.result(), f.finding().id()))
                .equals(f));
      }
      if (h.has("PLANNED")) {
        same(plan().selection().equals(Selection.decide(r.host())));
        if (h.has("EVALUATING")) local.checkActor(plan().selection().evaluator());
      }
      if (h.has("PROPOSED")) verifyAttempt("RUNNING", "PROPOSED");
      if (h.has("ASSESSED")) verifyAttempt("EVALUATING", "ASSESSED");
    }

    void verifyAttempt(String start, String end) {
      var result = h.event(end).as(LocalAttempt.Result.class);
      local.verify(owner, h.event(start).turn(), result);
      var actor =
          start.equals("RUNNING") ? request().host().author() : plan().selection().evaluator();
      capable(result.sample().model().equals(actor.binding().model()));
    }

    ManagedGit git() {
      return new ManagedGit(request().host(), this::live);
    }

    WorkArea area(ManagedGit git) {
      return new WorkArea(git, plan().base(), plan().area(), this::live);
    }

    Object dispatch(List<String> args) {
      if (op.equals("status")) {
        check(args.isEmpty(), 2);
        var data = summary();
        try {
          current();
          if (h.has("PATCHED")) {
            var g = git();
            g.locked(() -> {
              area(g).verify(patch());
              if (h.has("MERGED")) g.published(intent("MERGE"));
              else if (h.has("COMMITTED")) g.published(intent("COMMIT"));
              else g.refs(plan().base().oid(), plan().base().oid());
              return null;
            });
          }
          data.put("current", "MATCHED");
        } catch (RuntimeException held) {
          data.put("current", "HELD");
        }
        return data;
      }
      if (op.equals("reconcile")) return reconcile(args);
      current();
      var g = git();
      return g.locked(() -> {
        switch (op) {
          case "plan" -> {
            check(args.isEmpty(), 2);
            h.expect("REQUESTED");
            var r = request();
            var base = g.inspect();
            if (r.from() != null)
              same(
                  r.from().finding().path().equals("note.txt")
                      && r.from().baseline().equals(base.baseline()));
            String input =
                json(
                    Map.of(
                        "spec",
                        r.spec(),
                        "path",
                        "note.txt",
                        "text",
                        base.text(),
                        "sha256",
                        base.baseline(),
                        "output",
                        "result.edits: one {path,expectedSha256,replacement}"));
            check(input.length() <= 3900, 2);
            var p =
                new Plan(
                    id,
                    revision,
                    h.previous(),
                    base,
                    hash(id, revision, base),
                    "other paths,tools,commands,git,external",
                    input,
                    Selection.decide(r.host()),
                    "1 author + 1 independent Local reservation; no retry",
                    "single existing text replacement");
            live();
            append("PLANNED", p);
          }
          case "approve-run" -> {
            h.expect("PLANNED");
            same(args.equals(List.of(hash(plan()))) && g.inspect().equals(plan().base()));
            live();
            append("APPROVED", decision(hash(plan())));
          }
          case "diff" -> {
            check(args.isEmpty(), 2);
            area(g).verify(patch());
            var out = summary();
            out.put("diff", patch().diff());
            return out;
          }
          case "accept", "reject" -> {
            h.expect("EVALUATED");
            same(args.equals(List.of(artifactId(), hash(assessment()))));
            checkArtifact(g);
            g.refs(plan().base().oid(), plan().base().oid());
            if (op.equals("accept")) allowed(assessment().passed());
            live();
            append(op.equals("accept") ? "ACCEPTED" : "REJECTED", decision(hash(args)));
          }
          default -> throw new Failure(2);
        }
        return summary();
      });
    }

    void checkArtifact(ManagedGit g) throws java.io.IOException {
      var a = artifact();
      same(
          a.patch().equals(patch())
              && "VERIFIED_CHECKS".equals(a.tests().status())
              && a.tests().patch().equals(hash(patch()))
              && a.plan().equals(hash(plan()))
              && a.author().equals(h.event("PROPOSED").as(LocalAttempt.Result.class)));
      area(g).verify(patch());
      if (h.has("EVALUATED")) {
        var result = h.event("ASSESSED").as(LocalAttempt.Result.class);
        same(
            !a.author().sample().child().equals(result.sample().child())
                && assessment()
                    .equals(
                        Assessment.assess(
                            request().spec(), artifactId(), result, plan().selection())));
      }
    }

    Map<String, Object> summary() {
      var data = new LinkedHashMap<String, Object>();
      data.put("id", id);
      data.put("revision", revision);
      data.put("state", h.last().state());
      if (h.has("PLANNED")) {
        data.put("plan", hash(plan()));
        data.put("base", plan().base().oid());
        data.put("selection", plan().selection());
        data.put("spec", request().spec());
        data.put("manifest", Map.of("note.txt", plan().base().baseline()));
      }
      if (h.has("APPROVED")) data.put("approval", h.event("APPROVED").image());
      for (String start : List.of("RUNNING", "EVALUATING"))
        if (h.has(start)) data.put(start, local.usage(h.event(start).turn()));
      if (h.has("PATCHED")) data.put("patch", hash(patch()));
      if (h.has("TESTED")) data.put("artifact", artifactId());
      if (h.has("EVALUATED")) {
        data.put("evaluation", hash(assessment()));
        data.put("assessment", assessment());
      }
      for (String kind : List.of("COMMIT", "MERGE")) {
        if (h.has(kind + "_CLAIMED")) data.put("claim", intent(kind).operation());
        if (h.has(kind.equals("MERGE") ? "MERGED" : "COMMITTED"))
          data.put(kind.equals("MERGE") ? "merge" : "commit", intent(kind).oid());
      }
      return data;
    }

    void start(String state, Object value) {
      var t = Turn.issue(owner, id, revision, state, hash(h.previous(), value));
      h = history.append(owner, h, state, value, t);
    }

    Object run(List<String> args) {
      var work =
          fenced(() -> {
            h.expect("APPROVED");
            same(args.equals(List.of(h.last().image())));
            current();
            var g = git();
            return g.locked(() -> {
              same(g.inspect().equals(plan().base()));
              append("ALLOCATING", plan().area());
              var w = area(g);
              var area = w.allocate();
              live();
              append("ALLOCATED", area);
              start("RUNNING", hash(plan().input(), args));
              return area;
            });
          });
      probe.accept("RUNNING");
      var result =
          local.execute(
              owner, h.last().turn(), request().host().author(), plan().input(), this::live);
      return fenced(() -> {
        current();
        append("PROPOSED", result);
        current();
        var proposal = ImplementationProposal.parse(result.body());
        var g = git();
        return g.locked(() -> {
          append("APPLYING", proposal);
          var changed = area(g).apply(work, proposal);
          current();
          append("PATCHED", changed);
          return summary();
        });
      });
    }

    Object test(List<String> args) {
      var g =
          fenced(() -> {
            h.expect("PATCHED");
            current();
            same(args.equals(List.of(hash(patch()))));
            append(
                "TESTING",
                List.of(request().host().recipe(), request().host().environment(), args));
            return git();
          });
      probe.accept("TESTING");
      var tests =
          g.locked(() -> {
            g.refs(plan().base().oid(), plan().base().oid());
            return area(g).test(patch());
          });
      return fenced(() -> {
        current();
        return g.locked(() -> {
          area(g).verify(patch());
          if (!"VERIFIED_CHECKS".equals(tests.status())) {
            append("TEST_FAILED", tests);
            throw new Failure(1);
          }
          var a =
              new Artifact(
                  id,
                  revision,
                  hash(plan()),
                  plan().base(),
                  h.event("PROPOSED").as(LocalAttempt.Result.class),
                  patch(),
                  tests);
          live();
          append("TESTED", a);
          return summary();
        });
      });
    }

    Object evaluate(List<String> args) {
      var e =
          fenced(() -> {
            current();
            same(args.equals(List.of(artifactId())));
            if (h.has("EVALUATED")) return null;
            h.expect("TESTED");
            var choice = plan().selection();
            local.checkActor(choice.evaluator());
            var g = git();
            return g.locked(() -> {
              checkArtifact(g);
              g.refs(plan().base().oid(), plan().base().oid());
              var input =
                  json(
                      Map.of(
                          "artifact",
                          artifactId(),
                          "spec",
                          request().spec(),
                          "diff",
                          patch().diff(),
                          "test",
                          artifact().tests().status(),
                          "output",
                          "result: {artifact,criteria:[{criterion,verdict: VERIFIED|FAILED|NOT_VERIFIED,reason,missing:[]}]}"));
              check(input.length() <= 3900, 2);
              live();
              append("EVALUATION_APPROVED", decision(hash(artifactId(), input, choice)));
              var job = new Evaluation(artifactId(), input, choice, h.previous());
              start("EVALUATING", job);
              return job;
            });
          });
      if (e == null) return summary();
      probe.accept("EVALUATING");
      var result =
          local.execute(owner, h.last().turn(), e.selection().evaluator(), e.input(), this::live);
      return fenced(() -> {
        current();
        append("ASSESSED", result);
        current();
        var g = git();
        return g.locked(() -> {
          checkArtifact(g);
          same(!artifact().author().sample().child().equals(result.sample().child()));
          var report = Assessment.assess(request().spec(), artifactId(), result, e.selection());
          live();
          append("EVALUATED", report);
          return summary();
        });
      });
    }

    Object cancel(List<String> args) {
      check(args.isEmpty(), 2);
      var turn =
          fenced(() -> {
            var last = h.last();
            if (last.state().equals("STOPPED")) return null;
            append("STOPPED", decision(last.image()));
            return last.turn().root() != null ? last.turn() : null;
          });
      if (turn != null)
        boot.stopBeforeOpen(
            owner.projectId(),
            owner.conversationId(),
            turn.parent(),
            turn.slot(),
            turn.authority());
      return summary();
    }

    ManagedGit.Intent intent(String kind) {
      return h.event(kind + "_CLAIMED").as(ManagedGit.Intent.class);
    }

    Object publish(List<String> args) {
      boolean merge = op.equals("merge");
      String kind = merge ? "MERGE" : "COMMIT";
      var intent =
          fenced(() -> {
            current();
            h.expect(merge ? "COMMITTED" : "ACCEPTED");
            String base = plan().base().oid();
            String source = merge ? intent("COMMIT").oid() : base;
            same(
                args.equals(
                    merge
                        ? List.of(source, ManagedGit.SOURCE, ManagedGit.TARGET, base)
                        : List.of(artifactId(), ManagedGit.SOURCE, base)));
            var g = git();
            return g.locked(() -> {
              checkArtifact(g);
              allowed(assessment().passed());
              if (merge) g.published(intent("COMMIT"));
              var human =
                  decision(
                      hash(args, artifactId(), hash(assessment()), request().host().protection()));
              var claim = g.prepare(merge, artifactId(), source, base, patch().tree(), hash(human));
              live();
              append(kind + "_APPROVED", human);
              append(kind + "_CLAIMED", claim);
              return claim;
            });
          });
      probe.accept(kind + "_CLAIMED");
      fenced(() -> {
        current();
        var g = git();
        return g.locked(() -> {
          checkArtifact(g);
          g.write(intent, patch().text());
          append(kind + "_OBJECT", intent.oid());
          return null;
        });
      });
      probe.accept(kind + "_OBJECT");
      fenced(() -> {
        current();
        var g = git();
        return g.locked(() -> {
          checkArtifact(g);
          g.publish(intent);
          boot.implementationWitness(intent.operation(), 1, hash("published", intent), true);
          return null;
        });
      });
      probe.accept(kind + "_PUBLISHED");
      return fenced(() -> reconcile(List.of(intent.operation())));
    }

    Object reconcile(List<String> args) {
      String kind = h.has("MERGE_CLAIMED") ? "MERGE" : "COMMIT";
      var intent = intent(kind);
      same(
          args.equals(List.of(intent.operation()))
              && h.has(kind + "_OBJECT")
              && intent.artifact().equals(artifactId()));
      boot.implementationWitness(intent.operation(), 1, hash("published", intent), false);
      var r = request().host();
      allowed(r.equals(host.current(owner)));
      var g = new ManagedGit(r, () -> {});
      return g.locked(() -> {
        local.verify(
            owner, h.event("RUNNING").turn(), h.event("PROPOSED").as(LocalAttempt.Result.class));
        local.verify(
            owner, h.event("EVALUATING").turn(), h.event("ASSESSED").as(LocalAttempt.Result.class));
        checkArtifact(g);
        g.published(intent);
        String end = kind.equals("MERGE") ? "MERGED" : "COMMITTED";
        if (!h.has(end)) append(end, intent.operation());
        return summary();
      });
    }
  }
}
