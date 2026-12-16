package dev.mikoto2000.rei.temporal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.mikoto2000.rei.checkpoint.CheckpointProperties;
import dev.mikoto2000.rei.checkpoint.PersistentCheckpointRepository;
import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.core.policy.ToolPermissionProperties;
import dev.mikoto2000.rei.storage.ParentBoot;
import dev.mikoto2000.rei.storage.StorageDatabase;
import dev.mikoto2000.rei.subagent.delegation.DelegationAdministration;
import dev.mikoto2000.rei.subagent.delegation.ScheduledReview;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

public final class ScheduleFixture implements AutoCloseable {
  final StorageDatabase db;
  final AgentRunContext owner;
  final Path proof;
  final DriverManagerDataSource source;
  final JdbcClient c;
  final PersistentCheckpointRepository checkpoints;
  ParentBoot boot;
  final PersistentAgentScheduler timers;
  final AgentScheduleDispatcher dispatcher;
  final ScheduleDelegations service;
  Instant now=Instant.parse("2026-12-17T00:00:00Z");
  boolean revoked;
  AgentRunContext viewer;
  String id;

  public ScheduleFixture(Path root,StorageDatabase db,AgentRunContext owner) throws Exception {
    this.db=db;
    this.owner=owner;
    viewer=owner;
    proof=Files.createDirectory(root.resolve("schedule-proof"));
    source=new DriverManagerDataSource("jdbc:sqlite:"+root.resolve("timer.db"));
    c=JdbcClient.create(source);
    checkpoints=new PersistentCheckpointRepository(source,new CheckpointProperties());
    boot=new ParentBoot(db,checkpoints.parentOrigin(),proof);
    timers=new PersistentAgentScheduler(source,new Clock(){
      public ZoneId getZone(){return ZoneOffset.UTC;}
      public Clock withZone(ZoneId zone){throw new UnsupportedOperationException();}
      public Instant instant(){return now;}
    });
    dispatcher=new AgentScheduleDispatcher(timers,new AgentSchedulerProperties(true),
      new ToolPermissionProperties(true,null,null,null),(e,done)->{throw new AssertionError("chat fallback");});
    service=new ScheduleDelegations(timers,boot,()->viewer,(who,actor,policy)->{
      if(revoked||!who.equals(owner)||!actor.equals("rei-scheduler")||!policy.equals("policy1"))
        throw new IllegalStateException("revoked");
    },Runnable::run);
  }

  public void close() throws java.io.IOException { boot.close(); }

  int count(String sql){
    return db.read(connection->{
      try(var s=connection.createStatement();var rows=s.executeQuery(sql)){
        rows.next();return rows.getInt(1);
      }
    });
  }

  void schedule(dev.mikoto2000.rei.toolcontract.ParentCommands.Review review){
    id=service.register(review,"policy1",now.plusSeconds(3600),
        action->timers.scheduleInterval(Duration.ofMinutes(1),2,action,owner.conversationId()));
    assertThat(timers.list(owner.projectId())).isEmpty();
    assertThatThrownBy(()->timers.activate(owner.projectId(),id)).isInstanceOf(RuntimeException.class);
    viewer=new AgentRunContext("other","other",owner.projectRoot(),owner.projectId());
    assertThatThrownBy(()->service.show(id)).isInstanceOf(RuntimeException.class);
    assertThatThrownBy(()->service.activate(id)).isInstanceOf(RuntimeException.class);
    viewer=owner;
    service.activate(id);
    now=now.plusSeconds(600);
  }

  static final String ROOTS="SELECT count(*) FROM delegation_parent_roots";
  static final String CHILDREN="SELECT count(*) FROM delegation_parent_admissions WHERE path='scheduler'";
  static final String RUN="SELECT run FROM agent_schedule_firings WHERE generation=1";

