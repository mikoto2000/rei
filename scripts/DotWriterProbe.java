package dev.mikoto2000.rei.storage;

import dev.mikoto2000.rei.dot.*;
import java.nio.file.Path;
import java.sql.*;
import java.time.*;
import java.util.*;

/** Only run in the disposable directory created by dot-writers.py. */
public final class DotWriterProbe {
  static final String ID="0df030f7-68b5-4bc4-9285-b50cf14971a0";
  static final String PROJECT="p";
  static Connection peer(Path root)throws Exception{
    var c=DriverManager.getConnection("jdbc:sqlite:"+root.resolve("storage.db"));
    GrantWriter.connect(c);
    return c;
  }
  static void denied(Runnable action) {
    try {action.run(); throw new AssertionError("old writer succeeded");}
    catch(RuntimeException expected){
      Throwable e=expected;
      while(e.getCause()!=null)e=e.getCause();
      if(!String.valueOf(e.getMessage()).contains("supported schema"))throw expected;
    }
  }
  public static void main(String[] args)throws Exception{
    Path root=Path.of(args[0]);
    if(!root.getFileName().toString().startsWith("rei-dot-probe-"))throw new AssertionError();
    var clock=Clock.systemUTC();
    var data=new org.springframework.jdbc.datasource.DriverManagerDataSource("jdbc:sqlite:"+root.resolve("timer.db"));
    var timer=new dev.mikoto2000.rei.temporal.PersistentAgentScheduler(data,clock);
    if(args[1].equals("seed")){
      try(var gate=new StorageMigrationCoordinator(root)){
        var upgrade=gate.prepare();
        if(upgrade.schemaVersion()!=Integer.parseInt(args[2]))throw new AssertionError();
        var copy=java.nio.file.Files.createDirectory(root.resolve("restore"));
        StorageBackup.restoreToEmptyDirectory(upgrade.backup(),copy);
        try(var restored=new StorageMigrationCoordinator(copy)){
          if(restored.prepare().schemaVersion()!=Integer.parseInt(args[2]))throw new AssertionError();
          var prior=new DotRequestRepository(copy,clock);
          if(prior.list(Set.of(PROJECT),"VERIFIED",null,2).size()!=1)throw new AssertionError();
        }
        var repo=new DotRequestRepository(root,clock);
        if(repo.list(Set.of(PROJECT),"VERIFIED",null,2).size()!=1)throw new AssertionError();
        new StorageDatabase(root).transaction(c->{
          try(var s=c.createStatement()){
            s.execute("INSERT INTO dot_requests(id,project,session,run,root,publication,status,created,expires,published,creation_fingerprint,delivery) VALUES('"+ID+"','p','s','parent','fixture','{}','PENDING',0,9223372036854775807,2,'content','HOST')");
            s.execute("INSERT INTO dot_members(request,generation,receipt,member,role,ordinal,definition,epoch) VALUES('"+ID+"','g','r','a','role',0,'def','boot')");
          }
          return null;
        });
      }
      try(var scope=dev.mikoto2000.rei.core.chat.AgentRunScope.open(new dev.mikoto2000.rei.core.chat.AgentRunContext("parent","s",root,PROJECT))){
        var t=timer.scheduleAfter(Duration.ofSeconds(1),"dot-resume:"+ID,"s");
        timer.activate(PROJECT,t.id());
      }
      return;
    }
    try(var gate=new StorageMigrationCoordinator(root)){
      if(gate.prepare().schemaVersion()!=Integer.parseInt(args[2]))throw new AssertionError("unexpected peer version");
      var repo=new DotRequestRepository(root,clock);
      var tools=new DotMcpTools(repo,Set.of(PROJECT),true);
      var input=DotPayload.publication(Map.of("instruction","legacy"));
      String legacy=(String)repo.create(PROJECT,null,null,root.toString(),input,Duration.ofHours(1)).get("request_id");
      repo.claim(PROJECT,legacy,"old");
      repo.submit(PROJECT,legacy,"old","submitted",Map.of("summary","preserved"),"fp");
      repo.review(PROJECT,legacy,"VERIFIED",List.of(),"human review");
      try(var wal=new StorageDatabase(root).keepWalOpen();
          var c=peer(root);
          var held=c.prepareStatement("UPDATE dot_requests SET status='CLAIMED' WHERE id=?")){

        held.setString(1,ID);
        if(held.executeUpdate()!=0)throw new AssertionError();
        gate.close();
        System.out.println("BARRIER");
        if(System.in.read()!='1')throw new AssertionError();
        denied(()->repo.create(PROJECT,null,null,root.toString(),input,Duration.ofHours(1),ID));
        denied(()->repo.get(PROJECT,ID));
        denied(()->repo.list(Set.of(PROJECT),"PENDING",null,5));
        denied(()->repo.claim(PROJECT,ID,"old"));
        denied(()->repo.submit(PROJECT,ID,"old","sub",Map.of(),"fp"));
        denied(()->repo.review(PROJECT,ID,"VERIFIED",List.of(),"bad"));
        denied(()->repo.cancel(PROJECT,ID));
        denied(()->repo.result(PROJECT,ID));
        denied(()->repo.publish(PROJECT,ID));
        denied(()->repo.requestResume(PROJECT,ID,1));
        denied(()->repo.attachSchedule(PROJECT,ID,"timer"));
        denied(()->repo.startResume(PROJECT,ID,"timer","run"));
        for(var name:DotMcpTools.NAMES){
          try{if(!tools.call(name,Map.of("request_id",ID)).isError())throw new AssertionError();}
          catch(IllegalStateException expected){if(expected.getCause()==null)throw expected;}
        }
        try{held.executeUpdate();throw new AssertionError();}
        catch(SQLException e){if(!e.getMessage().contains("rei_grant_writer_39") && !e.getMessage().contains("rei_grant_writer_40"))throw e;}
        try(var st=c.createStatement()){
          for(String table:List.of("dot_requests","dot_members","dot_receipts","dot_resume_intents","dot_audit","delegation_parent_roots","delegation_operations","delegation_grant_debits")){
            try{st.execute("DELETE FROM "+table);throw new AssertionError(table);}
            catch(SQLException e){if(!e.getMessage().contains("rei_grant_writer_39") && !e.getMessage().contains("rei_grant_writer_40"))throw e;}
          }
        }
        if(args[2].equals("38")){
        String key=timer.list(PROJECT).getFirst().task().id();
        try{timer.cancel(PROJECT,key);throw new AssertionError("old timer writer accepted");}
        catch(RuntimeException denied){
          Throwable e=denied;
          while(e.getCause()!=null)e=e.getCause();
          if(!e.getMessage().contains("rei_schedule_writer"))throw denied;
        }
        }
        System.out.println("DENIED");
      }
    }
  }
}
