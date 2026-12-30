package dev.mikoto2000.rei.toolcontract;

/** 固定のファイル結果上限案内でターンを終えたことを表す。 */
public final class FileResultBudgetNotice extends RuntimeException {
  @java.io.Serial private static final long serialVersionUID = 4471993267354323346L;

  /** 生成済みの固定の利用者向け案内だけを保持する。 */
  public FileResultBudgetNotice(String notice) {
    super(notice);
  }
}
