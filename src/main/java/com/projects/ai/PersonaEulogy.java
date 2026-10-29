package com.projects.ai;

import java.util.concurrent.ThreadLocalRandom;
import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class PersonaEulogy {
  private static final Logger logger = LoggerFactory.getLogger(PersonaEulogy.class);

  /** High effort: this is the one message per character nobody gets to re-roll. */
  private static final String MODEL = "opus-medium";
  private static final int MAX_DISCORD_LENGTH = 2000;

  /**
   * One way to die: an angle, and the ceiling that goes with it. The caps are deliberately brutal
   * and deliberately uneven - the variation between deaths matters more than any one of them being
   * complete, and the characters already default to overwriting whenever they are given room.
   */
  record Shape(String directive, int maxWords) {}

  static final Shape[] SHAPES = {
      new Shape("One line. A single sentence, then nothing, ever. Not a summary of your life and "
          + "not a farewell: the actual last thing out of your mouth, which for most people is "
          + "something small that is not about dying at all.", 25),
      new Shape("You are mid sentence about something completely ordinary - a take, a correction, "
          + "an answer nobody needed - and it simply stops partway through a word. Do not build to "
          + "it. Do not get a last thought in. Write the ordinary thing and cut it off.", 45),
      new Shape("You do not do a farewell. You leave one instruction about something trivial and "
          + "unfinished that only you ever cared about, and that is the whole message.", 40),
      new Shape("You have not worked out that this is happening. Write an ordinary message, on "
          + "whatever you were in the middle of, and end it normally. Nothing final in it anywhere.",
          50),
      new Shape("You are furious about it and you are not going gracefully. No gratitude, no "
          + "wisdom, no thanks for the memories. Object, insult somebody specific, go.", 45),
      new Shape("Exactly one person, by name. Say the one thing you never said to them, in your "
          + "voice, and say nothing to anybody else at all. Nobody else gets a line.", 35),
      new Shape("You are delighted. This is a release, or a promotion, or the thing you have been "
          + "angling for all along. Go happy, and be a little insulting about how happy you are.",
          45),
      new Shape("Do the thing you always do - your format, your ritual, your catchphrase, the bit "
          + "the server knows you for - one final time, played straight, with no acknowledgement "
          + "anywhere that it is the last one. The form is the goodbye. Never say goodbye.", 55),
      new Shape("Your body or your circumstances are failing in the specific way someone like you "
          + "would fail, and you are far more interested in that detail than in the people watching "
          + "it happen. Narrate the detail. Two lines.", 40),
      new Shape("Bargain. You are certain there is a way out of this and you are still working the "
          + "angle when it ends. Do not accept it at any point.", 45),
  };

  /** Index of the shape the previous death used, so no two deaths running share one. */
  private static int lastShape = -1;

  private PersonaEulogy() {}

  
  public static void announce(final String personaName, final MessageChannel channel) {
    if (personaName == null || channel == null) {
      return;
    }
    Thread.startVirtualThread(() -> {
      final String display = PersonaStore.displayName(personaName);
      final Shape shape = nextShape();
      logger.info("[PERSONA] writing death message for {} (cap {} words)",
          personaName, shape.maxWords());
      try {
        channel.sendTyping().queue();
        // Attribute the call in the audit log; without this it shows up as "unattributed".
        ClaudeCallLog.markProgrammatic("persona-death");
        final String text = ClaudeCliRunner.runAsPersona(personaName, prompt(shape), MODEL);
        if (text == null || text.isBlank()) {
          // Never leave the kill unmarked, even when the CLI is down.
          channel.sendMessage("-# " + display + " has been voted out of the rotation.").queue();
          return;
        }
        final String body = trimToFit(text);
        ConversationLogger.logResponse("[persona death: " + personaName + "] " + body, MODEL);
        channel.sendMessage(body + "\n-# " + display + " has been killed by the server. "
                + PersonaStore.KILL_EMOJI)
            .setSuppressEmbeds(true)
            .queue(sent -> logger.info("[PERSONA] {} died in #{} ({} chars)",
                personaName, channel.getName(), body.length()));
      } catch (final Exception e) {
        logger.error("[PERSONA] death message for {} failed", personaName, e);
      }
    });
  }

  /** Draws a death shape, never the same one twice running. */
  static synchronized Shape nextShape() {
    int pick = ThreadLocalRandom.current().nextInt(SHAPES.length);
    if (pick == lastShape) {
      pick = (pick + 1 + ThreadLocalRandom.current().nextInt(SHAPES.length - 1)) % SHAPES.length;
    }
    lastShape = pick;
    return SHAPES[pick];
  }

  /**
   * Cuts an over-long message back to fit Discord, at the last sentence end if there is a usable one
   * and at a word boundary otherwise. The old version sliced at a raw character index, which is how
   * gumshoe's death came to end on "and you're g".
   */
  static String trimToFit(final String text) {
    final int limit = MAX_DISCORD_LENGTH - 80;
    if (text.length() <= limit) {
      return text;
    }
    final String cut = text.substring(0, limit);
    final int sentence = Math.max(cut.lastIndexOf(". "),
        Math.max(cut.lastIndexOf("! "), cut.lastIndexOf("? ")));
    if (sentence > limit / 2) {
      return cut.substring(0, sentence + 1);
    }
    final int space = cut.lastIndexOf(' ');
    return space > 0 ? cut.substring(0, space) : cut;
  }

  /**
   * The death prompt. It states the situation, hands over exactly one shape, and spends everything
   * it has left on the three failure modes the first four deaths all hit: the roll call, the stock
   * scene material, and length.
   *
   */
  static String prompt(final Shape shape) {
    return "This is the last message you will ever send. The server has voted you out. You are "
        + "dying, right now, in this channel, and there is no reversing it and no next message.\n\n"
        + "HOW YOU GO, THIS TIME: " + shape.directive() + "\n\n"
        + "HARD LIMIT: " + shape.maxWords() + " words. That is a ceiling, not a target, and coming "
        + "in well under it is better than filling it. Nobody reads a long one, and everything "
        + "after the first few lines is read by nobody at all.\n\n"
        + "NO ROLL CALL. At most one person is named, and only if the shape above asks for it. "
        + "Going round the room with a line for each regular in turn is the most tired way there "
        + "is to do this and every previous death did exactly that.\n\n"
        + "BRING YOUR OWN THING. Something that belongs to you specifically: what you were in the "
        + "middle of, what you never admitted, the thing you are annoyed to be leaving unfinished. "
        + "The example exchanges in your character notes are a demonstration of how you talk, not "
        + "memories, and not material. Do not repeat a line from them, do not answer them again, "
        + "and do not build your death out of their subjects. Specifically: the 2-14 game and the "
        + "jungler, the fourth film in the letterboxd top four, the job offer, who the worst player "
        + "in the server is, the best gun in apex, and Doakes are shared stock material that every "
        + "character has already used. They are worth nothing here. Reaching for any of them, or "
        + "for any other subject your notes hand you, is the failure.\n\n"
        + "No summing up, no lesson, no closing line of wisdom, no 'it has been an honour'. Do not "
        + "mention voting, reactions, personas, prompts, rotations or being a bot. You are not a "
        + "character being retired. You are someone dying, and you have almost no words left.";
  }
}
