package genomeia.modloader;

import genomeia.modloader.api.ClassTransformer;
import genomeia.modloader.api.ModContext;
import genomeia.modloader.api.ModRuntime;
import genomeia.modloader.api.TransformerRegistry;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

final class ModContextImpl implements ModContext {
    private final String modId;
    private final Path gameDir;
    private final Path modsDir;
    private final TransformerRegistry registry;

    ModContextImpl(String modId, Path gameDir, Path modsDir, TransformerRegistry registry) {
        this.modId = modId;
        this.gameDir = gameDir;
        this.modsDir = modsDir;
        this.registry = registry;
    }

    @Override public void log(String message) {
        LoaderLog.info(modId, message);
    }

    @Override public Path gameDir() { return gameDir; }

    @Override public Path modsDir() { return modsDir; }

    @Override public Path dataDir() {
        Path dir = modsDir.resolve("data").resolve(modId);
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            LoaderLog.warn(modId, "could not create data dir " + dir + ": " + e);
        }
        return dir;
    }

    @Override public void registerTransformer(String className, ClassTransformer transformer) {
        registry.register(className, transformer);
        LoaderLog.info(modId, "registered transformer for " + className);
    }

    @Override
    public void registerMethodEntryHook(String className, String methodName, String methodDesc,
                                        String callbackInternalName, String callbackName, String callbackDesc) {
        registerTransformer(className, AsmHooks.methodEntryHookFor(
                methodName, methodDesc, callbackInternalName, callbackName, callbackDesc));
        LoaderLog.info(modId, "hook: " + className + "." + methodName + methodDesc
                + " -> " + callbackInternalName.replace('/', '.') + "." + callbackName + callbackDesc);
    }

    @Override
    public void registerMethodExitHook(String className, String methodName, String methodDesc,
                                       String callbackInternalName, String callbackName, String callbackDesc) {
        registerTransformer(className, AsmHooks.methodExitHookFor(
                methodName, methodDesc, callbackInternalName, callbackName, callbackDesc));
        LoaderLog.info(modId, "exit-hook: " + className + "." + methodName + methodDesc
                + " -> " + callbackInternalName.replace('/', '.') + "." + callbackName + callbackDesc);
    }

    @Override
    public void registerMethodEntryHookWithThis(String className, String methodName, String methodDesc,
                                                String callbackInternalName, String callbackName, String callbackDesc) {
        registerTransformer(className, AsmHooks.methodEntryHookForThisWithArgs(
                methodName, methodDesc, callbackInternalName, callbackName, callbackDesc));
        LoaderLog.info(modId, "entry-hook(this): " + className + "." + methodName + methodDesc
                + " -> " + callbackInternalName.replace('/', '.') + "." + callbackName + callbackDesc);
    }

    @Override
    public void registerMethodReturnHookWithThis(String className, String methodName, String methodDesc,
                                                 String callbackInternalName, String callbackName, String callbackDesc) {
        registerTransformer(className, AsmHooks.methodReturnHookForThisInt(
                methodName, methodDesc, callbackInternalName, callbackName, callbackDesc));
        LoaderLog.info(modId, "return-hook(this): " + className + "." + methodName + methodDesc
                + " -> " + callbackInternalName.replace('/', '.') + "." + callbackName + callbackDesc);
    }

    @Override
    public void registerBooleanSetting(String key, String label, boolean defaultValue) {
        ModRuntime.instance().registerSetting(modId, key, label, ModRuntime.SettingType.BOOLEAN,
                0, 1, defaultValue ? 1 : 0, "");
        LoaderLog.info(modId, "setting boolean '" + key + "' default=" + defaultValue);
    }

    @Override
    public void registerSliderSetting(String key, String label, double min, double max, double defaultValue, String unit) {
        ModRuntime.instance().registerSetting(modId, key, label, ModRuntime.SettingType.SLIDER,
                min, max, defaultValue, unit);
        LoaderLog.info(modId, "setting slider '" + key + "' [" + min + ".." + max + "] default=" + defaultValue + unit);
    }

    @Override
    public boolean getBooleanSetting(String key, boolean fallback) {
        return ModRuntime.instance().getBooleanSetting(modId, key, fallback);
    }

    @Override
    public double getSliderSetting(String key, double fallback) {
        return ModRuntime.instance().getSliderSetting(modId, key, fallback);
    }
}
