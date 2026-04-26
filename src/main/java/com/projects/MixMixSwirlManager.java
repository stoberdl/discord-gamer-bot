package com.projects;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.entities.channel.concrete.VoiceChannel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public class MixMixSwirlManager {

    private static final Logger logger = LoggerFactory.getLogger(MixMixSwirlManager.class);

    
    private static final long SHUFFLE_INTERVAL_SECONDS = 15;

    private static final ScheduledExecutorService scheduler =
        Executors.newScheduledThreadPool(2, r -> {
            Thread t = new Thread(r, "mixmixswirl-scheduler");
            t.setDaemon(true);
            return t;
        });

    
    private static final ConcurrentHashMap<Long, ScheduledFuture<?>> sessions =
        new ConcurrentHashMap<>();

    private MixMixSwirlManager() {}

    
    public static void autoStart(JDA jda) {
        for (Guild guild : jda.getGuilds()) {
            if (!isRunning(guild.getIdLong())) {
                start(guild);
            }
        }
    }

    
    public static boolean toggle(Guild guild) {
        long guildId = guild.getIdLong();
        if (isRunning(guildId)) {
            stop(guildId);
            return false;
        } else {
            start(guild);
            return true;
        }
    }

    public static boolean isRunning(long guildId) {
        ScheduledFuture<?> f = sessions.get(guildId);
        return f != null && !f.isCancelled() && !f.isDone();
    }

    private static void start(Guild guild) {
        long guildId = guild.getIdLong();
        ScheduledFuture<?> future = scheduler.scheduleAtFixedRate(
            () -> shuffleOnce(guild),
            0,
            SHUFFLE_INTERVAL_SECONDS,
            TimeUnit.SECONDS
        );
        sessions.put(guildId, future);
        logger.info("[mixmixswirl] Started for guild {} — shuffling every {}s", guildId, SHUFFLE_INTERVAL_SECONDS);
    }

    private static void stop(long guildId) {
        ScheduledFuture<?> f = sessions.remove(guildId);
        if (f != null) {
            f.cancel(false);
            logger.info("[mixmixswirl] Stopped for guild {}", guildId);
        }
    }

    private static void shuffleOnce(Guild guild) {
        try {
            List<TextChannel> textChs = guild.getTextChannels().stream()
                .filter(c -> c.getParentCategory() == null)
                .collect(Collectors.toCollection(ArrayList::new));

            if (!textChs.isEmpty()) {
                Collections.shuffle(textChs);
                var action = guild.modifyTextChannelPositions();
                for (int i = 0; i < textChs.size(); i++) {
                    action.selectPosition(textChs.get(i)).moveTo(i);
                }
                action.queue(null, err ->
                    logger.debug("[mixmixswirl] Text channel reorder error (likely rate limit, JDA retrying): {}", err.getMessage()));
            }

            List<VoiceChannel> voiceChs = guild.getVoiceChannels().stream()
                .filter(c -> c.getParentCategory() == null)
                .collect(Collectors.toCollection(ArrayList::new));

            if (!voiceChs.isEmpty()) {
                Collections.shuffle(voiceChs);
                var action = guild.modifyVoiceChannelPositions();
                for (int i = 0; i < voiceChs.size(); i++) {
                    action.selectPosition(voiceChs.get(i)).moveTo(i);
                }
                action.queue(null, err ->
                    logger.debug("[mixmixswirl] Voice channel reorder error: {}", err.getMessage()));
            }

        } catch (Exception e) {
            logger.warn("[mixmixswirl] shuffleOnce threw exception for guild {}: {}", guild.getIdLong(), e.getMessage());
        }
    }
}
