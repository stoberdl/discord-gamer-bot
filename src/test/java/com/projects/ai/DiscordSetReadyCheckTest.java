package com.projects.ai;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.google.gson.JsonObject;
import java.lang.reflect.Method;
import java.util.List;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Role;
import net.dv8tion.jda.api.entities.User;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * Tests for the set_ready_check target-resolution and description helpers.
 *
 * <p>These lock in that the command spawns the *normal* server ready check (same
 * shape as typing 'r'): the initiator and bots are excluded from the target list
 * (the initiator is re-added as ready on creation), and the embed description uses
 * the standard "X started a ready check for N users" wording.
 */
class DiscordSetReadyCheckTest {

  private static final String REQUESTER_ID = "110890686873600046";
  private static final String USER_A = "222143761612800047";
  private static final String USER_B = "333034448486400048";
  private static final String BOT_ID = "444287523225600049";

  private Member mockMember(final String id, final boolean bot, final String name) {
    final User user = mock(User.class);
    when(user.isBot()).thenReturn(bot);
    final Member m = mock(Member.class);
    when(m.getId()).thenReturn(id);
    when(m.getUser()).thenReturn(user);
    if (name != null) {
      when(m.getEffectiveName()).thenReturn(name);
    }
    return m;
  }

  @SuppressWarnings("unchecked")
  private List<Member> callMembersWithRole(final Guild guild, final Role role, final Member requester)
      throws Exception {
    final Method m = DiscordCommandExecutor.class.getDeclaredMethod(
        "membersWithRole", Guild.class, Role.class, Member.class);
    m.setAccessible(true);
    return (List<Member>) m.invoke(null, guild, role, requester);
  }

  @SuppressWarnings("unchecked")
  private List<Member> callMembersFromIds(
      final Guild guild, final List<String> ids, final Member requester) throws Exception {
    final Method m = DiscordCommandExecutor.class.getDeclaredMethod(
        "membersFromIds", Guild.class, List.class, Member.class);
    m.setAccessible(true);
    return (List<Member>) m.invoke(null, guild, ids, requester);
  }

  private String callBuildDescription(
      final Member initiator, final List<Member> targets, final JsonObject cmd) throws Exception {
    final Method m = DiscordCommandExecutor.class.getDeclaredMethod(
        "buildReadyCheckDescription", Member.class, List.class, JsonObject.class);
    m.setAccessible(true);
    return (String) m.invoke(null, initiator, targets, cmd);
  }

  @Nested
  @DisplayName("membersWithRole")
  class MembersWithRole {

    @Test
    @DisplayName("Excludes bots and the requester, keeps everyone else")
    void filtersBotsAndRequester() throws Exception {
      final Member requester = mockMember(REQUESTER_ID, false, "Requester");
      final Member userA = mockMember(USER_A, false, "Alice");
      final Member userB = mockMember(USER_B, false, "Bob");
      final Member bot = mockMember(BOT_ID, true, "Member9");

      final Guild guild = mock(Guild.class);
      final Role role = mock(Role.class);
      when(guild.getMembersWithRoles(role)).thenReturn(List.of(requester, userA, bot, userB));

      final List<Member> result = callMembersWithRole(guild, role, requester);

      assertEquals(2, result.size());
      assertTrue(result.contains(userA));
      assertTrue(result.contains(userB));
      assertFalse(result.contains(requester));
      assertFalse(result.contains(bot));
    }

    @Test
    @DisplayName("Empty when only the requester holds the role")
    void emptyWhenOnlyRequester() throws Exception {
      final Member requester = mockMember(REQUESTER_ID, false, "Requester");
      final Guild guild = mock(Guild.class);
      final Role role = mock(Role.class);
      when(guild.getMembersWithRoles(role)).thenReturn(List.of(requester));

      assertTrue(callMembersWithRole(guild, role, requester).isEmpty());
    }
  }

  @Nested
  @DisplayName("membersFromIds")
  class MembersFromIds {

