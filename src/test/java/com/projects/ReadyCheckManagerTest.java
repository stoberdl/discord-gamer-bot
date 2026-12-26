package com.projects;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Member;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * Tests for ReadyCheckManager core lifecycle: creation, state transitions,
 * completion detection, and lookups. Runs without JDA/Discord - uses mocked Members.
 *
 * If any of these fail on rebuild, the ready check system is broken.
 */
class ReadyCheckManagerTest {

    private static final String GUILD_ID = "110890686873600046";
    private static final String CHANNEL_ID = "222143761612800047";
    private static final String INITIATOR_ID = "333034448486400048";
    private static final String USER_A = "444287523225600049";
    private static final String USER_B = "555540597964800050";
    private static final String USER_C = "666431284838400051";

    @BeforeEach
    @AfterEach
    void clearActiveReadyChecks() throws Exception {
        // Clear the static activeReadyChecks map between tests
        Field field = ReadyCheckManager.class.getDeclaredField("activeReadyChecks");
        field.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<String, ReadyCheckManager.ReadyCheck> map =
            (Map<String, ReadyCheckManager.ReadyCheck>) field.get(null);
        map.clear();
    }

    private Member mockMember(String id) {
        Member m = mock(Member.class);
        when(m.getId()).thenReturn(id);
        return m;
    }

    private String createTestReadyCheck(String... targetUserIds) {
        List<Member> targets = java.util.Arrays.stream(targetUserIds)
            .map(this::mockMember)
            .toList();
        return ReadyCheckManager.createUserReadyCheck(GUILD_ID, CHANNEL_ID, INITIATOR_ID, targets);
    }

    // ---- Creation ----

    @Nested
    @DisplayName("Ready Check Creation")
    class Creation {

        @Test
        @DisplayName("createUserReadyCheck returns non-null ID")
        void createsWithId() {
            String id = createTestReadyCheck(USER_A, USER_B);
            assertNotNull(id);
            assertFalse(id.isBlank());
        }

        @Test
        @DisplayName("Created check is stored in activeReadyChecks")
        void storedInMap() {
            String id = createTestReadyCheck(USER_A);
            assertNotNull(ReadyCheckManager.getActiveReadyCheck(id));
        }

        @Test
        @DisplayName("Initiator is auto-marked ready on creation")
        void initiatorAutoReady() {
            String id = createTestReadyCheck(USER_A, USER_B);
            ReadyCheckManager.ReadyCheck rc = ReadyCheckManager.getActiveReadyCheck(id);
            assertTrue(rc.getReadyUsers().contains(INITIATOR_ID));
        }

        @Test
        @DisplayName("Initiator is added to target users")
        void initiatorInTargets() {
            String id = createTestReadyCheck(USER_A);
            ReadyCheckManager.ReadyCheck rc = ReadyCheckManager.getActiveReadyCheck(id);
            assertTrue(rc.getTargetUsers().contains(INITIATOR_ID));
        }

        @Test
        @DisplayName("Target users are stored correctly")
        void targetUsersStored() {
            String id = createTestReadyCheck(USER_A, USER_B, USER_C);
            ReadyCheckManager.ReadyCheck rc = ReadyCheckManager.getActiveReadyCheck(id);
            assertTrue(rc.getTargetUsers().contains(USER_A));
            assertTrue(rc.getTargetUsers().contains(USER_B));
            assertTrue(rc.getTargetUsers().contains(USER_C));
        }

        @Test
        @DisplayName("New check has ACTIVE status")
        void activeStatus() {
            String id = createTestReadyCheck(USER_A);
            ReadyCheckManager.ReadyCheck rc = ReadyCheckManager.getActiveReadyCheck(id);
            assertEquals(ReadyCheckManager.ReadyCheckStatus.ACTIVE, rc.getStatus());
        }

        @Test
        @DisplayName("New check has correct guild and channel IDs")
        void guildAndChannel() {
            String id = createTestReadyCheck(USER_A);
            ReadyCheckManager.ReadyCheck rc = ReadyCheckManager.getActiveReadyCheck(id);
            assertEquals(GUILD_ID, rc.getGuildId());
            assertEquals(CHANNEL_ID, rc.getChannelId());
            assertEquals(INITIATOR_ID, rc.getInitiatorId());
        }

        @Test
        @DisplayName("Style is assigned on creation")
        void hasStyle() {
            String id = createTestReadyCheck(USER_A);
            ReadyCheckManager.ReadyCheck rc = ReadyCheckManager.getActiveReadyCheck(id);
            assertNotNull(rc.getStyle());
            assertNotNull(rc.getStyle().title);
            assertNotNull(rc.getStyle().readyEmoji);
        }

        @Test
        @DisplayName("Empty sets for passed, maybe, scheduled on creation")
        void emptySetsOnCreation() {
            String id = createTestReadyCheck(USER_A, USER_B);
            ReadyCheckManager.ReadyCheck rc = ReadyCheckManager.getActiveReadyCheck(id);
            assertTrue(rc.getPassedUsers().isEmpty());
            assertTrue(rc.getMaybeUsers().isEmpty());
            assertTrue(rc.getScheduledUsers().isEmpty());
        }
    }

