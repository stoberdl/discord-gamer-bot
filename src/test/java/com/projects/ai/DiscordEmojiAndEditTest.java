package com.projects.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

/** create_app_emoji name rules and edit_message's embed replacement. */
class DiscordEmojiAndEditTest {

  @Test
  void emojiNamesKeepOnlyLettersDigitsUnderscores() {
    assertEquals("wow_night_elf", DiscordCommandExecutor.sanitizeEmojiName("wow night-elf"));
    assertEquals("wow_druid", DiscordCommandExecutor.sanitizeEmojiName("wow_druid"));
    assertEquals("", DiscordCommandExecutor.sanitizeEmojiName(null));
  }

  @Test
  void editWithEmbedReplacesTheEmbed() {
    final JsonObject cmd = JsonParser.parseString(
        "{\"message_id\":\"1\",\"embed\":{\"title\":\"Roster\",\"description\":\"d\","
            + "\"fields\":[{\"name\":\"owner\",\"value\":\"Lv 10\"}]}}").getAsJsonObject();
    final var edit = DiscordCommandExecutor.editRequest(cmd);
    assertEquals(1, edit.getEmbeds().size());
    assertEquals("Roster", edit.getEmbeds().get(0).getTitle());
    assertEquals("owner", edit.getEmbeds().get(0).getFields().get(0).getName());
  }

  @Test
  void editWithContentOnlyKeepsContent() {
    final JsonObject cmd =
        JsonParser.parseString("{\"message_id\":\"1\",\"content\":\"hi\"}").getAsJsonObject();
    final var edit = DiscordCommandExecutor.editRequest(cmd);
    assertEquals("hi", edit.getContent());
    assertTrue(edit.getEmbeds().isEmpty());
  }
}
