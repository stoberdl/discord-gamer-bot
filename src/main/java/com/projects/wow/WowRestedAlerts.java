package com.projects.wow;

import com.google.gson.JsonObject;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Tells a character's owner in #wow-forever (bold name, no @) when the roster's rested estimate sits at the cap.
 *
 *
 */
final class WowRestedAlerts {
  private static final ZoneId EST = ZoneId.of("America/New_York");
  
  static final int PING_HOUR = 12;

  private static final Map<String, String> PINGED = new HashMap<>();

  /**
   * Off: the daily ping no longer posts. The estimate math stays for the card.
   *
   */
  private static boolean enabled = false;

  private WowRestedAlerts() {}

  /** Same math as render-card.js wowRestedEst: tracked base plus inn accrual, capped. */
  static long estimate(final int next, final long lastLoginMs, final long base,
      final int wellRested, final long nowMs) {
    if (next <= 0 || lastLoginMs <= 0) return 0;
    final double hours = Math.max(0, (nowMs - lastLoginMs) / 3_600_000d);
    final double m = WowRestedTracker.mult(wellRested);
    return Math.round(Math.min(1.5 * m * next, Math.max(0, base) + next * 0.05 * m * hours / 8));
  }

  /** Whether the estimate has reached the cap for this level and Well Rested rank. */
  static boolean full(final int next, final long lastLoginMs, final long base,
      final int wellRested, final long nowMs) {
    if (next <= 0) return false;
    final long cap = Math.round(1.5 * WowRestedTracker.mult(wellRested) * next);
    return estimate(next, lastLoginMs, base, wellRested, nowMs) >= cap;
  }

  /**
   * One message per owner with capped characters not yet pinged today, or none outside the ping
   * hour. The owner is a bold name, never an @.
   *
   */
  static synchronized List<String> due(final List<WowForeverRoster.Owner> owners,
      final Map<String, List<WowForeverRoster.Char>> chars, final Instant now) {
    if (!enabled) return List.of();
    final ZonedDateTime est = now.atZone(EST);
    if (est.getHour() != PING_HOUR) return List.of();
    final String today = LocalDate.from(est).toString();
    final Map<String, List<String>> byOwner = new LinkedHashMap<>();
    for (final WowForeverRoster.Owner o : owners) {
      for (final WowForeverRoster.Char c : chars.getOrDefault(o.owner(), List.of())) {
        if (!c.visible() || c.extra() == null) continue;
        final JsonObject x = c.extra();
        final int next = x.has("xp") ? num(x.getAsJsonObject("xp"), "next") : 0;
        final long base = x.has("rested_base") ? x.get("rested_base").getAsLong() : 0;
        if (!full(next, c.lastLoginMs(), base, o.wellRested(), now.toEpochMilli())) continue;
        final String key = WowForeverApi.slug(c.name());
        if (today.equals(PINGED.get(key))) continue;
        PINGED.put(key, today);
        final long cap = Math.round(1.5 * WowRestedTracker.mult(o.wellRested()) * next);
        byOwner.computeIfAbsent(o.owner(), k -> new ArrayList<>())
            .add(c.name() + " (lv " + c.level() + ", " + String.format("%,d", cap) + ")");
      }
    }
    final List<String> out = new ArrayList<>();
    for (final var e : byOwner.entrySet()) {
      out.add("**" + e.getKey() + "**" + " rested xp maxed: "
          + String.join(", ", e.getValue()) + ". go burn it");
    }
    return out;
  }

  private static int num(final JsonObject o, final String k) {
    return o.has(k) && !o.get(k).isJsonNull() ? o.get(k).getAsInt() : 0;
  }

  /** For tests: forget who was pinged. */
  static synchronized void resetForTest() {
    PINGED.clear();
    enabled = false;
  }

  /** For tests: switch the ping on or off. */
  static synchronized void setEnabledForTest(final boolean on) {
    enabled = on;
  }
}
