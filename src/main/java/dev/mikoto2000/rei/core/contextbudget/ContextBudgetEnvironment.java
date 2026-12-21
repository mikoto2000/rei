package dev.mikoto2000.rei.core.contextbudget;

import java.util.HashMap;
import java.util.Map;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.boot.env.DefaultPropertiesPropertySource;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

/** Resolves legacy context budget aliases before configuration properties are bound. */
public final class ContextBudgetEnvironment implements EnvironmentPostProcessor, Ordered {
  private static final Map<String, String> ALIASES =
      Map.of(
          "model-context-limit", "REI_CONTEXT_MODEL_LIMIT",
          "threshold", "REI_CONTEXT_COMPRESSION_THRESHOLD",
          "hard-limit", "REI_CONTEXT_HARD_LIMIT");

  @Override
  public int getOrder() {
    return ConfigDataEnvironmentPostProcessor.ORDER + 1;
  }

  @Override
  public void postProcessEnvironment(
      ConfigurableEnvironment environment, SpringApplication application) {
    var overrides = new HashMap<String, Object>();
    ALIASES.forEach((key, alias) -> {
      var value = environment.getProperty(alias);
      if (value != null) overrides.put("rei.context-compression." + key, value);
    });
    if (overrides.isEmpty()) return;

    // Keep explicit Spring properties ahead of the aliases, as with the packaged YAML.
    var sources = environment.getPropertySources();
    var source = new MapPropertySource("reiContextBudgetAliases", overrides);
    if (sources.contains(DefaultPropertiesPropertySource.NAME))
      sources.addBefore(DefaultPropertiesPropertySource.NAME, source);
    else sources.addLast(source);
  }
}
