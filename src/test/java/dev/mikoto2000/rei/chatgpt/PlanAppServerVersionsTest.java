package dev.mikoto2000.rei.chatgpt;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Accepted Windows Codex App Server version policy. */
class PlanAppServerVersionsTest {
  @Test
  void legacyPinnedAndCandidateMinimumAreAcceptedButUnknownVersionsAreNot() {
    assertTrue(PlanAppServerVersions.supported("0.162.1"));
    assertTrue(PlanAppServerVersions.supported("0.180.0"));
    assertTrue(PlanAppServerVersions.supported("0.180.1"));
    assertTrue(PlanAppServerVersions.supported("1.0.0"));
    assertFalse(PlanAppServerVersions.supported("0.179.9"));
    assertFalse(PlanAppServerVersions.supported("0.180"));
    assertFalse(PlanAppServerVersions.supported("0.180.0-rc.1"));
    assertTrue(PlanAppServerVersions.supported("180.0.0"));
    assertFalse(PlanAppServerVersions.supported("v0.180.0"));
    assertFalse(PlanAppServerVersions.supported("0.180.0 "));
    assertFalse(PlanAppServerVersions.supported(""));
    assertFalse(PlanAppServerVersions.supported(null));
  }

  @Test
  void numericComparisonIsNotLexical() {
    assertTrue(PlanAppServerVersions.atLeastMinimum("0.180.0"));
    assertTrue(PlanAppServerVersions.atLeastMinimum("0.181.0"));
    assertTrue(PlanAppServerVersions.atLeastMinimum("0.1000.0"));
    assertTrue(PlanAppServerVersions.atLeastMinimum("1.0.0"));
    assertFalse(PlanAppServerVersions.atLeastMinimum("0.18.0"));
    assertFalse(PlanAppServerVersions.atLeastMinimum("0.179.99"));
  }
}
