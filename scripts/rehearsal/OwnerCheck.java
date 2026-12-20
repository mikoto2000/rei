package dev.mikoto2000.rei.subagent.delegation;

import java.nio.file.Path;
import java.util.Set;

/** Validate the stored Shell ownership fence without reviving the removed profile. */
public final class OwnerCheck {
  public static void verify(Path root) {
    if (!new MigratedAgentIds(root).read().equals(Set.of("reviewer"))) {
      throw new AssertionError("Lost local ownership");
    }
  }
}
