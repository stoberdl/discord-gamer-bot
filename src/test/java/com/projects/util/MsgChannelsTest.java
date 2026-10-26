package com.projects.util;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.channel.concrete.NewsChannel;
import net.dv8tion.jda.api.entities.channel.middleman.StandardGuildMessageChannel;
import org.junit.jupiter.api.Test;

class MsgChannelsTest {

  @Test
  void resolvesNewsChannel() {
    final JDA jda = mock(JDA.class);
    final NewsChannel news = mock(NewsChannel.class);
    when(jda.getChannelById(StandardGuildMessageChannel.class, "918290851430400019"))
        .thenReturn(news);
    assertSame(news, MsgChannels.byId(jda, "918290851430400019"));
  }

  @Test
  void nullSafe() {
    assertNull(MsgChannels.byId(null, "1"));
    assertNull(MsgChannels.byId(mock(JDA.class), " "));
    assertNull(MsgChannels.byId(mock(JDA.class), null));
  }
}
