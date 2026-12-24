package dev.mikoto2000.rei.copilot;

import com.microsoft.copilot.generated.AssistantMessageEvent;
import com.microsoft.copilot.generated.AssistantTurnStartEvent;
import com.microsoft.copilot.generated.AssistantUsageEvent;
import com.microsoft.copilot.generated.SessionEvent;
import com.microsoft.copilot.generated.UserMessageEvent;
import com.microsoft.copilot.rpc.CreateSessionOptions;
import com.microsoft.copilot.rpc.ResumeSessionOptions;
import java.util.ArrayList;
import java.util.List;

/**
 * In-process witness for one clean, isolated, tool-free turn. Never reconstructed from a session
 * ID.
 */
public final class CopilotHistory {
  private final List<String> observed = new ArrayList<>();
  private final java.util.Set<java.util.UUID> ids = new java.util.HashSet<>();
  private boolean invalid;
  private String call;
  private String provider;
  private String logical;
  private String service;
  private String usageId;
  private long sequence;
  private String turn;
  private String user;
  private String answer;
  private static final List<String> TYPES =
      List.of(
          "user.message",
          "assistant.turn_start",
          "assistant.message",
          "assistant.usage",
          "assistant.turn_end",
          "session.idle");

  private static String digest(SessionEvent event) {
    try {
      return CopilotAccounts.key(
          event.getType(),
          new com.fasterxml.jackson.databind.ObjectMapper()
              .registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule())
              .writeValueAsString(event));
    } catch (java.io.IOException failure) {
      throw CopilotRuntime.unavailable();
    }
  }

  synchronized void observe(SessionEvent event) {
    if (invalid) return;
    if (observed.size() >= TYPES.size()
        || !TYPES.get(observed.size()).equals(event.getType())
        || !ids.add(event.getId())) {
      invalid = true;
      return;
    }
    try {
      observed.add(digest(event));
      switch (event) {
        case UserMessageEvent start -> user = start.getData().messageId();
        case AssistantTurnStartEvent start -> turn = start.getData().turnId();
        case AssistantMessageEvent message -> {
          answer = message.getData().messageId();
          call = message.getData().apiCallId();
        }
        case AssistantUsageEvent usage -> {
          var d = usage.getData();
          invalid =
              call == null
                  || !call.equals(d.apiCallId())
                  || d.resumeGeneration() != null
                  || d.accounting() == null
                  || d.providerCallId() == null
                  || d.providerCallId().isBlank();
          if (!invalid) {
            provider = d.providerCallId();
            service = d.serviceRequestId();
            logical = d.logicalRequestId();
            usageId = d.accounting().usageId();
            sequence = d.accounting().sequence();
          }
        }
        default -> {}
      }
    } catch (RuntimeException failure) {
      invalid = true;
    }
  }

  public synchronized boolean complete() {
    return !invalid
        && observed.size() == TYPES.size()
        && call != null
        && !call.isBlank()
        && usageId != null
        && !usageId.isBlank();
  }

  public synchronized String commitment() {
    if (!complete()) throw CopilotRuntime.unavailable();
    return CopilotAccounts.key(observed.toArray(String[]::new));
  }

  synchronized void verify(List<SessionEvent> events) {
    commitment();
    if (events.size() != TYPES.size()
        || !observed.equals(events.stream().map(CopilotHistory::digest).toList()))
      throw CopilotRuntime.unavailable();
  }

  synchronized void fresh(SessionEvent event) {
    if (ids.contains(event.getId())
        || switch (event) {
          case UserMessageEvent start ->
              user.equals(start.getData().messageId()) || turn.equals(start.getData().turnId());
          case AssistantTurnStartEvent start -> turn.equals(start.getData().turnId());
          case AssistantMessageEvent message ->
              answer.equals(message.getData().messageId())
                  || call.equals(message.getData().apiCallId());
          case AssistantUsageEvent usage -> {
            var d = usage.getData();
            yield d.apiCallId() == null
                || call.equals(d.apiCallId())
                || d.providerCallId() == null
                || d.providerCallId().isBlank()
                || provider.equals(d.providerCallId())
                || service != null && service.equals(d.serviceRequestId())
                || logical != null && logical.equals(d.logicalRequestId())
                || d.accounting() == null
                || usageId.equals(d.accounting().usageId())
                || d.accounting().sequence() == null
                || sequence >= d.accounting().sequence()
                || !Boolean.TRUE.equals(d.afterResume())
                || d.resumeGeneration() == null
                || !d.resumeGeneration().matches("[a-zA-Z0-9_.-]{1,128}");
          }
          default -> false;
        }) throw CopilotRuntime.unavailable();
  }

  static ResumeSessionOptions controls(CreateSessionOptions c) {
    return new ResumeSessionOptions()
        .setAllowTranscriptRecovery(false)
        .setContinuePendingWork(false)
        .setSuppressResumeEvent(true)
        .setModel(c.getModel())
        .setWorkingDirectory(c.getWorkingDirectory())
        .setEnableConfigDiscovery(false)
        .setConfigDirectory(c.getConfigDirectory())
        .setSystemMessage(c.getSystemMessage())
        .setPermissions(c.getPermissions())
        .setEvents(c.getEvents())
        .setTools(c.getTools())
        .setExecution(c.getExecution())
        .setSkills(c.getSkills())
        .setAgents(c.getAgents())
        .setMcp(c.getMcp())
        .setPlugins(c.getPlugins())
        .setExtensions(c.getExtensions())
        .setGit(c.getGit())
        .setGitHub(c.getGitHub())
        .setState(c.getState())
        .setInstructions(
            new com.microsoft.copilot.rpc.SessionInstructionOptions()
                .setSkipCustomInstructions(true)
                .setDirectories(List.of())
                .setOnDemandDiscovery(false))
        .setFilesystem(
            new com.microsoft.copilot.rpc.SessionFilesystemOptions()
                .setAdditionalDirectories(List.of())
                .setTrackFileChanges(false));
  }
}
