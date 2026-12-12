package dev.mikoto2000.rei.modeloptions;

/** Reservation owned by the caller's existing budget, shared with delegated model calls. */
public interface ModelCallReservation {
  boolean tryReserve();

  int remaining();

  default void recordTotalTokens(Integer tokens) {}

  /** Observed increment on the original Local subscription. Null marks an incomplete series. */
  default void recordLocalTokens(Integer increment) {
    recordTotalTokens(increment);
  }

  default boolean tokenLimitEnabled() {
    return false;
  }

  default boolean tokenExhausted() {
    return false;
  }

  default boolean usageUnknown() {
    return false;
  }
}
