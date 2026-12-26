package com.projects.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;


class PersonaRefineTest {

  @TempDir
  Path tmp;

  private static final String GOOD = "# Doakes\n\n## Voice\nUnder information load he barks.\n"
      + "## Typing\nfull stops.\n## Sample lines\n> Get out.\n## Scenes\n> scene\n";

  @Test
  void avatarsAreCroppedSquareKeepingTheFaceHigh() {
    final java.awt.image.BufferedImage tall =
        new java.awt.image.BufferedImage(270, 340, java.awt.image.BufferedImage.TYPE_INT_RGB);
    tall.setRGB(135, 170, 0xFF0000);
    final java.awt.image.BufferedImage sq = PersonaRefine.squareCrop(tall);
    assertEquals(270, sq.getWidth());
    assertEquals(270, sq.getHeight());
    assertEquals(0xFF0000, sq.getRGB(135, 170 - 70 / 6) & 0xFFFFFF);
  }

  @Test
  void acceptsAValidRefinement() {
    assertNull(PersonaRefine.validate(GOOD, GOOD.replace("Get out.", "Out of my scene.")));
  }

  @Test
  void rejectsBrokenRefinements() {
    assertNotNull(PersonaRefine.validate(GOOD, GOOD.replace("## Scenes", "## Stuff")));
    assertNotNull(PersonaRefine.validate(GOOD, GOOD.replace("# Doakes", "Doakes")));
    assertNotNull(PersonaRefine.validate(GOOD, GOOD.replace("Get out.", "Get out — now.")));
    assertNotNull(PersonaRefine.validate(GOOD, GOOD + "x".repeat(GOOD.length())));
    assertNotNull(PersonaRefine.validate(GOOD, GOOD.substring(0, GOOD.length() / 2)));
  }

  /** 9 KB to 45 KB in two months happened 5% a night, inside the old "30% per night" check. */
  @Test
  void sizeCapIsAbsoluteAndOversizedFilesMayOnlyShrink() {
    final String big = GOOD + "x".repeat(PersonaRefine.MAX_CHARS - GOOD.length());
    assertNull(PersonaRefine.validate(big, big.replaceFirst("xx", "yy")));
    assertNotNull(PersonaRefine.validate(big, big + "x"));
    final String huge = GOOD + "x".repeat(45_000);
    assertNotNull(PersonaRefine.validate(huge, huge));
    assertNotNull(PersonaRefine.validate(huge, huge + "x"));
    assertNull(PersonaRefine.validate(huge, big));
    assertNotNull(PersonaRefine.validate(huge, huge.substring(1)), "one character less is not shrinking");
    assertNotNull(PersonaRefine.validate(huge, GOOD));
  }

  @Test
  void auditNotesStayOutOfThePersona() {
    assertNotNull(PersonaRefine.validate(GOOD, GOOD + "poke is worn, 39 in the logs\n"));
    assertNotNull(PersonaRefine.validate(GOOD, GOOD + "SEE? opened 4 of 28 on 11-09\n"));
    assertNull(PersonaRefine.validate(GOOD, GOOD + "went 2-14 again\n"));
  }

  @Test
  void journalKeepsOnlyTheLastNights() {
    final StringBuilder j = new StringBuilder();
    for (int d = 10; d < 22; d++) {
      j.append("## 2026-12-").append(d).append("\n\nchanged ## things\n\n");
    }
    final String kept = PersonaRefine.lastNights(j.toString(), 7);
    assertTrue(kept.startsWith("## 2026-12-15"));
    assertTrue(kept.contains("## 2026-12-21"));
    assertEquals("", PersonaRefine.lastNights("", 7));
  }

  @Test
  void onlyTrustsImagesInsideItsOwnTempDir() throws Exception {
    final Path img = Files.writeString(tmp.resolve("face.png"), "x");
    assertEquals(img.toAbsolutePath().normalize(),
        PersonaRefine.imagePath("found it\nIMAGE: " + img + "\n", tmp));
    assertNull(PersonaRefine.imagePath("NONE", tmp));
    assertNull(PersonaRefine.imagePath("IMAGE: " + tmp.resolve("missing.png"), tmp));
    assertNull(PersonaRefine.imagePath("IMAGE: /etc/passwd", tmp));
    assertNull(PersonaRefine.imagePath(null, tmp));
  }

  @Test
  void promptsAimAtTheWholeHistoryAndTheRightFiles() {
    final String p = PersonaRefine.refinePrompt("doakes");
    assertTrue(p.contains("personas/doakes.md"));
    assertTrue(p.contains("logs/conversations/*.md"));
    assertTrue(p.contains("personas/README.md"));
    assertTrue(p.contains("give him back his real fuse"));
    assertTrue(p.contains("at or under 8000 characters"));
    assertTrue(p.contains("Never add anything about refusing"));
    assertFalse(p.contains("—"));
    assertTrue(PersonaRefine.avatarPrompt("doakes", tmp).contains(tmp.toAbsolutePath().toString()));
  }
}
