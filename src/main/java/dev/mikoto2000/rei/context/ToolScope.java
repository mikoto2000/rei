package dev.mikoto2000.rei.context;

/** Host tool authority captured when accepting a run and retained on resume. */
public enum ToolScope {
  STANDARD,
  DRAFT_CONTEXT_ONLY,
  DRAFT_WITH_WEB_SEARCH;

  public boolean permits(String tool) {
    return this == STANDARD
        || this == DRAFT_WITH_WEB_SEARCH
        || switch (tool) {
          case "activitySummary", "activityWorkInferences", "today", "now" -> true;
          default -> false;
        };
  }
}
