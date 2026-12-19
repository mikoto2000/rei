package dev.mikoto2000.rei.context;

/** Host tool authority captured when accepting a run and retained on resume. */
public enum ToolScope {
  STANDARD,
  DRAFT_CONTEXT_ONLY;

  public boolean permits(String tool) {
    return this == STANDARD
        || switch (tool) {
          case "activitySummary", "activityWorkInferences", "today", "now" -> true;
          default -> false;
        };
  }
}
