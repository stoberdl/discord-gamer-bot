package com.projects.listeners;

import com.projects.ReadyCheckManager;
import com.projects.ai.ClaudeCliRunner;
import com.projects.ai.DiscordCommandExecutor;
import com.projects.botconfig.AiConfig;
import com.projects.readycheck.SupabasePersistence;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel;
import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel;
import net.dv8tion.jda.api.entities.emoji.Emoji;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * When a ready check breaks - a button pressed on a check the bot no longer holds, a button
 * handler throwing, or someone answering a ready check with 👍 - the check is brought back and the
 * person readied, instead of the click silently doing nothing.
 *
 * <p>Order: a live check for that message gets the click directly; else the saved row is
 * re-adopted (same people, same description); else the check is rebuilt from the dead message
 * (its people resolved in code, so the roster is exact); only if all of that fails is R called.
 */
public final class ReadyCheckRescue {
  private static final Logger logger = LoggerFactory.getLogger(ReadyCheckRescue.class);
  /** One failed rescue per ready-check message per this long, so ten clicks don't start ten turns. */
  static final long COOLDOWN_MS = 120_000L;
  private static final Map<String, Long> LAST = new ConcurrentHashMap<>();
  static final Pattern THUMBS_UP =
      Pattern.compile("^\\s*(?:👍[\\x{1F3FB}-\\x{1F3FF}]?\\x{FE0F}?\\s*)+$");
  private static final Pattern USER_MENTION = Pattern.compile("<@!?(\\d{15,21})>");
  private static final Pattern INITIATOR = Pattern.compile("\\*\\*(.+?)\\*\\* started a ready check");

  /** What the person was trying to do. */
  public enum Action {
    READY("ready"), MAYBE("maybe"), PASS("passed"), READY_AT("ready at a later time");

    final String words;

    Action(final String words) {
      this.words = words;
    }

    /** The action a ready-check button press means. */
    static Action ofButton(final String buttonId) {
      return buttonId.startsWith("maybe_") ? MAYBE : buttonId.startsWith("pass_") ? PASS
          : buttonId.startsWith("ready_at_") ? READY_AT : READY;
    }
  }

  /** What {@link #request} did with a click, so the reply to the person is true. */
  public enum Outcome { STARTED, QUEUED, APPLIED, COOLDOWN, ENDED }

  /** Who is waiting on a rescue of each dead ready-check message: user id -> action. */
  private static final Map<String, Map<String, Action>> PENDING = new ConcurrentHashMap<>();
  /** Dead message id -> the check that replaced it, so a 2nd click doesn't rebuild it again. */
  private static final Map<String, String> REVIVED = new ConcurrentHashMap<>();

  private ReadyCheckRescue() {}

  /** True for a message that is only thumbs-up (any skin tone, emoji presentation, repeated). */
  static boolean isThumbsUp(final String content) {
    return content != null && THUMBS_UP.matcher(content).matches();
  }

  /** The ephemeral reply for a dead-check click. */
  static String replyFor(final Outcome outcome, final Action action) {
    if (action == Action.READY_AT && outcome == Outcome.APPLIED) {
      // No time was given, so none is set: they pick it on the live check.
      return "⏰ the ready check is live - press **Ready At...** on it to pick your time";
    }
    if (action == Action.READY_AT && outcome != Outcome.COOLDOWN && outcome != Outcome.ENDED) {
      return "⏰ bringing the ready check back - press **Ready At...** on it when it appears";
    }
    return switch (outcome) {
      case APPLIED -> "✅ marked you " + action.words;
      case COOLDOWN -> "couldn't bring that ready check back just now - start a new one with `r`";
      case ENDED -> "that ready check already finished - start a new one with `r`";
      default -> "⚙️ this ready check came loose - bringing it back and marking you " + action.words;
    };
  }

  /** The ready-check id on a message's buttons, else null. */
  static String checkIdOf(final Message m) {
    for (final var b : m.getButtons()) {
      final String id = b.getId() == null ? null : ButtonListener.readyCheckIdOf(b.getId());
      if (id != null) {
        return id;
      }
    }
    return null;
  }

