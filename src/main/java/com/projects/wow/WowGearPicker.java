package com.projects.wow;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.projects.botconfig.AppPaths;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import net.dv8tion.jda.api.entities.emoji.Emoji;
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.StringSelectInteractionEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.components.ActionRow;
import net.dv8tion.jda.api.interactions.components.buttons.Button;
import net.dv8tion.jda.api.interactions.components.selections.StringSelectMenu;
import net.dv8tion.jda.api.utils.FileUpload;
import net.dv8tion.jda.api.utils.messages.MessageEditBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Character screens for the WoW Forever roster post. A dropdown under the roster image swaps the
 * image in place for the picked character's screen (scripts/render-wow.js: paper-doll columns of
 * Wowhead WoW Forever tooltips around a big character render); a small "Roster" button swaps it
 * back, and the 30 minute refresh always returns to the roster. Screens are drawn ahead of time,
 * right after each roster refresh, only for characters whose data changed.
 */
public final class WowGearPicker extends ListenerAdapter {
  private static final Logger logger = LoggerFactory.getLogger(WowGearPicker.class);
  static final String SELECT_ID = "wowroster:gear";
  static final String BACK_ID = "wowroster:back";
  static final String TALENTS_PREFIX = "wowroster:talents:";
  static final String GEAR_PREFIX = "wowroster:gearview:";

  static final String PAGE_PREFIX = "wowroster:page:";

  /** What the message shows: the roster or one of a character's pages (file suffix, button). */
  enum View {
    ROSTER("", "", ""), GEAR(".png", "Gear", "🛡️"), TALENTS("-talents.png", "Talents", "✨"),
    PROFESSIONS("-professions.png", "Professions", "⚗️"),
    EXPLORATION("-exploration.png", "Exploration", "🗺️");

    final String suffix;
    final String label;
    final String emoji;

    View(final String suffix, final String label, final String emoji) {
      this.suffix = suffix;
      this.label = label;
      this.emoji = emoji;
    }
  }
  static final Path DIR = Path.of(System.getProperty("user.home"), ".gamer-bot", "wow-gear");
  private static final Path ROSTER = DIR.resolve("roster.png");
  private static final Path HASHES = DIR.resolve("hashes.json");
  private static final long RENDER_TIMEOUT_SECONDS = 240;
  private static final int MAX_OPTIONS = 25;
  private static final Gson GSON = new Gson();

  
  record Pick(String slug, String name, String line) {}

  private static volatile List<Pick> picks = List.of();

  /** The dropdown entries for every visible character in the roster card, in roster order. */
  static List<Pick> picksFrom(final JsonObject card) {
    final List<Pick> out = new ArrayList<>();
    for (final JsonElement oe : card.getAsJsonArray("owners")) {
      final JsonObject o = oe.getAsJsonObject();
      for (final JsonElement ce : o.getAsJsonArray("chars")) {
        final JsonObject c = ce.getAsJsonObject();
        if (!c.has("visible") || !c.get("visible").getAsBoolean()) continue;
        final String name = c.get("name").getAsString();
        final String spec = WowForeverRoster.shortSpec(str(c, "spec"));
        out.add(new Pick(WowForeverApi.slug(name), name, "Lv " + c.get("level").getAsInt() + " "
            + (spec == null ? "" : spec + " ") + str(c, "cls") + " · " + str(o, "owner")));
      }
    }
    return out;
  }

  static void setPicks(final JsonObject card) {
    picks = List.copyOf(picksFrom(card));
  }

  /** The roster view: just the dropdown. */
  static List<ActionRow> rosterRows() {
    return rows(picks, null, View.ROSTER);
  }

  /**
   * Dropdown (with {@code selected} shown as chosen) and, on a character's pages only, a button
   * row: Roster plus the character's other pages.
   */
  static List<ActionRow> rows(final List<Pick> list, final String selected, final View view) {
    if (list.isEmpty()) return List.of();
    final StringSelectMenu.Builder menu = StringSelectMenu.create(SELECT_ID)
        .setPlaceholder("View a character’s details…");
    for (final Pick p : list.subList(0, Math.min(MAX_OPTIONS, list.size()))) {
      menu.addOption(cut(p.name()), p.slug(), cut(p.line()));
    }
    if (selected != null && list.stream().limit(MAX_OPTIONS).anyMatch(p -> p.slug().equals(selected))) {
      menu.setDefaultValues(selected);
    }
    final List<ActionRow> rows = new ArrayList<>();
    rows.add(ActionRow.of(menu.build()));
    if (view != View.ROSTER && selected != null) {
      final Button back = Button.secondary(BACK_ID, "Roster").withEmoji(Emoji.fromUnicode("↩️"));
      final List<Button> buttons = new ArrayList<>(List.of(back));
      for (final View v : View.values()) {
        if (v == View.ROSTER || v == view) continue;
        buttons.add(Button.secondary(PAGE_PREFIX + v.name() + ":" + selected, v.label)
            .withEmoji(Emoji.fromUnicode(v.emoji)));
      }
      rows.add(ActionRow.of(buttons));
    }
    return rows;
  }

