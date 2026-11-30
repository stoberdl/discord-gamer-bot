package com.projects.ai;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

class DiscordBridgeLinkTest {

  @Test
  void parsesMessageLink() {
    assertArrayEquals(new String[] {"435952602316800024", "918290851430400019", "1576749603225600056"},
        DiscordBridge.parseMessageLink(
            "https://discord.com/channels/435952602316800024/918290851430400019/1576749603225600056"));
  }

  @Test
  void parsesPtbAndAngleBracketLink() {
    assertArrayEquals(new String[] {"1", "2", "3"},
        DiscordBridge.parseMessageLink("<https://ptb.discord.com/channels/1/2/3>"));
  }

  @Test
  void cdnUrlIsNotAMessageLink() {
    assertNull(DiscordBridge.parseMessageLink(
        "https://cdn.discordapp.com/attachments/918290851430400019/1570226621644800057/kino.png"));
    assertNull(DiscordBridge.parseMessageLink(null));
  }
}
