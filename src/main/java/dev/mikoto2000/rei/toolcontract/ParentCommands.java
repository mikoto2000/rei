package dev.mikoto2000.rei.toolcontract;

import java.util.List;
import java.util.function.Supplier;

/** A host-installed capability. No model argument can select a receipt or mint an ordinal. */
public interface ParentCommands {
  /** A trusted installation may opt a specific, checkpointed Run in before its first model. */
  @FunctionalInterface
  interface Host {
    ParentCommands open(
        dev.mikoto2000.rei.tooldelivery.ReadingRun owner, String task, Runnable active);
  }

  record Call(String id, String name, String arguments) {}

  void beforeModel();

  void accept(String reference, List<Call> ordered, List<String> completed);

  String invoke(int ordinal, Supplier<String> callback);

  void checkpoint(List<String> responses, Runnable save);

  void waitForApproval(int ordinal);

  void stop();

  String parent();

  Child childCommand();

  interface Authority {
    <T> T change(Supplier<T> update);

    boolean installed();
  }

  interface Child {
    Authority authority();

    String child();

    void verify(String parentId, String project, String session);

    void local(String agent, String profile, String plan);

    void startLocal(Runnable subscribe);

    void cancelWith(Runnable cancel);

    void finished();

    void usage(Integer tokens);

    void confirmUsage(int total);

    void adopt();

    void requireProjection(Runnable check);

    boolean reserveLocal(java.util.function.BooleanSupplier reserve);

    void adoptLocal(Object configuration, Runnable check);
  }
}