    @Test
    @DisplayName("Resolves IDs, skipping the requester, bots, and unknown members")
    void resolvesAndFilters() throws Exception {
      final Member requester = mockMember(REQUESTER_ID, false, "Requester");
      final Member userA = mockMember(USER_A, false, "Alice");
      final Member bot = mockMember(BOT_ID, true, "Member9");

      final Guild guild = mock(Guild.class);
      when(guild.getMemberById(REQUESTER_ID)).thenReturn(requester);
      when(guild.getMemberById(USER_A)).thenReturn(userA);
      when(guild.getMemberById(BOT_ID)).thenReturn(bot);
      when(guild.getMemberById(USER_B)).thenReturn(null); // left the server

      final List<Member> result =
          callMembersFromIds(guild, List.of(REQUESTER_ID, USER_A, BOT_ID, USER_B), requester);

      assertEquals(1, result.size());
      assertTrue(result.contains(userA));
    }

    @Test
    @DisplayName("Null id list yields empty list, not a crash")
    void nullListSafe() throws Exception {
      final Member requester = mockMember(REQUESTER_ID, false, "Requester");
      final Guild guild = mock(Guild.class);
      assertTrue(callMembersFromIds(guild, null, requester).isEmpty());
    }
  }

  @Nested
  @DisplayName("buildReadyCheckDescription")
  class BuildDescription {

    @Test
    @DisplayName("Uses standard wording with total = targets + initiator")
    void standardWording() throws Exception {
      final Member requester = mockMember(REQUESTER_ID, false, "Island2");
      final List<Member> targets =
          List.of(mockMember(USER_A, false, "Alice"), mockMember(USER_B, false, "Bob"));

      final String desc = callBuildDescription(requester, targets, new JsonObject());

      assertEquals("**Island2** started a ready check for 3 users", desc);
    }

    @Test
    @DisplayName("Prepends a custom rally message when provided")
    void prependsMessage() throws Exception {
      final Member requester = mockMember(REQUESTER_ID, false, "Island2");
      final List<Member> targets = List.of(mockMember(USER_A, false, "Alice"));
      final JsonObject cmd = new JsonObject();
      cmd.addProperty("message", "apex in 10");

      final String desc = callBuildDescription(requester, targets, cmd);

      assertEquals("apex in 10\n\n**Island2** started a ready check for 2 users", desc);
    }

    @Test
    @DisplayName("Blank custom message falls back to standard wording")
    void blankMessageIgnored() throws Exception {
      final Member requester = mockMember(REQUESTER_ID, false, "Island2");
      final List<Member> targets = List.of(mockMember(USER_A, false, "Alice"));
      final JsonObject cmd = new JsonObject();
      cmd.addProperty("message", "   ");

      final String desc = callBuildDescription(requester, targets, cmd);

      assertEquals("**Island2** started a ready check for 2 users", desc);
    }
  }

  @Nested
  @DisplayName("readyTimerMinutes")
  class ReadyTimerMinutes {
    private final java.time.OffsetDateTime now =
        java.time.OffsetDateTime.parse("2026-10-17T13:21:40-04:00");

    private JsonObject withTime(final String time) {
      final JsonObject cmd = new JsonObject();
      cmd.addProperty("time", time);
      return cmd;
    }

    @Test
    @DisplayName("ISO time in the future becomes a countdown in minutes")
    void futureIso() {
      assertEquals(26L, DiscordCommandExecutor.readyTimerMinutes(
          withTime("2026-10-17T13:47:45-04:00"), REQUESTER_ID, now));
    }

    @Test
    @DisplayName("No time, or a time just now, means no timer")
    void noTimer() {
      assertNull(DiscordCommandExecutor.readyTimerMinutes(new JsonObject(), REQUESTER_ID, now));
      assertNull(DiscordCommandExecutor.readyTimerMinutes(
          withTime("2026-10-17T13:21:00-04:00"), REQUESTER_ID, now));
      // Well past means the model got the date or am/pm wrong: an error, never "ready now".
      org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
          () -> DiscordCommandExecutor.readyTimerMinutes(
              withTime("2026-10-17T13:00:00-04:00"), REQUESTER_ID, now));
    }
  }
}
