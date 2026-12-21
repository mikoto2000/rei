package dev.mikoto2000.rei.modeloptions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.mikoto2000.rei.core.chat.AgentRunContext;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;

class WorkContextInputTest {
  private final AgentRunContext owner =
      new AgentRunContext("run", "conversation", Path.of("."), "project");
  private final Message warning = new SystemMessage("approved warning");
  private final Message request = new UserMessage("approved request");

  @Test
  void distinguishesKnownAbsenceFromUnknownAndPreservesSameInput() {
    var old =
        WorkContextInput.observed(prompt(), owner, "previous work").getSystemMessages().getLast();
    var approved = List.of(warning, old, request);
    assertSame(
        approved,
        WorkContextInput.forApproval(
            WorkContextInput.observed(prompt(), owner, "previous work"), owner, approved));
    assertEquals(
        List.of(warning, request),
        WorkContextInput.forApproval(
            WorkContextInput.observed(prompt(), owner, " \t"), owner, approved));
    assertThrows(
        IllegalStateException.class, () -> WorkContextInput.forApproval(prompt(), owner, approved));
    assertThrows(
        IllegalStateException.class,
        () ->
            WorkContextInput.forApproval(
                WorkContextInput.unavailable(prompt(), owner), owner, approved));
    var withoutWork = List.of(warning, request);
    assertSame(withoutWork, WorkContextInput.forApproval(prompt(), owner, withoutWork));
    assertThrows(
        IllegalStateException.class,
        () ->
            WorkContextInput.forApproval(
                WorkContextInput.unavailable(prompt(), owner), owner, withoutWork));
  }

  @Test
  void refusesForeignRunConversationProjectOrRoot() {
    var others =
        List.of(
            new AgentRunContext("foreign", "conversation", Path.of("."), "project"),
            new AgentRunContext("run", "foreign", Path.of("."), "project"),
            new AgentRunContext("run", "conversation", Path.of("."), "foreign"),
            new AgentRunContext("run", "conversation", Path.of("foreign"), "project"));
    for (var foreign : others)
      assertThrows(
          IllegalStateException.class,
          () ->
              WorkContextInput.forApproval(
                  WorkContextInput.observed(prompt(), foreign, "foreign work"),
                  owner,
                  List.of(warning, request)));
  }

  @Test
  void rejectsUnattestedDuplicateAndMismatchedWorkContext() {
    var raw =
        SystemMessage.builder()
            .text("unverified")
            .metadata(Map.of("rei.workContext", true))
            .build();
    var approved = List.of(warning, request);
    var typed = WorkContextInput.observed(prompt(), owner, "verified");
    var other = new Prompt(List.of(warning, raw, request), typed.getOptions());
    assertThrows(
        IllegalStateException.class,
        () ->
            WorkContextInput.forApproval(
                new Prompt(List.of(raw, request), prompt().getOptions()), owner, approved));
    assertThrows(
        IllegalStateException.class, () -> WorkContextInput.forApproval(other, owner, approved));
    assertThrows(
        IllegalStateException.class,
        () ->
            WorkContextInput.forApproval(
                WorkContextInput.observed(other, owner, "verified"), owner, approved));
    assertThrows(
        IllegalStateException.class,
        () -> WorkContextInput.forApproval(typed, owner, List.of(raw, raw, request)));
  }

  private Prompt prompt() {
    return new Prompt(List.of(request), OpenAiChatOptions.builder().build());
  }
}
