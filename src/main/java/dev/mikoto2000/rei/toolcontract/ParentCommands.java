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

  /** Goal chat always binds its own selection. Empty excludes a generic parent-run Host. */
  ScopedValue<java.util.Optional<Host>> SELECTED = ScopedValue.newInstance();

  /** Dot jobs retain the same execution, storage and revocation boundary as other parents. */
  interface DotInstallation extends Installation {
    <T> T dotFence(Supplier<T> action);

    void dotWitness(String request, String stage, String proof, boolean create);

    void requireUnopenedDot(String receipt, String run);

    void requireDotAbsent(String request, String stage);

    void checkDotClaim(String request, String identity, String claim);

    String dotEpoch();

    String inspectDot(String project, String session, String root, String digest);

    Batch openDot(
        String project,
        String session,
        String parent,
        String task,
        String receipt,
        String revision,
        Runnable current);
  }

  interface Installation extends Authority {
    boolean uses(javax.sql.DataSource source);

    Runnable goalReceipts(
        String project, String session, String goal, String root, int expected, boolean decision);

    String inspectDag(String project, String session, String root, String memoryDigest);

    String dagRoot(String project, String session, String parent, String task, String graph);

    Batch openFiring(
        String project,
        String session,
        String parent,
        String receipt,
        String authority,
        Runnable current);

    /** Run a terminal C rejection only under the installation's no-issuance fence. */
    void rejectUnopenedFiring(String receipt, String run, Runnable reject);

    String inspectFiring(String project, String session, String root, String digest);

    Dag openDag(
        String project,
        String session,
        String parent,
        String task,
        String graph,
        String revision,
        Runnable current);

    ParentCommands openGoal(
        String project, String session, String parent, String task, Origin origin, Runnable active);

    java.util.Map<String, Object> inspectGoal(String project, String session, String root);
  }

  /** Additional constraints owned by a business origin. Never supplied by the model. */
  interface Origin extends Runnable {
    String goalId();

    String authority();

    void registered(String root);

    String expected(long step);

    boolean reserve(
        String receipt,
        String attempt,
        int ordinal,
        String plan,
        java.util.function.BooleanSupplier parent);

    void observe(String receipt, int ordinal, Long total);

    void receive(long step);
  }

  /**
   * Selected only by the installing Host. The binding includes the pinned configuration and
   * disclosure.
   */
  record Member(
      Installation installation,
      Review review,
      String agent,
      String role,
      String profile,
      String backend,
      String task,
      String expected,
      java.util.function.Predicate<Member> accepting) {
    public static Member fixed(
        Installation installation,
        Review review,
        String agent,
        String role,
        String profile,
        String backend,
        String task,
        String expected,
        Runnable current) {
      return new Member(
          installation,
          review,
          agent,
          role,
          profile,
          backend,
          task,
          expected,
          member -> {
            if (member.installation() != installation
                || member.review() != review
                || !agent.equals(member.agent())
                || !role.equals(member.role())
                || !profile.equals(member.profile())
                || !backend.equals(member.backend())
                || !task.equals(member.task())
                || !expected.equals(member.expected())) return false;
            current.run();
            return true;
          });
    }

    public boolean accepts() {
      return accepting.test(this);
    }
  }

  record Review(
      dev.mikoto2000.rei.tooldelivery.ReadingRun owner,
      Call input,
      String binding,
      Runnable current,
      Execute execute) {}

  @FunctionalInterface
  interface Execute {
    String run(dev.mikoto2000.rei.tooldelivery.ReadingRun owner, Child child, Runnable current);
  }

  /** A single, immutable graph on the checkpoint owner. Only a trusted Host can select it. */
  interface Dag extends Batch {
    static String slot(int position, String node) {
      return "dag/v1/" + position + "/" + node;
    }

    void stopNodes(Supplier<List<Integer>> close);
  }

  /** One ordered, frozen set of host slots, independent of any model loop. */
  interface Batch extends ParentCommands {
    String root();

    void registerNodes(List<Call> calls);

    String receipt(int index);

    void seal(String memoryDigest);

    boolean transferPending();

    void locked(Runnable action);

    void project(int index, java.util.function.Consumer<Projection> receive);
  }

  record Projection(String receipt, String child, String reference, String digest, String value) {}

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

    default boolean reserveLocal(java.util.function.BooleanSupplier reserve) {
      return reserveLocal(() -> true, reserve);
    }

    boolean reserveLocal(
        java.util.function.BooleanSupplier available, java.util.function.BooleanSupplier reserve);

    default boolean requiresSuccess() {
      return false;
    }

    void adoptLocal(Object configuration, Runnable check);
  }
}
