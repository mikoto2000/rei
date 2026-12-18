package dev.mikoto2000.rei.fixedreview;

import static org.assertj.core.api.Assertions.assertThat;

import dev.mikoto2000.rei.checkpoint.*;
import dev.mikoto2000.rei.core.policy.ApprovalCommand;
import dev.mikoto2000.rei.delegationplan.PlanShellExecution;
import dev.mikoto2000.rei.storage.*;
import dev.mikoto2000.rei.testsupport.AdjustableClock;
import dev.mikoto2000.rei.tooldelivery.ReadingRun;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import picocli.CommandLine;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

public final class ReviewFixture {
  private final String mode;
  private static final JsonMapper JSON=JsonMapper.builder().build();
  private ReviewService service;
  private ReadingRun selected;
  private ApprovalCommand approvals;
  private final AtomicReference<Boolean> enabled=new AtomicReference<>(true);

  public ReviewFixture(String mode){this.mode=mode;}

  public Map<String,Object> response(JsonNode input,Map<String,Object> normal){
    var result=new HashMap<>(normal);
    result.put("findings",List.of(Map.of("message","unsupported","location","docs/a.md:1",
        "criterion","accuracy","severity","high","referenceId","source-1")));
    return result;
  }

  private JsonNode call(int expected,String...args){
    var out=new StringWriter();
    var cli=new CommandLine(new ReviewCommand(service,()->selected)).setOut(new PrintWriter(out,true));
    int status=cli.execute(args);
    assertThat(status).as(Arrays.toString(args)+" "+out).isEqualTo(expected);
    return JSON.readTree(out.toString()).path("data");
  }

  public void exercise(Path root,StorageDatabase db,PlanShellExecution plans,AdjustableClock clock,
      ReadingRun owner,ApprovalCommand approval,List<String> wire,AtomicReference<Runnable> onReceipt, CommandLine shell) throws Exception{
    var source=new DriverManagerDataSource("jdbc:sqlite:"+root.resolve("review.db"));
    var repo=new PersistentCheckpointRepository(source,new CheckpointProperties());
    selected=owner;
    approvals=approval;
    try(var boot=new ParentBoot(db,repo.parentOrigin(),Files.createDirectory(root.resolve("independent")))){
      var changes=new dev.mikoto2000.rei.core.TextChangeSetService(
          new dev.mikoto2000.rei.core.TextChangeSetRepository(source));
      service=new ReviewService(source,boot,plans,clock,run->enabled.get()?
          new ReviewService.Selection(owner.projectId(),owner.conversationId(),owner.projectRoot().toString(),
          "local-shell",1,Long.MAX_VALUE,"inspect","personal",null):null,changes::reviewProposal);
      String id=call(0,"request","input-1","--target","v1","--source","docs/a.md","--criterion","accuracy").path("id").asString();
      var ticket=call(0,"plan",id,"--rev","1","--profile","personal").path("plan");
      String plan=ticket.path("plan").asString();
      call(3,"run",id,"--rev","1","--plan",plan);
      assertThat(wire).isEmpty();
      assertThat(new CommandLine(approvals).execute("approve",ticket.path("approval").asString())).isZero();
      Files.writeString(owner.projectRoot().resolve("docs/a.md"),"edited");
      assertThat(shell.execute("run","--plan",plan)).isNotZero();
      var done=call(0,"run",id,"--rev","1","--plan",plan);
      assertThat(done.path("state").asString()).isEqualTo("REVIEWABLE");
      assertThat(wire).singleElement().asString().contains("original").doesNotContain("edited");
      String digest=done.path("digest").asString();
      call(6,"accept",id,"--rev","1","--digest","f".repeat(64));
      call(0,"accept",id,"--rev","1","--digest",digest);
      call(0,"accept",id,"--rev","1","--digest",digest);
      assertThat(call(0,"run",id,"--rev","1","--plan",plan).path("state").asString()).isEqualTo("ACCEPTED");
      assertThat(wire).hasSize(1);
    }
  }
}
