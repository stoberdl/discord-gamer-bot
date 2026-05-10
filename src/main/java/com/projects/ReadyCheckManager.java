package com.projects;


import com.projects.readycheck.SupabasePersistence;
import com.projects.readycheck.utils.ReadyCheckTimeParser;
import com.projects.readycheck.utils.VoiceChannelMentionFilter;
import java.awt.Color;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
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
    private static final Map<String, Boolean> mentionPreferences = new ConcurrentHashMap<>();
    private static final long EIGHT_HOURS_MS = TimeUnit.HOURS.toMillis(8);
    private static JDA globalJDA;
    private static boolean specialMode = false;
    private static final Random random = new Random();
    private static final java.io.File AVATAR_STATE_FILE =
            new java.io.File(System.getProperty("user.dir"), "avatar_state.txt");
    private static final java.io.File AVATAR_OVERRIDE_FLAG =
            new java.io.File(System.getProperty("user.dir"), "avatar_override.flag");
    private static volatile boolean manualOverrideActive = false;
    private static boolean lastSetWasSpecial = false;
    private static long lastAvatarChange = 0;
    private static final long AVATAR_COOLDOWN = 600000;

    private static final LocalTime SPECIAL_MODE_START = LocalTime.of(19, 0);    private static final LocalTime SPECIAL_MODE_END = LocalTime.of(4, 0);    private static final ZoneId SYSTEM_TIMEZONE = ZoneId.systemDefault();

    private static final List<ReadyCheckStyle> NORMAL_STYLES = List.of(
            new ReadyCheckStyle("Ready Check", "✅", "❌", "⏰", "🚫", Color.ORANGE),
            new ReadyCheckStyle("Squad Assembly", "🔥", "💤", "⏳", "🚫", Color.GREEN),
            new ReadyCheckStyle("Team Status", "👍", "👎", "🕐", "✋", Color.BLUE)
    );

    private static final List<ReadyCheckStyle> SPECIAL_STYLES = List.of(
            new ReadyCheckStyle("𝔡𝔞𝔯𝔨 𝔯𝔦𝔱𝔲𝔞𝔩", "💀", "☠️", "⚰️", "👻", Color.BLACK),
            new ReadyCheckStyle("😈😈😈", "😈", "👹", "🔥", "💸", Color.RED),
            new ReadyCheckStyle("🐺🌑", "🌑", "🕳️", "⚡", "🌀", Color.decode("#000033")),
            new ReadyCheckStyle("UwU Check~", "👉👈", "😤", "🥺", "😔", Color.PINK),
            new ReadyCheckStyle("CRINGE CHECK", "💯", "🤡", "😭", "🗿", Color.YELLOW),
            new ReadyCheckStyle("Rizz Check", "💯", "😭", "⏳", "🤡", Color.decode("#FF6B9D")),
            new ReadyCheckStyle("Are We On That Sigma Grindset?", "🗿", "💀", "⌚", "👎", Color.decode("#444444")),
            new ReadyCheckStyle("Brain Cells Still Working?", "🧠", "💀", "🤯", "🤢", Color.decode("#00FF00")),
            new ReadyCheckStyle("Cap or No Cap?", "📠", "🧢", "⏰", "🤥", Color.decode("#FF4500")),
            new ReadyCheckStyle("Who's About to Slay?", "💅", "😤", "⏲️", "🙄", Color.decode("#FF69B4")),
            new ReadyCheckStyle("Sus or Legit?", "📸", "👀", "🕐", "🚩", Color.decode("#FF0000")),
            new ReadyCheckStyle("Who's Based AF?", "😎", "🤓", "⏱️", "🤮", Color.decode("#FFD700"))
    );

    static {
        ReadyCheckScheduler.startPeriodicUpdater();
        scheduleRecovery();
        ReadyCheckScheduler.getScheduler().schedule(() -> {
            scheduleSpecialModeActivation();
        }, 30, TimeUnit.SECONDS);
        ReadyCheckScheduler.getScheduler().schedule(() -> {
            final JDA jda = getJDA();
            if (jda != null) ReadyCheckScheduler.scheduleKarriganBirthday(jda);
        }, 60, TimeUnit.SECONDS);
    }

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

    public static boolean isSpecialMode() {
        return specialMode;
    }

    public static void setSpecialMode(final boolean enabled) {
        specialMode = enabled;
        updateBotAvatar();
    }

    public static boolean isManualAvatarOverrideActive() {
        return manualOverrideActive || AVATAR_OVERRIDE_FLAG.exists();
    }

    public static void setManualAvatar(final java.io.File rawImage) throws Exception {
        if (globalJDA == null) throw new IllegalStateException("JDA not ready");
        final java.io.File resized = com.projects.util.AvatarUtil.resizeTo128(rawImage);
        try {
            manualOverrideActive = true;
            java.nio.file.Files.writeString(AVATAR_OVERRIDE_FLAG.toPath(),
                    String.valueOf(System.currentTimeMillis()));
            globalJDA.getSelfUser().getManager()
                    .setAvatar(Icon.from(resized))
                    .complete();
            lastAvatarChange = System.currentTimeMillis();
            logger.info("Manual avatar override set ({})", AVATAR_OVERRIDE_FLAG.getAbsolutePath());
        } finally {
            resized.delete();
        }
    }

    public static void clearManualAvatar() {
        manualOverrideActive = false;
        if (AVATAR_OVERRIDE_FLAG.exists() && !AVATAR_OVERRIDE_FLAG.delete()) {
            logger.warn("Failed to delete avatar override flag");
        }
        lastSetWasSpecial = !specialMode;
        lastAvatarChange = 0;
        updateBotAvatar();
    }

    public static void updateBotAvatar() {
        if (globalJDA == null) return;

        if (isManualAvatarOverrideActive()) {
            logger.debug("Manual avatar override active — skipping auto-update");
            return;
        }

        long timeSinceLastChange = System.currentTimeMillis() - lastAvatarChange;
        if (timeSinceLastChange < AVATAR_COOLDOWN) {
            logger.debug("Avatar change on cooldown for {} more seconds",
                    (AVATAR_COOLDOWN - timeSinceLastChange) / 1000);
            return;
        }

        try {
            String targetAvatar = specialMode ? "normal.png" : "scary.jpg";
            java.io.File avatarFile = new java.io.File(targetAvatar);

            if (!avatarFile.exists()) {
                logger.warn("Avatar file not found: {}", targetAvatar);
                return;
            }

            if (specialMode == lastSetWasSpecial) {
                logger.debug("Avatar already matches current mode, skipping");
                return;
            }

            globalJDA.getSelfUser().getManager()
                    .setAvatar(Icon.from(avatarFile))
                    .queue(
                            success -> {
                                logger.info("Avatar changed to: {}", targetAvatar);
                                lastAvatarChange = System.currentTimeMillis();
                                lastSetWasSpecial = specialMode;
                                saveAvatarState();
                            },
                            error -> logger.error("Failed to change avatar: {}", error.getMessage())
                    );
        } catch (Exception e) {
            logger.error("Error updating avatar: {}", e.getMessage());
        }
    }

    private static void saveAvatarState() {
        try {
            java.nio.file.Files.writeString(AVATAR_STATE_FILE.toPath(), String.valueOf(lastSetWasSpecial));
        } catch (Exception e) {
            logger.warn("Failed to save avatar state: {}", e.getMessage());
        }
    }

    private static void loadAvatarState() {
        try {
            if (AVATAR_STATE_FILE.exists()) {
                String state = java.nio.file.Files.readString(AVATAR_STATE_FILE.toPath()).trim();
                lastSetWasSpecial = Boolean.parseBoolean(state);
                logger.info("Loaded avatar state from file: lastSetWasSpecial={}", lastSetWasSpecial);
            }
        } catch (Exception e) {
            logger.warn("Failed to load avatar state: {}", e.getMessage());
        }
    }

    public static void initializeBotAvatar() {
        if (globalJDA == null) return;
        loadAvatarState();
        if (AVATAR_OVERRIDE_FLAG.exists()) {
            manualOverrideActive = true;
            logger.info("Manual avatar override flag found at startup ({}) — auto-switching paused",
                    AVATAR_OVERRIDE_FLAG.getAbsolutePath());
        }
        updateBotAvatar();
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

    public static void setMentionPreference(final String readyCheckId, final boolean mentionPeople) {
        mentionPreferences.put(readyCheckId, mentionPeople);
    }

    public static boolean getMentionPreference(final String readyCheckId) {
        return mentionPreferences.getOrDefault(readyCheckId, true);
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
        readyCheck.getScheduledUsers().remove(userId);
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
        readyCheck.getScheduledUsers().remove(userId);
    }

    public static void ensureUserInReadyCheck(final String readyCheckId, final String userId) {
        final ReadyCheck readyCheck = activeReadyChecks.get(readyCheckId);
        if (readyCheck != null) {
            readyCheck.getTargetUsers().add(userId);
        }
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
        final long eightHoursAgo = System.currentTimeMillis() - EIGHT_HOURS_MS;

        return activeReadyChecks.values().stream()
                .filter(readyCheck -> readyCheck.getGuildId().equals(guildId))
                .filter(readyCheck -> readyCheck.getChannelId().equals(channelId))
                .filter(readyCheck -> readyCheck.getCreatedTime() >= eightHoursAgo)
                .filter(readyCheck -> readyCheck.getStatus() == ReadyCheckStatus.ACTIVE)
                .map(ReadyCheck::getId)
                .filter(ReadyCheckManager::isReadyCheckOngoing)
                .findFirst()
                .orElse(null);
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
        final long eightHoursAgo = System.currentTimeMillis() - EIGHT_HOURS_MS;

        return activeReadyChecks.values().stream()
                .filter(readyCheck -> readyCheck.getGuildId().equals(guildId))
                .filter(readyCheck -> readyCheck.getChannelId().equals(channelId))
                .filter(readyCheck -> readyCheck.getCreatedTime() >= eightHoursAgo)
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

        final String betterDescription = buildDescription(initiator, targetMembers, description);
        readyCheck.setDescription(betterDescription);

        final EmbedBuilder embed = ReadyCheckEmbedBuilder.buildReadyCheckEmbed(readyCheck, globalJDA, betterDescription);
        final List<Button> mainButtons = createMainButtons(readyCheckId);
        final List<Button> saveButton = createSaveButton(readyCheckId);
        final String mentions = ReadyCheckEmbedBuilder.createMentions(readyCheck, globalJDA, readyCheckId);

        channel.sendMessage(mentions)
                .setEmbeds(embed.build())
                .setComponents(ActionRow.of(mainButtons), ActionRow.of(saveButton))
                .queue(message -> {
                    readyCheck.setMessageId(message.getId());
                    SupabasePersistence.saveActiveReadyCheck(readyCheck);
                });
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

        final String betterDescription = buildDescription(initiator, targetMembers, description);
        readyCheck.setDescription(betterDescription);

        final EmbedBuilder embed = ReadyCheckEmbedBuilder.buildReadyCheckEmbed(readyCheck, jda, betterDescription);
        final List<Button> mainButtons = createMainButtons(readyCheckId);
        final List<Button> saveButton = createSaveButton(readyCheckId);
        final String mentions = ReadyCheckEmbedBuilder.createMentions(readyCheck, jda, readyCheckId);

        handleEventResponse(event, embed, mainButtons, saveButton, mentions, readyCheckId);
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

        readyCheck.setStatus(ReadyCheckStatus.COMPLETED);
        final Set<String> allUsers = getAllUsers(readyCheck);
        final List<String> readyUserNames = getReadyUserNames(readyCheck, allUsers, guild);
        final String readyUserMentions = createReadyUserMentions(readyCheck, allUsers, guild);

        replaceReadyCheckWithSummary(readyCheckId, jda, readyUserNames, readyUserMentions);
        final String idToDelete = readyCheckId;
        Thread.startVirtualThread(() -> SupabasePersistence.deleteActiveReadyCheck(idToDelete));
        activeReadyChecks.remove(readyCheckId);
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

        channel.sendMessage(mentions)
                .setEmbeds(embed.build())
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
            final boolean mentionPeople = getMentionPreference(readyCheckId);
            SupabasePersistence.saveReadyCheck(readyCheck, mentionPeople);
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
                check.getScheduledUsers().values().forEach(ScheduledUser::cancel);
                // Remove from Supabase
                try {
                    SupabasePersistence.deleteActiveReadyCheck(check.getId());
                } catch (final Exception e) {
                    logger.warn("Failed to delete ready check {} from Supabase on message delete: {}",
                        check.getId(), e.getMessage());
                }
                logger.info("Cleaned up ready check {} — trigger: message {} deleted",
                    check.getId(), messageId);
                return true;
            }
            return false;
        });
    }

    // Private helper methods
    private static void scheduleSpecialModeActivation() {
        if (globalJDA == null) {
            logger.warn("Cannot schedule special mode activation: JDA not initialized");
            return;
        }

        LocalDateTime now = LocalDateTime.now(SYSTEM_TIMEZONE);

        LocalTime currentTime = now.toLocalTime();
        boolean inWindow = currentTime.isAfter(SPECIAL_MODE_START) || currentTime.isBefore(SPECIAL_MODE_END);
        if (inWindow && !specialMode) {
            logger.info("Bot started during special mode window, activating immediately");
            setSpecialMode(true);
        }

        LocalDateTime nextActivation = calculateNextOccurrence(now, SPECIAL_MODE_START);
        long activationDelayMinutes = ChronoUnit.MINUTES.between(now, nextActivation);

        LocalDateTime nextDeactivation = calculateNextOccurrence(now, SPECIAL_MODE_END);
        if (nextDeactivation.isBefore(nextActivation)) {
            nextDeactivation = nextDeactivation.plusDays(1);
        }
        long deactivationDelayMinutes = ChronoUnit.MINUTES.between(now, nextDeactivation);

        logger.info("Scheduling special mode: activation in {} minutes ({}), deactivation in {} minutes ({})",
                activationDelayMinutes, nextActivation, deactivationDelayMinutes, nextDeactivation);

        ReadyCheckScheduler.getScheduler().schedule(() -> {
            logger.info("Activating special mode at 7pm");
            setSpecialMode(true);
            scheduleSpecialModeActivation();        }, activationDelayMinutes, TimeUnit.MINUTES);

        ReadyCheckScheduler.getScheduler().schedule(() -> {
            logger.info("Deactivating special mode at 4am");
            setSpecialMode(false);
        }, deactivationDelayMinutes, TimeUnit.MINUTES);
    }

    private static LocalDateTime calculateNextOccurrence(LocalDateTime now, LocalTime targetTime) {
        LocalDateTime target = LocalDateTime.of(now.toLocalDate(), targetTime);
        if (target.isBefore(now) || target.isEqual(now)) {
            target = target.plusDays(1);
        }
        return target;
    }

    private static ReadyCheckStyle getRandomStyle() {
        final List<ReadyCheckStyle> styles = specialMode ? SPECIAL_STYLES : NORMAL_STYLES;
        if (specialMode) {
            return styles.get(random.nextInt(styles.size()));
        } else {
            return styles.get(0);
        }
    }

    private static void scheduleRecovery() {
        ReadyCheckScheduler.getScheduler().schedule(() -> {
            if (globalJDA != null) {
                List<ReadyCheck> recoveredChecks = SupabasePersistence.loadActiveReadyChecks();
                int restored = 0;
                int pruned = 0;
                for (ReadyCheck check : recoveredChecks) {
                    verifyAndRecoverCheck(check);
                }
                logger.info("Started recovery verification for {} active ready checks from database", recoveredChecks.size());
            }
        }, 10, TimeUnit.SECONDS);
    }

    private static void verifyAndRecoverCheck(final ReadyCheck check) {
        final Guild guild = globalJDA.getGuildById(check.getGuildId());
        if (guild == null) {
            SupabasePersistence.deleteActiveReadyCheck(check.getId());
            return;
        }

        final TextChannel channel = guild.getTextChannelById(check.getChannelId());
        if (channel == null) {
            SupabasePersistence.deleteActiveReadyCheck(check.getId());
            return;
        }

        channel.retrieveMessageById(check.getMessageId()).queue(
                success -> {
                    check.setRecovered(true);
                    activeReadyChecks.put(check.getId(), check);
                    logger.debug("Successfully recovered and verified ready check {}", check.getId());
                },
                error -> {
                    logger.warn("Ready check {} message not found during recovery, deleting from database", check.getId());
                    SupabasePersistence.deleteActiveReadyCheck(check.getId());
                }
        );
    }

    public static void handleMessageDeletion(final String messageId) {
        activeReadyChecks.values().stream()
                .filter(check -> messageId.equals(check.getMessageId()))
                .findFirst()
                .ifPresent(check -> {
                    logger.info("Ready check message {} deleted, clearing check {}", messageId, check.getId());
                    check.getScheduledUsers().values().forEach(ScheduledUser::cancel);
                    activeReadyChecks.remove(check.getId());
                    SupabasePersistence.deleteActiveReadyCheck(check.getId());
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

    private static String buildDescription(final Member initiator, final List<Member> targetMembers, final String description) {
        if (specialMode && description.contains("ready check")) {
            final int totalUsers = targetMembers.size() + 1;
            return "**" + initiator.getEffectiveName() + "** s̶̰̈ṵ̵̇m̶̰̈m̵̰̈ö̶̰ṉ̵̊ḛ̸̈d̶̰̈ ̶̰̈ä̵̰ ̶̰̇d̵̰̈ä̶̰̇ṟ̵̊k̸̰̈ ̶̰̈r̵̰̈ḭ̸̈ṫ̶̰ṵ̵̇ä̶̰l̵̰̇ for " + totalUsers + " souls";
        }
        return description;
    }

    private static void handleEventResponse(final Object event, final EmbedBuilder embed, final List<Button> mainButtons,
                                            final List<Button> saveButton, final String mentions, final String readyCheckId) {
        switch (event) {
            case SlashCommandInteractionEvent slashEvent ->
                    handleSlashCommandResponse(slashEvent, embed, mainButtons, saveButton, mentions, readyCheckId);
            case StringSelectInteractionEvent selectEvent ->
                    handleSelectMenuResponse(selectEvent, embed, mainButtons, saveButton, mentions, readyCheckId);
            default -> logger.warn("Unknown event type for ready check response");
        }
    }

    private static void handleSlashCommandResponse(final SlashCommandInteractionEvent event, final EmbedBuilder embed,
                                                   final List<Button> mainButtons, final List<Button> saveButton,
                                                   final String mentions, final String readyCheckId) {
        event.reply(mentions)
                .setEmbeds(embed.build())
                .setComponents(ActionRow.of(mainButtons), ActionRow.of(saveButton))
                .queue(response -> response.retrieveOriginal().queue(message -> {
                    setReadyCheckMessageId(readyCheckId, message.getId());
                    ReadyCheck readyCheck = activeReadyChecks.get(readyCheckId);
                    if (readyCheck != null) {
                        SupabasePersistence.saveActiveReadyCheck(readyCheck);
                    }
                }));
    }

    private static void handleSelectMenuResponse(final StringSelectInteractionEvent event, final EmbedBuilder embed,
                                                 final List<Button> mainButtons, final List<Button> saveButton,
                                                 final String mentions, final String readyCheckId) {
        event.reply(mentions)
                .setEmbeds(embed.build())
                .setComponents(ActionRow.of(mainButtons), ActionRow.of(saveButton))
                .queue(response -> response.retrieveOriginal().queue(message -> {
                    setReadyCheckMessageId(readyCheckId, message.getId());
                    ReadyCheck readyCheck = activeReadyChecks.get(readyCheckId);
                    if (readyCheck != null) {
                        SupabasePersistence.saveActiveReadyCheck(readyCheck);
                    }
                }));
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

    private static void replaceReadyCheckWithSummary(final String readyCheckId, final JDA jda,
                                                     final List<String> readyUserNames, final String mentions) {
        final ReadyCheck readyCheck = activeReadyChecks.get(readyCheckId);
        if (readyCheck == null || readyCheck.getMessageId() == null) return;

        final Guild guild = jda.getGuildById(readyCheck.getGuildId());
        final TextChannel channel = getChannelFromGuild(guild, readyCheck.getChannelId());
        if (channel == null) return;

        final EmbedBuilder summaryEmbed = createSummaryEmbed(readyCheck, readyUserNames);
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

        final String title = specialMode ? "t̴̰̅ḣ̵̰ḛ̶̈ ̶̰̈r̵̰̈ḭ̸̈ṫ̶̰ṵ̵̇ä̶̰l̵̰̇ ̶̰̈ḭ̸̈ṡ̵̱̊ ̶̰̈c̵̰̈ö̶̰m̵̱̊p̸̰̈l̶̰̈ḛ̵̈ṫ̶̰ḛ̵̈" : "✅ Ready Check Complete";

        return new EmbedBuilder()
                .setTitle(title)
                .setDescription(readyCheck.getDescription() + "\n\n" + memberList)
                .setColor(specialMode ? Color.decode("#800080") : Color.GREEN)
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
        channel.sendMessage(mentions)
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
                .filter(userId -> !readyCheck.getPassedUsers().contains(userId))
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
        return List.of(Button.secondary("save_ready_" + readyCheckId, "💾"));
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
        private final long createdTime;
        private final ReadyCheckStyle style;
        private String messageId;
        private String completionMessageId;
        private ReadyCheckStatus status;
        private String description;
        private boolean recovered = false;

        public ReadyCheck(final String id, final String guildId, final String channelId, final String initiatorId,
                          final String roleId, final List<String> targetUserIds, final ReadyCheckStyle style) {
            this.id = id;
            this.guildId = guildId;
            this.channelId = channelId;
            this.initiatorId = initiatorId;
            this.roleId = roleId;
            this.targetUsers = new HashSet<>(targetUserIds);
            this.readyUsers = new HashSet<>();
            this.userTimers = new HashMap<>();
            this.passedUsers = new HashSet<>();
            this.maybeUsers = new HashSet<>();
            this.status = ReadyCheckStatus.ACTIVE;
            this.createdTime = System.currentTimeMillis();
            this.scheduledUsers = new HashMap<>();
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
        public String getDescription() { return description; }
        public boolean isRecovered() { return recovered; }
        public ReadyCheckStyle getStyle() { return style; }

        public void setMessageId(final String messageId) { this.messageId = messageId; }
        public void setCompletionMessageId(final String completionMessageId) { this.completionMessageId = completionMessageId; }
        public void setStatus(final ReadyCheckStatus status) { this.status = status; }
        public void setDescription(final String description) { this.description = description; }
        public void setRecovered(final boolean recovered) { this.recovered = recovered; }
    }

    public static final class SavedReadyCheck {
        private final String roleId;
        private final List<String> userIds;
        private final boolean userBased;
        private final boolean mentionPeople;

        public SavedReadyCheck(final String roleId, final boolean userBased, final boolean mentionPeople) {
            this.roleId = roleId;
            this.userIds = null;
            this.userBased = userBased;
            this.mentionPeople = mentionPeople;
        }

        public SavedReadyCheck(final List<String> userIds, final boolean userBased, final boolean mentionPeople) {
            this.roleId = null;
            this.userIds = userIds;
            this.userBased = userBased;
            this.mentionPeople = mentionPeople;
        }

        public String getRoleId() { return roleId; }
        public List<String> getUserIds() { return userIds; }
        public boolean isUserBased() { return userBased; }
        public boolean getMentionPeople() { return mentionPeople; }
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