  public void http(dev.mikoto2000.rei.delegationplan.PlanShellExecution plans,
      dev.mikoto2000.rei.toolcontract.StandingPlanDispatch.Input input,Path source,java.util.List<String> wire,
      java.util.concurrent.atomic.AtomicReference<Runnable> onReceipt,String mode,Runnable shrink,java.util.concurrent.Callable<?> revoke)
      throws Exception {
    if(mode.equals("wrong")){
      assertThatThrownBy(()->plans.scheduled(owner,boot,input)).isInstanceOf(RuntimeException.class);
      assertThat(wire).hasSize(2);
      assertThat(count(ROOTS)).isZero();
      return;
    }
    var fixed=plans.scheduled(owner,boot,input);
    schedule(fixed);
    Files.writeString(source,"changed-after-selection");
    if(mode.equals("policy")) shrink.run();
    if(mode.equals("revoke")) revoke.call();
    if(mode.equals("stop")) onReceipt.set(()->service.stop(id,c.sql(RUN).query(String.class).single()));
    dispatcher.tick();
    var run=c.sql(RUN).query(String.class).single();
    var first=service.reconcile(id,run);
    int issued=java.util.Set.of("policy","revoke").contains(mode)?0:1;
    assertThat(wire).as(mode+" "+first).hasSize(2+issued);
    if(issued==1)assertThat(wire.getLast()).contains("original").doesNotContain("changed-after-selection");
    boolean ok=java.util.Set.of("ok","lifetime").contains(mode);
    if(ok)assertThat(first.toString()).contains("MATCHED","scheduler","34");
    if(mode.equals("disconnect"))assertThat(first.toString()).contains("UNKNOWN","unconfirmedExternal=1");
    service.reconcile(id,run);
    assertThat(wire).hasSize(2+issued);
    now=now.plusSeconds(120);
    dispatcher.tick();
    int total=mode.equals("ok")?2:issued;
    assertThat(wire).as(service.show(id).toString()).hasSize(2+total);
    assertThat(count("SELECT count(*) FROM delegation_grant_debits d JOIN delegation_parent_admissions a ON a.attempt=d.attempt_id AND a.root=d.activation WHERE a.path='scheduler'")).isEqualTo(total);
    assertThat(count("SELECT count(*) FROM delegation_operations WHERE attempt_id IN (SELECT attempt FROM delegation_parent_admissions WHERE path='scheduler')")).isEqualTo(total);
    assertThat(count(CHILDREN+" AND adopted=1 AND version=1")).isEqualTo(ok?total:0);
    assertThat(c.sql("SELECT count(*) FROM agent_schedule_history WHERE status='COMPLETED'").query(Integer.class).single()).isEqualTo(ok?total:0);
  }

  public static void local(Path root,StorageDatabase db,AgentRunContext owner,DelegationAdministration admin,
      AtomicInteger calls,String mode) throws Exception {
    try(var f=new ScheduleFixture(root,db,owner)){
      f.schedule(ScheduledReview.local(owner,admin,f.boot,"review","Inspect"));
      f.localScenario(mode,calls);
    }
  }

  private void checkShell(String run){
    var projects=org.mockito.Mockito.mock(dev.mikoto2000.rei.core.project.ProjectService.class);
    org.mockito.Mockito.when(projects.currentContext()).thenReturn(new dev.mikoto2000.rei.core.project.ProjectContext(owner.projectId(),"test",owner.projectRoot()));
    org.mockito.Mockito.when(projects.currentSessionId()).thenReturn(owner.conversationId());
    var text=new java.io.StringWriter();
    var shell=new picocli.CommandLine(new TimerCommand(timers,projects,dispatcher)).setOut(new java.io.PrintWriter(text,true));
    assertThat(shell.execute("show",id,"--format","json")).isZero();
    assertThat(text.toString()).contains("rei.delegation/v1","MATCHED",run).doesNotContain("Inspect","summary");
    text.getBuffer().setLength(0);
    org.mockito.Mockito.when(projects.currentSessionId()).thenReturn("other");
    assertThat(shell.execute("history",id,"--format","json")).isEqualTo(3);
    assertThat(text.toString()).doesNotContain(run,"MATCHED");
  }

