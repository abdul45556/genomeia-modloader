package genomeia.modloader.api;

import java.nio.file.Path;

/** What the loader hands to a mod: logging, paths, and transformer registration. */
public interface ModContext {
    void log(String message);

    /** Folder containing Genomeia.exe / Genomeia-*.jar. */
    Path gameDir();

    /** Folder mods are loaded from (gameDir/mods unless overridden). */
    Path modsDir();

    /** Per-mod writable data folder: modsDir/data/<modId> (created on demand). */
    Path dataDir();

    /** Register a raw bytecode transformer for a game class. */
    void registerTransformer(String className, ClassTransformer transformer);

    /**
     * Convenience hook: insert a static call at the entry of one method.
     * callbackInternalName uses '/' separators, e.g. "example/mymod/Hooks".
     * The callback must be static with the given descriptor, e.g. "()V".
     */
    void registerMethodEntryHook(String className, String methodName, String methodDesc,
                                 String callbackInternalName, String callbackName, String callbackDesc);

    /**
     * Like registerMethodEntryHook, but the static callback runs before every RETURN
     * of the target void method - e.g. at the end of MyGame.render(), after the game
     * has drawn its frame (used by the built-in in-game GUI overlay).
     */
    void registerMethodExitHook(String className, String methodName, String methodDesc,
                                String callbackInternalName, String callbackName, String callbackDesc);

    /** Whether a mod is currently enabled (the in-game GUI toggles this; unknown ids are enabled). */
    default boolean isModEnabled(String modId) {
        return ModRuntime.instance().isEnabled(modId);
    }

    /**
     * Like registerMethodEntryHook, but the static callback also receives the target
     * instance (`this`) as its first Object parameter, followed by the method arguments.
     * Callback descriptor example for void foo(int,int): "(Ljava/lang/Object;II)V".
     */
    void registerMethodEntryHookWithThis(String className, String methodName, String methodDesc,
                                         String callbackInternalName, String callbackName, String callbackDesc);

    /**
     * Exit hook for int-returning instance methods: static callback with descriptor
     * "(Ljava/lang/Object;I)V" runs before every IRETURN, receiving `this` and the result.
     */
    void registerMethodReturnHookWithThis(String className, String methodName, String methodDesc,
                                          String callbackInternalName, String callbackName, String callbackDesc);

    /** Registers a boolean setting shown in the in-game GUI (F8), persisted per mod. */
    void registerBooleanSetting(String key, String label, boolean defaultValue);

    /** Registers a slider setting shown in the in-game GUI (F8), persisted per mod. */
    void registerSliderSetting(String key, String label, double min, double max, double defaultValue, String unit);

    boolean getBooleanSetting(String key, boolean fallback);

    double getSliderSetting(String key, double fallback);
}
