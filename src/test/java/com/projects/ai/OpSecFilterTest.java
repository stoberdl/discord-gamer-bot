package com.projects.ai;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Covers OpSecFilter's regex/keyword detection: positive matches for each risk category
 * (address, school/neighborhood, empty-home schedule, name+location) and negative cases from
 * ordinary gaming chat that must NOT trip the filter.
 */
class OpSecFilterTest {

  // --- Address ---

  @Test
  void streetAddressShapeIsRisky() {
    assertTrue(OpSecFilter.isRisky("come by 742 Evergreen Terrace later"));
    assertTrue(OpSecFilter.isAddressRisk("come by 742 Evergreen Terrace later"));
  }

  @Test
  void explicitAddressDisclosureIsRisky() {
    assertTrue(OpSecFilter.isRisky("my address is 456 Oak Avenue"));
    assertTrue(OpSecFilter.isRisky("i live at the corner apartment on 5th"));
  }

  // --- School / neighborhood ---

  @Test
  void mySchoolIsDisclosureIsRisky() {
    assertTrue(OpSecFilter.isRisky("my school is Lincoln High"));
    assertTrue(OpSecFilter.isSchoolOrNeighborhoodRisk("my school is Lincoln High"));
  }

  @Test
  void iGoToSchoolDisclosureIsRisky() {
    assertTrue(OpSecFilter.isRisky("i go to Lincoln High School"));
    assertTrue(OpSecFilter.isRisky("i go to roosevelt middle school"));
  }

  @Test
  void namedSchoolMentionIsRisky() {
    assertTrue(OpSecFilter.isRisky("Roosevelt High School is having a pep rally today"));
  }

  @Test
  void neighborhoodDisclosureIsRisky() {
    assertTrue(OpSecFilter.isRisky("my neighborhood is Maple Heights"));
    assertTrue(OpSecFilter.isRisky("i live in Maple Heights now"));
  }

  // --- Schedule revealing an empty home ---

  @Test
  void parentsOutOfTownIsRisky() {
    assertTrue(OpSecFilter.isRisky("my parents are out of town this weekend"));
    assertTrue(OpSecFilter.isScheduleRisk("my parents are out of town this weekend"));
  }

  @Test
  void homeAloneUntilIsRisky() {
    assertTrue(OpSecFilter.isRisky("im home alone until 9 tonight"));
  }

  @Test
  void nobodyHomeIsRisky() {
    assertTrue(OpSecFilter.isRisky("nobody's home right now"));
  }

  @Test
  void emptyHouseIsRisky() {
    assertTrue(OpSecFilter.isRisky("house is empty for the whole week"));
    assertTrue(OpSecFilter.isRisky("empty house until sunday, come through"));
  }

  // --- Name tied to a location ---

  @Test
  void nameWithAddressIsRisky() {
    assertTrue(OpSecFilter.isRisky("my name is Jake and i live at 123 Main Street"));
    assertTrue(OpSecFilter.isNameLocationRisk("my name is Jake and i live at 123 Main Street"));
  }

  @Test
  void nameWithSchoolIsRisky() {
    assertTrue(OpSecFilter.isRisky("im Jake Smith, i go to Lincoln High School"));
  }

  // --- Negative cases: ordinary gaming chat must not trip the filter ---

  @Test
  void normalGamingChatIsNotRisky() {
    assertFalse(OpSecFilter.isRisky("we should queue up for ranked tonight"));
    assertFalse(OpSecFilter.isRisky("that fight was so close, i almost had it"));
    assertFalse(OpSecFilter.isRisky("my jungler has done less for me than my father"));
    assertFalse(OpSecFilter.isRisky("meet me at mid lane in 30 seconds"));
    assertFalse(OpSecFilter.isRisky("1st place finish, we're actually good"));
  }

  @Test
  void genericHighSchoolMentionIsNotRisky() {
    assertFalse(OpSecFilter.isRisky("since high school i've been hardstuck emerald"));
    assertFalse(OpSecFilter.isRisky("this reminds me of high school gym class"));
  }

  @Test
  void idiomaticILiveInIsNotRisky() {
    assertFalse(OpSecFilter.isRisky("i live in constant fear of getting jungle diffed"));
    assertFalse(OpSecFilter.isRisky("i live in denial about my kda"));
  }

  @Test
  void goingHomeIsNotRisky() {
    assertFalse(OpSecFilter.isRisky("i'm going home after this game"));
    assertFalse(OpSecFilter.isRisky("my house rule is no smurfing"));
  }

  @Test
  void nullAndEmptyAreNotRisky() {
    assertFalse(OpSecFilter.isRisky(null));
    assertFalse(OpSecFilter.isRisky(""));
  }
}
