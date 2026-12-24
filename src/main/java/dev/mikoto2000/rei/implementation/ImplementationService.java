package dev.mikoto2000.rei.implementation;

import static dev.mikoto2000.rei.implementation.Evidence.Failure;
import static dev.mikoto2000.rei.implementation.Evidence.allowed;
import static dev.mikoto2000.rei.implementation.Evidence.capable;
import static dev.mikoto2000.rei.implementation.Evidence.check;
import static dev.mikoto2000.rei.implementation.Evidence.hash;
import static dev.mikoto2000.rei.implementation.Evidence.json;
import static dev.mikoto2000.rei.implementation.Evidence.parse;
import static dev.mikoto2000.rei.implementation.Evidence.same;
import static dev.mikoto2000.rei.implementation.Evidence.valid;

import dev.mikoto2000.rei.externalagent.ImplementationProposal;
import dev.mikoto2000.rei.externalagent.ImplementationRequestRepository;
import dev.mikoto2000.rei.externalagent.ImplementationSpecification;
import dev.mikoto2000.rei.externalagent.ImplementationSpecificationValidator;
import dev.mikoto2000.rei.fixedreview.ReviewService;
import dev.mikoto2000.rei.implementation.ImplementationHistory.History;
import dev.mikoto2000.rei.implementation.ImplementationHistory.Turn;
import dev.mikoto2000.rei.implementation.ImplementationHost.Registration;
import dev.mikoto2000.rei.storage.ImplementationLifetime.State;
import dev.mikoto2000.rei.storage.ImplementationLifetime.StopStage;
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
  java.util.function.LongSupplier ticks = System::nanoTime;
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

  record Predecessor(
      int revision, String decision, String receipt, String specification, String repository) {}

  record Request(
      String delivery,
      String origin,
      ImplementationSpecification spec,
      String canonical,
      Registration host,
      ReviewService.ImplementationCandidate from,
      Predecessor previous) {}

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
      String expected,
      @com.fasterxml.jackson.annotation.JsonInclude(
              com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
          dev.mikoto2000.rei.delegationplan.PlanShellExecution.ReviewTicket proposal) {}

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
    capable(host != null);
    check(revision > 0 && revision <= 24, 2);
    if (Set.of("status", "cancel", "reconcile").contains(op)) allowed(host.permits(owner, op));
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
    private int latest;

    Session(ReadingRun owner, String id, int revision, String op) {
      this.owner = owner;
      this.id = id;
      this.revision = revision;
      this.op = op;
    }

    <T> T fenced(Supplier<T> operation) {
      return boot.reviewFence(() -> {
        var saved = history.load(owner, id);
        latest = saved.rev();
        same(
            (latest == revision || op.equals("status") && revision < latest)
                && (h == null || saved.previous().equals(h.previous())));
        h = latest == revision ? saved : saved.through(revision);
        if (!host.permits(owner, op)) {
          if (!Set.of("status", "reconcile").contains(op)) throw revoke();
          throw new Failure(3);
        }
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
      if (h.rev() == revision) live();
      else allowed(host.permits(owner, op));
      var reg = host.current(owner);
      capable(reg != null);
      reg.verify(owner, history.clock.millis());
      var git = new ManagedGit(reg, () -> {});
      check(args.getFirst().length() <= 32768, 2);
      var input = parse(args.getFirst(), ImplementationSpecification.class);
      var spec =
          git.locked(() -> {
            ManagedGit.identity(git.seed, true);
            ManagedGit.read(git.seed.resolve("note.txt"));
            try {
              return ImplementationSpecificationValidator.fixedSpecification(git.seed, input);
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
      same(revision == h.rev() || revision == h.rev() + 1);
      Predecessor prior = null;
      if (revision > 1) {
        var previous = h.through(revision - 1);
        var last = previous.event("REQUESTED").as(Request.class);
        prior =
            new Predecessor(
                previous.rev(),
                previous.last().state(),
                previous.previous(),
                last.canonical(),
                last.host().identity());
      }
      var r =
          new Request(
              delivery, owner.runId(), spec.specification(), spec.sha256(), reg, from, prior);
      if (h.rev() == revision) {
        same(h.event("REQUESTED").body().equals(json(r)));
        return summary();
      }
      if (h.rev() > 0) allowed(!stopped());
      same(
          revision == h.rev() + 1
              && (h.rev() == 0
                  || Set.of("REQUESTED", "PLANNED", "APPROVED", "REJECTED", "TEST_FAILED")
                      .contains(h.last().state())));
      if (revision > 1) {
        for (var entry : h.events()) {
          if (!entry.state().equals("REQUESTED")) continue;
          var old = entry.as(Request.class).host();
          same(
              reg.epoch() > old.epoch()
                  && !reg.repo().equals(old.repo())
                  && !reg.identity().equals(old.identity()));
        }
        preservePrevious();
        git.locked(git::inspect);
      }
      long issued = history.clock.millis();
      long tick = ticks.getAsLong();
      allowed(issued < reg.expires());
      append("REQUESTED", r);
      boot.beginImplementation(generation(), h.previous(), issued, reg.expires(), tick);
      return summary();
    }

    String generation() {
      return generation(revision);
    }

    String generation(int number) {
      return hash(
          "implementation-generation/v1",
          owner.projectId(),
          owner.conversationId(),
          "local-shell",
          id,
          number);
    }

    boolean stopped() {
      String key = generation(h.rev());
      return h.has("STOPPED")
          || boot.implementationCancelled(key, false)
          || boot.implementationCancelled(hash(key, "confirmed"), false)
          || boot.implementationStopStage(key, StopStage.OPEN) != StopStage.OPEN;
    }

    private State lifetime(boolean authorized) {
      return boot.implementationLifetime()
          .observe(
              generation(),
              h.event("REQUESTED").image(),
              request().host().expires(),
              history.clock,
              ticks,
              authorized);
    }

    private Failure revoke() {
      lifetime(false);
      return new Failure(3);
    }

    void observe(boolean authorized) {
      var state = lifetime(authorized);
      allowed(authorized && state != State.EXPIRED);
      same(state == State.CURRENT);
    }

    void live() {
      var r = request().host();
      history.live(id, h.seq());
      allowed(!stopped());
      boolean permitted =
          host.permits(owner, op)
              && host.permits(owner, "request")
              && r.equals(host.current(owner))
              && r.projectRoot().equals(owner.projectRoot().toString())
              && boot.installed()
              && (!h.has("APPROVED") || host.permits(owner, "approve-run"))
              && (!h.has("ALLOCATING") || host.permits(owner, "run"))
              && (!h.has("TESTING") || host.permits(owner, "test"))
              && (!h.has("COMMIT_APPROVED") || host.permits(owner, "commit"))
              && (!h.has("MERGE_APPROVED") || host.permits(owner, "merge"))
              && (!h.has("EVALUATING") || host.permits(owner, "evaluate"))
              && (!h.has("ACCEPTED") || host.permits(owner, "accept"));
      observe(permitted && admin.safetyRevision(false).equals(r.author().binding().revision()));
      checkBinding(r.author());
      if (h.has("EVALUATING")) checkBinding(plan().selection().evaluator());
    }

    private dev.mikoto2000.rei.delegationplan.PlanShellExecution.ProposalIdentity proposalIdentity(
        ImplementationHost.Actor actor) {
      var id =
          host.proposalHost()
              .proposalIdentity(owner, actor.binding().agent(), actor.binding().profile());
      allowed(
          Selection.verified(actor)
              && actor.equals(
                  ImplementationHost.proposalAuthor(
                      id,
                      admin.safetyRevision(false),
                      actor.subject(),
                      actor.controller(),
                      actor.lineage())));
      return id;
    }

    void checkBinding(ImplementationHost.Actor actor) {
      try {
        if (host.proposalHost() != null && actor.equals(request().host().author()))
          proposalIdentity(actor);
        else local.checkActor(actor);
      } catch (RuntimeException lost) {
        throw revoke();
      }
    }

    // Read-only custody check. An earlier decision never supplies authority to the successor.
    private void preservePrevious() {
      for (int n = 1; n < revision; n++) {
        var earlier = new Session(owner, id, n, "status");
        earlier.h = h.through(n);
        if (!earlier.h.has("ALLOCATING")) continue;
        earlier.ownerWitness(false);
        var old = earlier.request().host();
        var repo =
            new ManagedGit(
                old,
                () -> {
                  throw new Failure(6);
                });
        try {
          same(ManagedGit.identity(repo.repo, true).equals(old.identity()));
          earlier.area(repo).verify(earlier.patch());
        } catch (java.io.IOException lost) {
          throw new Failure(6);
        }
        earlier.verifyAttempt("RUNNING", "PROPOSED");
        if (earlier.h.has("ASSESSED")) earlier.verifyAttempt("EVALUATING", "ASSESSED");
      }
    }

    private Runnable originGuard;

    private void requireOrigin() {
      var f = request().from();
      if (f != null) {
        same(
            candidate(new FindingOrigin(f.request(), f.revision(), f.result(), f.finding().id()))
                .equals(f));
        originGuard = reviews.implementationGuard(boot, owner, f);
      }
    }

    // Invoked under ParentBoot's issuance fence, including after the claim and before handoff.
    private void issuing() {
      live();
      if (request().from() != null) java.util.Objects.requireNonNull(originGuard).run();
      if (h.has("PROPOSED") && plan().proposal() != null) verifyAttempt("RUNNING", "PROPOSED");
    }

    void current() {
      allowed(!stopped());
      live();
      preservePrevious();
      var r = request();
      String config;
      try {
        config = admin.safetyRevision(true);
      } catch (RuntimeException invalid) {
        throw revoke();
      }
      observe(config.equals(r.host().author().binding().revision()));
      requireOrigin();
      if (h.has("PLANNED")) {
        same(plan().selection().equals(Selection.decide(r.host())));
      }
      if (h.has("ALLOCATING")) ownerWitness(false);
      if (h.has("COMMITTED")) publication("COMMIT");
      if (h.has("MERGED")) publication("MERGE");
      if (h.has("PROPOSED")) verifyAttempt("RUNNING", "PROPOSED");
      if (h.has("ASSESSED")) verifyAttempt("EVALUATING", "ASSESSED");
    }

    private void ownerWitness(boolean create) {
      // No release in F. Losing the entire worktree is not a fresh permit to reuse the refs.
      boot.implementationWitness(
          hash("synthetic-repo/v1", request().host().repo()),
          1,
          hash(request().host().identity(), h.event("ALLOCATING").image()),
          create);
    }

    private void publication(String kind) {
      var prior = intent(kind);
      boot.implementationWitness(prior.operation(), 1, hash("published", prior), false);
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
        if (latest > revision) {
          data.put("successor", revision + 1);
          data.put("latestRevision", latest);
          data.put("current", data.containsKey("usageEvidence") ? "HELD" : "HISTORICAL");
          return data;
        }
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
          data.put(
              "current",
              data.containsKey("outcome") || "HELD".equals(data.get("checks"))
                  ? "HELD"
                  : "MATCHED");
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
                  (r.from().finding().path().equals("note.txt")
                          || r.spec().references().stream()
                              .anyMatch(reference ->
                                  reference.sourceType().equals("CODE_FACT")
                                      && reference.locator().equals(r.from().finding().path())
                                      && reference.excerpt().equals(base.baseline())))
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
            var gateway = host.proposalHost();
            if (gateway != null) capable(r.from() != null && revision == 1);
            var ticket =
                gateway == null
                    ? null
                    : gateway.planProposal(
                        owner,
                        proposalIdentity(r.host().author()),
                        Turn.slot(id, revision, "RUNNING"),
                        input,
                        r.from().finding().path(),
                        base.baseline());
            var p =
                new Plan(
                    id,
                    revision,
                    h.previous(),
                    base,
                    hash(id, revision, base),
                    ticket == null
                        ? "other paths,tools,commands,git,external"
                        : "other paths,tools,commands,git,any other disclosure",
                    input,
                    Selection.decide(r.host()),
                    ticket == null
                        ? "1 author + 1 independent Local reservation; no retry"
                        : "1 approved Copilot proposal + 1 independent Local reservation, provider usage unknown, no retry",
                    "single existing text replacement",
                    ticket);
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
                            request().spec(),
                            a,
                            request().host().requiredText(),
                            result,
                            plan().selection())));
      }
    }

    Map<String, Object> summary() {
      var data = new LinkedHashMap<String, Object>();
      data.put("id", id);
      data.put("revision", revision);
      if (request().previous() != null) data.put("previous", request().previous());
      data.put("state", h.last().state());
      data.put("scope", "SYNTHETIC_LOCAL_ONLY");
      data.put("deployment", "NOT READY");
      data.put("legacyParity", "PARTIAL");
      data.put("retirement", "HOLD");
      data.put("legacy", List.of("requestCodexImplementation", "Codex", "Claude Code"));
      data.put("stopped", stopped());
      if (stopped()) {
        data.put(
            "stop",
            boot.implementationCancelled(generation(), false)
                    && boot.implementationCancelled(hash(generation(), "confirmed"), false)
                ? "CONFIRMED"
                : "REQUESTED");
        data.put("executionStop", "UNCONFIRMED");
      }
      data.put("accepted", h.has("ACCEPTED"));
      data.put("rejected", h.has("REJECTED"));
      data.put(
          "decisionHistory",
          h.events().stream()
              .filter(e -> e.rev() == revision)
              .map(ImplementationHistory.Event::state)
              .toList());
      if (h.has("TEST_FAILED"))
        data.put("checks", h.event("TEST_FAILED").as(WorkArea.Tests.class).status());
      if (h.has("TESTED")) data.put("checks", artifact().tests().status());
      if (h.has("TESTING") && !h.has("TEST_FAILED") && !h.has("TESTED")) data.put("checks", "HELD");
      if ((h.has("ALLOCATING") && !h.has("ALLOCATED"))
          || (h.has("APPLYING") && !h.has("PATCHED"))
          || (h.has("RUNNING") && !h.has("PROPOSED"))
          || (h.has("EVALUATING") && !h.has("ASSESSED"))
          || (h.has("COMMIT_CLAIMED") && !h.has("COMMITTED"))
          || (h.has("MERGE_CLAIMED") && !h.has("MERGED"))) data.put("outcome", "UNKNOWN");

      if (h.has("PLANNED")) {
        data.put("plan", hash(plan()));
        if (plan().proposal() != null) {
          data.put("scope", "SYNTHETIC_COPILOT_PROPOSAL");
          data.put("proposal", plan().proposal().plan());
        }
        data.put("base", plan().base().oid());
        data.put("author", request().host().author());
        data.put("budget", plan().budget());
        data.put("deadline", request().host().expires());
        data.put("area", plan().area());
        data.put("forbidden", plan().forbidden());
        data.put("repository", request().host().identity());
        data.put("recipe", request().host().recipe());
        data.put("requiredText", request().host().requiredText());
        data.put("environment", request().host().environment());
        data.put("refs", List.of(ManagedGit.SOURCE, ManagedGit.TARGET));
        if (request().from() != null) data.put("review", request().from());
        data.put("selection", plan().selection());
        data.put("spec", request().spec());
        data.put("manifest", Map.of("note.txt", plan().base().baseline()));
      }
      if (h.has("APPROVED")) data.put("approval", h.event("APPROVED").image());
      for (String start : List.of("RUNNING", "EVALUATING")) {
        if (!h.has(start)) continue;
        String end = start.equals("RUNNING") ? "PROPOSED" : "ASSESSED";
        if (op.equals("status") && h.has(end)) {
          data.put(start, h.event(end).as(LocalAttempt.Result.class).usage());
          try {
            verifyAttempt(start, end);
          } catch (RuntimeException drift) {
            data.put("usageEvidence", "HELD");
          }
        } else data.put(start, local.usage(h.event(start).turn()));
      }
      if (h.has("PATCHED")) {
        data.put("patch", hash(patch()));
        data.put("tree", patch().tree());
      }
      if (h.has("TESTED")) data.put("artifact", artifactId());
      if (h.has("PROPOSED"))
        data.put("authorModel", h.event("PROPOSED").as(LocalAttempt.Result.class).sample().model());
      if (h.has("ASSESSED"))
        data.put(
            "evaluatorModel", h.event("ASSESSED").as(LocalAttempt.Result.class).sample().model());
      if (h.has("EVALUATED")) {
        data.put("evaluation", h.event("EVALUATED").valueDigest());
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
            if (h.has("PATCHED") && !h.has("TEST_FAILED")) {
              same(args.equals(List.of(h.event("APPROVED").image())));
              current();
              var existing = git();
              existing.locked(() -> {
                area(existing).verify(patch());
                return null;
              });
              return null;
            }
            h.expect("APPROVED");
            same(args.equals(List.of(h.last().image())));
            current();
            var g = git();
            return g.locked(() -> {
              same(g.inspect().equals(plan().base()));
              append("ALLOCATING", plan().area());
              ownerWitness(true);
              var w = area(g);
              var area = w.allocate();
              live();
              append("ALLOCATED", area);
              start("RUNNING", hash(plan().input(), args));
              return area;
            });
          });
      if (work == null) return summary();
      probe.accept("RUNNING");
      var result =
          plan().proposal() == null
              ? local.execute(
                  owner,
                  h.last().turn(),
                  request().host().author(),
                  plan().input(),
                  this::live,
                  this::issuing)
              : local.propose(
                  owner,
                  h.last().turn(),
                  request().host().author(),
                  plan().input(),
                  this::live,
                  this::issuing,
                  host.proposalHost(),
                  proposalIdentity(request().host().author()),
                  plan().proposal(),
                  plan().base().baseline());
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
            if (h.has("TESTED")) {
              current();
              same(args.equals(List.of(hash(patch()))));
              var existing = git();
              existing.locked(() -> {
                checkArtifact(existing);
                return null;
              });
              return null;
            }
            h.expect("PATCHED");
            current();
            same(args.equals(List.of(hash(patch()))));
            append(
                "TESTING",
                List.of(request().host().recipe(), request().host().environment(), args));
            return git();
          });
      if (g == null) return summary();
      probe.accept("TESTING");
      var tests =
          g.locked(() -> {
            g.refs(plan().base().oid(), plan().base().oid());
            return area(g).test(patch(), host.checks(g));
          });
      return fenced(() -> {
        current();
        return g.locked(() -> {
          area(g).verify(patch());
          g.refs(plan().base().oid(), plan().base().oid());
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
            allowed(args.size() <= 1); // The operator cannot replace the selected evaluator.
            same(args.equals(List.of(artifactId())));
            if (h.has("EVALUATED")) {
              var existing = git();
              existing.locked(() -> {
                checkArtifact(existing);
                return null;
              });
              return null;
            }
            h.expect("TESTED");
            var choice = plan().selection();
            checkBinding(choice.evaluator());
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
                          Map.of(
                              "status",
                              artifact().tests().status(),
                              "digest",
                              artifact().tests().digest(),
                              "recipe",
                              artifact().tests().recipe(),
                              "requiredText",
                              request().host().requiredText()),
                          "criterionDigests",
                          request().spec().acceptanceCriteria().stream()
                              .map(c -> List.of(c.id(), Evidence.sha(c.description())))
                              .toList(),
                          "version",
                          patch().post(),
                          "output",
                          "result: {artifact,criteria:[{criterion,criterionDigest,quote,verdict: VERIFIED|FAILED|NOT_VERIFIED,reason,missing:[]}]}. Quote one exact unique added diff line including +. Report missing evidence; literal-v1 only checks contains <requiredText>."));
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
          local.execute(
              owner,
              h.last().turn(),
              e.selection().evaluator(),
              e.input(),
              this::live,
              this::issuing);
      return fenced(() -> {
        current();
        append("ASSESSED", result);
        current();
        var g = git();
        return g.locked(() -> {
          checkArtifact(g);
          same(!artifact().author().sample().child().equals(result.sample().child()));
          var report =
              Assessment.assess(
                  request().spec(),
                  artifact(),
                  request().host().requiredText(),
                  result,
                  e.selection());
          live();
          append("EVALUATED", report);
          return summary();
        });
      });
    }

    Object cancel(List<String> args) {
      check(args.isEmpty(), 2);
      var result = new LinkedHashMap<String, Object>();
      String key = generation();
      String receipt = hash(key, "confirmed");
      var target =
          boot.reviewFence(() -> {
            allowed(host.permits(owner, "cancel"));
            var scope = history.stopOwner(owner, id, revision);
            boolean durable = scope.recorded();
            try {
              var stage = boot.implementationStopStage(key, StopStage.OPEN);
              durable |= stage != StopStage.OPEN;
              boolean confirmed = boot.implementationCancelled(receipt, false);
              durable |= confirmed;
              if (!boot.implementationCancelled(key, false)) {
                same(!scope.recorded() && !confirmed && stage == StopStage.OPEN);
                boot.implementationCancelled(key, true);
              }
              durable = true;
              same(stage != StopStage.CONFIRMED || confirmed);
              boot.implementationStopStage(key, StopStage.REQUESTED);
            } catch (RuntimeException gap) {
              result.put("current", "HELD");
            }
            result.put("id", id);
            result.put("revision", revision);
            result.put("stop", "REQUESTED");
            result.put("executionStop", "UNCONFIRMED");
            try {
              h = history.load(owner, id);
              if (!h.has("STOPPED")) append("STOPPED", decision(h.previous()));
              durable = true;
              result.put("business", "RECORDED");
            } catch (RuntimeException incomplete) {
              result.put("business", "HELD");
            }
            result.put("stopped", durable);
            return scope;
          });
      // Never hold the installation mutex over child cancellation or model callbacks.
      for (String purpose : List.of("EVALUATING", "RUNNING")) {
        try {
          var slot = Turn.slot(id, revision, purpose);
          boolean closed =
              boot.closeImplementation(owner.projectId(), owner.conversationId(), slot);
          same(closed || !target.slots().contains(slot));
        } catch (RuntimeException unconfirmed) {
          result.put("current", "HELD");
        }
      }
      // Try both parent stops even on media failure, but never acknowledge a volatile intent.
      same(Boolean.TRUE.equals(result.get("stopped")));
      if (!result.containsKey("current")) {
        try {
          probe.accept("STOP_DELIVERED");
          boot.reviewFence(() -> {
            same(boot.implementationCancelled(key, false));
            if (boot.implementationStopStage(key, StopStage.OPEN) == StopStage.CONFIRMED)
              same(boot.implementationCancelled(receipt, false));
            boot.implementationCancelled(receipt, true);
            return boot.implementationStopStage(key, StopStage.CONFIRMED);
          });
          result.put("stop", "CONFIRMED");
        } catch (RuntimeException unconfirmed) {
          result.put("current", "HELD");
        }
      }
      return result;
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
            if (!h.has(merge ? "MERGED" : "COMMITTED")) h.expect(merge ? "COMMITTED" : "ACCEPTED");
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
              if (h.has(merge ? "MERGED" : "COMMITTED")) {
                if (h.has("MERGED")) g.published(intent("MERGE"));
                else g.published(intent("COMMIT"));
                return null;
              }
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
      if (intent == null) return summary();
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
      ownerWitness(false);
      publication(kind);
      if (kind.equals("MERGE")) publication("COMMIT");
      var r = request().host();
      allowed(r.equals(host.current(owner)));
      var g = new ManagedGit(r, () -> {});
      return g.locked(() -> {
        local.verify(
            owner, h.event("RUNNING").turn(), h.event("PROPOSED").as(LocalAttempt.Result.class));
        local.verify(
            owner, h.event("EVALUATING").turn(), h.event("ASSESSED").as(LocalAttempt.Result.class));
        checkArtifact(g);
        if (kind.equals("MERGE")) g.verifyObject(intent("COMMIT"));
        g.published(intent);
        String end = kind.equals("MERGE") ? "MERGED" : "COMMITTED";
        if (!h.has(end)) append(end, intent.operation());
        return summary();
      });
    }
  }
}
