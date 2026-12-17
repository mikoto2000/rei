package dev.mikoto2000.rei.dot;

import static dev.mikoto2000.rei.dot.DotRequestRepository.Delivery;
import static dev.mikoto2000.rei.dot.DotRequestRepository.Owner;
import static dev.mikoto2000.rei.dot.DotRequestRepository.document;
import static dev.mikoto2000.rei.dot.DotRequestRepository.hosted;
import static dev.mikoto2000.rei.dot.DotRequestRepository.json;
import static dev.mikoto2000.rei.dot.DotRequestRepository.parentAvailable;
import static dev.mikoto2000.rei.dot.DotRequestRepository.update;

import dev.mikoto2000.rei.toolcontract.ParentCommands;
import dev.mikoto2000.rei.toolcontract.ParentCommands.DotInstallation;
import java.util.Map;

/** Read through the original request, its one fixed member and the original submission. */
record DotJob(
    Owner owner,
    Delivery fixed,
    String identity,
    boolean published,
    boolean waiting,
    long revision,
    boolean stopped,
    String proof,
    String acknowledgement,
    String reviewed,
    DotReviews reviews,
    String adopted,
    String notified,
    String resumed,
    String usage,
    String exposure,
    String attempt,
    int reserved,
    boolean usageUnknown,
    String admission,
    String response) {

  static String origin(Owner owner, String receipt) {
    return hash(
        "local-shell",
        owner.id(),
        owner.project(),
        owner.session(),
        owner.root(),
        owner.run(),
        owner.expires(),
        receipt);
  }

  static String ownerKey(Owner owner) {
    return hash(
        owner.id(),
        owner.project(),
        owner.session(),
        owner.root(),
        owner.run(),
        owner.task(),
        owner.dependency(),
        owner.expires());
  }

  static String hash(Object... fields) {
    return DotRequestRepository.digest(json(java.util.Arrays.asList(fields)));
  }

  static void require(boolean ok) {
    if (!ok) throw new DotException("DOT_RECEIPT_UNVERIFIED");
  }

  static String proof(Delivery fixed, ParentCommands.Projection output, String fingerprint) {
    return hash(
        fixed, output.receipt(), output.child(), output.reference(), output.digest(), fingerprint);
  }

  static DotJob read(DotRequestRepository repo, String project, String id) {
    return hosted(
        id,
        () ->
            repo.inspect(c -> {
              Owner owner = DotRequestRepository.owner(c, project, id);
              try (var st =
                  c.prepareStatement(
                      """
                      SELECT q.*,m.*,r.submission,r.fingerprint,r.result,r.receipt AS acknowledgement,
                      a.attempt,a.local_tokens,a.local_unknown,o.observed_tokens,o.state AS operation_state,
                      coalesce(shell.reserved,a.local_reserved) AS reserved
                      FROM dot_requests q JOIN dot_members m ON m.request=q.id
                      LEFT JOIN dot_receipts r ON r.request=q.id
                      LEFT JOIN delegation_parent_admissions a ON a.root=m.receipt AND a.path='dot'
                      LEFT JOIN delegation_shell_activations shell ON shell.attempt=a.attempt
                      LEFT JOIN delegation_operations o ON o.attempt_id=a.attempt
                      WHERE q.id=? AND q.project=? AND q.delivery='HOST' AND m.ordinal=0
                      """)) {
                st.setString(1, id);
                st.setString(2, project);
                try (var row = st.executeQuery()) {
                  require(row.next());
                  var delivery =
                      new Delivery(
                          row.getString("generation"),
                          row.getString("receipt"),
                          row.getString("member"),
                          row.getString("role"),
                          row.getString("definition"),
                          row.getString("epoch"));
                  String identity =
                      hash(
                          id,
                          project,
                          owner.session(),
                          owner.root(),
                          owner.run(),
                          owner.task(),
                          owner.dependency(),
                          owner.expires(),
                          row.getString("authority"),
                          row.getString("creation_fingerprint"),
                          row.getString("publication"),
                          delivery);
                  String proof = row.getString("proof");
                  if (proof != null) {
                    require(
                        row.getString("result") != null
                            && delivery.generation().equals(row.getString("submission")));
                    String fingerprint = hash(delivery, row.getString("result"));
                    require(
                        fingerprint.equals(row.getString("fingerprint"))
                            && proof.equals(
                                hash(
                                    delivery,
                                    row.getString("admission"),
                                    row.getString("child"),
                                    row.getString("response"),
                                    row.getString("digest"),
                                    fingerprint)));
                    require(
                        id.equals(document(row.getString("acknowledgement")).get("request_id")));
                  }
                  String reviewed = row.getString("reviewed");
                  var reviews =
                      DotReviews.read(owner, proof, reviewed, row.getString("review_note"));
                  String adopted = row.getString("adopted"), notified = row.getString("notified");
                  if (adopted != null)
                    require(
                        reviewed != null
                            && "VERIFIED".equals(owner.validation())
                            && adopted.equals(
                                hash(identity, proof, reviewed, row.getString("acknowledgement"))));
                  if (notified != null)
                    require(
                        adopted != null
                            && notified.equals(hash(adopted, owner.dependency(), owner.run())));
                  String attempt = row.getString("attempt");
                  String observed =
                      row.getString(attempt == null ? "local_tokens" : "observed_tokens");
                  var job =
                      new DotJob(
                          owner,
                          delivery,
                          identity,
                          row.getInt("published") == 2,
                          parentAvailable(c, owner)
                              && row.getInt("published") == 2
                              && (row.getLong("checkpoint") == 0 && row.getString("claim") == null
                                  || row.getLong("checkpoint") > 0
                                      && delivery.receipt().equals(row.getString("claim"))
                                      && row.getLong("lease") > repo.clock.millis()),
                          row.getLong("checkpoint"),
                          row.getInt("stopped") != 0,
                          proof,
                          row.getString("acknowledgement"),
                          reviewed,
                          reviews,
                          adopted,
                          notified,
                          row.getString("resumed"),
                          observed == null ? "UNKNOWN" : observed,
                          attempt == null
                              ? "NONE"
                              : java.util.Objects.toString(
                                  row.getString("operation_state"), "UNCONFIRMED"),
                          attempt,
                          row.getInt("reserved"),
                          observed == null || attempt == null && row.getInt("local_unknown") != 0,
                          row.getString("admission"),
                          row.getString("digest"));
                  require(!row.next());
                  return job;
                }
              }
            }));
  }

  String claim(DotResumeService service, long version) {
    return hash(identity, version, service.snapshot(owner, version, false));
  }

  void check(DotInstallation boot, DotResumeService service) {
    String id = owner.id();
    boot.dotWitness(id, "origin", origin(owner, fixed.receipt()), false);
    boot.dotWitness(hash("run", owner.run()), "issuance", origin(owner, fixed.receipt()), false);
    boot.dotWitness(id, "request", identity, false);
    service.binding(owner);
    if (published) boot.dotWitness(id, "published", identity, false);
    else boot.requireDotAbsent(id, "published");
    if (revision == 0 && "REJECTED".equals(owner.status()))
      boot.dotWitness(id, "reject", hash(identity, owner.status()), false);
    else if (!"EXPIRED".equals(owner.status())) boot.requireDotAbsent(id, "reject");
    boot.dotWitness(id, "owner", ownerKey(owner), false);
    if (stopped) boot.dotWitness(id, "stop", ownerKey(owner), false);
    else boot.requireDotAbsent(id, "stop");
    if (revision != 0) boot.dotWitness(id, "claim", claim(service, revision), false);
    else boot.requireDotAbsent(id, "claim");
    reviews.check(this, boot);
    if (proof == null) boot.requireDotAbsent(id, "submission");
    if (proof != null) {
      boot.dotWitness(id, "submission", hash(proof, acknowledgement), false);
      require(
          "MATCHED"
              .equals(boot.inspectDot(owner.project(), owner.session(), fixed.receipt(), proof)));
    }
    if (adopted != null) boot.dotWitness(id, "adopt", adopted, false);
    else boot.requireDotAbsent(id, "adopt");
    if (notified != null) boot.dotWitness(id, "notify", notified, false);
    else boot.requireDotAbsent(id, "notify");
  }

  void mark(DotRequestRepository repo, DotInstallation boot, boolean notify) {
    String value =
        notify
            ? hash(adopted, owner.dependency(), owner.run())
            : repo.inspect(c -> {
              try (var q = c.prepareStatement("SELECT receipt FROM dot_receipts WHERE request=?")) {
                q.setString(1, owner.id());
                try (var result = q.executeQuery()) {
                  require(result.next());
                  return hash(identity, proof, reviewed, result.getString(1));
                }
              }
            });
    boot.dotWitness(owner.id(), notify ? "notify" : "adopt", value, true);
    repo.transaction(c -> {
      require(parentAvailable(c, owner) && owner.expires() > repo.clock.millis());
      int changed =
          notify
              ? update(
                  c,
                  "UPDATE dot_members SET notified=? WHERE request=? AND stopped=0 AND notified IS NULL AND adopted IS NOT NULL",
                  value,
                  owner.id())
              : update(
                  c,
                  "UPDATE dot_members SET adopted=? WHERE request=? AND stopped=0 AND adopted IS NULL AND reviewed IS NOT NULL",
                  value,
                  owner.id());
      require(changed == 1);
      repo.audit(
          c, owner.id(), owner.project(), "rei-dot", notify ? "NOTIFY" : "ADOPT", "CONFIRMED");
      return null;
    });
  }

  Map<String, Object> diagnostic(String integrity) {
    var values = new java.util.LinkedHashMap<String, Object>();
    values.put("schema_version", 1);
    values.put("project_id", owner.project());
    values.put("request_id", owner.id());
    values.put("owner_session", owner.session());
    values.put("parent_run", owner.run());
    values.put("principal", "local-shell");
    values.put("claimed_revision", revision);
    values.put("submitted", proof != null);
    values.put("submission", proof == null ? null : fixed.generation());
    values.put("job", fixed.receipt());
    values.put("generation", fixed.generation());
    values.put("delivery", "HOST");
    values.put("member", fixed.member());
    values.put("role", fixed.role());
    values.put("ordinal", 0);
    values.put("status", owner.status());
    values.put("validation_status", owner.validation());
    values.put("stopped", stopped);
    values.put("response_version", proof == null ? 0 : 1);
    values.put("review_revision", reviews.history().size());
    values.put("adopted", adopted != null);
    values.put("notified", notified != null);
    values.put("resumed", resumed != null);
    values.put("observed_tokens", usage);
    values.put("unknown_usage", usageUnknown);
    values.put("reserved", reserved);
    values.put("external_unconfirmed", attempt != null && !"TERMINAL".equals(exposure));
    values.put("admission", admission);
    values.put("response_digest", response);
    values.put("operation", exposure);
    values.put("attempt", attempt);
    values.put("integrity", integrity);
    return values;
  }
}
