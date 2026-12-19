package dev.mikoto2000.rei.modeloptions;

/** Bounded model identifiers for diagnostics; unavailable identities stay unknown. */
public final class LlmModelName {
  public static final String UNKNOWN = "UNKNOWN";

  private LlmModelName() {}

  public static String normalize(String value) {
    if (value == null) return UNKNOWN;
    String name = value.strip();
    return !name.contains("://") && name.matches("[A-Za-z0-9][A-Za-z0-9._:/@+\\-]{0,127}")
        ? name
        : UNKNOWN;
  }
}
