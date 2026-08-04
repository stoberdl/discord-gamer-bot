package com.projects.rivals;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import com.projects.botconfig.AppPaths;
import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The list of Marvel Rivals players whose match history is tracked, persisted
 * to {@code logs/rivals_roster.json}. Editable at runtime via {@code /rivalstrack}.
 */
public final class RivalsRoster {
  private static final Logger logger = LoggerFactory.getLogger(RivalsRoster.class);
  private static final Path FILE = Paths.get(AppPaths.PROJECT_DIR, "logs/rivals_roster.json");
  private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
  private static final Type LIST_TYPE = new TypeToken<ArrayList<Entry>>() {}.getType();

  private static List<Entry> roster;

  /** One tracked player. {@code discordUserId} is optional (may be null). */
  public static final class Entry {
    public String name;
    public String uid;
    public String discordUserId;

    public Entry() {}

    public Entry(final String name, final String uid, final String discordUserId) {
      this.name = name;
      this.uid = uid;
      this.discordUserId = discordUserId;
    }
  }

  private RivalsRoster() {}

  /**
   * Test hook: swaps the in-memory roster WITHOUT touching disk. Pass null to
   * drop back to the real file on the next read. Deliberately not {@code put()},
   * which saves - {@code logs/rivals_roster.json} is live state the bot owns.
   */
  static synchronized void setForTest(final List<Entry> entries) {
    roster = entries == null ? null : new ArrayList<>(entries);
  }

  /** A snapshot copy of the current roster. */
  public static synchronized List<Entry> all() {
    if (roster == null) {
      load();
    }
    return new ArrayList<>(roster);
  }

  public static synchronized Optional<Entry> findByUid(final String uid) {
    if (roster == null) {
      load();
    }
    return roster.stream()
        .filter(e -> e.uid != null && e.uid.equals(uid))
        .findFirst();
  }

  /** Adds a player, replacing any existing entry with the same UID or name. */
  public static synchronized void put(final Entry entry) {
    if (roster == null) {
      load();
    }
    roster.removeIf(e ->
        (entry.uid != null && entry.uid.equals(e.uid))
            || (e.name != null && e.name.equalsIgnoreCase(entry.name)));
    roster.add(entry);
    save();
  }

  /** Removes a player by display name or UID. Returns true if one was removed. */
  public static synchronized boolean remove(final String nameOrUid) {
    if (roster == null) {
      load();
    }
    final boolean removed = roster.removeIf(e ->
        (e.name != null && e.name.equalsIgnoreCase(nameOrUid))
            || (e.uid != null && e.uid.equals(nameOrUid)));
    if (removed) {
      save();
    }
    return removed;
  }

  private static void load() {
    try {
      if (Files.exists(FILE)) {
        final List<Entry> parsed = GSON.fromJson(Files.readString(FILE), LIST_TYPE);
        roster = parsed != null ? parsed : new ArrayList<>();
        return;
      }
      roster = new ArrayList<>();
    } catch (final IOException | RuntimeException e) {
      logger.error("Failed to load rivals_roster.json - starting with empty roster", e);
      roster = new ArrayList<>();
    }
  }

  private static void save() {
    try {
      Files.createDirectories(FILE.getParent());
      Files.writeString(FILE, GSON.toJson(roster), StandardCharsets.UTF_8);
    } catch (final IOException e) {
      logger.error("Failed to save rivals_roster.json", e);
    }
  }
}
