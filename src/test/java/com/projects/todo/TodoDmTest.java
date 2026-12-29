package com.projects.todo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;

import com.google.gson.JsonParser;
import com.projects.food.FoodLog;
import java.util.List;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.MessageReference;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.entities.channel.ChannelType;
import org.junit.jupiter.api.Test;

class TodoDmTest {
  private static boolean wants(final String author, final ChannelType type, final String text, final boolean reply) {
    return TodoDm.wants(message(author, type, text, reply), true, false);
  }

  private static Message message(final String author, final ChannelType type, final String text, final boolean reply) {
    final Message m = mock(Message.class);
    final User u = mock(User.class);
    lenient().when(u.getId()).thenReturn(author);
    lenient().when(m.getAuthor()).thenReturn(u);
    lenient().when(m.getChannelType()).thenReturn(type);
    lenient().when(m.getContentRaw()).thenReturn(text);
    lenient().when(m.getAttachments()).thenReturn(List.of());
    lenient().when(m.getMessageReference()).thenReturn(reply ? mock(MessageReference.class) : null);
    return m;
  }

  @Test
  void onlyTheOwnerInDms() {
    assertTrue(wants(FoodLog.OWNER, ChannelType.PRIVATE, "todos", false));
    assertFalse(wants("100000000000000023", ChannelType.PRIVATE, "todos", false));
    assertFalse(wants(FoodLog.OWNER, ChannelType.TEXT, "todos", false));
    assertFalse(wants(FoodLog.OWNER, ChannelType.GROUP, "todos", false));
    assertFalse(wants(FoodLog.OWNER, ChannelType.PRIVATE, "todos", true));
  }

  @Test
  void onlyMessagesThatNameTheList() {
    for (final String s : List.of("Todo milk", "add milk to my to-do list", "what's on my list", "To do list", "add gloves to todos")) {
      assertTrue(wants(FoodLog.OWNER, ChannelType.PRIVATE, s, false), s);
    }
    for (final String s : List.of("what to do about this", "add more detail", "done", "lol", "tier list")) {
      assertFalse(wants(FoodLog.OWNER, ChannelType.PRIVATE, s, false), s);
    }
  }

  @Test
  void plainTalkIsTheListUnlessAnotherChatIsOpen() {
    final Message m = message(FoodLog.OWNER, ChannelType.PRIVATE, "got the gloves", false);
    assertTrue(TodoDm.wants(m, false, false));
    assertFalse(TodoDm.wants(m, true, false));
    assertTrue(TodoDm.wants(m, true, true));
    assertFalse(TodoDm.wants(message("100000000000000023", ChannelType.PRIVATE, "got the gloves", false), false, true));
    assertFalse(TodoDm.wants(message(FoodLog.OWNER, ChannelType.TEXT, "got the gloves", false), false, true));
  }

  @Test
  void aReplyToAListCardIsTheList() {
    final Message m = message(FoodLog.OWNER, ChannelType.PRIVATE, "remove that", true);
    final Message card = mock(Message.class);
    final User bot = mock(User.class);
    lenient().when(bot.isBot()).thenReturn(true);
    lenient().when(card.getAuthor()).thenReturn(bot);
    lenient().when(card.getComponents()).thenReturn(TodoDm.render(JsonParser.parseString(
        "{\"ticket\":\"ab\",\"text\":\"x\",\"menu\":[],\"buttons\":[[\"show\",\"Show list\",\"grey\"]]}")
        .getAsJsonObject()).getComponents().stream().map(c -> (net.dv8tion.jda.api.interactions.components.LayoutComponent) c).toList());
    lenient().when(m.getReferencedMessage()).thenReturn(card);
    assertTrue(TodoDm.wants(m, true, false));
    lenient().when(card.getComponents()).thenReturn(List.of());
    assertFalse(TodoDm.wants(m, false, true));
  }

  @Test
  void cardsUseTheirOwnButtons() {
    final var m = TodoDm.render(JsonParser.parseString("{\"ticket\":\"ab\",\"text\":\"1. Milk\","
        + "\"buttons\":[[\"undo\",\"Undo\",\"grey\"]],\"menu\":[[\"l1\",\"Milk\",\"check off\"]]}").getAsJsonObject());
    assertEquals("1. Milk", m.getContent());
    assertEquals(2, m.getComponents().size());
    assertEquals("todo:undo:ab", m.getComponents().get(1).getButtons().get(0).getId());
  }
}
