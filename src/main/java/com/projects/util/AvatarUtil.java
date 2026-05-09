package com.projects.util;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;
import javax.imageio.ImageIO;

public final class AvatarUtil {
  private static final int AVATAR_SIZE = 128;

  private AvatarUtil() {}

  public static File resizeTo128(final File input) throws Exception {
    final BufferedImage src = ImageIO.read(input);
    if (src == null) {
      throw new IllegalArgumentException("Not a readable image: " + input.getName());
    }
    final BufferedImage out = new BufferedImage(AVATAR_SIZE, AVATAR_SIZE, BufferedImage.TYPE_INT_RGB);
    final Graphics2D g = out.createGraphics();
    try {
      g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
      g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
      g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
      g.drawImage(src, 0, 0, AVATAR_SIZE, AVATAR_SIZE, null);
    } finally {
      g.dispose();
    }
    final File tmp = File.createTempFile("r_pfp_", ".jpg");
    ImageIO.write(out, "jpg", tmp);
    return tmp;
  }
}
