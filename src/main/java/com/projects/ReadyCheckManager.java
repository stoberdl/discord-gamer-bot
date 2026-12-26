package com.projects;


import com.projects.readycheck.SupabasePersistence;
import com.projects.readycheck.utils.ReadyCheckTimeParser;
import com.projects.readycheck.utils.VoiceChannelMentionFilter;
import java.awt.Color;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Icon;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.StringSelectInteractionEvent;
import net.dv8tion.jda.api.interactions.components.ActionRow;
import net.dv8tion.jda.api.interactions.components.buttons.Button;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ReadyCheckManager {
    private static final Logger logger = LoggerFactory.getLogger(ReadyCheckManager.class);
    private static final Map<String, ReadyCheck> activeReadyChecks = new ConcurrentHashMap<>();
    private static final long EIGHT_HOURS_MS = TimeUnit.HOURS.toMillis(8);

    /**
     * A ready check lives this long from when it was SENT; restarts never shorten it (recovery
     * used to load only checks under 2 h old, so a rebuild detached anything older), and past it
     * the check is expired and its message deleted so nobody clicks a dead button.
     */
    public static final long LIFETIME_MS = EIGHT_HOURS_MS;
    private static JDA globalJDA;
    private static final Random random = new Random();

    private static final List<ReadyCheckStyle> NORMAL_STYLES = List.of(
            new ReadyCheckStyle("Ready Check", "✅", "❌", "⏰", "🚫", Color.ORANGE),
            new ReadyCheckStyle("Squad Assembly", "🔥", "💤", "⏳", "🚫", Color.GREEN),
            new ReadyCheckStyle("Team Status", "👍", "👎", "🕐", "✋", Color.BLUE)
    );

    private ReadyCheckManager() {}

    public enum ReadyCheckStatus {
        ACTIVE,
        COMPLETED
    }

    public static void setJDA(final JDA jda) {
        globalJDA = jda;
    }

    public static JDA getJDA() {
        return globalJDA;
    }

    public static void setManualAvatar(final java.io.File rawImage) throws Exception {
        if (globalJDA == null) throw new IllegalStateException("JDA not ready");
        final java.io.File resized = com.projects.util.AvatarUtil.prepareForAvatar(rawImage);
        try {
            globalJDA.getSelfUser().getManager()
                    .setAvatar(Icon.from(resized))
                    .complete();
            logger.info("Bot avatar set from file");
        } finally {
            resized.delete();
        }
    }

    public static Map<String, ReadyCheck> getActiveReadyChecks() {
        return activeReadyChecks;
    }

    public static ReadyCheck getActiveReadyCheck(final String readyCheckId) {
        return activeReadyChecks.get(readyCheckId);
    }

    public static String createUserReadyCheck(
            final String guildId,
            final String channelId,
            final String initiatorId,
            final List<Member> targetMembers) {
        return createReadyCheck(
                guildId, channelId, initiatorId, null, targetMembers, "**Ready Check** for specific users");
    }

    public static String createReadyCheck(
            final String guildId,
            final String channelId,
            final String initiatorId,
            final String roleId,
            final List<Member> targetMembers) {
        return createReadyCheck(
                guildId, channelId, initiatorId, roleId, targetMembers, "**Ready Check** for role members");
    }

    public static void markUserReady(final String readyCheckId, final String userId) {
        final ReadyCheck readyCheck = activeReadyChecks.get(readyCheckId);
        if (readyCheck == null) {
            logger.warn("Attempted to mark user {} ready for non-existent ready check: {}", userId, readyCheckId);
            return;
        }

        ReadyCheckScheduler.cancelExistingScheduledUser(readyCheck, userId);
        readyCheck.getUserTimers().remove(userId);
        readyCheck.getReadyUsers().add(userId);
        readyCheck.getPassedUsers().remove(userId);
        // Typing `r` after Maybe means ready, not both (the summary showed them as 🤷).
        readyCheck.getMaybeUsers().remove(userId);
    }

    /**
     * Pass, but only for someone already in the check (target, initiator or passed): a stranger's
     * Pass would otherwise join them just to hold the check open forever.
     */
    public static boolean markUserPassedIfMember(final String readyCheckId, final String userId) {
        final ReadyCheck readyCheck = activeReadyChecks.get(readyCheckId);
        if (readyCheck == null || !userCanEngageWithReadyCheck(readyCheck, userId)) {
            return false;
        }
        markUserPassed(readyCheckId, userId);
        return true;
    }

    public static boolean toggleUserReady(final String readyCheckId, final String userId) {
        final ReadyCheck readyCheck = activeReadyChecks.get(readyCheckId);
        if (readyCheck == null) return false;

        readyCheck.getTargetUsers().add(userId);

        // If user is already ready, make them unready
        if (readyCheck.getReadyUsers().contains(userId)) {
            readyCheck.getReadyUsers().remove(userId);
            return false;
        }

        // If user is maybe or unready, make them ready
        readyCheck.getMaybeUsers().remove(userId);
        markUserAsReady(readyCheck, userId);
        return true;
    }

    public static void markUserPassed(final String readyCheckId, final String userId) {
        final ReadyCheck readyCheck = activeReadyChecks.get(readyCheckId);
        if (readyCheck == null) return;

        readyCheck.getTargetUsers().add(userId);
        readyCheck.getPassedUsers().add(userId);
        readyCheck.getReadyUsers().remove(userId);
        readyCheck.getMaybeUsers().remove(userId);
        // Cancel reminder so it doesn't fire for a passed user.
        ReadyCheckScheduler.cancelExistingScheduledUser(readyCheck, userId);
    }

    public static void unmarkUserPassed(final String readyCheckId, final String userId) {
        final ReadyCheck readyCheck = activeReadyChecks.get(readyCheckId);
        if (readyCheck != null) {
            readyCheck.getPassedUsers().remove(userId);
        }
    }

    public static void markUserMaybe(final String readyCheckId, final String userId) {
        final ReadyCheck readyCheck = activeReadyChecks.get(readyCheckId);
        if (readyCheck == null) return;

        readyCheck.getTargetUsers().add(userId);
        readyCheck.getMaybeUsers().add(userId);
        readyCheck.getReadyUsers().remove(userId);
        readyCheck.getPassedUsers().remove(userId);
        // Cancel reminder so it doesn't fire after the user already chose maybe.
        ReadyCheckScheduler.cancelExistingScheduledUser(readyCheck, userId);
    }

    public static void ensureUserInReadyCheck(final String readyCheckId, final String userId) {
        final ReadyCheck readyCheck = activeReadyChecks.get(readyCheckId);
        if (readyCheck != null) {
            readyCheck.getTargetUsers().add(userId);
        }
    }

    /** Adds a user to a running check. True if they were newly added, false if already in or no check. */
    public static boolean addUserToReadyCheck(final String readyCheckId, final String userId) {
        final ReadyCheck readyCheck = activeReadyChecks.get(readyCheckId);
        if (readyCheck == null || userId.equals(readyCheck.getInitiatorId())) {
            return false;
        }
        return readyCheck.getTargetUsers().add(userId);
    }

    public static void scheduleReadyAt(
            final String readyCheckId, final String timeInput, final String userId, final JDA jda) {
        final ReadyCheck readyCheck = activeReadyChecks.get(readyCheckId);
        if (readyCheck == null) return;
        ReadyCheckScheduler.scheduleReadyAt(readyCheck, timeInput, userId, jda);
    }

    public static String scheduleReadyAtSmart(
            final String readyCheckId, final String timeInput, final String userId, final JDA jda) {
        final ReadyCheck readyCheck = activeReadyChecks.get(readyCheckId);
        if (readyCheck == null) throw new IllegalArgumentException("Ready check not found");
        return ReadyCheckScheduler.scheduleReadyAtSmart(readyCheck, timeInput, userId, jda);
    }

    public static boolean checkIfAllReady(final String readyCheckId) {
        final ReadyCheck readyCheck = activeReadyChecks.get(readyCheckId);
        return readyCheck != null && allNonPassedReady(readyCheck);
    }

    public static boolean isReadyCheckOngoing(final String readyCheckId) {
        final ReadyCheck readyCheck = activeReadyChecks.get(readyCheckId);
        return readyCheck != null && !allNonPassedReady(readyCheck);
    }

    public static String findActiveReadyCheckInChannel(final String guildId, final String channelId) {
        // Same lifetime as expireOld (a ready-at can keep a check past 8 h), so a live check is
        // never invisible here - that made `r` post a duplicate in the same channel.
        final long now = System.currentTimeMillis();

        return activeReadyChecks.values().stream()
                .filter(readyCheck -> readyCheck.getGuildId().equals(guildId))
                .filter(readyCheck -> readyCheck.getChannelId().equals(channelId))
                .filter(readyCheck -> now <= expiresAt(readyCheck))
                .filter(readyCheck -> readyCheck.getStatus() == ReadyCheckStatus.ACTIVE)
                .map(ReadyCheck::getId)
                .filter(ReadyCheckManager::isReadyCheckOngoing)
                .findFirst()
                .orElse(null);
    }

    /** Who is ready in this channel's running check, for the chat model. Null when there is none. */
    public static String statusLine(final String guildId, final String channelId, final JDA jda) {
        final String id = findActiveReadyCheckInChannel(guildId, channelId);
        final ReadyCheck check = id == null ? null : activeReadyChecks.get(id);
        if (check == null) return null;
        final Set<String> everyone = new java.util.LinkedHashSet<>(check.getTargetUsers());
        everyone.add(check.getInitiatorId());
        final List<String> parts = new ArrayList<>();
        for (final String userId : everyone) {
            final var user = jda == null ? null : jda.getUserById(userId);
            final ScheduledUser timer = check.getScheduledUsers().get(userId);
            final String state = check.getReadyUsers().contains(userId) ? "ready"
                    : check.getPassedUsers().contains(userId) ? "passed"
                    : check.getMaybeUsers().contains(userId) ? "maybe"
                    : timer != null ? "ready in " + Math.max(1, Math.round(
                            (timer.readyTimestamp() - System.currentTimeMillis()) / 60_000.0)) + " min"
                    : "no answer";
            parts.add((user == null ? userId : user.getName()) + ": " + state);
        }
        return "READY CHECK RUNNING in this channel (starts once everyone is ready or maybe; a pass"
                + " holds it open): " + String.join(", ", parts);
    }

    public static String findExistingReadyCheck(
            final String guildId, final SavedReadyCheck savedCheck, final String initiatorId) {
        return activeReadyChecks.values().stream()
                .filter(check -> check.getGuildId().equals(guildId))
                .filter(check -> isReadyCheckOngoing(check.getId()))
                .filter(check -> matchesSavedCheck(check, savedCheck, initiatorId))
                .map(ReadyCheck::getId)
                .findFirst()
                .orElse(null);
    }

    public static String findExistingReadyCheck(
            final String guildId, final List<String> targetUserIds, final String initiatorId) {
        return findExistingReadyCheckInternal(
                guildId, createUserSet(targetUserIds, initiatorId));
    }

    public static String findActiveReadyCheckForUser(
            final String guildId, final String channelId, final String userId) {
        final long now = System.currentTimeMillis();

        return activeReadyChecks.values().stream()
                .filter(readyCheck -> readyCheck.getGuildId().equals(guildId))
                .filter(readyCheck -> readyCheck.getChannelId().equals(channelId))
                .filter(readyCheck -> now <= expiresAt(readyCheck))
                .filter(readyCheck -> readyCheck.getStatus() == ReadyCheckStatus.ACTIVE)
                .filter(readyCheck -> userCanEngageWithReadyCheck(readyCheck, userId))
                .filter(readyCheck -> !allNonPassedReady(readyCheck))
                .map(ReadyCheck::getId)
                .findFirst()
                .orElse(null);
    }

    public static void sendReadyCheck(
            final String readyCheckId,
            final TextChannel channel,
            final List<Member> targetMembers,
            final Member initiator,
            final String description) {

        final ReadyCheck readyCheck = activeReadyChecks.get(readyCheckId);
        if (readyCheck == null) return;

        readyCheck.setDescription(description);

        final EmbedBuilder embed = ReadyCheckEmbedBuilder.buildReadyCheckEmbed(readyCheck, globalJDA, description);
        final List<Button> mainButtons = createMainButtons(readyCheckId);
        final List<Button> saveButton = createSaveButton(readyCheckId);
        final String mentions = ReadyCheckEmbedBuilder.createMentions(readyCheck, globalJDA, readyCheckId);

        channel.sendMessageEmbeds(embed.build())
                .setContent(mentions.isEmpty() ? null : mentions)
                .setComponents(ActionRow.of(mainButtons), ActionRow.of(saveButton))
                .queue(message -> {
                    if (!postedForLiveCheck(readyCheck, message)) return;
                    readyCheck.setMessageId(message.getId());
                    SupabasePersistence.saveActiveReadyCheck(readyCheck);
                }, error -> dropUnsent(readyCheckId, error));
    }

    /**
     * The check ended while its message was being posted (completed by a voice tick, cancelled):
     * delete the fresh message so no live-looking buttons are left behind. False then.
     */
    public static boolean postedForLiveCheck(final ReadyCheck check,
            final net.dv8tion.jda.api.entities.Message posted) {
        if (check.getStatus() == ReadyCheckStatus.ACTIVE && activeReadyChecks.get(check.getId()) == check) {
            return true;
        }
        posted.delete().queue(null, e -> { });
        return false;
    }

    /** The check's message never posted: don't leave an invisible check that `r` keeps joining. */
    private static void dropUnsent(final String readyCheckId, final Throwable error) {
        logger.error("Ready check {} could not be posted, dropping it: {}", readyCheckId,
                error.getMessage());
        activeReadyChecks.remove(readyCheckId);
    }

    public static void createReadyCheckResponse(
            final Object event,
            final String readyCheckId,
            final List<Member> targetMembers,
            final Member initiator,
            final String description) {

        final ReadyCheck readyCheck = activeReadyChecks.get(readyCheckId);
        if (readyCheck == null) return;

        final JDA jda = getJDAFromEvent(event);
        ensureJDAInitialized(jda);

        readyCheck.setDescription(description);

        final EmbedBuilder embed = ReadyCheckEmbedBuilder.buildReadyCheckEmbed(readyCheck, jda, description);
        final List<Button> mainButtons = createMainButtons(readyCheckId);
        final List<Button> saveButton = createSaveButton(readyCheckId);

        handleEventResponse(event, embed, mainButtons, saveButton, readyCheckId);
    }

    public static void updateReadyCheckEmbed(final String readyCheckId, final JDA jda) {
        final ReadyCheck readyCheck = activeReadyChecks.get(readyCheckId);
        if (readyCheck == null || readyCheck.getMessageId() == null) return;

        final Guild guild = jda.getGuildById(readyCheck.getGuildId());
        if (guild == null) return;

        final TextChannel channel = guild.getTextChannelById(readyCheck.getChannelId());
        if (channel == null) return;

        ReadyCheckScheduler.cleanupExpiredScheduledUsers(readyCheck);
        updateMessage(readyCheck, channel, readyCheckId);
        final ReadyCheck checkToSave = readyCheck;
        Thread.startVirtualThread(() -> SupabasePersistence.saveActiveReadyCheck(checkToSave));
    }

    public static void notifyAllReady(final String readyCheckId, final JDA jda) {
        final ReadyCheck readyCheck = activeReadyChecks.get(readyCheckId);
        if (readyCheck == null) return;

        final Guild guild = jda.getGuildById(readyCheck.getGuildId());
        final TextChannel channel = getChannelFromGuild(guild, readyCheck.getChannelId());
        if (channel == null) return;

        // Claim it first: a click racing the minute tick (or a reminder auto-ready) used to post
        // two "Ready Check Complete" summaries and ping everyone twice.
        if (!claim(readyCheck)) return;
        final Set<String> allUsers = getAllUsers(readyCheck);
        final List<String> readyUserNames = getReadyUserNames(readyCheck, allUsers, guild);
        final String readyUserMentions = createReadyUserMentions(readyCheck, allUsers, guild);

        replaceReadyCheckWithSummary(readyCheck, jda, readyUserNames, readyUserMentions);
        Thread.startVirtualThread(() -> SupabasePersistence.deleteActiveReadyCheck(readyCheck.getId()));
    }

    /** Recently ended check ids -> when they ended, so a late click isn't treated as a dead check. */
    private static final Map<String, Long> ENDED = new ConcurrentHashMap<>();
    private static final long ENDED_KEEP_MS = TimeUnit.HOURS.toMillis(2);

    /**
     * Atomically takes the check out of the live map (only one caller wins), marks it COMPLETED
     * and remembers it as ended. False when someone else already ended it.
     */
    private static boolean claim(final ReadyCheck check) {
        if (!activeReadyChecks.remove(check.getId(), check)) {
            return false;
        }
        markEnded(check);
        return true;
    }

    private static void markEnded(final ReadyCheck check) {
        check.setStatus(ReadyCheckStatus.COMPLETED);
        check.getScheduledUsers().values().forEach(ScheduledUser::cancel);
        final long now = System.currentTimeMillis();
        ENDED.values().removeIf(t -> now - t > ENDED_KEEP_MS);
        ENDED.put(check.getId(), now);
    }

    /** True when the check finished, was cancelled or expired in the last couple of hours. */
    public static boolean isEnded(final String readyCheckId) {
        return readyCheckId != null && ENDED.containsKey(readyCheckId);
    }

    /**
     * Ends a ready check that never reached 100% ready (timeout/cancel) WITHOUT notifying anyone.
     * Edits the original message in place to a non-interactable "Cancelled Ready Check" embed
     * (both action rows stripped), cancels any scheduled reminders, and removes the check from
     * memory + Supabase. Deliberately sends no mention/ping - only {@link #notifyAllReady} pings.
     */
    public static void cancelReadyCheck(final String readyCheckId, final JDA jda) {
        final ReadyCheck readyCheck = activeReadyChecks.get(readyCheckId);
        if (readyCheck == null || !claim(readyCheck)) return;

        final Guild guild = jda.getGuildById(readyCheck.getGuildId());
        final TextChannel channel = getChannelFromGuild(guild, readyCheck.getChannelId());
        if (channel != null && readyCheck.getMessageId() != null) {
            final EmbedBuilder cancelledEmbed = ReadyCheckEmbedBuilder.buildCancelledEmbed(readyCheck, jda);
            channel.editMessageEmbedsById(readyCheck.getMessageId(), cancelledEmbed.build())
                    .setContent(null)
                    .setComponents()
                    .queue(null, error -> {});
        }

        final String idToRemove = readyCheckId;
        Thread.startVirtualThread(() -> SupabasePersistence.deleteActiveReadyCheck(idToRemove));
    }

    public static void resendExistingReadyCheck(final String readyCheckId, final JDA jda) {
        final ReadyCheck readyCheck = activeReadyChecks.get(readyCheckId);
        if (readyCheck == null) return;

        final Guild guild = jda.getGuildById(readyCheck.getGuildId());
        final TextChannel channel = getChannelFromGuild(guild, readyCheck.getChannelId());
        if (channel == null) return;

        final var embed = ReadyCheckEmbedBuilder.buildReadyCheckEmbed(readyCheck, jda, readyCheck.getDescription());
        final var mainButtons = createMainButtons(readyCheckId);
        final var saveButton = createSaveButton(readyCheckId);
        final String mentions = ReadyCheckEmbedBuilder.createMentions(readyCheck, jda, readyCheckId);

        channel.sendMessageEmbeds(embed.build())
                .setContent(mentions.isEmpty() ? null : mentions)
                .setComponents(ActionRow.of(mainButtons), ActionRow.of(saveButton))
                .queue(message -> readyCheck.setMessageId(message.getId()));
    }

    public static void saveReadyCheck(final String readyCheckId) {
        final ReadyCheck readyCheck = activeReadyChecks.get(readyCheckId);
        if (readyCheck == null) {
            logger.warn("Attempted to save non-existent ready check: {}", readyCheckId);
            return;
        }

        try {
            SupabasePersistence.saveReadyCheck(readyCheck);
        } catch (final com.projects.readycheck.exceptions.DatabasePersistenceException e) {
            logger.error("Failed to save ready check configuration: {}", e.getMessage(), e);
        }
    }

    public static List<SavedReadyCheck> getSavedReadyChecks(final String guildId) {
        try {
            return SupabasePersistence.getSavedReadyChecks(guildId);
        } catch (Exception e) {
            logger.debug("Could not load saved checks, returning empty list: {}", e.getMessage());
            return List.of();
        }
    }

    public static void setReadyCheckMessageId(final String readyCheckId, final String messageId) {
        final ReadyCheck readyCheck = activeReadyChecks.get(readyCheckId);
        if (readyCheck != null) {
            readyCheck.setMessageId(messageId);
        }
    }

    /**
     * Cleans up any active ready check whose embed message or completion message matches
     * the given messageId. Cancels scheduled user timers, removes from memory, and deletes
     * from Supabase. Called when a Discord message is deleted.
     */
    public static void removeReadyCheckByMessageId(final String messageId) {
        activeReadyChecks.entrySet().removeIf(entry -> {
            final ReadyCheck check = entry.getValue();
            final boolean matchesEmbed = messageId.equals(check.getMessageId());
            final boolean matchesCompletion = messageId.equals(check.getCompletionMessageId());
            if (matchesEmbed || matchesCompletion) {
                markEnded(check); // cancels scheduled user futures too
                // Remove from Supabase
                try {
                    SupabasePersistence.deleteActiveReadyCheck(check.getId());
                } catch (final Exception e) {
                    logger.warn("Failed to delete ready check {} from Supabase on message delete: {}",
                        check.getId(), e.getMessage());
                }
                logger.info("Cleaned up ready check {} - trigger: message {} deleted",
                    check.getId(), messageId);
                return true;
            }
            return false;
        });
    }

    // Private helper methods
    private static ReadyCheckStyle getRandomStyle() {
        // Always use the first style (with ❌) to keep consistent emojis
        return NORMAL_STYLES.get(0);
    }

    /** Load attempts before recovery gives up (a transient Supabase error at boot). */
    private static final int RECOVERY_LOAD_ATTEMPTS = 3;

    private static void scheduleRecovery() {
        // Unit tests load this class with the real .env: never let them touch live Supabase rows.
        if (runningUnderTests()) {
            markRecovered();
            return;
        }
        ReadyCheckScheduler.getScheduler().schedule(() -> recover(1), 10, TimeUnit.SECONDS);
    }

    private static void recover(final int attempt) {
        // 1 = the loop's own sentinel, so callbacks landing mid-loop can't reach 0 early.
        final java.util.concurrent.atomic.AtomicInteger outstanding =
                new java.util.concurrent.atomic.AtomicInteger(1);
        try {
            if (globalJDA == null) {
                markRecovered();
                return;
            }
            final List<ReadyCheck> recoveredChecks = SupabasePersistence.loadActiveReadyChecks();
            if (recoveredChecks == null) {
                if (attempt < RECOVERY_LOAD_ATTEMPTS) {
                    logger.warn("Could not load saved ready checks (attempt {}), retrying in 5 s", attempt);
                    outstanding.set(-1); // the retry owns completion now
                    ReadyCheckScheduler.getScheduler().schedule(() -> recover(attempt + 1),
                            5, TimeUnit.SECONDS);
                } else {
                    logger.error("Could not load saved ready checks after {} attempts", attempt);
                }
                return;
            }
            for (final ReadyCheck check : recoveredChecks) {
                try {
                    if (check.getMessageId() == null) {
                        SupabasePersistence.deleteActiveReadyCheck(check.getId());
                    } else if (System.currentTimeMillis() > expiresAt(check)) {
                        expireRow(check);
                    } else {
                        outstanding.incrementAndGet();
                        verifyAndRecoverCheck(check, () -> {
                            if (outstanding.decrementAndGet() == 0) markRecovered();
                        });
                    }
                } catch (final RuntimeException e) {
                    logger.warn("Ready check {} could not be recovered: {}", check.getId(), e.toString());
                }
            }
            logger.info("Started recovery verification for {} active ready checks from database",
                    recoveredChecks.size());
            // Fallback: a retrieve callback that never lands must not keep clicks waiting.
            ReadyCheckScheduler.getScheduler().schedule(ReadyCheckManager::markRecovered,
                    8, TimeUnit.SECONDS);
        } catch (final RuntimeException e) {
            logger.error("Ready check recovery failed: {}", e.toString());
        } finally {
            if (outstanding.get() >= 0 && outstanding.decrementAndGet() <= 0) {
                markRecovered();
            }
        }
    }

    /** Runnables waiting for recovery (`r` and 👍 that arrived while saved checks were loading). */
    private static final List<Runnable> AFTER_RECOVERY = new ArrayList<>();
    /** True while the queue drains; new arrivals queue behind it so `r`s stay in order. */
    private static boolean draining = false;

    /**
     * Runs {@code r} now when saved checks are loaded, else as soon as they are - so an `r` or 👍
     * in the first seconds after a restart doesn't miss (or duplicate) a check still loading.
     * Never blocks the caller.
     */
    public static void runWhenRecovered(final Runnable r) {
        synchronized (AFTER_RECOVERY) {
            if (!recoveryComplete || draining) {
                AFTER_RECOVERY.add(r);
                return;
            }
        }
        r.run();
    }

    /** Opens the gate and runs everything queued, once, off the caller's thread. */
    static void markRecovered() {
        synchronized (AFTER_RECOVERY) {
            recoveryComplete = true;
            if (AFTER_RECOVERY.isEmpty() || draining) return;
            draining = true;
        }
        // One at a time, in arrival order; `r`s arriving meanwhile queue behind (no two `r`s
        // racing find-then-create in one channel).
        Thread.startVirtualThread(() -> {
            while (true) {
                final Runnable r;
                synchronized (AFTER_RECOVERY) {
                    if (AFTER_RECOVERY.isEmpty()) {
                        draining = false;
                        return;
                    }
                    r = AFTER_RECOVERY.remove(0);
                }
                try {
                    r.run();
                } catch (final Throwable e) { // an Error must not kill the drain and wedge the queue
                    logger.warn("Queued ready-check action failed: {}", e.toString());
                }
            }
        });
    }

    /**
     * Blocks (virtual threads only) until the check's message is posted. False when it never
     * posted or the check is gone - a rebuilt check must not take clicks before it has a message.
     */
    public static boolean awaitPosted(final String readyCheckId, final long timeoutMs) {
        final long end = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < end) {
            final ReadyCheck c = activeReadyChecks.get(readyCheckId);
            if (c == null) return false;
            if (c.getMessageId() != null) return true;
            try {
                Thread.sleep(200);
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return false;
    }

    /** Past its lifetime: delete the Discord message and the row, drop it from memory. */
    public static void expire(final ReadyCheck check) {
        if (claim(check)) {
            expireRow(check);
        }
    }

    /** Deletes an expired check's row and message (recovery rows were never in the live map). */
    private static void expireRow(final ReadyCheck check) {
        logger.info("Ready check {} expired ({} h after it was sent) - deleting its message",
                check.getId(), (System.currentTimeMillis() - check.getCreatedTime()) / 3_600_000);
        markEnded(check);
        SupabasePersistence.deleteActiveReadyCheck(check.getId());
        if (globalJDA != null && check.getMessageId() != null) {
            final var channel = com.projects.util.MsgChannels.messageChannel(globalJDA, check.getChannelId());
            if (channel != null) {
                channel.deleteMessageById(check.getMessageId()).queue(null, e -> { });
            }
        }
    }

    /** Expires every live check older than {@link #LIFETIME_MS}; run by the minute updater. */
    public static void expireOld() {
        final long now = System.currentTimeMillis();
        for (final ReadyCheck c : List.copyOf(activeReadyChecks.values())) {
            try {
                if (now > expiresAt(c)) {
                    expire(c);
                }
            } catch (final RuntimeException e) {
                logger.warn("Could not expire ready check {}: {}", c.getId(), e.toString());
            }
        }
    }

    public static boolean isExpired(final ReadyCheck c) {
        return System.currentTimeMillis() > expiresAt(c);
    }

    /** Ready-at times never keep a check alive past this long after it was sent. */
    public static final long MAX_LIFETIME_MS = TimeUnit.HOURS.toMillis(24);
    private static final long READY_AT_GRACE_MS = TimeUnit.HOURS.toMillis(1);

    /**
     * Send time + lifetime, but never before an hour after a pending "ready at" time - or one that
     * just fired (its reminder repost must not vanish a minute later) - so a check made at 2pm with
     * someone ready at 11pm isn't deleted at 10pm. Capped at {@link #MAX_LIFETIME_MS}.
     */
    static long expiresAt(final ReadyCheck c) {
        long latest = c.getFiredReadyAt();
        for (final ScheduledUser s : c.getScheduledUsers().values()) {
            latest = Math.max(latest, s.readyTimestamp());
        }
        final long extended = latest <= 0 ? 0
                : Math.min(c.getCreatedTime() + MAX_LIFETIME_MS, latest + READY_AT_GRACE_MS);
        return Math.max(c.getCreatedTime() + LIFETIME_MS, extended);
    }

    private static boolean runningUnderTests() {
        try {
            Class.forName("org.junit.jupiter.api.Test");
            return true; // test-scoped dependency: absent from the deployed jar
        } catch (final ClassNotFoundException e) {
            return false;
        }
    }

    /** False until restart recovery has restored the saved checks (clicks wait for it). */
    private static volatile boolean recoveryComplete = false;

    public static boolean isRecoveryComplete() {
        return recoveryComplete;
    }

    private static void verifyAndRecoverCheck(final ReadyCheck check, final Runnable done) {
        final Guild guild = globalJDA.getGuildById(check.getGuildId());
        final TextChannel channel = guild == null ? null : guild.getTextChannelById(check.getChannelId());
        if (channel == null) {
            // Guild/channel not in cache (left the server, or deleted): nothing to recover into.
            SupabasePersistence.deleteActiveReadyCheck(check.getId());
            done.run();
            return;
        }

        channel.retrieveMessageById(check.getMessageId()).queue(
                success -> {
                    adopt(check);
                    done.run();
                },
                error -> {
                    // Only a message that is really gone ends the check; a timeout or a Discord
                    // hiccup at boot used to delete live checks for good.
                    if (error instanceof net.dv8tion.jda.api.exceptions.ErrorResponseException ere
                            && (ere.getErrorResponse() == net.dv8tion.jda.api.requests.ErrorResponse.UNKNOWN_MESSAGE
                                || ere.getErrorResponse() == net.dv8tion.jda.api.requests.ErrorResponse.UNKNOWN_CHANNEL)) {
                        logger.warn("Ready check {} message is gone, deleting it from the database", check.getId());
                        SupabasePersistence.deleteActiveReadyCheck(check.getId());
                    } else {
                        logger.warn("Ready check {}: could not verify its message ({}), keeping it",
                                check.getId(), error.toString());
                        adopt(check);
                    }
                    done.run();
                }
        );
    }

    /** A late "ready at" that fired this long ago at most still pings on recovery; older is dropped. */
    static final long MISSED_REMINDER_GRACE_MS = TimeUnit.MINUTES.toMillis(10);

    /**
     * Puts a saved check back in the live map and re-arms its "ready at" reminders, which only
     * lived in memory (a restart before 11pm meant the 11pm ping never came).
     */
    public static boolean adopt(final ReadyCheck check) {
        check.setRecovered(true);
        if (activeReadyChecks.putIfAbsent(check.getId(), check) != null) {
            return false;
        }
        final long now = System.currentTimeMillis();
        for (final Map.Entry<String, ScheduledUser> e : List.copyOf(check.getScheduledUsers().entrySet())) {
            final long ts = e.getValue().readyTimestamp();
            if (ts < now - MISSED_REMINDER_GRACE_MS) {
                check.getScheduledUsers().remove(e.getKey());
                check.setFiredReadyAt(Math.max(check.getFiredReadyAt(), ts));
                continue;
            }
            final String userId = e.getKey();
            final ScheduledFuture<?> f = ReadyCheckScheduler.getScheduler().schedule(
                    () -> ReadyCheckScheduler.sendReadyReminder(check.getId(), userId, globalJDA),
                    Math.max(0, ts - now), TimeUnit.MILLISECONDS);
            check.getScheduledUsers().put(userId, new ScheduledUser(ts, f));
        }
        logger.debug("Recovered ready check {}", check.getId());
        return true;
    }

    public static void handleMessageDeletion(final String messageId) {
        activeReadyChecks.values().stream()
                .filter(check -> messageId.equals(check.getMessageId()))
                .findFirst()
                .ifPresent(check -> {
                    logger.info("Ready check message {} deleted, clearing check {}", messageId, check.getId());
                    if (claim(check)) {
                        SupabasePersistence.deleteActiveReadyCheck(check.getId());
                    }
                });
    }

    private static void markUserAsReady(final ReadyCheck readyCheck, final String userId) {
        ReadyCheckScheduler.cancelExistingScheduledUser(readyCheck, userId);
        readyCheck.getReadyUsers().add(userId);
        readyCheck.getPassedUsers().remove(userId);
    }

    private static String findExistingReadyCheckInternal(final String guildId, final Set<String> targetUsers) {
        return activeReadyChecks.values().stream()
                .filter(check -> check.getGuildId().equals(guildId))
                .filter(check -> isReadyCheckOngoing(check.getId()))
                .filter(check -> checkUserSetMatch(check, targetUsers))
                .map(ReadyCheck::getId)
                .findFirst()
                .orElse(null);
    }

    private static boolean checkUserSetMatch(final ReadyCheck check, final Set<String> targetUsers) {
        final Set<String> checkUsers = new HashSet<>(check.getTargetUsers());
        checkUsers.add(check.getInitiatorId());
        return checkUsers.equals(targetUsers);
    }

    private static JDA getJDAFromEvent(final Object event) {
        return switch (event) {
            case SlashCommandInteractionEvent slashEvent -> slashEvent.getJDA();
            case StringSelectInteractionEvent selectEvent -> selectEvent.getJDA();
            default -> null;
        };
    }

    private static void ensureJDAInitialized(final JDA jda) {
        if (globalJDA == null && jda != null) {
            setJDA(jda);
        }
    }

    private static void handleEventResponse(final Object event, final EmbedBuilder embed, final List<Button> mainButtons,
                                            final List<Button> saveButton, final String readyCheckId) {
        switch (event) {
            case SlashCommandInteractionEvent slashEvent ->
                    handleSlashCommandResponse(slashEvent, embed, mainButtons, saveButton, readyCheckId);
            case StringSelectInteractionEvent selectEvent ->
                    handleSelectMenuResponse(selectEvent, embed, mainButtons, saveButton, readyCheckId);
            default -> logger.warn("Unknown event type for ready check response");
        }
    }

    private static void handleSlashCommandResponse(final SlashCommandInteractionEvent event, final EmbedBuilder embed,
                                                   final List<Button> mainButtons, final List<Button> saveButton,
                                                   final String readyCheckId) {
        final ReadyCheck slashRc = activeReadyChecks.get(readyCheckId);
        final String slashMentions = slashRc != null
                ? ReadyCheckEmbedBuilder.createMentions(slashRc, globalJDA, readyCheckId) : "";
        event.replyEmbeds(embed.build())
                .setContent(slashMentions.isEmpty() ? null : slashMentions)
                .addComponents(ActionRow.of(mainButtons), ActionRow.of(saveButton))
                .queue(response -> response.retrieveOriginal().queue(message -> {
                    setReadyCheckMessageId(readyCheckId, message.getId());
                    ReadyCheck readyCheck = activeReadyChecks.get(readyCheckId);
                    if (readyCheck != null) {
                        SupabasePersistence.saveActiveReadyCheck(readyCheck);
                    }
                }), error -> dropUnsent(readyCheckId, error));
    }

    private static void handleSelectMenuResponse(final StringSelectInteractionEvent event, final EmbedBuilder embed,
                                                 final List<Button> mainButtons, final List<Button> saveButton,
                                                 final String readyCheckId) {
        final ReadyCheck selectRc = activeReadyChecks.get(readyCheckId);
        final String selectMentions = selectRc != null
                ? ReadyCheckEmbedBuilder.createMentions(selectRc, globalJDA, readyCheckId) : "";
        event.replyEmbeds(embed.build())
                .setContent(selectMentions.isEmpty() ? null : selectMentions)
                .addComponents(ActionRow.of(mainButtons), ActionRow.of(saveButton))
                .queue(response -> response.retrieveOriginal().queue(message -> {
                    setReadyCheckMessageId(readyCheckId, message.getId());
                    ReadyCheck readyCheck = activeReadyChecks.get(readyCheckId);
                    if (readyCheck != null) {
                        SupabasePersistence.saveActiveReadyCheck(readyCheck);
                    }
                }), error -> dropUnsent(readyCheckId, error));
    }

    private static void updateMessage(ReadyCheck readyCheck, TextChannel channel, String readyCheckId) {
        channel.retrieveMessageById(readyCheck.getMessageId()).queue(message -> {
            final EmbedBuilder embed = ReadyCheckEmbedBuilder.buildReadyCheckEmbed(readyCheck, globalJDA, readyCheck.getDescription());
            final List<Button> mainButtons = createMainButtons(readyCheckId);
            final List<Button> saveButton = createSaveButton(readyCheckId);

            message.editMessageEmbeds(embed.build())
                    .setComponents(ActionRow.of(mainButtons), ActionRow.of(saveButton))
                    .queue();
        }, error -> {});
    }

    private static List<String> getReadyUserNames(final ReadyCheck readyCheck, final Set<String> allUsers, final Guild guild) {
        return allUsers.stream()
                .filter(userId -> readyCheck.getReadyUsers().contains(userId) || readyCheck.getMaybeUsers().contains(userId))
                .filter(userId -> !readyCheck.getPassedUsers().contains(userId))
                .map(userId -> {
                    final Member member = guild.getMemberById(userId);
                    return member != null ? member.getEffectiveName() : null;
                })
                .filter(Objects::nonNull)
                .toList();
    }

    private static String createReadyUserMentions(final ReadyCheck readyCheck, final Set<String> allUsers, final Guild guild) {
        final Set<String> readyUsers = allUsers.stream()
                .filter(userId -> readyCheck.getReadyUsers().contains(userId) || readyCheck.getMaybeUsers().contains(userId))
                .filter(userId -> !readyCheck.getPassedUsers().contains(userId))
                .collect(Collectors.toSet());

        return VoiceChannelMentionFilter.createCompletionMentions(readyUsers, guild);
    }

    private static void replaceReadyCheckWithSummary(final ReadyCheck readyCheck, final JDA jda,
                                                     final List<String> readyUserNames, final String mentions) {
        final Guild guild = jda.getGuildById(readyCheck.getGuildId());
        final TextChannel channel = getChannelFromGuild(guild, readyCheck.getChannelId());
        if (channel == null) return;

        final EmbedBuilder summaryEmbed = createSummaryEmbed(readyCheck, readyUserNames);
        if (readyCheck.getMessageId() == null) {
            // Its message isn't posted (yet) - the summary and the ping must still go out.
            sendSummaryMessage(channel, readyCheck, summaryEmbed, mentions);
            return;
        }
        replaceMessageWithSummary(channel, readyCheck, summaryEmbed, mentions);
    }

    private static EmbedBuilder createSummaryEmbed(final ReadyCheck readyCheck, final List<String> readyUserNames) {
        final StringBuilder memberList = new StringBuilder();

        // Get all users to determine their status
        final Set<String> allUsers = getAllUsers(readyCheck);
        final Guild guild = globalJDA.getGuildById(readyCheck.getGuildId());

        if (guild != null) {
            allUsers.stream()
                    .filter(userId -> readyCheck.getReadyUsers().contains(userId) || readyCheck.getMaybeUsers().contains(userId))
                    .filter(userId -> !readyCheck.getPassedUsers().contains(userId))
                    .forEach(userId -> {
                        final Member member = guild.getMemberById(userId);
                        if (member != null) {
                            final String emoji = readyCheck.getMaybeUsers().contains(userId) ? "🤷" : readyCheck.getStyle().readyEmoji;
                            memberList.append(emoji).append(" ").append(member.getEffectiveName()).append("\n");
                        }
                    });
        }

        return new EmbedBuilder()
                .setTitle("✅ Ready Check Complete")
                .setDescription(ReadyCheckEmbedBuilder.capDescription(
                        readyCheck.getDescription() + "\n\n" + memberList))
                .setColor(Color.GREEN)
                .setTimestamp(Instant.now());
    }

    private static void replaceMessageWithSummary(final TextChannel channel, final ReadyCheck readyCheck,
                                                  final EmbedBuilder summaryEmbed, final String mentions) {
        channel.retrieveMessageById(readyCheck.getMessageId()).queue(
                oldMessage -> {
                    oldMessage.delete().queue(null, error -> {});
                    sendSummaryMessage(channel, readyCheck, summaryEmbed, mentions);
                },
                error -> sendSummaryMessage(channel, readyCheck, summaryEmbed, mentions));
    }

    private static void sendSummaryMessage(final TextChannel channel, final ReadyCheck readyCheck,
                                           final EmbedBuilder summaryEmbed, final String mentions) {
        channel.sendMessage(ReadyCheckEmbedBuilder.capMentions(mentions))
                .setEmbeds(summaryEmbed.build())
                .queue(newMessage -> readyCheck.setCompletionMessageId(newMessage.getId()));
    }

    private static String createReadyCheck(final String guildId, final String channelId, final String initiatorId,
                                           final String roleId, final List<Member> targetMembers, final String description) {
        final String readyCheckId = UUID.randomUUID().toString();
        final List<String> targetUserIds = targetMembers.stream().map(Member::getId).toList();

        final ReadyCheck readyCheck = new ReadyCheck(readyCheckId, guildId, channelId, initiatorId, roleId, targetUserIds, getRandomStyle());
        readyCheck.setDescription(description);
        readyCheck.getReadyUsers().add(initiatorId);
        readyCheck.getTargetUsers().add(initiatorId);

        activeReadyChecks.put(readyCheckId, readyCheck);
        return readyCheckId;
    }

    private static boolean allNonPassedReady(final ReadyCheck readyCheck) {
        final Set<String> allUsers = getAllUsers(readyCheck);
        return allUsers.stream()
                .allMatch(userId -> readyCheck.getReadyUsers().contains(userId) || readyCheck.getMaybeUsers().contains(userId));
    }

    // Utility methods
    private static Set<String> getAllUsers(final ReadyCheck readyCheck) {
        final Set<String> allUsers = new HashSet<>(readyCheck.getTargetUsers());
        allUsers.add(readyCheck.getInitiatorId());
        return allUsers;
    }

    private static TextChannel getChannelFromGuild(final Guild guild, final String channelId) {
        return guild != null ? guild.getTextChannelById(channelId) : null;
    }

    private static List<Button> createMainButtons(final String readyCheckId) {
        return List.of(
                Button.success("toggle_ready_" + readyCheckId, "Toggle Ready"),
                Button.primary("ready_at_" + readyCheckId, "Ready At..."),
                Button.secondary("maybe_" + readyCheckId, "Maybe"),
                Button.danger("pass_" + readyCheckId, "Pass"));
    }

    private static List<Button> createSaveButton(final String readyCheckId) {
        return List.of(
                Button.secondary("save_ready_" + readyCheckId, "💾"),
                Button.secondary("random_game_" + readyCheckId, "🎲"));
    }

    private static boolean userCanEngageWithReadyCheck(final ReadyCheck readyCheck, final String userId) {
        return readyCheck.getTargetUsers().contains(userId) ||
                readyCheck.getPassedUsers().contains(userId) ||
                readyCheck.getInitiatorId().equals(userId);
    }

    private static Set<String> createUserSet(final List<String> targetUserIds, final String initiatorId) {
        final Set<String> allUserIds = new HashSet<>(targetUserIds);
        allUserIds.add(initiatorId);
        return allUserIds;
    }

    private static boolean matchesSavedCheck(final ReadyCheck check, final SavedReadyCheck savedCheck, final String initiatorId) {
        if (savedCheck.isUserBased()) {
            final Set<String> checkUserIds = new HashSet<>(check.getTargetUsers());
            checkUserIds.add(initiatorId);
            return checkUserIds.equals(new HashSet<>(savedCheck.getUserIds()));
        } else {
            return savedCheck.getRoleId().equals(check.getRoleId());
        }
    }

    // Last in the file on purpose: static fields initialize in source order, and recovery uses
    // ENDED / AFTER_RECOVERY / recoveryComplete, which must exist before it runs.
    static {
        ReadyCheckScheduler.startPeriodicUpdater();
        scheduleRecovery();
        // Karrigan birthday - April 25 10am (shoutout) + 12:17pm (trivia)
        ReadyCheckScheduler.getScheduler().schedule(() -> {
            final JDA jda = getJDA();
            if (jda != null) ReadyCheckScheduler.scheduleKarriganBirthday(jda);
        }, 60, TimeUnit.SECONDS);
    }

    // Inner classes
    public record ScheduledUser(long readyTimestamp, ScheduledFuture<?> reminderFuture) {
        public void cancel() {
            if (reminderFuture != null && !reminderFuture.isDone()) {
                reminderFuture.cancel(false);
            }
        }
    }

    public static final class ReadyCheck {
        private final String id;
        private final String guildId;
        private final String channelId;
        private final String initiatorId;
        private final String roleId;
        private final Set<String> targetUsers;
        private final Set<String> readyUsers;
        private final Map<String, ScheduledUser> scheduledUsers;
        private final Map<String, Integer> userTimers;
        private final Set<String> passedUsers;
        private final Set<String> maybeUsers;
        private long createdTime;
        private final ReadyCheckStyle style;
        private String messageId;
        private String completionMessageId;
        private ReadyCheckStatus status;
        private String description;
        private boolean recovered = false;
        /** The latest "ready at" time that already fired; keeps the check alive an hour past it. */
        private volatile long firedReadyAt = 0;

        public ReadyCheck(final String id, final String guildId, final String channelId, final String initiatorId,
                          final String roleId, final List<String> targetUserIds, final ReadyCheckStyle style) {
            this.id = id;
            this.guildId = guildId;
            this.channelId = channelId;
            this.initiatorId = initiatorId;
            this.roleId = roleId;
            // Concurrent: button clicks, the minute tick and reminders touch these from different
            // threads, and a plain HashMap iteration could throw mid-tick.
            this.targetUsers = ConcurrentHashMap.newKeySet();
            if (targetUserIds != null) {
                targetUserIds.stream().filter(Objects::nonNull).forEach(this.targetUsers::add);
            }
            this.readyUsers = ConcurrentHashMap.newKeySet();
            this.userTimers = new ConcurrentHashMap<>();
            this.passedUsers = ConcurrentHashMap.newKeySet();
            this.maybeUsers = ConcurrentHashMap.newKeySet();
            this.status = ReadyCheckStatus.ACTIVE;
            this.createdTime = System.currentTimeMillis();
            this.scheduledUsers = new ConcurrentHashMap<>();
            this.style = style;
        }

        // Constructor without style - used for database recovery
        public ReadyCheck(final String id, final String guildId, final String channelId, final String initiatorId,
                          final String roleId, final List<String> targetUserIds) {
            this(id, guildId, channelId, initiatorId, roleId, targetUserIds, getRandomStyle());
        }

        // Getters and setters
        public String getId() { return id; }
        public String getGuildId() { return guildId; }
        public String getChannelId() { return channelId; }
        public String getInitiatorId() { return initiatorId; }
        public String getRoleId() { return roleId; }
        public Set<String> getTargetUsers() { return targetUsers; }
        public Set<String> getReadyUsers() { return readyUsers; }
        public Map<String, ScheduledUser> getScheduledUsers() { return scheduledUsers; }
        public Map<String, Integer> getUserTimers() { return userTimers; }
        public Set<String> getPassedUsers() { return passedUsers; }
        public Set<String> getMaybeUsers() { return maybeUsers; }
        public String getMessageId() { return messageId; }
        public String getCompletionMessageId() { return completionMessageId; }
        public ReadyCheckStatus getStatus() { return status; }
        public long getCreatedTime() { return createdTime; }
        /** Restores the original send time on recovery (instead of the restart time). */
        public void setCreatedTime(final long millis) { this.createdTime = millis; }
        public String getDescription() { return description; }
        public boolean isRecovered() { return recovered; }
        public ReadyCheckStyle getStyle() { return style; }

        public void setMessageId(final String messageId) { this.messageId = messageId; }
        public void setCompletionMessageId(final String completionMessageId) { this.completionMessageId = completionMessageId; }
        public void setStatus(final ReadyCheckStatus status) { this.status = status; }
        public void setDescription(final String description) { this.description = description; }
        public void setRecovered(final boolean recovered) { this.recovered = recovered; }
        public long getFiredReadyAt() { return firedReadyAt; }
        public void setFiredReadyAt(final long millis) { this.firedReadyAt = millis; }
        /** A "ready at" time was reached (reminder sent / auto-readied): remember it for expiry. */
        public void readyAtFired(final long millis) { this.firedReadyAt = Math.max(firedReadyAt, millis); }
    }

    public static final class SavedReadyCheck {
        private final String roleId;
        private final List<String> userIds;
        private final boolean userBased;

        public SavedReadyCheck(final String roleId, final boolean userBased) {
            this.roleId = roleId;
            this.userIds = null;
            this.userBased = userBased;
        }

        public SavedReadyCheck(final List<String> userIds, final boolean userBased) {
            this.roleId = null;
            this.userIds = userIds;
            this.userBased = userBased;
        }

        public String getRoleId() { return roleId; }
        public List<String> getUserIds() { return userIds; }
        public boolean isUserBased() { return userBased; }
    }

    public static class ReadyCheckStyle {
        public final String title;
        public final String readyEmoji;
        public final String notReadyEmoji;
        public final String scheduledEmoji;
        public final String passedEmoji;
        public final Color color;

        public ReadyCheckStyle(String title, String readyEmoji, String notReadyEmoji, String scheduledEmoji, String passedEmoji, Color color) {
            this.title = title;
            this.readyEmoji = readyEmoji;
            this.notReadyEmoji = notReadyEmoji;
            this.scheduledEmoji = scheduledEmoji;
            this.passedEmoji = passedEmoji;
            this.color = color;
        }
    }
}