package dev.mikoto2000.rei.core.contextbudget;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

/** Production repository. Legacy summary text has no read or fallback path. */
public final class SelectionHistoryRepository extends ConversationSummaryRepository {
  private final java.util.function.Function<String, String> read;
  private final java.util.function.ToLongFunction<String> legacy;
  private final Commit write;
  private final java.util.function.ToLongFunction<String> sourceThrough;
  private static final com.fasterxml.jackson.databind.ObjectMapper JSON =
      new com.fasterxml.jackson.databind.ObjectMapper()
          .registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule());

  @FunctionalInterface
  public interface Commit {
    void save(
        String scope,
        long expectedRevision,
        long revision,
        long through,
        String record,
        String legacyPath,
        String state,
        java.util.Map<String, String> sourceConversations,
        Runnable verifySources);
  }

  /**
   * Optional guarded commit capability; ordinary Commit lambdas retain their contract. The
   * repeatable guard must be side-effect-free and is checked under the writer lock, after source
   * verification, and immediately before physical commit.
   */
  @FunctionalInterface
  public interface GuardedCommit extends Commit {
    void saveGuarded(
        String scope,
        long expectedRevision,
        long revision,
        long through,
        String record,
        String legacyPath,
        String state,
        java.util.Map<String, String> sourceConversations,
        Runnable verifySources,
        Runnable beforeCommit);

    @Override
    default void save(
        String scope,
        long expectedRevision,
        long revision,
        long through,
        String record,
        String legacyPath,
        String state,
        java.util.Map<String, String> sourceConversations,
        Runnable verifySources) {
      saveGuarded(
          scope,
          expectedRevision,
          revision,
          through,
          record,
          legacyPath,
          state,
          sourceConversations,
          verifySources,
          () -> {});
    }
  }

  private final Path root;

  public SelectionHistoryRepository(
      Path root,
      java.util.function.Function<String, String> read,
      java.util.function.ToLongFunction<String> legacy,
      Commit write) {
    this(root, read, legacy, write, scope -> Long.MAX_VALUE);
  }

  public SelectionHistoryRepository(
      Path root,
      java.util.function.Function<String, String> read,
      java.util.function.ToLongFunction<String> legacy,
      Commit write,
      java.util.function.ToLongFunction<String> sourceThrough) {
    super(root);
    this.sourceThrough = sourceThrough;
    this.root = root.toAbsolutePath().normalize();
    this.read = read;
    this.legacy = legacy;
    this.write = write;
  }

  public long sourceThrough(String scope) {
    return sourceThrough.applyAsLong(scope);
  }

  public void requireSourceRange(String scope, long through) {
    if (through > sourceThrough.applyAsLong(scope))
      throw new ContextCompressionException(ContextCompressionException.Reason.SOURCE_UNAVAILABLE);
  }

  public ContextSelectionSnapshot snapshot(String scope) {
    String record = read.apply(scope);
    if (record == null)
      return new ContextSelectionSnapshot(
          1,
          scope,
          0,
          0,
          legacy.applyAsLong(legacyPath(scope)),
          "PENDING",
          List.of(),
          Instant.EPOCH);
    try {
      var snapshot = JSON.readValue(record, ContextSelectionSnapshot.class);
      if (!scope.equals(snapshot.scope()))
        throw new IllegalStateException("Context selection scope mismatch");
      return snapshot;
    } catch (java.io.IOException error) {
      throw new IllegalStateException("Cannot read original history selection", error);
    }
  }

  @Override
  public ConversationSummary read(String scope) {
    var selected = snapshot(scope);
    return selected.revision() == 0
        ? ConversationSummary.empty()
        : new ConversationSummary(
            BlockSelector.render(selected.blocks()),
            selected.throughSequence(),
            selected.updatedAt());
  }

  @Override
  public void save(String scope, ConversationSummary ignored) {
    throw new IllegalStateException(
        "Free-text summaries cannot be stored by the selection repository");
  }

  public ContextSelectionSnapshot commit(
      String scope, ContextSelectionSnapshot expected, List<ContextBlock> blocks, long through) {
    if (blocks.stream().anyMatch(b -> !b.references().isEmpty()))
      throw new IllegalStateException("Referenced sources require verification at commit");
    return commit(scope, expected, blocks, through, () -> {});
  }

  public ContextSelectionSnapshot commit(
      String scope,
      ContextSelectionSnapshot expected,
      List<ContextBlock> blocks,
      long through,
      Runnable verifySources) {
    return commit(scope, expected, blocks, through, verifySources, null);
  }

  public ContextSelectionSnapshot commit(
      String scope,
      ContextSelectionSnapshot expected,
      List<ContextBlock> blocks,
      long through,
      Runnable verifySources,
      Runnable beforeCommit) {
    requireSourceRange(scope, through);
    if (!scope.equals(expected.scope()) || through <= expected.throughSequence())
      throw new IllegalArgumentException("Invalid selection cursor");
    var next =
        new ContextSelectionSnapshot(
            1,
            scope,
            expected.revision() + 1,
            through,
            expected.legacyThrough(),
            through < expected.legacyThrough() ? "PARTIAL" : "COMPLETE",
            blocks,
            Instant.now());
    var conversations = new java.util.HashMap<String, String>();
    for (String source : blocks.stream().map(ContextBlock::scope).distinct().toList()) {
      String conversation = ContextBlock.conversation(source);
      Path directory = ContextFiles.directory(root, conversation);
      String project =
          directory.equals(root.resolve("state/context"))
              ? ""
              : root.relativize(directory).getName(1).toString();
      conversations.put(ContextFiles.key(conversation), project);
    }
    try {
      String encoded = JSON.writeValueAsString(next);
      if (beforeCommit != null) {
        if (!(write instanceof GuardedCommit guarded))
          throw new IllegalStateException("Selection storage does not support guarded commits");
        guarded.saveGuarded(
            scope,
            expected.revision(),
            next.revision(),
            through,
            encoded,
            legacyPath(scope),
            next.state(),
            conversations,
            verifySources,
            beforeCommit);
      } else
        write.save(
            scope,
            expected.revision(),
            next.revision(),
            through,
            encoded,
            legacyPath(scope),
            next.state(),
            conversations,
            verifySources);
    } catch (java.io.IOException error) {
      throw new IllegalStateException("Cannot persist original history selection", error);
    }
    return next;
  }

  /** The legacy sequence floor can be read without decoding any saved selection blocks. */
  long legacySequenceFloor(String scope) {
    return legacy.applyAsLong(legacyPath(scope));
  }

  private String legacyPath(String scope) {
    return root.relativize(
            ContextFiles.directory(root, scope)
                .resolve("summaries/" + ContextFiles.key(scope) + ".json"))
        .toString()
        .replace('\\', '/');
  }
}