  private static String cut(final String s) {
    return s == null ? "" : s.length() <= 100 ? s : s.substring(0, 99) + "…";
  }

  /** Keeps a copy of the roster image so the back button can put it back. */
  static void keepRoster(final Path image) {
    try {
      Files.createDirectories(DIR);
      Files.copy(image, ROSTER, StandardCopyOption.REPLACE_EXISTING);
    } catch (final IOException e) {
      logger.warn("WoW gear picker: keeping the roster image failed: {}", e.toString());
    }
  }

  @Override
  public void onStringSelectInteraction(final StringSelectInteractionEvent event) {
    if (!SELECT_ID.equals(event.getComponentId())) return;
    final String slug = event.getValues().isEmpty() ? null : event.getValues().get(0);
    // Only a slug from the current list is turned into a file name.
    show(event, slug, View.GEAR);
  }

  /** The picture file for a character page. */
  static Path pageFile(final String slug, final View view) {
    return DIR.resolve(slug + view.suffix);
  }

  /** Swaps the message to a character's gear screen or talent page. */
  private static <E extends net.dv8tion.jda.api.interactions.callbacks.IMessageEditCallback
      & net.dv8tion.jda.api.interactions.callbacks.IReplyCallback> void show(final E event,
      final String slug, final View view) {
    // Only a slug from the current list is turned into a file name.
    final Pick p = picks.stream().filter(x -> x.slug().equals(slug)).findFirst().orElse(null);
    final Path file = p == null ? null : pageFile(p.slug(), view);
    if (file == null || !Files.exists(file)) {
      event.reply("That page is still being drawn, try again in a minute.").setEphemeral(true).queue();
      return;
    }
    event.deferEdit().queue();
    event.getHook().editOriginal(new MessageEditBuilder()
        .setContent("**" + p.name() + "** · " + p.line()
            + (view == View.GEAR ? "" : " · " + view.label.toLowerCase(java.util.Locale.ROOT)))
        .setEmbeds(List.of())
        .setAttachments(FileUpload.fromData(file.toFile(),
            "wow-" + view.name().toLowerCase(java.util.Locale.ROOT) + "-" + p.slug() + ".png"))
        .setComponents(rows(picks, p.slug(), view))
        .build()).queue(ok -> {}, e -> logger.warn("WoW gear picker: edit failed: {}", e.toString()));
  }

  @Override
  public void onButtonInteraction(final ButtonInteractionEvent event) {
    final String id = event.getComponentId();
    final View page = pageOf(id);
    if (page != null) {
      show(event, id.substring(PAGE_PREFIX.length() + page.name().length() + 1), page);
      return;
    }
    // Buttons on posts from before the Professions/Exploration pages.
    if (id.startsWith(TALENTS_PREFIX)) {
      show(event, id.substring(TALENTS_PREFIX.length()), View.TALENTS);
      return;
    }
    if (id.startsWith(GEAR_PREFIX)) {
      show(event, id.substring(GEAR_PREFIX.length()), View.GEAR);
      return;
    }
    if (!BACK_ID.equals(id)) return;
    if (!Files.exists(ROSTER)) {
      event.reply("The roster is being redrawn, try again in a minute.").setEphemeral(true).queue();
      return;
    }
    event.deferEdit().queue();
    event.getHook().editOriginal(new MessageEditBuilder()
        .setContent(WowForeverRoster.TITLE)
        .setEmbeds(List.of())
        .setAttachments(FileUpload.fromData(ROSTER.toFile(), "wow-roster.png"))
        .setComponents(rosterRows())
        .build()).queue(ok -> {}, e -> logger.warn("WoW gear picker: back failed: {}", e.toString()));
  }

  /** The page a {@code wowroster:page:<VIEW>:<slug>} button opens, or null. */
  static View pageOf(final String id) {
    if (id == null || !id.startsWith(PAGE_PREFIX)) return null;
    final String rest = id.substring(PAGE_PREFIX.length());
    final int colon = rest.indexOf(':');
    if (colon <= 0) return null;
    try {
      final View v = View.valueOf(rest.substring(0, colon));
      return v == View.ROSTER ? null : v;
    } catch (final IllegalArgumentException e) {
      return null;
    }
  }

