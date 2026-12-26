package com.projects.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.projects.botconfig.AppPaths;
import com.projects.util.AvatarUtil;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The avatar swap is rate-limit sensitive, so the tests that matter are about when it declines to
 * do anything. Nothing here touches Discord.
 */
// Needs the private personality and rule files, so it is skipped here.
@org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named = "PRIVATE_FILES", matches = "true")
class PersonaAvatarTest {

  private static final Path AVATARS = Paths.get(AppPaths.PROJECT_DIR, "personas", "avatars");

  /** Every living character needs a face, or it silently keeps whoever spoke last. */
  @Test
  void everyPersonaHasAnAvatarImage() {
    for (final String name : PersonaStore.installed()) {
      assertTrue(Files.exists(AVATARS.resolve(name + ".png")),
          "no avatar for persona " + name + " (run scripts/generate-persona-avatars.py)");
    }
  }

  /** Discord crops to a circle, so a non-square source would be cropped or squashed by Discord. */
  @Test
  void everyAvatarIsSquareAndWithinDiscordLimits() throws Exception {
    for (final String name : PersonaStore.installed()) {
      final File f = AVATARS.resolve(name + ".png").toFile();
      final BufferedImage img = ImageIO.read(f);
      assertNotNull(img, "unreadable avatar: " + name);
      assertEquals(img.getWidth(), img.getHeight(), name + " avatar is not square");
      assertTrue(img.getWidth() >= 128, name + " avatar is too small: " + img.getWidth());
      assertTrue(f.length() < 10 * 1024 * 1024, name + " avatar exceeds Discord's 10MB limit");
    }
  }

  /** The continuing-conversation case: same character every turn must never hit the API. */
  @Test
  void wearingTheSamePersonaIsANoOp() {
    PersonaAvatar.resetForTest("riddim", Instant.now());
    assertFalse(PersonaAvatar.wouldSwapForTest("riddim"));
    PersonaAvatar.applyAsync("riddim");
    assertEquals("riddim", PersonaAvatar.currentForTest());
  }

  
  @Test
  void aRewrittenFaceFileCountsAsAChange(@TempDir final Path tmp) throws Exception {
    final java.io.File f = tmp.resolve("x.png").toFile();
    java.nio.file.Files.writeString(f.toPath(), "x");
    final Instant written = Instant.ofEpochMilli(f.lastModified());
    assertTrue(PersonaAvatar.imageChangedSince(f, written.minus(1, ChronoUnit.HOURS)));
    assertFalse(PersonaAvatar.imageChangedSince(f, written.plus(1, ChronoUnit.SECONDS)));
    assertFalse(PersonaAvatar.imageChangedSince(null, Instant.EPOCH));
  }

  @Test
  void aDifferentPersonaSwapsOnceTheGapHasPassed() {
    PersonaAvatar.resetForTest("riddim", Instant.now().minus(3, ChronoUnit.HOURS));
    assertTrue(PersonaAvatar.wouldSwapForTest("doakes"));
  }

  /** Two chats rolling different characters minutes apart must not queue a burst of writes. */
  @Test
  void aRecentChangeBlocksTheNextSwap() {
    PersonaAvatar.resetForTest("riddim", Instant.now().minus(90, ChronoUnit.SECONDS));
    assertFalse(PersonaAvatar.wouldSwapForTest("doakes"),
        "swapped again inside the minimum gap");
  }

  /**
   * A swap blocked by the rate-limit floor is held, not dropped: when the window opens the bot ends
   * up wearing the character that was actually asked for.
   */
  @Test
  void aBlockedSwapIsQueuedInsteadOfDropped() {
    PersonaAvatar.resetForTest("riddim", Instant.now().minus(90, ChronoUnit.SECONDS));
    PersonaAvatar.applyAsync("doakes");
    assertEquals("doakes", PersonaAvatar.pendingForTest(), "blocked swap was thrown away");
    assertEquals("riddim", PersonaAvatar.currentForTest(), "avatar changed inside the gap");
  }

  /** Latest request wins: the queue holds one face, not a backlog of stale ones. */
  @Test
  void theQueueKeepsOnlyTheMostRecentRequest() {
    PersonaAvatar.resetForTest("riddim", Instant.now().minus(90, ChronoUnit.SECONDS));
    PersonaAvatar.applyAsync("doakes");
    PersonaAvatar.applyAsync("frieren");
    assertEquals("frieren", PersonaAvatar.pendingForTest());
  }

