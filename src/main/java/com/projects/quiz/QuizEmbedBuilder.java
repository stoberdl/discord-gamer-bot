package com.projects.quiz;

import java.awt.Color;
import java.util.ArrayList;
import java.util.List;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.interactions.components.buttons.Button;
import net.dv8tion.jda.api.interactions.components.buttons.ButtonStyle;


public final class QuizEmbedBuilder {

  private static final String[] LETTERS = {"A", "B", "C", "D"};
  private static final Color COVER = new Color(0x5865F2);
  private static final Color QUESTION = new Color(0x5865F2);
  private static final Color RIGHT = new Color(0x57F287);
  private static final Color WRONG = new Color(0xED4245);

  private QuizEmbedBuilder() {}


  public static MessageEmbed cover(final QuizSet set) {
    final EmbedBuilder eb = new EmbedBuilder()
        .setColor(COVER)
        .setTitle("🧠 " + set.title());
    final StringBuilder desc = new StringBuilder();
    if (set.description() != null && !set.description().isBlank()) {
      desc.append(set.description()).append("\n\n");
    }
    desc.append("**").append(set.size()).append("** question")
        .append(set.size() == 1 ? "" : "s")
        .append("[text kept private]"
            + "for everyone to see, so anyone can jump in.");
    desc.append("\n\n🏆 Score **").append(QuizCertificate.PASS_PERCENT).append("%+** on **")
        .append(QuizCertificate.MIN_QUESTIONS).append("+** questions to earn **")
        .append(QuizCertificate.heading(set)).append("**.");
    eb.setDescription(desc.toString());
    return eb.build();
  }

  public static Button startButton(final String quizId) {
    return Button.success("quiz_" + quizId + "_s", "▶️ Start Quiz");
  }

  
  public static Button setTitleButton(final String quizId) {
    return Button.secondary("quiz_" + quizId + "_t", "✏️ Set Title");
  }


  public static MessageEmbed question(final QuizSession session, final String playerName) {
    final QuizQuestion q = session.current();
    return new EmbedBuilder()
        .setColor(QUESTION)
        .setAuthor(playerName + " · Question " + session.number() + " of " + session.total())
        .setTitle(q.question())
        .setDescription(optionLines(q))
        .build();
  }

  
  public static List<Button> answerButtons(final String quizId, final String ownerId,
      final QuizSession session) {
    final List<Button> buttons = new ArrayList<>();
    final int count = session.current().options().size();
    for (int i = 0; i < count; i++) {
      buttons.add(Button.primary(runId(quizId, ownerId, "a" + i), LETTERS[i]));
    }
    return buttons;
  }


  public static MessageEmbed feedback(final QuizSession session, final boolean correct,
      final String playerName) {
    final QuizQuestion q = session.current();
    final EmbedBuilder eb = new EmbedBuilder()
        .setColor(correct ? RIGHT : WRONG)
        .setAuthor(playerName + " · Question " + session.number() + " of " + session.total());

    final String header = correct
        ? "✅ Correct!"
        : "❌ Not quite - the answer was **" + LETTERS[q.correctIndex()] + ") "
            + q.correctOption() + "**";
    final StringBuilder desc = new StringBuilder("**").append(header).append("**\n\n");
    if (q.explanation() != null && !q.explanation().isBlank()) {
      desc.append(q.explanation()).append("\n\n");
    }
    desc.append("Score: **").append(session.correct()).append("/").append(session.number())
        .append("**");
    eb.setTitle(q.question());
    eb.setDescription(desc.toString());
    return eb.build();
  }

  
  public static List<Button> feedbackButtons(final String quizId, final String ownerId,
      final QuizSession session) {
    final QuizQuestion q = session.current();
    final List<Button> buttons = new ArrayList<>();
    final int count = q.options().size();
    for (int i = 0; i < count; i++) {
      final Button base = Button.primary(runId(quizId, ownerId, "a" + i), LETTERS[i]);
      if (i == q.correctIndex()) {
        buttons.add(base.withStyle(ButtonStyle.SUCCESS).asDisabled());
      } else if (i == session.lastChoice()) {
        buttons.add(base.withStyle(ButtonStyle.DANGER).asDisabled());
      } else {
        buttons.add(base.withStyle(ButtonStyle.SECONDARY).asDisabled());
      }
    }
    return buttons;
  }

  
  public static Button continueButton(final String quizId, final String ownerId,
      final QuizSession session) {
    if (session.isLastQuestion()) {
      return Button.success(runId(quizId, ownerId, "r"), "🏁 See Results");
    }
    return Button.primary(runId(quizId, ownerId, "n"), "Next ▶️");
  }


  public static MessageEmbed results(final QuizSession session, final String playerName) {
    final int score = session.correct();
    final int total = session.total();
    final int pct = total == 0 ? 0 : (int) Math.round(100.0 * score / total);
    return new EmbedBuilder()
        .setColor(pct >= 50 ? RIGHT : WRONG)
        .setTitle("🏁 " + playerName + " · " + session.set().title() + " - Results")
        .setDescription("Scored **" + score + "/" + total + "**  (" + pct + "%)\n\n" + verdict(pct))
        .build();
  }

  private static String verdict(final int pct) {
    if (pct == 100) {
      return "Flawless. Actually locked in. 🧠";
    } else if (pct >= 70) {
      return "Solid - you know your stuff.";
    } else if (pct >= 40) {
      return "Not bad, but there's more to learn.";
    }
    return "Rough one - run it back and read the explanations.";
  }

  private static String runId(final String quizId, final String ownerId, final String token) {
    return "quiz_" + quizId + "_" + ownerId + "_" + token;
  }

  private static String optionLines(final QuizQuestion q) {
    final StringBuilder sb = new StringBuilder();
    final List<String> options = q.options();
    for (int i = 0; i < options.size(); i++) {
      sb.append("**").append(LETTERS[i]).append(")** ").append(options.get(i)).append('\n');
    }
    return sb.toString();
  }
}
