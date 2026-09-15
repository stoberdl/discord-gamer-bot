package com.projects.listeners;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.function.Consumer;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.SelfUser;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.entities.channel.middleman.GuildChannel;
import net.dv8tion.jda.api.entities.channel.unions.GuildMessageChannelUnion;
import net.dv8tion.jda.api.entities.channel.unions.MessageChannelUnion;
import net.dv8tion.jda.api.entities.emoji.EmojiUnion;
import net.dv8tion.jda.api.events.message.react.MessageReactionAddEvent;
import net.dv8tion.jda.api.requests.RestAction;
import net.dv8tion.jda.api.requests.restaction.AuditableRestAction;
import org.junit.jupiter.api.Test;

/**
 * ❌ reaction-delete. R's own messages stay deletable by anyone; anyone else's message may only be
 * deleted by a reactor holding Manage Messages in that channel.
 *
 */
class ReactionDeleteTest {

  private static final long SELF_ID = 111L;
  private static final long HUMAN_ID = 222L;

  /** Wiring for one reaction event; {@link #fire} runs the listener against it. */
  private static final class Scenario {
    private final MessageReactionAddEvent event = mock(MessageReactionAddEvent.class);
    private final Message message = mock(Message.class);
    private final Member reactor = mock(Member.class);
    private final Member selfMember = mock(Member.class);
    private final MessageChannelUnion channel = mock(MessageChannelUnion.class);
    private final GuildMessageChannelUnion guildChannel = mock(GuildMessageChannelUnion.class);
    @SuppressWarnings("unchecked")
    private final AuditableRestAction<Void> deleteAction = mock(AuditableRestAction.class);

    Scenario(final String emoji, final boolean authorIsBot,
        final boolean reactorCanManage, final boolean botCanManage) {
      final JDA jda = mock(JDA.class);
      final SelfUser selfUser = mock(SelfUser.class);
      final Guild guild = mock(Guild.class);
      final User reactingUser = mock(User.class);
      final User author = mock(User.class);
      final EmojiUnion emojiUnion = mock(EmojiUnion.class);

      lenient().when(selfUser.getIdLong()).thenReturn(SELF_ID);
      lenient().when(jda.getSelfUser()).thenReturn(selfUser);
      lenient().when(reactingUser.isBot()).thenReturn(false);
      lenient().when(reactingUser.getName()).thenReturn("owner");
      lenient().when(author.getIdLong()).thenReturn(authorIsBot ? SELF_ID : HUMAN_ID);
      lenient().when(author.getName()).thenReturn(authorIsBot ? "R" : "someone");
      lenient().when(emojiUnion.getName()).thenReturn(emoji);
      lenient().when(channel.getName()).thenReturn("general");
      lenient().when(guild.getSelfMember()).thenReturn(selfMember);
      lenient().when(reactor.hasPermission(any(GuildChannel.class), eq(Permission.MESSAGE_MANAGE)))
          .thenReturn(reactorCanManage);
      lenient().when(selfMember.hasPermission(any(GuildChannel.class),
          eq(Permission.MESSAGE_MANAGE))).thenReturn(botCanManage);

      lenient().when(message.getAuthor()).thenReturn(author);
      lenient().when(message.getId()).thenReturn("999");
      lenient().when(message.delete()).thenReturn(deleteAction);

      lenient().when(event.isFromGuild()).thenReturn(true);
      lenient().when(event.getJDA()).thenReturn(jda);
      lenient().when(event.getGuild()).thenReturn(guild);
      lenient().when(event.getUser()).thenReturn(reactingUser);
      lenient().when(event.getUserId()).thenReturn("100000000000000001");
      lenient().when(event.getMember()).thenReturn(reactor);
      lenient().when(event.getEmoji()).thenReturn(emojiUnion);
      lenient().when(event.getChannel()).thenReturn(channel);
      lenient().when(event.getGuildChannel()).thenReturn(guildChannel);

      // retrieveMessage().queue(success, failure) - run the success callback inline.
      @SuppressWarnings("unchecked")
      final RestAction<Message> retrieve = mock(RestAction.class);
      lenient().when(event.retrieveMessage()).thenReturn(retrieve);
      doAnswer(invocation -> {
        invocation.<Consumer<Message>>getArgument(0).accept(message);
        return null;
      }).when(retrieve).queue(any(), any());
    }

    void fire() {
      new ReactionListener().onMessageReactionAdd(event);
    }
  }

  @Test
  void xOnBotMessageDeletesForAnyone() {
    final Scenario s = new Scenario("❌", true, false, false);
    s.fire();
    verify(s.message, times(1)).delete();
  }

  @Test
  void xOnOtherMessageDeletesForModerator() {
    final Scenario s = new Scenario("❌", false, true, true);
    s.fire();
    verify(s.message, times(1)).delete();
  }

  @Test
  void xOnOtherMessageIgnoredForPlainMember() {
    final Scenario s = new Scenario("❌", false, false, true);
    s.fire();
    verify(s.message, never()).delete();
  }

  @Test
  void xOnOtherMessageIgnoredWhenBotLacksManageMessages() {
    final Scenario s = new Scenario("❌", false, true, false);
    s.fire(); // must not throw - the missing permission is logged, not raised
    verify(s.message, never()).delete();
  }

  @Test
  void deleteFailureIsHandledByErrorCallback() {
    final Scenario s = new Scenario("❌", true, false, false);
    s.fire();
    // delete() is queued with a failure consumer, so a rejected delete logs instead of throwing.
    verify(s.deleteAction, times(1)).queue(eq(null), any());
  }

  @Test
  void rerollOnOtherMessageStillIgnored() {
    final Scenario s = new Scenario("🔄", false, true, true);
    s.fire();
    // The re-roll path would look the message up by id; bailing early never touches it.
    verify(s.message, never()).getId();
    verify(s.message, never()).delete();
  }

  @Test
  void permissionHelperRequiresMemberChannelAndPermission() {
    final Member member = mock(Member.class);
    final GuildChannel channel = mock(GuildChannel.class);
    when(member.hasPermission(channel, Permission.MESSAGE_MANAGE)).thenReturn(true);

    assertTrue(ReactionListener.canManageMessages(member, channel));
    assertFalse(ReactionListener.canManageMessages(null, channel));
    assertFalse(ReactionListener.canManageMessages(member, null));

    final Member plain = mock(Member.class);
    when(plain.hasPermission(channel, Permission.MESSAGE_MANAGE)).thenReturn(false);
    assertFalse(ReactionListener.canManageMessages(plain, channel));
  }
}
