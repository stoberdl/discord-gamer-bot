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
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.InteractionHook;
import net.dv8tion.jda.api.interactions.components.ActionRow;
import net.dv8tion.jda.api.interactions.components.buttons.Button;
import net.dv8tion.jda.api.interactions.components.text.TextInput;
import net.dv8tion.jda.api.interactions.components.text.TextInputStyle;
import net.dv8tion.jda.api.interactions.modals.Modal;
import net.dv8tion.jda.api.interactions.modals.ModalMapping;
import net.dv8tion.jda.api.utils.FileUpload;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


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
      case "g" -> {
        final int gi = Integer.parseInt(parts[2]);
        final List<EnshroudedSettings.Group> groups = groups(ed);
        if (gi >= groups.size()) {
          event.reply("that group is gone - reopen settings").setEphemeral(true).queue();
          return;
        }
        event.replyModal(modal(ed, gi, groups.get(gi))).queue();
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
      final String key = m.getId();
      final JsonElement orig = EnshroudedSettings.lookup(ed.original, key);
      final String text = m.getAsString().trim();
      if (text.equals(EnshroudedSettings.display(key, orig))) {
        ed.changes.remove(key);
        continue;
      }
      try {
        final JsonElement parsed =
            EnshroudedSettings.parse(key, new com.google.gson.JsonPrimitive(text), orig);
        if (parsed.equals(orig)) {
          ed.changes.remove(key);
        } else {
          ed.changes.put(key, parsed);
        }
      } catch (final IllegalArgumentException e) {
        ed.errors.add(e.getMessage());
      }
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
      sb.append("• `").append(EnshroudedSettings.shortKey(c.getKey())).append("` ")
          .append(EnshroudedSettings.display(c.getKey(),
              EnshroudedSettings.lookup(ed.original, c.getKey())))
          .append(" → **").append(EnshroudedSettings.display(c.getKey(), c.getValue()))
          .append("**\n");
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

  private static List<EnshroudedSettings.Group> groups(final Editor ed) {
    return EnshroudedSettings.groups(EnshroudedSettings.editable(ed.original));
  }

  /** The editor embed: every value (staged edits shown old → new), then the read-only rest. */
  static MessageEmbed render(final Editor ed) {
    final EmbedBuilder eb = new EmbedBuilder()
        .setTitle("⚙️ Enshrouded server settings")
        .setColor(ed.changes.isEmpty() ? new Color(0x5865F2) : new Color(0xF1C40F));
    final StringBuilder desc = new StringBuilder(
        "[text kept private]"
            + "-# Closes by itself after " + IDLE.toMinutes() + " min untouched.");
    if (!ed.changes.isEmpty()) {
      desc.append("\n**").append(ed.changes.size()).append(" unsaved change")
          .append(ed.changes.size() == 1 ? "" : "s").append("**");
    }
    eb.setDescription(desc);
    for (final EnshroudedSettings.Group g : groups(ed)) {
      final StringBuilder sb = new StringBuilder();
      for (final String key : g.keys()) {
        final String old = EnshroudedSettings.display(key,
            EnshroudedSettings.lookup(ed.original, key));
        sb.append('`').append(EnshroudedSettings.shortKey(key)).append("` ");
        if (ed.changes.containsKey(key)) {
          sb.append("~~").append(old).append("~~ → **")
              .append(EnshroudedSettings.display(key, ed.changes.get(key))).append("**");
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

  static List<ActionRow> rows(final Editor ed) {
    final List<EnshroudedSettings.Group> groups = groups(ed);
    final List<ActionRow> rows = new ArrayList<>();
    final List<Button> row = new ArrayList<>();
    for (int i = 0; i < groups.size() && rows.size() < 4; i++) {
      row.add(Button.secondary(EDITOR + ed.id + ":g:" + i, groups.get(i).title())
          .withEmoji(emoji("✏️")));
      if (row.size() == 5) {
        rows.add(ActionRow.of(row));
        row.clear();
      }
    }
    if (!row.isEmpty() && rows.size() < 4) {
      rows.add(ActionRow.of(row));
    }
    final boolean dirty = !ed.changes.isEmpty();
    rows.add(ActionRow.of(
        Button.success(EDITOR + ed.id + ":save", "Save").withEmoji(emoji("💾"))
            .withDisabled(!dirty),
        Button.secondary(EDITOR + ed.id + ":undo", "Undo changes").withDisabled(!dirty),
        Button.danger(EDITOR + ed.id + ":close", "Close")));
    return rows;
  }

  
  static Modal modal(final Editor ed, final int gi, final EnshroudedSettings.Group g) {
    final List<ActionRow> inputs = new ArrayList<>();
    for (final String key : g.keys()) {
      final JsonElement orig = EnshroudedSettings.lookup(ed.original, key);
      final JsonElement value = ed.changes.getOrDefault(key, orig);
      final TextInput.Builder b = TextInput.create(key,
              EnshroudedApi.clip(EnshroudedSettings.shortKey(key), 42), TextInputStyle.SHORT)
          .setRequired(true)
          .setMaxLength(100)
          .setValue(EnshroudedSettings.display(key, value));
      final String hint = EnshroudedSettings.hint(key, orig);
      if (!hint.isEmpty()) {
        b.setPlaceholder(EnshroudedApi.clip(hint, 97));
      }
      inputs.add(ActionRow.of(b.build()));
    }
    return Modal.create(EDITOR + ed.id + ":m:" + gi, "Edit " + g.title() + " settings")
        .addComponents(inputs)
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
