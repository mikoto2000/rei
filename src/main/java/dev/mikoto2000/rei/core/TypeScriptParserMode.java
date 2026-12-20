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
      if (mode.setting.equals(value)) return mode;
    }
    throw new IllegalArgumentException(
        "rei.repository-map.typescript-parser must be tree-sitter-ng or legacy");
  }

  String cacheVersion() {
    return cacheVersion;
  }
}