    // ---- User State Transitions ----

    @Nested
    @DisplayName("markUserReady")
    class MarkReady {

        @Test
        @DisplayName("Marks user as ready")
        void marksReady() {
            String id = createTestReadyCheck(USER_A);
            ReadyCheckManager.markUserReady(id, USER_A);
            ReadyCheckManager.ReadyCheck rc = ReadyCheckManager.getActiveReadyCheck(id);
            assertTrue(rc.getReadyUsers().contains(USER_A));
        }

        @Test
        @DisplayName("Removes user from passed set when marked ready")
        void removesFromPassed() {
            String id = createTestReadyCheck(USER_A);
            ReadyCheckManager.markUserPassed(id, USER_A);
            assertTrue(ReadyCheckManager.getActiveReadyCheck(id).getPassedUsers().contains(USER_A));

            ReadyCheckManager.markUserReady(id, USER_A);
            ReadyCheckManager.ReadyCheck rc = ReadyCheckManager.getActiveReadyCheck(id);
            assertTrue(rc.getReadyUsers().contains(USER_A));
            assertFalse(rc.getPassedUsers().contains(USER_A));
        }

        @Test
        @DisplayName("No-op on non-existent ready check")
        void noOpNonExistent() {
            // Should not throw
            ReadyCheckManager.markUserReady("fake-id-12345", USER_A);
        }
    }

    @Nested
    @DisplayName("toggleUserReady")
    class ToggleReady {

        @Test
        @DisplayName("Toggle unready user to ready returns true")
        void toggleToReady() {
            String id = createTestReadyCheck(USER_A);
            boolean result = ReadyCheckManager.toggleUserReady(id, USER_A);
            assertTrue(result);
            assertTrue(ReadyCheckManager.getActiveReadyCheck(id).getReadyUsers().contains(USER_A));
        }

        @Test
        @DisplayName("Toggle ready user to unready returns false")
        void toggleToUnready() {
            String id = createTestReadyCheck(USER_A);
            ReadyCheckManager.markUserReady(id, USER_A);

            boolean result = ReadyCheckManager.toggleUserReady(id, USER_A);
            assertFalse(result);
            assertFalse(ReadyCheckManager.getActiveReadyCheck(id).getReadyUsers().contains(USER_A));
        }

        @Test
        @DisplayName("Toggle adds user to target set if not already present")
        void toggleAddsToTargets() {
            String id = createTestReadyCheck(USER_A);
            String newUser = "777684359577600052";
            ReadyCheckManager.toggleUserReady(id, newUser);
            assertTrue(ReadyCheckManager.getActiveReadyCheck(id).getTargetUsers().contains(newUser));
        }

        @Test
        @DisplayName("Toggle removes maybe status and makes ready")
        void toggleRemovesMaybe() {
            String id = createTestReadyCheck(USER_A);
            ReadyCheckManager.markUserMaybe(id, USER_A);
            assertTrue(ReadyCheckManager.getActiveReadyCheck(id).getMaybeUsers().contains(USER_A));

            boolean result = ReadyCheckManager.toggleUserReady(id, USER_A);
            assertTrue(result);
            assertFalse(ReadyCheckManager.getActiveReadyCheck(id).getMaybeUsers().contains(USER_A));
            assertTrue(ReadyCheckManager.getActiveReadyCheck(id).getReadyUsers().contains(USER_A));
        }

        @Test
        @DisplayName("Returns false for non-existent check")
        void returnsFalseNonExistent() {
            assertFalse(ReadyCheckManager.toggleUserReady("fake-id", USER_A));
        }
    }

    @Nested
    @DisplayName("markUserPassed")
    class MarkPassed {

        @Test
        @DisplayName("Marks user as passed")
        void marksPassed() {
            String id = createTestReadyCheck(USER_A);
            ReadyCheckManager.markUserPassed(id, USER_A);
            assertTrue(ReadyCheckManager.getActiveReadyCheck(id).getPassedUsers().contains(USER_A));
        }

        @Test
        @DisplayName("Removes from ready set")
        void removesFromReady() {
            String id = createTestReadyCheck(USER_A);
            ReadyCheckManager.markUserReady(id, USER_A);
            ReadyCheckManager.markUserPassed(id, USER_A);
            ReadyCheckManager.ReadyCheck rc = ReadyCheckManager.getActiveReadyCheck(id);
            assertFalse(rc.getReadyUsers().contains(USER_A));
            assertTrue(rc.getPassedUsers().contains(USER_A));
        }

        @Test
        @DisplayName("Removes from maybe set")
        void removesFromMaybe() {
            String id = createTestReadyCheck(USER_A);
            ReadyCheckManager.markUserMaybe(id, USER_A);
            ReadyCheckManager.markUserPassed(id, USER_A);
            ReadyCheckManager.ReadyCheck rc = ReadyCheckManager.getActiveReadyCheck(id);
            assertFalse(rc.getMaybeUsers().contains(USER_A));
            assertTrue(rc.getPassedUsers().contains(USER_A));
        }

