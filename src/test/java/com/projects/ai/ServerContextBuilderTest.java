package com.projects.ai;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.List;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.exceptions.DetachedEntityException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * Tests for {@link ServerContextBuilder}, focused on the detached-guild path.
 *
 */
class ServerContextBuilderTest {

  private static final String GUILD_ID = "999828121190400054";
  private static final String USER_ID = "110890686873600046";

  /** A detached guild whose enumeration getters all throw, mirroring real JDA behaviour. */
  private Guild detachedGuild() {
    final Guild guild = mock(Guild.class);
    when(guild.isDetached()).thenReturn(true);
    when(guild.getId()).thenReturn(GUILD_ID);
    final DetachedEntityException boom =
        new DetachedEntityException("Unsupported operation on detached entities");
    when(guild.getName()).thenThrow(boom);
    when(guild.getCategories()).thenThrow(boom);
    when(guild.getTextChannels()).thenThrow(boom);
    when(guild.getVoiceChannels()).thenThrow(boom);
    when(guild.getRoles()).thenThrow(boom);
    when(guild.getMembers()).thenThrow(boom);
    return guild;
  }

  private Member detachedMember(final String name) {
    final Member m = mock(Member.class);
    when(m.getId()).thenReturn(USER_ID);
    when(m.getEffectiveName()).thenReturn(name);
    // Detached members throw on these - the builder must not touch them.
    final DetachedEntityException boom =
        new DetachedEntityException("Unsupported operation on detached entities");
    when(m.getRoles()).thenThrow(boom);
    when(m.getPermissions()).thenThrow(boom);
    return m;
  }

  @Nested
  @DisplayName("External guild (detached)")
  class ExternalGuild {

    @Test
    @DisplayName("Does not crash and never calls the cache-backed getters")
    void detachedDoesNotCrash() {
      final Guild guild = detachedGuild();
      final Member member = detachedMember("Island1");

      final String ctx = assertDoesNotThrow(() -> ServerContextBuilder.build(guild, member));

      assertNotNull(ctx);
      verify(guild, never()).getRoles();
      verify(guild, never()).getMembers();
      verify(guild, never()).getTextChannels();
      verify(guild, never()).getName();
      verify(member, never()).getRoles();
      verify(member, never()).getPermissions();
    }

    @Test
    @DisplayName("Includes guild id, the not-a-member note, and the requesting user")
    void detachedContent() {
      final String ctx = ServerContextBuilder.build(detachedGuild(), detachedMember("Island1"));

      assertTrue(ctx.contains(GUILD_ID), "should include the guild id");
      assertTrue(ctx.toLowerCase().contains("not a member"), "should flag bot isn't in the server");
      assertTrue(ctx.contains("Island1"), "should name the requesting user");
      assertTrue(ctx.contains(USER_ID), "should include the requesting user id");
    }

    @Test
    @DisplayName("Null requesting user is tolerated")
    void detachedNullUser() {
      final String ctx = assertDoesNotThrow(() -> ServerContextBuilder.build(detachedGuild(), null));

      assertTrue(ctx.contains(GUILD_ID));
      assertFalse(ctx.contains("Requesting User"));
    }
  }

  @Nested
  @DisplayName("Owned server (attached)")
  class OwnedServer {

    @Test
    @DisplayName("Builds the full context with the server name")
    void attachedFullContext() {
      final Guild guild = mock(Guild.class);
      when(guild.isDetached()).thenReturn(false);
      when(guild.getId()).thenReturn(GUILD_ID);
      when(guild.getName()).thenReturn("Island");
      when(guild.getCategories()).thenReturn(List.of());
      when(guild.getTextChannels()).thenReturn(List.of());
      when(guild.getVoiceChannels()).thenReturn(List.of());
      when(guild.getRoles()).thenReturn(List.of());
      when(guild.getMembers()).thenReturn(List.of());

      final User user = mock(User.class);
      when(user.getName()).thenReturn("island2");
      final Member member = mock(Member.class);
      when(member.getId()).thenReturn(USER_ID);
      when(member.getEffectiveName()).thenReturn("Island2");
      when(member.getUser()).thenReturn(user);
      when(member.hasPermission(any(net.dv8tion.jda.api.Permission.class))).thenReturn(true);

      final String ctx = ServerContextBuilder.build(guild, member);

      assertTrue(ctx.contains("Island"), "should include the real server name");
      assertTrue(ctx.contains(GUILD_ID));
      assertTrue(ctx.contains("Island2"));
    }
  }
}
