package dev.mikoto2000.rei.storage;

import dev.mikoto2000.rei.toolcontract.PlanDispatchOwnership;
import java.sql.SQLException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** Monotonic dispatch ownership. Reauthorization or restart never swaps a provider lane. */
@Component
public final class SqlitePlanDispatchOwnership implements PlanDispatchOwnership {
  private final StorageDatabase database;

  @Autowired
  public SqlitePlanDispatchOwnership(
      StorageObjectRegistry registry,
      @org.springframework.beans.factory.annotation.Value(
              "${rei.chatgpt-plan.credential-directory:}")
          String credentials) {
    this(new StorageDatabase(registry.root()));
    if (!credentials.isBlank())
      database.usePlanCredentialDirectory(java.nio.file.Path.of(credentials));
  }

  public SqlitePlanDispatchOwnership(StorageDatabase database) {
    this.database = database;
  }

  @Override
  public void requireLegacy(String billingScope) {
    bind(billingScope, "LEGACY");
  }

  /** Provisioning is a host operation and never takes over an existing legacy owner. */
  void provisionManaged(String billingScope) {
    bind(billingScope, "MANAGED");
  }

  @Override
  public void requireManaged(String billingScope) {
    validate(billingScope);
    boolean assigned = database.read(connection -> matches(connection, billingScope, "MANAGED"));
    if (!assigned)
      throw new IllegalStateException("Managed delegation does not own this provider account");
  }

  private void bind(String scope, String lane) {
    validate(scope);
    database.transaction(connection -> {
      if ("LEGACY".equals(lane)) {
        if (matches(connection, scope, "MANAGED"))
          throw new IllegalStateException("Managed delegation owns this provider account");
        new PlanRouteWitness(database.planWitnessDirectory(), scope)
            .permitLegacy(matches(connection, scope, "LEGACY"));
      }
      try (var sql =
          connection.prepareStatement(
              """
              INSERT INTO delegation_dispatch_routes(scope,lane) VALUES(?,?)
              ON CONFLICT(scope) DO NOTHING
              """)) {
        sql.setString(1, scope);
        sql.setString(2, lane);
        sql.executeUpdate();
      }
      if (!matches(connection, scope, lane))
        throw new IllegalStateException("Another delegation path owns this provider account");
      return null;
    });
  }

  private static boolean matches(java.sql.Connection db, String scope, String lane)
      throws SQLException {
    try (var sql =
        db.prepareStatement("SELECT 1 FROM delegation_dispatch_routes WHERE scope=? AND lane=?")) {
      sql.setString(1, scope);
      sql.setString(2, lane);
      try (var rows = sql.executeQuery()) {
        return rows.next();
      }
    }
  }

  private static void validate(String scope) {
    if (scope == null || !scope.matches("plan-[a-f0-9]{64}"))
      throw new IllegalArgumentException("Invalid provider account scope");
  }
}
