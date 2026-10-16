package com.projects.gameserver;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.OptionalLong;

/**
 * Rolling window of poll results so the status post can answer "does the tunnel suck": a
 * timeout is a lost sample, a reply is a ping in ms.
 */
public final class PingStats {
  private final int capacity;
  private final Deque<OptionalLong> samples = new ArrayDeque<>();

  public PingStats(final int capacity) {
    this.capacity = Math.max(1, capacity);
  }

  public synchronized void record(final OptionalLong pingMillis) {
    samples.addLast(pingMillis);
    while (samples.size() > capacity) {
      samples.removeFirst();
    }
  }

  private List<Long> pings() {
    return samples.stream().filter(OptionalLong::isPresent).map(OptionalLong::getAsLong).toList();
  }

  public synchronized int count() {
    return samples.size();
  }

  public synchronized long lost() {
    return samples.stream().filter(OptionalLong::isEmpty).count();
  }

  /** Percent of samples with no reply, 0-100. */
  public synchronized int lossPercent() {
    return samples.isEmpty() ? 0 : (int) Math.round(100.0 * lost() / samples.size());
  }

  public synchronized OptionalLong min() {
    return pings().stream().mapToLong(Long::longValue).min();
  }

  public synchronized OptionalLong max() {
    return pings().stream().mapToLong(Long::longValue).max();
  }

  public synchronized OptionalLong average() {
    final var avg = pings().stream().mapToLong(Long::longValue).average();
    return avg.isPresent() ? OptionalLong.of(Math.round(avg.getAsDouble())) : OptionalLong.empty();
  }
}
