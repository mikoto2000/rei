package dev.mikoto2000.rei.modeloptions;

/** Controlled configuration guidance without endpoint values or credentials. */
public final class ResponsesConfigurationException extends IllegalStateException {
  @java.io.Serial private static final long serialVersionUID = 1L;

  /** Build a safe diagnostic containing only supported configuration names and constraints. */
  public ResponsesConfigurationException() {
    this("rei.llm.features の対象用途（chat / output-limit-planner）について、", "");
  }

  public static ResponsesConfigurationException forImportanceScoring() {
    return new ResponsesConfigurationException(
        "rei.context-compression.summary-model-feature で選んだ rei.llm.features の設定について、",
        "server-capabilities と対象 model-capabilities の responses（supported）、");
  }

  private ResponsesConfigurationException(String usage, String declarations) {
    super(
        "Responses の接続設定が対応条件と一致しません。"
            + usage
            + declarations
            + "base-url（OpenAI）、model、api-key、fallback-to-default（false）、"
            + "endpoint-generation（1）、reasoning-replay（encrypted）、max-tools（36）、"
            + "supported-settings（reasoning-effort）、temperature（未指定）と"
            + " rei.llm.read-timeout（120秒以上）を確認し、変更後は再起動してください。");
  }
}
