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
 */
public final class DiscordLogAppender extends AppenderBase<ILoggingEvent> {

  private static final int CHUNK_SOFT_LIMIT = 1900;
  private static final long FLUSH_INTERVAL_MS = 2500;
  private static final int MAX_BUFFERED_LINES = 5000;
  private static final int MAX_CHUNKS_PER_FLUSH = 5;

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
        queue.pollFirst();      }
      queue.addLast(line);
    }
  }

  private static String format(final ILoggingEvent event) {
    final String loggerName = event.getLoggerName();
    final int dot = loggerName.lastIndexOf('.');
    final String shortName = dot >= 0 ? loggerName.substring(dot + 1) : loggerName;
    final StringBuilder sb = new StringBuilder();
    sb.append(TIME_FMT.format(Instant.ofEpochMilli(event.getTimeStamp())))
        .append(' ')
        .append(event.getLevel())
        .append(' ')
        .append(shortName)
        .append(" - ")
        .append(event.getFormattedMessage());
    final IThrowableProxy tp = event.getThrowableProxy();
    if (tp != null) {
      sb.append('\n').append(ThrowableProxyUtil.asString(tp));
    }
    return sb.toString().replace("```", "ʼʼʼ");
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
        channel.sendMessage("```\n" + chunk + "\n```").queue(null, error -> {});
      } catch (final RuntimeException ignored) {
        // Never let logging shipment break the app.
      }
    }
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
            break;          }
          queue.pollFirst();
          final String head = line.substring(0, CHUNK_SOFT_LIMIT);
          queue.addFirst(line.substring(CHUNK_SOFT_LIMIT));          return head;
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

  
  private static final class BotLogFilter extends Filter<ILoggingEvent> {
    @Override
    public FilterReply decide(final ILoggingEvent event) {
      final String name = event.getLoggerName();
      final boolean library =
          name.startsWith("net.dv8tion")
              || name.startsWith("okhttp3")
              || name.startsWith("club.minnced")
              || name.startsWith("io.netty");
      if (library) {
        return event.getLevel().isGreaterOrEqual(Level.WARN) ? FilterReply.NEUTRAL : FilterReply.DENY;
      }
      if (name.startsWith("com.projects")) {
        return FilterReply.NEUTRAL;
      }
      return event.getLevel().isGreaterOrEqual(Level.WARN) ? FilterReply.NEUTRAL : FilterReply.DENY;
    }
  }
}
