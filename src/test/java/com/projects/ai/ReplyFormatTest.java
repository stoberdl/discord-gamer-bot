package com.projects.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;


class ReplyFormatTest {
  @Test
  void dataLosesItsCodeBlock() {
    assertEquals("look:\nlow · ~1,300 l\nmid · ~20,000 l",
        ReplyFormat.clean("look:\n```text\nlow     ~1,300 l\nmid     ~20,000 l\n```"));
    assertEquals("a · b\n1 · 2", ReplyFormat.clean("```\na | b\n--|--\n1 | 2\n```"));
  }

  @Test
  void realCodeCommandsAndPriceLaddersStay() {
    for (final String s : new String[] {"```bash\nls -la\n```", "```\nsudo apt update\nsudo reboot\n```",
        "```\nsome one line macro\n```", "```lua\nprint(1)\n```", "```\n/cast Fireball\n/say hi\n```",
        "```\n12g 50s x20\n13g x5\n+4 more\n```"}) {
      assertEquals(s, ReplyFormat.clean(s));
    }
  }

  @Test
  void dashesAndSecondDrafts() {
    assertEquals("a - b, 3-1", ReplyFormat.clean("a \u2014 b, 3\u20131"));
    assertEquals("```java\nx = \"\u2014\";\n```", ReplyFormat.clean("```java\nx = \"\u2014\";\n```"));
    assertEquals("yo it out", ReplyFormat.clean("It is out.\n\nIn character: yo it out"));
    final String link = "https://x.org/2026\u201327 %%CMD{\"name\":\"a \u2014 b\"}%%";
    assertEquals(link, ReplyFormat.clean(link));
    assertEquals("", ReplyFormat.clean(""));
  }

  @Test
  void configTreesAndTranslationsAreLeftAlone() {
    for (final String t : new String[] {"```\nservices:\n  web:\n    image: nginx\n```",
        "```text\nroot\n  child one\n  child two\n```", "In English: hello\nIn patois: wah gwaan",
        "a long explanation of the whole thing that runs on\nin character: heh"}) {
      assertEquals(t, ReplyFormat.clean(t));
    }
  }
}
