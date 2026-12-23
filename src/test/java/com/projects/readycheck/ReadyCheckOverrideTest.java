package com.projects.readycheck;

import static org.junit.jupiter.api.Assertions.*;

import com.projects.ReadyCheckManager;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class ReadyCheckOverrideTest {

    private static final String OVERRIDE_CHANNEL = "1094773741977600004";
    private static final String TEST_CHANNEL = "1094773741977600063";
    private static final String OWNER_ID = "100000000000000001";
    private static final String SIXTEAR_ID = "100000000000000023";
    private static final String MEMBER3_ID = "100000000000000018";
    private static final String RANDOM_USER = "999828121190400054";

    @Test
    @DisplayName("Member3 in override channel triggers override")
    void member3InOverrideChannel() {
        ReadyCheckManager.SavedReadyCheck result =
                ReadyCheckOverride.getOverride(OVERRIDE_CHANNEL, MEMBER3_ID);
        assertNotNull(result);
    }

    @Test
    @DisplayName("Owner in override channel triggers override")
    void ownerInOverrideChannel() {
        ReadyCheckManager.SavedReadyCheck result =
                ReadyCheckOverride.getOverride(OVERRIDE_CHANNEL, OWNER_ID);
        assertNotNull(result);
    }

    @Test
    @DisplayName("member2 in override channel triggers override")
    void sixTearInOverrideChannel() {
        ReadyCheckManager.SavedReadyCheck result =
                ReadyCheckOverride.getOverride(OVERRIDE_CHANNEL, SIXTEAR_ID);
        assertNotNull(result);
    }

    @Test
    @DisplayName("Random user in override channel does NOT trigger override")
    void randomUserInOverrideChannel() {
        ReadyCheckManager.SavedReadyCheck result =
                ReadyCheckOverride.getOverride(OVERRIDE_CHANNEL, RANDOM_USER);
        assertNull(result);
    }

    @Test
    @DisplayName("Override user in test channel does NOT trigger override")
    void overrideUserInTestChannel() {
        assertNull(ReadyCheckOverride.getOverride(TEST_CHANNEL, MEMBER3_ID));
        assertNull(ReadyCheckOverride.getOverride(TEST_CHANNEL, OWNER_ID));
        assertNull(ReadyCheckOverride.getOverride(TEST_CHANNEL, SIXTEAR_ID));
    }

    @Test
    @DisplayName("Override contains exactly the 3 designated users")
    void overrideHasExactlyThreeUsers() {
        ReadyCheckManager.SavedReadyCheck result =
                ReadyCheckOverride.getOverride(OVERRIDE_CHANNEL, MEMBER3_ID);
        assertNotNull(result);
        assertEquals(
                List.of(OWNER_ID, SIXTEAR_ID, MEMBER3_ID),
                result.getUserIds());
    }

    @Test
    @DisplayName("League channel adds member4 to the usual three, and only there")
    void leagueChannelAddsMember4() {
        final String league = "1495574721331200020";
        final String viral = "100000000000000021";
        for (final String starter : List.of(OWNER_ID, SIXTEAR_ID, MEMBER3_ID)) {
            assertEquals(
                    List.of(OWNER_ID, SIXTEAR_ID, MEMBER3_ID, viral),
                    ReadyCheckOverride.getOverride(league, starter).getUserIds());
            assertFalse(ReadyCheckOverride.getOverride(OVERRIDE_CHANNEL, starter)
                    .getUserIds().contains(viral));
            assertNull(ReadyCheckOverride.getOverride(TEST_CHANNEL, starter));
        }
        assertNull(ReadyCheckOverride.getOverride(league, viral));
        assertNull(ReadyCheckOverride.getOverride(league, RANDOM_USER));
    }

    @Test
    @DisplayName("Override is user-based")
    void overrideIsUserBased() {
        ReadyCheckManager.SavedReadyCheck result =
                ReadyCheckOverride.getOverride(OVERRIDE_CHANNEL, MEMBER3_ID);
        assertNotNull(result);
        assertTrue(result.isUserBased());
    }

    @Test
    @DisplayName("All 3 users get the same override config")
    void allUsersGetSameConfig() {
        ReadyCheckManager.SavedReadyCheck r1 =
                ReadyCheckOverride.getOverride(OVERRIDE_CHANNEL, OWNER_ID);
        ReadyCheckManager.SavedReadyCheck r2 =
                ReadyCheckOverride.getOverride(OVERRIDE_CHANNEL, SIXTEAR_ID);
        ReadyCheckManager.SavedReadyCheck r3 =
                ReadyCheckOverride.getOverride(OVERRIDE_CHANNEL, MEMBER3_ID);

        assertEquals(r1.getUserIds(), r2.getUserIds());
        assertEquals(r2.getUserIds(), r3.getUserIds());
        assertTrue(r1.isUserBased());
        assertTrue(r2.isUserBased());
    }

    @Test
    @DisplayName("Empty string inputs return null")
    void emptyInputsReturnNull() {
        assertNull(ReadyCheckOverride.getOverride("", MEMBER3_ID));
        assertNull(ReadyCheckOverride.getOverride(OVERRIDE_CHANNEL, ""));
        assertNull(ReadyCheckOverride.getOverride("", ""));
    }
}
