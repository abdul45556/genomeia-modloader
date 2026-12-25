package genomeia.modloader.api;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/**
 * Runtime state shared between the loader, the in-game GUI, and mods.
 * Mods loaded by the bootstrap are registered here; the in-game GUI (F8)
 * toggles their enabled flag. Hook callbacks should check
 * {@link #isEnabled(String)} and return early when disabled - already-loaded
 * classes cannot be unloaded, so a disabled mod's hooks must self-skip.
 */
public final class ModRuntime {

    public record LoadedMod(String id, String name, String version, boolean enabled) {}

    public enum SettingType { BOOLEAN, SLIDER }

    /** A GUI-editable mod setting. BOOLEAN values are 0/1; SLIDER values are clamped to [min,max]. */
    public record Setting(String modId, String key, String label, SettingType type,
                          double min, double max, double value, String unit) {}

    private static final ModRuntime INSTANCE = new ModRuntime();

    public static ModRuntime instance() { return INSTANCE; }

    private final Map<String, LoadedMod> mods = new LinkedHashMap<>();
    private final Map<String, Setting> settings = new LinkedHashMap<>();
    private int transformerTargetCount;
    private Path settingsModsDir;

    private ModRuntime() {}

    public synchronized void registerLoadedMod(String id, String name, String version) {
        LoadedMod existing = mods.get(id);
        boolean enabled = existing == null || existing.enabled();
        mods.put(id, new LoadedMod(id, name, version, enabled));
    }

    public synchronized List<LoadedMod> loadedMods() {
        return new ArrayList<>(mods.values());
    }

    public synchronized boolean isLoaded(String id) {
        return mods.containsKey(id);
    }

    public synchronized boolean isEnabled(String id) {
        LoadedMod mod = mods.get(id);
        return mod == null || mod.enabled();
    }

    public synchronized void setEnabled(String id, boolean enabled) {
        LoadedMod mod = mods.get(id);
        if (mod != null) mods.put(id, new LoadedMod(mod.id(), mod.name(), mod.version(), enabled));
    }

    public synchronized void setTransformerTargetCount(int count) {
        this.transformerTargetCount = count;
    }

    public synchronized int transformerTargetCount() {
        return transformerTargetCount;
    }

    // ------------------------------------------------------------------ settings

    public synchronized void setSettingsDir(Path modsDir) {
        this.settingsModsDir = modsDir;
    }

    public synchronized void registerSetting(String modId, String key, String label, SettingType type,
                                             double min, double max, double defaultValue, String unit) {
        String mapKey = modId + "\n" + key;
        Setting existing = settings.get(mapKey);
        double value = existing != null ? existing.value() : clamp(defaultValue, min, max);
        settings.put(mapKey, new Setting(modId, key, label, type, min, max, value, unit == null ? "" : unit));
    }

    public synchronized List<Setting> settingsFor(String modId) {
        List<Setting> out = new ArrayList<>();
        for (Setting setting : settings.values()) if (setting.modId().equals(modId)) out.add(setting);
        return out;
    }

    public synchronized double getSettingValue(String modId, String key, double fallback) {
        Setting setting = settings.get(modId + "\n" + key);
        return setting == null ? fallback : setting.value();
    }

    public synchronized boolean getBooleanSetting(String modId, String key, boolean fallback) {
        Setting setting = settings.get(modId + "\n" + key);
        return setting == null ? fallback : setting.value() != 0d;
    }

    public synchronized double getSliderSetting(String modId, String key, double fallback) {
        return getSettingValue(modId, key, fallback);
    }

    public synchronized void setSettingValue(String modId, String key, double value) {
        String mapKey = modId + "\n" + key;
        Setting setting = settings.get(mapKey);
        if (setting == null) return;
        double clamped = clamp(value, setting.min(), setting.max());
        if (setting.type() == SettingType.BOOLEAN) clamped = clamped != 0d ? 1d : 0d;
        settings.put(mapKey, new Setting(setting.modId(), setting.key(), setting.label(), setting.type(),
                setting.min(), setting.max(), clamped, setting.unit()));
        saveSettingsFor(modId);
    }

    /** Loads persisted values (mods/data/<id>/settings.properties) into already-registered settings. Returns count applied. */
    public synchronized int loadSettings() {
        if (settingsModsDir == null) return 0;
        int applied = 0;
        for (Setting setting : new ArrayList<>(settings.values())) {
            Path file = settingsFile(setting.modId());
            if (!Files.isRegularFile(file)) continue;
            Properties props = new Properties();
            try (InputStream in = Files.newInputStream(file)) {
                props.load(in);
            } catch (IOException e) {
                continue;
            }
            String raw = props.getProperty(setting.key());
            if (raw == null) continue;
            try {
                String trimmed = raw.trim();
                double parsed = trimmed.equalsIgnoreCase("true") ? 1d : trimmed.equalsIgnoreCase("false") ? 0d : Double.parseDouble(trimmed);
                double value = clamp(parsed, setting.min(), setting.max());
                if (setting.type() == SettingType.BOOLEAN) value = value != 0d ? 1d : 0d;
                settings.put(setting.modId() + "\n" + setting.key(), new Setting(setting.modId(), setting.key(),
                        setting.label(), setting.type(), setting.min(), setting.max(), value, setting.unit()));
                applied++;
            } catch (NumberFormatException ignored) {
            }
        }
        return applied;
    }

    private synchronized void saveSettingsFor(String modId) {
        if (settingsModsDir == null) return;
        Properties props = new Properties();
        for (Setting setting : settings.values()) {
            if (setting.modId().equals(modId)) props.setProperty(setting.key(), Double.toString(setting.value()));
        }
        try {
            Path file = settingsFile(modId);
            if (file.getParent() != null) Files.createDirectories(file.getParent());
            try (OutputStream out = Files.newOutputStream(file)) {
                props.store(out, "Genomeia mod settings for " + modId);
            }
        } catch (IOException ignored) {
            // Settings persistence must never crash the game.
        }
    }

    private Path settingsFile(String modId) {
        return settingsModsDir.resolve("data").resolve(modId).resolve("settings.properties");
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }
}
