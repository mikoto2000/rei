package dev.mikoto2000.rei.dot;

import static dev.mikoto2000.rei.dot.DotJob.hash;
import static dev.mikoto2000.rei.dot.DotJob.require;

import dev.mikoto2000.rei.toolcontract.ParentCommands.DotInstallation;
import java.util.Set;

/** Cross-store evidence for one READ_ONLY continuation. No right to submit is derived here. */
record DotResumption(
    String status, String schedule, String run, DotResumeService.Timer timer, boolean pending) {
  static String reservation(DotJob job, DotResumeService.Timer timer) {
    return hash(
        job.notified(),
        job.revision(),
        timer.id(),
        timer.created(),
        timer.due(),
        timer.history().getFirst());
  }

  static String activated(DotJob job, DotResumeService.Timer timer) {
    return hash(reservation(job, timer), timer.history().get(1));
  }

  static String dispatchKey(DotJob job, DotResumeService.Timer timer) {
    return hash(activated(job, timer), timer.run(), timer.history().get(2));
  }

  static String queueKey(DotJob job, DotResumeService.Timer timer, DotResumeService service) {
    return hash(
        dispatchKey(job, timer),
        job.revision() + 1,
        service.queuedSnapshot(
            job.owner(), job.revision() + 1, job.resumed() == null && !job.stopped(), timer.run()));
  }

  static DotResumption inspect(
      DotJob job, DotRequestRepository repo, DotResumeService service, DotInstallation boot) {
    var owner = job.owner();
    String id = owner.id();
    var intent = DotRequestRepository.hosted(id, () -> repo.intent(owner.project(), id));
    String status = (String) intent.get("status"),
        schedule = (String) intent.get("schedule"),
        run = (String) intent.get("run");
    long revision = ((Number) intent.get("revision")).longValue();
    var timer = service.timer(owner);
    boolean negative = Set.of("REJECTED", "FAILED").contains(owner.validation());
    boolean completed = service.notified(owner);
    boolean failed = negative && service.refusalNotified(owner);
    if (completed) {
      require(job.notified() != null);
      boot.dotWitness(id, "completion", service.notification(owner, job.notified()), false);
    } else boot.requireDotAbsent(id, "completion");
    if (failed) boot.dotWitness(id, "negative", service.notification(owner, job.reviewed()), false);
    else boot.requireDotAbsent(id, "negative");
    if (!completed && !failed) service.awaiting(owner);
    boolean waiting = negative && !failed || job.notified() != null && !completed;
    if (revision == 0) {
      require(
          ("NOT_REQUESTED".equals(status) && !job.stopped()
                  || "CANCELLED".equals(status) && job.stopped())
              && schedule == null
              && run == null
              && timer == null);
      boot.requireDotAbsent(id, "intent");
    } else {
      require(
          completed
              && job.notified() != null
              && revision == job.revision()
              && "VERIFIED".equals(owner.status()));
      boot.dotWitness(id, "intent", hash(job.notified(), revision), false);
      if (run == null) {
        require(
            "UNKNOWN".equals(status)
                || ("REQUESTED".equals(status) && !job.stopped())
                || ("CANCELLED".equals(status) && job.stopped()));
      } else require(Set.of("STARTED", "ADMITTED", "UNKNOWN").contains(status) && schedule != null);
    }
    if (timer == null) {
      require(schedule == null && run == null);
      boot.requireDotAbsent(id, "timer");
      boot.requireDotAbsent(id, "linked");
      boot.requireDotAbsent(id, "activated");
    } else {
      boot.dotWitness(id, "timer", reservation(job, timer), false);
      if (schedule == null) {
        require("PENDING".equals(timer.state()));
        boot.requireDotAbsent(id, "linked");
      } else {
        require(schedule.equals(timer.id()));
        boot.dotWitness(id, "linked", reservation(job, timer), false);
      }
      if ("PENDING".equals(timer.state())) boot.requireDotAbsent(id, "activated");
      else {
        require(schedule != null);
        boot.dotWitness(id, "activated", activated(job, timer), false);
      }
      if (run == null) require(!"COMPLETED".equals(timer.state()));
      else
        require(run.equals(timer.run()) && Set.of("RUNNING", "COMPLETED").contains(timer.state()));
    }
    if (run == null) {
      service.snapshot(owner, job.revision(), true);
      boot.requireDotAbsent(id, "dispatch");
      boot.requireDotAbsent(id, "queue");
    } else {
      boot.dotWitness(id, "dispatch", dispatchKey(job, timer), false);
      if ("ADMITTED".equals(status))
        boot.dotWitness(id, "queue", queueKey(job, timer, service), false);
    }
    if ("ADMITTED".equals(status)) {
      boot.dotWitness(id, "admitted", hash(queueKey(job, timer, service), "ADMITTED"), false);
      if (job.resumed() == null && !job.stopped()) require(service.queued(owner, run));
    } else boot.requireDotAbsent(id, "admitted");
    if (job.resumed() != null) {
      require("ADMITTED".equals(status) && job.resumed().equals(run));
      boot.dotWitness(id, "enter", hash(queueKey(job, timer, service), "ENTER"), false);
    } else boot.requireDotAbsent(id, "enter");
    if (timer == null || !Set.of("CANCELLED", "FAILED").contains(timer.state()))
      boot.requireDotAbsent(id, "closed");
    boolean pending =
        revision != 0
            && job.resumed() == null
            && !(timer != null && "SCHEDULED".equals(timer.state()) && "REQUESTED".equals(status));
    return new DotResumption(status, schedule, run, timer, pending || waiting);
  }
}
