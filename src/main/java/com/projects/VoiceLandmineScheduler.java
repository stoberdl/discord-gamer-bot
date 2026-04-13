package com.projects;

import java.util.List;
import java.util.Random;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.channel.concrete.VoiceChannel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class VoiceLandmineScheduler {

  private static final Logger logger = LoggerFactory.getLogger(VoiceLandmineScheduler.class);
  private static final double TRIGGER_CHANCE = 0.0001;  private static final Random random = new Random();
  private static final ScheduledExecutorService scheduler =
      Executors.newSingleThreadScheduledExecutor(r -> {
        final Thread t = new Thread(r, "voice-landmine");
        t.setDaemon(true);
        return t;
      });

  private VoiceLandmineScheduler() {}

  public static void start(final JDA jda) {
    scheduler.scheduleAtFixedRate(() -> {
      try {
        if (random.nextDouble() >= TRIGGER_CHANCE) return;

        final List<Member> voiceMembers = jda.getGuilds().stream()
            .flatMap(guild -> guild.getVoiceChannels().stream())
            .flatMap(vc -> vc.getMembers().stream())
            .filter(m -> !m.getUser().isBot())
            .toList();

        if (voiceMembers.isEmpty()) return;

        final Member victim = voiceMembers.get(random.nextInt(voiceMembers.size()));
        final Guild guild = victim.getGuild();

        logger.info("Voice Landmine triggered! Muting {} for 3 seconds", victim.getEffectiveName());

        guild.mute(victim, true).queue(
            success -> scheduler.schedule(
                () -> guild.mute(victim, false).queue(
                    null,
                    err -> logger.warn("Failed to unmute {}: {}", victim.getEffectiveName(), err.getMessage())
                ),
                3, TimeUnit.SECONDS
            ),
            err -> logger.warn("Failed to mute {}: {}", victim.getEffectiveName(), err.getMessage())
        );

      } catch (final Exception e) {
        logger.error("Voice landmine error", e);
      }
    }, 1, 1, TimeUnit.SECONDS);

    logger.info("Voice Landmine Protocol armed 💣 — 0.01% chance per second");
  }
}