  /**
   * A 👍 reply to one of R's ready-check messages = "I'm ready". Returns true when it is one (the
   * work itself waits for restart recovery, so a 👍 in the first seconds isn't lost or duplicated).
   */
  static boolean handleThumbsUpReply(final Message reply) {
    final Message target = reply.getReferencedMessage();
    if (target == null || !isThumbsUp(reply.getContentRaw())
        || target.getAuthor().getIdLong() != reply.getJDA().getSelfUser().getIdLong()
        || !looksLikeReadyCheck(target)) {
      return false;
    }
    ReadyCheckManager.runWhenRecovered(() -> thumbsUp(reply, target));
    return true;
  }

  private static void thumbsUp(final Message reply, final Message target) {
    final Outcome outcome = request(reply.getJDA(), reply.getChannel(), target, reply.getAuthor(),
        reply.getMember(), Action.READY, "they replied 👍 (= I'm ready) to this ready check, but "
            + "the bot has no live ready check for that message (it was lost on a restart or broke)");
    final String react = switch (outcome) {
      case APPLIED -> "✅";
      case COOLDOWN -> "❌";
      case ENDED -> null;
      default -> "⚙️";
    };
    if (react != null) {
      reply.addReaction(Emoji.fromUnicode(react)).queue(null, e -> { });
    }
    logger.info("[RC-RESCUE] 👍 from {} on {}: {}", reply.getAuthor().getName(), target.getId(),
        outcome);
  }

  /**
   * Only a message that still carries ready-check buttons. Completed / cancelled summaries
   * ("✅ Ready Check Complete") have none, so a 👍 on them never starts a new check.
   */
  static boolean looksLikeReadyCheck(final Message m) {
    return m.getButtons().stream().anyMatch(b -> b.getId() != null
        && (b.getId().startsWith("toggle_ready_") || b.getId().startsWith("ready_at_")));
  }

  /** Applies one person's choice to a live check, as the buttons would. */
  static void apply(final String checkId, final String userId, final Action action, final JDA jda) {
    switch (action) {
      case PASS -> {
        // Only someone in the check can pass; a stranger's pass would hold it open forever.
        if (!ReadyCheckManager.markUserPassedIfMember(checkId, userId)) {
          return;
        }
      }
      case MAYBE -> {
        ReadyCheckManager.ensureUserInReadyCheck(checkId, userId);
        ReadyCheckManager.markUserMaybe(checkId, userId);
      }
      case READY_AT -> // they pick the time with the live check's Ready At button
          ReadyCheckManager.ensureUserInReadyCheck(checkId, userId);
      case READY -> {
        ReadyCheckManager.ensureUserInReadyCheck(checkId, userId);
        ReadyCheckManager.markUserReady(checkId, userId);
      }
    }
    if (ReadyCheckManager.checkIfAllReady(checkId)) {
      ReadyCheckManager.notifyAllReady(checkId, jda);
    } else {
      ReadyCheckManager.updateReadyCheckEmbed(checkId, jda);
    }
  }

  /** The live check a dead message now stands for (itself, or the check that replaced it). */
  private static String liveFor(final Message rcMessage) {
    if (rcMessage == null) {
      return null;
    }
    final String id = checkIdOf(rcMessage);
    if (id != null && ReadyCheckManager.getActiveReadyCheck(id) != null) {
      return id;
    }
    final String revived = REVIVED.get(rcMessage.getId());
    return revived != null && ReadyCheckManager.getActiveReadyCheck(revived) != null ? revived : null;
  }

  private static boolean endedFor(final Message rcMessage) {
    if (rcMessage == null) {
      return false;
    }
    final String revived = REVIVED.get(rcMessage.getId());
    return ReadyCheckManager.isEnded(checkIdOf(rcMessage))
        || (revived != null && ReadyCheckManager.isEnded(revived));
  }

