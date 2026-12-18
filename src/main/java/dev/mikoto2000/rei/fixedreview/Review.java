package dev.mikoto2000.rei.fixedreview;

import com.fasterxml.jackson.databind.JsonNode;
import dev.mikoto2000.rei.storage.StorageDatabase;
import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import dev.mikoto2000.rei.toolcontract.DelegationProblem.Code;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;

/** Host-owned identifiers. Source text lives only in the protected plan. */
public final class Review {
  private Review() {}

  public record Spec(
      String kind, String target, List<String> paths, List<String> criteria, boolean evaluation) {
    void checkDeclaration() {
      if ("REPOSITORY".equals(kind)) {
        String repository = scope().declaredRepository();
        check(!repository.isBlank() && repository.equals(repository.strip()));
      }
    }

    Scope scope() {
      if (!"REPOSITORY".equals(kind))
        return new Scope(kind, target, null, null, "NOT_APPLICABLE", paths, criteria);
      int pos = target.lastIndexOf('@');
      return new Scope(
          kind,
          null,
          target.substring(0, pos),
          target.substring(pos + 1),
          "UNVERIFIED",
          paths,
          criteria);
    }

    String series(String path) {
      return hash(
          json(
              List.of(
                  kind, kind.equals("REPOSITORY") ? scope().declaredRepository() : target, path)));
    }

    public Spec {
      paths = List.copyOf(paths);
      criteria = List.copyOf(criteria);
      check(
          Set.of("DOCUMENT", "REPOSITORY", "TUTORIAL").contains(kind)
              && (!kind.equals("REPOSITORY")
                  || target != null && target.matches("[^@]+@(?:[0-9a-f]{40}|[0-9a-f]{64})"))
              && valid(target, 256)
              && !paths.isEmpty()
              && paths.size() <= 16
              && paths.stream().distinct().count() == paths.size()
              && paths.stream()
                  .allMatch(p ->
                      valid(p, 512)
                          && !p.contains("\\")
                          && !p.contains(":")
                          && !p.startsWith("/")
                          && java.util.Arrays.stream(p.split("/", -1))
                              .noneMatch(v -> v.isBlank() || v.startsWith(".")))
              && !criteria.isEmpty()
              && criteria.size() <= 32
              && criteria.stream().distinct().count() == criteria.size()
              && criteria.stream().allMatch(v -> valid(v, 256)));
    }
  }

  record Source(String id, String path, String digest, String text) {
    @Override
    public String toString() {
      return "protected review source";
    }
  }

  public record Scope(
      String kind,
      String target,
      String declaredRepository,
      String declaredSha,
      String gitVerification,
      List<String> paths,
      List<String> criteria) {
    public Scope {
      paths = List.copyOf(paths);
      criteria = List.copyOf(criteria);
    }
  }

  public record Material(String source, String path, String digest, String series) {}

  public record Evidence(
      String series,
      int revision,
      String quote,
      int offset,
      String declaredSha,
      String gitVerification) {}

  public record Resolution(
      String path,
      String source,
      String digest,
      String location,
      String quoteHash,
      Evidence evidence,
      String proof,
      boolean eligible) {}

  public record Finding(
      String id,
      int discovered,
      String state,
      String path,
      String source,
      String digest,
      String location,
      String quoteHash,
      String criterion,
      String severity,
      String message,
      Evidence evidence,
      String match,
      List<String> candidates,
      String lifecycle,
      Resolution proposal) {
    public Finding {
      candidates = List.copyOf(candidates);
    }

    Finding transition(String next, String reason, Resolution resolution) {
      return new Finding(
          id,
          discovered,
          next,
          path,
          source,
          digest,
          location,
          quoteHash,
          criterion,
          severity,
          message,
          evidence,
          reason,
          List.of(),
          next.equals("RESOLVED") ? "RESOLVED" : lifecycle,
          resolution);
    }

    Finding confirm(String proof) {
      current(
          "RESOLUTION_PROPOSED".equals(state)
              && proposal != null
              && proposal.eligible()
              && proposal.proof().equals(proof));
      return transition("RESOLVED", "HUMAN_CONFIRMED", proposal);
    }
  }

  public record Page(
      String path,
      String digest,
      List<String> required,
      List<String> explained,
      List<String> environment) {
    public Page {
      required = List.copyOf(required);
      explained = List.copyOf(explained);
      environment = List.copyOf(environment);
    }
  }

  public record Report(
      String conclusion, List<Finding> findings, List<String> unverified, List<Page> pages) {
    public Report(String conclusion, List<Finding> findings, List<String> unverified) {
      this(conclusion, findings, unverified, List.of());
    }

    public Report {
      pages = List.copyOf(pages);
      findings = List.copyOf(findings);
      unverified = List.copyOf(unverified);
    }
  }

  static boolean valid(String text, int max) {
    return text != null
        && !text.isBlank()
        && text.length() <= max
        && text.chars().noneMatch(Character::isISOControl);
  }

  static void check(boolean ok) {
    if (!ok) throw new DelegationProblem(Code.INVALID_INPUT);
  }

  static void current(boolean ok) {
    if (!ok) throw new DelegationProblem(Code.CONFLICT);
  }

  static void allowed(boolean ok) {
    if (!ok) throw new DelegationProblem(Code.EXECUTION_OWNER_DENIED);
  }

  static String json(Object value) {
    try {
      return StorageDatabase.JSON.writeValueAsString(value);
    } catch (IOException e) {
      throw new IllegalStateException("Cannot encode review", e);
    }
  }

  static <T> T parse(String json, Class<T> type) {
    try {
      return StorageDatabase.JSON
          .readerFor(type)
          .with(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
          .with(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .readValue(json);
    } catch (IOException e) {
      throw new DelegationProblem(Code.INVALID_INPUT);
    }
  }

  static String field(JsonNode node, String name, int max) {
    String text = node.path(name).textValue();
    check(valid(text, max));
    return text;
  }

  static String hash(String text) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
