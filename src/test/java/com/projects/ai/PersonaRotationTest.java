package com.projects.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;


// Needs the private personality and rule files, so it is skipped here.
@org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named = "PRIVATE_FILES", matches = "true")
class PersonaRotationTest {

  @TempDir
  Path tmp;

  private Path store;

  @BeforeEach
  void useScratchStore() {
    store = tmp.resolve("persona_active.json");
    PersonaRotation.useStoreForTest(store);
    PersonaStore.clearForTest();
  }

  @AfterEach
  void drainStore() {
    // Leave the statics pointing at a throwaway path so nothing later in the suite writes to the
    // real rotation file.
    PersonaRotation.useStoreForTest(tmp.resolve("drained.json"));
    PersonaStore.clearForTest();
  }

  /** A restart is just the process forgetting its statics and reading the file again. */
  private void simulateRestart() {
    PersonaRotation.useStoreForTest(store);
    PersonaStore.clearForTest();
  }

  private String storedDay() throws IOException {
    final JsonObject root = JsonParser.parseString(
        Files.readString(store, StandardCharsets.UTF_8)).getAsJsonObject();
    return root.get("day").getAsString();
  }

  // ---------- the 5 AM boundary ----------

  
  @Test
  void personaDayFlipsAtFiveAmNotMidnight() {
    assertEquals("2026-08-26",
        PersonaRotation.personaDay(dateTime("2026-08-27T00:30")), "00:30 is still yesterday");
    assertEquals("2026-08-26",
        PersonaRotation.personaDay(dateTime("2026-08-27T04:59")), "04:59 is still yesterday");
    assertEquals("2026-08-27",
        PersonaRotation.personaDay(dateTime("2026-08-27T05:00")), "05:00 starts the new day");
    assertEquals("2026-08-27",
        PersonaRotation.personaDay(dateTime("2026-08-27T23:59")));
  }

  /** The scheduler's first delay: always the next 5 AM, never a same-day one already gone by. */
  @Test
  void schedulesTheNextFiveAm() {
    assertEquals(3600,
        PersonaRotation.secondsUntilNextRotation(dateTime("2026-08-27T04:00")),
        "an hour before the rotation");
    assertEquals(23 * 3600,
        PersonaRotation.secondsUntilNextRotation(dateTime("2026-08-27T06:00")),
        "just after it, wait for tomorrow's");
    assertEquals(Duration.ofDays(1).toSeconds(),
        PersonaRotation.secondsUntilNextRotation(dateTime("2026-08-27T05:00")),
        "exactly on it, the run happening now covers today");
  }

  /** Crossing 5 AM rolls again: the stored day advances and the roster actually gets shuffled. */
  @Test
  void crossingFiveAmRollsANewPersonaForTheNewDay() throws IOException {
    assumeTrue(PersonaStore.available().size() >= 2, "needs a roster to roll against");

    final String today = PersonaRotation.activePersonaAt(dateTime("2026-08-27T12:00"));
    assertNotNull(today);
    assertEquals("2026-08-27", storedDay());

    PersonaRotation.activePersonaAt(dateTime("2026-08-28T05:00"));
    assertEquals("2026-08-28", storedDay(), "the new persona day must be recorded");

    // The roll is random, so one crossing can legitimately land on the same character. Over twenty
    // crossings against a roster this size, landing on the same one every time is impossible in
    // practice - if it happens, the roll is not actually happening.
    final Set<String> seen = new HashSet<>();
    for (int i = 1; i <= 20; i++) {
      seen.add(PersonaRotation.activePersonaAt(dateTime("2026-09-" + String.format("%02d", i) + "T09:00")));
    }
    assertTrue(seen.size() > 1, "rotation must actually reroll, saw only " + seen);
  }

