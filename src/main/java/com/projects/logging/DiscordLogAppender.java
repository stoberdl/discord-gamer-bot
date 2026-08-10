package com.projects.logging;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.AppenderBase;
import ch.qos.logback.core.filter.Filter;
import ch.qos.logback.core.spi.FilterReply;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Logback appender that mirrors the bot's logs to a Discord channel.
 *
 * <p>Lines are buffered and flushed on a fixed interval, combined into messages up to Discord's
 * 2000-char limit. JDA already self-throttles REST calls to Discord's rate limits, so we only need
 * to keep the message volume sane (one batched message per flush tick at most).
 *
 * <p>Events are buffered even before JDA is ready, so startup logs are captured; they are sent once
 * {@link #setJda(JDA)} is called. The console/journald appender is left untouched.
 *
 * <h2>Colour</h2>
 *
 * Chunks ship inside an {@code ansi} fence, which is the ONLY way Discord renders coloured text -
 * there is no colour in normal message markdown, and an embed gives you a stripe, not coloured
 * lines. Discord's ansi support is a small subset: foreground 30-37, background 40-47, bold and
 * underline, reset. No bright variants, no 256-colour, no truecolor - anything fancier renders as
 * literal escape text. <b>Desktop and web only</b>: the mobile clients show the raw escape codes.
 */
public final class DiscordLogAppender extends AppenderBase<ILoggingEvent> {

  private static final int CHUNK_SOFT_LIMIT = 1900;
  private static final long FLUSH_INTERVAL_MS = 2500;
  private static final int MAX_BUFFERED_LINES = 5000;
  private static final int MAX_CHUNKS_PER_FLUSH = 5;

  /**
   * ANSI introducer, written as an explicit unicode escape - a literal escape byte in source is
   * invisible and gets eaten by editors and patches.
   */
  private static final String ESC = "\u001B[";
  static final String RESET = ESC + "0m";
  private static final String GREY = ESC + "30m";
  private static final String RED = ESC + "1;31m";
  private static final String YELLOW = ESC + "33m";
  private static final String CYAN = ESC + "36m";
  /** Claude calls only - green is reserved for them so they pop out of a wall of INFO. */
  private static final String GREEN = ESC + "32m";
  private static final String GREEN_BOLD = ESC + "1;32m";

  private static final DateTimeFormatter TIME_FMT =
      DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.of("America/Chicago"));

  private static volatile DiscordLogAppender instance;

  private final Deque<String> queue = new ArrayDeque<>();
  private final String channelId;
  private final ScheduledExecutorService scheduler =
      Executors.newSingleThreadScheduledExecutor(
          r -> {
            final Thread t = new Thread(r, "discord-log-appender");
            t.setDaemon(true);
            return t;
          });

  private volatile JDA jda;

  private DiscordLogAppender(final String channelId) {
    this.channelId = channelId;
  }

  /** Installs the appender on the root logger so it buffers logs immediately. */
  public static synchronized void install(final String channelId) {
    if (instance != null) {
      return;
    }
    final LoggerContext ctx = (LoggerContext) LoggerFactory.getILoggerFactory();
    final DiscordLogAppender appender = new DiscordLogAppender(channelId);
    appender.setContext(ctx);
    appender.setName("DISCORD");
    appender.addFilter(new BotLogFilter());
    appender.start();
    appender.scheduler.scheduleWithFixedDelay(
        appender::flush, FLUSH_INTERVAL_MS, FLUSH_INTERVAL_MS, TimeUnit.MILLISECONDS);
    ctx.getLogger(Logger.ROOT_LOGGER_NAME).addAppender(appender);
    instance = appender;
  }

  /** Supplies the JDA instance; buffered logs start flowing to Discord after this is set. */
  public static void setJda(final JDA jda) {
    final DiscordLogAppender local = instance;
    if (local != null) {
      local.jda = jda;
    }
  }

  @Override
  protected void append(final ILoggingEvent event) {
    final String line = format(event);
    synchronized (queue) {
      while (queue.size() >= MAX_BUFFERED_LINES) {
        queue.pollFirst(); // drop oldest to bound memory if Discord is unreachable
      }
      queue.addLast(line);
    }
  }

  /**
   * The level's colour. INFO and DEBUG are deliberately plain grey: colour here means "look at
   * this", so it is spent on ERROR, WARN and Claude rather than on every line.
   *
   * <p>Package-private for tests.
   */
  static String colourFor(final Level level) {
    if (level == null) {
      return GREY;
    }
    if (level.isGreaterOrEqual(Level.ERROR)) {
      return RED;
    }
    if (level.isGreaterOrEqual(Level.WARN)) {
      return YELLOW;
    }
    return GREY;
  }

  /**
   * Whether a logger is a Claude call. Matches on the simple class name, so
   * {@code ClaudeCliRunner}, {@code ClaudeCallLog}, {@code ClaudeUsageMonitor} and
   * {@code ClaudeSessionLimitManager} all light up green without listing them one by one.
   *
   * <p>Package-private for tests.
   */
  static boolean isClaude(final String shortLoggerName) {
    return shortLoggerName != null && shortLoggerName.startsWith("Claude");
  }

  /**
   * Strips anything in a log message that would break out of the rendering: a fence ends the code
   * block, and a stray escape would let a logged string repaint every line after it (the message
   * text is not always ours - it can carry scraper output or an exception message).
   *
   * <p>Package-private for tests.
   */
  static String sanitize(final String text) {
    return text.replace("```", "\u02bc\u02bc\u02bc").replace("\u001B", "?");
  }

  private static String format(final ILoggingEvent event) {
    final String loggerName = event.getLoggerName();
    final int dot = loggerName.lastIndexOf('.');
    final String shortName = dot >= 0 ? loggerName.substring(dot + 1) : loggerName;
    final boolean claude = isClaude(shortName);
    final String levelColour = colourFor(event.getLevel());
    final StringBuilder sb = new StringBuilder();
    sb.append(GREY)
        .append(TIME_FMT.format(Instant.ofEpochMilli(event.getTimeStamp())))
        .append(RESET)
        .append(' ')
        .append(levelColour)
        .append(event.getLevel())
        .append(RESET)
        .append(' ')
        .append(claude ? GREEN_BOLD : CYAN)
        .append(shortName)
        .append(RESET)
        .append(" - ")
        .append(claude ? GREEN : "")
        .append(sanitize(event.getFormattedMessage()))
        .append(claude ? RESET : "");
    final IThrowableProxy tp = event.getThrowableProxy();
    if (tp != null) {
      // The whole trace in the level's colour - a stack trace is one unit, and it is
      // always the thing you are looking for when scrolling this channel.
      sb.append('\n')
          .append(levelColour)
          .append(sanitize(ThrowableProxyUtil.asString(tp)))
          .append(RESET);
    }
    return sb.toString();
  }

  /** Wraps a chunk in the ansi fence. Package-private for tests. */
  static String wrap(final String chunk) {
    return "```ansi\n" + chunk + "\n```";
  }

  private void flush() {
    final JDA local = jda;
    if (local == null) {
      return;
    }
    final TextChannel channel = local.getTextChannelById(channelId);
    if (channel == null) {
      return;
    }
    for (int i = 0; i < MAX_CHUNKS_PER_FLUSH; i++) {
      final String chunk = nextChunk();
      if (chunk == null) {
        break;
      }
      try {
        channel.sendMessage(wrap(chunk)).queue(null, error -> {});
      } catch (final RuntimeException ignored) {
        // Never let logging shipment break the app.
      }
    }
  }

  /**
   * Where an over-long line can be cut without slicing an escape sequence in half - half an escape
   * renders as literal junk like {@code [1;31} in the middle of a log line. Backs up to the start
   * of a trailing unterminated escape. Package-private for tests.
   */
  static int safeSplitIndex(final String line, final int limit) {
    final int esc = line.lastIndexOf('\u001B', limit - 1);
    if (esc >= 0 && line.indexOf('m', esc) >= limit) {
      return esc; // the sequence starting here does not finish before the cut
    }
    return limit;
  }

  /** Combines queued lines into a single chunk no larger than the soft limit. */
  private String nextChunk() {
    synchronized (queue) {
      if (queue.isEmpty()) {
        return null;
      }
      final StringBuilder sb = new StringBuilder();
      while (!queue.isEmpty()) {
        String line = queue.peekFirst();
        if (line.length() > CHUNK_SOFT_LIMIT) {
          if (sb.length() > 0) {
            break; // ship what we have; the long line goes next tick
          }
          queue.pollFirst();
          final int cut = safeSplitIndex(line, CHUNK_SOFT_LIMIT);
          final String head = line.substring(0, cut);
          queue.addFirst(line.substring(cut)); // requeue remainder
          // Close any colour the head was left in, so the fence never ends mid-sequence.
          return head + RESET;
        }
        if (sb.length() > 0 && sb.length() + 1 + line.length() > CHUNK_SOFT_LIMIT) {
          break;
        }
        if (sb.length() > 0) {
          sb.append('\n');
        }
        sb.append(queue.pollFirst());
      }
      return sb.length() > 0 ? sb.toString() : null;
    }
  }

  /**
   * Forwards the bot's own INFO and above, plus any WARN/ERROR from anywhere, while dropping the
   * JDA/OkHttp DEBUG firehose (which would flood the channel and risk a feedback loop, since every
   * Discord send is itself logged by JDA).
   *
   * <p>Our own DEBUG is dropped too. It used to ship, which is what made #logs unreadable: the
   * league poll alone logs "no new matches" at DEBUG every 5 minutes, 285 lines a day saying
   * nothing happened. The journal still has every one of them - this filter only decides what is
   * worth a Discord message.
   */
  private static final class BotLogFilter extends Filter<ILoggingEvent> {
    @Override
    public FilterReply decide(final ILoggingEvent event) {
      return mirrorDecision(event);
    }
  }

  /** The mirror's include/exclude rule. Package-private for tests. */
  static FilterReply mirrorDecision(final ILoggingEvent event) {
    final String name = event.getLoggerName();
    final boolean library =
        name.startsWith("net.dv8tion")
            || name.startsWith("okhttp3")
            || name.startsWith("club.minnced")
            || name.startsWith("io.netty");
    if (library) {
      return event.getLevel().isGreaterOrEqual(Level.WARN) ? FilterReply.NEUTRAL : FilterReply.DENY;
    }
    final Level floor = name.startsWith("com.projects") ? Level.INFO : Level.WARN;
    return event.getLevel().isGreaterOrEqual(floor) ? FilterReply.NEUTRAL : FilterReply.DENY;
  }
}
