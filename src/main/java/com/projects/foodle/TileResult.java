package com.projects.foodle;

public enum TileResult {
    CORRECT("🟩", "#538d4e"),
    PRESENT("🟨", "#b59f3b"),
    ABSENT("⬛", "#3a3a3c");

    private final String emoji;
    private final String cssColor;

    TileResult(final String emoji, final String cssColor) {
        this.emoji = emoji;
        this.cssColor = cssColor;
    }

    public String getEmoji() {
        return emoji;
    }

    public String getCssColor() {
        return cssColor;
    }
}
