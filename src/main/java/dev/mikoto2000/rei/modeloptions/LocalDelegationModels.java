package dev.mikoto2000.rei.modeloptions;

import dev.mikoto2000.rei.tooldelivery.ReadingRun;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.model.tool.ToolCallingChatOptions;

/**
 * One prevalidated local provider binding, without exposing authentication or transport internals.
 */
public interface LocalDelegationModels {
  boolean knowsConnection(String id);

  Bound bindLocalModel(String id, String model);

  record Bound(
      String connection,
      String selectedModel,
      String fingerprint,
      Set<String> capabilities,
      Supplier<ChatModel> model,
      Function<ReadingRun, ToolCallingChatOptions> options,
      Supplier<List<String>> metadata) {
    public Bound {
      capabilities = Set.copyOf(capabilities);
    }
  }
}
