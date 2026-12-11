package dev.mikoto2000.rei.modeloptions;

/** Captures the selected chat binding for an explicit request to rebuild model input. */
@FunctionalInterface
public interface CurrentChatSelection {
  AcceptedRunOptions captureCurrentChat();
}
