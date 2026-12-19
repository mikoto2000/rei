package dev.mikoto2000.rei.subagent.delegation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyInt;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import dev.mikoto2000.rei.modelmessage.ModelTokenUsage;
import dev.mikoto2000.rei.modeloptions.ModelCallReservation;
import dev.mikoto2000.rei.toolcontract.ParentCommands;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class LocalStreamUsageTest {
  private final ParentCommands.Child child = mock(ParentCommands.Child.class);
  private final ModelCallReservation parent = mock(ModelCallReservation.class);

  @ParameterizedTest
  @CsvSource({
    "final, - - 80, true, 80, true",
    "final, 20 80, true, 20, false",
    "cumulative, 5 40 40 80, true, 80, true",
    "cumulative, 0 80, true, 80, true",
    "cumulative, 0, true, , false",
    "cumulative, - - -, true, , false",
    "cumulative, 5 40, false, 40, false",
    "cumulative, 40 -, true, 40, false",
    "unverified, 5 10, true, 5, false",
    "delta, 5 5 5, true, 5, false",
    "cumulative, 5 80 40, true, 80, false",
    "cumulative, 5 80 40 80, true, 80, false",
    "cumulative, 5 foreign, true, 5, false",
    "cumulative, 5 invalid, true, 5, false"
  })
  void onlyACompleteProvenSeriesSettles(
      String mode, String reports, boolean complete, Integer expected, boolean known) {
    var usage = new LocalStreamUsage(Set.of("parent-usage-" + mode), child, parent);
    usage.begin();
    for (String value : reports.split(" ")) {
      switch (value) {
        case "-" -> usage.observe("series", new ModelTokenUsage(null, null, null, null, null));
        case "foreign" -> usage.observe("other", sample(100));
        case "invalid" -> usage.observe("series", null);
        default -> usage.observe("series", sample(Long.parseLong(value)));
      }
    }
    usage.end(complete);
    usage.end(false);
    var delta = org.mockito.ArgumentCaptor.forClass(Integer.class);
    verify(parent, atLeast(0)).recordLocalTokens(delta.capture());
    var increments = delta.getAllValues();
    assertThat(increments.stream().filter(java.util.Objects::nonNull).mapToInt(i -> i).sum())
        .isEqualTo(expected == null ? 0 : expected);
    assertThat(increments.stream().filter(java.util.Objects::isNull).count())
        .isEqualTo(known ? 0 : 1);
    if (expected != null) verify(child).usage(expected);
    else verify(child, never()).usage(any());
    if (known) verify(child).confirmUsage(expected);
    else verify(child, never()).confirmUsage(anyInt());
  }

  private static ModelTokenUsage sample(long value) {
    return new ModelTokenUsage(0L, value, value, null, null);
  }

  @Test
  void aVerifiedZeroRequiresAnExplicitContract() {
    var usage =
        new LocalStreamUsage(
            Set.of("parent-usage-final", "parent-usage-explicit-zero"), child, parent);
    usage.begin();
    usage.observe("series", sample(0));
    usage.end(true);
    verify(child).confirmUsage(0);
    verifyNoInteractions(parent);
  }

  @Test
  void cancellationDoesNotLoseLateUsageOrRestoreCompletion() {
    var usage = new LocalStreamUsage(Set.of("parent-usage-cumulative"), child, parent);
    usage.begin();
    usage.observe("id", sample(5));
    usage.end(false);
    usage.observe("id", sample(40));
    usage.observe("id", sample(40));
    usage.end(true);
    verify(parent).recordLocalTokens(5);
    verify(parent).recordLocalTokens(null);
    verify(parent).recordLocalTokens(35);
    verify(child).usage(40);
    verify(child, never()).confirmUsage(anyInt());
    assertThatThrownBy(usage::begin).isInstanceOf(IllegalStateException.class);
  }

  @Test
  void failedConfirmationLeavesTheParentUnknownAndDoesNotRepeatTheTransfer() {
    var usage = new LocalStreamUsage(Set.of("parent-usage-final"), child, parent);
    var failure = new IllegalStateException("storage");
    doThrow(failure).when(child).confirmUsage(17);
    usage.begin();
    usage.observe("id", sample(17));
    assertThatThrownBy(() -> usage.end(true))
        .isInstanceOf(IllegalStateException.class)
        .hasCause(failure);
    usage.end(true);
    verify(parent).recordLocalTokens(17);
    verify(parent).recordLocalTokens(null);
    verify(child).confirmUsage(17);
  }

  @Test
  void ambiguousParentWriteIsNotRetried() {
    var usage = new LocalStreamUsage(Set.of("parent-usage-cumulative"), child, parent);
    doThrow(new IllegalStateException("lost receipt")).when(parent).recordLocalTokens(5);
    usage.begin();
    assertThatThrownBy(() -> usage.observe("id", sample(5))).hasMessage("lost receipt");
    usage.observe("id", sample(5));
    usage.end(true);
    verify(parent).recordLocalTokens(5);
    verify(parent).recordLocalTokens(null);
    verify(child).usage(5);
    verify(child, never()).confirmUsage(anyInt());
  }
}
