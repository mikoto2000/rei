package dev.mikoto2000.rei.modeloptions;

import dev.mikoto2000.rei.tooldelivery.ReadingRun;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;

/** Server observation carried separately from serialized model messages. */
public final class WorkContextInput {
  private static final String KEY = WorkContextInput.class.getName();
  private static final String MARKER = "rei.workContext";

  private WorkContextInput() {}

  private record Observation(ReadingRun owner, String text, boolean available) {
    @Override
    public String toString() {
      return "WorkContextObservation";
    }
  }

  /** The observation is used once by the server, before inference preparation. */
  public static void clearObservation(Map<String, Object> context) {
    context.remove(KEY);
  }

  /** An empty rendering explicitly confirms there is no current work context. */
  public static Prompt observed(Prompt prompt, ReadingRun owner, String text) {
    return attach(prompt, new Observation(owner, text.isBlank() ? null : text, true));
  }

  public static Prompt unavailable(Prompt prompt, ReadingRun owner) {
    return attach(prompt, new Observation(owner, null, false));
  }

  private static Prompt attach(Prompt prompt, Observation observation) {
    var messages = new ArrayList<>(prompt.getInstructions());
    if (observation.text() != null) messages.add(message(observation.text()));
    if (!(prompt.getOptions() instanceof ToolCallingChatOptions options))
      return new Prompt(messages, prompt.getOptions());
    var context = new HashMap<String, Object>();
    if (options.getToolContext() != null) context.putAll(options.getToolContext());
    context.put(KEY, observation);
    return new Prompt(messages, options.mutate().toolContext(null).toolContext(context).build());
  }

  /**
   * Prepare the candidate for the existing inference-approval check. All other messages retain
   * their exact approved form, including when no work context was captured by an older caller.
   */
  public static List<Message> forApproval(
      Prompt current, ReadingRun owner, List<Message> approved) {
    var saved = approved.stream().filter(WorkContextInput::isWorkContext).toList();
    var rendered =
        current.getInstructions().stream().filter(WorkContextInput::isWorkContext).toList();
    if (!(current.getOptions() instanceof ToolCallingChatOptions options)) throw unverified();
    var context = options.getToolContext();
    var binding = context == null ? null : context.get(KEY);
    if (binding == null && saved.isEmpty() && rendered.isEmpty()) return approved;

    if (!(binding instanceof Observation observation)
        || owner == null
        || !owner.equals(observation.owner())
        || !observation.available()
        || saved.size() > 1) throw unverified();

    var replacement = observation.text() == null ? null : message(observation.text());
    if (rendered.size() != (replacement == null ? 0 : 1)
        || (!rendered.isEmpty() && !same(rendered.getFirst(), replacement))) throw unverified();
    if (saved.isEmpty() && replacement == null
        || !saved.isEmpty() && replacement != null && same(saved.getFirst(), replacement))
      return approved;

    var revised = new ArrayList<>(approved);
    if (!saved.isEmpty()) {
      int index = approved.indexOf(saved.getFirst());
      if (replacement == null) revised.remove(index);
      else revised.set(index, replacement);
    } else {
      int index = 0;
      while (index < revised.size() && revised.get(index) instanceof SystemMessage) index++;
      revised.add(index, replacement);
    }
    return List.copyOf(revised);
  }

  private static IllegalStateException unverified() {
    return new IllegalStateException(
        "Current work context could not be verified for inference approval");
  }

  private static SystemMessage message(String text) {
    return SystemMessage.builder().text(text).metadata(Map.of(MARKER, true)).build();
  }

  private static boolean isWorkContext(Message message) {
    return message instanceof SystemMessage
        && Boolean.TRUE.equals(message.getMetadata().get(MARKER));
  }

  private static boolean same(Message first, Message second) {
    return Objects.equals(first.getText(), second.getText())
        && first.getMetadata().equals(second.getMetadata());
  }
}
