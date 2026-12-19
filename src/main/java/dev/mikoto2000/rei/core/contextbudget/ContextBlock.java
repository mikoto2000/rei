package dev.mikoto2000.rei.core.contextbudget;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

/** Immutable copies of source fields. Model output is never a source field. */
public record ContextBlock(
    String id,
    String scope,
    long firstSequence,
    long throughSequence,
    long order,
    List<OriginalMessage> messages,
    String sha256,
    java.util.Map<String, String> references,
    List<SourceSpan> origins,
    boolean unified,
    String originHash) {
  private static final com.fasterxml.jackson.databind.ObjectMapper JSON =
      new com.fasterxml.jackson.databind.ObjectMapper();

  public record SourceSpan(String scope, long firstSequence, long throughSequence) {
    public SourceSpan {
      if (scope == null || scope.isBlank() || firstSequence < 1 || throughSequence < firstSequence)
        throw new IllegalArgumentException("Invalid source span");
    }
  }

  public ContextBlock(
      String id,
      String scope,
      long firstSequence,
      long throughSequence,
      long order,
      List<OriginalMessage> messages,
      String sha256,
      java.util.Map<String, String> references) {
    this(
        id,
        scope,
        firstSequence,
        throughSequence,
        order,
        messages,
        sha256,
        references,
        null,
        false,
        null);
  }

  public record Call(String id, String type, String name, String arguments) {}

  public record Result(String id, String name, String text) {}

  public record OriginalMessage(
      String role, String text, List<Call> calls, List<Result> results, String locator) {
    public OriginalMessage {
      calls = List.copyOf(calls);
      results = List.copyOf(results);
    }
  }

  public ContextBlock {
    messages = List.copyOf(messages);
    origins =
        origins == null || origins.isEmpty()
            ? List.of(new SourceSpan(scope, firstSequence, throughSequence))
            : List.copyOf(origins);
    if (origins.stream()
            .anyMatch(origin ->
                !lineage(scope).equals(lineage(origin.scope()))
                    && !(conversation(scope).equals(conversation(origin.scope()))
                        && origin
                            .scope()
                            .matches(
                                java.util.regex.Pattern.quote(conversation(scope) + "/run/")
                                    + "[^/]+")))
        || origins.stream().distinct().count() != origins.size())
      throw new IllegalArgumentException("Invalid source origins");
    String expectedOriginHash =
        digest(encode(origins) + "\0" + scope + "\0" + firstSequence + ".." + throughSequence);
    if (originHash != null && !originHash.equals(expectedOriginHash))
      throw new IllegalArgumentException("Source origin identity mismatch");
    originHash = expectedOriginHash;
    references = references == null ? java.util.Map.of() : java.util.Map.copyOf(references);
    for (var reference : references.entrySet()) {
      java.util.UUID.fromString(reference.getValue());
      String[] coordinates = reference.getKey().split(":");
      if (coordinates.length != 2) throw new IllegalArgumentException("Invalid source reference");
      int message = Integer.parseInt(coordinates[0]);
      int result = Integer.parseInt(coordinates[1]);
      if (message < 0
          || message >= messages.size()
          || result < 0
          || result >= messages.get(message).results().size())
        throw new IllegalArgumentException("Invalid source reference");
    }
    if (scope == null
        || scope.isBlank()
        || firstSequence < 1
        || throughSequence < firstSequence
        || messages.isEmpty()) throw new IllegalArgumentException("Invalid source block");
    String body = encode(messages);
    String expected = digest(body);
    if (!expected.equals(sha256)
        || !(unified
                ? unifiedIdentity(scope, expected)
                : identity(scope, firstSequence, throughSequence, expected, messages))
            .equals(id)) throw new IllegalArgumentException("Source block identity mismatch");
  }

  static ContextBlock create(
      String scope, long first, long through, List<OriginalMessage> messages) {
    String hash = digest(encode(messages));
    return new ContextBlock(
        identity(scope, first, through, hash, messages),
        scope,
        first,
        through,
        first,
        messages,
        hash,
        java.util.Map.of());
  }

  ContextBlock at(long position) {
    return new ContextBlock(
        id,
        scope,
        firstSequence,
        throughSequence,
        position,
        messages,
        sha256,
        references,
        origins,
        unified,
        originHash);
  }

  ContextBlock withReferences(java.util.Map<String, String> values) {
    return new ContextBlock(
        id,
        scope,
        firstSequence,
        throughSequence,
        order,
        messages,
        sha256,
        values,
        origins,
        unified,
        originHash);
  }

  ContextBlock canonicalMessages(List<OriginalMessage> originals) {
    String hash = digest(encode(originals));
    return new ContextBlock(
        unified
            ? unifiedIdentity(scope, hash)
            : identity(scope, firstSequence, throughSequence, hash, originals),
        scope,
        firstSequence,
        throughSequence,
        order,
        originals,
        hash,
        references,
        origins,
        unified,
        originHash);
  }

  static ContextBlock union(
      ContextBlock primary,
      long order,
      List<OriginalMessage> originals,
      List<SourceSpan> origins,
      java.util.Map<String, String> references) {
    String hash = digest(encode(originals));
    return new ContextBlock(
        unifiedIdentity(primary.scope(), hash),
        primary.scope(),
        primary.firstSequence(),
        primary.throughSequence(),
        order,
        originals,
        hash,
        references,
        origins,
        true,
        null);
  }

  private static String unifiedIdentity(String scope, String hash) {
    return digest("rei-original-union-v2\0" + lineage(scope) + "\0" + hash);
  }

  public String render() {
    return header() + encode(references.isEmpty() ? messages : projectedMessages()) + "\n";
  }

  public String sourceRender() {
    return header() + encode(messages) + "\n";
  }

  private List<Object> projectedMessages() {
    var projected = new java.util.ArrayList<Object>();
    for (int m = 0; m < messages.size(); m++) {
      var original = messages.get(m);
      var results = new java.util.ArrayList<Object>();
      for (int r = 0; r < original.results().size(); r++) {
        var result = original.results().get(r);
        String ref = references.get(m + ":" + r);
        results.add(
            ref == null
                ? result
                : java.util.Map.of(
                    "id",
                    result.id(),
                    "name",
                    result.name(),
                    "rawResultRef",
                    ref,
                    "sha256",
                    digest(result.text())));
      }
      var fields = new java.util.LinkedHashMap<String, Object>();
      fields.put("role", original.role());
      fields.put("text", original.text());
      fields.put("calls", original.calls());
      fields.put("results", results);
      fields.put("locator", original.locator());
      projected.add(fields);
    }
    return List.copyOf(projected);
  }

  static String conversation(String sourceScope) {
    return sourceScope
        .replaceFirst("/after-archive-v2/[^/]+$", "")
        .replaceFirst("/run/[^/]+$", "")
        .replaceFirst("/log$", "");
  }

  static String lineage(String sourceScope) {
    String archive =
        sourceScope.contains("/after-archive-v2/")
            ? sourceScope.substring(sourceScope.indexOf("/after-archive-v2/"))
            : "";
    return conversation(sourceScope) + archive;
  }

  private String header() {
    return "[source "
        + id
        + " scope="
        + scope
        + " sequence="
        + firstSequence
        + ".."
        + throughSequence
        + " sha256="
        + sha256
        + (origins.size() > 1 ? " origins=" + encode(origins) : "")
        + "]\n";
  }

  private static String identity(
      String scope, long first, long through, String hash, List<OriginalMessage> messages) {
    String records =
        messages.stream().allMatch(m -> m.locator() != null && !m.locator().isBlank())
            ? messages.stream()
                .map(OriginalMessage::locator)
                .collect(java.util.stream.Collectors.joining("\0"))
            : first + ".." + through;
    return digest("rei-original-v1\0" + scope + "\0" + records + "\0" + hash);
  }

  static String encode(Object value) {
    try {
      return JSON.writeValueAsString(value);
    } catch (java.io.IOException error) {
      throw new IllegalStateException("Cannot encode source fields", error);
    }
  }

  static String digest(String text) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException impossible) {
      throw new IllegalStateException(impossible);
    }
  }
}
