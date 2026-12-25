package genomeia.modloader;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Finds mods in a folder. A mod jar must declare its entrypoint either in
 * genomeia.mod.json at the jar root:
 *   {"id":"my-mod","name":"My Mod","version":"1.0","entrypoint":"com.example.MyMod"}
 * or in META-INF/services/genomeia.modloader.api.GenomeiaMod (first non-comment line).
 */
final class ModDiscovery {

    record ModInfo(String id, String name, String version, String entrypoint, Path jar) {}

    private static final Pattern JSON_STRING = Pattern.compile("\"%s\"\\s*:\\s*\"([^\"]*)\"");

    static List<ModInfo> discover(Path modsDir) {
        List<ModInfo> out = new ArrayList<>();
        if (!Files.isDirectory(modsDir)) {
            LoaderLog.warn("mods", "mods folder not found: " + modsDir + " (continuing with no mods)");
            return out;
        }
        List<Path> jars;
        try (Stream<Path> stream = Files.list(modsDir)) {
            jars = stream.filter(p -> p.getFileName().toString().toLowerCase().endsWith(".jar"))
                    .sorted(Comparator.comparing(p -> p.getFileName().toString()))
                    .toList();
        } catch (IOException e) {
            LoaderLog.warn("mods", "could not list mods folder " + modsDir + ": " + e);
            return out;
        }
        // The loader jar itself must never be treated as a mod.
        jars = jars.stream()
                .filter(p -> !p.getFileName().toString().equalsIgnoreCase("genomeia-modloader.jar"))
                .toList();

        for (Path jar : jars) {
            ModInfo info = inspect(jar);
            if (info != null) out.add(info);
        }
        return out;
    }

    private static ModInfo inspect(Path jar) {
        String fileName = jar.getFileName().toString();
        String fallbackId = fileName.substring(0, fileName.length() - 4);
        try (JarFile jarFile = new JarFile(jar.toFile())) {
            String json = readEntry(jarFile, "genomeia.mod.json");
            if (json != null) {
                String entrypoint = jsonField(json, "entrypoint");
                if (entrypoint != null && !entrypoint.isBlank()) {
                    return new ModInfo(
                            valueOr(jsonField(json, "id"), fallbackId),
                            valueOr(jsonField(json, "name"), fallbackId),
                            valueOr(jsonField(json, "version"), "?"),
                            entrypoint, jar);
                }
                LoaderLog.warn("mods", "skipping " + fileName + ": genomeia.mod.json has no entrypoint");
                return null;
            }
            String services = readEntry(jarFile, "META-INF/services/genomeia.modloader.api.GenomeiaMod");
            if (services != null) {
                for (String line : services.split("\\R")) {
                    String trimmed = line.trim();
                    if (!trimmed.isEmpty() && !trimmed.startsWith("#")) {
                        return new ModInfo(fallbackId, fallbackId, "?", trimmed, jar);
                    }
                }
            }
            LoaderLog.warn("mods", "skipping " + fileName + ": no genomeia.mod.json and no services entrypoint");
            return null;
        } catch (IOException e) {
            LoaderLog.warn("mods", "skipping " + fileName + ": unreadable jar (" + e + ")");
            return null;
        }
    }

    private static String readEntry(JarFile jarFile, String name) throws IOException {
        JarEntry entry = jarFile.getJarEntry(name);
        if (entry == null) return null;
        try (InputStream in = jarFile.getInputStream(entry)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static String jsonField(String json, String field) {
        Matcher m = Pattern.compile(String.format(JSON_STRING.pattern(), Pattern.quote(field))).matcher(json);
        return m.find() ? m.group(1) : null;
    }

    private static String valueOr(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }
}
