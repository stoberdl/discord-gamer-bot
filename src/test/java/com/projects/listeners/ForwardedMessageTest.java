package com.projects.listeners;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.MessageReference;
import net.dv8tion.jda.api.entities.messages.MessageSnapshot;
import org.junit.jupiter.api.Test;

/**
 * Discord message forwards: the forwarded payload lives in message snapshots, not in the message
 * body, so the bot used to receive an empty message and had nothing to reason about.
 */
class ForwardedMessageTest {

  private static Message message(final List<MessageSnapshot> snapshots) {
    final Message msg = mock(Message.class);
    when(msg.getMessageSnapshots()).thenReturn(snapshots);
    return msg;
  }

  private static MessageSnapshot snapshot(final String content,
      final List<Message.Attachment> attachments, final List<MessageEmbed> embeds) {
    final MessageSnapshot snap = mock(MessageSnapshot.class);
    when(snap.getContentRaw()).thenReturn(content);
    when(snap.getAttachments()).thenReturn(attachments);
    when(snap.getEmbeds()).thenReturn(embeds);
    return snap;
  }

  private static Message.Attachment attachment(final String name, final String url,
      final String contentType) {
    final Message.Attachment att = mock(Message.Attachment.class);
    when(att.getFileName()).thenReturn(name);
    when(att.getUrl()).thenReturn(url);
    when(att.getContentType()).thenReturn(contentType);
    return att;
  }

  @Test
  void forwardedTextMessageBecomesLabeledBlock() {
    final Message msg = message(List.of(snapshot("the meta is cooked this patch", List.of(), List.of())));

    assertTrue(ForwardedMessages.isForward(msg));
    final String block = ForwardedMessages.contextBlock(msg);
    assertTrue(block.startsWith("[FORWARDED MESSAGE"), block);
    assertTrue(block.contains("the meta is cooked this patch"), block);
    assertTrue(block.contains("this is the subject of the message below"), block);
    assertTrue(ForwardedMessages.summary(msg).contains("the meta is cooked this patch"));
    assertNull(ForwardedMessages.firstImage(msg));
  }

  @Test
  void forwardedAttachmentOnlyMessageSurfacesUrlAndImage() {
    final Message.Attachment att =
        attachment("clip.png", "https://cdn.discordapp.com/a/clip.png", "image/png");
    final Message msg = message(List.of(snapshot("", List.of(att), List.of())));

    assertTrue(ForwardedMessages.isForward(msg));
    final String block = ForwardedMessages.contextBlock(msg);
    assertTrue(block.contains("clip.png"), block);
    assertTrue(block.contains("https://cdn.discordapp.com/a/clip.png"), block);
    // The image must reach the existing download/vision path.
    assertSame(att, ForwardedMessages.firstImage(msg));
  }

  @Test
  void normalMessageIsUntouched() {
    final Message msg = mock(Message.class);
    when(msg.getMessageSnapshots()).thenReturn(List.of());
    when(msg.getMessageReference()).thenReturn(null);

    assertFalse(ForwardedMessages.isForward(msg));
    assertEquals("", ForwardedMessages.contextBlock(msg));
    assertEquals("", ForwardedMessages.summary(msg));
    assertEquals("", ForwardedMessages.forwardedText(msg));
    assertNull(ForwardedMessages.firstImage(msg));
  }

  @Test
  void multipleSnapshotsAreAllIncludedInOrder() {
    final Message msg = message(List.of(
        snapshot("first forwarded thing", List.of(), List.of()),
        snapshot("second forwarded thing", List.of(), List.of())));

    final String text = ForwardedMessages.forwardedText(msg);
    assertTrue(text.contains("(1) first forwarded thing"), text);
    assertTrue(text.contains("(2) second forwarded thing"), text);
    assertTrue(text.indexOf("first") < text.indexOf("second"), text);
  }

  @Test
  void forwardedEmbedContentIsExtracted() {
    final MessageEmbed embed = mock(MessageEmbed.class);
    when(embed.getTitle()).thenReturn("Patch 14.5 notes");
    when(embed.getDescription()).thenReturn("everything got nerfed");
    when(embed.getUrl()).thenReturn("https://example.com/patch");
    when(embed.getImage()).thenReturn(null);
    final Message msg = message(List.of(snapshot("", List.of(), List.of(embed))));

    final String block = ForwardedMessages.contextBlock(msg);
    assertTrue(block.contains("Patch 14.5 notes"), block);
    assertTrue(block.contains("everything got nerfed"), block);
    assertTrue(block.contains("https://example.com/patch"), block);
  }

  @Test
  void forwardReferenceTypeIsDetectedWithoutSnapshots() {
    final MessageReference ref = mock(MessageReference.class);
    when(ref.getType()).thenReturn(MessageReference.MessageReferenceType.FORWARD);
    final Message msg = mock(Message.class);
    when(msg.getMessageSnapshots()).thenReturn(List.of());
    when(msg.getMessageReference()).thenReturn(ref);

    assertTrue(ForwardedMessages.isForward(msg));
    assertEquals("", ForwardedMessages.contextBlock(msg));
  }
}
