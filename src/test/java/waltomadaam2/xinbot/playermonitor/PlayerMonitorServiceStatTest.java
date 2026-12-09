package waltomadaam2.xinbot.playermonitor;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import waltomadaam2.xinbot.playermonitor.model.StatSnapshot;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeout;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlayerMonitorServiceStatTest {
    private final List<PlayerMonitorService> services = new ArrayList<>();

    @TempDir
    Path temporaryDirectory;

    @AfterEach
    void tearDown() {
        services.forEach(PlayerMonitorService::close);
    }

    @Test
    void writesCapturedStatImmediately() throws Exception {
        Path directory = temporaryDirectory.resolve("playermonitor");
        PlayerMonitorService service = service(directory);
        service.initialize();
        StatSnapshot snapshot = new StatSnapshot();
        snapshot.capturedAt = 123L;
        snapshot.deathCount = 2;
        snapshot.killCount = 3;

        service.recordStat("WaltomAdaam", snapshot);

        assertTrue(Files.exists(directory.resolve("xinpm.db")));
        assertFalse(Files.exists(directory.resolve("players")), "runtime stat writes must use SQLite only");
        assertEquals(2, service.findRecord("WaltomAdaam").orElseThrow().statSnapshots.get(0).deathCount);
    }

    @Test
    void scanCommitWaitTimesOutWhileTheWriterIsBlocked() throws Exception {
        MonitorSettings.Database settings = new MonitorSettings.Database();
        settings.shutdownFlushTimeoutMs = 1_000;
        SQLitePlayerRecordStore store = new SQLitePlayerRecordStore(temporaryDirectory, settings);
        PlayerMonitorService service = new PlayerMonitorService(store);
        services.add(service);
        service.initialize();
        CountDownLatch releaseWriter = new CountDownLatch(1);
        store.setStatWriteFailureForTesting(name -> {
            try {
                releaseWriter.await(5, TimeUnit.SECONDS);
                return false;
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                return true;
            }
        });
        try {
            IOException timeout = assertThrows(IOException.class,
                    () -> service.recordStatAndAwaitCommit("Blocked", new StatSnapshot()));
            assertInstanceOf(TimeoutException.class, timeout.getCause());

            Thread.currentThread().interrupt();
            IOException interrupted = assertThrows(IOException.class,
                    () -> service.recordStatAndAwaitCommit("Interrupted", new StatSnapshot()));
            assertInstanceOf(InterruptedException.class, interrupted.getCause());
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
            releaseWriter.countDown();
        }
    }

    @Test
    void scanCommitsOneSnapshotPromptlyWithLongFlushInterval() throws Exception {
        MonitorSettings.Database settings = new MonitorSettings.Database();
        settings.flushIntervalMs = MonitorSettingsStore.MAX_DATABASE_FLUSH_INTERVAL_MILLIS;
        settings.shutdownFlushTimeoutMs = 2_000;
        SQLitePlayerRecordStore store = new SQLitePlayerRecordStore(temporaryDirectory, settings);
        PlayerMonitorService service = new PlayerMonitorService(store);
        services.add(service);
        service.initialize();
        StatSnapshot snapshot = new StatSnapshot();
        snapshot.capturedAt = 123L;

        assertTimeout(Duration.ofSeconds(3), () -> service.recordStatAndAwaitCommit("Prompt", snapshot));
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + service.databasePath());
             var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT timestamp FROM stat_snapshots")) {
            assertTrue(rows.next());
            assertEquals(123L, rows.getLong(1));
        }
    }

    @Test
    void findsRecentStatsAfterReload() throws Exception {
        Path directory = temporaryDirectory.resolve("playermonitor");
        PlayerMonitorService service = service(directory);
        service.initialize();
        StatSnapshot snapshot = new StatSnapshot();
        snapshot.capturedAt = 1_000L;
        service.recordStat("WaltomAdaam", snapshot);
        service.close();

        PlayerMonitorService reloaded = service(directory);
        reloaded.initialize();

        assertTrue(reloaded.hasStatCapturedAtOrAfter("WaltomAdaam", 1_000L));
        assertFalse(reloaded.hasStatCapturedAtOrAfter("WaltomAdaam", 1_001L));
        assertFalse(reloaded.hasStatCapturedAtOrAfter("Unknown", 0L));
    }

    @Test
    void recordStatKeepsOnlyLatestSnapshot() throws Exception {
        Path directory = temporaryDirectory.resolve("playermonitor");
        PlayerMonitorService service = service(directory);
        service.initialize();

        StatSnapshot first = new StatSnapshot();
        first.capturedAt = 100L;
        first.deathCount = 1;
        StatSnapshot second = new StatSnapshot();
        second.capturedAt = 200L;
        second.deathCount = 9;

        service.recordStat("WaltomAdaam", first);
        service.recordStat("WaltomAdaam", second);

        var record = service.findRecord("WaltomAdaam").orElseThrow();
        assertEquals(1, record.statSnapshots.size());
        assertEquals(9, record.statSnapshots.get(0).deathCount);
    }

    private PlayerMonitorService service(Path directory) {
        PlayerMonitorService service = new PlayerMonitorService(directory);
        services.add(service);
        return service;
    }
}
