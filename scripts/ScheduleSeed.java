package dev.mikoto2000.rei.temporal;

import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.toolcontract.ParentCommands;
import java.nio.file.Path;
import java.time.*;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.mockito.Mockito.*;

/** Actual registration, activation and claim. Terminal states below are DML protection fixtures. */
public class ScheduleSeed {
  public static void main(String[] args) throws Exception {
    var dir=Path.of(args[0]);
    var data=new DriverManagerDataSource("jdbc:sqlite:"+dir.resolve("timer.db"));
    var start = new PersistentAgentScheduler(data, Clock.fixed(Instant.EPOCH,ZoneOffset.UTC));
    var boot=mock(ParentCommands.Installation.class);
    when(boot.installed()).thenReturn(true);
    when(boot.uses(data)).thenReturn(true);
    var viewer=new java.util.concurrent.atomic.AtomicReference<AgentRunContext>();
    var service=new ScheduleDelegations(start,boot,viewer::get,(a,b,c)->{},Runnable::run);
    var due=new PersistentAgentScheduler(data,Clock.fixed(Instant.ofEpochMilli(90000),ZoneOffset.UTC));
    due.install(service);
    var sql=start.receipts.db;
    for (String state : "PENDING RUNNING COMPLETED UNKNOWN STOPPED CANCELLED ARMED".split(" ")) {
      var owner=new AgentRunContext("creator",state,dir,"p");
      viewer.set(owner);
      var review=new ParentCommands.Review(owner,new ParentCommands.Call("id","review","{}"),
          "fixed",()->{},(run,child,current)->{throw new AssertionError();});
      var id=service.register(review,"policy",Instant.ofEpochSecond(3600),
          action->start.scheduleInterval(Duration.ofMinutes(1),2,action,state));
      if (state.equals("PENDING")) continue;
      if (state.equals("CANCELLED")) { service.cancel(id); continue; }
      service.activate(id);
      if (state.equals("ARMED")) continue;
      var claim=due.claimDue().orElseThrow();
      if (!claim.task().id().equals(id)) throw new AssertionError();
      if (state.equals("STOPPED")) service.stop(id,claim.runId());
      if (state.equals("COMPLETED") || state.equals("UNKNOWN")) {
        sql.sql("UPDATE agent_schedule_firings SET state=?,root=receipt WHERE id=?").params(state,id).update();
        if (state.equals("COMPLETED"))
          sql.sql("UPDATE agent_schedules SET status='COMPLETED' WHERE id=?").param(id).update();
      }
    }
  }
}
