package com.projects.ai;

import java.nio.charset.StandardCharsets;


public final class Steganography {

  private static final char BIT_ZERO = '\u200B';  private static final char BIT_ONE  = '\u200C';  private static final char SEPARATOR = '\u200D';
  private static final char MARKER_START = '\uFEFF';  private static final char MARKER_END   = '\u2060';
  private Steganography() {}

  
  public static String encode(final String carrier, final String secret) {
    if (carrier == null || carrier.isEmpty()) {
      throw new IllegalArgumentException("Carrier text cannot be empty");
    }
    if (secret == null || secret.isEmpty()) {
      throw new IllegalArgumentException("Secret message cannot be empty");
    }

    final byte[] secretBytes = secret.getBytes(StandardCharsets.UTF_8);
    final StringBuilder hidden = new StringBuilder();

    hidden.append(MARKER_START);
    for (int i = 0; i < secretBytes.length; i++) {
      if (i > 0) {
        hidden.append(SEPARATOR);
      }
      final int b = secretBytes[i] & 0xFF;
      for (int bit = 7; bit >= 0; bit--) {
        hidden.append(((b >> bit) & 1) == 1 ? BIT_ONE : BIT_ZERO);
      }
    }
    hidden.append(MARKER_END);

    return carrier + hidden;
  }

  
  public static String decode(final String text) {
    if (text == null || text.isEmpty()) {
      return null;
    }

    final int start = text.indexOf(MARKER_START);
    final int end   = text.indexOf(MARKER_END);

    if (start < 0 || end < 0 || end <= start) {
      return null;
    }

    final String payload = text.substring(start + 1, end);
    if (payload.isEmpty()) {
      return null;
    }

    try {
      final String[] byteStrings = splitBySeparator(payload);
      final byte[] decoded = new byte[byteStrings.length];

      for (int i = 0; i < byteStrings.length; i++) {
        final String byteStr = byteStrings[i];
        if (byteStr.length() != 8) {
          return null;        }
        int value = 0;
        for (int bit = 0; bit < 8; bit++) {
          final char c = byteStr.charAt(bit);
          if (c == BIT_ONE) {
            value = (value << 1) | 1;
          } else if (c == BIT_ZERO) {
            value = value << 1;
          } else {
            return null;          }
        }
        decoded[i] = (byte) value;
      }

      return new String(decoded, StandardCharsets.UTF_8);
    } catch (final Exception e) {
      return null;
    }
  }

  
  public static String visibleOnly(final String text) {
    if (text == null) return "";
    final int start = text.indexOf(MARKER_START);
    if (start < 0) return text;
    return text.substring(0, start);
  }

  
  public static boolean hasHidden(final String text) {
    return text != null && text.indexOf(MARKER_START) >= 0 && text.indexOf(MARKER_END) >= 0;
  }

  private static String[] splitBySeparator(final String payload) {
    final java.util.List<String> parts = new java.util.ArrayList<>();
    final StringBuilder current = new StringBuilder();
    for (final char c : payload.toCharArray()) {
      if (c == SEPARATOR) {
        parts.add(current.toString());
        current.setLength(0);
      } else {
        current.append(c);
      }
    }
    if (current.length() > 0) {
      parts.add(current.toString());
    }
    return parts.toArray(new String[0]);
  }
}
