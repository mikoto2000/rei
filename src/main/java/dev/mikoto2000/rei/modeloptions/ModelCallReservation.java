package dev.mikoto2000.rei.modeloptions;

/** Reservation owned by the caller's existing budget, shared with delegated model calls. */
public interface ModelCallReservation {
  boolean tryReserve();

  int remaining();

  default void recordTotalTokens(Integer tokens) {}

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
