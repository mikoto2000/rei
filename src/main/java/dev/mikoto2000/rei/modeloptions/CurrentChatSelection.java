package dev.mikoto2000.rei.modeloptions;

/** Captures the selected chat binding for an explicit request to rebuild model input. */
@FunctionalInterface
public interface CurrentChatSelection {
  AcceptedRunOptions captureCurrentChat();

  /** Runtime settings for a previously selected profile, without changing global selection. */
  default AcceptedRunOptions captureSavedChat(AcceptedRunOptions saved) {
    throw new IllegalStateException("Saved chat verification is unavailable");
  }
}
