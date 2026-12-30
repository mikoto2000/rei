package dev.mikoto2000.rei.event;

import java.time.Instant;
import java.util.EnumSet;
import java.util.List;

/** Bounded projection of durable event records for the Run diagnostics query. */
public record RunDiagnosticEvents(
    Event started, Event terminal, Event progress, List<Event> recent, boolean truncated) {
  static final EnumSet<AgentEventType> START =
      EnumSet.of(AgentEventType.AGENT_RUN_STARTED, AgentEventType.EXECUTION_STARTED);
  static final EnumSet<AgentEventType> TERMINAL =
      EnumSet.of(
          AgentEventType.AGENT_RUN_COMPLETED, AgentEventType.AGENT_RUN_FAILED,
          AgentEventType.AGENT_RUN_CANCELLED, AgentEventType.EXECUTION_COMPLETED,
          AgentEventType.EXECUTION_FAILED, AgentEventType.EXECUTION_CANCELLED);
  static final EnumSet<AgentEventType> PROGRESS =
      EnumSet.of(
          AgentEventType.PROGRESS_DETECTED, AgentEventType.LLM_RESPONSE_FIRST_TOKEN,
          AgentEventType.LLM_RESPONSE_COMPLETED, AgentEventType.TOOL_COMPLETED,
          AgentEventType.MESSAGE_COMPLETED, AgentEventType.HISTORY_SEARCH_COMPLETED,
          AgentEventType.WORKING_SET_SEARCH_COMPLETED, AgentEventType.MEMORY_RETRIEVAL_COMPLETED,
          AgentEventType.TASK_COMPLETED, AgentEventType.SUBAGENT_COMPLETED);
  static final EnumSet<AgentEventType> PHASES =
      EnumSet.of(
          AgentEventType.LLM_REQUEST_STARTED,
          AgentEventType.LLM_REQUEST_FAILED,
          AgentEventType.TOOL_STARTED,
          AgentEventType.TOOL_FAILED,
          AgentEventType.WORKING_SET_SEARCH_STARTED);

  static {
    PHASES.addAll(START);
    PHASES.addAll(TERMINAL);
    PHASES.addAll(PROGRESS);
  }

  /** Internal correlation and failure code are used for classification only. */
  public record Event(
      String runId,
      AgentEventType type,
      long sequence,
      Instant at,
      String correlation,
      String code) {}
}
