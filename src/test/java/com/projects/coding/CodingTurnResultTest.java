package com.projects.coding;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;


class CodingTurnResultTest {

  @Test
  void parsesNeedInfoWithBracesAndQuotesInStrings() {
    final String raw =
        "Here's my read.\n%%CODE{\"status\":\"need_info\",\"question\":\"use a regex like \\\\d{2,}?\","
        + "\"options\":[{\"key\":\"a\",\"label\":\"yes }\"},{\"key\":\"b\",\"label\":\"no\"}],"
        + "\"plan\":\"add validation\"}%%";
    final CodingTurnResult r = CodingTurnResult.parse(raw);
    assertEquals("need_info", r.status);
    assertEquals("Here's my read.", r.prose);
    assertEquals(2, r.options.size());
    assertEquals("a", r.options.get(0).key());
    assertEquals("yes }", r.options.get(0).label());
    assertEquals("add validation", r.plan);
  }

  @Test
  void parsesDoneWithFiles() {
    final String raw =
        "%%CODE{\"status\":\"done\",\"summary\":\"added /ping\",\"files\":[\"Bot.java\",\"X.java\"],"
        + "\"plan\":\"register + handle\"}%%";
    final CodingTurnResult r = CodingTurnResult.parse(raw);
    assertEquals("done", r.status);
    assertEquals("added /ping", r.summary);
    assertEquals(2, r.files.size());
    assertTrue(r.files.contains("Bot.java"));
  }

  @Test
  void noBlockFallsBackToInfoWithoutCrashing() {
    final CodingTurnResult r = CodingTurnResult.parse("I just chatted, no block here.");
    assertEquals("info", r.status);
    assertEquals("I just chatted, no block here.", r.prose);
    assertTrue(r.options.isEmpty());
  }

  @Test
  void malformedJsonFallsBackToInfo() {
    final CodingTurnResult r = CodingTurnResult.parse("oops %%CODE{not valid json}%%");
    assertEquals("info", r.status);
  }

  @Test
  void parsesPlanWithRequirements() {
    final String raw = "Here's the plan.\n"
        + "%%CODE{\"status\":\"plan\",\"plan\":\"add a /ping command\","
        + "\"requirements\":[\"register /ping\",\"reply under 100ms\",\"add a unit test\"]}%%";
    final CodingTurnResult r = CodingTurnResult.parse(raw);
    assertEquals("plan", r.status);
    assertEquals("add a /ping command", r.plan);
    assertEquals(3, r.requirements.size());
    assertEquals("register /ping", r.requirements.get(0));
    assertTrue(r.verdicts.isEmpty());
  }

  @Test
  void parsesDoneWithVerdictsAndFindsUnmet() {
    final String raw = "%%CODE{\"status\":\"done\",\"summary\":\"did it\",\"files\":[\"A.java\"],"
        + "\"verdicts\":[{\"req\":\"register /ping\",\"status\":\"met\",\"evidence\":\"compiles\"},"
        + "{\"req\":\"add a unit test\",\"status\":\"unmet\",\"evidence\":\"ran out of scope\"},"
        + "{\"req\":\"reply fast\",\"status\":\"cant_verify\"}]}%%";
    final CodingTurnResult r = CodingTurnResult.parse(raw);
    assertEquals("done", r.status);
    assertEquals(3, r.verdicts.size());
    assertTrue(r.verdicts.get(0).met());
    assertEquals(2, r.unmetVerdicts().size());
    assertEquals("add a unit test", r.unmetVerdicts().get(0).req());
    assertEquals("cant_verify", r.unmetVerdicts().get(1).status());
  }

  @Test
  void doneWithoutVerdictsStillParses() {
    final CodingTurnResult r = CodingTurnResult.parse(
        "%%CODE{\"status\":\"done\",\"summary\":\"typo fix\",\"files\":[\"B.java\"]}%%");
    assertEquals("done", r.status);
    assertTrue(r.verdicts.isEmpty());
    assertTrue(r.requirements.isEmpty());
  }
}
