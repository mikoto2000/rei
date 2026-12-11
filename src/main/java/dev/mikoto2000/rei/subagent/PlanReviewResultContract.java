package dev.mikoto2000.rei.subagent;

import dev.mikoto2000.rei.subagent.ChatGptSubAgentBackend.Source;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Validates an external review against its role, exact expected fields and frozen citations. */
public final class PlanReviewResultContract {
  private PlanReviewResultContract() {}

  public static SubAgentOutput verify(
      String output,
      SubAgentDefinition role,
      tools.jackson.databind.JsonNode expected,
      List<Source> sources,
      List<ValidationError> errors,
      boolean semantic) {
    var wrapper = new SubAgentResultParser().parse(output);
    var wrapperFields = new HashSet<String>();
    wrapper.propertyNames().forEach(wrapperFields::add);
    if (!wrapperFields.equals(
        Set.of(
            "subagent",
            "conclusion",
            "findings",
            "proposals",
            "references",
            "unverified",
            "scope")))
      throw new SubAgentValidationException(
          List.of(new ValidationError("/", "Invalid review wrapper")));
    var node = wrapper.get("subagent");
    if (node == null)
      throw new SubAgentValidationException(
          List.of(new ValidationError("/", "Invalid review wrapper")));
    var schema = new SubAgentResultValidator().validate(role, node);
    errors.addAll(schema.errors());
    if (errors.isEmpty()) {
      var result = node.get("result");
      if (!wrapper.path("conclusion").isString()
          || !wrapper.path("conclusion").equals(node.get("summary"))
          || !wrapper.path("findings").isArray()
          || !wrapper.path("proposals").isArray()
          || !wrapper.path("unverified").isArray())
        errors.add(new ValidationError("/", "Review field types or conclusion mismatch"));
      for (String field : List.of("findings", "unverified"))
        if (result.has(field) && !result.get(field).equals(wrapper.get(field)))
          errors.add(new ValidationError("/" + field, "Role result differs from wrapper"));
      var expectedScope =
          tools.jackson.databind.json.JsonMapper.builder()
              .build()
              .valueToTree(sources.stream().map(Source::path).toList());
      if (!expectedScope.equals(wrapper.get("scope")))
        errors.add(new ValidationError("/scope", "Scope does not match supplied materials"));
      expected
          .properties()
          .forEach(entry -> {
            if (!Objects.equals(result.get(entry.getKey()), entry.getValue()))
              errors.add(
                  new ValidationError("/subagent/result", "Expected result condition unmet"));
          });
      validateReferences(wrapper.get("references"), sources, errors);
      if (semantic) {
        errors.addAll(new PlanReviewSemanticValidator().validate(wrapper).issues());
      }
    }
    return errors.isEmpty() ? SubAgentOutput.fromValidated(node) : null;
  }

  private static void validateReferences(
      tools.jackson.databind.JsonNode references,
      List<Source> sources,
      List<ValidationError> errors) {
    if (references == null || !references.isArray()) {
      errors.add(new ValidationError("/result/references", "Reference array required"));
      return;
    }
    var cited = new HashSet<String>();
    for (var reference : references) {
      String id = reference.path("referenceId").asString();
      var source = sources.stream().filter(s -> s.referenceId().equals(id)).findFirst();
      String quote = reference.path("quote").asString();
      if (source.isEmpty()
          || !cited.add(id)
          || quote.isBlank()
          || quote.length() > 2048
          || !source.get().path().equals(reference.path("path").asString())
          || !source.get().sha256().equals(reference.path("sha256").asString())
          || !source.get().content().contains(quote))
        errors.add(
            new ValidationError(
                "/result/references", "Unknown, duplicate or unsupported source reference"));
    }
    if (cited.size() != sources.size())
      errors.add(new ValidationError("/result/references", "Required source not cited"));
  }
}
