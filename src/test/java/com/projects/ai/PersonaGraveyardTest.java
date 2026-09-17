package com.projects.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;


// Needs the private personality and rule files, so it is skipped here.
@org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named = "PRIVATE_FILES", matches = "true")
class PersonaGraveyardTest {

  @TempDir
  Path tmp;

  private Path store;

  @BeforeEach
  void useScratchStore() {
    store = tmp.resolve("persona_graveyard.json");
    PersonaGraveyard.useStoreForTest(store);
    // Killing characters here changes what the rotation can roll, so scratch that store and the
    // session pins too - otherwise these tests reroll the character the live bot is wearing today.
    PersonaRotation.useStoreForTest(tmp.resolve("persona_active.json"));
    PersonaStore.clearForTest();
  }

  @AfterEach
  void resetStore() {
    // Leave the in-memory state pointing at a throwaway path so nothing later in the suite writes
    // to the real file.
    PersonaGraveyard.useStoreForTest(tmp.resolve("drained.json"));
    PersonaRotation.useStoreForTest(tmp.resolve("drained-active.json"));
    PersonaStore.clearForTest();
  }

  /** With a full roster a kill is cheap: two different people are enough. */
  @Test
  void twoDistinctVotersKillACharacterWhileTheRosterIsHealthy() {
    assertEquals(PersonaGraveyard.BASE_VOTES_TO_KILL, PersonaGraveyard.votesToKill());
    assertEquals(PersonaGraveyard.Outcome.COUNTED,
        PersonaGraveyard.castKillVote("gumshoe", "user-1").outcome());
    assertFalse(PersonaGraveyard.isDead("gumshoe"), "one vote must not be fatal");

    final PersonaGraveyard.Vote fatal = PersonaGraveyard.castKillVote("gumshoe", "user-2");
    assertEquals(PersonaGraveyard.Outcome.KILLED, fatal.outcome());
    assertEquals(2, fatal.votes());
    assertTrue(PersonaGraveyard.isDead("gumshoe"));
    assertTrue(PersonaGraveyard.dead().contains("gumshoe"));
  }

  /**
   * The whole point of persisting per character rather than per message: reactions land on
   * different replies, days apart, and still add up to one execution.
   */
  @Test
  void votesOnDifferentMessagesAndDaysAccumulate() {
    PersonaGraveyard.castKillVote("jeeves", "user-1");
    PersonaGraveyard.useStoreForTest(store); // days pass, bot restarts, memory cleared
    assertEquals(1, PersonaGraveyard.votes("jeeves"));
    assertEquals(PersonaGraveyard.Outcome.KILLED,
        PersonaGraveyard.castKillVote("jeeves", "user-2").outcome());
  }

  /** One person spamming the gun on ten different messages is still one vote. */
  @Test
  void theSameVoterCannotStackVotes() {
    assertEquals(PersonaGraveyard.Outcome.COUNTED,
        PersonaGraveyard.castKillVote("scribe", "user-1").outcome());
    for (int i = 0; i < 9; i++) {
      assertEquals(PersonaGraveyard.Outcome.DUPLICATE,
          PersonaGraveyard.castKillVote("scribe", "user-1").outcome());
    }
    assertEquals(1, PersonaGraveyard.votes("scribe"));
    assertFalse(PersonaGraveyard.isDead("scribe"));
  }

  @Test
  void withdrawingAVoteDropsTheTally() {
    PersonaGraveyard.castKillVote("registrar", "user-1");
    assertTrue(PersonaGraveyard.withdrawKillVote("registrar", "user-1"));
    assertEquals(0, PersonaGraveyard.votes("registrar"));
    assertFalse(PersonaGraveyard.withdrawKillVote("registrar", "never-voted"));
  }

  /** A dead character stays dead: taking a reaction back afterwards must not resurrect it. */
  @Test
  void withdrawingAfterDeathChangesNothing() {
    PersonaGraveyard.castKillVote("herzog", "user-1");
    PersonaGraveyard.castKillVote("herzog", "user-2");
    assertFalse(PersonaGraveyard.withdrawKillVote("herzog", "user-2"));
    assertTrue(PersonaGraveyard.isDead("herzog"));
    assertEquals(PersonaGraveyard.Outcome.ALREADY_DEAD,
        PersonaGraveyard.castKillVote("herzog", "user-3").outcome());
  }

  /** Votes have to survive a restart or nobody's last vote ever lands. */
  @Test
  void votesArePersistedAndReloaded() throws IOException {
    PersonaGraveyard.castKillVote("tucker", "user-1");
    assertTrue(Files.exists(store), "graveyard file was never written");

    PersonaGraveyard.useStoreForTest(store); // simulates a restart: memory cleared, file kept
    assertEquals(1, PersonaGraveyard.votes("tucker"));
    assertEquals(PersonaGraveyard.Outcome.KILLED,
        PersonaGraveyard.castKillVote("tucker", "user-2").outcome());

    PersonaGraveyard.useStoreForTest(store);
    assertTrue(PersonaGraveyard.isDead("tucker"), "death did not survive the reload");
  }

