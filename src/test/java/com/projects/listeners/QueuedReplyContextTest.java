package com.projects.listeners;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.User;
import org.junit.jupiter.api.Test;

/** A replayed mention keeps its reply target, so "dm him" still knows who him is. */
class QueuedReplyContextTest {

  @Test
  void noReferenceGivesEmpty() {
    assertEquals("", MessageListener.queuedReplyContext(mock(Message.class)));
  }

  @Test
  void referenceBecomesReplyTargetBlock() {
    final Message ref = mock(Message.class);
    final User author = mock(User.class);
    when(author.getName()).thenReturn("Member9");
    when(ref.getAuthor()).thenReturn(author);
    when(ref.getContentRaw()).thenReturn("owner replied to their DM: Hello");
    final Message msg = mock(Message.class);
    when(msg.getReferencedMessage()).thenReturn(ref);
    final String out = MessageListener.queuedReplyContext(msg);
    assertTrue(out.contains("REPLY TARGET"));
    assertTrue(out.contains("Member9 posted"));
    assertTrue(out.contains("owner replied to their DM: Hello"));
  }
}