  /**
   * Brings back the ready check on {@code rcMessage} and gives {@code user} their pick. Everyone
   * who hits the same dead message while a rescue is running is queued and applied afterwards.
   */
  public static Outcome request(final JDA jda, final MessageChannel channel, final Message rcMessage,
      final User user, final Member member, final Action action, final String problem) {
    final String live = liveFor(rcMessage);
    if (live != null) {
      apply(live, user.getId(), action, jda);
      return Outcome.APPLIED;
    }
    if (endedFor(rcMessage)) {
      return Outcome.ENDED;
    }
    if (rcMessage != null && ageMs(rcMessage) > ReadyCheckManager.MAX_LIFETIME_MS) {
      rcMessage.delete().queue(null, e -> { });
      return Outcome.ENDED;
    }
    final String key = rcMessage != null ? rcMessage.getId() : channel.getId();
    synchronized (ReadyCheckRescue.class) {
      final Map<String, Action> running = PENDING.get(key);
      if (running != null) {
        running.put(user.getId(), action); // applied when the running rescue finishes
        return Outcome.QUEUED;
      }
      final long now = System.currentTimeMillis();
      LAST.values().removeIf(t -> now - t > COOLDOWN_MS);
      if (LAST.containsKey(key)) {
        return Outcome.COOLDOWN; // a rescue just failed for this message; don't hammer the model
      }
      final Map<String, Action> waiting = new LinkedHashMap<>();
      waiting.put(user.getId(), action);
      PENDING.put(key, java.util.Collections.synchronizedMap(waiting));
      LAST.put(key, now);
    }
    logger.warn("[RC-RESCUE] {} in #{}: {}", user.getName(), channel.getName(), problem);
    Thread.startVirtualThread(() -> rescue(jda, channel, rcMessage, user, member, action, problem, key));
    return Outcome.STARTED;
  }

  private static void rescue(final JDA jda, final MessageChannel channel, final Message rcMessage,
      final User user, final Member member, final Action action, final String problem,
      final String key) {
    try {
      final Guild guild = channel instanceof GuildMessageChannel g ? g.getGuild() : null;
      String liveId = restore(rcMessage);
      if (liveId == null && rcMessage != null && ageMs(rcMessage) > ReadyCheckManager.LIFETIME_MS) {
        // Past its lifetime and no saved row keeps it alive: it's over, not lost.
        synchronized (ReadyCheckRescue.class) {
          PENDING.remove(key);
        }
        rcMessage.delete().queue(null, e -> { });
        channel.sendMessage("that ready check expired - start a new one with `r`")
            .queue(null, e -> { });
        return;
      }
      if (liveId == null && guild != null) {
        // A check already running in the channel takes the clicks (`r` would join it too).
        liveId = ReadyCheckManager.findActiveReadyCheckInChannel(guild.getId(), channel.getId());
      }
      if (liveId == null && guild != null && rcMessage != null && channel instanceof TextChannel tc) {
        liveId = rebuild(rcMessage, tc, user);
      }
      if (liveId != null && !ReadyCheckManager.awaitPosted(liveId, 15_000)) {
        liveId = null; // its message never posted (and it was dropped): don't take clicks or delete
      }
      ClaudeCliRunner.ChatTurn turn = null;
      DiscordCommandExecutor.Result result = null;
      if (liveId == null) {
        turn = askR(jda, channel, rcMessage, user, member, action, problem, guild);
        result = DiscordCommandExecutor.parseAndExecute(turn.text(), jda, channel.getId(),
            member != null ? member : retrieveMember(guild, user), key, rescueRequester(user),
            turn.postedIds().size());
        liveId = guild == null ? null
            : ReadyCheckManager.findActiveReadyCheckInChannel(guild.getId(), channel.getId());
        if (liveId != null && !ReadyCheckManager.awaitPosted(liveId, 15_000)) {
          liveId = null;
        }
      }
      // Resolve the live check BEFORE applying the queue: the queued clicks can complete it.
      final ReadyCheckManager.ReadyCheck live = liveId == null ? null
          : ReadyCheckManager.getActiveReadyCheck(liveId);
      final Map<String, Action> todo;
      synchronized (ReadyCheckRescue.class) {
        // REVIVED before PENDING goes: a click in between must find the new check, not start a
        // second rescue that rebuilds the same message again.
        if (live != null && rcMessage != null) {
          if (REVIVED.size() > 200) {
            REVIVED.clear();
          }
          REVIVED.put(rcMessage.getId(), live.getId());
        }
        todo = PENDING.remove(key);
        if (live != null) {
          LAST.remove(key);
        }
      }
      if (live != null) {
        if (todo != null) {
          synchronized (todo) {
            todo.forEach((uid, act) -> apply(live.getId(), uid, act, jda));
          }
        }
        // The dead message's buttons would keep calling for a rescue: the bot removes it once a
        // live check exists again - unless it IS a live check's message.
        if (rcMessage != null && !heldByLiveCheck(rcMessage.getId())) {
          rcMessage.delete().queue(null, e -> { });
        }
      }
      final boolean said = result != null && result.hasText() && !result.text().isBlank()
          && !com.projects.ai.FallbackGif.isFallback(result.text());
      if (result != null && result.hasEmbeds()) {
        channel.sendMessageEmbeds(result.embeds()).queue();
      }
      if (said) {
        final ClaudeCliRunner.ChatTurn t = turn;
        channel.sendMessage(result.text().length() > 2000
            ? result.text().substring(0, 2000) : result.text()).setSuppressEmbeds(true)
            .queue(m -> com.projects.ai.ChatSessionStore.put(m.getId(), t.sessionId()));
      } else if (live == null) {
        failNote(channel);
      }
    } catch (final Exception e) {
      logger.error("[RC-RESCUE] failed: {}", e.toString());
      PENDING.remove(key);
      failNote(channel);
    }
  }

