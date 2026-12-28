package dev.mikoto2000.rei.modeloptions;

/** Read-only accepted Run settings needed by native option transformations. */
public interface AcceptedRunOptions {
  String fingerprint();

  boolean named();

  /** Separate from the full approval binding. Missing evidence must never permit replay. */
  default String replayFingerprint() {
    return null;
  }

  default boolean hasIdentifiedResumeDestination() {
    return false;
  }

  default boolean sameIdentifiedResumeDestination(AcceptedRunOptions other) {
    return false;
  }

  boolean supportsOutputLimit();

  Integer maxOutputTokens();

  /** Public, credential-free destination details; unknown implementations cannot infer a route. */
  default java.util.Map<String, String> inferenceDescription() {
    return java.util.Map.of();
  }
}
