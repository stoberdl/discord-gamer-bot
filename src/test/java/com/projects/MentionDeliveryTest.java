package com.projects;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.projects.ReadyCheckManager.ReadyCheck;
import com.projects.ReadyCheckManager.ReadyCheckStyle;
import java.awt.Color;
import java.util.List;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.requests.restaction.MessageCreateAction;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

/**
 * Verifies that Discord user mentions are placed in MESSAGE CONTENT — not only in the embed
 * description. Mentions inside embeds are rendered visually but do NOT trigger ping notifications.
 * Message content mentions are the only way to actually ping a user.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class MentionDeliveryTest {

    private static final String GUILD_ID = "guild1";
    private static final String CHANNEL_ID = "chan1";
    private static final ReadyCheckStyle STYLE =
            new ReadyCheckStyle("Test", "✅", "⬜", "🕒", "⏭️", Color.GREEN);

    @Mock private JDA mockJda;
    @Mock private Guild mockGuild;

    @BeforeEach
    void setUp() {
        when(mockJda.getGuildById(GUILD_ID)).thenReturn(mockGuild);
        ReadyCheckManager.setJDA(mockJda);
    }

    @AfterEach
    void tearDown() {
        ReadyCheckManager.setJDA(null);
    }

    /** Creates a mock Member with getId, getEffectiveName, getAsMention, and guild lookup. */
    private Member mockMember(String userId) {
        Member m = mock(Member.class);
        when(m.getId()).thenReturn(userId);
        when(m.getEffectiveName()).thenReturn("User-" + userId);
        when(m.getAsMention()).thenReturn("<@" + userId + ">");
        when(mockGuild.getMemberById(userId)).thenReturn(m);
        return m;
    }

    private ReadyCheck makeReadyCheck(List<String> userIds) {
        return new ReadyCheck("rc-test", GUILD_ID, CHANNEL_ID, userIds.get(0), null, userIds, STYLE);
    }

    // ---- createMentions unit tests ----

    @Test
    @DisplayName("createMentions includes unready users")
    void createMentions_includesUnreadyUsers() {
        mockMember("user1");
        mockMember("user2");

        ReadyCheck rc = makeReadyCheck(List.of("user1", "user2"));
        rc.getReadyUsers().add("user1");
        // user2 is not ready — should appear in mentions

        String mentions = ReadyCheckEmbedBuilder.createMentions(rc, mockJda, "rc-test");
        assertTrue(mentions.contains("<@user2>"), "unready user must be in mention string");
    }

    @Test
    @DisplayName("createMentions excludes ready users")
    void createMentions_excludesReadyUsers() {
        mockMember("user1");
        mockMember("user2");

        ReadyCheck rc = makeReadyCheck(List.of("user1", "user2"));
        rc.getReadyUsers().add("user1");
        rc.getReadyUsers().add("user2");

        String mentions = ReadyCheckEmbedBuilder.createMentions(rc, mockJda, "rc-test");
        assertFalse(mentions.contains("<@user1>"), "ready user must NOT be mentioned");
        assertFalse(mentions.contains("<@user2>"), "ready user must NOT be mentioned");
    }

    @Test
    @DisplayName("createMentions excludes maybe users")
    void createMentions_excludesMaybeUsers() {
        mockMember("user1");
        mockMember("user2");

        ReadyCheck rc = makeReadyCheck(List.of("user1", "user2"));
        rc.getReadyUsers().add("user1");
        rc.getMaybeUsers().add("user2");

        String mentions = ReadyCheckEmbedBuilder.createMentions(rc, mockJda, "rc-test");
        assertFalse(mentions.contains("<@user2>"), "maybe user must NOT be mentioned");
    }

    @Test
    @DisplayName("createMentions excludes passed users")
    void createMentions_excludesPassedUsers() {
        mockMember("user1");
        mockMember("user2");

        ReadyCheck rc = makeReadyCheck(List.of("user1", "user2"));
        rc.getReadyUsers().add("user1");
        rc.getPassedUsers().add("user2");

        String mentions = ReadyCheckEmbedBuilder.createMentions(rc, mockJda, "rc-test");
        assertFalse(mentions.contains("<@user2>"), "passed user must NOT be mentioned");
    }

    @Test
    @DisplayName("createMentions excludes scheduled users")
    void createMentions_excludesScheduledUsers() {
        mockMember("user1");
        mockMember("user2");

        ReadyCheck rc = makeReadyCheck(List.of("user1", "user2"));
        rc.getReadyUsers().add("user1");
        rc.getScheduledUsers().put("user2", new ReadyCheckManager.ScheduledUser(0L, null));

        String mentions = ReadyCheckEmbedBuilder.createMentions(rc, mockJda, "rc-test");
        assertFalse(mentions.contains("<@user2>"), "scheduled user must NOT be mentioned");
    }

    @Test
    @DisplayName("createMentions returns empty string when all users are ready")
    void createMentions_emptyWhenAllReady() {
        ReadyCheck rc = makeReadyCheck(List.of("user1", "user2"));
        rc.getReadyUsers().add("user1");
        rc.getReadyUsers().add("user2");

        String mentions = ReadyCheckEmbedBuilder.createMentions(rc, mockJda, "rc-test");
        assertTrue(mentions.isEmpty(), "no pending users → mention string must be empty");
    }

    // ---- sendReadyCheck message content tests ----

    @Test
    @DisplayName("sendReadyCheck puts unready-user mentions in message content (not only in embed)")
    void sendReadyCheck_mentionsAreInMessageContent() {
        Member initiator = mockMember("user1"); // auto-marked ready by createUserReadyCheck
        Member target = mockMember("user2");    // not ready → must be pinged

        String rcId = ReadyCheckManager.createUserReadyCheck(GUILD_ID, CHANNEL_ID, "user1", List.of(target));

        TextChannel mockChannel = mock(TextChannel.class);
        MessageCreateAction mockAction = mock(MessageCreateAction.class, RETURNS_SELF);
        doReturn(mockAction).when(mockChannel).sendMessageEmbeds(
                any(net.dv8tion.jda.api.entities.MessageEmbed.class),
                any(net.dv8tion.jda.api.entities.MessageEmbed[].class));

        ReadyCheckManager.sendReadyCheck(rcId, mockChannel, List.of(target), initiator, "Ready Check");

        ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
        verify(mockAction).setContent(captor.capture());

        String content = captor.getValue();
        assertNotNull(content, "setContent must be called when there are unready users");
        assertFalse(content.isBlank(), "content must not be blank when there are unready users");
        assertTrue(content.contains("<@user2>"), "unready user must be pinged in message content");
        assertFalse(content.contains("<@user1>"), "already-ready initiator must NOT be in content");
    }

    @Test
    @DisplayName("sendReadyCheck does not send non-empty content when no one needs pinging")
    void sendReadyCheck_noMentionContentWhenAllReady() {
        Member initiator = mockMember("user1");

        // Only the initiator — auto-marked ready, so no unready users
        String rcId = ReadyCheckManager.createUserReadyCheck(GUILD_ID, CHANNEL_ID, "user1", List.of(initiator));

        TextChannel mockChannel = mock(TextChannel.class);
        MessageCreateAction mockAction = mock(MessageCreateAction.class, RETURNS_SELF);
        doReturn(mockAction).when(mockChannel).sendMessageEmbeds(
                any(net.dv8tion.jda.api.entities.MessageEmbed.class),
                any(net.dv8tion.jda.api.entities.MessageEmbed[].class));

        ReadyCheckManager.sendReadyCheck(rcId, mockChannel, List.of(initiator), initiator, "Ready Check");

        // setContent should not be called with a non-blank string — no one to ping
        verify(mockAction, never()).setContent(argThat(s -> s != null && !s.isBlank()));
    }
}
