package dev.mikoto2000.rei.event;

/** Reports tool calls removed from the replay input of a resumed checkpoint. */
public record CheckpointProtocolRepairedPayload(int omittedToolCalls)
    implements AgentEventPayload {}
