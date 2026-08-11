package com.projects.coding;

import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;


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

  
  public volatile List<String> requirements = List.of();
  public volatile String approach;

  
  public volatile List<String> pendingRequirements = List.of();
  public volatile String pendingApproach;
  
  public volatile String planMessageId;

  
  public volatile String checklistMessageId;

  
  public volatile List<String> lastUnmet = List.of();

  
  public volatile ClaudeStreamSession stream;

  
  public volatile String pendingRebuildSummary;

  
  private final ConcurrentLinkedQueue<String> pendingMessages = new ConcurrentLinkedQueue<>();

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

  
  public void queueMessage(final String msg) {
    pendingMessages.add(msg);
  }

  
  public boolean hasPendingMessages() {
    return !pendingMessages.isEmpty();
  }

  
  public String drainMessages() {
    final StringBuilder sb = new StringBuilder();
    String m;
    while ((m = pendingMessages.poll()) != null) {
      if (!sb.isEmpty()) {
        sb.append('\n');
      }
      sb.append(m);
    }
    return sb.toString();
  }
}