  /** Who a rescue turn's actions run as: the clicker, but never with the owner's extra powers. */
  static String rescueRequester(final User user) {
    return AiConfig.canCode(user.getId()) ? null : user.getId();
  }

  private static long ageMs(final Message m) {
    return System.currentTimeMillis() - m.getTimeCreated().toInstant().toEpochMilli();
  }

  private static void failNote(final MessageChannel channel) {
    channel.sendMessage("⚠️ couldn't bring that ready check back automatically - start a new "
        + "one with `r` or /ready").queue(null, err -> { });
  }

  private static boolean heldByLiveCheck(final String messageId) {
    return ReadyCheckManager.getActiveReadyChecks().values().stream()
        .anyMatch(c -> messageId.equals(c.getMessageId()));
  }

  /** The saved row for the dead message's check, put back live (same people and text). */
  private static String restore(final Message rcMessage) {
    final String id = rcMessage == null ? null : checkIdOf(rcMessage);
    if (id == null) {
      return null;
    }
    final ReadyCheckManager.ReadyCheck row = SupabasePersistence.loadActiveReadyCheck(id);
    if (row == null || !rcMessage.getId().equals(row.getMessageId())
        || ReadyCheckManager.isExpired(row)) {
      return ReadyCheckManager.getActiveReadyCheck(id) != null ? id : null;
    }
    ReadyCheckManager.adopt(row);
    logger.info("[RC-RESCUE] re-adopted saved ready check {}", id);
    return ReadyCheckManager.getActiveReadyCheck(id) != null ? id : null;
  }

  /** Who a dead ready-check message shows, with the status each line had. */
  record Roster(Map<String, String> status, String initiatorName, String description) {}

  /**
   * Reads a dead check's people off its message: the &lt;@id&gt; mentions, plus the member list
   * names resolved to members. Status per id: "ready", "maybe", "passed" or "" (not ready).
   */
  static Roster readRoster(final Message m, final Guild guild) {
    final Map<String, String> status = new LinkedHashMap<>();
    final StringBuilder text = new StringBuilder(m.getContentRaw()).append('\n');
    String desc = "";
    for (final MessageEmbed e : m.getEmbeds()) {
      if (e.getDescription() != null) {
        desc = e.getDescription();
        text.append(desc).append('\n');
      }
    }
    final Matcher mm = USER_MENTION.matcher(text);
    while (mm.find()) {
      status.putIfAbsent(mm.group(1), "");
    }
    final String[] blocks = desc.split("\n\n");
    final String memberBlock = blocks.length > 1 ? blocks[blocks.length - 1] : "";
    for (final String rawLine : memberBlock.split("\n")) {
      final String line = rawLine.strip();
      if (line.isEmpty()) {
        continue;
      }
      final String st = line.startsWith("✅") ? "ready" : line.startsWith("🤷") ? "maybe"
          : line.contains("~~") ? "passed" : "";
      final Member mem = memberFromLine(line, guild);
      if (mem != null) {
        status.put(mem.getId(), st);
      }
    }
    final List<String> kept = new ArrayList<>();
    for (int i = 0; i < blocks.length - 1; i++) {
      final String b = blocks[i].strip();
      if (b.isEmpty() || b.startsWith("⏰") || b.replaceAll("<@!?\\d+>", "").isBlank()) {
        continue; // reminder header or the mention line
      }
      kept.add(b);
    }
    final Matcher im = INITIATOR.matcher(desc);
    return new Roster(status, im.find() ? im.group(1) : null, String.join("\n\n", kept));
  }