  // ---------- persistence across restart ----------

  
  @Test
  void restartMidDayKeepsTheSamePersona() {
    final ZonedDateTime morning = dateTime("2026-08-27T09:00");
    final String chosen = PersonaRotation.activePersonaAt(morning);
    assertNotNull(chosen);

    for (int i = 0; i < 5; i++) {
      simulateRestart();
      assertEquals(chosen, PersonaRotation.activePersonaAt(dateTime("2026-08-27T14:00")),
          "a mid-day restart must not reroll");
    }
  }

  /** But a restart after the boundary is a new day, and does roll. */
  @Test
  void restartAfterFiveAmRollsForTheNewDay() throws IOException {
    PersonaRotation.activePersonaAt(dateTime("2026-08-27T09:00"));
    simulateRestart();
    PersonaRotation.activePersonaAt(dateTime("2026-08-28T06:00"));
    assertEquals("2026-08-28", storedDay());
  }


  
  @Test
  void newSessionsAllGetTheSamePersonaAndBoundSessionsKeepTheirs() {
    assumeTrue(!PersonaStore.available().isEmpty(), "needs at least one persona installed");

    final String active = PersonaRotation.activePersona();
    for (int i = 0; i < 5; i++) {
      assertEquals(active, PersonaStore.pick(null), "every new session wears the day's persona");
    }
    assertEquals(active, PersonaStore.pick("session-with-no-binding"));

    // A pin is honoured while it still agrees with the rotation. (It used to pin a hard-coded
    // "gumshoe" here; that is now the stale case pick() drops, since it is not the day's
    // character - see setPersonaSurvivesTheFinishingTurnsStalePin below for why.)
    PersonaStore.bind("session-1", active);
    assertEquals(active, PersonaStore.pick("session-1"), "a pinned session keeps its character");
  }


  /** A plain-text request swaps the character, and the live chats re-resolve to it immediately. */
  @Test
  void setPersonaActionSwitchesTheActiveCharacter() {
    final List<String> roster = PersonaStore.available();
    assumeTrue(roster.size() >= 2, "needs two personas to switch between");
    final String wanted = roster.get(0);

    PersonaStore.bind("session-1", roster.get(1));
    final String result = DiscordCommandExecutor.executeSetPersona(nameCmd(wanted));

    assertTrue(result.contains(wanted), "action should report what it set: " + result);
    assertEquals(wanted, PersonaRotation.activePersona());
    assertNull(PersonaStore.boundPersona("session-1"),
        "session pins must be dropped so the current chat swaps too");
    assertEquals(wanted, PersonaStore.pick("session-1"), "the current chat now wears the new one");
  }

  /**
   * A swap asked for mid-turn has to hold. The turn that ran the action finishes <em>after</em> it
   * and pins the character it opened with, so the pin written last is the old one - the swap is
   * only real if {@link PersonaStore#pick} refuses that stale pin on the next turn.
   *
   */
  @Test
  void setPersonaSurvivesTheFinishingTurnsStalePin() {
    final List<String> roster = PersonaStore.available();
    assumeTrue(roster.size() >= 2, "needs two personas to switch between");
    final String before = PersonaRotation.activePersona();
    final String wanted =
        roster.stream().filter(n -> !n.equals(before)).findFirst().orElseThrow();

    PersonaStore.bind("session-1", before);
    assertEquals(PersonaRotation.Status.CHANGED, PersonaRotation.setByUser(wanted).status());
    // The in-flight turn coming back and pinning whatever it picked when it started.
    PersonaStore.bind("session-1", before);

    assertEquals(wanted, PersonaStore.pick("session-1"),
        "the very next turn must wear the character that was just set");
    assertEquals(wanted, PersonaRotation.activePersona());
  }

  /** Display names work too - people type "The Gumshoe", not "gumshoe". */
  @Test
  void setPersonaAcceptsTheDisplayNameAndIsCaseInsensitive() {
    final List<String> roster = PersonaStore.available();
    assumeTrue(!roster.isEmpty());
    final String slug = roster.get(0);

    assertEquals(PersonaRotation.Status.CHANGED,
        PersonaRotation.setByUser(PersonaStore.displayName(slug).toUpperCase()).status());
    assertEquals(slug, PersonaRotation.activePersona());
  }

