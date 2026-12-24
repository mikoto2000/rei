package dev.mikoto2000.rei.implementation;

import static dev.mikoto2000.rei.implementation.Evidence.allowed;
import static dev.mikoto2000.rei.implementation.Evidence.hash;
import static dev.mikoto2000.rei.implementation.Evidence.json;
import static dev.mikoto2000.rei.implementation.Evidence.parse;
import static dev.mikoto2000.rei.implementation.Evidence.same;

import dev.mikoto2000.rei.implementation.ImplementationHistory.Turn;
import dev.mikoto2000.rei.implementation.ImplementationHost.Actor;
import dev.mikoto2000.rei.storage.ParentBoot;
import dev.mikoto2000.rei.storage.StorageDatabase;
import dev.mikoto2000.rei.subagent.SubAgentRunner;
import dev.mikoto2000.rei.subagent.delegation.DelegationAdministration;
import dev.mikoto2000.rei.subagent.delegation.ScheduledReview;
import dev.mikoto2000.rei.toolcontract.ParentCommands;
import dev.mikoto2000.rei.tooldelivery.ReadingRun;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/** Each purpose has one durable child and at most one local subscription. */
final class LocalAttempt {
  private final ParentBoot boot;
  private final StorageDatabase db;
  private final DelegationAdministration admin;

  LocalAttempt(ParentBoot boot, StorageDatabase db, DelegationAdministration admin) {
    this.boot = boot;
    this.db = db;
    this.admin = admin;
    admin.registerParentAuthority(boot);
  }

  record Sample(String receipt, String child, String response, String model, String payload) {}

  record Usage(String child, int calls, int reserved, Long tokens, boolean unknown) {}

  record Result(Sample sample, String proof, Usage usage) {
    com.fasterxml.jackson.databind.JsonNode body() {
      var envelope = parse(sample.payload(), com.fasterxml.jackson.databind.JsonNode.class);
      same(
          "SUCCESS".equals(envelope.path("status").textValue())
              && envelope.path("result").isObject());
      return envelope.path("result");
    }
  }

  void checkActor(Actor actor) {
    allowed(Selection.verified(actor));
    same(actor.binding().equals(admin.implementationBinding(actor.binding().agent())));
  }

  Usage usage(Turn t) {
    return db.read(c -> {
      try (var q =
          c.prepareStatement(
              """
              SELECT a.child,CASE WHEN a.attempt IS NULL THEN a.local_calls ELSE count(o.id) END,
                 coalesce(s.reserved,a.local_reserved),
                 CASE WHEN a.attempt IS NULL THEN a.local_tokens ELSE cs.observed_tokens END,
                 CASE WHEN a.attempt IS NULL THEN a.local_unknown ELSE 1 END
              FROM delegation_parent_admissions a
              LEFT JOIN delegation_shell_activations s ON s.attempt=a.attempt
              LEFT JOIN delegation_operations o ON o.attempt_id=a.attempt
              LEFT JOIN delegation_copilot_sessions cs ON cs.operation=o.id
              WHERE a.root=? AND a.path='implementation' GROUP BY a.child
              """)) {
        q.setString(1, t.root());
        try (var r = q.executeQuery()) {
          if (!r.next()) return new Usage("", 0, 0, null, true);
          var u =
              new Usage(
                  r.getString(1),
                  r.getInt(2),
                  r.getInt(3),
                  r.getObject(4) == null ? null : r.getLong(4),
                  r.getInt(5) != 0);
          same(!r.next());
          return u;
        }
      }
    });
  }

  void verify(ReadingRun run, Turn t, Result result) {
    same(
        "MATCHED"
                .equals(
                    boot.inspectImplementation(
                        run.projectId(), run.conversationId(), t.root(), result.proof()))
            && result.usage().equals(usage(t))
            && result.sample().child().equals(result.usage().child())
            && result.usage().calls() == 1
            && result.usage().reserved() == 1);
  }

  Result propose(
      ReadingRun run,
      Turn turn,
      Actor actor,
      String input,
      Runnable active,
      Runnable issue,
      dev.mikoto2000.rei.delegationplan.PlanShellExecution gateway,
      dev.mikoto2000.rei.delegationplan.PlanShellExecution.ProposalIdentity identity,
      dev.mikoto2000.rei.delegationplan.PlanShellExecution.ReviewTicket ticket,
      String baseline) {
    return attempt(
        run,
        turn,
        actor,
        input,
        active,
        issue,
        gateway.proposalCall(ticket, identity, input),
        () -> {
          var answer = new AtomicReference<String>();
          gateway.submitProposal(
              run,
              turn.slot(),
              ticket,
              identity,
              input,
              active,
              text -> {
                var payload =
                    parse(text, com.fasterxml.jackson.databind.JsonNode.class).path("subagent");
                var proposal =
                    dev.mikoto2000.rei.externalagent.ImplementationProposal.parse(
                        payload.path("result"));
                same(
                    proposal.edits().size() == 1
                        && proposal.edits().getFirst().path().equals("note.txt")
                        && proposal.edits().getFirst().expectedSha256().equals(baseline));
                answer.set(json(payload));
              });
          return json(List.of(identity.model(), java.util.Objects.requireNonNull(answer.get())));
        });
  }

  Result execute(
      ReadingRun run, Turn turn, Actor actor, String input, Runnable active, Runnable issue) {
    checkActor(actor);
    String agent = actor.binding().agent();
    var call =
        new ParentCommands.Call(
            "implementation",
            "delegateTask",
            json(Map.of("agent", agent, "task", input, "backendId", "rei-local")));
    return attempt(run, turn, actor, input, active, issue, call, null);
  }

  private Result attempt(
      ReadingRun run,
      Turn turn,
      Actor actor,
      String input,
      Runnable active,
      Runnable issue,
      ParentCommands.Call call,
      java.util.function.Supplier<String> external) {
    String agent = actor.binding().agent();
    var root =
        boot.open(
            run.projectId(),
            run.conversationId(),
            turn.parent(),
            turn.slot(),
            turn.authority(),
            issue);
    var saved = new AtomicReference<Sample>();
    var proof = new AtomicReference<String>();
    try {
      same(root.root().equals(turn.root()));
      Runnable project =
          () ->
              root.project(
                  0,
                  p -> {
                    var result = parse(p.value(), String[].class);
                    var sample =
                        new Sample(p.receipt(), p.child(), p.reference(), result[0], result[1]);
                    var digest = hash(turn, actor, input, sample);
                    root.seal(digest);
                    proof.set(digest);
                    saved.set(sample);
                  });
      if (external != null) {
        root.registerProposal(call);
        root.invoke(0, external);
        project.run();
      } else
        SubAgentRunner.withImplementationOwner(
            run,
            turn.parent(),
            parent -> {
              root.registerNodes(List.of(call));
              root.invoke(
                  0,
                  () -> {
                    var budget = ScheduledReview.budget();
                    var result =
                        admin.parentLocal(
                            agent,
                            input,
                            parent,
                            budget,
                            active,
                            root.childCommand(),
                            actor.binding());
                    same(
                        budget.remaining() == 0
                            && result.state().equals("COMPLETED")
                            && "SUCCESS".equals(result.resultStatus()));
                    return json(List.of(result.observedModel(), result.output()));
                  });
              project.run();
            });
    } finally {
      root.stop();
    }
    Result result = new Result(saved.get(), proof.get(), usage(turn));
    verify(run, turn, result);
    return result;
  }
}
