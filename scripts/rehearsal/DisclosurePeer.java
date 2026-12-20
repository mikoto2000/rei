package dev.mikoto2000.rei.subagent.delegation;

import dev.mikoto2000.rei.storage.StoragePeer;

/** Reuse the production path with local peer and synthetic human responses only. */
public final class DisclosurePeer {
  public static void main(String[] args) throws Exception {
    var root = StoragePeer.installation(args[0]);
    var shell = new PlanShellExecutionTest();
    shell.root = root;
    shell.oneFixedSource(args[1]);
    var source = new org.springframework.jdbc.datasource.DriverManagerDataSource(
        "jdbc:sqlite:" + shell.root.resolve("memory.db"));
    new dev.mikoto2000.rei.subagent.DurableSubAgentRepository(source, java.time.Clock.systemUTC());
    System.out.println("PRODUCT");
  }
}