  /** A name nobody goes by is refused, with the roster so the model can retry sensibly. */
  @Test
  void unknownPersonaIsRefusedWithTheAvailableList() {
    assumeTrue(!PersonaStore.available().isEmpty());
    final String before = PersonaRotation.activePersona();

    final PersonaRotation.Change change = PersonaRotation.setByUser("definitely-not-a-persona");
    assertEquals(PersonaRotation.Status.UNKNOWN, change.status());
    assertEquals(before, PersonaRotation.activePersona(), "a bad name must not change anything");

    final String result = DiscordCommandExecutor.executeSetPersona(nameCmd("definitely-not-a-persona"));
    assertTrue(result.contains(PersonaStore.available().get(0)),
        "refusal should list what is available: " + result);
  }

  
  @Test
  void listPersonasNamesTheRosterAndTheActiveOne() {
    assumeTrue(!PersonaStore.available().isEmpty());
    final String slug = PersonaStore.available().get(0);

    final String listed = DiscordCommandExecutor.executeListPersonas();
    assertTrue(listed.contains(slug), "roster should be listed: " + listed);
    assertTrue(listed.contains(PersonaStore.displayName(slug)), "display names too: " + listed);
    assertTrue(listed.contains(PersonaRotation.activePersona()), "and the active one: " + listed);
  }

  // ---------- the 10 minute cooldown ----------

  /** Two changes back to back: the second is refused with the time left, and changes nothing. */
  @Test
  void secondChangeInsideTenMinutesIsRefused() {
    final List<String> roster = PersonaStore.available();
    assumeTrue(roster.size() >= 2, "needs two personas to switch between");

    assertEquals(PersonaRotation.Status.CHANGED, PersonaRotation.setByUser(roster.get(0)).status());

    final PersonaRotation.Change second = PersonaRotation.setByUser(roster.get(1));
    assertEquals(PersonaRotation.Status.COOLDOWN, second.status());
    assertTrue(!second.remaining().isZero() && !second.remaining().isNegative(),
        "a refusal must say how long is left, got " + second.remaining());
    assertTrue(second.remaining().compareTo(PersonaRotation.USER_CHANGE_COOLDOWN) <= 0);
    assertEquals(roster.get(0), PersonaRotation.activePersona(),
        "a refused change must not swap the character");

    final String result = DiscordCommandExecutor.executeSetPersona(nameCmd(roster.get(1)));
    assertTrue(result.contains("cooldown"), "the action should say so: " + result);
    assertEquals(roster.get(0), PersonaRotation.activePersona());
  }

  /**
   * The cooldown is global and on disk, not session memory: restarting the bot (or opening a new
   * chat) must not hand anyone a fresh allowance, which is the whole case it exists for.
   */
  @Test
  void cooldownSurvivesARestart() {
    final List<String> roster = PersonaStore.available();
    assumeTrue(roster.size() >= 2);

    PersonaRotation.setByUser(roster.get(0));
    simulateRestart();

    assertTrue(!PersonaRotation.cooldownRemaining().isZero(),
        "the cooldown must still be running after a restart");
    assertEquals(PersonaRotation.Status.COOLDOWN, PersonaRotation.setByUser(roster.get(1)).status());
    assertEquals(roster.get(0), PersonaRotation.activePersona());
  }

  /** Once the ten minutes are up, the next request goes through. */
  @Test
  void changeIsAllowedAgainOnceTheCooldownHasElapsed() throws IOException {
    final List<String> roster = PersonaStore.available();
    assumeTrue(roster.size() >= 2);

    final long elevenMinutesAgo =
        System.currentTimeMillis() - Duration.ofMinutes(11).toMillis();
    Files.writeString(store, "{\"persona\":\"" + roster.get(0) + "\",\"day\":\""
        + PersonaRotation.personaDay(ZonedDateTime.now(PersonaRotation.ZONE))
        + "\",\"lastUserChangeAt\":" + elevenMinutesAgo + "}", StandardCharsets.UTF_8);
    simulateRestart();

    assertEquals(Duration.ZERO, PersonaRotation.cooldownRemaining());
    assertEquals(PersonaRotation.Status.CHANGED, PersonaRotation.setByUser(roster.get(1)).status());
    assertEquals(roster.get(1), PersonaRotation.activePersona());
    assertNotEquals(roster.get(0), PersonaRotation.activePersona());
  }

