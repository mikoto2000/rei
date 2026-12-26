package dev.mikoto2000.rei.storage;

/** Uses the authentic #735 writers in the same S database before the DAG installation opens. */
public final class DagHistory {
  private DagHistory() {}

  public static void seed(StorageDatabase db, String axis, int count) {
    if (!axis.equals("grant") && !axis.equals("operation")) return;
    var fixture = ManagedClaim735.authority(db);
    if (axis.equals("grant")) {
      long serial = ((Number) fixture.book().compare(fixture.draft()).get("serial")).longValue();
      for (int i = 0; i < count; i++)
        fixture.book().changeLimit(fixture.draft(), serial + i,
            ManagedClaim735.CEILING, ManagedClaim735.CEILING, "fixture-manager",
            "same synthetic ceiling", ManagedClaim735.NOW);
    } else {
      for (int i = 0; i < count; i++) {
        var lease = ManagedClaim735.reserve(fixture, "dag-history-" + i, false);
        var op = fixture.ledger().claim(lease, 1, ManagedClaim735.PAYLOAD, ManagedClaim735.NOW);
        ManagedClaim735.finish(fixture.ledger(), lease, op);
      }
    }
    db.transaction(c -> {
      GrantBook.verify(db, c, ManagedClaim735.PAYER);
      return null;
    });
  }
}
