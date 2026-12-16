package dev.mikoto2000.rei.subagent.delegation;

import dev.mikoto2000.rei.modelmessage.ModelTokenUsage;
import dev.mikoto2000.rei.modeloptions.ModelCallReservation;
import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import dev.mikoto2000.rei.toolcontract.ParentCommands;
import java.util.Set;

/** One admitted Local subscription. Neither the response nor the caller chooses the contract. */
final class LocalStreamUsage {
  private final ParentCommands.Child child;
  private final ModelCallReservation parent;
  private final boolean cumulative;
  private final boolean terminal;
  private final boolean explicitZero;
  private String series;
  private Integer subtotal;
  private Long input;
  private Long output;
  private boolean started;
  private boolean lastReported;
  private boolean contradictory;
  private boolean ended;
  private boolean transferFailed;

  LocalStreamUsage(
      Set<String> capabilities, ParentCommands.Child child, ModelCallReservation parent) {
    this.child = child;
    this.parent = parent;
    cumulative = capabilities.contains("parent-usage-cumulative");
    terminal = capabilities.contains("parent-usage-final");
    explicitZero = capabilities.contains("parent-usage-explicit-zero");
    if (cumulative && terminal)
      throw new DelegationProblem(DelegationProblem.Code.CAPABILITY_UNVERIFIED);
  }

  synchronized void begin() {
    if (started) throw new IllegalStateException("Duplicate Local subscription");
    started = true;
  }

  synchronized void observe(String id, ModelTokenUsage sample) {
    if (!started) throw new IllegalStateException("No Local subscription");
    lastReported = false;
    if (id != null && !id.isBlank()) {
      if (series == null) series = id;
      else if (!series.equals(id)) {
        contradictory = true;
        return;
      }
    }
    if (sample == null) {
      contradictory = true;
      return;
    }
    Long value = sample.total();
    if (value == null || value == 0 && !explicitZero) return;
    if (value > Integer.MAX_VALUE) {
      contradictory = true;
      return;
    }
    int current = value.intValue();
    // Unclassified reports (including unkeyed deltas) provide only one sample.
    if (subtotal != null && !cumulative && !terminal) return;
    if (subtotal != null && (current < subtotal || terminal && current != subtotal)
        || regressed(input, sample.input())
        || regressed(output, sample.output())) {
      contradictory = true;
      return;
    }
    if (sample.input() != null) input = sample.input();
    if (sample.output() != null) output = sample.output();
    lastReported = true;
    if (subtotal != null && current == subtotal) return;
    int increment = current - (subtotal == null ? 0 : subtotal);
    try {
      child.usage(current);
    } catch (RuntimeException failure) {
      // The stream already delivered this observation. Do not lose it or replay the delta.
      subtotal = current;
      boolean forward = !transferFailed && increment > 0;
      transferFailed = true;
      if (forward) parent.recordLocalTokens(increment);
      throw new IllegalStateException("Cannot persist Local usage", failure);
    }
    subtotal = current;
    // S is the evidence owner. Never replay an increment after an ambiguous parent write.
    if (increment > 0 && !transferFailed) {
      transferFailed = true;
      parent.recordLocalTokens(increment);
      transferFailed = false;
    }
  }

  private static boolean regressed(Long previous, Long current) {
    return previous != null && current != null && current < previous;
  }

  synchronized void end(boolean completed) {
    if (!started || ended) return;
    ended = true;
    if (completed
        && (cumulative || terminal)
        && lastReported
        && !contradictory
        && !transferFailed
        && subtotal != null) {
      try {
        child.confirmUsage(subtotal);
        return;
      } catch (RuntimeException failed) {
        parent.recordLocalTokens(null);
        throw new IllegalStateException("Cannot confirm Local usage", failed);
      }
    }
    parent.recordLocalTokens(null);
    if (completed && parent.tokenLimitEnabled())
      throw new DelegationProblem(DelegationProblem.Code.CAPABILITY_UNVERIFIED);
  }
}
