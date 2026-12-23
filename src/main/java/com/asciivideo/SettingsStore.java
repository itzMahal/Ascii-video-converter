package com.asciivideo;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.Properties;

/**
 * Persists the desktop app's {@link Settings} as a small {@code .properties} file in the
 * user's per-account configuration directory, so saved palette, theme, resolution,
 * brightness/contrast, loop and intro choices are restored on every later launch —
 * including launches with {@code --hide-options}.
 *
 * <p>Location (first match wins):</p>
 * <ul>
 *   <li>system property {@code ascii.settings.file} (used by tests / portable setups)</li>
 *   <li>environment variable {@code ASCII_VIDEO_SETTINGS_FILE}</li>
 *   <li>Windows: {@code %APPDATA%\AsciiVideoConverter\settings.properties}</li>
 *   <li>macOS: {@code ~/Library/Application Support/AsciiVideoConverter/settings.properties}</li>
 *   <li>Linux/other: {@code $XDG_CONFIG_HOME/ascii-video-converter/settings.properties}
 *       (or {@code ~/.config/ascii-video-converter/settings.properties})</li>
 * </ul>
 */
public final class SettingsStore {

    public static final String FILE_PROPERTY = "ascii.settings.file";
    public static final String FILE_ENV = "ASCII_VIDEO_SETTINGS_FILE";

    private SettingsStore() {
    }

    /** Resolves the path of the persisted settings file for the current user. */
    public static Path settingsFile() {
        String override = System.getProperty(FILE_PROPERTY);
        if (override == null || override.isBlank()) {
            override = System.getenv(FILE_ENV);
        }
        if (override != null && !override.isBlank()) {
            return Path.of(override.trim()).toAbsolutePath().normalize();
        }
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String home = System.getProperty("user.home", ".");
        if (os.contains("win")) {
            String appData = System.getenv("APPDATA");
            Path base = (appData != null && !appData.isBlank())
                    ? Path.of(appData)
                    : Path.of(home, "AppData", "Roaming");
            return base.resolve("AsciiVideoConverter").resolve("settings.properties");
        }
        if (os.contains("mac") || os.contains("darwin")) {
            return Path.of(home, "Library", "Application Support", "AsciiVideoConverter",
                    "settings.properties");
        }
        String xdg = System.getenv("XDG_CONFIG_HOME");
        Path base = (xdg != null && !xdg.isBlank())
                ? Path.of(xdg)
                : Path.of(home, ".config");
        return base.resolve("ascii-video-converter").resolve("settings.properties");
    }

    /**
     * Loads saved settings into a fresh model. Missing, unreadable or partially corrupt
     * files fall back to the built-in defaults for the affected values.
     */
    public static Settings load() {
        Settings settings = new Settings();
        loadInto(settings);
        return settings;
    }

    /**
     * Applies saved values to {@code settings} in place. Returns true when a saved file
     * existed and was read (even if individual keys were missing).
     */
    public static boolean loadInto(Settings settings) {
        Path file = settingsFile();
        if (!Files.isRegularFile(file)) {
            return false;
        }
        Properties props = new Properties();
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            props.load(reader);
        } catch (IOException | IllegalArgumentException ex) {
            return false;
        }
        settings.setColumns(intValue(props, "columns", settings.columns()));
        settings.setCharHeight(intValue(props, "charHeight", settings.charHeight()));
        settings.setBrightness(intValue(props, "brightness", settings.brightness()));
        settings.setContrast(intValue(props, "contrast", settings.contrast()));
        settings.setPalette(enumValue(props, "palette", Settings.Palette.class, settings.palette()));
        settings.setTheme(enumValue(props, "theme", Settings.Theme.class, settings.theme()));
        settings.setLoop(booleanValue(props, "loop", settings.loop()));
        settings.setIntroEnabled(booleanValue(props, "introEnabled", settings.introEnabled()));
        settings.setIntroDurationMs(intValue(props, "introDurationMs", settings.introDurationMs()));
        settings.setIntroParticles(intValue(props, "introParticles", settings.introParticles()));
        settings.setIntroSpeed(intValue(props, "introSpeed", settings.introSpeed()));
        settings.setIntroDensity(intValue(props, "introDensity", settings.introDensity()));
        settings.setIntroCharSize(intValue(props, "introCharSize", settings.introCharSize()));
        settings.setIntroTransition(intValue(props, "introTransition", settings.introTransition()));
        return true;
    }

    /**
     * Writes the current settings to {@link #settingsFile()} atomically (temp file +
     * replace). Returns the file that was written.
     */
    public static Path save(Settings settings) throws IOException {
        if (settings == null) {
            throw new IllegalArgumentException("settings");
        }
        Path file = settingsFile();
        Path dir = file.getParent();
        if (dir != null) {
            Files.createDirectories(dir);
        }
        Properties props = toProperties(settings);
        Path temp = file.resolveSibling(file.getFileName().toString() + ".tmp");
        try (Writer writer = Files.newBufferedWriter(temp, StandardCharsets.UTF_8)) {
            props.store(writer, "ASCII Video Converter - saved settings");
        }
        try {
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException ex) {
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
        }
        return file;
    }

    /** Removes the saved settings file, if present. Returns true when a file was deleted. */
    public static boolean deleteSaved() {
        try {
            return Files.deleteIfExists(settingsFile());
        } catch (IOException ex) {
            return false;
        }
    }

    /** Snapshot of {@code settings} as persisted properties (also handy for diagnostics). */
    public static Properties toProperties(Settings settings) {
        Properties props = new Properties();
        props.setProperty("columns", Integer.toString(settings.columns()));
        props.setProperty("charHeight", Integer.toString(settings.charHeight()));
        props.setProperty("brightness", Integer.toString(settings.brightness()));
        props.setProperty("contrast", Integer.toString(settings.contrast()));
        props.setProperty("palette", settings.palette().name());
        props.setProperty("theme", settings.theme().name());
        props.setProperty("loop", Boolean.toString(settings.loop()));
        props.setProperty("introEnabled", Boolean.toString(settings.introEnabled()));
        props.setProperty("introDurationMs", Integer.toString(settings.introDurationMs()));
        props.setProperty("introParticles", Integer.toString(settings.introParticles()));
        props.setProperty("introSpeed", Integer.toString(settings.introSpeed()));
        props.setProperty("introDensity", Integer.toString(settings.introDensity()));
        props.setProperty("introCharSize", Integer.toString(settings.introCharSize()));
        props.setProperty("introTransition", Integer.toString(settings.introTransition()));
        return props;
    }

    private static int intValue(Properties props, String key, int fallback) {
        String raw = props.getProperty(key);
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    private static boolean booleanValue(Properties props, String key, boolean fallback) {
        String raw = props.getProperty(key);
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        String value = raw.trim().toLowerCase(Locale.ROOT);
        if (value.equals("true")) {
            return true;
        }
        if (value.equals("false")) {
            return false;
        }
        return fallback;
    }

    private static <E extends Enum<E>> E enumValue(Properties props, String key,
                                                   Class<E> type, E fallback) {
        String raw = props.getProperty(key);
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        String wanted = raw.trim();
        for (E constant : type.getEnumConstants()) {
            if (constant.name().equalsIgnoreCase(wanted)) {
                return constant;
            }
        }
        return fallback;
    }
}
