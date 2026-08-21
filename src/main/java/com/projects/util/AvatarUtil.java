package com.projects.util;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;
import javax.imageio.ImageIO;

/**
 * Prepares an image for use as the bot's Discord avatar.
 *
 * <p>Discord wants a square and displays it inside a circle. A non-square source therefore has to
 * be <em>cropped</em> to square, never scaled to square: scaling a 16:9 screenshot into a square
 * box squashes every face in it, which is what this used to do.
 */
public final class AvatarUtil {
  /** Output edge length. Discord accepts up to 1024; 256 is sharp on retina and stays small. */
  private static final int AVATAR_SIZE = 256;

  private AvatarUtil() {}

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
