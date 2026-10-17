package com.projects.gameserver;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.awt.Color;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.events.interaction.ModalInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.StringSelectInteractionEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.InteractionHook;
import net.dv8tion.jda.api.interactions.components.ActionRow;
import net.dv8tion.jda.api.interactions.components.buttons.Button;
import net.dv8tion.jda.api.interactions.components.selections.SelectOption;
import net.dv8tion.jda.api.interactions.components.selections.StringSelectMenu;
import net.dv8tion.jda.api.interactions.components.text.TextInput;
import net.dv8tion.jda.api.interactions.components.text.TextInputStyle;
import net.dv8tion.jda.api.interactions.modals.Modal;
import net.dv8tion.jda.api.interactions.modals.ModalMapping;
import net.dv8tion.jda.api.utils.FileUpload;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Buttons on the live Enshrouded status post, and the settings editor they open.
 *
 *
 * <p>So: Start / Stop / Restart / Update / Settings / Log on the post, usable by anyone (the owner
 * asked for any user, overriding the host handoff's admin-role suggestion). Settings opens a
 * private (ephemeral) editor per clicker with every value from the server file. Category ->
 * setting -> value dropdowns stage edits (a typed-value form covers free text and exact numbers),
 * Save posts them and closes it, and an untouched editor closes itself after {@link #IDLE}. Stop/Restart ask first when players are on.
 */
public final class EnshroudedControls extends ListenerAdapter {
  private static final Logger logger = LoggerFactory.getLogger(EnshroudedControls.class);

  static final String PREFIX = "ens:";
  private static final String CONFIRM = PREFIX + "ok:";
  private static final String EDITOR = PREFIX + "ed:";
  static final Duration IDLE = Duration.ofMinutes(10);
  // Interaction tokens die after 15 minutes; close before that or the delete can't land.
  private static final Duration HOOK_LIFE = Duration.ofMinutes(14);
  private static final int LOG_LINES = 80;

  private static final Map<String, Editor> EDITORS = new ConcurrentHashMap<>();
  private static final ScheduledExecutorService TIMER =
      Executors.newSingleThreadScheduledExecutor(
          r -> {
            final Thread t = new Thread(r, "enshrouded-editor");
            t.setDaemon(true);
            return t;
          });

  /** One open settings editor: the file as loaded, plus the staged (already parsed) edits. */
  static final class Editor {
    final String id;
    final String userId;
    final JsonObject original;
    final LinkedHashMap<String, JsonElement> changes = new LinkedHashMap<>();
    final List<String> errors = new ArrayList<>();
    volatile InteractionHook hook;
    volatile long hookIssuedAt;
    ScheduledFuture<?> closer;
    int category;
    String key;

    Editor(final String id, final String userId, final JsonObject original) {
      this.id = id;
      this.userId = userId;
      this.original = original;
    }
  }

  /** The two button rows on the live status post. */
  public static List<ActionRow> liveRows() {
    return List.of(
        ActionRow.of(
            Button.success(PREFIX + "start", "Start").withEmoji(emoji("▶️")),
            Button.danger(PREFIX + "stop", "Stop").withEmoji(emoji("⏹️")),
            Button.primary(PREFIX + "restart", "Restart").withEmoji(emoji("🔄")),
            Button.secondary(PREFIX + "update", "Update").withEmoji(emoji("⬇️"))),
        ActionRow.of(
            Button.primary(PREFIX + "settings", "Settings").withEmoji(emoji("⚙️")),
            Button.secondary(PREFIX + "log", "Log").withEmoji(emoji("📜"))));
  }

  private static net.dv8tion.jda.api.entities.emoji.Emoji emoji(final String s) {
    return net.dv8tion.jda.api.entities.emoji.Emoji.fromUnicode(s);
  }

  @Override
  public void onButtonInteraction(final ButtonInteractionEvent event) {
    final String id = event.getComponentId();
    if (!id.startsWith(PREFIX)) {
      return;
    }
    logger.info("[ENSHROUDED] {} pressed {}", who(event.getUser()), id);
    try {
      if (id.startsWith(EDITOR)) {
        handleEditorButton(event, id.substring(EDITOR.length()));
      } else if (id.startsWith(CONFIRM)) {
        final String op = id.substring(CONFIRM.length());
        event.deferEdit().queue();
        runAction(op, event.getUser(), event.getHook(), true);
      } else {
        handleLiveButton(event, id.substring(PREFIX.length()));
      }
    } catch (final RuntimeException e) {
      logger.error("Enshrouded button {} failed", id, e);
      if (!event.isAcknowledged()) {
        event.reply("something broke - try again").setEphemeral(true).queue(null, err -> {});
      }
    }
  }

  private static void handleLiveButton(final ButtonInteractionEvent event, final String op) {
    switch (op) {
      case "start", "update" -> {
        event.deferReply(true).queue();
        runAction(op, event.getUser(), event.getHook(), false);
      }
      case "stop", "restart" -> {
        final int players = EnshroudedStatusMonitor.lastPlayers();
        if (players > 0) {
          event.reply("**" + players + (players == 1 ? " player is" : " players are")
                  + " on the server.** " + cap(op) + " anyway? (the world saves first)")
              .addActionRow(Button.danger(CONFIRM + op, "Yes, " + op))
              .setEphemeral(true)
              .queue();
          return;
        }
        event.deferReply(true).queue();
        runAction(op, event.getUser(), event.getHook(), false);
      }
      case "settings" -> openEditor(event);
      case "log" -> {
        event.deferReply(true).queue();
        Thread.startVirtualThread(() -> sendLog(event.getHook()));
      }
      default -> event.reply("unknown control").setEphemeral(true).queue();
    }
  }

  /** start/stop/restart/update on a virtual thread; the result replaces the deferred reply. */
  private static void runAction(final String op, final User user, final InteractionHook hook,
      final boolean clearButtons) {
    Thread.startVirtualThread(() -> {
      if ("start".equals(op) || "restart".equals(op)) {
        hook.editOriginal("⏳ " + cap(op) + "ing... can take about a minute").queue(null, e -> {});
      }
      final EnshroudedApi.Reply r = EnshroudedApi.action(op);
      logger.info("[ENSHROUDED] {} ran {} -> {} {}", who(user), op, r.code(), r.describe());
      String text = (r.ok() ? "✅ " : "❌ ") + cap(op) + ": " + r.describe();
      if ("update".equals(op) && r.ok()) {
        text += "\nThe status post shows ⏳ while it updates and goes back to 🟢 when it's done.";
      }
      final var edit = hook.editOriginal(text);
      if (clearButtons) {
        edit.setComponents();
      }
      edit.queue(null, e -> {});
      EnshroudedStatusMonitor.refreshSoon();
    });
  }

  private static void sendLog(final InteractionHook hook) {
    final EnshroudedApi.Reply r = EnshroudedApi.log(LOG_LINES);
    if (!r.ok()) {
      hook.editOriginal("❌ log: " + r.describe()).queue(null, e -> {});
      return;
    }
    final String body = r.body().replace("```", "'''");
    if (body.length() <= 1900) {
      hook.editOriginal("```\n" + (body.isBlank() ? "(empty)" : body) + "\n```")
          .queue(null, e -> {});
    } else {
      hook.editOriginal("Last " + LOG_LINES + " lines of the server log:")
          .setFiles(FileUpload.fromData(body.getBytes(StandardCharsets.UTF_8), "enshrouded.log"))
          .queue(null, e -> {});
    }
  }

  // --- settings editor ---------------------------------------------------

  private static void openEditor(final ButtonInteractionEvent event) {
    event.deferReply(true).queue();
    final InteractionHook hook = event.getHook();
    final User user = event.getUser();
    Thread.startVirtualThread(() -> {
      final EnshroudedApi.Reply r = EnshroudedApi.settings();
      final JsonObject settings = r.json();
      if (!r.ok() || settings == null) {
        hook.editOriginal("❌ couldn't load settings: " + r.describe()).queue(null, e -> {});
        return;
      }
      final Editor ed = new Editor(UUID.randomUUID().toString().substring(0, 8), user.getId(),
          settings);
      EDITORS.put(ed.id, ed);
      hook.editOriginalEmbeds(render(ed)).setComponents(rows(ed)).queue(null, e -> {});
      touch(ed, hook, true);
    });
  }

  private static void handleEditorButton(final ButtonInteractionEvent event, final String rest) {
    final String[] parts = rest.split(":");
    final Editor ed = EDITORS.get(parts[0]);
    if (ed == null) {
      event.reply("this editor closed - press ⚙️ Settings on the status post again")
          .setEphemeral(true).queue();
      return;
    }
    switch (parts[1]) {
      case "type" -> {
        event.replyModal(modal(ed)).queue();
        touch(ed, ed.hook, false);
      }
      case "undo" -> {
        ed.changes.clear();
        ed.errors.clear();
        event.editMessageEmbeds(render(ed)).setComponents(rows(ed)).queue();
        touch(ed, event.getHook(), true);
      }
      case "close" -> {
        event.deferEdit().queue();
        ed.hook = event.getHook();
        close(ed);
      }
      case "save" -> {
        event.deferEdit().queue();
        ed.hook = event.getHook();
        ed.hookIssuedAt = System.currentTimeMillis();
        final User user = event.getUser();
        Thread.startVirtualThread(() -> save(ed, user));
      }
      default -> event.reply("unknown editor button").setEphemeral(true).queue();
    }
  }

  /** The three editor dropdowns: category, setting, value. */
  @Override
  public void onStringSelectInteraction(final StringSelectInteractionEvent event) {
    final String id = event.getComponentId();
    if (!id.startsWith(EDITOR)) {
      return;
    }
    final String[] parts = id.substring(EDITOR.length()).split(":");
    final Editor ed = EDITORS.get(parts[0]);
    if (ed == null) {
      event.reply("this editor closed - press ⚙️ Settings on the status post again")
          .setEphemeral(true).queue();
      return;
    }
    final String picked = event.getValues().isEmpty() ? "" : event.getValues().get(0);
    select(ed, parts[1], picked);
    event.editMessageEmbeds(render(ed)).setComponents(rows(ed)).queue();
    touch(ed, event.getHook(), true);
  }

  /** Applies one dropdown pick to the editor state. Pure, so tests can drive it. */
  static void select(final Editor ed, final String which, final String picked) {
    ed.errors.clear();
    switch (which) {
      case "cat" -> {
        final List<EnshroudedSettings.Group> cats = categories(ed);
        final int ci = Math.max(0, Math.min(cats.size() - 1, Integer.parseInt(picked)));
        ed.category = ci;
        ed.key = cats.get(ci).keys().get(0);
      }
      case "key" -> ed.key = picked;
      case "val" -> stage(ed, ed.key, picked);
      default -> { }
    }
  }

  /** Stages (or un-stages, when it equals the file) one typed or picked value. */
  static void stage(final Editor ed, final String key, final String text) {
    final JsonElement orig = EnshroudedSettings.lookup(ed.original, key);
    if (text.trim().equals(EnshroudedSettings.display(key, orig))) {
      ed.changes.remove(key);
      return;
    }
    try {
      final JsonElement parsed =
          EnshroudedSettings.parse(key, new com.google.gson.JsonPrimitive(text.trim()), orig);
      if (parsed.equals(orig)) {
        ed.changes.remove(key);
      } else {
        ed.changes.put(key, parsed);
      }
    } catch (final IllegalArgumentException e) {
      ed.errors.add(e.getMessage());
    }
  }

  @Override
  public void onModalInteraction(final ModalInteractionEvent event) {
    final String id = event.getModalId();
    if (!id.startsWith(EDITOR)) {
      return;
    }
    final String[] parts = id.substring(EDITOR.length()).split(":");
    final Editor ed = EDITORS.get(parts[0]);
    if (ed == null) {
      event.reply("this editor closed while you were typing - press ⚙️ Settings again")
          .setEphemeral(true).queue();
      return;
    }
    event.deferEdit().queue();
    ed.errors.clear();
    for (final ModalMapping m : event.getValues()) {
      stage(ed, m.getId(), m.getAsString());
    }
    event.getHook().editOriginalEmbeds(render(ed)).setComponents(rows(ed)).queue(null, e -> {});
    touch(ed, event.getHook(), true);
  }

  private static void save(final Editor ed, final User user) {
    if (ed.changes.isEmpty()) {
      close(ed);
      return;
    }
    final EnshroudedSettings.Prepared p = EnshroudedSettings.prepare(ed.original, ed.changes);
    final EnshroudedApi.Reply r = EnshroudedApi.postSettings(p.patch());
    final JsonObject j = r.json();
    final List<String> hostErrors = errors(j);
    logger.info("[ENSHROUDED] {} saved settings {} -> {} {}", who(user), p.patch(), r.code(),
        r.ok() ? (hostErrors.isEmpty() ? "ok" : hostErrors) : r.describe());
    if (!r.ok() || !hostErrors.isEmpty()) {
      ed.errors.clear();
      ed.errors.add("Save failed, nothing changed: "
          + (hostErrors.isEmpty() ? r.describe() : String.join("; ", hostErrors)));
      ed.hook.editOriginalEmbeds(render(ed)).setComponents(rows(ed)).queue(null, e -> {});
      touch(ed, ed.hook, true);
      return;
    }
    final StringBuilder sb = new StringBuilder("✅ Saved ").append(ed.changes.size())
        .append(ed.changes.size() == 1 ? " change" : " changes")
        .append(". They apply on the next restart.\n");
    for (final var c : ed.changes.entrySet()) {
      sb.append("• ").append(EnshroudedSettingInfo.name(c.getKey())).append(": ")
          .append(pretty(c.getKey(), EnshroudedSettings.lookup(ed.original, c.getKey())))
          .append(" → **").append(pretty(c.getKey(), c.getValue())).append("**\n");
    }
    for (final String n : p.notes()) {
      sb.append("• ").append(n).append('\n');
    }
    if (j != null && j.has("note") && !j.get("note").isJsonNull()) {
      sb.append("-# ").append(j.get("note").getAsString()).append('\n');
    }
    final InteractionHook hook = ed.hook;
    close(ed);
    hook.sendMessage(EnshroudedApi.clip(sb.toString(), 1900))
        .addActionRow(Button.primary(PREFIX + "restart", "Restart now").withEmoji(emoji("🔄")))
        .setEphemeral(true)
        .queue(null, e -> {});
  }

  /** Records the newest hook and (re)arms the idle close. */
  private static synchronized void touch(final Editor ed, final InteractionHook hook,
      final boolean freshHook) {
    if (!EDITORS.containsKey(ed.id)) {
      return;
    }
    if (freshHook) {
      ed.hook = hook;
      ed.hookIssuedAt = System.currentTimeMillis();
    }
    if (ed.closer != null) {
      ed.closer.cancel(false);
    }
    final long hookLeft =
        ed.hookIssuedAt + HOOK_LIFE.toMillis() - System.currentTimeMillis();
    final long delay = Math.max(1000, Math.min(IDLE.toMillis(), hookLeft));
    ed.closer = TIMER.schedule(() -> close(ed), delay, TimeUnit.MILLISECONDS);
  }

  private static synchronized void close(final Editor ed) {
    if (EDITORS.remove(ed.id) == null) {
      return;
    }
    if (ed.closer != null) {
      ed.closer.cancel(false);
    }
    if (ed.hook != null) {
      ed.hook.deleteOriginal().queue(null, e -> {});
    }
  }

  private static List<EnshroudedSettings.Group> categories(final Editor ed) {
    return EnshroudedSettings.categories(EnshroudedSettings.editable(ed.original));
  }

  /** How a value reads to people: On/Off for toggles, 1.5× for multipliers, 30m for times. */
  static String pretty(final String key, final JsonElement value) {
    if (value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isBoolean()) {
      return value.getAsBoolean() ? "On" : "Off";
    }
    final String d = EnshroudedSettings.display(key, value);
    return EnshroudedSettings.isMultiplier(key) && !"-".equals(d) ? d + "×" : d;
  }

  private static String shown(final Editor ed, final String key) {
    return EnshroudedSettings.display(key,
        ed.changes.getOrDefault(key, EnshroudedSettings.lookup(ed.original, key)));
  }

  /** The editor embed: every value (staged edits shown old → new), then the read-only rest. */
  static MessageEmbed render(final Editor ed) {
    final EmbedBuilder eb = new EmbedBuilder()
        .setTitle("⚙️ Enshrouded server settings")
        .setColor(ed.changes.isEmpty() ? new Color(0x5865F2) : new Color(0xF1C40F));
    final StringBuilder desc = new StringBuilder(
        "Pick a **category**, a **setting**, then its new **value** below - or ✏️ type one."
            + " **Save** when done; changes apply on the next server restart.\n"
            + "-# Closes by itself after " + IDLE.toMinutes() + " min untouched.");
    if (!ed.changes.isEmpty()) {
      desc.append("\n**").append(ed.changes.size()).append(" unsaved change")
          .append(ed.changes.size() == 1 ? "" : "s").append("**");
    }
    eb.setDescription(desc);
    if (ed.key != null) {
      final EnshroudedSettingInfo.Info info = EnshroudedSettingInfo.of(ed.key);
      final JsonElement orig = EnshroudedSettings.lookup(ed.original, ed.key);
      final StringBuilder sel = new StringBuilder();
      if (!info.effect().isEmpty()) {
        sel.append(info.effect()).append('\n');
      }
      sel.append("Server now: **").append(pretty(ed.key, orig)).append("**");
      if (ed.changes.containsKey(ed.key)) {
        sel.append(" → after save: **").append(pretty(ed.key, ed.changes.get(ed.key)))
            .append("**");
      }
      sel.append("\n-# `").append(ed.key).append('`');
      eb.addField("▶ " + info.name(), EnshroudedApi.clip(sel.toString(), 1024), false);
    }
    for (final EnshroudedSettings.Group g : categories(ed)) {
      final StringBuilder sb = new StringBuilder();
      for (final String key : g.keys()) {
        final String old = pretty(key, EnshroudedSettings.lookup(ed.original, key));
        sb.append(key.equals(ed.key) ? "▶ " : "").append(EnshroudedSettingInfo.name(key))
            .append(": ");
        if (ed.changes.containsKey(key)) {
          sb.append("~~").append(old).append("~~ → **")
              .append(pretty(key, ed.changes.get(key))).append("**");
        } else {
          sb.append(old);
        }
        sb.append('\n');
      }
      eb.addField(g.title(), EnshroudedApi.clip(sb.toString(), 1024), true);
    }
    final List<String> notes =
        EnshroudedSettings.prepare(ed.original, ed.changes).notes();
    if (!notes.isEmpty()) {
      eb.addField("On save", String.join("\n", notes), false);
    }
    if (!ed.errors.isEmpty()) {
      eb.addField("⚠️ Not applied",
          EnshroudedApi.clip(String.join("\n", ed.errors), 1024), false);
    }
    final List<String> ro = EnshroudedSettings.readOnly(ed.original);
    if (!ro.isEmpty()) {
      eb.addField("Read-only (ports, paths, groups - not changeable from Discord)",
          EnshroudedApi.clip(String.join("\n", ro), 1024), false);
    }
    return eb.build();
  }

  /** Category dropdown, setting dropdown, value dropdown, then Save / Type / Undo / Close. */
  static List<ActionRow> rows(final Editor ed) {
    final List<EnshroudedSettings.Group> cats = categories(ed);
    final EnshroudedSettings.Group cat = cats.get(Math.min(ed.category, cats.size() - 1));
    if (ed.key == null || !cat.keys().contains(ed.key)) {
      ed.key = cat.keys().get(0);
    }
    final StringSelectMenu.Builder catMenu =
        StringSelectMenu.create(EDITOR + ed.id + ":cat").setPlaceholder("Category");
    for (int i = 0; i < cats.size(); i++) {
      final EnshroudedSettings.Group g = cats.get(i);
      final long dirty = g.keys().stream().filter(ed.changes::containsKey).count();
      catMenu.addOptions(SelectOption.of(g.title(), String.valueOf(i))
          .withDescription(g.keys().size() + " settings" + (dirty > 0 ? " · " + dirty
              + " changed" : ""))
          .withDefault(g == cat));
    }
    final StringSelectMenu.Builder keyMenu =
        StringSelectMenu.create(EDITOR + ed.id + ":key").setPlaceholder("Setting");
    for (final String key : cat.keys()) {
      final String now = ed.changes.containsKey(key)
          ? pretty(key, EnshroudedSettings.lookup(ed.original, key)) + " → "
              + pretty(key, ed.changes.get(key))
          : pretty(key, EnshroudedSettings.lookup(ed.original, key));
      final String effect = EnshroudedSettingInfo.of(key).effect();
      keyMenu.addOptions(SelectOption.of(
              EnshroudedApi.clip(EnshroudedSettingInfo.name(key) + " (" + now + ")", 97), key)
          .withDescription(EnshroudedApi.clip(
              (ed.changes.containsKey(key) ? "CHANGED · " : "") + (effect.isEmpty()
                  ? EnshroudedSettings.shortKey(key) : effect), 97))
          .withDefault(key.equals(ed.key)));
    }
    final JsonElement orig = EnshroudedSettings.lookup(ed.original, ed.key);
    final List<EnshroudedSettings.Choice> choices = EnshroudedSettings.choices(ed.key, orig);
    final String current = shown(ed, ed.key);
    final StringSelectMenu valueMenu;
    if (choices.isEmpty()) {
      valueMenu = StringSelectMenu.create(EDITOR + ed.id + ":val")
          .setPlaceholder(EnshroudedApi.clip(EnshroudedSettingInfo.name(ed.key) + ": " + current
              + "  (use ✏️ Type a value)", 100))
          .addOptions(SelectOption.of("-", "-"))
          .setDisabled(true)
          .build();
    } else {
      final StringSelectMenu.Builder vb = StringSelectMenu.create(EDITOR + ed.id + ":val")
          .setPlaceholder(EnshroudedApi.clip("New value for " + EnshroudedSettingInfo.name(ed.key),
              100));
      for (final EnshroudedSettings.Choice c : choices) {
        final boolean isFile = c.value().equals(EnshroudedSettings.display(ed.key, orig))
            || (orig != null && orig.isJsonPrimitive() && orig.getAsJsonPrimitive().isBoolean()
                && c.value().equals(orig.getAsString()));
        final boolean isNow = c.value().equals(current)
            || (orig != null && orig.isJsonPrimitive() && orig.getAsJsonPrimitive().isBoolean()
                && c.value().equals(ed.changes.getOrDefault(ed.key, orig).getAsString()));
        final String label = EnshroudedSettings.isMultiplier(ed.key) ? c.label() + "×" : c.label();
        final String effect = EnshroudedSettingInfo.optionEffect(ed.key, c.value());
        final String desc = isFile
            ? (effect.isEmpty() ? "current server value" : effect + " · current server value")
            : effect;
        SelectOption o = SelectOption.of(label, c.value()).withDefault(isNow);
        if (!desc.isEmpty()) {
          o = o.withDescription(EnshroudedApi.clip(desc, 97));
        }
        vb.addOptions(o);
      }
      valueMenu = vb.build();
    }
    final boolean dirty = !ed.changes.isEmpty();
    return List.of(
        ActionRow.of(catMenu.build()),
        ActionRow.of(keyMenu.build()),
        ActionRow.of(valueMenu),
        ActionRow.of(
            Button.success(EDITOR + ed.id + ":save", "Save").withEmoji(emoji("💾"))
                .withDisabled(!dirty),
            Button.secondary(EDITOR + ed.id + ":type", "Type a value").withEmoji(emoji("✏️")),
            Button.secondary(EDITOR + ed.id + ":undo", "Undo all").withDisabled(!dirty),
            Button.danger(EDITOR + ed.id + ":close", "Close")));
  }

  /** A one-field form for the selected setting, prefilled with its current (or staged) value. */
  static Modal modal(final Editor ed) {
    final String key = ed.key;
    final JsonElement orig = EnshroudedSettings.lookup(ed.original, key);
    final TextInput.Builder b = TextInput.create(key,
            EnshroudedApi.clip(EnshroudedSettingInfo.name(key), 42), TextInputStyle.SHORT)
        .setRequired(true)
        .setMaxLength(100)
        .setValue(shown(ed, key));
    final String hint = EnshroudedSettings.hint(key, orig);
    if (!hint.isEmpty()) {
      b.setPlaceholder(EnshroudedApi.clip(hint, 97));
    }
    return Modal.create(EDITOR + ed.id + ":m",
            EnshroudedApi.clip("Set " + EnshroudedSettingInfo.name(key), 45))
        .addComponents(ActionRow.of(b.build()))
        .build();
  }

  static List<String> errors(final JsonObject j) {
    final List<String> out = new ArrayList<>();
    if (j != null && j.has("errors") && j.get("errors").isJsonArray()) {
      final JsonArray arr = j.getAsJsonArray("errors");
      for (final JsonElement e : arr) {
        out.add(e.isJsonPrimitive() ? e.getAsString() : e.toString());
      }
    }
    return out;
  }

  private static String cap(final String s) {
    return Character.toUpperCase(s.charAt(0)) + s.substring(1);
  }

  private static String who(final User u) {
    return u.getName() + " (" + u.getId() + ")";
  }
}
