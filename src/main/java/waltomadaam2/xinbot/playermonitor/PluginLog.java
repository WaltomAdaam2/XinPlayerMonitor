package waltomadaam2.xinbot.playermonitor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.Comparator;

final class PluginLog {
    private static final String DISCONNECT = "connection lost; waiting for Game roster reconciliation";
    private final Path directory;
    private final ZoneId zone = ZoneId.systemDefault();

    PluginLog(Path directory) throws IOException {
        Files.createDirectories(directory);
        this.directory = directory;
    }

    /**
     * INFO messages are intentionally not persisted. XinPM's file log is reserved for WARN and ERROR
     * so normal player activity cannot grow the log indefinitely.
     */
    void info(String message) {
        // Deliberately ignored. Keep the method so existing informational call sites remain harmless.
    }

    synchronized void warn(String message) {
        write("WARN", message);
    }

    synchronized void disconnected(long timestamp) {
        write(Instant.ofEpochMilli(timestamp), "WARN", DISCONNECT);
    }

    long latestDisconnectAt() {
        String suffix = " [WARN] " + DISCONNECT;
        try (var files = Files.newDirectoryStream(directory, "playermonitor-????-??-??.log")) {
            var days = new java.util.ArrayList<Path>();
            files.forEach(days::add);
            days.sort(Comparator.reverseOrder());
            for (Path day : days) {
                long latest = 0L;
                try (var lines = Files.newBufferedReader(day)) {
                    for (String line; (line = lines.readLine()) != null;) {
                        if (line.endsWith(suffix)) {
                            try {
                                latest = Instant.parse(line.substring(0, line.length() - suffix.length())).toEpochMilli();
                            } catch (DateTimeParseException ignored) {
                                // Keep looking for a complete timestamp.
                            }
                        }
                    }
                }
                if (latest > 0) return latest;
            }
        } catch (IOException error) {
            System.err.println("XinPlayerMonitor could not read last disconnect: " + error.getMessage());
        }
        return 0L;
    }

    synchronized void error(String message) {
        write("ERROR", message);
    }

    private void write(String level, String message) {
        write(Instant.now(), level, message);
    }

    private void write(Instant timestamp, String level, String message) {
        Path file = directory.resolve("playermonitor-" + LocalDate.ofInstant(timestamp, zone) + ".log");
        String line = timestamp + " [" + level + "] " + message + System.lineSeparator();
        try {
            Files.writeString(file, line, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.APPEND);
        } catch (IOException error) {
            System.err.println("XinPlayerMonitor log write failed: " + error.getMessage());
        }
    }
}