        @Test
        @DisplayName("Adds user to target set")
        void addsToTargets() {
            String id = createTestReadyCheck(USER_A);
            String newUser = "888575046451200053";
            ReadyCheckManager.markUserPassed(id, newUser);
            assertTrue(ReadyCheckManager.getActiveReadyCheck(id).getTargetUsers().contains(newUser));
        }
    }

    @Nested
    @DisplayName("unmarkUserPassed")
    class UnmarkPassed {

        @Test
        @DisplayName("Removes user from passed set")
        void removesPassed() {
            String id = createTestReadyCheck(USER_A);
            ReadyCheckManager.markUserPassed(id, USER_A);
            assertTrue(ReadyCheckManager.getActiveReadyCheck(id).getPassedUsers().contains(USER_A));

            ReadyCheckManager.unmarkUserPassed(id, USER_A);
            assertFalse(ReadyCheckManager.getActiveReadyCheck(id).getPassedUsers().contains(USER_A));
        }

        @Test
        @DisplayName("No-op on non-existent check")
        void noOpNonExistent() {
            ReadyCheckManager.unmarkUserPassed("fake-id", USER_A);
            // Should not throw
        }
    }

    @Nested
    @DisplayName("markUserMaybe")
    class MarkMaybe {

        @Test
        @DisplayName("Marks user as maybe")
        void marksMaybe() {
            String id = createTestReadyCheck(USER_A);
            ReadyCheckManager.markUserMaybe(id, USER_A);
            assertTrue(ReadyCheckManager.getActiveReadyCheck(id).getMaybeUsers().contains(USER_A));
        }

        @Test
        @DisplayName("Removes from ready set")
        void removesFromReady() {
            String id = createTestReadyCheck(USER_A);
            ReadyCheckManager.markUserReady(id, USER_A);
            ReadyCheckManager.markUserMaybe(id, USER_A);
            ReadyCheckManager.ReadyCheck rc = ReadyCheckManager.getActiveReadyCheck(id);
            assertFalse(rc.getReadyUsers().contains(USER_A));
            assertTrue(rc.getMaybeUsers().contains(USER_A));
        }

        @Test
        @DisplayName("Removes from passed set")
        void removesFromPassed() {
            String id = createTestReadyCheck(USER_A);
            ReadyCheckManager.markUserPassed(id, USER_A);
            ReadyCheckManager.markUserMaybe(id, USER_A);
            ReadyCheckManager.ReadyCheck rc = ReadyCheckManager.getActiveReadyCheck(id);
            assertFalse(rc.getPassedUsers().contains(USER_A));
            assertTrue(rc.getMaybeUsers().contains(USER_A));
        }
    }

    // ---- Completion Detection ----

    @Nested
    @DisplayName("Completion Detection")
    class Completion {

        @Test
        @DisplayName("Not all ready when target users haven't responded")
        void notAllReady() {
            String id = createTestReadyCheck(USER_A, USER_B);
            // Only initiator is ready (auto-marked)
            assertFalse(ReadyCheckManager.checkIfAllReady(id));
        }

        @Test
        @DisplayName("All ready when every user is ready")
        void allReady() {
            String id = createTestReadyCheck(USER_A, USER_B);
            ReadyCheckManager.markUserReady(id, USER_A);
            ReadyCheckManager.markUserReady(id, USER_B);
            assertTrue(ReadyCheckManager.checkIfAllReady(id));
        }

        @Test
        @DisplayName("Maybe counts as ready for completion")
        void maybeCountsAsReady() {
            String id = createTestReadyCheck(USER_A);
            ReadyCheckManager.markUserMaybe(id, USER_A);
            // Initiator is ready, USER_A is maybe - should complete
            assertTrue(ReadyCheckManager.checkIfAllReady(id));
        }

        @Test
        @DisplayName("A pass blocks completion (owner 2026-10-26: require all to pass)")
        void passedBlocksCompletion() {
            String id = createTestReadyCheck(USER_A, USER_B);
            ReadyCheckManager.markUserPassed(id, USER_A);
            ReadyCheckManager.markUserReady(id, USER_B);
            // Initiator ready, USER_B ready, USER_A passed - not complete
            assertFalse(ReadyCheckManager.checkIfAllReady(id));
            assertTrue(ReadyCheckManager.isReadyCheckOngoing(id));
            // passer changes mind and readies up - now it completes
            ReadyCheckManager.markUserReady(id, USER_A);
            assertTrue(ReadyCheckManager.checkIfAllReady(id));
        }

        @Test
        @DisplayName("Single user check completes immediately (initiator auto-ready)")
        void singleUserAutoComplete() {
            // Initiator is the only person and auto-marked ready
            // With no target members, just the initiator
            List<Member> noTargets = List.of();
            String id = ReadyCheckManager.createUserReadyCheck(
                GUILD_ID, CHANNEL_ID, INITIATOR_ID, noTargets);
            assertTrue(ReadyCheckManager.checkIfAllReady(id));
        }

