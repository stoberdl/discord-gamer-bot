package com.projects.ai;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.projects.botconfig.AppPaths;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class PersonaGraveyard {
  private static final Logger logger = LoggerFactory.getLogger(PersonaGraveyard.class);

  /** Distinct voters needed to retire a character while the roster is still healthy. */
  public static final int BASE_VOTES_TO_KILL = 2;

  /** Distinct voters needed once the living roster has thinned out. */
  public static final int SCARCE_VOTES_TO_KILL = 3;

  /** Below this many living characters, killing one costs {@link #SCARCE_VOTES_TO_KILL} votes. */
  public static final int SCARCITY_THRESHOLD = 5;

  /** Floor on the living roster: the last few characters cannot be voted out. */
  public static final int MIN_ALIVE = 3;

  private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

  
  private static final Map<String, Entry> STATE = new LinkedHashMap<>();

  private static Path storePath =
      Paths.get(AppPaths.PROJECT_DIR, "data", "persona_graveyard.json");
  private static boolean loaded;

  private PersonaGraveyard() {}

  /**
   * How many distinct voters it currently takes to kill a character. Cheap while there is plenty
   * of roster to lose, dearer once the rotation has thinned, so the server can cull freely early
   * and has to actually agree once only a handful of voices are left.
   */
  public static synchronized int votesToKill() {
    load();
    return livingCount() < SCARCITY_THRESHOLD ? SCARCE_VOTES_TO_KILL : BASE_VOTES_TO_KILL;
  }

  
  private static final class Entry {
    final Set<String> votes = new LinkedHashSet<>();
    String diedAt;
  }

  /** What a 🔫 reaction did. */
  public enum Outcome {
    /** Vote recorded, not yet fatal. */
    COUNTED,
    /** This user had already voted for this character. */
    DUPLICATE,
    /** This vote hit the threshold: the character is now retired. */
    KILLED,
    /** Would have been fatal, but the roster is at {@link #MIN_ALIVE}. */
    PROTECTED,
    /** The character was already dead. */
    ALREADY_DEAD
  }

  /** Result of a kill vote: what happened, and the tally to render in the footer. */
  public record Vote(Outcome outcome, int votes, int needed) {}

  
  public static synchronized Vote castKillVote(final String persona, final String userId) {
    final int needed = votesToKill();
    if (persona == null || persona.isEmpty() || userId == null || userId.isEmpty()) {
      return new Vote(Outcome.DUPLICATE, 0, needed);
    }
    load();
    final Entry entry = STATE.computeIfAbsent(persona, k -> new Entry());
    if (entry.diedAt != null) {
      return new Vote(Outcome.ALREADY_DEAD, entry.votes.size(), needed);
    }
    if (!entry.votes.add(userId)) {
      return new Vote(Outcome.DUPLICATE, entry.votes.size(), needed);
    }
    if (entry.votes.size() < needed) {
      save();
      logger.info("[PERSONA] kill vote {}/{} against {}", entry.votes.size(), needed, persona);
      return new Vote(Outcome.COUNTED, entry.votes.size(), needed);
    }
    // Fatal vote - unless retiring this one would take the roster below the floor. The vote still
    // stands (it is not discarded), so the character dies the moment the floor is raised.
    if (livingCount() - 1 < MIN_ALIVE) {
      save();
      logger.info("[PERSONA] kill vote against {} reached {} but the roster floor ({}) protects it",
          persona, needed, MIN_ALIVE);
      return new Vote(Outcome.PROTECTED, entry.votes.size(), needed);
    }
    entry.diedAt = Instant.now().toString();
    save();
    logger.warn("[PERSONA] {} has been killed by {} votes", persona, entry.votes.size());
    return new Vote(Outcome.KILLED, entry.votes.size(), needed);
  }

  
  public static synchronized boolean withdrawKillVote(final String persona, final String userId) {
    if (persona == null || userId == null) {
      return false;
    }
    load();
    final Entry entry = STATE.get(persona);
    if (entry == null || entry.diedAt != null || !entry.votes.remove(userId)) {
      return false;
    }
    save();
    logger.info("[PERSONA] kill vote withdrawn against {}, now {}/{}",
        persona, entry.votes.size(), votesToKill());
    return true;
  }

  
  public static synchronized int votes(final String persona) {
    load();
    final Entry entry = STATE.get(persona);
    return entry == null ? 0 : entry.votes.size();
  }

  
  public static synchronized boolean isDead(final String persona) {
    load();
    final Entry entry = STATE.get(persona);
    return entry != null && entry.diedAt != null;
  }

  /** Every retired character, in the order they died. */
  public static synchronized List<String> dead() {
    load();
    final List<String> out = new ArrayList<>();
    STATE.forEach((name, entry) -> {
      if (entry.diedAt != null) {
        out.add(name);
      }
    });
    return out;
  }

  /** Brings a character back, for when three people kill one everybody actually liked. */
  public static synchronized boolean revive(final String persona) {
    load();
    final Entry entry = STATE.get(persona);
    if (entry == null || entry.diedAt == null) {
      return false;
    }
    entry.diedAt = null;
    entry.votes.clear();
    save();
    logger.info("[PERSONA] {} revived, votes reset", persona);
    return true;
  }

  /** Characters installed on disk that are still alive. */
  private static int livingCount() {
    int alive = 0;
    for (final String name : PersonaStore.installed()) {
      final Entry entry = STATE.get(name);
      if (entry == null || entry.diedAt == null) {
        alive++;
      }
    }
    return alive;
  }

  /** Test hook: point the store at a scratch file and forget everything in memory. */
  static synchronized void useStoreForTest(final Path path) {
    storePath = path;
    STATE.clear();
    loaded = false;
  }

  private static void load() {
    if (loaded) {
      return;
    }
    loaded = true;
    if (!Files.exists(storePath)) {
      return;
    }
    try {
      final JsonObject root =
          JsonParser.parseString(Files.readString(storePath, StandardCharsets.UTF_8))
              .getAsJsonObject();
      for (final String name : root.keySet()) {
        final JsonObject obj = root.getAsJsonObject(name);
        final Entry entry = new Entry();
        if (obj.has("votes")) {
          obj.getAsJsonArray("votes").forEach(v -> entry.votes.add(v.getAsString()));
        }
        if (obj.has("diedAt") && !obj.get("diedAt").isJsonNull()) {
          entry.diedAt = obj.get("diedAt").getAsString();
        }
        STATE.put(name, entry);
      }
      logger.info("[PERSONA] graveyard loaded: {} tracked, {} dead", STATE.size(), dead().size());
    } catch (final Exception e) {
      // A corrupt file must not take chat down; start from empty and overwrite on the next vote.
      logger.warn("Could not read {}: {}", storePath, e.getMessage());
    }
  }

  private static void save() {
    final JsonObject root = new JsonObject();
    STATE.forEach((name, entry) -> {
      final JsonObject obj = new JsonObject();
      obj.add("votes", GSON.toJsonTree(entry.votes));
      if (entry.diedAt != null) {
        obj.addProperty("diedAt", entry.diedAt);
      }
      root.add(name, obj);
    });
    try {
      final Path parent = storePath.getParent();
      if (parent != null) {
        Files.createDirectories(parent);
      }
      Files.writeString(storePath, GSON.toJson(root), StandardCharsets.UTF_8);
    } catch (final IOException e) {
      logger.error("Could not write {}", storePath, e);
    }
  }
}
