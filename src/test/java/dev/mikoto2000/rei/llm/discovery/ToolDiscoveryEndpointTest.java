package dev.mikoto2000.rei.llm.discovery;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.mikoto2000.rei.core.chat.AgentRunContext.Mode;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

/** #802: only compared endpoint settings explain a discovery mismatch. */
class ToolDiscoveryEndpointTest {
  private static final String MODEL = "synthetic-resume-model";
  private static final String OTHER_MODEL = "synthetic-changed-model";
  private static final String EXPLICIT_URL =
      "http://synthetic-user:synthetic-password@127.0.0.1:1/v1?token=synthetic-token";

  @Test
  void identicalEndpointHasNoChanges() {
    var endpoint = endpoint(MODEL, Mode.EXCLUSIVE, EXPLICIT_URL, 17);
    assertThat(endpoint.changesFrom(endpoint.diagnostics())).isEmpty();
  }

  @Test
  void timeoutDifferenceNamesSavedAndCurrentValues() {
    var saved = endpoint(MODEL, Mode.EXCLUSIVE, EXPLICIT_URL, 19);
    var current = endpoint(MODEL, Mode.EXCLUSIVE, EXPLICIT_URL, 17);
    assertThat(current.changesFrom(saved.diagnostics()))
        .containsExactly("timeout (saved=PT19S, current=PT17S)");
  }

  @Test
  void modelModeBaseUrlAndTimeoutAreAllReportedInOrder() {
    var saved = endpoint(OTHER_MODEL, Mode.READ_ONLY, EXPLICIT_URL, 19);
    var current = endpoint(MODEL, Mode.EXCLUSIVE, EXPLICIT_URL, 17);
    assertThat(current.changesFrom(saved.diagnostics()))
        .containsExactly(
            "model",
            "mode (saved=READ_ONLY, current=EXCLUSIVE)",
            "timeout (saved=PT19S, current=PT17S)");
    var savedUrl = endpoint(MODEL, Mode.EXCLUSIVE, "http://127.0.0.1:1/v1", 17);
    assertThat(current.changesFrom(savedUrl.diagnostics()))
        .containsExactly("baseUrl");
  }

  @Test
  void legacyMalformedAndFutureDiagnosticsCannotIdentifyChanges() throws Exception {
    var current = endpoint(MODEL, Mode.EXCLUSIVE, EXPLICIT_URL, 17);
    assertThat(current.changesFrom(null)).isEmpty();
    var multiple = endpoint(OTHER_MODEL, Mode.READ_ONLY, EXPLICIT_URL, 19);
    var diagnostics = multiple.diagnostics();
    assertThat(current.changesFrom(diagnostics)).isNotEmpty();
    var malformed = (ObjectNode) diagnostics.deepCopy();
    malformed.put("timeout", "synthetic-private-user-input");
    assertThat(current.changesFrom(malformed)).isEmpty();
    var unknownMode = (ObjectNode) diagnostics.deepCopy();
    unknownMode.put("mode", "synthetic-private-user-input");
    assertThat(current.changesFrom(unknownMode)).isEmpty();
    var future = (ObjectNode) diagnostics.deepCopy();
    future.put("version", 100);
    assertThat(current.changesFrom(future)).isEmpty();
  }

  @Test
  void savedDiagnosticsNeverContainRawSettingsOrCredentials() throws Exception {
    var diagnostics = endpoint(MODEL, Mode.EXCLUSIVE, EXPLICIT_URL, 17).diagnostics();
    String encoded = new ObjectMapper().writeValueAsString(diagnostics);
    assertThat(encoded)
        .doesNotContain(MODEL, EXPLICIT_URL, "synthetic-user", "synthetic-password", "synthetic-token", "127.0.0.1");
  }

  private static ToolDiscoveryEndpoint endpoint(
      String model, Mode mode, String baseUrl, int timeoutSeconds) {
    return new ToolDiscoveryEndpoint(
        model, mode, true, baseUrl, Duration.ofSeconds(timeoutSeconds));
  }
}