  /** Characters (by name) whose screen must be drawn: new data, or no picture on disk yet. */
  static List<String> stale(final JsonObject card, final Map<String, String> hashes,
      final java.util.function.Predicate<String> hasFile) {
    final List<String> out = new ArrayList<>();
    for (final JsonElement oe : card.getAsJsonArray("owners")) {
      for (final JsonElement ce : oe.getAsJsonObject().getAsJsonArray("chars")) {
        final JsonObject c = ce.getAsJsonObject();
        if (!c.has("visible") || !c.get("visible").getAsBoolean()) continue;
        final String slug = WowForeverApi.slug(c.get("name").getAsString());
        if (!hash(c).equals(hashes.get(slug)) || !hasFile.test(slug)) {
          out.add(c.get("name").getAsString());
        }
      }
    }
    return out;
  }

  static String hash(final JsonObject charJson) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1")
          .digest(charJson.toString().getBytes(StandardCharsets.UTF_8)));
    } catch (final NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  /** Draws the screens of changed characters into {@link #DIR}. Never throws. */
  static void refresh(final JsonObject card) {
    try {
      final Map<String, String> hashes = loadHashes();
      final List<String> todo = stale(card, hashes, s -> Files.exists(DIR.resolve(s + ".png")));
      if (todo.isEmpty()) return;
      final Path out = Files.createTempDirectory("wow-gear-");
      final JsonObject input = new JsonObject();
      input.add("owners", card.getAsJsonArray("owners"));
      input.addProperty("out_dir", out.toString());
      input.addProperty("cards", false);
      final JsonArray names = new JsonArray();
      todo.forEach(names::add);
      input.add("gear_for", names);
      final Path in = out.resolve("input.json");
      Files.writeString(in, GSON.toJson(input));
      if (!runNode(in, out)) return;
      // render-wow.js names files by position in the roster card (owners, then chars).
      int n = 0;
      Files.createDirectories(DIR);
      for (final JsonElement oe : card.getAsJsonArray("owners")) {
        for (final JsonElement ce : oe.getAsJsonObject().getAsJsonArray("chars")) {
          final JsonObject c = ce.getAsJsonObject();
          final int i = n++;
          final Path f = out.resolve("gear-" + i + ".png");
          if (!Files.exists(f)) continue;
          final String slug = WowForeverApi.slug(c.get("name").getAsString());
          Files.move(f, pageFile(slug, View.GEAR), StandardCopyOption.REPLACE_EXISTING);
          // render-wow.js writes talents-N, professions-N and exploration-N next to gear-N.
          for (final View v : List.of(View.TALENTS, View.PROFESSIONS, View.EXPLORATION)) {
            final Path extra = out.resolve(v.name().toLowerCase(java.util.Locale.ROOT) + "-" + i + ".png");
            if (Files.exists(extra)) {
              Files.move(extra, pageFile(slug, v), StandardCopyOption.REPLACE_EXISTING);
            }
          }
          hashes.put(slug, hash(c));
        }
      }
      Files.writeString(HASHES, GSON.toJson(hashes));
      logger.info("WoW gear picker: drew {} character screen(s)", todo.size());
    } catch (final IOException | RuntimeException e) {
      logger.warn("WoW gear picker: drawing character screens failed: {}", e.toString());
    }
  }

  private static boolean runNode(final Path input, final Path out) throws IOException {
    final Path script = Path.of(AppPaths.PROJECT_DIR, "scripts", "render-wow.js");
    final File log = out.resolve("render.log").toFile();
    final Process p = new ProcessBuilder("node", script.toString(), input.toString())
        .redirectOutput(out.resolve("result.json").toFile())
        .redirectError(log)
        .start();
    try {
      if (!p.waitFor(RENDER_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
        p.descendants().forEach(ProcessHandle::destroyForcibly);
        p.destroyForcibly();
        logger.warn("WoW gear picker: render-wow.js timed out");
        return false;
      }
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
      p.destroyForcibly();
      return false;
    }
    if (p.exitValue() != 0) {
      logger.warn("WoW gear picker: render-wow.js failed: {}",
          Files.readString(log.toPath()).strip());
      return false;
    }
    return true;
  }

  private static Map<String, String> loadHashes() {
    final Map<String, String> out = new HashMap<>();
    try {
      if (!Files.exists(HASHES)) return out;
      final JsonObject j = JsonParser.parseString(Files.readString(HASHES)).getAsJsonObject();
      j.entrySet().forEach(e -> out.put(e.getKey(), e.getValue().getAsString()));
    } catch (final IOException | RuntimeException e) {
      logger.info("WoW gear picker: hashes unreadable ({}), redrawing all", e.toString());
    }
    return out;
  }

  private static String str(final JsonObject o, final String k) {
    return o.has(k) && !o.get(k).isJsonNull() ? o.get(k).getAsString() : null;
  }
}
