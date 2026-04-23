package com.projects.ai;

import java.util.List;
import java.util.Random;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class AdvertisementScheduler {

    private static final Logger logger = LoggerFactory.getLogger(AdvertisementScheduler.class);
    private static final String CHANNEL_ID = "1494487557734400069";

    private static final int MIN_DELAY_MINUTES = 4 * 60;
    private static final int MAX_DELAY_MINUTES = 10 * 60;

    private static final Random RANDOM = new Random();

    private static final ScheduledExecutorService scheduler =
        Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "ad-scheduler");
            t.setDaemon(true);
            return t;
        });

    private static final List<String> ADS = List.of(
        "[text kept private]",
        "[text kept private]",
        "[text kept private]",
        "[text kept private]",
        "[text kept private]",
        "[text kept private]",
        "[text kept private]",
        "[text kept private]",
        "[text kept private]",
        "[text kept private]",
        "[text kept private]",
        "[text kept private]",
        "[text kept private]",
        "[text kept private]",
        "[text kept private]"
    );

    private AdvertisementScheduler() {}

    public static void start(JDA jda) {
        scheduleNext(jda);
        logger.info("AdvertisementScheduler started.");
    }

    private static void scheduleNext(JDA jda) {
        int delayMinutes = MIN_DELAY_MINUTES + RANDOM.nextInt(MAX_DELAY_MINUTES - MIN_DELAY_MINUTES);
        scheduler.schedule(() -> {
            try {
                TextChannel channel = jda.getTextChannelById(CHANNEL_ID);
                if (channel != null) {
                    String ad = ADS.get(RANDOM.nextInt(ADS.size()));
                    channel.sendMessage(ad).queue(
                        success -> logger.info("Ad sent successfully."),
                        err -> logger.warn("Failed to send ad: {}", err.getMessage())
                    );
                }
            } catch (Exception e) {
                logger.error("Error sending advertisement", e);
            } finally {
                scheduleNext(jda);            }
        }, delayMinutes, TimeUnit.MINUTES);

        logger.info("Next advertisement scheduled in {} minutes.", delayMinutes);
    }
}
