package com.projects.ai;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.projects.botconfig.AppPaths;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class PersonaEmojis {
  private static final Logger logger = LoggerFactory.getLogger(PersonaEmojis.class);

  private static final Path FILE = Paths.get(AppPaths.PROJECT_DIR, "data/persona_emojis.json");

  /**
   * One pass over both spellings so a repaired tag can't then be re-matched as shorthand: either a
   * full {@code <a:name:12345>} tag (whatever id it carries) or a bare {@code :name:}.
   */
  private static final Pattern EMOJI_TOKEN =
      Pattern.compile("<a?:([A-Za-z0-9_]{2,32}):\\d+>|:([A-Za-z0-9_]{2,32}):");

  /**
   * One face: the emoji name, its real {@code <a:name:id>} tag, when the character uses it, and the
   * situation it belongs to. The group is what the prompt is organised by, because a flat
   * alphabetical wall of 51 names gets picked from by position rather than by meaning.
   */
  public record Face(String name, String tag, String use, String group) {}

  /**
   * The faces used in the last few replies, newest first. Bounded and global rather than per
   * session: the point is that the same face does not turn up in reply after reply, and the replies
   * a person sees are one stream regardless of which session produced them.
   *
   */
  private static final java.util.Deque<String> RECENT = new java.util.ArrayDeque<>();
  private static final int RECENT_MEMORY = 6;

  private static volatile Map<String, List<Face>> byPersona;
  private static volatile Map<String, String> tagByName;
  private static volatile long loadedFrom = -1;
  private static volatile boolean pinnedForTest;

  /** Records which faces a finished reply used, so the next prompt can steer away from them. */
  public static void noteUsed(final String text) {
    if (text == null || text.indexOf(':') < 0) {
      return;
    }
    load();
    synchronized (RECENT) {
      final Matcher m = Pattern.compile("<a?:([A-Za-z0-9_]{2,32}):\\d+>").matcher(text);
      while (m.find()) {
        final String name = m.group(1).toLowerCase(Locale.ROOT);
        if (!tagByName.containsKey(name)) {
          continue;
        }
        RECENT.remove(name);
        RECENT.addFirst(name);
        while (RECENT.size() > RECENT_MEMORY) {
          RECENT.removeLast();
        }
      }
    }
  }

  /** The faces used most recently, newest first. */
  static List<String> recent() {
    synchronized (RECENT) {
      return List.copyOf(RECENT);
    }
  }

  /** Test hook: forget which faces were used recently. */
  static void clearRecentForTest() {
    synchronized (RECENT) {
      RECENT.clear();
    }
  }

  private PersonaEmojis() {}

  /** The faces belonging to a character, in file order. Empty when it has none. */
  public static List<Face> facesFor(final String persona) {
    if (persona == null) {
      return List.of();
    }
    load();
    return byPersona.getOrDefault(persona.toLowerCase(Locale.ROOT), List.of());
  }

  /**
   * The {@code ## Your emojis} section for a character's system prompt, or "" when it owns none.
   *
   * <p>Deliberately lists the short {@code :name:} form rather than the real tag: the id is noise
   * the model has to copy perfectly and never does, and {@link #resolve} puts it back anyway.
   */
  public static String promptBlock(final String persona) {
    final List<Face> faces = facesFor(persona);
    if (faces.isEmpty()) {
      return "";
    }
    final StringBuilder sb = new StringBuilder("## Your emojis\n\n");
    sb.append("These are yours. They are pictures of you, nobody else in the server has them, and "
        + "they are the only emojis you ever use. Write one as `:name:` and it comes out as the "
        + "picture. Never use a normal unicode emoji, and never invent a name that is not on this "
        + "list.\n\nPut one where the reaction actually lands, which is as often in the middle of "
        + "a message as at the end of it, and leave it out of most messages entirely. A face "
        + "stamped on the end of every reply, always in the same place, reads as a machine "
        + "signing its work.\n\nPick by what you actually feel about the message in front of you, "
        + "not by what is convenient. They are grouped by situation below for exactly that reason. "
        + "If the honest answer is that you feel nothing in particular, that is what the flat ones "
        + "are for, and often the right answer is none at all.\n\n");
    String group = null;
    for (final Face f : faces) {
      if (!f.group().isEmpty() && !f.group().equals(group)) {
        group = f.group();
        sb.append('\n').append("**").append(group).append("**\n");
      }
      sb.append("- `:").append(f.name()).append(":` ").append(f.use()).append('\n');
    }
    final List<String> recent = recent();
    if (!recent.isEmpty()) {
      sb.append("\nYou have just used, most recent first: ")
          .append(String.join(", ", recent))
          .append(". Reaching for one of those again so soon is how a character turns into a "
              + "stamp. Use a different one or none.\n");
    }
    return sb.toString().stripTrailing();
  }

  
  public static String resolve(final String text) {
    if (text == null || text.indexOf(':') < 0) {
      return text;
    }
    load();
    if (tagByName.isEmpty()) {
      return text;
    }
    final Matcher m = EMOJI_TOKEN.matcher(text);
    final StringBuilder out = new StringBuilder(text.length());
    while (m.find()) {
      final String name = m.group(1) != null ? m.group(1) : m.group(2);
      final String tag = tagByName.get(name.toLowerCase(Locale.ROOT));
      m.appendReplacement(out, Matcher.quoteReplacement(tag != null ? tag : m.group()));
    }
    m.appendTail(out);
    return out.toString();
  }

  private static void load() {
    if (pinnedForTest) {
      return;
    }
    long stamp = -1;
    try {
      stamp = Files.getLastModifiedTime(FILE).toMillis();
    } catch (final IOException e) {
      stamp = -1;
    }
    if (byPersona != null && stamp == loadedFrom) {
      return;
    }
    final Map<String, List<Face>> faces = new LinkedHashMap<>();
    final Map<String, String> tags = new LinkedHashMap<>();
    if (stamp >= 0) {
      try {
        final JsonObject root = JsonParser.parseString(Files.readString(FILE)).getAsJsonObject();
        for (final Map.Entry<String, JsonElement> e : root.entrySet()) {
          final JsonArray arr = e.getValue().getAsJsonArray();
          final List<Face> list = new ArrayList<>();
          for (final JsonElement el : arr) {
            final JsonObject o = el.getAsJsonObject();
            final Face face = new Face(o.get("name").getAsString(), o.get("tag").getAsString(),
                o.has("use") ? o.get("use").getAsString() : "",
                o.has("group") ? o.get("group").getAsString() : "");
            list.add(face);
            tags.put(face.name().toLowerCase(Locale.ROOT), face.tag());
          }
          faces.put(e.getKey().toLowerCase(Locale.ROOT), List.copyOf(list));
        }
        logger.info("[PERSONA] loaded {} emoji faces across {} characters", tags.size(),
            faces.size());
      } catch (final IOException | RuntimeException ex) {
        logger.warn("[PERSONA] could not read {}: {}", FILE, ex.toString());
      }
    }
    byPersona = Map.copyOf(faces);
    tagByName = Map.copyOf(tags);
    loadedFrom = stamp;
  }

  /** Test hook: inject faces for one character (null resets to the file on disk). */
  static void setFacesForTest(final String persona, final List<Face> faces) {
    if (faces == null) {
      pinnedForTest = false;
      byPersona = null;
      tagByName = null;
      loadedFrom = -1;
      return;
    }
    final Map<String, String> tags = new LinkedHashMap<>();
    faces.forEach(f -> tags.put(f.name().toLowerCase(Locale.ROOT), f.tag()));
    byPersona = Map.of(persona.toLowerCase(Locale.ROOT), List.copyOf(faces));
    tagByName = Map.copyOf(tags);
    pinnedForTest = true;
  }
}
