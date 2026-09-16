package com.projects.valheim;


public final class ValheimStateMachine {

  
  public enum State {
    UNKNOWN,
    UP,
    DOWN
  }

  
  public enum Announcement {
    NONE,
    WENT_UP,
    WENT_DOWN
  }

  private final int failuresBeforeDown;
  private State state = State.UNKNOWN;
  private int consecutiveFailures;

  public ValheimStateMachine(final int failuresBeforeDown) {
    this.failuresBeforeDown = Math.max(1, failuresBeforeDown);
  }

  
  public void restore(final State restored) {
    if (restored != null) {
      this.state = restored;
      this.consecutiveFailures = 0;
    }
  }

  public State state() {
    return state;
  }

  
  public int consecutiveFailures() {
    return consecutiveFailures;
  }

  
  public Announcement observe(final boolean reachable) {
    if (reachable) {
      consecutiveFailures = 0;
      if (state == State.UP) {
        return Announcement.NONE;
      }
      final boolean baseline = state == State.UNKNOWN;
      state = State.UP;
      return baseline ? Announcement.NONE : Announcement.WENT_UP;
    }

    consecutiveFailures++;
    if (state == State.DOWN) {
      return Announcement.NONE;
    }
    if (state == State.UNKNOWN) {
      state = State.DOWN;
      return Announcement.NONE;
    }
    if (consecutiveFailures >= failuresBeforeDown) {
      state = State.DOWN;
      return Announcement.WENT_DOWN;
    }
    return Announcement.NONE;
  }
}
