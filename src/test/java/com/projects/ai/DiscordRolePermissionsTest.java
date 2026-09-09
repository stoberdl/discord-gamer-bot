package com.projects.ai;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.EnumSet;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.Member;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * Tests for the role permission/position support on create_role and edit_role.
 *
 */
class DiscordRolePermissionsTest {

  @SuppressWarnings("unchecked")
  private EnumSet<Permission> parse(final JsonElement el, final Member self) throws Exception {
    final Method m = DiscordCommandExecutor.class.getDeclaredMethod(
        "parseRolePermissions", JsonElement.class, Member.class);
    m.setAccessible(true);
    return (EnumSet<Permission>) m.invoke(null, el, self);
  }

  private EnumSet<Permission> parse(final String json, final Member self) throws Exception {
    return parse(JsonParser.parseString(json), self);
  }

  private int clamp(final int desired, final int botTopPosition) throws Exception {
    final Method m = DiscordCommandExecutor.class.getDeclaredMethod(
        "clampRolePosition", int.class, int.class);
    m.setAccessible(true);
    return (int) m.invoke(null, desired, botTopPosition);
  }

  private Member mockSelf(final Permission... perms) {
    final Member self = mock(Member.class);
    final EnumSet<Permission> held = EnumSet.noneOf(Permission.class);
    for (final Permission p : perms) held.add(p);
    when(self.getPermissions()).thenReturn(held);
    return self;
  }

  @Nested
  @DisplayName("permission name parsing")
  class NameParsing {

    @Test
    @DisplayName("a list of permission names resolves to those permissions")
    void listOfNames() throws Exception {
      final EnumSet<Permission> perms =
          parse("[\"ADMINISTRATOR\", \"MANAGE_ROLES\", \"KICK_MEMBERS\"]", null);
      assertEquals(
          EnumSet.of(Permission.ADMINISTRATOR, Permission.MANAGE_ROLES, Permission.KICK_MEMBERS),
          perms);
    }

    @Test
    @DisplayName("friendly aliases map to their JDA permissions")
    void friendlyAliases() throws Exception {
      final EnumSet<Permission> perms =
          parse("[\"SEND_MESSAGES\", \"MANAGE_MESSAGES\", \"CONNECT\", \"SPEAK\"]", null);
      assertEquals(
          EnumSet.of(Permission.MESSAGE_SEND, Permission.MESSAGE_MANAGE,
              Permission.VOICE_CONNECT, Permission.VOICE_SPEAK),
          perms);
    }

    @Test
    @DisplayName("names are case- and space-insensitive")
    void looseNames() throws Exception {
      assertEquals(EnumSet.of(Permission.MANAGE_ROLES), parse("[\"manage roles\"]", null));
    }

    @Test
    @DisplayName("a missing permissions field yields null (leave permissions untouched)")
    void absentField() throws Exception {
      assertNull(parse((JsonElement) null, null));
      assertNull(parse("null", null));
    }

    @Test
    @DisplayName("an empty list yields no permissions rather than null")
    void emptyList() throws Exception {
      final EnumSet<Permission> perms = parse("[]", null);
      assertNotNull(perms);
      assertTrue(perms.isEmpty());
    }
  }

  @Nested
  @DisplayName("\"all\"/\"full\" shorthand")
  class AllShorthand {

    @Test
    @DisplayName("\"all\" resolves to every permission the bot itself holds")
    void allUsesBotPermissions() throws Exception {
      final Member self = mockSelf(Permission.ADMINISTRATOR, Permission.MANAGE_ROLES);
      assertEquals(
          EnumSet.of(Permission.ADMINISTRATOR, Permission.MANAGE_ROLES), parse("\"all\"", self));
    }

    @Test
    @DisplayName("\"full\" and odd casing/whitespace work the same way")
    void fullIsAnAlias() throws Exception {
      final Member self = mockSelf(Permission.BAN_MEMBERS);
      assertEquals(EnumSet.of(Permission.BAN_MEMBERS), parse("\"full\"", self));
      assertEquals(EnumSet.of(Permission.BAN_MEMBERS), parse("\" FULL \"", self));
      assertEquals(EnumSet.of(Permission.BAN_MEMBERS), parse("\"All\"", self));
    }

    @Test
    @DisplayName("the shorthand copies, so the bot's own permission set is not mutated")
    void copiesBotPermissions() throws Exception {
      final Member self = mockSelf(Permission.MANAGE_ROLES);
      final EnumSet<Permission> perms = parse("\"all\"", self);
      perms.add(Permission.ADMINISTRATOR);
      assertEquals(EnumSet.of(Permission.MANAGE_ROLES), self.getPermissions());
    }

    @Test
    @DisplayName("a bot with no permissions yields an empty set, not a crash")
    void noPermissions() throws Exception {
      assertTrue(parse("\"all\"", mockSelf()).isEmpty());
    }
  }

  @Nested
  @DisplayName("invalid permission names")
  class InvalidNames {

    private Throwable causeOf(final Executable body) {
      final InvocationTargetException wrapped = assertThrows(InvocationTargetException.class,
          () -> body.run());
      return wrapped.getCause();
    }

    private interface Executable {
      void run() throws Exception;
    }

    @Test
    @DisplayName("an unknown name is rejected with a message naming it")
    void unknownName() {
      final Throwable cause = causeOf(() -> parse("[\"MANAGE_ROLES\", \"BECOME_GOD\"]", null));
      assertInstanceOf(IllegalArgumentException.class, cause);
      assertTrue(cause.getMessage().contains("BECOME_GOD"),
          "error should name the bad permission, was: " + cause.getMessage());
    }

    @Test
    @DisplayName("a bad name fails the whole call instead of being silently dropped")
    void notSilentlyDropped() {
      assertInstanceOf(IllegalArgumentException.class,
          causeOf(() -> parse("[\"NOT_A_PERMISSION\"]", null)));
    }

    @Test
    @DisplayName("\"all\" without a resolvable bot member is an error, not empty permissions")
    void allWithoutSelfMember() {
      final Throwable cause = causeOf(() -> parse("\"all\"", null));
      assertInstanceOf(IllegalArgumentException.class, cause);
    }
  }

  @Nested
  @DisplayName("position clamping")
  class PositionClamping {

    @Test
    @DisplayName("a position at or above the bot's top role is pulled below it")
    void clampsToBelowBotTopRole() throws Exception {
      assertEquals(9, clamp(10, 10), "same position as the bot's top role");
      assertEquals(9, clamp(50, 10), "far above the bot's top role");
    }

    @Test
    @DisplayName("directly under the bot's top role is the highest allowed slot")
    void directlyUnderIsAllowed() throws Exception {
      assertEquals(9, clamp(9, 10));
    }

    @Test
    @DisplayName("a position already below the bot's top role is left alone")
    void leavesLowerPositionsAlone() throws Exception {
      assertEquals(3, clamp(3, 10));
      assertEquals(1, clamp(1, 10));
    }

    @Test
    @DisplayName("positions never drop to @everyone's slot or below")
    void neverBelowOne() throws Exception {
      assertEquals(1, clamp(0, 10));
      assertEquals(1, clamp(-5, 10));
    }

    @Test
    @DisplayName("a bot with no room above position 1 still yields a legal position")
    void botAtBottom() throws Exception {
      assertEquals(1, clamp(5, 1));
      assertEquals(1, clamp(5, 0));
    }
  }
}
