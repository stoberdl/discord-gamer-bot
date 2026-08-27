package com.projects.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.projects.ai.PersonaEulogy.Shape;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * The death message, checked at the only place a unit test can reach it: the prompt.
 *
 */
class PersonaEulogyTest {

  /** Every shape is usable: a real directive, and a cap short enough to be worth having. */
  @Test
  void everyShapeIsShortAndSpecific() {
    assertTrue(PersonaEulogy.SHAPES.length >= 8,
        "too few shapes: deaths start repeating once the roster outruns the list");
    for (final Shape shape : PersonaEulogy.SHAPES) {
      assertFalse(shape.directive().isBlank(), "shape with no directive");
      assertTrue(shape.maxWords() >= 20 && shape.maxWords() <= 60,
          "cap out of range (" + shape.maxWords() + "): the old deaths ran 190 to 285 words and "
              + "nobody read past the first line");
      assertFalse(shape.directive().contains("--"), "no em dashes in prompt text");
    }
  }

  /** The whole point: two deaths in a row must not be able to look alike. */
  @Test
  void shapesVaryInLengthAndDirection() {
    final Set<Integer> caps = new HashSet<>();
    final Set<String> directives = new HashSet<>();
    for (final Shape shape : PersonaEulogy.SHAPES) {
      caps.add(shape.maxWords());
      directives.add(shape.directive());
    }
    assertTrue(caps.size() >= 4, "the caps barely differ, so every death lands the same length");
    assertEquals(PersonaEulogy.SHAPES.length, directives.size(), "duplicate shape directive");
  }

  /** A death never immediately repeats the previous death's shape. */
  @Test
  void consecutiveDeathsNeverShareAShape() {
    Shape previous = PersonaEulogy.nextShape();
    for (int i = 0; i < 500; i++) {
      final Shape current = PersonaEulogy.nextShape();
      assertNotEquals(previous, current, "same shape twice running on draw " + i);
      previous = current;
    }
  }

  /** Over enough draws the rotation actually reaches every shape, not just a favoured few. */
  @Test
  void everyShapeGetsDrawnEventually() {
    final Set<Shape> seen = new HashSet<>();
    for (int i = 0; i < 2000; i++) {
      seen.add(PersonaEulogy.nextShape());
    }
    assertEquals(PersonaEulogy.SHAPES.length, seen.size(), "some shape is unreachable");
  }

  /** The drawn shape, and only the drawn shape, reaches the model. */
  @Test
  void promptCarriesTheDrawnShapeAndItsCap() {
    for (final Shape shape : PersonaEulogy.SHAPES) {
      final String prompt = PersonaEulogy.prompt(shape);
      assertTrue(prompt.contains(shape.directive()), "shape directive missing from prompt");
      assertTrue(prompt.contains("HARD LIMIT: " + shape.maxWords() + " words"),
          "word cap missing from prompt");
      for (final Shape other : PersonaEulogy.SHAPES) {
        if (!other.equals(shape)) {
          assertFalse(prompt.contains(other.directive()),
              "prompt leaks a second shape, which is how the old checklist behaviour got in");
        }
      }
    }
  }

  
  @Test
  void promptBansTheRollCallAndTheStockMaterial() {
    final String prompt = PersonaEulogy.prompt(PersonaEulogy.SHAPES[0]);
    assertTrue(prompt.contains("NO ROLL CALL"), "nothing stops the tour of every regular in turn");
    for (final String spent : new String[] {"2-14", "fourth film", "job offer", "worst player",
        "best gun in apex", "Doakes"}) {
      assertTrue(prompt.contains(spent), "stock material not named as spent: " + spent);
    }
    assertTrue(prompt.contains("not memories") || prompt.contains("not\nmemories"),
        "nothing tells the character its sample scenes are voice, not memory");
  }

  /** Short messages, which is now nearly all of them, are passed through untouched. */
  @Test
  void shortDeathsAreNotTrimmed() {
    final String text = "Somebody take the ledger, the Int Registry closes at six.";
    assertEquals(text, PersonaEulogy.trimToFit(text));
  }

  /** An over-long death is cut at a sentence end, not mid-word the way gumshoe's was. */
  @Test
  void longDeathsAreCutAtASentenceBoundary() {
    final String sentence = "The rain came through the window and ruined the file. ";
    final String trimmed = PersonaEulogy.trimToFit(sentence.repeat(60));
    assertTrue(trimmed.length() <= 1920, "still too long for Discord");
    assertTrue(trimmed.endsWith("."), "cut mid sentence: " + tail(trimmed));
  }

  /** With no sentence break to fall back on it still refuses to sever a word. */
  @Test
  void wordsAreNeverSevered() {
    final String trimmed = PersonaEulogy.trimToFit("aaaa bbbb cccc dddd ".repeat(200));
    assertTrue(trimmed.length() <= 1920, "still too long for Discord");
    assertTrue(trimmed.endsWith("aaaa") || trimmed.endsWith("bbbb") || trimmed.endsWith("cccc")
        || trimmed.endsWith("dddd"), "cut mid word: " + tail(trimmed));
  }

  private static String tail(final String text) {
    return text.substring(Math.max(0, text.length() - 20));
  }
}