        @Test
        @DisplayName("Everyone else passing does not complete the check")
        void allPassedIsNotComplete() {
            String id = createTestReadyCheck(USER_A);
            // Initiator is ready. USER_A passes.
            ReadyCheckManager.markUserPassed(id, USER_A);
            assertFalse(ReadyCheckManager.checkIfAllReady(id));
        }

        @Test
        @DisplayName("Returns false for non-existent check ID")
        void falseForNonExistent() {
            assertFalse(ReadyCheckManager.checkIfAllReady("nonexistent-id"));
        }
    }

    // ---- cancelReadyCheck ----

    @Nested
    @DisplayName("cancelReadyCheck")
    class CancelReadyCheck {

        // Guild lookup returns null, so cancelReadyCheck skips the Discord edit and we can
        // assert the state/cleanup logic without JDA.
        private JDA mockJda() {
            return mock(JDA.class);
        }

        @Test
        @DisplayName("Removes the check from the active map")
        void removesFromActiveMap() {
            String id = createTestReadyCheck(USER_A, USER_B);
            ReadyCheckManager.cancelReadyCheck(id, mockJda());
            assertNull(ReadyCheckManager.getActiveReadyCheck(id));
        }

        @Test
        @DisplayName("Marks the check COMPLETED")
        void marksCompleted() {
            String id = createTestReadyCheck(USER_A);
            ReadyCheckManager.ReadyCheck rc = ReadyCheckManager.getActiveReadyCheck(id);
            ReadyCheckManager.cancelReadyCheck(id, mockJda());
            assertEquals(ReadyCheckManager.ReadyCheckStatus.COMPLETED, rc.getStatus());
        }

        @Test
        @DisplayName("Cancelled check is no longer ongoing or findable in channel")
        void noLongerActive() {
            String id = createTestReadyCheck(USER_A, USER_B);
            ReadyCheckManager.cancelReadyCheck(id, mockJda());
            assertFalse(ReadyCheckManager.isReadyCheckOngoing(id));
            assertNull(ReadyCheckManager.findActiveReadyCheckInChannel(GUILD_ID, CHANNEL_ID));
        }

        @Test
        @DisplayName("No-op on non-existent check")
        void noOpNonExistent() {
            assertDoesNotThrow(() -> ReadyCheckManager.cancelReadyCheck("fake-id", mockJda()));
        }
    }

    // ---- isReadyCheckOngoing ----

    @Nested
    @DisplayName("isReadyCheckOngoing")
    class Ongoing {

        @Test
        @DisplayName("Returns true when check is not yet complete")
        void trueWhenOngoing() {
            String id = createTestReadyCheck(USER_A, USER_B);
            assertTrue(ReadyCheckManager.isReadyCheckOngoing(id));
        }

        @Test
        @DisplayName("Returns false when all are ready")
        void falseWhenComplete() {
            String id = createTestReadyCheck(USER_A);
            ReadyCheckManager.markUserReady(id, USER_A);
            assertFalse(ReadyCheckManager.isReadyCheckOngoing(id));
        }

        @Test
        @DisplayName("Returns false for non-existent ID")
        void falseForNonExistent() {
            assertFalse(ReadyCheckManager.isReadyCheckOngoing("fake-id"));
        }
    }

    // ---- Channel Lookup ----

    @Nested
    @DisplayName("findActiveReadyCheckInChannel")
    class ChannelLookup {

        @Test
        @DisplayName("Finds active check in channel")
        void findsInChannel() {
            String id = createTestReadyCheck(USER_A, USER_B);
            String found = ReadyCheckManager.findActiveReadyCheckInChannel(GUILD_ID, CHANNEL_ID);
            assertEquals(id, found);
        }

        @Test
        @DisplayName("Returns null for wrong channel")
        void nullForWrongChannel() {
            createTestReadyCheck(USER_A);
            assertNull(ReadyCheckManager.findActiveReadyCheckInChannel(GUILD_ID, "999828121190400054"));
        }

        @Test
        @DisplayName("Returns null for wrong guild")
        void nullForWrongGuild() {
            createTestReadyCheck(USER_A);
            assertNull(ReadyCheckManager.findActiveReadyCheckInChannel("999828121190400054", CHANNEL_ID));
        }

        @Test
        @DisplayName("Does not return completed checks")
        void skipsCompleted() {
            String id = createTestReadyCheck(USER_A);
            ReadyCheckManager.markUserReady(id, USER_A);
            // All ready now - check is "complete" from ongoing perspective
            assertNull(ReadyCheckManager.findActiveReadyCheckInChannel(GUILD_ID, CHANNEL_ID));
        }
    }

    // ---- addUserToReadyCheck ----

