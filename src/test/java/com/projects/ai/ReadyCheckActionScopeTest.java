package com.projects.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.google.gson.JsonParser;
import java.util.List;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.channel.middleman.GuildChannel;
import org.junit.jupiter.api.Test;

/** R's ready-check actions: exact people via user_ids, and no reaching into other servers. */
class ReadyCheckActionScopeTest {

  @Test
  void userIdsAcceptArrayOrList() {
    assertEquals(List.of("1", "22"), DiscordCommandExecutor.readyCheckUserIds(
        JsonParser.parseString("{\"user_ids\":[\"1\",\"<@22>\",\"1\"]}").getAsJsonObject()));
    assertEquals(List.of("1", "22"), DiscordCommandExecutor.readyCheckUserIds(
        JsonParser.parseString("{\"user_ids\":\"1, <@!22>\"}").getAsJsonObject()));
    assertTrue(DiscordCommandExecutor.readyCheckUserIds(
        JsonParser.parseString("{}").getAsJsonObject()).isEmpty());
  }

  @Test
  void onlyTheOwnerReachesAnotherServer() {
    final Guild mine = guild("1");
    final Guild other = guild("2");
    final Member requester = mock(Member.class);
    when(requester.getGuild()).thenReturn(mine);
    assertNull(DiscordCommandExecutor.readyCheckScopeError(requester, false, channel(mine)));
    assertNotNull(DiscordCommandExecutor.readyCheckScopeError(requester, false, channel(other)));
    assertNull(DiscordCommandExecutor.readyCheckScopeError(requester, true, channel(other)));
    assertNotNull(DiscordCommandExecutor.readyCheckScopeError(null, false, channel(mine)));
  }

  private static Guild guild(final String id) {
    final Guild g = mock(Guild.class);
    when(g.getId()).thenReturn(id);
    return g;
  }

  private static GuildChannel channel(final Guild g) {
    final GuildChannel c = mock(GuildChannel.class);
    when(c.getGuild()).thenReturn(g);
    return c;
  }
}
