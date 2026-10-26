package com.projects.listeners;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.emoji.Emoji;
import net.dv8tion.jda.api.requests.RestAction;
import org.junit.jupiter.api.Test;


class SeedReactionsTest {

  @Test
  @SuppressWarnings("unchecked")
  void doesNotSeedRerollOrDelete() {
    final Message msg = mock(Message.class);
    when(msg.getContentRaw()).thenReturn("plain reply");
    when(msg.addReaction(any())).thenReturn(mock(RestAction.class));
    MessageListener.seedReactions(msg);
    verify(msg, never()).addReaction(Emoji.fromUnicode("🔄"));
    verify(msg, never()).addReaction(Emoji.fromUnicode("❌"));
  }
}
