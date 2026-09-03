package com.projects.util;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Iterator;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.ImageOutputStream;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;


class AvatarUtilTest {

  /** Frame count of a gif, which is the whole point of the animated path. */
  private static int frameCount(final File gif) throws Exception {
    try (ImageInputStream in = ImageIO.createImageInputStream(gif)) {
      final Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
      final ImageReader reader = readers.next();
      try {
        reader.setInput(in);
        return reader.getNumImages(true);
      } finally {
        reader.dispose();
      }
    }
  }

  /** Writes a real multi-frame gif to disk: {@code frames} solid colours, {@code w} x {@code h}. */
  private static File animatedGif(final Path dir, final String name, final int w, final int h,
      final int frames) throws Exception {
    final File out = dir.resolve(name).toFile();
    final ImageWriter writer = ImageIO.getImageWritersByFormatName("gif").next();
    try (ImageOutputStream stream = ImageIO.createImageOutputStream(out)) {
      writer.setOutput(stream);
      writer.prepareWriteSequence(null);
      for (int i = 0; i < frames; i++) {
        final BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        final Graphics2D g = img.createGraphics();
        g.setColor(new Color(20 + i * 30, 90, 200 - i * 20));
        g.fillRect(0, 0, w, h);
        g.setColor(Color.WHITE);
        g.fillRect(i * 5, 0, 10, h); // something that actually moves between frames
        g.dispose();
        writer.writeToSequence(new javax.imageio.IIOImage(img, null, null), null);
      }
      writer.endWriteSequence();
    } finally {
      writer.dispose();
    }
    return out;
  }

  /** The animated path shells out to Pillow; without it there is nothing to assert here. */
  private static void requirePillow() {
    boolean ok = false;
    try {
      final Process p = new ProcessBuilder("python3", "-c", "import PIL")
          .redirectErrorStream(true).start();
      ok = p.waitFor() == 0;
    } catch (final Exception ignored) {
      ok = false;
    }
    Assumptions.assumeTrue(ok, "python3 + Pillow not available");
  }

  @Test
  void animatedGifStaysAnimatedWithEveryFramePreserved(@TempDir final Path tmp) throws Exception {
    requirePillow();
    final File src = animatedGif(tmp, "wide.gif", 120, 60, 6);

    final File out = AvatarUtil.prepareForAvatar(src);
    try {
      assertEquals(6, frameCount(out), "frames were dropped - the avatar is no longer animated");
      final BufferedImage first = ImageIO.read(out);
      assertEquals(first.getWidth(), first.getHeight(), "avatar output is not square");
    } finally {
      out.delete();
    }
  }

  /** Square and small already suits Discord, so the bytes must not be re-encoded at all. */
  @Test
  void squareGifUnderTheCapIsPassedThroughUntouched(@TempDir final Path tmp) throws Exception {
    requirePillow();
    final File src = animatedGif(tmp, "square.gif", 200, 200, 4);

    final File out = AvatarUtil.prepareForAvatar(src);
    try {
      assertArrayEquals(Files.readAllBytes(src.toPath()), Files.readAllBytes(out.toPath()),
          "a square gif under the cap should reach Discord byte-for-byte");
    } finally {
      out.delete();
    }
  }

  /** Non-gif input must behave exactly as before: centre-cropped square at the avatar size. */
  @Test
  void staticPngKeepsTheOldStillBehaviour(@TempDir final Path tmp) throws Exception {
    final BufferedImage wide = new BufferedImage(800, 200, BufferedImage.TYPE_INT_RGB);
    final File src = tmp.resolve("wide.png").toFile();
    ImageIO.write(wide, "png", src);

    final File out = AvatarUtil.prepareForAvatar(src);
    try {
      final BufferedImage result = ImageIO.read(out);
      assertEquals(256, result.getWidth());
      assertEquals(256, result.getHeight());
      assertEquals(1, frameCountOrOne(out));
      assertTrue(out.getName().endsWith(".jpg"), "stills should still be written as JPEG");
    } finally {
      out.delete();
    }
  }

  /** A single-frame gif is a still and must take the ordinary path, not the animated one. */
  @Test
  void singleFrameGifTakesTheStillPath(@TempDir final Path tmp) throws Exception {
    final File src = animatedGif(tmp, "one.gif", 300, 300, 1);

    final File out = AvatarUtil.prepareForAvatar(src);
    try {
      assertTrue(out.getName().endsWith(".jpg"), "one-frame gif should go through resizeTo128");
      final BufferedImage result = ImageIO.read(out);
      assertEquals(256, result.getWidth());
    } finally {
      out.delete();
    }
  }

  private static int frameCountOrOne(final File f) throws Exception {
    try {
      return frameCount(f);
    } catch (final Exception e) {
      return 1;
    }
  }
}
