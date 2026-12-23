package com.projects.food;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;

import com.google.gson.JsonParser;
import java.util.List;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.MessageReference;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.entities.channel.ChannelType;
import org.junit.jupiter.api.Test;

class FoodLogTest {
  private static Message photo(final String author, final ChannelType type, final String file, final boolean reply) {
    final Message m = mock(Message.class);
    final User u = mock(User.class);
    final Message.Attachment a = mock(Message.Attachment.class);
    lenient().when(u.getId()).thenReturn(author);
    lenient().when(m.getAuthor()).thenReturn(u);
    lenient().when(m.getChannelType()).thenReturn(type);
    lenient().when(m.getMessageReference()).thenReturn(reply ? mock(MessageReference.class) : null);
    lenient().when(a.getFileName()).thenReturn(file);
    lenient().when(a.isImage()).thenReturn(!file.endsWith(".pdf") && !file.endsWith(".HEIC"));
    lenient().when(m.getAttachments()).thenReturn(List.of(a));
    return m;
  }

  @Test
  void onlyTheOwnersPhotosInDms() {
    assertTrue(FoodLog.wants(photo(FoodLog.OWNER, ChannelType.PRIVATE, "a.jpg", false)));
    assertTrue(FoodLog.wants(photo(FoodLog.OWNER, ChannelType.PRIVATE, "a.HEIC", false)));
    assertFalse(FoodLog.wants(photo("100000000000000023", ChannelType.PRIVATE, "a.jpg", false)));
    assertFalse(FoodLog.wants(photo(FoodLog.OWNER, ChannelType.TEXT, "a.jpg", false)));
    assertFalse(FoodLog.wants(photo(FoodLog.OWNER, ChannelType.PRIVATE, "a.jpg", true)));
    assertFalse(FoodLog.wants(photo(FoodLog.OWNER, ChannelType.PRIVATE, "a.gif", false)));
    assertFalse(FoodLog.wants(photo(FoodLog.OWNER, ChannelType.PRIVATE, "a.pdf", false)));
  }

  @Test
  void cardsBecomeButtonsAndMenus() {
    var m = FoodLog.render(JsonParser.parseString("{\"ticket\":\"ab\",\"text\":\"x\",\"menu\":[],"
        + "\"buttons\":[[\"add\",\"Add\",\"green\"],[\"half\",\"½\",\"grey\"]]}").getAsJsonObject());
    assertEquals("x", m.getContent());
    assertEquals(1, m.getComponents().size());
    m = FoodLog.render(JsonParser.parseString("{\"ticket\":\"ab\",\"text\":\"x\",\"buttons\":[[\"cancel\",\"No\",\"grey\"]],"
        + "\"menu\":[[\"0\",\"Yogurt\",\"120 kcal\"]]}").getAsJsonObject());
    assertEquals(2, m.getComponents().size());
    m = FoodLog.render(JsonParser.parseString("{\"ticket\":null,\"text\":\"none\",\"buttons\":[],\"menu\":[]}").getAsJsonObject());
    assertTrue(m.getComponents().isEmpty());
  }

  @Test
  void hostProblemsAreReadable() {
    assertNotNull(FoodLog.answer(200, "{\"cards\":[]}").json());
    assertEquals("no photo", FoodLog.answer(400, "{\"detail\":\"no photo\"}").problem());
    assertEquals("The laptop said no (502).", FoodLog.answer(502, "<html>").problem());
  }
}
