package dev.mikoto2000.rei.core;

/** Backend startup policy for TypeScript source indexing. */
public enum TypeScriptParserMode {
  TREE_SITTER_NG("tree-sitter-ng", "tree-sitter-ng-v1"),
  LEGACY("legacy", "legacy-v1");

  private final String setting;
  private final String cacheVersion;

  TypeScriptParserMode(String setting, String cacheVersion) {
    this.setting = setting;
    this.cacheVersion = cacheVersion;
  }

  static TypeScriptParserMode fromConfig(String value) {
    for (var mode : values()) {
      if (mode.setting.equals(value)) return mode.requireSupportedPlatform();
    }
    throw new IllegalArgumentException(
        "rei.repository-map.typescript-parser must be tree-sitter-ng or legacy");
  }

  TypeScriptParserMode requireSupportedPlatform() {
    if (this == TREE_SITTER_NG) {
      String architecture = System.getProperty("os.arch", "");
      if ("aarch64".equalsIgnoreCase(architecture) || "arm64".equalsIgnoreCase(architecture)) {
        throw new IllegalArgumentException(
            "tree-sitter-ng is outside the V1 support scope on ARM64. "
                + "Remove rei.repository-map.typescript-parser or set it to legacy, "
                + "clear any REI_REPOSITORY_MAP_TYPESCRIPT_PARSER override, and restart the Backend.");
      }
    }
    return this;
  }

  String cacheVersion() {
    return cacheVersion;
  }
}
