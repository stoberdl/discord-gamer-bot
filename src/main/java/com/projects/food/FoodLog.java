package com.projects.food;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.channel.ChannelType;
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.GenericComponentInteractionCreateEvent;
import net.dv8tion.jda.api.events.interaction.component.StringSelectInteractionEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.components.ActionRow;
import net.dv8tion.jda.api.interactions.components.buttons.Button;
import net.dv8tion.jda.api.interactions.components.buttons.ButtonStyle;
import net.dv8tion.jda.api.interactions.components.selections.StringSelectMenu;
import net.dv8tion.jda.api.utils.messages.MessageCreateBuilder;
import net.dv8tion.jda.api.utils.messages.MessageCreateData;
import net.dv8tion.jda.api.utils.messages.MessageEditData;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class FoodLog extends ListenerAdapter {
  private static final Logger logger = LoggerFactory.getLogger(FoodLog.class);
  public static final String OWNER = "100000000000000001";
  static final String PREFIX = "food:";
  private static final long MAX_BYTES = 20_000_000;
  private static final Path KEY = Path.of(System.getProperty("user.home"), ".gamer-bot", "food-key");
  private static final String URL = "http://192.168.1.86:8791/";
  private static final HttpClient HTTP =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

  /** What the host answered, or why it could not. */
  public record Answer(JsonObject json, String problem) {}

  /** A photo from the owner in their DM. A photo sent as a Discord reply is a normal DM reply. */
  public static boolean wants(final Message m) {
    return m.getChannelType() == ChannelType.PRIVATE
        && OWNER.equals(m.getAuthor().getId())
        && m.getMessageReference() == null
        && m.getAttachments().stream().anyMatch(FoodLog::isPhoto);
  }

  static boolean isPhoto(final Message.Attachment a) {
    final String n = a.getFileName().toLowerCase(Locale.ROOT);
    return !n.endsWith(".gif") && (a.isImage() || n.endsWith(".heic") || n.endsWith(".heif"));
  }

  public static void handle(final Message m) {
    Thread.startVirtualThread(() -> {
      try {
        m.getChannel().sendTyping().queue(null, e -> {});
        final JsonArray images = new JsonArray();
        long total = 0;
        for (final Message.Attachment a : m.getAttachments().stream().filter(FoodLog::isPhoto).limit(4).toList()) {
          total += a.getSize();
          if (total > MAX_BYTES) {
            m.reply("Those photos are too big together, send fewer.").queue();
            return;
          }
          try (InputStream in = a.getProxy().download().get(60, TimeUnit.SECONDS)) {
            images.add(Base64.getEncoder().encodeToString(in.readAllBytes()));
          }
        }
        final JsonObject body = new JsonObject();
        body.add("images", images);
        body.addProperty("note", m.getContentRaw());
        final Answer r = post("food/read", body.toString(), Duration.ofSeconds(240));
        if (r.json() == null) {
          m.reply(r.problem()).queue();
          return;
        }
        for (final JsonElement card : r.json().getAsJsonArray("cards")) {
          m.reply(render(card.getAsJsonObject())).mentionRepliedUser(false).queue();
        }
      } catch (final Exception e) {
        logger.warn("Food photo failed: {}", e.getClass().getSimpleName());
        m.reply("Something went wrong with that photo, try again.").queue(null, x -> {});
      }
    });
  }

  @Override
  public void onButtonInteraction(final ButtonInteractionEvent event) {
    act(event, null);
  }

  @Override
  public void onStringSelectInteraction(final StringSelectInteractionEvent event) {
    act(event, event.getValues().isEmpty() ? null : event.getValues().get(0));
  }

  private static void act(final GenericComponentInteractionCreateEvent event, final String value) {
    final String[] id = event.getComponentId().split(":");
    if (!event.getComponentId().startsWith(PREFIX) || id.length != 3) {
      return;
    }
    if (!OWNER.equals(event.getUser().getId()) || event.getChannelType() != ChannelType.PRIVATE) {
      event.deferEdit().queue();
      return;
    }
    event.deferEdit().queue();
    Thread.startVirtualThread(() -> {
      final JsonObject body = new JsonObject();
      body.addProperty("do", id[1]);
      body.addProperty("ticket", id[2]);
      if (value != null) {
        body.addProperty("value", value);
      }
      final Answer r = post("food/act", body.toString(), Duration.ofSeconds(90));
      if (r.json() == null) {
        event.getHook().sendMessage(r.problem()).queue(null, e -> {});
        return;
      }
      event.getHook().editOriginal(MessageEditData.fromCreateData(render(r.json())))
          .queue(null, e -> logger.warn("Food card edit failed: {}", e.getClass().getSimpleName()));
    });
  }

  /** One card from the host as a Discord message. */
  static MessageCreateData render(final JsonObject card) {
    return render(card, PREFIX, "Pick the product");
  }

  /** Also used by the to-do DMs ({@code com.projects.todo.TodoDm}), which have their own prefix. */
  public static MessageCreateData render(final JsonObject card, final String prefix, final String menuHint) {
    final MessageCreateBuilder b = new MessageCreateBuilder()
        .setContent(card.get("text").getAsString())
        .setAllowedMentions(List.of());
    final List<ActionRow> rows = new ArrayList<>();
    final String ticket = card.get("ticket").isJsonNull() ? "" : card.get("ticket").getAsString();
    final JsonArray menu = card.getAsJsonArray("menu");
    if (!menu.isEmpty()) {
      final StringSelectMenu.Builder s =
          StringSelectMenu.create(prefix + "pick:" + ticket).setPlaceholder(menuHint);
      for (final JsonElement o : menu) {
        final JsonArray x = o.getAsJsonArray();
        s.addOption(x.get(1).getAsString(), x.get(0).getAsString(), x.get(2).getAsString());
      }
      rows.add(ActionRow.of(s.build()));
    }
    final List<Button> buttons = new ArrayList<>();
    for (final JsonElement o : card.getAsJsonArray("buttons")) {
      final JsonArray x = o.getAsJsonArray();
      buttons.add(Button.of(
          "green".equals(x.get(2).getAsString()) ? ButtonStyle.SUCCESS : ButtonStyle.SECONDARY,
          prefix + x.get(0).getAsString() + ":" + ticket, x.get(1).getAsString()));
    }
    if (!buttons.isEmpty()) {
      rows.add(ActionRow.of(buttons));
    }
    return b.setComponents(rows).build();
  }

  public static Answer post(final String path, final String body, final Duration timeout) {
    try {
      final HttpRequest req = HttpRequest.newBuilder(URI.create(URL + path)).timeout(timeout)
          .header("Authorization", "Bearer " + Files.readString(KEY).trim())
          .header("Content-Type", "application/json")
          .POST(HttpRequest.BodyPublishers.ofString(body)).build();
      final HttpResponse<String> r =
          HTTP.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
      return answer(r.statusCode(), r.body());
    } catch (final IOException e) {
      return new Answer(null, "I can't reach the laptop right now, try again in a bit.");
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
      return new Answer(null, "Interrupted, try again.");
    }
  }

  static Answer answer(final int code, final String body) {
    try {
      final JsonObject j = JsonParser.parseString(body).getAsJsonObject();
      if (code == 200) {
        return new Answer(j, null);
      }
      return new Answer(null, j.has("detail") ? j.get("detail").getAsString() : "The laptop said no (" + code + ").");
    } catch (final RuntimeException e) {
      return new Answer(null, "The laptop said no (" + code + ").");
    }
  }
}
