package com.projects.coding;

import java.util.List;


public final class CodingSession {

  public enum Status { ACTIVE, AWAITING_ANSWER, DONE }

  
  public record Option(String key, String label, String description) {
    
    public Option(String key, String label) {
      this(key, label, null);
    }
  }

  public final String threadId;
  public final String requesterId;
  public final String parentChannelId;

  
  public volatile String sessionId;
  public volatile Status status = Status.ACTIVE;

  
  public volatile String questionMessageId;
  public volatile String lastQuestion;
  public volatile String lastPlan;
  public volatile List<Option> options = List.of();

  public CodingSession(final String threadId, final String requesterId,
      final String parentChannelId) {
    this.threadId = threadId;
    this.requesterId = requesterId;
    this.parentChannelId = parentChannelId;
  }

  public String labelForKey(final String key) {
    for (final Option o : options) {
      if (o.key().equalsIgnoreCase(key)) {
        return o.label();
      }
    }
    return key;
  }
}