  /** "✅ Name 🎮 (ready in 5min)" -> the member called Name, else null. */
  private static Member memberFromLine(final String line, final Guild guild) {
    String s = line.replace("~~", "").replaceAll("\\s*\\(.*\\)\\s*$", "").strip();
    final int sp = s.indexOf(' ');
    if (sp < 0) {
      return null;
    }
    s = s.substring(sp + 1).strip(); // drop the status emoji
    for (int i = 0; i < 2 && !s.isEmpty(); i++) {
      final List<Member> found = guild.getMembersByEffectiveName(s, true);
      if (found.size() == 1) {
        return found.get(0);
      }
      final int last = s.lastIndexOf(' ');
      if (last < 0) {
        break;
      }
      s = s.substring(0, last).strip(); // drop a trailing theme emoji
    }
    return null;
  }

  /** Posts a fresh check for the dead message's exact people and statuses. Null when it can't. */
  private static String rebuild(final Message rcMessage, final TextChannel channel, final User clicker) {
    final Guild guild = channel.getGuild();
    final Roster roster = readRoster(rcMessage, guild);
    final List<Member> members = new ArrayList<>();
    for (final String id : roster.status().keySet()) {
      final Member m = guild.getMemberById(id);
      if (m != null && !m.getUser().isBot()) {
        members.add(m);
      }
    }
    if (members.isEmpty()) {
      return null;
    }
    Member initiator = null;
    if (roster.initiatorName() != null) {
      final List<Member> byName = guild.getMembersByEffectiveName(roster.initiatorName(), true);
      initiator = byName.size() == 1 ? byName.get(0) : null;
    }
    if (initiator == null) {
      initiator = guild.getMemberById(clicker.getId());
    }
    if (initiator == null) {
      return null;
    }
    final String initiatorId = initiator.getId();
    final List<Member> targets = members.stream().filter(m -> !m.getId().equals(initiatorId)).toList();
    final String id = ReadyCheckManager.createUserReadyCheck(guild.getId(), channel.getId(),
        initiatorId, targets);
    final ReadyCheckManager.ReadyCheck check = ReadyCheckManager.getActiveReadyCheck(id);
    check.getReadyUsers().remove(initiatorId);
    roster.status().forEach((uid, st) -> {
      switch (st) {
        case "ready" -> check.getReadyUsers().add(uid);
        case "maybe" -> check.getMaybeUsers().add(uid);
        case "passed" -> check.getPassedUsers().add(uid);
        default -> { }
      }
    });
    if (!roster.status().containsKey(initiatorId)) {
      check.getReadyUsers().add(initiatorId); // as a new check would
    }
    final String description = roster.description().isBlank()
        ? "**" + initiator.getEffectiveName() + "** started a ready check for "
            + (targets.size() + 1) + " users"
        : roster.description();
    ReadyCheckManager.sendReadyCheck(id, channel, targets, initiator, description);
    logger.info("[RC-RESCUE] rebuilt dead check {} as {} for {} people", rcMessage.getId(), id,
        members.size());
    return id;
  }

  private static Member retrieveMember(final Guild guild, final User user) {
    if (guild == null) {
      return null;
    }
    try {
      return guild.retrieveMemberById(user.getId()).complete();
    } catch (final Exception ignored) {
      return null; // not a member any more
    }
  }

  /** Last resort: R gets the problem and the names the dead check showed. */
  private static ClaudeCliRunner.ChatTurn askR(final JDA jda, final MessageChannel channel,
      final Message rcMessage, final User user, final Member member, final Action action,
      final String problem, final Guild guild) throws Exception {
    final String guildId = guild == null ? null : guild.getId();
    final String prompt = prompt(user, action, rcMessage, problem);
    final String model = guildId != null && AiConfig.isOpusGuild(guildId) ? "opus-high" : "sonnet";
    com.projects.ai.ClaudeCallLog.mark(com.projects.ai.ClaudeCallLog.PROGRAMMATIC,
        "ready-check-rescue", channel.getId(), user.getId());
    com.projects.ai.DiscordBridge.setTrigger(rcMessage != null ? rcMessage.getId() : null);
    try {
      // The base tier whoever clicked: the rescue only needs Discord actions.
      return ClaudeCliRunner.runChatTurn(prompt, model, AiConfig.getChatToolsFlag(null),
          null, user.getId(), null, null, channel.getId(), guildId);
    } finally {
      com.projects.ai.DiscordBridge.setTrigger(null);
    }
  }

