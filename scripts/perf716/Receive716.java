package dev.mikoto2000.rei.implementation;

import dev.mikoto2000.rei.storage.StoragePeer;
import java.util.List;
import java.util.concurrent.*;

/** Two contenders use the same artifact, evaluation and real registration. No ref update. */
public final class Receive716 {
  public static void main(String[] args) throws Exception {
    var f = new ImplementationWorkflowTest();
    f.temp = StoragePeer.installation(args[0]);
    try {
      f.setup();
      long start = System.nanoTime();
      f.tested();
      String evaluation = f.cli(0, "evaluate", f.artifact).path("evaluation").asText();
      System.out.println("EVALUATED " + (System.nanoTime() - start));
      var gate = new CyclicBarrier(2);
      try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
        var futures = List.of(f.service(), f.service()).stream().map(s -> executor.submit(() -> {
          gate.await(20, TimeUnit.SECONDS);
          long t = System.nanoTime();
          int code;
          try {
            s.execute(f.owner, "accept", f.request, 1, List.of(f.artifact, evaluation));
            code = 0;
          } catch (Evidence.Failure failure) {
            code = failure.code;
          }
          System.out.println("RACE " + (System.nanoTime() - t) + "," + code);
          return code;
        })).toList();
        var codes = new java.util.TreeSet<Integer>();
        for (var task : futures) codes.add(task.get(90, TimeUnit.SECONDS));
        if (!codes.equals(java.util.Set.of(0, 6))) throw new AssertionError(codes);
      }
      if (f.c.sql("SELECT count(*) FROM implementation_events WHERE state='ACCEPTED'")
          .query(Integer.class).single() != 1) throw new AssertionError("duplicate acceptance");
      f.git.refs(f.base, f.base);
    } finally {
      f.close();
    }
    System.out.println("DONE");
  }
}