    @Nested
    @DisplayName("addUserToReadyCheck")
    class AddUserToReadyCheck {
        @Test
        void addsNewUserAndBlocksCompletion() {
            String id = createTestReadyCheck(USER_A);
            assertTrue(ReadyCheckManager.addUserToReadyCheck(id, USER_B));
            assertTrue(ReadyCheckManager.getActiveReadyCheck(id).getTargetUsers().contains(USER_B));
        }

        @Test
        void rejectsExistingInitiatorAndMissingCheck() {
            String id = createTestReadyCheck(USER_A);
            assertFalse(ReadyCheckManager.addUserToReadyCheck(id, USER_A));
            assertFalse(ReadyCheckManager.addUserToReadyCheck(id, INITIATOR_ID));
            assertFalse(ReadyCheckManager.addUserToReadyCheck("fake-id", USER_B));
        }
    }

    // ---- ensureUserInReadyCheck ----

    @Nested
    @DisplayName("ensureUserInReadyCheck")
    class EnsureUser {

        @Test
        @DisplayName("Adds user to target set")
        void addsToTargets() {
            String id = createTestReadyCheck(USER_A);
            String newUser = "999828121190400054";
            ReadyCheckManager.ensureUserInReadyCheck(id, newUser);
            assertTrue(ReadyCheckManager.getActiveReadyCheck(id).getTargetUsers().contains(newUser));
        }

        @Test
        @DisplayName("Idempotent - adding existing user is safe")
        void idempotent() {
            String id = createTestReadyCheck(USER_A);
            ReadyCheckManager.ensureUserInReadyCheck(id, USER_A);
            // Should not throw or duplicate
            assertTrue(ReadyCheckManager.getActiveReadyCheck(id).getTargetUsers().contains(USER_A));
        }

        @Test
        @DisplayName("No-op on non-existent check")
        void noOpNonExistent() {
            ReadyCheckManager.ensureUserInReadyCheck("fake-id", USER_A);
        }
    }

    // ---- ReadyCheck inner class ----

    @Nested
    @DisplayName("ReadyCheck Data Class")
    class ReadyCheckData {

        @Test
        @DisplayName("Constructor sets all fields correctly")
        void constructorFields() {
            ReadyCheckManager.ReadyCheck rc = new ReadyCheckManager.ReadyCheck(
                "test-id", GUILD_ID, CHANNEL_ID, INITIATOR_ID, null,
                List.of(USER_A, USER_B));
            assertEquals("test-id", rc.getId());
            assertEquals(GUILD_ID, rc.getGuildId());
            assertEquals(CHANNEL_ID, rc.getChannelId());
            assertEquals(INITIATOR_ID, rc.getInitiatorId());
            assertNull(rc.getRoleId());
            assertTrue(rc.getTargetUsers().contains(USER_A));
            assertTrue(rc.getTargetUsers().contains(USER_B));
            assertEquals(ReadyCheckManager.ReadyCheckStatus.ACTIVE, rc.getStatus());
            assertTrue(rc.getCreatedTime() > 0);
        }

        @Test
        @DisplayName("Message ID getters/setters work")
        void messageId() {
            ReadyCheckManager.ReadyCheck rc = new ReadyCheckManager.ReadyCheck(
                "test-id", GUILD_ID, CHANNEL_ID, INITIATOR_ID, null, List.of(USER_A));
            assertNull(rc.getMessageId());
            rc.setMessageId("msg-123");
            assertEquals("msg-123", rc.getMessageId());
        }

        @Test
        @DisplayName("Completion message ID getters/setters work")
        void completionMessageId() {
            ReadyCheckManager.ReadyCheck rc = new ReadyCheckManager.ReadyCheck(
                "test-id", GUILD_ID, CHANNEL_ID, INITIATOR_ID, null, List.of(USER_A));
            assertNull(rc.getCompletionMessageId());
            rc.setCompletionMessageId("cmsg-456");
            assertEquals("cmsg-456", rc.getCompletionMessageId());
        }

        @Test
        @DisplayName("Status transitions work")
        void statusTransition() {
            ReadyCheckManager.ReadyCheck rc = new ReadyCheckManager.ReadyCheck(
                "test-id", GUILD_ID, CHANNEL_ID, INITIATOR_ID, null, List.of(USER_A));
            assertEquals(ReadyCheckManager.ReadyCheckStatus.ACTIVE, rc.getStatus());
            rc.setStatus(ReadyCheckManager.ReadyCheckStatus.COMPLETED);
            assertEquals(ReadyCheckManager.ReadyCheckStatus.COMPLETED, rc.getStatus());
        }

        @Test
        @DisplayName("Recovered flag defaults false")
        void recoveredDefault() {
            ReadyCheckManager.ReadyCheck rc = new ReadyCheckManager.ReadyCheck(
                "test-id", GUILD_ID, CHANNEL_ID, INITIATOR_ID, null, List.of(USER_A));
            assertFalse(rc.isRecovered());
            rc.setRecovered(true);
            assertTrue(rc.isRecovered());
        }
    }

    // ---- SavedReadyCheck ----

    @Nested
    @DisplayName("SavedReadyCheck")
    class SavedCheck {

