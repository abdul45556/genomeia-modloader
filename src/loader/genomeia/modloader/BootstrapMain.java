package genomeia.modloader;

import genomeia.modloader.api.GenomeiaMod;
import genomeia.modloader.api.ModRuntime;
import genomeia.modloader.api.TransformerRegistry;
import genomeia.modloader.ingame.InGameGui;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Genomeia mod loader entrypoint.
 *
 * Installed by editing app/Genomeia.json: classPath gets genomeia-modloader.jar first
 * and mainClass becomes this class, so Genomeia.exe launches the loader, which then
 * launches the real game main class through a transforming classloader.
 * Also runnable directly: java -cp genomeia-modloader.jar;Genomeia-0.2.4.jar genomeia.modloader.BootstrapMain
 *
 * System properties:
 *   genomeia.gameDir   - folder with Genomeia-*.jar (default: auto-detected)
 *   genomeia.modsDir   - mods folder (default: <gameDir>/mods)
 *   genomeia.gameJar   - explicit game jar path
 *   genomeia.mainClass - real main class (default: io.github.some_example_name.lwjgl3.Lwjgl3Launcher)
 *   genomeia.dryRun    - "true": load mods + registered targets, print summary, exit without launching the game
 */
public final class BootstrapMain {

    private static final String DEFAULT_MAIN_CLASS = "io.github.some_example_name.lwjgl3.Lwjgl3Launcher";
    private static final String DRY_RUN_ARG = "--genomeia-dry-run";

    public static void main(String[] args) {
        try {
            run(args);
        } catch (Throwable t) {
            System.err.println("[genomeia-modloader] FATAL: " + t);
            t.printStackTrace();
            // Never brick the game: if the loader blew up before handing over, try vanilla launch.
            if (!isDryRun(args)) {
                try {
                    LoaderLog.error("bootstrap", "loader failed, launching game without mods");
                    launchVanilla(args);
                    return;
                } catch (Throwable vanillaFailure) {
                    System.err.println("[genomeia-modloader] vanilla launch also failed: " + vanillaFailure);
                }
            }
            System.exit(1);
        }
    }

    private static void run(String[] args) throws Exception {
        Path gameDir = findGameDir();
        Path modsDir = findModsDir(gameDir);
        // Mods (and their hooks) can find these without a ModContext.
        System.setProperty("genomeia.gameDir", gameDir.toAbsolutePath().toString());
        System.setProperty("genomeia.modsDir", modsDir.toAbsolutePath().toString());
        LoaderLog.init(modsDir.resolve("genomeia-modloader.log"));
        LoaderLog.info("bootstrap", "Genomeia mod loader starting");
        LoaderLog.info("bootstrap", "gameDir=" + gameDir);
        LoaderLog.info("bootstrap", "modsDir=" + modsDir);

        Path gameJar = findGameJar(gameDir);
        if (gameJar == null) {
            throw new IllegalStateException("could not find Genomeia-*.jar in " + gameDir
                    + " (set -Dgenomeia.gameJar=...)");
        }
        LoaderLog.info("bootstrap", "gameJar=" + gameJar.getFileName());

        List<ModDiscovery.ModInfo> mods = ModDiscovery.discover(modsDir);
        LoaderLog.info("bootstrap", "found " + mods.size() + " mod(s)");

        List<URL> urls = new ArrayList<>();
        urls.add(gameJar.toUri().toURL());
        for (ModDiscovery.ModInfo mod : mods) urls.add(mod.jar().toUri().toURL());

        ModRuntime.instance().setSettingsDir(modsDir);
        TransformerRegistry registry = new TransformerRegistry();
        TransformingClassLoader classLoader = new TransformingClassLoader(
                urls.toArray(new URL[0]), ClassLoader.getSystemClassLoader(), registry);
        Thread.currentThread().setContextClassLoader(classLoader);

        List<ModDiscovery.ModInfo> loadedMods = new ArrayList<>();
        for (ModDiscovery.ModInfo mod : mods) {
            if (loadMod(mod, gameDir, modsDir, registry, classLoader)) loadedMods.add(mod);
        }
        for (ModDiscovery.ModInfo mod : loadedMods) {
            ModRuntime.instance().registerLoadedMod(mod.id(), mod.name(), mod.version());
        }
        int restoredSettings = ModRuntime.instance().loadSettings();
        if (restoredSettings > 0) {
            LoaderLog.info("bootstrap", "restored " + restoredSettings + " persisted setting value(s)");
        }

        // Built-in in-game GUI: draw the F8 overlay at the end of every MyGame.render().
        registry.register("io.github.some_example_name.old.game.MyGame",
                AsmHooks.methodExitHookForThis("render", "()V",
                        "genomeia/modloader/ingame/InGameGui", "onRenderEnd", "(Ljava/lang/Object;)V"));
        ModRuntime.instance().setTransformerTargetCount(registry.registeredClassNames().size());
        LoaderLog.info("bootstrap", "transformers registered: " + registry.registeredClassNames());

        if (!isDryRun(args)) {
            try {
                InGameGui.init(modsDir);
            } catch (Throwable t) {
                LoaderLog.warn("bootstrap", "in-game GUI unavailable (continuing without it): " + t);
            }
        }

        if (isDryRun(args)) {
            int applied = 0;
            for (String className : registry.registeredClassNames().keySet()) {
                Class.forName(className, false, classLoader);
                applied += classLoader.transformCount(className);
                LoaderLog.info("dry-run", "loaded " + className + " transformsApplied=" + classLoader.transformCount(className));
            }
            LoaderLog.info("dry-run", "OK mods=" + mods.size() + " targets=" + registry.registeredClassNames().size()
                    + " transformsApplied=" + applied);
            System.out.println("GENOMEIA MODLOADER DRY-RUN OK mods=" + mods.size()
                    + " targets=" + registry.registeredClassNames().size() + " transformsApplied=" + applied);
            return;
        }

        String mainClass = System.getProperty("genomeia.mainClass", DEFAULT_MAIN_CLASS);
        LoaderLog.info("bootstrap", "launching game main class " + mainClass + " through mod classloader");
        Class<?> main = Class.forName(mainClass, true, classLoader);
        Method mainMethod = main.getMethod("main", String[].class);
        try {
            mainMethod.invoke(null, (Object) args);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            LoaderLog.error("bootstrap", "game main threw: " + cause);
            throw cause instanceof Exception ? (Exception) cause : e;
        }
    }

