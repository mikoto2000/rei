package dev.mikoto2000.rei.toolcontract;

import java.util.List;

/** Checkpoint writer. Each call finishes its own transaction before the storage writer runs. */
public interface ParentOrigin {
  record Key(
      String root,
      String project,
      String session,
      String principal,
      String parent,
      String task,
      String authority) {}

  record Slot(String key, String receipt, String input, String call) {}

  record Ack(String root, long step, List<String> digests, boolean goalReceipt, Runnable receive) {
    public Ack {
      digests = List.copyOf(digests);
    }
  }

  ScopedValue<Ack> ACK = ScopedValue.newInstance();

  record Evidence(
      String receipt,
      String input,
      String slot,
      String attempt,
      String plan,
      int reserved,
      int calls,
      String response,
      String digest) {}

  boolean uses(javax.sql.DataSource source);

  int verifyGoal(Key key, List<Evidence> admissions);

  record GraphEntry(Slot slot, String state, String admission, String response, String digest) {}

  List<List<String>> dagHistory(Key key);

  List<GraphEntry> graphEntries(Key key, String batch);

  void requireUnopenedFiring(String root, String run, String receipt);

  void register(Key key);

  void current(Key key);

  long begin(Key key);

  void accept(Key key, long step, String ref, String batch, List<Slot> slots);

  boolean claim(Key key, Slot slot);

  void waitForApproval(Key key, Slot slot);

  void bind(Key key, Slot slot);

  void response(Key key, Slot slot, String ref, String digest);

  long intent(Key key, String request);

  void confirm(Key key, String request);

  java.util.Map<String, String> commands(String root);

  /** Exact, unconfirmed stop intent. Absence cannot authorize completion of a partial stop. */
  default boolean pendingStop(Key key, String request) {
    return false;
  }

  boolean closed(String root, String request);

  long confirmedRevision(String root, String request);
}
