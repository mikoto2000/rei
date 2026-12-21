package dev.mikoto2000.rei.modelmessage;

import java.util.List;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;

/** Pure transaction boundaries shared by context compression and checkpoint recovery. */
public final class ModelMessageTransactions {
  private ModelMessageTransactions() {}

  /**
   * A saved request or complete tool transaction can continue; unfinished calls need
   * reconciliation.
   */
  public static boolean completeProtocol(List<Message> messages) {
    var dialogue =
        messages.stream()
            .filter(message -> !(message instanceof SystemMessage))
            .dropWhile(HistoricalConversationQuote::isCheckpointPrefixQuote)
            .toList();
    if (dialogue.isEmpty() || !(dialogue.getFirst() instanceof UserMessage)) return false;
    var boundaries = completePrefixes(dialogue);
    if (!boundaries.isEmpty() && boundaries.getLast() == dialogue.size()) return true;
    return dialogue.getLast() instanceof UserMessage
        && (dialogue.size() == 1
            || !boundaries.isEmpty() && boundaries.getLast() == dialogue.size() - 1);
  }

  /** Locate an unfinished final tool batch following an otherwise replayable history. */
  public static int incompleteToolTail(List<Message> messages) {
    var responses = new java.util.ArrayList<ToolResponseMessage.ToolResponse>();
    for (int index = messages.size() - 1; index >= 0; index--) {
      var message = messages.get(index);
      if (message instanceof SystemMessage) continue;
      if (message instanceof ToolResponseMessage tool) {
        if (tool.getResponses().isEmpty()) return -1;
        responses.addAll(tool.getResponses());
        continue;
      }
      if (!(message instanceof AssistantMessage assistant)
          || assistant.getToolCalls().isEmpty()
          || !completeProtocol(messages.subList(0, index))) return -1;
      var pending = new java.util.HashMap<String, String>();
      for (var call : assistant.getToolCalls())
        if (call.id() == null
            || call.id().isBlank()
            || call.name() == null
            || call.name().isBlank()
            || pending.putIfAbsent(call.id(), call.name()) != null) return -1;
      for (var result : responses)
        if (result.name() == null || !result.name().equals(pending.remove(result.id()))) return -1;
      return pending.isEmpty() ? -1 : index;
    }
    return -1;
  }

  public static List<Integer> completePrefixes(List<Message> messages) {
    var boundaries = new java.util.ArrayList<Integer>();
    var pending = new java.util.HashMap<String, String>();
    for (int i = 0; i < messages.size(); i++) {
      var message = messages.get(i);
      if (message instanceof org.springframework.ai.chat.messages.UserMessage) {
        if (!pending.isEmpty()) return boundaries;
      } else if (message
          instanceof org.springframework.ai.chat.messages.AssistantMessage assistant) {
        if (!pending.isEmpty()) return boundaries;
        for (var call : assistant.getToolCalls()) {
          if (call.id() == null
              || call.id().isBlank()
              || call.name() == null
              || call.name().isBlank()
              || pending.putIfAbsent(call.id(), call.name()) != null) return List.of();
        }
        if (pending.isEmpty()) boundaries.add(i + 1);
      } else if (message instanceof ToolResponseMessage tool) {
        if (pending.isEmpty() || tool.getResponses().isEmpty()) return List.of();
        for (var result : tool.getResponses()) {
          if (result.id() == null
              || result.name() == null
              || !result.name().equals(pending.remove(result.id()))) return List.of();
        }
        if (pending.isEmpty()) boundaries.add(i + 1);
      }
    }
    return boundaries;
  }
}
