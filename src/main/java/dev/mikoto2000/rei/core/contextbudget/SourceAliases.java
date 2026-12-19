package dev.mikoto2000.rei.core.contextbudget;

import dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore;
import java.util.ArrayList;
import java.util.List;
import org.springframework.ai.chat.prompt.Prompt;

/** Promote source labels only from explicit persisted occurrence correspondence. */
final class SourceAliases {
  private SourceAliases() {}

  static ContextBlock canonical(ContextBlock block, Prompt owner) {
    var context =
        owner.getOptions() instanceof org.springframework.ai.model.tool.ToolCallingChatOptions tools
            ? tools.getToolContext()
            : null;
    if (context == null
        || !(context.get(ModelMessagePayloadStore.EXCHANGE_CONTEXT_KEY)
            instanceof ModelMessagePayloadStore.Exchange exchange)) return block;
    if (!ContextBlock.conversation(block.scope()).equals(exchange.scope().conversation()))
      return block;
    var originals = new ArrayList<>(block.messages());
    for (int i = 0; i < originals.size(); i++) {
      var original = originals.get(i);
      String locator = original.locator();
      if (locator == null || !locator.startsWith("turn:") || !locator.endsWith(":assistant"))
        continue;
      String run = locator.substring(5, locator.length() - 10);
      var terminal = exchange.store().terminalContextSource(exchange.scope(), run, original.text());
      if (terminal.isPresent()) {
        var found = terminal.orElseThrow();
        var raw = CandidateBuilder.original(found.message());
        if (sameFields(original, raw)) originals.set(i, located(original, found.reference()));
      }
    }
    // A Run range has its own coordinates; only its explicit registry can prove this mapping.
    String runScope = exchange.scope().conversation() + "/run/";
    if (!block.unified()
        && block.scope().startsWith(runScope)
        && !block.scope().contains("/after-archive-v2/")) {
      String run = block.scope().substring(runScope.length());
      var prefix = exchange.store().contextPrefix(exchange.scope(), run, block.throughSequence());
      var range =
          prefix.sources().stream()
              .filter(source ->
                  source.sequence() >= block.firstSequence()
                      && source.sequence() <= block.throughSequence())
              .toList();
      if (range.size() == originals.size()
          && !range.isEmpty()
          && range.getFirst().sequence() == block.firstSequence()
          && range.getLast().sequence() == block.throughSequence()) {
        boolean exact = true;
        for (int i = 0; i < range.size(); i++)
          exact &= sameFields(originals.get(i), CandidateBuilder.original(range.get(i).message()));
        if (exact)
          for (int i = 0; i < range.size(); i++)
            originals.set(i, located(originals.get(i), range.get(i).reference()));
      }
    }
    return originals.equals(block.messages())
        ? block
        : block.canonicalMessages(List.copyOf(originals));
  }

  private static boolean sameFields(
      ContextBlock.OriginalMessage a, ContextBlock.OriginalMessage b) {
    return java.util.Objects.equals(a.role(), b.role())
        && java.util.Objects.equals(a.text(), b.text())
        && a.calls().equals(b.calls())
        && a.results().equals(b.results());
  }

  private static ContextBlock.OriginalMessage located(
      ContextBlock.OriginalMessage m, ModelMessagePayloadStore.Ref ref) {
    return new ContextBlock.OriginalMessage(
        m.role(), m.text(), m.calls(), m.results(), "payload:" + ref.id() + ":" + ref.sha256());
  }
}
