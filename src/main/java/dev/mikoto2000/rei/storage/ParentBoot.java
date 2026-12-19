package dev.mikoto2000.rei.storage;

import static dev.mikoto2000.rei.storage.SqliteDelegationLedger.statement;
import static dev.mikoto2000.rei.storage.SqliteDelegationLedger.update;

import dev.mikoto2000.rei.toolcontract.ParentOrigin;
import dev.mikoto2000.rei.toolcontract.ParentOrigin.Key;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/** Only for an administrator-provisioned private local installation without legacy writers. */
public final class ParentBoot
    implements AutoCloseable, dev.mikoto2000.rei.toolcontract.ParentCommands.DotInstallation {
  final StorageDatabase db;
  final ParentOrigin origin;
  final String id = UUID.randomUUID().toString();
  private final Object mutex = new Object();

  private boolean changing;
  private final java.util.Map<Key, Runnable> live = new java.util.HashMap<>();

  @Override
  public boolean installed() {
    return db.parentBoot().get() == this;
  }

  /**
   * Freeze admissions before taking any config, approval or storage writer. Never hold the start
   * mutex over cancellation callbacks, configuration I/O or publication.
   */
  @Override
  public <T> T change(java.util.function.Supplier<T> update) {
    require(!inside());
    java.util.List<Key> roots;
    synchronized (mutex) {
      require(installed() && !changing);
      verify();
      changing = true;
      roots = java.util.List.copyOf(live.keySet());
    }
    try {
      for (var root : roots) stop(root);
      return update.get();
    } finally {
      synchronized (mutex) {
        changing = false;
      }
    }
  }

  // Only private continuations may reuse a checked scope. No callback can enter guard twice.
  private Key checked;
  private Runnable checkedAuthority;

  void requireScope(Key key, Runnable authority) {
    require(inside() && checked == key && checkedAuthority == authority && !changing && !failed);
  }

  boolean inside() {
    return Thread.holdsLock(mutex);
  }

  <T> T guard(Key key, Runnable authority, java.util.function.Supplier<T> work) {
    require(!inside());
    synchronized (mutex) {
      java.util.Objects.requireNonNull(authority, "Parent authority");
      require(installed() && !changing && live.get(key) == authority);
      active(key);
      authority.run();
      verify();
      checked = key;
      checkedAuthority = authority;
      try {
        return work.get();
      } finally {
        checked = null;
        checkedAuthority = null;
      }
    }
  }

  final ConcurrentHashMap<String, Runnable> children = new ConcurrentHashMap<>();
  private final ImplementationLifetime lifetime;
  private final Path directory;
  private final Path owner;
  private final ParentOwnerLock held;
  private final String binding;
  private final Path identity;
  private final String installation;
  private volatile boolean failed;
  private final Consumer<String> probe;

  public ParentBoot(StorageDatabase db, ParentOrigin origin, Path independent) throws IOException {
    this(db, origin, independent, ignored -> {});
  }

  ParentBoot(StorageDatabase db, ParentOrigin origin, Path independent, Consumer<String> probe)
      throws IOException {
    this.db = db;
    this.origin = origin;
    this.probe = probe;
    var storage = db.storageFile().toRealPath();
    directory = independent.toRealPath();
    lifetime = new ImplementationLifetime(directory);
    require(
        directory.equals(independent.toAbsolutePath().normalize())
            && storage.equals(db.storageFile())
            && !directory.startsWith(storage.getParent())
            && !storage.startsWith(directory));
    installation = ParentActivation.digest(storage.toString());
    owner = storage.resolveSibling(".parent-owner");
    identity = storage.resolveSibling(".parent-owner.identity");
    boolean fresh = Files.notExists(owner, LinkOption.NOFOLLOW_LINKS);
    if (fresh) {
      require(
          Files.notExists(identity, LinkOption.NOFOLLOW_LINKS)
              && Files.notExists(directory.resolve("installation"), LinkOption.NOFOLLOW_LINKS)
              && Files.notExists(directory.resolve("ownership-v1"), LinkOption.NOFOLLOW_LINKS));
      Files.createFile(owner);
    }
    require(Files.isRegularFile(owner, LinkOption.NOFOLLOW_LINKS));
    held = new ParentOwnerLock(owner);
    try {
      String place = ParentActivation.digest(directory.toString());
      if (fresh) {
        require(held.size() == 0);
        // A missing lock file must not turn a restored or damaged installation into a fresh one.
        require(Files.notExists(directory.resolve("installation"), LinkOption.NOFOLLOW_LINKS));
        require(
            db.read(c -> {
              try (var s = c.createStatement();
                  var rs = s.executeQuery("SELECT count(*) FROM delegation_parent_roots")) {
                return rs.next() && rs.getLong(1) == 0;
              }
            }));
        // Require local hard-link identity even on file systems without a public fileKey.
        // Never open/close a second channel to the locked inode on POSIX.
        Files.createLink(identity, owner);
        held.initialize(place);
        record("installation", installation);
      }
      binding = held.binding(storage, directory);
      if (fresh) record("ownership-v1", binding);
      require(held.readOwner().equals(place));
      verify();
      recover();
      require(db.parentBoot().compareAndSet(null, this));
    } catch (IOException | RuntimeException | Error e) {
      held.close();
      throw e;
    }
  }

  static void write(FileChannel out, String value) throws IOException {
    var b = ByteBuffer.wrap(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    while (b.hasRemaining()) out.write(b);
    out.force(true);
  }

  private void record(String name, String value) {
    Path file = directory.resolve(name);
    try {
      if (Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
        require(
            Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                && Files.readString(file).equals(value));
        return;
      }
      try (var out =
          FileChannel.open(file, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
        write(out, value);
      }
    } catch (IOException e) {
      failed = true;
      throw new IllegalStateException("Parent witness unavailable", e);
    }
  }

  void verify() {
    try {
      require(!failed);
      held.verify();
      if (java.io.File.separatorChar == '/')
        require(
            Integer.valueOf(2)
                .equals(Files.getAttribute(owner, "unix:nlink", LinkOption.NOFOLLOW_LINKS)));
      require(
          binding.equals(held.binding(db.storageFile(), directory))
              && Files.isRegularFile(directory.resolve("ownership-v1"), LinkOption.NOFOLLOW_LINKS)
              && Files.readString(directory.resolve("ownership-v1")).equals(binding)
              && Files.isRegularFile(identity, LinkOption.NOFOLLOW_LINKS)
              && Files.isRegularFile(owner, LinkOption.NOFOLLOW_LINKS)
              && Files.isSameFile(identity, owner)
              && Files.isRegularFile(directory.resolve("installation"), LinkOption.NOFOLLOW_LINKS)
              && Files.readString(directory.resolve("installation")).equals(installation)
              && held.readOwner().equals(ParentActivation.digest(directory.toString())));
    } catch (IOException | RuntimeException e) {
      failed = true;
      throw new IllegalStateException("Parent installation unavailable", e);
    }
  }

  static void require(boolean condition) {
    if (!condition) throw new IllegalStateException("Parent activation closed or inconsistent");
  }

  private String name(Key k) {
    return "root-" + ParentActivation.digest(k.root());
  }

  void active(Key k) {
    verify();
    witness(name(k), k);
    require(
        Files.notExists(directory.resolve(name(k) + ".pending"), LinkOption.NOFOLLOW_LINKS)
            && Files.notExists(directory.resolve(name(k) + ".done"), LinkOption.NOFOLLOW_LINKS));
    origin.current(k);
  }

  void childWitness(Key k, String receipt) {
    witness("child-" + receipt, k);
  }

  private void witness(String name, Key k) {
    var path = directory.resolve(name);
    try {
      require(
          Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
              && Files.readString(path).equals(ParentActivation.digest(k)));
    } catch (IOException | RuntimeException e) {
      failed = true;
      throw new IllegalStateException("Parent ownership unknown", e);
    }
  }

  // Read-only diagnostics. A pending record is not proof of an S commit.
  String acceptance(String root) {
    var pending = directory.resolve("root-" + ParentActivation.digest(root) + ".pending");
    try {
      if (Files.isRegularFile(pending, LinkOption.NOFOLLOW_LINKS)
          && Files.readString(pending)
              .equals(ParentActivation.digest(java.util.List.of("stop/v1", root))))
        return "REQUESTED";
      if (!failed && installed() && Files.notExists(pending, LinkOption.NOFOLLOW_LINKS))
        return "NOT_REQUESTED";
    } catch (IOException ignored) {
      return "UNCONFIRMED";
    }
    return "UNCONFIRMED";
  }

  boolean unissued(String receipt) {
    return Files.notExists(directory.resolve("child-" + receipt));
  }

  void issue(Key k, String receipt) {
    record("child-" + receipt, ParentActivation.digest(k));
  }

  /** Close before registration, using the same original checkpoint key as a delayed open. */
  public void stopBeforeOpen(
      String project, String session, String parent, String task, String authority) {
    var root =
        ParentActivation.digest(java.util.List.of("parent/v1", project, session, task, parent));
    stop(new Key(root, project, session, "local-shell", parent, task, authority));
  }

  public ParentActivation openDot(
      String project,
      String session,
      String parent,
      String task,
      String receipt,
      String revision,
      Runnable current) {
    require(receipt.matches("[0-9a-f]{64}") && revision.matches("[0-9a-f]{64}"));
    return openRoot(
        new Key(receipt, project, session, "local-shell", parent, task, "dot/v1/" + revision),
        current,
        null);
  }

  /** The same installation mutex orders review receipts with revocation and stop. */
  public boolean manages(StorageDatabase candidate) {
    return installed() && candidate.parentBoot().get() == this;
  }

  public <T> T reviewFence(java.util.function.Supplier<T> action) {
    return installationFence(action);
  }

  public void reviewWitness(String slot, int version, String hash, boolean create) {
    eventWitness("review-", slot, version, hash, create);
  }

  public void implementationWitness(String slot, int version, String hash, boolean create) {
    eventWitness("implementation-", slot, version, hash, create);
  }

  private void eventWitness(String prefix, String slot, int version, String hash, boolean create) {
    require(inside() && installed() && !changing && slot.matches("[a-f0-9]{64}") && version > 0);
    String name = prefix + slot + "." + version;
    if (hash == null || create)
      require(Files.notExists(directory.resolve(name), LinkOption.NOFOLLOW_LINKS));
    if (hash != null) {
      require(hash.matches("[a-f0-9]{64}"));
      if (create) record(name, hash);
      else checkFile(name, hash);
    }
  }

  public ImplementationLifetime implementationLifetime() {
    return lifetime;
  }

  public void beginImplementation(String key, String image, long now, long expires, long tick) {
    require(inside() && installed() && !changing);
    lifetime.begin(key, image, now, expires, tick);
  }

  public ImplementationLifetime.StopStage implementationStopStage(
      String key, ImplementationLifetime.StopStage advance) {
    require(advance == ImplementationLifetime.StopStage.OPEN || inside() && installed());
    return lifetime.stopStage(key, advance);
  }

  /** Independent, generation-specific stop fence. Never reconstruct a missing business event. */
  public boolean implementationCancelled(String generation, boolean request) {
    require(generation.matches("[a-f0-9]{64}"));
    var file = "implementation-stop-" + generation;
    if (request) {
      require(inside() && installed());
      record(file, generation);
    }
    if (Files.notExists(directory.resolve(file), LinkOption.NOFOLLOW_LINKS)) return false;
    checkFile(file, generation);
    return true;
  }

  /** Only close existing roots for this owner. Delayed open is denied by the business fence. */
  public boolean closeImplementation(String project, String session, String slot) {
    var roots =
        installationFence(() -> {
          var keys =
              db.read(c -> {
                var found = new ArrayList<Key>();
                try (var q =
                        statement(
                            c,
                            "SELECT root,parent,authority FROM delegation_parent_roots WHERE project=? AND session=? AND principal='local-shell' AND owner=?",
                            project,
                            session,
                            slot);
                    var row = q.executeQuery()) {
                  while (row.next()) {
                    var k =
                        new Key(
                            row.getString(1),
                            project,
                            session,
                            "local-shell",
                            row.getString(2),
                            slot,
                            row.getString(3));
                    require(
                        ParentAdmissionProof.implementation(k)
                            && k.root()
                                .equals(
                                    ParentActivation.digest(
                                        java.util.List.of(
                                            "parent/v1", project, session, slot, k.parent()))));
                    found.add(k);
                  }
                }
                return found;
              });
          require(keys.size() <= 1);
          for (var key : live.keySet()) if (key.task().equals(slot)) require(keys.contains(key));
          for (var key : keys)
            if (!live.containsKey(key)) checkFile(name(key), ParentActivation.digest(key));
          return keys;
        });
    for (var key : roots) stop(key);
    return !roots.isEmpty();
  }

  public boolean reviewActive(Key key) {
    require(inside() && installed() && key.authority().startsWith("review/v1/"));
    checkFile(name(key), ParentActivation.digest(key));
    if ("REQUESTED".equals(acceptance(key.root()))) {
      requireStop(key);
      return false;
    }
    require(live.containsKey(key) && "NOT_REQUESTED".equals(acceptance(key.root())));
    return true;
  }

  public String inspectDot(String project, String session, String root, String digest) {
    return inspectBatch(
        project, session, root, java.util.Objects.requireNonNull(digest), "dot/v1/");
  }

  /** Serialize bounded Dot transitions with issuance and config revocation. No worker joins. */
  public <T> T dotFence(java.util.function.Supplier<T> change) {
    return installationFence(change);
  }

  private <T> T installationFence(java.util.function.Supplier<T> change) {
    require(!inside());
    synchronized (mutex) {
      require(installed() && !changing);
      verify();
      return change.get();
    }
  }

  public void checkDotClaim(String request, String identity, String claim) {
    String prefix = "dot-" + ParentActivation.digest(request) + ".";
    checkFile(prefix + "request", identity);
    checkFile(prefix + "claim", claim);
    require(Files.notExists(directory.resolve(prefix + "stop"), LinkOption.NOFOLLOW_LINKS));
  }

  public String dotEpoch() {
    return id;
  }

  /** A request keeps the same one-way witnesses even if S is restored alone. */
  public void dotWitness(String request, String stage, String proof, boolean create) {
    require(
        inside()
            && installed()
            && !changing
            && stage.matches("[a-z]+[0-9]*")
            && proof.matches("[0-9a-f]{64}"));
    String file = "dot-" + ParentActivation.digest(request) + "." + stage;
    if (create) {
      require(Files.notExists(directory.resolve(file), LinkOption.NOFOLLOW_LINKS));
      record(file, proof);
    } else checkFile(file, proof);
  }

  void checkSourceRoot(Key key, String state) {
    checkFile(name(key), ParentActivation.digest(key));
    if ("CLOSED".equals(state)) {
      requireStop(key);
      return;
    }
    require("OPEN".equals(state));
    require(Files.notExists(directory.resolve(name(key) + ".done"), LinkOption.NOFOLLOW_LINKS));
    if (installed()) active(key);
  }

  void recordSourceState(String root, int seq, String proof) {
    requireStateEnd(root, seq);
    record("source-" + root + ".-" + seq, proof);
  }

  String sourceState(String root, int seq) throws IOException {
    require(root.matches("[a-f0-9]{64}") && seq > 0);
    var file = directory.resolve("source-" + root + ".-" + seq);
    if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) return null;
    require(Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && Files.size(file) < 180);
    return Files.readString(file);
  }

  void requireStateEnd(String root, int seq) {
    require(root.matches("[a-f0-9]{64}") && seq > 0);
    require(
        Files.notExists(
            directory.resolve("source-" + root + ".-" + seq), LinkOption.NOFOLLOW_LINKS));
  }

  void requireSourceEnd(String root, int seq) {
    require(root.matches("[a-f0-9]{64}") && seq > 0);
    require(
        Files.notExists(
            directory.resolve("source-" + root + "." + seq), LinkOption.NOFOLLOW_LINKS));
  }

  void sourceProof(String root, int seq, String proof, boolean create) {
    require(inside() && installed() && !changing);
    String file = "source-" + root + "." + seq;
    if (create || proof == null)
      require(Files.notExists(directory.resolve(file), LinkOption.NOFOLLOW_LINKS));
    if (create) record(file, proof);
    else if (proof != null) checkFile(file, proof);
  }

  public void requireDotAbsent(String request, String stage) {
    require(inside() && installed() && stage.matches("[a-z]+[0-9]*"));
    require(
        Files.notExists(
            directory.resolve("dot-" + ParentActivation.digest(request) + "." + stage),
            LinkOption.NOFOLLOW_LINKS));
  }

  public ParentActivation open(
      String project,
      String session,
      String parent,
      String task,
      String authority,
      Runnable current) {
    var root =
        ParentActivation.digest(java.util.List.of("parent/v1", project, session, task, parent));
    require(
        !authority.startsWith("dag/")
            && !authority.startsWith("scheduler/")
            && !authority.startsWith("dot/"));
    var k = new Key(root, project, session, "local-shell", parent, task, authority);
    return openRoot(k, current, null);
  }

  @Override
  public java.util.Map<String, Object> inspectGoal(String project, String session, String root) {
    return ParentDiagnostics.show(
        db, new SqliteDelegationLedger.Scope(project, session, "local-shell"), root);
  }

  @Override
  public String dagRoot(String project, String session, String parent, String task, String graph) {
    return ParentActivation.digest(
        java.util.List.of("dag/v1", project, session, parent, task, graph));
  }

  @Override
  public void rejectUnopenedFiring(String receipt, String run, Runnable reject) {
    require(!inside());
    synchronized (mutex) {
      // A config freeze forbids opening a parent. Proving its absence creates no authority.
      require(installed() && receipt.matches("[0-9a-f]{64}"));
      verify();
      requireUnopenedFiring(receipt, run);
      verify();
      reject.run();
    }
  }

  private void requireUnopenedFiring(String receipt, String run) {
    requireUnopened(receipt, run, "scheduler");
  }

  @Override
  public void requireUnopenedDot(String receipt, String run) {
    require(inside() && installed() && !changing);
    requireUnopened(receipt, run, "dot");
  }

  private void requireUnopened(String receipt, String run, String path) {
    require(live.keySet().stream().noneMatch(k -> k.root().equals(receipt)));
    var child = ParentActivation.digest(java.util.List.of(receipt, path, path + "/v1/0"));
    String root = "root-" + ParentActivation.digest(receipt);
    for (var suffix : java.util.List.of("", ".pending", ".done", ".schedule", ".dot"))
      require(Files.notExists(directory.resolve(root + suffix), LinkOption.NOFOLLOW_LINKS));
    require(Files.notExists(directory.resolve("child-" + child), LinkOption.NOFOLLOW_LINKS));
    origin.requireUnopenedFiring(receipt, run, child);
    require(
        db.read(c -> {
          try (var query =
                  statement(
                      c,
                      """
                      SELECT EXISTS(SELECT 1 FROM delegation_parent_roots WHERE root=? OR parent=?)
                        OR EXISTS(SELECT 1 FROM delegation_parent_admissions WHERE root=? OR receipt=?)
                        OR EXISTS(SELECT 1 FROM delegation_parent_stops WHERE root=?)
                        OR EXISTS(SELECT 1 FROM delegation_parent_delivery WHERE receipt=?)
                        OR EXISTS(SELECT 1 FROM delegation_attempts WHERE activation=?)
                        OR EXISTS(SELECT 1 FROM delegation_grant_debits WHERE activation=?)
                        OR EXISTS(SELECT 1 FROM delegation_grant_uses WHERE activation=?)
                        OR EXISTS(SELECT 1 FROM delegation_parent_usage WHERE activation=?)
                      """,
                      receipt,
                      run,
                      receipt,
                      child,
                      receipt,
                      child,
                      receipt,
                      receipt,
                      receipt,
                      receipt);
              var row = query.executeQuery()) {
            return row.next() && row.getInt(1) == 0;
          }
        }));
  }

  @Override
  public ParentActivation openFiring(
      String project,
      String session,
      String parent,
      String receipt,
      String authority,
      Runnable current) {
    require(receipt.matches("[0-9a-f]{64}") && authority.matches("scheduler/v1/[0-9a-f]{64}"));
    // The owner of snapshots and grants remains the delegator. The service is bound in C and
    // authority.
    return openRoot(
        new Key(receipt, project, session, "local-shell", parent, receipt, authority),
        current,
        null);
  }

  @Override
  public ParentActivation openDag(
      String project,
      String session,
      String parent,
      String task,
      String graph,
      String revision,
      Runnable current) {
    var root = dagRoot(project, session, parent, task, graph);
    return openRoot(
        new Key(
            root,
            project,
            session,
            "local-shell",
            parent,
            task,
            "dag/v1/" + graph + "/" + revision),
        current,
        null);
  }

  @Override
  public ParentActivation openGoal(
      String project,
      String session,
      String parent,
      String task,
      dev.mikoto2000.rei.toolcontract.ParentCommands.Origin source,
      Runnable active) {
    // A single managed start per Goal. A rollback, new claim or checkpoint cannot mint another
    // root.
    String root = ParentActivation.digest(java.util.List.of("goal/v1", project, source.goalId()));
    var key = new Key(root, project, session, "local-shell", parent, task, source.authority());
    return openRoot(
        key,
        () -> {
          active.run();
          source.run();
        },
        source);
  }

  private ParentActivation openRoot(
      Key k, Runnable current, dev.mikoto2000.rei.toolcontract.ParentCommands.Origin source) {
    require(!inside());
    synchronized (mutex) {
      verify();
      require(!changing && installed());
      current.run();
      verify();
      if (ParentAdmissionProof.scheduled(k)) requireUnopenedFiring(k.root(), k.parent());
      if (ParentAdmissionProof.dot(k)) requireUnopenedDot(k.root(), k.parent());
      require(Files.notExists(directory.resolve(name(k))));
      record(name(k), ParentActivation.digest(k));
      try {
        origin.register(k);
        if (source != null) {
          source.registered(k.root());
          origin.verifyGoal(k, java.util.List.of());
        }
        db.transaction(c -> {
          require(
              update(
                      c,
                      """
                      INSERT INTO delegation_parent_roots(root,project,session,principal,parent,authority,owner,boot,state)
                      VALUES(?,?,?,?,?,?,?,?,'OPEN')
                      """,
                      k.root(),
                      k.project(),
                      k.session(),
                      k.principal(),
                      k.parent(),
                      k.authority(),
                      k.task(),
                      id)
                  == 1);
          return null;
        });
        live.put(k, current);
        return new ParentActivation(this, k, current, source);
      } catch (RuntimeException e) {
        failed = true;
        throw new IllegalStateException("Cannot create parent root", e);
      }
    }
  }

  @Override
  public boolean uses(javax.sql.DataSource source) {
    return origin.uses(source);
  }

  @Override
  public Runnable goalReceipts(
      String project, String session, String goal, String root, int expected, boolean decision) {
    require(
        !inside()
            && ParentActivation.digest(java.util.List.of("goal/v1", project, goal)).equals(root));
    verify();
    require(installed());
    var k =
        db.read(c -> {
          try (var q =
                  statement(
                      c,
                      """
                      SELECT parent,owner,authority FROM delegation_parent_roots
                      WHERE root=? AND project=? AND session=? AND principal='local-shell'
                      """,
                      root,
                      project,
                      session);
              var r = q.executeQuery()) {
            require(r.next());
            return new Key(
                root,
                project,
                session,
                "local-shell",
                r.getString(1),
                r.getString(2),
                r.getString(3));
          }
        });
    require(k.authority().startsWith("goal/v2/"));
    witness(name(k), k);
    if (decision || Files.exists(directory.resolve(name(k) + ".done"))) requireStop(k);
    var items = ParentAdmissionProof.read(db, k, decision ? new java.util.HashSet<>() : null);
    for (var item : items) childWitness(k, item.receipt());
    return () -> require(!failed && installed() && origin.verifyGoal(k, items) == expected);
  }

  private void requireStop(Key k) {
    String request = ParentActivation.digest(java.util.List.of("stop/v1", k.root()));
    var done = directory.resolve(name(k) + ".done");
    try {
      require(
          "REQUESTED".equals(acceptance(k.root()))
              && Files.isRegularFile(done, LinkOption.NOFOLLOW_LINKS)
              && Files.readString(done).equals(request));
    } catch (IOException e) {
      throw new IllegalStateException("Goal stop proof unavailable", e);
    }
    long revision = origin.confirmedRevision(k.root(), request);
    require(
        db.read(c -> {
          try (var q =
                  statement(
                      c,
                      """
                      SELECT 1 FROM delegation_parent_roots r JOIN delegation_parent_stops s USING(root)
                      WHERE r.root=? AND r.state='CLOSED' AND r.epoch=2 AND r.stop_version=1
                        AND s.version=r.stop_version AND s.request=? AND s.origin_revision=?
                      """,
                      k.root(),
                      request,
                      revision);
              var row = q.executeQuery()) {
            return row.next();
          }
        }));
  }

  void checkGoal(Key k) {
    var items = ParentAdmissionProof.read(db, k, null);
    for (var item : items) childWitness(k, item.receipt());
    origin.verifyGoal(k, items);
  }

  private void recover() throws IOException {
    var roots =
        db.read(c -> {
          var found = new ArrayList<Key>();
          try (var s = c.createStatement();
              var rs =
                  s.executeQuery(
                      "SELECT root,project,session,principal,parent,owner,authority FROM delegation_parent_roots")) {
            while (rs.next())
              found.add(
                  new Key(
                      rs.getString(1),
                      rs.getString(2),
                      rs.getString(3),
                      rs.getString(4),
                      rs.getString(5),
                      rs.getString(6),
                      rs.getString(7)));
          }
          return found;
        });
    var expected = new java.util.HashSet<String>();
    var scopes = new java.util.HashSet<String>();
    HostReceipts.recover(this, expected);
    for (Key k : roots) {
      expected.add(name(k));
      if (k.authority().startsWith("dag/v1/") || ParentAdmissionProof.single(k)) {
        ParentAdmissionProof.verifyBatch(db, k, scopes);
        if (Files.exists(directory.resolve(name(k) + ".done"), LinkOption.NOFOLLOW_LINKS))
          requireStop(k);
        else if (db.read(
                c ->
                    GrantBook.count(
                        c, "SELECT count(*) FROM delegation_parent_stops WHERE root=?", k.root()))
            > 0) require("REQUESTED".equals(acceptance(k.root())));
      }
      if (k.authority().startsWith("goal/")) {
        try {
          origin.verifyGoal(k, ParentAdmissionProof.read(db, k, scopes));
          if (Files.exists(directory.resolve(name(k) + ".done"))) requireStop(k);
        } catch (RuntimeException e) {
          throw new IllegalStateException("Goal recovery conflict", e);
        }
      } else if (Files.exists(directory.resolve(name(k) + ".done"))) {
        String done = Files.readString(directory.resolve(name(k) + ".done"));
        require(origin.closed(k.root(), done));
        require(
            db.read(c -> {
              try (var q =
                      statement(
                          c, "SELECT request FROM delegation_parent_stops WHERE root=?", k.root());
                  var row = q.executeQuery()) {
                return row.next() && done.equals(row.getString(1));
              }
            }));
      }
      require(Files.readString(directory.resolve(name(k))).equals(ParentActivation.digest(k)));
      db.read(c -> {
        try (var s =
                statement(
                    c, "SELECT receipt FROM delegation_parent_admissions WHERE root=?", k.root());
            var r = s.executeQuery()) {
          while (r.next()) {
            var file = "child-" + r.getString(1);
            require(Files.readString(directory.resolve(file)).equals(ParentActivation.digest(k)));
            expected.add(file);
          }
        }
        return null;
      });
    }
    try (var files = Files.list(directory)) {
      files
          .map(p -> java.util.Objects.requireNonNull(p.getFileName()).toString())
          .filter(f -> f.startsWith("child-") || f.startsWith("root-") || f.startsWith("source-"))
          .forEach(
              f -> require(expected.contains(f.startsWith("source-") ? f : f.split("[.]")[0])));
    }
    for (Key k : roots) stop(k);
  }

  // A stop before open needs a tombstone. Once registered, losing the original root proof
  // must not turn a stop into a new proof of ownership, even during the same boot.
  private boolean reviewRegistered(Key k, String request) {
    if (!k.authority().startsWith("review/v1/") && !ParentAdmissionProof.implementation(k))
      return false;
    var state =
        db.read(c -> {
          try (var q =
                  statement(c, "SELECT state FROM delegation_parent_roots WHERE root=?", k.root());
              var row = q.executeQuery()) {
            return row.next() ? row.getString(1) : "ABSENT";
          }
        });
    if (ParentAdmissionProof.implementation(k)
        && (state.equals("CLOSED") || state.equals("OPEN"))
        && origin.pendingStop(k, request)
        && Files.notExists(directory.resolve(name(k) + ".done"), LinkOption.NOFOLLOW_LINKS)) {
      checkFile(name(k), ParentActivation.digest(k));
      checkFile(name(k) + ".pending", request);
      // C intent follows the pending proof. Never recreate it, even if the S close rolled back.
      return true;
    }
    if (state.equals("CLOSED")
        || origin.closed(k.root(), request)
        || !Files.notExists(directory.resolve(name(k) + ".done"), LinkOption.NOFOLLOW_LINKS)) {
      requireStop(k);
      checkFile(name(k), ParentActivation.digest(k));
    }
    if (live.containsKey(k)) require(!state.equals("ABSENT"));
    return !state.equals("ABSENT");
  }

  void stop(Key k) {
    require(!Thread.holdsLock(mutex));
    String request = ParentActivation.digest(java.util.List.of("stop/v1", k.root()));
    synchronized (mutex) {
      verify();
      boolean registeredReview = reviewRegistered(k, request);
      try {
        if (!registeredReview) record(name(k), ParentActivation.digest(k));
        record(name(k) + ".pending", request);
        probe.accept("pending");
        long revision = origin.intent(k, request);
        probe.accept("intent");
        db.transaction(c -> {
          update(
              c,
              """
              INSERT INTO delegation_parent_roots(root,project,session,principal,parent,authority,owner,boot,state)
              VALUES(?,?,?,?,?,?,?,?,'OPEN') ON CONFLICT(root) DO NOTHING
              """,
              k.root(),
              k.project(),
              k.session(),
              k.principal(),
              k.parent(),
              k.authority(),
              k.task(),
              id);
          int changed =
              update(
                  c,
                  """
                  UPDATE delegation_parent_roots SET epoch=epoch+1,stop_version=stop_version+1,state='CLOSED',revision=revision+1
                  WHERE root=? AND owner=? AND parent=? AND authority=? AND epoch=1 AND stop_version=0 AND state='OPEN'
                  """,
                  k.root(),
                  k.task(),
                  k.parent(),
                  k.authority());
          if (changed == 1)
            require(
                update(
                        c,
                        "INSERT INTO delegation_parent_stops(root,version,request,origin_revision,reason) VALUES(?,1,?,?,'PARENT_CLOSED')",
                        k.root(),
                        request,
                        revision)
                    == 1);
          else
            try (var s =
                    statement(
                        c,
                        "SELECT 1 FROM delegation_parent_stops s JOIN delegation_parent_roots r USING(root) WHERE s.root=? AND request=? AND origin_revision=? AND r.state='CLOSED'",
                        k.root(),
                        request,
                        revision);
                var r = s.executeQuery()) {
              require(r.next());
            }
          return null;
        });
        probe.accept("closed");
        origin.confirm(k, request);
        require(origin.closed(k.root(), request));
        record(name(k) + ".done", request);
        live.remove(k);
      } catch (RuntimeException | Error error) {
        // A durable pending fence already denies active() and a second open. Let the same
        // implementation owner present that stop again after a transient persistence error.
        if (!ParentAdmissionProof.implementation(k) || !"REQUESTED".equals(acceptance(k.root())))
          failed = true;
        throw error;
      }
    }
    deliver(k, request);
  }

  private record Child(String receipt, String attempt) {}

  void stopChild(Key key, String receipt) {
    Child target =
        db.read(c -> {
          try (var s =
                  statement(
                      c,
                      "SELECT attempt FROM delegation_parent_admissions WHERE root=? AND receipt=? AND path='dag'",
                      key.root(),
                      receipt);
              var rows = s.executeQuery()) {
            return new Child(receipt, rows.next() ? rows.getString(1) : null);
          }
        });
    cancelChild(key, target);
  }

  private Runnable cancelChild(Key k, Child child) {
    if (child.attempt() != null)
      new SqliteDelegationLedger(db)
          .stop(
              new SqliteDelegationLedger.Scope(k.project(), k.session(), k.principal()),
              child.attempt());
    Runnable cancel = children.remove(child.receipt());
    if (cancel != null) cancel.run();
    return cancel;
  }

  private void deliver(Key k, String request) {
    if (k.authority().startsWith("source/v1/")) {
      String attempt =
          db.read(c ->
              GrantBook.text(
                  c, "SELECT attempt FROM delegation_host_calls WHERE root=?", k.root()));
      if (attempt != null)
        new SqliteDelegationLedger(db)
            .stop(
                new SqliteDelegationLedger.Scope(k.project(), k.session(), k.principal()),
                attempt,
                this);
    }
    var remaining =
        db.transaction(c -> {
          update(
              c,
              """
              INSERT INTO delegation_parent_delivery(receipt,request,state)
              SELECT receipt,?,'PENDING' FROM delegation_parent_admissions WHERE root=? ON CONFLICT DO NOTHING
              """,
              request,
              k.root());
          var pending = new ArrayList<Child>();
          try (var s =
                  statement(
                      c,
                      "SELECT receipt,attempt FROM delegation_parent_admissions JOIN delegation_parent_delivery USING(receipt) WHERE request=? AND state='PENDING'",
                      request);
              var rows = s.executeQuery()) {
            while (rows.next()) pending.add(new Child(rows.getString(1), rows.getString(2)));
          }
          return pending;
        });
    probe.accept("enumerated");
    for (var child : remaining) {
      Runnable cancel = cancelChild(k, child);
      db.transaction(c ->
          update(
              c,
              "UPDATE delegation_parent_delivery SET state=? WHERE receipt=? AND request=?",
              cancel == null ? "FENCED" : "CANCEL_REQUESTED",
              child.receipt(),
              request));
      probe.accept("delivered");
    }
  }

  @Override
  public void close() throws IOException {
    require(!inside());
    synchronized (mutex) {
      require(!changing);
      failed = true;
      if (db.parentBoot().compareAndSet(this, null)) {
        held.close();
      }
    }
  }

  private static String batchExtension(Key k) {
    if (ParentAdmissionProof.implementation(k)) return ".implementation";
    if (ParentAdmissionProof.dot(k)) return ".dot";
    return ParentAdmissionProof.scheduled(k) ? ".schedule" : ".dag";
  }

  public String inspectImplementation(String project, String session, String root, String digest) {
    return inspectBatch(
        project, session, root, java.util.Objects.requireNonNull(digest), "implementation/v1/");
  }

  void sealBatch(Key k, String memoryDigest) {
    require(inside() && k == checked && memoryDigest.matches("[0-9a-f]{64}"));
    var batch = batchDigest(k);
    if (ParentAdmissionProof.single(k)) {
      var usage = scheduleUsage(k);
      record(
          name(k) + batchExtension(k),
          memoryDigest + "." + usage.seal(batch, usage.observed()) + "." + usage.observed());
    } else record(name(k) + ".dag", memoryDigest + "." + batch);
  }

  private record ScheduleUsage(long observed, long reflected) {
    String seal(String batch, long minimum) {
      return ParentActivation.digest(
          java.util.List.of("scheduler-proof/v2", batch, minimum, reflected));
    }
  }

  // One physical slot. Preserve unknown (-1) and allow later accounting only above the sealed
  // floor.
  private ScheduleUsage scheduleUsage(Key key) {
    return db.read(c -> {
      try (var query =
              statement(
                  c,
                  """
                  SELECT CASE WHEN a.attempt IS NULL THEN a.local_tokens ELSE o.observed_tokens END, COALESCE(u.tokens,-1)
                  FROM delegation_parent_admissions a LEFT JOIN delegation_operations o ON o.attempt_id=a.attempt
                  LEFT JOIN delegation_parent_usage u ON u.operation=o.id AND u.activation=a.child
                  WHERE a.root=? AND a.path=? AND a.adopted=1 AND a.version=1
                    AND (a.attempt IS NULL OR (o.state='TERMINAL' AND u.operation IS NOT NULL))
                  """,
                  key.root(),
                  ParentAdmissionProof.path(key));
          var row = query.executeQuery()) {
        require(row.next());
        long amount = row.getLong(1);
        boolean missing = row.wasNull();
        long reflected = row.getLong(2);
        long observed = missing ? -1L : amount;
        require(amount >= 0 && reflected <= observed && !row.next());
        return new ScheduleUsage(observed, reflected);
      }
    });
  }

  private String batchDigest(Key k) {
    var hash = ParentActivation.digest(k);
    checkFile(name(k), hash);
    var admissions =
        ParentAdmissionProof.batch(db, k, receipt -> checkFile("child-" + receipt, hash));
    return ParentActivation.digest(
        java.util.List.of(
            ParentAdmissionProof.implementation(k)
                ? "implementation-proof/v1"
                : ParentAdmissionProof.dot(k)
                    ? "dot-proof/v1"
                    : ParentAdmissionProof.scheduled(k) ? "scheduler-proof/v1" : "dag-proof/v1",
            origin.dagHistory(k),
            admissions));
  }

  void checkFile(String name, String value) {
    var file = directory.resolve(name);
    try {
      require(
          Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
              && value.equals(Files.readString(file)));
    } catch (IOException error) {
      throw new IllegalStateException("DAG evidence unavailable", error);
    }
  }

  // This read does not acquire a live lease, issue a witness or scan unrelated Grant histories.
  @Override
  public String inspectDag(String project, String session, String root, String memoryDigest) {
    return inspectBatch(project, session, root, memoryDigest, "dag/v1/");
  }

  @Override
  public String inspectFiring(String project, String session, String root, String digest) {
    return inspectBatch(
        project, session, root, java.util.Objects.requireNonNull(digest), "scheduler/v1/");
  }

  private String inspectBatch(
      String project, String session, String root, String memoryDigest, String prefix) {
    // Only a nested read of a closed schedule under the rejection fence is needed while frozen.
    boolean rejectionRead = inside() && prefix.equals("scheduler/v1/") && checked == null;
    synchronized (mutex) {
      if (!installed() || (changing && !rejectionRead) || failed) return "UNVERIFIED";
      try {
        verify();
        var k =
            db.read(c -> {
              try (var query =
                      statement(
                          c,
                          """
                          SELECT parent,owner,authority,state FROM delegation_parent_roots
                          WHERE root=? AND project=? AND session=? AND principal='local-shell'
                          """,
                          root,
                          project,
                          session);
                  var row = query.executeQuery()) {
                require(row.next() && row.getString(3).startsWith(prefix));
                return new Key(
                    root,
                    project,
                    session,
                    "local-shell",
                    row.getString(1),
                    row.getString(2),
                    row.getString(3));
              }
            });
        var file = directory.resolve(name(k) + batchExtension(k));
        if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS) || live.containsKey(k))
          return "UNVERIFIED";
        requireStop(k);
        require(Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS));
        String sealed = Files.readString(file);
        require(memoryDigest == null || sealed.startsWith(memoryDigest + "."));
        if (ParentAdmissionProof.dot(k) || ParentAdmissionProof.implementation(k))
          ParentAdmissionProof.verifyBatch(db, k, new java.util.HashSet<>());
        var batch = batchDigest(k);
        if (ParentAdmissionProof.single(k)
            && sealed.matches("[0-9a-f]{64}[.][0-9a-f]{64}[.](-1|[0-9]{1,19})")) {
          var usage = scheduleUsage(k);
          long minimum = Long.parseLong(sealed.substring(130));
          require(
              sealed.substring(65, 129).equals(usage.seal(batch, minimum))
                  && usage.observed() >= minimum);
        } else {
          require(!ParentAdmissionProof.dot(k) && !ParentAdmissionProof.implementation(k));
          // Existing v1 files and DAG evidence are never rewritten.
          require(
              sealed.matches("[0-9a-f]{64}[.][0-9a-f]{64}") && sealed.substring(65).equals(batch));
        }
        return "MATCHED";
      } catch (RuntimeException | IOException unavailable) {
        return "INCONSISTENT";
      }
    }
  }
}
