package dev.mikoto2000.rei.chatgpt;

import java.util.regex.Pattern;

/**
 * Accepted Windows Codex App Server versions. The candidate minimum is 0.180.0; the previously
 * pinned 0.162.1 stays accepted until its fixed path is retired. Versions are compared as numeric
 * triples, so a future version is not treated as compatible by its number alone: the protocol
 * allowlists in {@link PlanAppServerRpc} and the launch configuration still apply.
 */
public final class PlanAppServerVersions {
  public static final String PINNED = "0.162.1";
  public static final String MINIMUM = "0.180.0";
  private static final Pattern TRIPLE = Pattern.compile("(0|[1-9][0-9]{0,9})\\.(0|[1-9][0-9]{0,9})\\.(0|[1-9][0-9]{0,9})");

  private PlanAppServerVersions() {}

  public static boolean supported(String version) {
    return PINNED.equals(version) || atLeastMinimum(version);
  }

  public static boolean atLeastMinimum(String version) {
    if (version == null) return false;
    var match = TRIPLE.matcher(version);
    if (!match.matches()) return false;
    return compare(match.group(1), match.group(2), match.group(3), 0, 180, 0) >= 0;
  }

  private static int compare(String a, String b, String c, int x, int y, int z) {
    int result = Long.compare(Long.parseLong(a), x);
    if (result != 0) return result;
    result = Long.compare(Long.parseLong(b), y);
    if (result != 0) return result;
    return Long.compare(Long.parseLong(c), z);
  }
}