        @Test
        @DisplayName("User-based saved check stores user IDs")
        void userBased() {
            ReadyCheckManager.SavedReadyCheck saved =
                new ReadyCheckManager.SavedReadyCheck(List.of(USER_A, USER_B), true);
            assertTrue(saved.isUserBased());
            assertEquals(List.of(USER_A, USER_B), saved.getUserIds());
            assertNull(saved.getRoleId());
        }

        @Test
        @DisplayName("Role-based saved check stores role ID")
        void roleBased() {
            ReadyCheckManager.SavedReadyCheck saved =
                new ReadyCheckManager.SavedReadyCheck("role-123", false);
            assertFalse(saved.isUserBased());
            assertEquals("role-123", saved.getRoleId());
            assertNull(saved.getUserIds());
        }
    }

    // ---- ScheduledUser ----

    @Nested
    @DisplayName("ScheduledUser")
    class ScheduledUserTests {

        @Test
        @DisplayName("Cancel with null future does not throw")
        void cancelNullFuture() {
            ReadyCheckManager.ScheduledUser su =
                new ReadyCheckManager.ScheduledUser(System.currentTimeMillis(), null);
            assertDoesNotThrow(su::cancel);
        }

        @Test
        @DisplayName("Stores ready timestamp")
        void storesTimestamp() {
            long ts = System.currentTimeMillis() + 60000;
            ReadyCheckManager.ScheduledUser su =
                new ReadyCheckManager.ScheduledUser(ts, null);
            assertEquals(ts, su.readyTimestamp());
        }
    }

    // ---- Complex Scenarios ----

    @Nested
    @DisplayName("Complex Scenarios")
    class ComplexScenarios {

        @Test
        @DisplayName("Full lifecycle: create -> mark ready -> complete")
        void fullLifecycle() {
            String id = createTestReadyCheck(USER_A, USER_B);

            // Initially only initiator ready
            assertFalse(ReadyCheckManager.checkIfAllReady(id));
            assertTrue(ReadyCheckManager.isReadyCheckOngoing(id));

            // USER_A marks ready
            ReadyCheckManager.markUserReady(id, USER_A);
            assertFalse(ReadyCheckManager.checkIfAllReady(id));

            // USER_B marks ready - should complete
            ReadyCheckManager.markUserReady(id, USER_B);
            assertTrue(ReadyCheckManager.checkIfAllReady(id));
            assertFalse(ReadyCheckManager.isReadyCheckOngoing(id));
        }

        @Test
        @DisplayName("Mixed states: ready + maybe + passed = not complete")
        void mixedStates() {
            String id = createTestReadyCheck(USER_A, USER_B, USER_C);

            // Initiator ready (auto)
            ReadyCheckManager.markUserMaybe(id, USER_A);   // maybe = counts
            ReadyCheckManager.markUserPassed(id, USER_B);   // passed = blocks
            ReadyCheckManager.markUserReady(id, USER_C);    // ready

            assertFalse(ReadyCheckManager.checkIfAllReady(id));
        }

        @Test
        @DisplayName("User toggles ready then passes - not counted as ready")
        void readyThenPass() {
            String id = createTestReadyCheck(USER_A);
            ReadyCheckManager.markUserReady(id, USER_A);
            ReadyCheckManager.markUserPassed(id, USER_A);

            ReadyCheckManager.ReadyCheck rc = ReadyCheckManager.getActiveReadyCheck(id);
            assertFalse(rc.getReadyUsers().contains(USER_A));
            assertTrue(rc.getPassedUsers().contains(USER_A));
            // A pass holds the check open
            assertFalse(ReadyCheckManager.checkIfAllReady(id));
        }

        @Test
        @DisplayName("Multiple ready checks can coexist")
        void multipleChecks() {
            String id1 = createTestReadyCheck(USER_A);
            // Create second check in different channel
            List<Member> targets2 = List.of(mockMember(USER_B));
            String id2 = ReadyCheckManager.createUserReadyCheck(
                GUILD_ID, "777684359577600052", INITIATOR_ID, targets2);

            assertNotEquals(id1, id2);
            assertNotNull(ReadyCheckManager.getActiveReadyCheck(id1));
            assertNotNull(ReadyCheckManager.getActiveReadyCheck(id2));

            // Marking user ready in one check doesn't affect the other
            ReadyCheckManager.markUserReady(id1, USER_A);
            assertTrue(ReadyCheckManager.checkIfAllReady(id1));
            assertFalse(ReadyCheckManager.getActiveReadyCheck(id2).getReadyUsers().contains(USER_B));
        }

        @Test
        @DisplayName("User joins late via ensureUserInReadyCheck and blocks completion")
        void lateJoinBlocksCompletion() {
            String id = createTestReadyCheck(USER_A);
            ReadyCheckManager.markUserReady(id, USER_A);
            assertTrue(ReadyCheckManager.checkIfAllReady(id));

            // Late joiner added
            ReadyCheckManager.ensureUserInReadyCheck(id, USER_B);
            // USER_B is now a target but not ready - blocks completion
            assertFalse(ReadyCheckManager.checkIfAllReady(id));

            ReadyCheckManager.markUserReady(id, USER_B);
            assertTrue(ReadyCheckManager.checkIfAllReady(id));
        }

