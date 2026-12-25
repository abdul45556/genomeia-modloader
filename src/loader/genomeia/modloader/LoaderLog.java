package genomeia.modloader;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/** Tiny logger: console + append-only file (<modsDir>/genomeia-modloader.log). */
final class LoaderLog {
    private static BufferedWriter fileWriter;
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    static synchronized void init(Path logFile) {
        try {
            if (logFile.getParent() != null) Files.createDirectories(logFile.getParent());
            fileWriter = Files.newBufferedWriter(logFile, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            fileWriter = null;
        }
    }

    static synchronized void log(String level, String source, String message) {
        String line = LocalDateTime.now().format(TS) + " [" + level + "] [" + source + "] " + message;
        System.out.println(line);
        if (fileWriter != null) {
            try {
                fileWriter.write(line);
                fileWriter.newLine();
                fileWriter.flush();
            } catch (IOException ignored) {
                // Logging must never crash the game.
            }
        }
    }

    static void info(String source, String message) { log("INFO", source, message); }
    static void warn(String source, String message) { log("WARN", source, message); }
    static void error(String source, String message) { log("ERROR", source, message); }
}
