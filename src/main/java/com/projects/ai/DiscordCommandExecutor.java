package com.projects.ai;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.awt.Color;
import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class DiscordCommandExecutor {
  private static final Logger logger = LoggerFactory.getLogger(DiscordCommandExecutor.class);
  private static final Pattern CMD_PATTERN = Pattern.compile("%%CMD(\\{.*?\\})%%", Pattern.DOTALL);
  private static final Gson gson = new Gson();
  private static final int MAX_DELETE_COUNT = 50;
  private static final int RENDER_TIMEOUT_SECONDS = 30;

  private DiscordCommandExecutor() {}

  public static Result parseAndExecute(final String rawResponse, final JDA jda,
      final String channelId) {
    final List<MessageEmbed> embeds = new ArrayList<>();
    final List<String> imagePaths = new ArrayList<>();
    final Matcher matcher = CMD_PATTERN.matcher(rawResponse);
    final StringBuilder cleanedText = new StringBuilder();
    int lastEnd = 0;

    while (matcher.find()) {
      cleanedText.append(rawResponse, lastEnd, matcher.start());
      lastEnd = matcher.end();

      final String json = matcher.group(1);
      try {
        final JsonObject cmd = gson.fromJson(json, JsonObject.class);
        final String action = cmd.get("action").getAsString();
        logger.info("[text kept private]", action, channelId, json);

        switch (action) {
          case "delete_messages" -> executeDeleteMessages(jda, channelId, cmd);
          case "delete_message" -> executeDeleteMessage(jda, channelId, cmd);
          case "pin_message" -> executePinMessage(jda, channelId, cmd);
          case "unpin_message" -> executeUnpinMessage(jda, channelId, cmd);
          case "send_embed" -> embeds.add(buildEmbed(cmd));
          case "send_card" -> {
            final String imgPath = executeSendCard(cmd);
            if (imgPath != null) {
              imagePaths.add(imgPath);
            }
          }
          default -> logger.warn("Unknown command action: {}", action);
        }
      } catch (final Exception e) {
        logger.error("[text kept private]", json, e);
      }
    }

    cleanedText.append(rawResponse, lastEnd, rawResponse.length());
    return new Result(cleanedText.toString().trim(), embeds, imagePaths);
  }

  private static void executeDeleteMessages(final JDA jda, final String channelId,
      final JsonObject cmd) {
    final TextChannel channel = jda.getTextChannelById(channelId);
    if (channel == null) {
      logger.warn("Channel not found: {}", channelId);
      return;
    }

    int count = cmd.has("count") ? cmd.get("count").getAsInt() : 1;
    count = Math.min(Math.max(count, 1), MAX_DELETE_COUNT);
    logger.info("Deleting {} messages in channel {}", count, channelId);

    final List<Message> messages = channel.getHistory().retrievePast(count).complete();
    if (messages.isEmpty()) {
      return;
    }

    if (messages.size() == 1) {
      messages.get(0).delete().complete();
    } else {
      channel.purgeMessages(messages);
    }
  }

  private static void executeDeleteMessage(final JDA jda, final String channelId,
      final JsonObject cmd) {
    final TextChannel channel = jda.getTextChannelById(channelId);
    if (channel == null) {
      return;
    }

    final String messageId = cmd.get("message_id").getAsString();
    logger.info("Deleting message {} in channel {}", messageId, channelId);
    channel.retrieveMessageById(messageId).complete().delete().complete();
  }

  private static void executePinMessage(final JDA jda, final String channelId,
      final JsonObject cmd) {
    final TextChannel channel = jda.getTextChannelById(channelId);
    if (channel == null) {
      return;
    }

    final String messageId = cmd.get("message_id").getAsString();
    logger.info("Pinning message {} in channel {}", messageId, channelId);
    channel.retrieveMessageById(messageId).complete().pin().complete();
  }

  private static void executeUnpinMessage(final JDA jda, final String channelId,
      final JsonObject cmd) {
    final TextChannel channel = jda.getTextChannelById(channelId);
    if (channel == null) {
      return;
    }

    final String messageId = cmd.get("message_id").getAsString();
    logger.info("Unpinning message {} in channel {}", messageId, channelId);
    channel.retrieveMessageById(messageId).complete().unpin().complete();
  }

  private static String executeSendCard(final JsonObject cmd) {
    try {
      final String json = gson.toJson(cmd);
      final ProcessBuilder pb = new ProcessBuilder("node", "/app/scripts/render-card.js", json);
      pb.redirectErrorStream(false);
      final Process process = pb.start();

      final StringBuilder stdout = new StringBuilder();
      final StringBuilder stderr = new StringBuilder();

      final Thread stderrThread = Thread.startVirtualThread(() -> {
        try (BufferedReader reader = new BufferedReader(
            new InputStreamReader(process.getErrorStream(), StandardCharsets.UTF_8))) {
          String line;
          while ((line = reader.readLine()) != null) {
            stderr.append(line).append("\n");
          }
        } catch (final Exception ignored) {}
      });

      try (BufferedReader reader = new BufferedReader(
          new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
        String line;
        while ((line = reader.readLine()) != null) {
          stdout.append(line);
        }
      }

      final boolean finished = process.waitFor(RENDER_TIMEOUT_SECONDS, TimeUnit.SECONDS);
      stderrThread.join(3000);

      if (!finished) {
        process.destroyForcibly();
        logger.warn("Card render timed out");
        return null;
      }

      if (!stderr.isEmpty()) {
        logger.warn("Card render stderr: {}", stderr.toString().trim());
      }

      if (process.exitValue() != 0) {
        logger.warn("Card render failed with exit code {}", process.exitValue());
        return null;
      }

      final String imagePath = stdout.toString().trim();
      if (imagePath.isEmpty() || !new File(imagePath).exists()) {
        logger.warn("Card render produced no output file");
        return null;
      }

      logger.info("Card rendered to {}", imagePath);
      return imagePath;

    } catch (final Exception e) {
      logger.error("Failed to render card", e);
      return null;
    }
  }

  private static MessageEmbed buildEmbed(final JsonObject cmd) {
    final EmbedBuilder eb = new EmbedBuilder();

    if (cmd.has("title")) {
      eb.setTitle(cmd.get("title").getAsString());
    }
    if (cmd.has("description")) {
      eb.setDescription(cmd.get("description").getAsString());
    }
    if (cmd.has("color")) {
      eb.setColor(Color.decode(cmd.get("color").getAsString()));
    } else {
      eb.setColor(Color.decode("#5865F2"));    }
  if (cmd.has("fields")) {
      final JsonArray fields = cmd.getAsJsonArray("fields");
      for (final JsonElement field : fields) {
        final JsonObject f = field.getAsJsonObject();
        final String name = f.get("name").getAsString();
        final String value = f.get("value").getAsString();
        final boolean inline = f.has("inline") && f.get("inline").getAsBoolean();
        eb.addField(name, value, inline);
      }
    }

    return eb.build();
  }

  public record Result(String text, List<MessageEmbed> embeds, List<String> imagePaths) {
    public boolean hasEmbeds() {
      return embeds != null && !embeds.isEmpty();
    }

    public boolean hasText() {
      return text != null && !text.isEmpty();
    }

    public boolean hasImages() {
      return imagePaths != null && !imagePaths.isEmpty();
    }
  }
}
