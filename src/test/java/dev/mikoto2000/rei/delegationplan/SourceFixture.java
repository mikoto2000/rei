package dev.mikoto2000.rei.delegationplan;

import dev.mikoto2000.rei.chatgpt.PlanAppServerClient;
import dev.mikoto2000.rei.checkpoint.PersistentCheckpointRepository;
import dev.mikoto2000.rei.checkpoint.CheckpointProperties;
import dev.mikoto2000.rei.storage.ParentBoot;
import dev.mikoto2000.rei.storage.ParentActivation;
import dev.mikoto2000.rei.storage.StorageDatabase;
import dev.mikoto2000.rei.tooldelivery.ReadingRun;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.assertj.core.api.Assertions.assertThat;

public final class SourceFixture implements SourceDisclosure.Authority, AutoCloseable {
 private final ParentBoot boot;
 private final PersistentCheckpointRepository repo;
 private final JdbcClient sql;
 private final String mode;
 private final Instant end;
 private PlanAppServerClient.Launcher runtime;
 private ParentActivation activation;
 public SourceFixture(Path root, StorageDatabase db,Clock clock,String mode) throws Exception {
 this.mode=mode;
 this.end=clock.instant().plusSeconds(240);
 var data=new DriverManagerDataSource("jdbc:sqlite:"+root.resolve("source.db"));
 repo=new PersistentCheckpointRepository(data,new CheckpointProperties());
 sql=JdbcClient.create(data);
 boot=new ParentBoot(db,repo.parentOrigin(),java.nio.file.Files.createDirectory(root.resolve("independent")));
 }
 public void install(PlanShellExecution plans,PlanAppServerClient.Launcher launcher){
 runtime=launcher;
 plans.installSource(this);
 }
 public PlanAppServerClient.Launcher launcher(){return runtime;}
 public ParentBoot authority(){return boot;}
 public String profile(){return "personal";}
 public boolean preapproved(){return !"source-unauthorized".equals(mode);}
 public SourceDisclosure.Rights current(){
 return new SourceDisclosure.Rights(true,!"source-unauthorized".equals(mode),true,true,true,"source-limit".equals(mode)?1:2,30000,end);
 }
 public ParentActivation select(ReadingRun owner,String agent,String plan){
 assertThat(agent).isEqualTo("inspect");
 String parent=owner.runId(),project=owner.projectId(),session=owner.conversationId();
 assertThat(session).isEqualTo("test-shell");
 sql.sql("INSERT INTO checkpoint_heads(project,task,revision) VALUES(?,'task',1)").param(project).update();
 String snapshot;
 try{
 snapshot=StorageDatabase.JSON.writeValueAsString(Map.of("sessionId",session,"runId",parent,"originalRunId",parent,"status","RUNNING"));
 }catch(java.io.IOException e){throw new AssertionError(e);}
 sql.sql("INSERT INTO checkpoint_revisions(project,task,revision,event,snapshot,created) VALUES(?,'task',1,'start',?,'now')").param(project).param(snapshot).update();
 assertThat(repo.acquire(project,"task",parent)).isTrue();
 activation=boot.open(project,session,parent,"task","source/v1/"+plan,()->{});
 return activation;
 }
 public void checkpoint(String point){System.out.println(mode+" "+point);}
 public void close() throws java.io.IOException {boot.close();}
}