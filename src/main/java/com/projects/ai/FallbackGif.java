package com.projects.ai;

import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * The "Claude is down / out of usage" fallback gif - a random sleeping Frieren.
 *
 * <p>Replaces the old single patrick-star gif. Because the URL is no longer constant, callers can
 * no longer sniff for it by substring: the command carries an explicit {@link #MARKER} field
 * instead, and {@link #isFallback} is the only supported way to ask "did the CLI fail?".
 * {@code DiscordCommandExecutor} reads only {@code action} and {@code url}, so the extra field
 * rides along harmlessly.
 */
public final class FallbackGif {

  /** Marker field embedded in every fallback CMD so callers can detect it without matching a URL. */
  public static final String MARKER = "\"fallback\":true";

  /** Sleeping-Frieren gifs; one is picked at random per failure. */
  private static final List<String> URLS = List.of(
      "https://tenor.com/view/frieren-sleep-nap-zzz-cozy-gif-13879638776810215259",
      "https://tenor.com/view/frieren-sleep-nap-zzz-blanket-gif-16822675095877081910",
      "https://tenor.com/view/frieren-sleep-nap-zzz-cozy-gif-12280492705714585712",
      "https://tenor.com/view/frieren-sleep-cute-cave-tired-gif-7174192575283200006",
      "https://tenor.com/view/frieren-sleep-tired-cozy-cute-gif-6156969836544000007",
      "https://tenor.com/view/frieren-sleeping-frieren-sleep-sleeping-sleep-anime-gif-6252277845196800008",
      "https://tenor.com/view/frieren-frieren-sleep-frieren-season-2-frieren-s2-elf-gif-189166465843200009",
      "https://tenor.com/view/frieren-and-fern-sleeping-sousou-no-frieren-looped-gif-sleepy-time-asleep-gif-18340207500616137233",
      "https://tenor.com/view/anime-frieren-sleepy-sleep-tired-gif-13397857142569128943");

  private FallbackGif() {}

  /** A {@code send_gif} CMD for a randomly chosen sleeping-Frieren gif. */
  public static String command() {
    final String url = URLS.get(ThreadLocalRandom.current().nextInt(URLS.size()));
    return "%%CMD{\"action\":\"send_gif\",\"url\":\"" + url + "\"," + MARKER + "}%%";
  }

  /** True if a Claude response is the fallback gif rather than a real answer. */
  public static boolean isFallback(final String response) {
    return response != null && response.contains(MARKER);
  }
}
