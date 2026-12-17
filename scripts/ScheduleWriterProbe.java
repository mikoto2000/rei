package dev.mikoto2000.rei.temporal;

import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.core.chat.AgentRunScope;
import dev.mikoto2000.rei.core.policy.ToolPermissionProperties;
import dev.mikoto2000.rei.web.ScheduleController;
import java.nio.file.Path;
import java.time.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** Compile this peer against PR #700 alone. Never put the current classes on its class path. */
public class ScheduleWriterProbe {
  static void denied(Runnable attempt) {
    try {
      attempt.run();
      throw new AssertionError("old mutation succeeded");
    } catch (RuntimeException rejected) {
      // Final comparison of all rows also catches side effects followed by an exception.
    }
  }

  public static void main(String[] args) throws Exception {
    var dir = Path.of(args[0]);
    var data = new DriverManagerDataSource("jdbc:sqlite:" + dir.resolve("timer.db"));
    var clock = Clock.fixed(Instant.ofEpochMilli(90000), ZoneOffset.UTC);
    var old = new PersistentAgentScheduler(data, clock);
    boolean red = args[1].equals("red");
    try (var con = data.getConnection();
        var stale = con.prepareStatement("UPDATE agent_schedules SET status='SCHEDULED' WHERE id=?")) {
      stale.setString(1, "timer-managed-placeholder");
      if (stale.executeUpdate()!=0) throw new AssertionError();
      var prepared=new java.util.ArrayDeque<java.sql.PreparedStatement>();
      prepared.add(stale);
      for(int i=1;i<7;i++) prepared.add(con.prepareStatement("UPDATE agent_schedules SET status='SCHEDULED' WHERE id=?"));
      System.out.println("HOLD");
      if (System.in.read()!=49) throw new AssertionError();
      var chat = new AtomicInteger();
      var dispatch = new AgentScheduleDispatcher(old, new AgentSchedulerProperties(true),
          new ToolPermissionProperties(true,null,null,null), (e, done) -> chat.incrementAndGet(), e->false);
      var web = new ScheduleController(old, dispatch);
      var rows = web.list("p");
      if (rows.size()!=7) throw new AssertionError("old read");
      for (var e : rows) {
        var id=e.task().id();
        if (!web.show("p",id).schedule().equals(e) || web.history("p",id).isEmpty()) throw new AssertionError();
        if (red) {
          if (e.status().equals("PENDING")) {
            old.activate("p",id);
            if (!old.get("p",id).status().equals("SCHEDULED")) throw new AssertionError();
            dispatch.tick();
            if (chat.get()!=1) throw new AssertionError("expected legacy dispatch");
            System.out.println("RED old PENDING -> SCHEDULED -> RUNNING; gateway=1");
          }
          continue;
        }
        var fresh = new PersistentAgentScheduler(data,clock);
        denied(()->old.activate("p",id));
        denied(()->web.activate("p",id));
        denied(()->fresh.cancel("p",id));
        denied(()->web.cancel("p",id));
        try (var scope=AgentRunScope.open(new AgentRunContext("creator",e.task().conversationId(),dir,"p"))) {
          denied(()->new SchedulerTools(old).cancelScheduledAction(id));
        }
        denied(()->old.finish(e,"COMPLETED","legacy"));
        denied(()->old.reconcile("p",id,e.runId()));
        denied(()->web.reconcile("p",id,new ScheduleController.ReconcileRequest(e.runId(),true)));
        try (var pending=prepared.remove()) {
          pending.setString(1,id);
          pending.executeUpdate();
          throw new AssertionError("retained statement wrote");
        } catch (java.sql.SQLException expected) {
          if (!expected.getMessage().contains("rei_schedule_writer")) throw expected;
        }
        try {
          if (fresh.claimDue().isPresent()) throw new AssertionError("claimed");
        } catch (org.springframework.dao.DataAccessException blocked) {
          if (!blocked.getMostSpecificCause().getMessage().contains("rei_schedule_writer")) throw blocked;
        }
        dispatch.tick();
      }
      if (!red && chat.get()!=0) throw new AssertionError("legacy gateway");
      System.out.println("CHECK states=7 gateway="+chat.get());
    }
  }
}
