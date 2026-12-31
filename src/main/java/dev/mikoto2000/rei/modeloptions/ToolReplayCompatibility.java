package dev.mikoto2000.rei.modeloptions;

/** Compatibility of the previous Run's persisted tool visibility with accepted model options. */
public enum ToolReplayCompatibility {
  NO_SAVED_VISIBILITY,
  MATCH,
  CONNECTION_MISMATCH,
  RETAINED_OPERATIONS
}
