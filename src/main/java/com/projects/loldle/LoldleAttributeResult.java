package com.projects.loldle;


public enum LoldleAttributeResult {
  CORRECT("✅"),
  PARTIAL("🟡"),
  WRONG("❌"),
  HIGHER("🔼"),
  LOWER("🔽");

  private final String emoji;

  LoldleAttributeResult(final String emoji) {
    this.emoji = emoji;
  }

  public String getEmoji() {
    return emoji;
  }
}