  /** Landing back on the face already up cancels anything queued behind it. */
  @Test
  void aRequestForTheCurrentFaceClearsTheQueue() {
    PersonaAvatar.resetForTest("riddim", Instant.now().minus(90, ChronoUnit.SECONDS));
    PersonaAvatar.applyAsync("doakes");
    PersonaAvatar.applyAsync("riddim");
    assertNull(PersonaAvatar.pendingForTest());
  }

  @Test
  void aPersonaWithNoImageIsSkippedRatherThanFailing() {
    PersonaAvatar.resetForTest("riddim", Instant.now().minus(3, ChronoUnit.HOURS));
    assertFalse(PersonaAvatar.wouldSwapForTest("no-such-persona"));
    PersonaAvatar.applyAsync("no-such-persona");
    assertEquals("riddim", PersonaAvatar.currentForTest());
    assertNull(PersonaAvatar.pendingForTest(), "a persona with no image must not be queued");
  }

  @Test
  void nullPersonaIsIgnored() {
    PersonaAvatar.resetForTest("riddim", Instant.now().minus(3, ChronoUnit.HOURS));
    PersonaAvatar.applyAsync(null);
    assertEquals("riddim", PersonaAvatar.currentForTest());
  }

  /**
   * The bug this replaced: a 16:9 source was scaled into a square box, squashing everything in it.
   * A wide image must be centre-cropped to square instead.
   */
  @Test
  void wideImagesAreCroppedToSquareNotSquashed(@TempDir final Path tmp) throws Exception {
    final BufferedImage wide = new BufferedImage(800, 200, BufferedImage.TYPE_INT_RGB);
    final File src = tmp.resolve("wide.png").toFile();
    ImageIO.write(wide, "png", src);

    final File out = AvatarUtil.resizeTo128(src);
    try {
      final BufferedImage result = ImageIO.read(out);
      assertEquals(result.getWidth(), result.getHeight(), "avatar output is not square");
    } finally {
      out.delete();
    }
  }

  @Test
  void tallImagesAreAlsoCroppedToSquare(@TempDir final Path tmp) throws Exception {
    final BufferedImage tall = new BufferedImage(200, 900, BufferedImage.TYPE_INT_RGB);
    final File src = tmp.resolve("tall.png").toFile();
    ImageIO.write(tall, "png", src);

    final File out = AvatarUtil.resizeTo128(src);
    try {
      final BufferedImage result = ImageIO.read(out);
      assertEquals(result.getWidth(), result.getHeight(), "avatar output is not square");
    } finally {
      out.delete();
    }
  }

  
  @org.junit.jupiter.api.Test
  void aHandSetPictureIsSavedForThePersona(@org.junit.jupiter.api.io.TempDir final java.nio.file.Path dir)
      throws Exception {
    final java.io.File pic = dir.resolve("new.png").toFile();
    javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(8, 8,
        java.awt.image.BufferedImage.TYPE_INT_RGB), "png", pic);
    final java.nio.file.Path state = java.nio.file.Paths.get(
        com.projects.botconfig.AppPaths.PROJECT_DIR, "data", "persona_avatar_state.json");
    final byte[] before = java.nio.file.Files.exists(state) ? java.nio.file.Files.readAllBytes(state) : null;
    try {
      org.junit.jupiter.api.Assertions.assertTrue(PersonaAvatar.adoptLive(pic, "riddim", dir));
      final java.io.File saved = dir.resolve("riddim.png").toFile();
      org.junit.jupiter.api.Assertions.assertTrue(saved.isFile());
      org.junit.jupiter.api.Assertions.assertEquals("riddim", PersonaAvatar.currentForTest());
      org.junit.jupiter.api.Assertions.assertTrue(PersonaAvatar.isLocked("riddim"), "1 AM may not replace it");
      org.junit.jupiter.api.Assertions.assertFalse(PersonaAvatar.isLocked("peon"));
      org.junit.jupiter.api.Assertions.assertTrue(
          java.nio.file.Files.readString(state).contains("\"locked\":[\"riddim\"]"), "survives a restart");
      org.junit.jupiter.api.Assertions.assertFalse(
          PersonaAvatar.imageChangedSince(saved, java.time.Instant.now().plusSeconds(1)));
      org.junit.jupiter.api.Assertions.assertFalse(PersonaAvatar.adoptLive(pic, null, dir));
    } finally {
      if (before == null) {
        java.nio.file.Files.deleteIfExists(state);
      } else {
        java.nio.file.Files.write(state, before);
      }
      PersonaAvatar.resetForTest(null, java.time.Instant.EPOCH);
    }
  }
}
