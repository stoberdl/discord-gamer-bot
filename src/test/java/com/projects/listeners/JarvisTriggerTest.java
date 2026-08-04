package com.projects.listeners;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;


class JarvisTriggerTest {

  @Test
  @DisplayName("[text kept private]")
  void lowercaseTriggers() {
    assertEquals("send me dva", MessageListener.jarvisTriggerText("peerbot send me dva"));
  }

  @Test
  @DisplayName("Capitalized 'Peerbot ' triggers")
  void capitalizedTriggers() {
    assertEquals("how are you", MessageListener.jarvisTriggerText("Peerbot how are you"));
  }

  @Test
  @DisplayName("All-caps 'PEERBOT ' triggers")
  void allCapsTriggers() {
    assertEquals("check", MessageListener.jarvisTriggerText("PEERBOT check"));
  }

  @Test
  @DisplayName("[text kept private]")
  void trimsText() {
    assertEquals("send me dva", MessageListener.jarvisTriggerText("peerbot    send me dva   "));
  }

  @Test
  @DisplayName("[text kept private]")
  void bareWordNoTrigger() {
    assertNull(MessageListener.jarvisTriggerText("peerbot"));
  }

  @Test
  @DisplayName("[text kept private]")
  void embeddedWordNoTrigger() {
    assertNull(MessageListener.jarvisTriggerText("jarvistan is a place"));
  }

  @Test
  @DisplayName("Non-trigger message returns null")
  void unrelatedNoTrigger() {
    assertNull(MessageListener.jarvisTriggerText("hello there"));
  }

  @Test
  @DisplayName("Null content returns null")
  void nullSafe() {
    assertNull(MessageListener.jarvisTriggerText(null));
  }

  @Test
  @DisplayName("[text kept private]")
  void onlyWhitespaceAfter() {
    assertEquals("", MessageListener.jarvisTriggerText("peerbot    "));
  }
}
