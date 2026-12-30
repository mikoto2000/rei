package dev.mikoto2000.rei.application.project;

import dev.mikoto2000.rei.core.project.ProjectContext;
import dev.mikoto2000.rei.core.project.ProjectRegistry;
import java.util.List;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * プロジェクト検索条件のユースケースを実現する。
 *
 * <p>Read registered identities without changing the Shell's current project.
 */
@org.springframework.stereotype.Service("webProjectQueryService")
@org.springframework.context.annotation.Lazy
public final class ProjectQueryService implements dev.mikoto2000.rei.secretary.SecretaryProjects {
  /** プロジェクト一覧。 */
  private final Supplier<List<ProjectContext>> listProjects;

  private final Predicate<String> registeredProject;

  /** Shell and Backend share the registered identity query without changing current selection. */
  @org.springframework.beans.factory.annotation.Autowired
  public ProjectQueryService(
      @org.springframework.beans.factory.annotation.Value("${rei.data-dir}") String directory) {
    this(new ProjectRegistry(java.nio.file.Path.of(directory).resolve("projects.json")));
  }

  /** 指定された値や利用先を使って、ProjectQueryServiceを初期化する。 */
  public ProjectQueryService(ProjectRegistry projects) {
    this.listProjects = projects::list;
    this.registeredProject = id -> projects.resolveById(id).isPresent();
  }

  /**
   * プロジェクトの照会で受け渡すプロジェクト要約を表す。
   *
   * @param id 識別子
   * @param name 名前
   * @param path パス
   */
  public record ProjectSummary(String id, String name, String path) {}

  /** 条件に合う対象を一覧にして、呼び出し元が参照できるようにする。 */
  public List<ProjectSummary> list() {
    return listProjects.get().stream()
        .map(project -> new ProjectSummary(project.id(), project.name(), project.root().toString()))
        .toList();
  }

  @Override
  public List<String> registeredProjectIds() {
    return list().stream().map(ProjectSummary::id).toList();
  }

  /** Resolve a registered identity without returning its filesystem location. */
  public boolean registered(String id) {
    return registeredProject.test(id);
  }
}
