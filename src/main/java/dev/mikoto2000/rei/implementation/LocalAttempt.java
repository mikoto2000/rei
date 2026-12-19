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
              SELECT child,local_calls,local_reserved,local_tokens,local_unknown FROM delegation_parent_admissions
              WHERE root=? AND path='implementation' AND attempt IS NULL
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

  Result execute(ReadingRun run, Turn turn, Actor actor, String input, Runnable active) {
    checkActor(actor);
    String agent = actor.binding().agent();
    var call =
        new ParentCommands.Call(
            "implementation",
            "delegateTask",
            json(Map.of("agent", agent, "task", input, "backendId", "rei-local")));
    var root =
        boot.open(
            run.projectId(),
            run.conversationId(),
            turn.parent(),
            turn.slot(),
            turn.authority(),
            active);
    var saved = new AtomicReference<Sample>();
    var proof = new AtomicReference<String>();
    try {
      same(root.root().equals(turn.root()));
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
          });
    } finally {
      root.stop();
    }
    Result result = new Result(saved.get(), proof.get(), usage(turn));
    verify(run, turn, result);
    return result;
  }
}
