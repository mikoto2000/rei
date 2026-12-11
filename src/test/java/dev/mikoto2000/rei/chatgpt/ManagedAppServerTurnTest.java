package dev.mikoto2000.rei.chatgpt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ManagedAppServerTurnTest {
  @ParameterizedTest
  @CsvSource({"-1,false,TIMEOUT", "0,false,TIMEOUT", "60,true,CANCELLED"})
  void queuedTurnCannotStartCredentialOrRuntimeWorkAfterExpiryOrRevocation(
      int seconds, boolean cancelled, ChatGptException.Code expected) {
    var client = mock(PlanClient.class);
    var launcher = mock(PlanAppServerClient.Launcher.class);
    var failure =
        assertThrows(
            ChatGptException.class,
            () ->
                ManagedAppServerTurn.execute(
                    client,
                    launcher,
                    "account",
                    "generation",
                    "scope",
                    "model",
                    "instructions",
                    List.of(),
                    Duration.ofSeconds(seconds),
                    4096,
                    () -> cancelled,
                    ignored -> {},
                    null));
    assertEquals(expected, failure.code());
    verifyNoInteractions(client, launcher);
  }
}
