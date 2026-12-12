package dev.mikoto2000.rei.toolcontract;

import java.util.List;
import java.util.function.Supplier;

/** A host-installed capability. No model argument can select a receipt or mint an ordinal. */
public interface ParentCommands {
  record Call(String id, String name, String arguments) {}

  void beforeModel();

  void accept(String reference, List<Call> ordered, List<String> completed);

  String invoke(int ordinal, Supplier<String> callback);

  void checkpoint(List<String> responses, Runnable save);

  void stop();

  String parent();

  Child childCommand();

  interface Child {
    String child();

    void verify(String parentId, String project, String session);

    void local(String agent, String profile, String plan);

    void startLocal(Runnable subscribe);

    void cancelWith(Runnable cancel);

    void finished();

    void usage(Integer tokens);

    void adopt();

    <T> T fenced(Supplier<T> action);
  }
}