    private static boolean loadMod(ModDiscovery.ModInfo mod, Path gameDir, Path modsDir,
                                   TransformerRegistry registry, TransformingClassLoader classLoader) {
        String source = mod.id();
        try {
            LoaderLog.info(source, "loading mod '" + mod.name() + "' v" + mod.version()
                    + " entrypoint=" + mod.entrypoint());
            Class<?> entryClass = Class.forName(mod.entrypoint(), true, classLoader);
            if (!GenomeiaMod.class.isAssignableFrom(entryClass)) {
                LoaderLog.warn(source, "entrypoint does not implement GenomeiaMod, skipping");
                return false;
            }
            GenomeiaMod instance = (GenomeiaMod) entryClass.getDeclaredConstructor().newInstance();
            instance.onLoad(new ModContextImpl(mod.id(), gameDir, modsDir, registry));
            LoaderLog.info(source, "loaded OK");
            return true;
        } catch (Throwable t) {
            LoaderLog.error(source, "mod failed to load (continuing without it): " + t);
            t.printStackTrace(System.out);
            return false;
        }
    }

    private static void launchVanilla(String[] args) throws Exception {
        String mainClass = System.getProperty("genomeia.mainClass", DEFAULT_MAIN_CLASS);
        Class.forName(mainClass).getMethod("main", String[].class).invoke(null, (Object) args);
    }

    private static boolean isDryRun(String[] args) {
        if ("true".equalsIgnoreCase(System.getProperty("genomeia.dryRun", ""))) return true;
        for (String arg : args) if (DRY_RUN_ARG.equals(arg)) return true;
        return false;
    }

    private static Path findGameDir() {
        List<Path> candidates = new ArrayList<>();
        String prop = System.getProperty("genomeia.gameDir");
        if (prop != null && !prop.isBlank()) candidates.add(Path.of(prop));
        candidates.add(Path.of(System.getProperty("user.dir", ".")).toAbsolutePath());
        Path codeSource = codeSourceDir();
        if (codeSource != null) {
            candidates.add(codeSource);
            if (codeSource.getParent() != null) candidates.add(codeSource.getParent());
        }
        for (Path candidate : candidates) {
            if (candidate != null && isGameDir(candidate)) return candidate;
        }
        return candidates.isEmpty() ? Path.of(".").toAbsolutePath() : candidates.get(0);
    }

    private static Path findModsDir(Path gameDir) {
        String prop = System.getProperty("genomeia.modsDir");
        if (prop != null && !prop.isBlank()) return Path.of(prop);
        Path inGame = gameDir.resolve("mods");
        if (Files.isDirectory(inGame)) return inGame;
        Path codeSource = codeSourceDir();
        if (codeSource != null) {
            Path sibling = codeSource.resolve("mods");
            if (Files.isDirectory(sibling)) return sibling;
            Path distSibling = codeSource.resolve("dist").resolve("mods");
            if (Files.isDirectory(distSibling)) return distSibling;
        }
        return inGame;
    }

    private static boolean isGameDir(Path dir) {
        if (!Files.isDirectory(dir)) return false;
        if (Files.isRegularFile(dir.resolve("app").resolve("Genomeia.json"))) return true;
        try (var stream = Files.list(dir)) {
            return stream.anyMatch(p -> p.getFileName().toString().matches("Genomeia.*\\.jar"));
        } catch (Exception e) {
            return false;
        }
    }

    private static Path findGameJar(Path gameDir) {
        String prop = System.getProperty("genomeia.gameJar");
        if (prop != null && !prop.isBlank()) return Path.of(prop);
        try (var stream = Files.list(gameDir)) {
            return stream.filter(p -> p.getFileName().toString().matches("Genomeia.*\\.jar"))
                    .sorted()
                    .findFirst()
                    .orElse(null);
        } catch (Exception e) {
            return null;
        }
    }

    private static Path codeSourceDir() {
        try {
            var location = BootstrapMain.class.getProtectionDomain().getCodeSource().getLocation();
            if (location == null) return null;
            Path path = Path.of(location.toURI());
            return Files.isDirectory(path) ? path : path.getParent();
        } catch (Exception e) {
            return null;
        }
    }
}
