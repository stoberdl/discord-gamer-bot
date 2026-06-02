package com.projects.apex;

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
 * The list of Apex players whose RP is tracked, persisted to
 * {@code logs/apex_roster.json}. Editable at runtime via {@code /apextrack}.
 */
public final class ApexRoster {
  private static final Logger logger = LoggerFactory.getLogger(ApexRoster.class);
  private static final Path FILE = Paths.get(AppPaths.PROJECT_DIR, "logs/apex_roster.json");
  private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
  private static final Type LIST_TYPE = new TypeToken<ArrayList<Entry>>() {}.getType();

  private static List<Entry> roster;

  /** One tracked player. {@code discordUserId} is optional (may be null). */
  public static final class Entry {
    public String eaName;
    public String platform;
    public String uid;
    public String discordUserId;

    public Entry() {}

    public Entry(final String eaName, final String platform, final String uid,
        final String discordUserId) {
      this.eaName = eaName;
      this.platform = platform;
      this.uid = uid;
      this.discordUserId = discordUserId;
    }
  }

  private ApexRoster() {}

  /** A snapshot copy of the current roster. */
  public static synchronized List<Entry> all() {
    if (roster == null) {
      load();
    }
    return new ArrayList<>(roster);
  }

  public static synchronized Optional<Entry> findByName(final String eaName) {
    if (roster == null) {
      load();
    }
    return roster.stream()
        .filter(e -> e.eaName != null && e.eaName.equalsIgnoreCase(eaName))
        .findFirst();
  }

  /** Adds a player, replacing any existing entry with the same UID or name. */
  public static synchronized void put(final Entry entry) {
    if (roster == null) {
      load();
    }
    roster.removeIf(e ->
        (entry.uid != null && entry.uid.equals(e.uid))
            || (e.eaName != null && e.eaName.equalsIgnoreCase(entry.eaName)));
    roster.add(entry);
    save();
  }

  /** Removes a player by EA name. Returns true if one was removed. */
  public static synchronized boolean remove(final String eaName) {
    if (roster == null) {
      load();
    }
    final boolean removed =
        roster.removeIf(e -> e.eaName != null && e.eaName.equalsIgnoreCase(eaName));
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
      roster.add(new Entry("Player4", "PC", "1003529700379", null));
      save();
      logger.info("Seeded apex_roster.json with Player4");
    } catch (final IOException | RuntimeException e) {
      logger.error("Failed to load apex_roster.json - starting with empty roster", e);
      roster = new ArrayList<>();
    }
  }

  private static void save() {
    try {
      Files.createDirectories(FILE.getParent());
      Files.writeString(FILE, GSON.toJson(roster), StandardCharsets.UTF_8);
    } catch (final IOException e) {
      logger.error("Failed to save apex_roster.json", e);
    }
  }
}