  /** What the user is actually told when they're too early. */
  @Test
  void remainingTimeIsRenderedForHumans() {
    assertEquals("9m 30s", PersonaRotation.describe(Duration.ofSeconds(570)));
    assertEquals("0m 5s", PersonaRotation.describe(Duration.ofSeconds(5)));
    assertEquals("0m 0s", PersonaRotation.describe(Duration.ZERO));
  }

  private static ZonedDateTime dateTime(final String localIso) {
    return java.time.LocalDateTime.parse(localIso).atZone(PersonaRotation.ZONE);
  }

  private static JsonObject nameCmd(final String name) {
    final JsonObject cmd = new JsonObject();
    cmd.addProperty("name", name);
    return cmd;
  }

  
  @Test
  void pinnedPersonaOutranksTheDailyRollAndSetPersona() {
    final String pin = PersonaStore.installed().get(0);
    PersonaRotation.pin(pin);
    assertEquals(pin, PersonaRotation.pinnedPersona());
    assertEquals(pin, PersonaRotation.activePersona());

    PersonaRotation.rotate();
    assertEquals(pin, PersonaRotation.activePersona(), "the 5am roll moved a pinned roster");

    final String other = PersonaStore.installed().stream()
        .filter(n -> !n.equals(pin)).findFirst().orElseThrow();
    final PersonaRotation.Change change = PersonaRotation.setByUser(other);
    assertEquals(PersonaRotation.Status.PINNED, change.status());
    assertEquals(pin, PersonaRotation.activePersona());
  }

  
  @Test
  void pinByUserResolvesNamesAndStopsTheDailyRoll() {
    final String target = PersonaStore.installed().get(0);
    PersonaRotation.setByUser(PersonaStore.installed().get(1));

    final PersonaRotation.Change change =
        PersonaRotation.pinByUser(PersonaStore.displayName(target));

    assertEquals(PersonaRotation.Status.CHANGED, change.status());
    assertEquals(target, change.persona());
    assertEquals(target, PersonaRotation.pinnedPersona(), "the chat request did not pin");
    PersonaRotation.rotate();
    assertEquals(target, PersonaRotation.activePersona(), "the 5am roll moved a chat-pinned roster");
  }

  /** A pin request for a character that does not exist changes nothing. */
  @Test
  void pinByUserRejectsAnUnknownName() {
    final PersonaRotation.Change change = PersonaRotation.pinByUser("nobody-by-that-name");
    assertEquals(PersonaRotation.Status.UNKNOWN, change.status());
    assertNull(PersonaRotation.pinnedPersona());
  }

  
  @Test
  void pinningTurnsKillVotesOffAndDropsTheTallyFromTheFooter() {
    assertTrue(PersonaStore.killVotesEnabled(), "votes should be on with no pin");
    final String pin = PersonaStore.installed().get(0);
    PersonaRotation.pin(pin);
    assertFalse(PersonaStore.killVotesEnabled());
    final String footer = PersonaStore.footerLine(pin);
    assertFalse(footer.contains(PersonaStore.KILL_EMOJI), footer);
    assertEquals(PersonaStore.FOOTER_PREFIX + PersonaStore.displayName(pin), footer);
  }

