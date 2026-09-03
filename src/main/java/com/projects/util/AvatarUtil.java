package com.projects.util;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.InputStream;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;

/**
 * Prepares an image for use as the bot's Discord avatar.
 *
 * <p>Discord wants a square and displays it inside a circle. A non-square source therefore has to
 * be <em>cropped</em> to square, never scaled to square: scaling a 16:9 screenshot into a square
 * box squashes every face in it, which is what this used to do.
 *
 */
public final class AvatarUtil {
  /** Output edge length. Discord accepts up to 1024; 256 is sharp on retina and stays small. */
  private static final int AVATAR_SIZE = 256;

  /** Pillow does the gif work - see the script header for why it isn't done in ImageIO. */
  private static final String GIF_SCRIPT = "scripts/prep_avatar_gif.py";

  private AvatarUtil() {}

  /**
   * The file to hand to {@code Icon.from}. An animated gif is cropped/shrunk frame by frame and
   * stays animated; everything else (png, jpeg, single-frame gif) takes the still path below and
   * behaves exactly as it always has.
   *
   * @return a temp file the caller is responsible for deleting
   * @throws IllegalStateException if an animated source cannot be made to fit Discord's cap -
   *     never a silent fall back to one frozen frame, which is the bug this method exists to fix
   */
  public static File prepareForAvatar(final File input) throws Exception {
    if (!isAnimatedGif(input)) {
      return resizeTo128(input);
    }
    return prepareAnimatedGif(input);
  }

  /** True only for a gif carrying more than one frame; a one-frame gif is just a still. */
  private static boolean isAnimatedGif(final File input) {
    final byte[] magic = new byte[6];
    try (InputStream in = new java.io.FileInputStream(input)) {
      if (in.read(magic) != magic.length || magic[0] != 'G' || magic[1] != 'I' || magic[2] != 'F') {
        return false;
      }
    } catch (final Exception e) {
      return false;
    }
    try (ImageInputStream stream = ImageIO.createImageInputStream(input)) {
      final java.util.Iterator<ImageReader> readers = ImageIO.getImageReaders(stream);
      if (!readers.hasNext()) {
        return false;
      }
      final ImageReader reader = readers.next();
      try {
        reader.setInput(stream);
        return reader.getNumImages(true) > 1;
      } finally {
        reader.dispose();
      }
    } catch (final Exception e) {
      return false;
    }
  }

  private static File prepareAnimatedGif(final File input) throws Exception {
    final File script = new File(System.getProperty("user.dir"), GIF_SCRIPT);
    final File out = File.createTempFile("r_pfp_anim_", ".gif");
    final ProcessBuilder pb =
        new ProcessBuilder("python3", script.getAbsolutePath(), input.getAbsolutePath(),
            out.getAbsolutePath());
    // Both pipes go to a file rather than being read on this thread: draining them here would
    // block until the child exits, which would make the timeout below unreachable.
    final File log = File.createTempFile("r_pfp_anim_", ".log");
    pb.redirectErrorStream(true);
    pb.redirectOutput(log);
    final Process p = pb.start();
    if (!p.waitFor(120, TimeUnit.SECONDS)) {
      p.destroyForcibly();
      out.delete();
      log.delete();
      throw new IllegalStateException("animated avatar prep timed out after 120s");
    }
    final String stderr = java.nio.file.Files.readString(log.toPath()).trim();
    log.delete();
    final int code = p.exitValue();
    if (code != 0) {
      out.delete();
      // Exit 3 means "not actually animated", which the frame count above already ruled out, so
      // any non-zero exit here is a real failure and must be visible rather than papered over.
      throw new IllegalStateException(
          "could not prepare animated avatar (" + GIF_SCRIPT + " exit " + code + "): "
              + (stderr.isEmpty() ? "no output" : stderr));
    }
    return out;
  }

  /**
   * Centre-crops {@code input} to a square and scales it to the avatar size, preserving aspect
   * ratio. The crop is taken from the centre horizontally and slightly above centre vertically,
   * because on a portrait source the subject's face is almost never in the exact middle.
   *
   * @return a temp JPEG the caller is responsible for deleting
   */
  public static File resizeTo128(final File input) throws Exception {
    final BufferedImage src = ImageIO.read(input);
    if (src == null) {
      throw new IllegalArgumentException("Not a readable image: " + input.getName());
    }
    final int edge = Math.min(src.getWidth(), src.getHeight());
    final int x = (src.getWidth() - edge) / 2;
    // Bias upward on tall images so heads don't get cropped off at the top.
    final int y = src.getHeight() > src.getWidth()
        ? Math.max(0, (src.getHeight() - edge) / 3)
        : (src.getHeight() - edge) / 2;
    final BufferedImage square = src.getSubimage(x, y, edge, edge);

    final BufferedImage out =
        new BufferedImage(AVATAR_SIZE, AVATAR_SIZE, BufferedImage.TYPE_INT_RGB);
    final Graphics2D g = out.createGraphics();
    try {
      g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
      g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
      g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
      g.drawImage(square, 0, 0, AVATAR_SIZE, AVATAR_SIZE, null);
    } finally {
      g.dispose();
    }
    final File tmp = File.createTempFile("r_pfp_", ".jpg");
    ImageIO.write(out, "jpg", tmp);
    return tmp;
  }
}