        @Test
        @DisplayName("removeReadyCheckByMessageId cleans up correctly")
        void removeByMessageId() {
            String id = createTestReadyCheck(USER_A);
            ReadyCheckManager.ReadyCheck rc = ReadyCheckManager.getActiveReadyCheck(id);
            rc.setMessageId("msg-to-delete");

            ReadyCheckManager.removeReadyCheckByMessageId("msg-to-delete");
            assertNull(ReadyCheckManager.getActiveReadyCheck(id));
        }

        @Test
        @DisplayName("removeReadyCheckByMessageId with wrong message ID does nothing")
        void removeWrongMessageId() {
            String id = createTestReadyCheck(USER_A);
            ReadyCheckManager.getActiveReadyCheck(id).setMessageId("real-msg");

            ReadyCheckManager.removeReadyCheckByMessageId("wrong-msg");
            assertNotNull(ReadyCheckManager.getActiveReadyCheck(id));
        }

        @Test
        @DisplayName("handleMessageDeletion cleans up by embed message ID")
        void handleMessageDeletion() {
            String id = createTestReadyCheck(USER_A);
            ReadyCheckManager.getActiveReadyCheck(id).setMessageId("embed-msg-id");

            ReadyCheckManager.handleMessageDeletion("embed-msg-id");
            assertNull(ReadyCheckManager.getActiveReadyCheck(id));
        }
    }


    @Nested
    @DisplayName("Review fixes")
    class ReviewFixes {

        @Test
        @DisplayName("typing r after Maybe leaves them ready, not maybe")
        void readyClearsMaybe() {
            String id = createTestReadyCheck(USER_A);
            ReadyCheckManager.markUserMaybe(id, USER_A);
            ReadyCheckManager.markUserReady(id, USER_A);
            ReadyCheckManager.ReadyCheck c = ReadyCheckManager.getActiveReadyCheck(id);
            assertTrue(c.getReadyUsers().contains(USER_A));
            assertFalse(c.getMaybeUsers().contains(USER_A));
        }

        @Test
        @DisplayName("a stranger's Pass is ignored; a member's Pass sticks")
        void strangerPassIgnored() {
            String id = createTestReadyCheck(USER_A);
            assertFalse(ReadyCheckManager.markUserPassedIfMember(id, USER_C));
            ReadyCheckManager.ReadyCheck c = ReadyCheckManager.getActiveReadyCheck(id);
            assertFalse(c.getTargetUsers().contains(USER_C));
            assertFalse(c.getPassedUsers().contains(USER_C));
            assertTrue(ReadyCheckManager.markUserPassedIfMember(id, USER_A));
            assertTrue(c.getPassedUsers().contains(USER_A));
        }

        @Test
        @DisplayName("a fired ready-at keeps the check an hour past it, capped at 24 h")
        void expiryGraceAfterReadyAtFires() {
            String id = createTestReadyCheck(USER_A);
            ReadyCheckManager.ReadyCheck c = ReadyCheckManager.getActiveReadyCheck(id);
            long sent = c.getCreatedTime();
            assertEquals(sent + ReadyCheckManager.LIFETIME_MS, ReadyCheckManager.expiresAt(c));

            long elevenPm = sent + java.util.concurrent.TimeUnit.HOURS.toMillis(9);
            c.getScheduledUsers().put(USER_A, new ReadyCheckManager.ScheduledUser(elevenPm, null));
            long hour = java.util.concurrent.TimeUnit.HOURS.toMillis(1);
            assertEquals(elevenPm + hour, ReadyCheckManager.expiresAt(c));

            // The reminder fired and the entry is gone: the grace must survive it.
            c.getScheduledUsers().remove(USER_A);
            c.readyAtFired(elevenPm);
            assertEquals(elevenPm + hour, ReadyCheckManager.expiresAt(c));

            c.readyAtFired(sent + java.util.concurrent.TimeUnit.HOURS.toMillis(40));
            assertEquals(sent + ReadyCheckManager.MAX_LIFETIME_MS, ReadyCheckManager.expiresAt(c));
        }

        @Test
        @DisplayName("a check kept alive past 8 h is still found in its channel")
        void extendedCheckStillFound() {
            String id = createTestReadyCheck(USER_A);
            ReadyCheckManager.ReadyCheck c = ReadyCheckManager.getActiveReadyCheck(id);
            long now = System.currentTimeMillis();
            c.setCreatedTime(now - java.util.concurrent.TimeUnit.HOURS.toMillis(9));
            c.getScheduledUsers().put(USER_A, new ReadyCheckManager.ScheduledUser(now + 600_000, null));
            assertEquals(id, ReadyCheckManager.findActiveReadyCheckInChannel(GUILD_ID, CHANNEL_ID));
            c.getScheduledUsers().clear();
            assertNull(ReadyCheckManager.findActiveReadyCheckInChannel(GUILD_ID, CHANNEL_ID));
        }