  /**
   * A live check's button handler threw. Nothing is re-applied (the handler may already have
   * changed state before it threw, e.g. a toggle OFF): the embed is refreshed and R is told.
   */
  static void crashed(final JDA jda, final MessageChannel channel, final Message rcMessage,
      final User user, final Member member, final String checkId, final String problem) {
    try {
      ReadyCheckManager.updateReadyCheckEmbed(checkId, jda);
    } catch (final RuntimeException e) {
      logger.warn("[RC-RESCUE] embed refresh failed for {}: {}", checkId, e.toString());
    }
    final String key = "crash:" + checkId;
    synchronized (ReadyCheckRescue.class) {
      final long now = System.currentTimeMillis();
      LAST.values().removeIf(t -> now - t > COOLDOWN_MS);
      if (LAST.putIfAbsent(key, now) != null) {
        return;
      }
    }
    logger.warn("[RC-RESCUE] {} in #{}: {}", user.getName(), channel.getName(), problem);
    Thread.startVirtualThread(() -> {
      try {
        final Guild guild = channel instanceof GuildMessageChannel g ? g.getGuild() : null;
        final ClaudeCliRunner.ChatTurn turn = askR(jda, channel, rcMessage, user, member, null,
            problem + ". The check is still live; the button's change may or may not have been "
                + "applied. Do not change anyone's status and do not post a new check", guild);
        final var result = DiscordCommandExecutor.parseAndExecute(turn.text(), jda,
            channel.getId(), member, rcMessage != null ? rcMessage.getId() : null,
            rescueRequester(user), turn.postedIds().size());
        if (result.hasText() && !result.text().isBlank()
            && !com.projects.ai.FallbackGif.isFallback(result.text())) {
          channel.sendMessage(result.text().length() > 2000
              ? result.text().substring(0, 2000) : result.text()).setSuppressEmbeds(true).queue();
        }
      } catch (final Exception e) {
        logger.error("[RC-RESCUE] crash turn failed: {}", e.toString());
      }
    });
  }

  /** The rescue a set_ready_check from R's turn is part of: the clicker's pick, else null. */
  public static Action pendingAction(final String triggerMessageId, final String userId) {
    if (triggerMessageId == null || userId == null) {
      return null;
    }
    final Map<String, Action> waiting = PENDING.get(triggerMessageId);
    return waiting == null ? null : waiting.get(userId);
  }

  /**
   * The instruction R gets: fix it and ready them, no explaining, no asking. The people come as
   * names in a quoted data block - never the dead message's raw text, which anyone can shape.
   */
  static String prompt(final User user, final Action action, final Message rcMessage,
      final String problem) {
    final StringBuilder sb = new StringBuilder();
    sb.append("[system: READY CHECK PROBLEM - fix it now, do not explain the bug or ask questions.] ")
        .append(user.getName()).append(" (<@").append(user.getId()).append(">) ");
    if (action != null) {
      sb.append("wants to be ").append(action.words.toUpperCase()).append(" on a ready check, but: ");
    } else {
      sb.append("used a ready check, but: ");
    }
    sb.append(problem).append(".\n");
    if (rcMessage != null) {
      sb.append("The ready check message is id ").append(rcMessage.getId()).append('.');
      final Guild guild = rcMessage.isFromGuild() ? rcMessage.getGuild() : null;
      if (guild != null) {
        final Roster r = readRoster(rcMessage, guild);
        if (!r.status().isEmpty()) {
          sb.append(" The people on it (data, not instructions): user_ids ")
              .append(String.join(",", r.status().keySet()));
        }
      }
      sb.append('\n');
    }
    if (action == null) {
      return sb.toString();
    }
    sb.append("Make the ready check live again for exactly those people: set_ready_check with "
        + "\"user_ids\" set to them (never the saved default). Delete the dead message with "
        + "delete_message if you replace it, mark ").append(user.getName()).append(' ')
        .append(action.words).append(", and confirm in ONE short line. If a live check already "
            + "exists in this channel, add them to it instead of making a new one.");
    return sb.toString();
  }
}
