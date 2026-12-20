package dev.mikoto2000.rei.subagent.delegation;

import dev.mikoto2000.rei.storage.StoragePeer;
import dev.mikoto2000.rei.storage.ParentBoot;
import java.util.concurrent.*;

/** Overlay insertion point is inside the real second approval callback, before the decision. */
public final class Controls716 {
  static void waiting(ParentBoot boot, Runnable status) throws Exception {
    var gate = new CyclicBarrier(2);
    try (var threads = Executors.newFixedThreadPool(2)) {
      var a = threads.submit(() -> {
        gate.await(5, TimeUnit.SECONDS);
        for (int i = 0; i < 4; i++) {
          long t = System.nanoTime();
          status.run();
          System.out.println("WAITING " + (System.nanoTime()-t));
        }
        return true;
      });
      var b = threads.submit(() -> {
        gate.await(5, TimeUnit.SECONDS);
        for (int i = 0; i < 16; i++) {
          long t = System.nanoTime();
          if (!boot.reviewFence(boot::installed)) throw new AssertionError();
          System.out.println("FENCE " + (System.nanoTime()-t));
        }
        return true;
      });
      a.get(30, TimeUnit.SECONDS);
      b.get(30, TimeUnit.SECONDS);
    }
  }

  public static void main(String[] args) throws Exception {
    var f = new PlanShellExecutionTest();
    f.root = StoragePeer.installation(args[0]);
    long start = System.nanoTime();
    switch (args[1]) {
      case "M05" -> f.oneFixedSource("while-waiting");
      case "delivery" -> f.acceptedReviewProceedsToIndependentImplementationAndMerge();
      case "timer" -> f.goalAndTimerShareTheLastSlot();
      case "dot" -> f.goalAndDotShareTheLastSlot();
      case "dag" -> f.dagUsesOneManagedGrantAndNoExtraExposure("mixed");
      case "multi" -> f.twoReviewedPurposesShareManualAndParentCapacity();
      default -> throw new AssertionError();
    }
    System.out.println("SCENARIO " + (System.nanoTime()-start));
    System.out.println("DONE");
  }
}