        @Test
        @DisplayName("completion is claimed once even when several threads finish it together")
        void notifyAllReadyOnlyOnce() throws Exception {
            String id = createTestReadyCheck(USER_A);
            ReadyCheckManager.markUserReady(id, USER_A);
            ReadyCheckManager.setReadyCheckMessageId(id, "777");
            // Plain mocks: deep stubs mixed up getMemberById / getTextChannelById return types.
            JDA jda = mock(JDA.class);
            net.dv8tion.jda.api.entities.Guild guild = mock(net.dv8tion.jda.api.entities.Guild.class);
            var channel = mock(net.dv8tion.jda.api.entities.channel.concrete.TextChannel.class);
            when(jda.getGuildById(GUILD_ID)).thenReturn(guild);
            when(guild.getTextChannelById(CHANNEL_ID)).thenReturn(channel);
            @SuppressWarnings("unchecked")
            net.dv8tion.jda.api.requests.RestAction<net.dv8tion.jda.api.entities.Message> retrieve =
                mock(net.dv8tion.jda.api.requests.RestAction.class);
            when(channel.retrieveMessageById(anyString())).thenReturn(retrieve);
            JDA before = ReadyCheckManager.getJDA();
            ReadyCheckManager.setJDA(jda); // the summary embed reads the global JDA
            java.util.concurrent.CountDownLatch go = new java.util.concurrent.CountDownLatch(1);
            List<Thread> threads = new java.util.ArrayList<>();
            for (int i = 0; i < 8; i++) {
                threads.add(Thread.startVirtualThread(() -> {
                    try {
                        go.await();
                    } catch (InterruptedException ignored) {
                        return;
                    }
                    ReadyCheckManager.notifyAllReady(id, jda);
                }));
            }
            go.countDown();
            for (Thread t : threads) t.join();
            ReadyCheckManager.setJDA(before);
            verify(channel, times(1)).retrieveMessageById(anyString());
            assertNull(ReadyCheckManager.getActiveReadyCheck(id));
            assertTrue(ReadyCheckManager.isEnded(id));
        }

        @Test
        @DisplayName("a cancelled check is remembered as ended, so late clicks aren't rescued")
        void cancelMarksEnded() {
            String id = createTestReadyCheck(USER_A);
            assertFalse(ReadyCheckManager.isEnded(id));
            ReadyCheckManager.cancelReadyCheck(id, mock(JDA.class));
            assertTrue(ReadyCheckManager.isEnded(id));
        }

        @Test
        @DisplayName("runWhenRecovered runs immediately once recovery is done (always under tests)")
        void runWhenRecoveredImmediate() {
            assertTrue(ReadyCheckManager.isRecoveryComplete());
            boolean[] ran = {false};
            ReadyCheckManager.runWhenRecovered(() -> ran[0] = true);
            assertTrue(ran[0]);
        }
    }


    /** A leftover Maybe completed the check early; a leftover Pass held it open for good. */
    @Test
    void givingATimeReplacesMaybeAndPass() {
        for (final boolean clock : new boolean[] {false, true}) {
            for (final boolean maybe : new boolean[] {false, true}) {
                final String id = ReadyCheckManager.createUserReadyCheck("g-time", "c", "init", List.of());
                if (maybe) {
                    ReadyCheckManager.markUserMaybe(id, "late");
                } else {
                    ReadyCheckManager.markUserPassed(id, "late");
                }
                if (clock) {
                    final var in2h = java.time.LocalTime.now(
                            com.projects.readycheck.utils.UserTimezone.getTimezone("late")).plusHours(2);
                    ReadyCheckManager.scheduleReadyAtSmart(id, String.format("%02d:%02d",
                            in2h.getHour(), in2h.getMinute()), "late", null);
                } else {
                    ReadyCheckManager.scheduleReadyAt(id, "30", "late", null);
                }
                final var rc = ReadyCheckManager.getActiveReadyCheck(id);
                assertFalse(rc.getMaybeUsers().contains("late"));
                assertTrue(ReadyCheckScheduler.isUserAlreadyProcessed(rc, "late"),
                        "the voice tick must not ready someone who gave a time");
                assertFalse(rc.getPassedUsers().contains("late"));
                assertTrue(rc.getScheduledUsers().containsKey("late"));
                assertFalse(ReadyCheckManager.checkIfAllReady(id));
                assertThrows(RuntimeException.class,
                        () -> ReadyCheckManager.scheduleReadyAtSmart(id, "9 or 10", "late", null));
                assertTrue(rc.getScheduledUsers().containsKey("late"), "a bad time must change nothing");
                assertTrue(ReadyCheckManager.statusLine("g-time", "c", null).contains("late: ready in "));
                rc.getScheduledUsers().get("late").cancel();
                ReadyCheckManager.getActiveReadyChecks().remove(id);
            }
        }
        assertNull(ReadyCheckManager.statusLine("g-time", "c", null));
    }
}
