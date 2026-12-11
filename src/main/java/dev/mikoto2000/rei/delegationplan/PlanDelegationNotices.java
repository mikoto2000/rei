package dev.mikoto2000.rei.delegationplan;

import dev.mikoto2000.rei.event.AgentEvent;
import dev.mikoto2000.rei.event.AgentEventPublisher;
import dev.mikoto2000.rei.event.AgentEventType;
import dev.mikoto2000.rei.event.ExternalAgentLifecyclePayload;
import dev.mikoto2000.rei.storage.StorageDatabase;
import dev.mikoto2000.rei.storage.StorageObjectRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.ArrayList;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Stable notice ids allow replay after a crash between local publication and acknowledgement. */
@Component
@ConditionalOnProperty(name = "rei.chatgpt-plan.enabled", havingValue = "true")
public final class PlanDelegationNotices {
  private record Notice(
      String attempt, long version, String state, String project, String session) {}

  private final StorageDatabase db;
  private final AgentEventPublisher publisher;
  private final Clock clock;

  public PlanDelegationNotices(
      StorageObjectRegistry storage, AgentEventPublisher publisher, Clock clock) {
    this.db = new StorageDatabase(storage.root());
    this.publisher = publisher;
    this.clock = clock;
  }

  private boolean alreadyPublished(String project, String id) {
    return db.read(connection -> {
      try (var sql =
          connection.prepareStatement("SELECT 1 FROM agent_events WHERE project_id=? AND id=?")) {
        sql.setString(1, project);
        sql.setString(2, id);
        try (var rows = sql.executeQuery()) {
          return rows.next();
        }
      }
    });
  }

  @Scheduled(fixedDelay = 10000)
  public synchronized void deliver() {
    var pending =
        db.read(connection -> {
          var batch = new ArrayList<Notice>();
          try (var sql =
                  connection.prepareStatement(
                      """
                      SELECT n.attempt,n.version,n.state,a.project,a.session FROM delegation_notices n
                      JOIN delegation_attempts a ON a.id=n.attempt WHERE n.delivered=0 ORDER BY n.rowid LIMIT 32
                      """);
              var rows = sql.executeQuery()) {
            while (rows.next())
              batch.add(
                  new Notice(
                      rows.getString(1),
                      rows.getLong(2),
                      rows.getString(3),
                      rows.getString(4),
                      rows.getString(5)));
          }
          return batch;
        });
    for (var item : pending) {
      String key =
          UUID.nameUUIDFromBytes(
                  ("plan-notice/" + item.attempt() + "/" + item.version())
                      .getBytes(StandardCharsets.UTF_8))
              .toString();
      var type =
          switch (item.state()) {
            case "COMPLETE" -> AgentEventType.DELEGATION_COMPLETED;
            case "STOPPED" -> AgentEventType.DELEGATION_CANCELLED;
            default -> AgentEventType.DELEGATION_FAILED;
          };
      var payload =
          new ExternalAgentLifecyclePayload(
              item.attempt(),
              "plan-http",
              "attempt",
              item.state(),
              "Inspect the saved delegation attempt",
              0,
              null);
      if (!alreadyPublished(item.project(), key))
        publisher.publishBoundary(
            new AgentEvent(
                key,
                0,
                clock.instant(),
                type,
                1,
                item.session(),
                null,
                item.attempt(),
                item.attempt(),
                null,
                payload,
                item.project()));
      db.transaction(connection -> {
        try (var sql =
            connection.prepareStatement(
                "UPDATE delegation_notices SET delivered=1 WHERE attempt=? AND version=? AND delivered=0")) {
          sql.setString(1, item.attempt());
          sql.setLong(2, item.version());
          sql.executeUpdate();
        }
        return null;
      });
    }
  }
}