  /** A pin survives a restart, and releasing it hands the roster back to the rotation. */
  @Test
  void pinSurvivesRestartAndUnpinReleasesIt() {
    final String pin = PersonaStore.installed().get(0);
    PersonaRotation.pin(pin);
    simulateRestart();
    assertEquals(pin, PersonaRotation.pinnedPersona());
    PersonaRotation.unpin();
    assertNull(PersonaRotation.pinnedPersona());
    assertTrue(PersonaStore.killVotesEnabled());
  }

  
  @Test
  void unpinRollsOffThePinnedCharacterAndDropsSessionBinds() {
    final String pin = PersonaStore.installed().get(0);
    PersonaRotation.pin(pin);
    assertEquals(pin, PersonaStore.pick("sess-unpin"), "the pinned chat should be wearing the pin");

    PersonaRotation.unpin();

    assertNull(PersonaRotation.pinnedPersona());
    assertNotEquals(pin, PersonaRotation.activePersona(), "unpin left the pinned character active");
    assertNull(PersonaStore.boundPersona("sess-unpin"), "unpin did not drop session binds");
    assertNotEquals(pin, PersonaStore.pick("sess-unpin"), "a bound chat kept the pinned character");
  }

  
  @Test
  void unpinnedRosterRotatesAndAcceptsSetPersonaAgain() {
    PersonaRotation.pin(PersonaStore.installed().get(0));
    PersonaRotation.unpin();

    assertTrue(PersonaStore.killVotesEnabled(), "kill votes stayed off after the pin was released");

    final String requested = PersonaStore.installed().stream()
        .filter(n -> !n.equals(PersonaRotation.activePersona())).findFirst().orElseThrow();
    final PersonaRotation.Change change = PersonaRotation.setByUser(requested);
    assertEquals(PersonaRotation.Status.CHANGED, change.status(), "set_persona is still refused");
    assertEquals(requested, PersonaRotation.activePersona());

    PersonaStore.bind("sess-rotate", requested);
    PersonaRotation.rotate();
    assertNotNull(PersonaRotation.activePersona(), "the roll produced no character");
    // Not "a different name" - the roll may legitimately land on the same one. What has to hold is
    // that the old bind is gone, so the session resolves through the roll instead of around it.
    assertNull(PersonaStore.boundPersona("sess-rotate"), "rotate left a session bound");
    assertEquals(PersonaRotation.activePersona(), PersonaStore.pick("sess-rotate"));
  }

  
  @Test
  void footerCanBeSwitchedOffAndBackOnWithoutBreakingOldMessages() {
    final String name = PersonaStore.installed().get(0);
    PersonaStore.bind("sess-f", name);
    assertTrue(PersonaRotation.footerEnabled(), "footer defaults to on when the file says nothing");
    assertTrue(PersonaStore.appendPersonaFooter("an answer", "sess-f").contains("-# persona: "));

    PersonaRotation.setFooterEnabled(false);
    assertEquals("an answer", PersonaStore.appendPersonaFooter("an answer", "sess-f"));
    // A message posted while it was on still parses, so a tally can still be rewritten into it.
    final String old = "an answer\n" + PersonaStore.footerLine(name);
    assertEquals(PersonaStore.displayName(name), PersonaStore.personaNameInFooter(old));

    simulateRestart();
    assertFalse(PersonaRotation.footerEnabled(), "the choice did not survive a restart");
    PersonaRotation.setFooterEnabled(true);
    PersonaStore.bind("sess-f", name); // a restart drops session pins along with everything else
    assertTrue(PersonaStore.appendPersonaFooter("an answer", "sess-f").contains("-# persona: "));
  }

  
  @Test
  void theOwnersSwapHoldsUntilTheyChangeIt() {
    final List<String> roster = PersonaStore.available();
    assumeTrue(roster.size() >= 2);
    DiscordCommandExecutor.executeSetPersona(nameCmd(roster.get(0)), true);
    PersonaRotation.rotate();
    simulateRestart();
    assertEquals(roster.get(0), PersonaRotation.activePersona());
    // No cooldown and no "pinned" refusal for the person who chose it.
    DiscordCommandExecutor.executeSetPersona(nameCmd(roster.get(1)), true);
    assertEquals(roster.get(1), PersonaRotation.activePersona());
    assertTrue(DiscordCommandExecutor.executeSetPersona(nameCmd(roster.get(0)), false).contains("pinned"));
  }
}
