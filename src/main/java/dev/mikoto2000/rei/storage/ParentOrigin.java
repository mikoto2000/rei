package dev.mikoto2000.rei.storage;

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
      String authority) {
    public SqliteDelegationLedger.Scope scope() {
      return new SqliteDelegationLedger.Scope(project, session, principal);
    }
  }

  record Slot(String key, String receipt, String input, String call) {}

  record Ack(String root, long step, List<String> digests) {}

  ScopedValue<Ack> ACK = ScopedValue.newInstance();

  void register(Key key);

  void current(Key key);

  long begin(Key key);

  void accept(Key key, long step, String ref, String batch, List<Slot> slots);

  boolean claim(Key key, Slot slot);

  void bind(Key key, Slot slot);

  void response(Key key, Slot slot, String ref, String digest);

  long intent(Key key, String request);

  void confirm(Key key, String request);

  boolean closed(String root, String request);
}
