package dev.mikoto2000.rei.implementation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.mikoto2000.rei.implementation.ImplementationHost.Actor;
import dev.mikoto2000.rei.implementation.ImplementationHost.Registration;
import dev.mikoto2000.rei.subagent.delegation.DelegationAdministration.ImplementationBinding;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SelectionTest {
  private Actor candidate(String name, String lineage, String rule, int order) {
    var b =
        new ImplementationBinding(
            name, "registered", name, name, "policy", rule, name, "connection-" + name);
    return new Actor(
        b, name, name, name, lineage, "local", "gen", "pool", "version", order, true, true);
  }

  private Registration registration(String rule, String floor, Actor... actors) {
    return new Registration(
        "project",
        "session",
        "root",
        1,
        10,
        "repo",
        "id",
        "git",
        "gitHash",
        "protected",
        "proof",
        true,
        true,
        false,
        "literal-v1",
        "env",
        "after",
        floor,
        rule,
        "edition",
        candidate("writer", "base", null, 0),
        List.of(actors));
  }

  @ParameterizedTest
  @ValueSource(strings = {"allowed", "preferred", "required"})
  void catalogOrderCannotChangeChoice(String rule) {
    var same = candidate("alias", "base", rule, 1);
    var other = candidate("other", "second", rule, 2);
    var unknown = candidate("opaque", null, rule, 1);
    var first = Selection.decide(registration(rule, "allowed", same, unknown, other));
    assertThat(first)
        .isEqualTo(Selection.decide(registration(rule, "allowed", unknown, other, same)));
    assertThat(first.evaluator()).isEqualTo(rule.equals("allowed") ? same : other);
    assertThat(first.candidates())
        .extracting(Selection.Decision::relationship)
        .containsExactly("SAME", "UNKNOWN", "DISTINCT");
    for (var actor : List.of(unknown, same)) {
      var single = Selection.decide(registration(rule, "allowed", actor));
      if (rule.equals("required"))
        assertThatThrownBy(single::evaluator)
            .isInstanceOfSatisfying(Evidence.Failure.class, f -> assertThat(f.code).isEqualTo(4));
      else assertThat(single.evaluator()).isEqualTo(actor);
    }
  }

  @Test
  void omissionAndCandidateCanOnlyStrengthenFloor() {
    var alias = candidate("alias", "base", null, 0);
    assertThat(Selection.decide(registration(null, "required", alias)).chosen()).isNull();
    assertThat(Selection.decide(registration(null, "allowed", alias)).reason())
        .isEqualTo("NO_ELIGIBLE_DISTINCT");
    assertThatThrownBy(() -> Selection.decide(registration("allowed", "required", alias)))
        .isInstanceOfSatisfying(Evidence.Failure.class, f -> assertThat(f.code).isEqualTo(2));
    assertThat(
            Selection.decide(
                    registration("allowed", "allowed", candidate("judge", "base", "required", 0)))
                .chosen())
        .isNull();
  }

  @Test
  void sameSubjectControllerRoleOrWriteAccessAreNeverIndependent() {
    var a = candidate("alias", "distinct", "allowed", 1);
    for (var unsafe :
        List.of(
            new Actor(
                a.binding(),
                "writer",
                "new",
                "runtime",
                "other",
                "local",
                "gen",
                "pool",
                "version",
                1,
                true,
                true),
            new Actor(
                a.binding(),
                "new",
                "writer",
                "runtime",
                "other",
                "local",
                "gen",
                "pool",
                "version",
                1,
                true,
                true),
            new Actor(
                a.binding(),
                "new",
                "new",
                "runtime",
                "other",
                "local",
                "gen",
                "pool",
                "version",
                1,
                false,
                true),
            new Actor(
                a.binding(),
                "new",
                "new",
                "runtime",
                "other",
                "local",
                "gen",
                "pool",
                "version",
                1,
                true,
                false),
            candidate("writer", "another", "allowed", 1))) {
      var choice = Selection.decide(registration("allowed", "allowed", unsafe));
      assertThat(choice.candidates().getFirst().exclusion())
          .isEqualTo("INDEPENDENCE_OR_PERMISSION");
      assertThatThrownBy(choice::evaluator)
          .isInstanceOfSatisfying(Evidence.Failure.class, f -> assertThat(f.code).isEqualTo(3));
    }
  }
}
