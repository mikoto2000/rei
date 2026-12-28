package dev.mikoto2000.rei.core.project;

import java.nio.file.Path;

/**
 * プロジェクトを外部の接続先へ依頼する窓口。
 *
 * <p>Selection owned by one client/session. Retain this object across that client's requests.
 */
public final class ProjectClient {
  /** サービス。 */
  final ProjectService service;

  /** Readers capture all three values in one read. Writers synchronize on this client. */
  record Selection(Path root, String sessionId, long epoch) {}

  volatile Selection selection;

  /** プロジェクトごとの作業環境で用いる選択内容基準時刻を返す。 */
  public long selectionEpoch() {
    return selection.epoch();
  }

  /** 指定された値や利用先を使って、ProjectClientを初期化する。 */
  ProjectClient(ProjectService service, Path startup) {
    this.service = service;
    this.selection = new Selection(startup, null, 0);
  }

  /** 必要な対象を利用できるよう、プロジェクトクライアントの利用を開始する。 */
  public ProjectClientScope open() {
    return ProjectClientScope.open(this);
  }
}
