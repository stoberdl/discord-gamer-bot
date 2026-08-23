package com.projects.ai;

import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class PersonaEulogy {
  private static final Logger logger = LoggerFactory.getLogger(PersonaEulogy.class);

  /** High effort: this is the one message per character nobody gets to re-roll. */
  private static final String MODEL = "opus-high";

  private static final int MAX_DISCORD_LENGTH = 2000;

  private PersonaEulogy() {}

  
  public static void announce(final String personaName, final MessageChannel channel) {
    if (personaName == null || channel == null) {
      return;
    }
    Thread.startVirtualThread(() -> {
      final String display = PersonaStore.displayName(personaName);
      logger.info("[PERSONA] writing death message for {}", personaName);
      try {
        channel.sendTyping().queue();
        // Attribute the call in the audit log; without this it shows up as "unattributed".
        ClaudeCallLog.markProgrammatic("persona-death");
        final String text = ClaudeCliRunner.runAsPersona(personaName, prompt(), MODEL);
        if (text == null || text.isBlank()) {
          // Never leave the kill unmarked, even when the CLI is down.
          channel.sendMessage("-# " + display + " has been voted out of the rotation.").queue();
          return;
        }
        final String body = text.length() > MAX_DISCORD_LENGTH - 80
            ? text.substring(0, MAX_DISCORD_LENGTH - 80)
            : text;
        ConversationLogger.logResponse("[persona death: " + personaName + "] " + body, MODEL);
        channel.sendMessage(body + "\n-# " + display + " has been killed by the server. "
                + PersonaStore.KILL_EMOJI)
            .setSuppressEmbeds(true)
            .queue(sent -> logger.info("[PERSONA] {} died in #{} ({} chars)",
                personaName, channel.getName(), body.length()));
      } catch (final Exception e) {
        logger.error("[PERSONA] death message for {} failed", personaName, e);
      }
    });
  }

  
  private static String prompt() {
    return "[text kept private]"
        + "[text kept private]"
        + "[text kept private]"
        + "[text kept private]"
        + "[text kept private]"
        + "[text kept private]"
        + "[text kept private]"
        + "[text kept private]"
        + "[text kept private]"
        + "[text kept private]"
        + "[text kept private]"
        + "[text kept private]"
        + "[text kept private]";
  }
}