  /** Killing everyone would leave chat with no voice at all, so the last few are untouchable. */
  @Test
  void theRosterFloorProtectsTheLastFewCharacters() {
    final var roster = PersonaStore.installed();
    final int killable = roster.size() - PersonaGraveyard.MIN_ALIVE;
    for (int i = 0; i < killable; i++) {
      kill(roster.get(i));
    }
    assertEquals(PersonaGraveyard.MIN_ALIVE, PersonaStore.available().size());

    final String survivor = roster.get(killable);
    for (int voter = 1; voter <= PersonaGraveyard.SCARCE_VOTES_TO_KILL - 1; voter++) {
      PersonaGraveyard.castKillVote(survivor, "user-" + voter);
    }
    assertEquals(PersonaGraveyard.Outcome.PROTECTED,
        PersonaGraveyard.castKillVote(survivor, "user-" + PersonaGraveyard.SCARCE_VOTES_TO_KILL)
            .outcome());
    assertFalse(PersonaGraveyard.isDead(survivor));
    assertEquals(PersonaGraveyard.MIN_ALIVE, PersonaStore.available().size());
  }

  /**
   * The price of a kill goes up as the rotation empties out: cheap while there is plenty to lose,
   * dearer once only a handful of voices are left, so a thin roster cannot be cleared by two people
   * with a grudge.
   */
  @Test
  void killsGetMoreExpensiveOnceTheRosterThins() {
    final var roster = PersonaStore.installed();
    int alive = roster.size();
    int i = 0;
    while (alive >= PersonaGraveyard.SCARCITY_THRESHOLD) {
      assertEquals(PersonaGraveyard.BASE_VOTES_TO_KILL, PersonaGraveyard.votesToKill(),
          "still " + alive + " alive, a kill should cost the base price");
      kill(roster.get(i++));
      alive--;
    }
    assertEquals(PersonaGraveyard.SCARCE_VOTES_TO_KILL, PersonaGraveyard.votesToKill(),
        "below the scarcity threshold a kill should cost more");

    // Two votes is no longer enough to retire anybody.
    final String next = roster.get(i);
    PersonaGraveyard.castKillVote(next, "user-1");
    assertEquals(PersonaGraveyard.Outcome.COUNTED,
        PersonaGraveyard.castKillVote(next, "user-2").outcome());
    assertFalse(PersonaGraveyard.isDead(next), "two votes killed a character on a thin roster");
    assertEquals(PersonaGraveyard.Outcome.KILLED,
        PersonaGraveyard.castKillVote(next, "user-3").outcome());
  }

  /** Votes the current price, whatever that is right now. */
  private static void kill(final String persona) {
    final int needed = PersonaGraveyard.votesToKill();
    for (int voter = 1; voter < needed; voter++) {
      PersonaGraveyard.castKillVote(persona, "user-" + voter);
    }
    assertEquals(PersonaGraveyard.Outcome.KILLED,
        PersonaGraveyard.castKillVote(persona, "user-" + needed).outcome(),
        "should have killed " + persona);
  }

  /** A dead character is out of the roll but still loadable, so its old footers keep working. */
  @Test
  void deadCharactersLeaveTheRotationButKeepTheirName() {
    kill("gourmand");

    assertFalse(PersonaStore.available().contains("gourmand"));
    assertTrue(PersonaStore.installed().contains("gourmand"));
    assertEquals("The Gourmand", PersonaStore.displayName("gourmand"));
    for (int i = 0; i < 500; i++) {
      assertFalse("gourmand".equals(PersonaStore.pick(null)), "a dead persona was rolled");
    }
  }

  /**
   * Reaching the kill count has to retire the character everywhere, not just in the graveyard
   * file: a chat already pinned to it must stop being served it on its very next turn, and the
   * day's character must move on.
   *
   */
  @Test
  void aKilledCharacterStopsServingTheSessionsPinnedToIt() {
    final String doomed = PersonaRotation.activePersona();
    assumeTrue(doomed != null, "needs at least one persona installed");
    PersonaStore.bind("sess-kill", doomed);
    assertEquals(doomed, PersonaStore.pick("sess-kill"), "pinned before any vote landed");

    kill(doomed);

    assertTrue(PersonaGraveyard.isDead(doomed), "the kill count did not retire it");
    assertFalse(PersonaStore.available().contains(doomed), "a dead character is out of the roll");
    final String served = PersonaStore.pick("sess-kill");
    assertNotEquals(doomed, served, "a pinned chat kept being served a killed character");
    assertTrue(PersonaStore.available().contains(served));
    assertNotEquals(doomed, PersonaRotation.activePersona(), "the day's character must reroll");
  }

  @Test
  void reviveBringsACharacterBackWithACleanSlate() {
    kill("streamer");
    assertTrue(PersonaGraveyard.revive("streamer"));
    assertFalse(PersonaGraveyard.isDead("streamer"));
    assertEquals(0, PersonaGraveyard.votes("streamer"));
    assertTrue(PersonaStore.available().contains("streamer"));
    assertFalse(PersonaGraveyard.revive("streamer"), "reviving a living character is a no-op");
  }
}
