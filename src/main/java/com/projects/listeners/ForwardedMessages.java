package com.projects.listeners;

import java.util.ArrayList;
import java.util.List;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.MessageReference;
import net.dv8tion.jda.api.entities.messages.MessageSnapshot;

/**
 * Reads Discord message forwards (message reference type {@code MESSAGE_FORWARD}, payload in the
 * {@code message_snapshots} field).
 *
 * <p>A forward arrives as a near-empty message: the forwarded text, embeds and attachments live in
 * the snapshots, not in {@code getContentRaw()}. Without this the bot saw an empty message and had
 * nothing to reason about, so forwarding something to it did nothing. Requested: add parsing and
 * handling for forwarded messages so the forwarded content becomes the subject of the ask, and so a
 * forward that is only an image still reaches the existing image-viewing path.
 */
final class ForwardedMessages {
  /** Same budget as a reply target - a forward IS the subject, so it gets real room. */
  private static final int FORWARD_CHARS = 1500;
  /** Recent-history lines are background only, so a forward there stays short. */
  private static final int SUMMARY_CHARS = 300;

  private ForwardedMessages() {}

  /** True if this message is a Discord forward (has snapshots, or a FORWARD message reference). */
  static boolean isForward(final Message message) {
    if (message == null) {
      return false;
    }
    final List<MessageSnapshot> snapshots = message.getMessageSnapshots();
    if (snapshots != null && !snapshots.isEmpty()) {
      return true;
    }
    final MessageReference ref = message.getMessageReference();
    return ref != null && ref.getType() == MessageReference.MessageReferenceType.FORWARD;
  }

  /** Snapshots of this message, never null. */
  private static List<MessageSnapshot> snapshots(final Message message) {
    if (message == null) {
      return List.of();
    }
    final List<MessageSnapshot> snapshots = message.getMessageSnapshots();
    return snapshots == null ? List.of() : snapshots;
  }

  /**
   * The forwarded content of one snapshot as plain text: its message text, then any embed
   * url/title/description, then each attachment as "[Attachment: name - url]" so the URL survives
   * into the prompt.
   */
  private static String snapshotText(final MessageSnapshot snap) {
    final StringBuilder sb = new StringBuilder();
    final String content = snap.getContentRaw();
    if (content != null && !content.isBlank()) {
      sb.append(content.trim());
    }
    final List<MessageEmbed> embeds = snap.getEmbeds();
    if (embeds != null) {
      for (final MessageEmbed embed : embeds) {
        final StringBuilder eb = new StringBuilder();
        if (embed.getTitle() != null && !embed.getTitle().isBlank()) {
          eb.append(embed.getTitle());
        }
        if (embed.getDescription() != null && !embed.getDescription().isBlank()) {
          eb.append(eb.length() > 0 ? " - " : "").append(embed.getDescription().trim());
        }
        if (embed.getUrl() != null && sb.indexOf(embed.getUrl()) < 0) {
          eb.append(eb.length() > 0 ? " " : "").append(embed.getUrl());
        }
        if (embed.getImage() != null && embed.getImage().getUrl() != null) {
          eb.append(eb.length() > 0 ? " " : "").append(embed.getImage().getUrl());
        }
        if (eb.length() > 0) {
          sb.append(sb.length() > 0 ? "\n" : "").append("[Embed: ").append(eb).append("]");
        }
      }
    }
    final List<Message.Attachment> attachments = snap.getAttachments();
    if (attachments != null) {
      for (final Message.Attachment att : attachments) {
        sb.append(sb.length() > 0 ? "\n" : "").append("[Attachment: ")
            .append(att.getFileName()).append(" - ").append(att.getUrl()).append("]");
      }
    }
    return sb.toString().trim();
  }

  /** Every snapshot's content, in order, one per line (numbered when there is more than one). */
  static String forwardedText(final Message message) {
    final List<MessageSnapshot> snapshots = snapshots(message);
    final List<String> parts = new ArrayList<>();
    for (final MessageSnapshot snap : snapshots) {
      final String text = snapshotText(snap);
      if (!text.isEmpty()) {
        parts.add(text);
      }
    }
    if (parts.isEmpty()) {
      return "";
    }
    if (parts.size() == 1) {
      return parts.get(0);
    }
    final StringBuilder sb = new StringBuilder();
    for (int i = 0; i < parts.size(); i++) {
      sb.append(i > 0 ? "\n" : "").append("(").append(i + 1).append(") ").append(parts.get(i));
    }
    return sb.toString();
  }

  /**
   * The labeled block injected ahead of the user's own text, mirroring the REPLY TARGET block: a
   * forward is pointed the same way a reply is - "@R thoughts?" on a forward means thoughts on the
   * forwarded thing, not on whatever the channel was last loud about. Empty string when the message
   * is not a forward or carries nothing extractable.
   */
  static String contextBlock(final Message message) {
    final String text = forwardedText(message);
    if (text.isEmpty()) {
      return "";
    }
    final String truncated =
        text.length() > FORWARD_CHARS ? text.substring(0, FORWARD_CHARS) + "..." : text;
    return "[FORWARDED MESSAGE - this is the subject of the message below. The user forwarded:\n\""
        + truncated + "\"\n"
        + "Answer about THIS. Whatever the message below asks applies to it, including when the "
        + "ask is implied (\"thoughts?\", \"is this real?\", \"do this\", or just an @). Do not "
        + "answer about a different link or topic from recent channel history.]\n";
  }

  /** Compact one-line form for background context (recent history, reply targets). */
  static String summary(final Message message) {
    final String text = forwardedText(message);
    if (text.isEmpty()) {
      return "";
    }
    final String flat = text.replace("\n", " ");
    return "[Forwarded: "
        + (flat.length() > SUMMARY_CHARS ? flat.substring(0, SUMMARY_CHARS) + "..." : flat) + "]";
  }

  /**
   * First image attachment across all snapshots, so a forward that is only a picture still feeds
   * the existing download-and-view path. Null when there is none.
   */
  static Message.Attachment firstImage(final Message message) {
    for (final MessageSnapshot snap : snapshots(message)) {
      final List<Message.Attachment> attachments = snap.getAttachments();
      if (attachments == null) {
        continue;
      }
      for (final Message.Attachment att : attachments) {
        if (MessageListener.isImageAttachment(att)) {
          return att;
        }
      }
    }
    return null;
  }
}
