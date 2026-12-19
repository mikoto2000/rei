package dev.mikoto2000.rei.implementation;

import static dev.mikoto2000.rei.implementation.Evidence.Failure;
import static dev.mikoto2000.rei.implementation.Evidence.allowed;
import static dev.mikoto2000.rei.implementation.Evidence.check;
import static dev.mikoto2000.rei.implementation.Evidence.valid;

import dev.mikoto2000.rei.implementation.ImplementationHost.Actor;
import dev.mikoto2000.rei.implementation.ImplementationHost.Registration;
import java.util.ArrayList;
import java.util.List;

/** Order is the administrator's immutable priority and then ASCII agent id. */
record Selection(
    String catalog, String common, List<Decision> candidates, Actor chosen, String reason) {
  record Decision(Actor actor, String relationship, String effective, String exclusion) {}

  private static final List<String> RULES = List.of("allowed", "preferred", "required");

  private static int level(String rule, String floor) {
    check(floor != null && RULES.contains(floor), 2);
    int minimum = RULES.indexOf(floor);
    if (rule == null) return Math.max(1, minimum);
    check(RULES.indexOf(rule) >= minimum, 2);
    return RULES.indexOf(rule);
  }

  static boolean verified(Actor a) {
    var b = a.binding();
    return a.permitted()
        && a.freshReadOnly()
        && valid(a.subject())
        && valid(a.controller())
        && valid(a.runtime())
        && valid(a.destination())
        && valid(a.accountGeneration())
        && valid(a.funding())
        && valid(a.certificate())
        && valid(b.agent())
        && valid(b.profile())
        && valid(b.role())
        && valid(b.policy())
        && b.model() != null
        && !b.model().isBlank()
        && b.fingerprint() != null
        && !b.fingerprint().isBlank();
  }

  static Selection decide(Registration r) {
    var author = r.author();
    allowed(verified(author));
    int common = level(r.rule(), r.floor());
    var decisions = new ArrayList<Decision>();
    Actor chosen = null;
    boolean distinct = false;
    for (var a : r.evaluators()) {
      var b = a.binding();
      int effective = Math.max(common, level(b.evaluationRule(), r.floor()));
      String relation = relation(author, a);
      String exclusion = "";
      if (!verified(a)
          || a.subject().equals(author.subject())
          || a.controller().equals(author.controller())
          || b.role().equals(author.binding().role())
          || b.profile().equals(author.binding().profile())
          || b.agent().equals(author.binding().agent())) exclusion = "INDEPENDENCE_OR_PERMISSION";
      else if (effective == 2 && !"DISTINCT".equals(relation)) exclusion = "DISTINCT_UNPROVEN";
      else if (chosen == null || common == 1 && !distinct && relation.equals("DISTINCT")) {
        chosen = a;
        distinct = relation.equals("DISTINCT");
      }
      decisions.add(new Decision(a, relation, RULES.get(effective), exclusion));
    }
    return new Selection(
        r.catalog(),
        RULES.get(common),
        List.copyOf(decisions),
        chosen,
        chosen == null
            ? "HELD"
            : common == 1 ? (distinct ? "DISTINCT_FIRST" : "NO_ELIGIBLE_DISTINCT") : "PRIORITY");
  }

  private static String relation(Actor a, Actor b) {
    if (a.binding().model().equals(b.binding().model())
        || java.util.Objects.equals(a.runtime(), b.runtime())
        || java.util.Objects.equals(a.binding().fingerprint(), b.binding().fingerprint()))
      return "SAME";
    if (!valid(a.lineage()) || !valid(b.lineage())) return "UNKNOWN";
    return a.lineage().equals(b.lineage()) ? "SAME" : "DISTINCT";
  }

  Actor evaluator() {
    if (chosen == null)
      throw new Failure(
          candidates.stream().anyMatch(c -> c.exclusion().equals("DISTINCT_UNPROVEN")) ? 4 : 3);
    return chosen;
  }
}