  private void localScenario(String mode,AtomicInteger calls) throws Exception {
    if(mode.equals("budget")){
      db.transaction(connection->{
        try(var cmd=connection.createStatement()){
          cmd.execute("CREATE TRIGGER lost BEFORE UPDATE OF local_reserved ON delegation_parent_admissions WHEN NEW.local_reserved=1 BEGIN SELECT RAISE(ABORT,'reserve failed'); END");
        }
        return null;
      });
    }
    if(mode.equals("claim")||mode.equals("finish"))
      c.sql("CREATE TRIGGER fail BEFORE INSERT ON agent_schedule_history WHEN NEW.status='"
        +(mode.equals("claim")?"RUNNING":"COMPLETED")+"' BEGIN SELECT RAISE(ABORT,'fault'); END").update();
    if(mode.equals("policy")) revoked=true;
    if(mode.equals("missing")) {
      new AgentScheduleDispatcher(new PersistentAgentScheduler(source, Clock.fixed(now,ZoneOffset.UTC)),
        new AgentSchedulerProperties(true),new ToolPermissionProperties(true,null,null,null),
        (e,done)->{throw new AssertionError();}).tick();
    }
    dispatcher.tick();
    if(mode.equals("claim")){
      assertThat(c.sql("SELECT count(*) FROM agent_schedule_firings").query(Integer.class).single()).isZero();
      assertThat(calls).hasValue(0);
      c.sql("DROP TRIGGER fail").update();
      dispatcher.tick();
    }
    var run=c.sql(RUN).query(String.class).single();
    if(mode.equals("budget")){
      assertThat(calls).hasValue(0);
      assertThat(count(CHILDREN+" AND local_reserved=2 AND local_calls=0")).isOne();
      assertThat(service.reconcile(id,run).toString()).contains("UNKNOWN");
      dispatcher.tick();
      assertThat(count(CHILDREN)).isOne();
      return;
    }
    if(mode.equals("missing")||mode.equals("policy")){
      assertThat(calls).hasValue(0);
      assertThat(count(ROOTS)).isZero();
      return;
    }
    assertThat(calls).hasValue(1);
    assertThat(count(ROOTS)).isOne();
    assertThat(count(CHILDREN+" AND adopted=1 AND local_calls=1 AND local_reserved=1 AND version=1 AND local_tokens=80")).isOne();
    assertThat(count("SELECT count(*) FROM delegation_operations")).isZero();
    assertThat(count("SELECT count(*) FROM delegation_grant_debits")).isZero();
    if(mode.equals("finish")){
      assertThat(c.sql("SELECT status FROM agent_schedules").query(String.class).single()).isEqualTo("RUNNING");
      c.sql("DROP TRIGGER fail").update();
    }
    service.reconcile(id,run);
    service.reconcile(id,run);
    assertThat(calls).hasValue(1);
    assertThat(count(CHILDREN)).isOne();
    assertThat(service.show(id).toString()).contains("MATCHED","rei-scheduler","80");
    assertThat(c.sql("SELECT started-due FROM agent_schedule_firings").query(Long.class).single()).isEqualTo(540000);
    if(mode.equals("restore")) c.sql("UPDATE checkpoint_parent_commands SET digest='tampered'").update();
    if(mode.equals("witness")){
      var receipt=c.sql("SELECT admission FROM agent_schedule_firings").query(String.class).single();
      Files.delete(proof.resolve("child-"+receipt));
    }
    if(mode.equals("boot")) {
      boot.close();
      boot=new ParentBoot(db,checkpoints.parentOrigin(),proof);
      service.attach(boot);
      assertThat(service.show(id).toString()).contains("MATCHED");
    }
    if(mode.equals("ok")) checkShell(run);
    if(mode.equals("stop")) service.cancel(id);
    now=now.plusSeconds(61);
    dispatcher.tick();
    boolean again=java.util.Set.of("ok","finish","claim").contains(mode);
    if(mode.equals("restore")||mode.equals("witness"))assertThat(service.show(id).toString()).contains("INCONSISTENT");
    assertThat(calls).hasValue(again?2:1);
    assertThat(count(CHILDREN)).isEqualTo(again?2:1);
    assertThat(c.sql("SELECT count(*) FROM agent_schedule_history WHERE status='COMPLETED'").query(Integer.class).single()).isEqualTo(again?2:1);
  }
}
