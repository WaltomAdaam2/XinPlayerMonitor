package waltomadaam2.xinbot.playermonitor;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SQLiteIdentityReplayTest {
    @TempDir
    Path directory;

    private static final IdentityResolution OLD = new IdentityResolution("old", "offline-old",
            IdentityResolution.Lookup.found("old"), IdentityResolution.Lookup.notFound(),
            PlayerIdentityType.PREMIUM, true);
    private static final IdentityResolution PARTIAL = new IdentityResolution("new", "offline-new",
            IdentityResolution.Lookup.error(), IdentityResolution.Lookup.found("new"),
            PlayerIdentityType.THIRD_PARTY, false);

    @ParameterizedTest
    @ValueSource(longs = {100L, 200L})
    void staleReplayPreservesNewerPartialIdentityAndIsAcknowledgedOnce(long partialAt) throws Exception {
        StoredPlayerIdentity expected;
        try (SQLitePlayerRecordStore store = openStore()) {
            failIdentityWrite(store, OLD, 100L);
            assertEquals(1L, store.databaseHealth().pendingFailedEvents());
            expected = store.recordIdentityCheck("Steve", PARTIAL, partialAt);
            assertEquals(new StoredPlayerIdentity("Steve", "new", "offline-new", null, "new",
                    PlayerIdentityType.THIRD_PARTY, null, partialAt, partialAt, null, partialAt), expected);
        }

        String deadLetter = Files.readString(directory.resolve("failed-events.jsonl"));
        for (int restart = 0; restart < 2; restart++) {
            try (SQLitePlayerRecordStore reopened = openStore()) {
                assertEquals(expected, reopened.playerIdentity("Steve").orElseThrow());
                DatabaseHealth health = reopened.databaseHealth();
                assertEquals(1L, health.failedEventLines());
                assertEquals(1L, health.replayedFailedEvents());
                assertEquals(0L, health.pendingFailedEvents());
                assertEquals(0L, health.malformedFailedEvents());
                assertEquals(partialAt, health.lastUuidWrittenAt());
                assertEquals(restart == 0, health.lastCommittedAt() > 0);
            }
        }
        assertEquals(deadLetter, Files.readString(directory.resolve("failed-events.jsonl")));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void partialProviderCheckAloneSupersedesReplay(boolean mojangCompleted) throws Exception {
        IdentityResolution.Lookup completed = IdentityResolution.Lookup.notFound();
        IdentityResolution.Lookup error = IdentityResolution.Lookup.error();
        IdentityResolution partialCheck = new IdentityResolution("current", null,
                mojangCompleted ? completed : error, mojangCompleted ? error : completed,
                null, false);
        StoredPlayerIdentity expected;
        try (SQLitePlayerRecordStore store = openStore()) {
            store.recordIdentityCheck("Steve", partialCheck, 50L);
            failIdentityWrite(store, OLD, 100L);
            expected = store.recordIdentityCheck("Steve", partialCheck, 200L);
            assertEquals(50L, expected.uuidLastWrittenAt());
            assertEquals(null, expected.uuidLastCheckedAt());
            assertEquals(200L, mojangCompleted ? expected.mojangCheckedAt() : expected.thirdPartyCheckedAt());
        }
        try (SQLitePlayerRecordStore reopened = openStore()) {
            assertEquals(expected, reopened.playerIdentity("Steve").orElseThrow());
            assertEquals(0L, reopened.databaseHealth().pendingFailedEvents());
        }
    }

    @Test
    void sameMillisecondDeadLettersReplayInFileOrderWithEmptyIdentityHistory() throws Exception {
        try (SQLitePlayerRecordStore store = openStore()) {
            store.recordLogin("Steve", 500L);
            failIdentityWrite(store, OLD, 100L);
            failIdentityWrite(store, PARTIAL, 100L);
            assertEquals(2L, store.databaseHealth().pendingFailedEvents());
        }
        try (SQLitePlayerRecordStore reopened = openStore()) {
            assertEquals(new StoredPlayerIdentity("Steve", "new", "offline-new", "old", "new",
                            PlayerIdentityType.THIRD_PARTY, 100L, 100L, 100L, 100L, 100L),
                    reopened.playerIdentity("Steve").orElseThrow());
            DatabaseHealth health = reopened.databaseHealth();
            assertEquals(2L, health.replayedFailedEvents());
            assertEquals(0L, health.pendingFailedEvents());
        }
    }

    private SQLitePlayerRecordStore openStore() throws IOException {
        SQLitePlayerRecordStore store = new SQLitePlayerRecordStore(directory, new MonitorSettings.Database());
        store.initialize();
        return store;
    }

    private void failIdentityWrite(SQLitePlayerRecordStore store, IdentityResolution resolution, long checkedAt)
            throws Exception {
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + store.databasePath());
             Statement statement = connection.createStatement()) {
            statement.executeUpdate("""
                    CREATE TRIGGER reject_identity BEFORE UPDATE OF server_uuid ON players
                    BEGIN SELECT RAISE(ABORT, 'injected identity failure'); END
                    """);
            assertThrows(IOException.class, () -> store.recordIdentityCheck("Steve", resolution, checkedAt));
            statement.executeUpdate("DROP TRIGGER reject_identity");
        }
    }
}
