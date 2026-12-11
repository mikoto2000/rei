package dev.mikoto2000.rei.context;

/** Read-only view of the accepted request's model history recovery decision. */
public interface ModelInputRecovery {
  String EXECUTION_CONTEXT_KEY = "dev.mikoto2000.rei.core.stagnation.RunExecutionContext";

  boolean rebuildsModelInput();
}
