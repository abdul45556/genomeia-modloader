package example.mutationlogger;

import genomeia.modloader.api.ModRuntime;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Callbacks invoked from the hooked game methods. They must stay cheap:
 * genomicTransformations runs per alive cell per tick while growing.
 * Logging is throttled (first 20 calls, then every 1000th) and appended
 * to <modsDir>/data/mutation-logger/mutations.log.
 */
public final class MutationLoggerHooks {
    private static final AtomicInteger MUTATE_CALLS = new AtomicInteger();
    private static final AtomicInteger GENOMIC_CALLS = new AtomicInteger();
    private static final Object LOCK = new Object();

    public static void onMutateCell() {
        if (!ModRuntime.instance().isEnabled("mutation-logger")) return; // toggled off in the in-game GUI (F8)
        int n = MUTATE_CALLS.incrementAndGet();
        if (n <= 20 || n % 1000 == 0) {
            append("MutateManager.mutateCell call #" + n);
        }
    }

    public static void onGenomicTransformations() {
        if (!ModRuntime.instance().isEnabled("mutation-logger")) return; // toggled off in the in-game GUI (F8)
        int n = GENOMIC_CALLS.incrementAndGet();
        if (n <= 5 || n % 10000 == 0) {
            append("CellSystem.genomicTransformations call #" + n);
        }
    }

    private static void append(String message) {
        String line = LocalDateTime.now() + " [mutation-logger] " + message;
        System.out.println(line);
        try {
            String modsDir = System.getProperty("genomeia.modsDir", "mods");
            Path file = Path.of(modsDir).resolve("data").resolve("mutation-logger").resolve("mutations.log");
            synchronized (LOCK) {
                Files.createDirectories(file.getParent());
                Files.writeString(file, line + "\n", StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            }
        } catch (Exception ignored) {
            // A logging mod must never crash the game.
        }
    }
}
