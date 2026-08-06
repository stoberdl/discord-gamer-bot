package com.projects.ai;

import java.awt.Color;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.stream.Collectors;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Role;
import net.dv8tion.jda.api.entities.channel.concrete.Category;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.entities.channel.concrete.VoiceChannel;

public final class ServerContextBuilder {
  private static final int MAX_MEMBERS = 50;

  private ServerContextBuilder() {}

  public static String build(final Guild guild, final Member requestingUser) {
    if (guild.isDetached()) {
      return buildDetached(guild, requestingUser);
    }

    final StringBuilder sb = new StringBuilder();
    sb.append("## Server Context\n");
    sb.append("Server: ").append(guild.getName()).append(" (id: ").append(guild.getId()).append(")\n\n");

    appendCategories(sb, guild);
    appendTextChannels(sb, guild);
    appendVoiceChannels(sb, guild);
    appendRoles(sb, guild);
    appendMembers(sb, guild);
    appendRequestingUser(sb, requestingUser);

    return sb.toString();
  }

  /**
   * Minimal context for a detached guild (bot isn't a member). Only uses data carried on the
   * interaction itself - the guild id and the requesting member's name/id - never the cache-backed
   * getters that throw DetachedEntityException.
   */
  private static String buildDetached(final Guild guild, final Member requestingUser) {
    final StringBuilder sb = new StringBuilder();
    sb.append("## Server Context\n");
    sb.append("Server: (external server, id: ").append(guild.getId()).append(")\n");
    sb.append("Note: Member9 is not a member of this server, so its channels, roles, and members"
        + " are unavailable. Server-management commands won't work here.\n");
    if (requestingUser != null) {
      sb.append("Requesting User: ").append(requestingUser.getEffectiveName())
          .append(" (id: ").append(requestingUser.getId()).append(")\n");
    }
    return sb.toString();
  }

  private static void appendCategories(final StringBuilder sb, final Guild guild) {
    sb.append("Categories:\n");
    for (final Category cat : guild.getCategories()) {
      sb.append("  ").append(cat.getName()).append(" (id: ").append(cat.getId()).append(")\n");
    }
    sb.append("\n");
  }

  private static void appendTextChannels(final StringBuilder sb, final Guild guild) {
    sb.append("Text Channels:\n");
    for (final TextChannel ch : guild.getTextChannels()) {
      sb.append("  #").append(ch.getName()).append(" (id: ").append(ch.getId()).append(")");
      if (ch.getParentCategory() != null) {
        sb.append(" [").append(ch.getParentCategory().getName()).append("]");
      }
      sb.append("\n");
    }
    sb.append("\n");
  }

  private static void appendVoiceChannels(final StringBuilder sb, final Guild guild) {
    sb.append("Voice Channels:\n");
    for (final VoiceChannel vc : guild.getVoiceChannels()) {
      sb.append("  ").append(vc.getName()).append(" (id: ").append(vc.getId()).append(")");
      if (vc.getParentCategory() != null) {
        sb.append(" [").append(vc.getParentCategory().getName()).append("]");
      }
      final List<Member> connected = vc.getMembers();
      if (!connected.isEmpty()) {
        sb.append(" - connected: ");
        sb.append(connected.stream().map(Member::getEffectiveName).collect(Collectors.joining(", ")));
      }
      sb.append("\n");
    }
    sb.append("\n");
  }

  private static void appendRoles(final StringBuilder sb, final Guild guild) {
    sb.append("Roles (highest to lowest):\n");
    for (final Role role : guild.getRoles()) {
      sb.append("  ").append(role.getName()).append(" (id: ").append(role.getId()).append(")");
      final Color color = role.getColor();
      if (color != null) {
        sb.append(String.format(" #%06X", color.getRGB() & 0xFFFFFF));
      }
      final List<String> keyPerms = getKeyPermissions(role.getPermissions());
      if (!keyPerms.isEmpty()) {
        sb.append(" - ").append(String.join(", ", keyPerms));
      }
      sb.append("\n");
    }
    sb.append("\n");
  }

  private static List<String> getKeyPermissions(final EnumSet<Permission> perms) {
    final List<String> result = new ArrayList<>();
    if (perms.contains(Permission.ADMINISTRATOR)) { result.add("ADMIN"); return result; }
    if (perms.contains(Permission.MANAGE_SERVER)) result.add("MANAGE_SERVER");
    if (perms.contains(Permission.MANAGE_CHANNEL)) result.add("MANAGE_CHANNELS");
    if (perms.contains(Permission.MANAGE_ROLES)) result.add("MANAGE_ROLES");
    if (perms.contains(Permission.KICK_MEMBERS)) result.add("KICK");
    if (perms.contains(Permission.BAN_MEMBERS)) result.add("BAN");
    if (perms.contains(Permission.MODERATE_MEMBERS)) result.add("MODERATE");
    if (perms.contains(Permission.MANAGE_EVENTS)) result.add("MANAGE_EVENTS");
    return result;
  }

  private static void appendMembers(final StringBuilder sb, final Guild guild) {
    sb.append("Members:\n");
    final List<Member> members = guild.getMembers();
    int count = 0;
    for (final Member m : members) {
      if (m.getUser().isBot()) continue;
      if (count >= MAX_MEMBERS) break;
      sb.append("  ").append(m.getEffectiveName());
      if (!m.getEffectiveName().equals(m.getUser().getName())) {
        sb.append(" (username: ").append(m.getUser().getName()).append(")");
      }
      sb.append(" (id: ").append(m.getId()).append(")");
      final List<String> roleNames = m.getRoles().stream()
          .map(Role::getName)
          .collect(Collectors.toList());
      if (!roleNames.isEmpty()) {
        sb.append(" - roles: ").append(String.join(", ", roleNames));
      }
      sb.append("\n");
      count++;
    }
    if (members.size() > MAX_MEMBERS) {
      sb.append("  ... and ").append(members.size() - MAX_MEMBERS).append(" more members\n");
    }
    sb.append("\n");
  }

  private static void appendRequestingUser(final StringBuilder sb, final Member user) {
    if (user == null) return;
    sb.append("Requesting User: ").append(user.getEffectiveName());
    sb.append(" (id: ").append(user.getId()).append(") - ");
    if (user.hasPermission(Permission.ADMINISTRATOR)) {
      sb.append("ADMINISTRATOR");
    } else {
      sb.append(user.getPermissions().stream()
          .map(Permission::getName)
          .collect(Collectors.joining(", ")));
    }
    sb.append("\n");
  }
}
