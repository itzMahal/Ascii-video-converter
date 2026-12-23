package com.asciivideo;

import java.awt.Color;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Central, UI-agnostic settings model shared by the window, the playback engine
 * and the ASCII converter.
 *
 * <p>The window mutates this model and notifies listeners. {@link #copy()} produces
 * an immutable-by-convention snapshot that can safely be handed to worker threads.</p>
 */
public final class Settings {

    public static final int MIN_COLUMNS = 40;
    public static final int MAX_COLUMNS = 280;
    public static final int DEFAULT_COLUMNS = 140;

    /** Height of one character cell in pixels (the cell width follows the font metrics). */
    public static final int MIN_CHAR_HEIGHT = 6;
    public static final int MAX_CHAR_HEIGHT = 28;
    public static final int DEFAULT_CHAR_HEIGHT = 14;

    /** Brightness offset in 8-bit gray levels. */
    public static final int MIN_BRIGHTNESS = -100;
    public static final int MAX_BRIGHTNESS = 100;
    public static final int DEFAULT_BRIGHTNESS = 0;

    /** Contrast as a percentage of the original contrast (50 = 0.5x, 250 = 2.5x). */
    public static final int MIN_CONTRAST = 50;
    public static final int MAX_CONTRAST = 250;
    public static final int DEFAULT_CONTRAST = 100;

    public static final boolean DEFAULT_LOOP = true;

    /** Total length of the animated ASCII intro in milliseconds (3 to 8 seconds). */
    public static final int MIN_INTRO_DURATION_MS = 3_000;
    public static final int MAX_INTRO_DURATION_MS = 8_000;
    public static final int DEFAULT_INTRO_DURATION_MS = 5_000;

    /** Number of floating characters before the density multiplier is applied. */
    public static final int MIN_INTRO_PARTICLES = 200;
    public static final int MAX_INTRO_PARTICLES = 3_000;
    public static final int DEFAULT_INTRO_PARTICLES = 900;

    /** Floating movement speed as a percentage of the default drift. */
    public static final int MIN_INTRO_SPEED = 30;
    public static final int MAX_INTRO_SPEED = 250;
    public static final int DEFAULT_INTRO_SPEED = 100;

    /** Character density as a percentage multiplier on the particle count. */
    public static final int MIN_INTRO_DENSITY = 25;
    public static final int MAX_INTRO_DENSITY = 250;
    public static final int DEFAULT_INTRO_DENSITY = 100;

    /** Floating glyph size as a percentage of the default bubble size. */
    public static final int MIN_INTRO_CHAR_SIZE = 60;
    public static final int MAX_INTRO_CHAR_SIZE = 180;
    public static final int DEFAULT_INTRO_CHAR_SIZE = 100;

    /** Transition smoothness: longer, gentler convergence into the first frame (0..100%). */
    public static final int MIN_INTRO_TRANSITION = 0;
    public static final int MAX_INTRO_TRANSITION = 100;
    public static final int DEFAULT_INTRO_TRANSITION = 55;

    public static final boolean DEFAULT_INTRO_ENABLED = true;

    /**
     * ASCII character palettes. Characters are ordered from darkest (space) to
     * brightest (dense glyph) so a gray value maps directly onto a ramp index.
     */
    public enum Palette {
        PEAK("Detailed (Peak)",
                " .'`^\",:;Il!i><~+_-?][}{1)(|\\/tfjrxnuvczXYUJCLQ0OZmwqpdbkhao*#MW&8%B@$"),
        CLASSIC("Classic", " .:-=+*#%@"),
        BLOCKS("Blocks", " \u2591\u2592\u2593\u2588"),
        MINIMAL("Minimal", " .+*#@"),
        BINARY("Binary", " 01");

        private final String displayName;
        private final String ramp;

        Palette(String displayName, String ramp) {
            this.displayName = displayName;
            this.ramp = ramp;
        }

        /** Human readable name used in the palette selector. */
        public String displayName() {
            return displayName;
        }

        /** Characters ordered from darkest to brightest. Index 0 is always a space. */
        public String ramp() {
            return ramp;
        }

        public char charAt(int index) {
            return ramp.charAt(index);
        }

        public int size() {
            return ramp.length();
        }

        @Override
        public String toString() {
            return displayName;
        }
    }

    /**
     * Colour themes for the rendered ASCII art. Every theme blends from a dim
     * colour (low intensity cells) to a bright colour (high intensity cells).
     */
    public enum Theme {
        PHOSPHOR("Phosphor Green", 0x1C9156, 0xCCFFDF, 0x030806),
        MONO("Mono White", 0x93A1B5, 0xFFFFFF, 0x06080C),
        AMBER("Amber CRT", 0xC97A1B, 0xFFE3B0, 0x0B0703),
        ICE("Ice Blue", 0x2C8FCE, 0xD4F3FF, 0x040A10);

        private final String displayName;
        private final int dimRgb;
        private final int brightRgb;
        private final int backgroundRgb;

        Theme(String displayName, int dimRgb, int brightRgb, int backgroundRgb) {
            this.displayName = displayName;
            this.dimRgb = dimRgb;
            this.brightRgb = brightRgb;
            this.backgroundRgb = backgroundRgb;
        }

        public String displayName() {
            return displayName;
        }

        public Color dimColor() {
            return new Color(dimRgb);
        }

        public Color brightColor() {
            return new Color(brightRgb);
        }

        public Color backgroundColor() {
            return new Color(backgroundRgb);
        }

        /** Packed 0xRRGGBB background colour. */
        public int backgroundRgb() {
            return backgroundRgb;
        }

        /** Packed 0xRRGGBB colour for a cell of the given intensity (0..255). */
        public int colorForIntensity(int intensity) {
            double t = Math.max(0, Math.min(255, intensity)) / 255.0;
            int r = (int) Math.round(((dimRgb >> 16) & 0xFF) + (((brightRgb >> 16) & 0xFF) - ((dimRgb >> 16) & 0xFF)) * t);
            int g = (int) Math.round(((dimRgb >> 8) & 0xFF) + (((brightRgb >> 8) & 0xFF) - ((dimRgb >> 8) & 0xFF)) * t);
            int b = (int) Math.round((dimRgb & 0xFF) + ((brightRgb & 0xFF) - (dimRgb & 0xFF)) * t);
            return (r << 16) | (g << 8) | b;
        }

        @Override
        public String toString() {
            return displayName;
        }
    }

    private final List<Consumer<Settings>> listeners = new CopyOnWriteArrayList<>();

    private int columns = DEFAULT_COLUMNS;
    /**
     * Optional explicit row count for the ASCII grid (0 = derive rows from the video's
     * aspect ratio, the desktop behaviour). The terminal player sets this when its wide
     * layout fills the terminal instead of letterboxing to the video's shape.
     */
    private int forcedGridRows = 0;
    private int charHeight = DEFAULT_CHAR_HEIGHT;
    private int brightness = DEFAULT_BRIGHTNESS;
    private int contrast = DEFAULT_CONTRAST;
    private Palette palette = Palette.PEAK;
    private Theme theme = Theme.PHOSPHOR;
    private boolean loop = DEFAULT_LOOP;
    private boolean introEnabled = DEFAULT_INTRO_ENABLED;
    private int introDurationMs = DEFAULT_INTRO_DURATION_MS;
    private int introParticles = DEFAULT_INTRO_PARTICLES;
    private int introSpeed = DEFAULT_INTRO_SPEED;
    private int introDensity = DEFAULT_INTRO_DENSITY;
    private int introCharSize = DEFAULT_INTRO_CHAR_SIZE;
    private int introTransition = DEFAULT_INTRO_TRANSITION;

    public void addListener(Consumer<Settings> listener) {
        if (listener != null) {
            listeners.add(listener);
        }
    }

    public void removeListener(Consumer<Settings> listener) {
        listeners.remove(listener);
    }

    private void fireChanged() {
        for (Consumer<Settings> listener : listeners) {
            listener.accept(this);
        }
    }

    public int columns() {
        return columns;
    }

    public void setColumns(int value) {
        int clamped = clamp(value, MIN_COLUMNS, MAX_COLUMNS);
        if (clamped != columns) {
            columns = clamped;
            fireChanged();
        }
    }

    /**
     * Explicit ASCII grid row count, or 0 to derive the rows from the video aspect ratio.
     * Used by the terminal player's wide layout; the desktop app leaves this at 0.
     */
    public int forcedGridRows() {
        return forcedGridRows;
    }

    public void setForcedGridRows(int value) {
        int next = Math.max(0, value);
        if (next != forcedGridRows) {
            forcedGridRows = next;
            fireChanged();
        }
    }

    public int charHeight() {
        return charHeight;
    }

    public void setCharHeight(int value) {
        int clamped = clamp(value, MIN_CHAR_HEIGHT, MAX_CHAR_HEIGHT);
        if (clamped != charHeight) {
            charHeight = clamped;
            fireChanged();
        }
    }

    public int brightness() {
        return brightness;
    }

    public void setBrightness(int value) {
        int clamped = clamp(value, MIN_BRIGHTNESS, MAX_BRIGHTNESS);
        if (clamped != brightness) {
            brightness = clamped;
            fireChanged();
        }
    }

    /** Contrast in percent (50..250). */
    public int contrast() {
        return contrast;
    }

    public void setContrast(int percent) {
        int clamped = clamp(percent, MIN_CONTRAST, MAX_CONTRAST);
        if (clamped != contrast) {
            contrast = clamped;
            fireChanged();
        }
    }

    /** Contrast multiplier used with OpenCV's convertTo (0.5 .. 2.5). */
    public double contrastFactor() {
        return contrast / 100.0;
    }

    /** Brightness offset in 8-bit gray levels (-100 .. 100). */
    public double brightnessValue() {
        return brightness;
    }

    /** Reset brightness and contrast together, firing a single change event. */
    public void resetImageAdjustments() {
        if (brightness != DEFAULT_BRIGHTNESS || contrast != DEFAULT_CONTRAST) {
            brightness = DEFAULT_BRIGHTNESS;
            contrast = DEFAULT_CONTRAST;
            fireChanged();
        }
    }

    public Palette palette() {
        return palette;
    }

    public void setPalette(Palette value) {
        Palette next = Objects.requireNonNull(value, "palette");
        if (next != palette) {
            palette = next;
            fireChanged();
        }
    }

    public Theme theme() {
        return theme;
    }

    public void setTheme(Theme value) {
        Theme next = Objects.requireNonNull(value, "theme");
        if (next != theme) {
            theme = next;
            fireChanged();
        }
    }

    public boolean loop() {
        return loop;
    }

    public void setLoop(boolean value) {
        if (value != loop) {
            loop = value;
            fireChanged();
        }
    }

    /** Whether the animated ASCII character intro plays before each video starts. */
    public boolean introEnabled() {
        return introEnabled;
    }

    public void setIntroEnabled(boolean value) {
        if (value != introEnabled) {
            introEnabled = value;
            fireChanged();
        }
    }

    /** Total intro length in milliseconds (3000..8000). */
    public int introDurationMs() {
        return introDurationMs;
    }

    public void setIntroDurationMs(int value) {
        int clamped = clamp(value, MIN_INTRO_DURATION_MS, MAX_INTRO_DURATION_MS);
        if (clamped != introDurationMs) {
            introDurationMs = clamped;
            fireChanged();
        }
    }

    /** Base number of floating characters before the density multiplier is applied. */
    public int introParticles() {
        return introParticles;
    }

    public void setIntroParticles(int value) {
        int clamped = clamp(value, MIN_INTRO_PARTICLES, MAX_INTRO_PARTICLES);
        if (clamped != introParticles) {
            introParticles = clamped;
            fireChanged();
        }
    }

    /** Floating movement speed as a percentage of the default drift (30..250). */
    public int introSpeed() {
        return introSpeed;
    }

    public void setIntroSpeed(int percent) {
        int clamped = clamp(percent, MIN_INTRO_SPEED, MAX_INTRO_SPEED);
        if (clamped != introSpeed) {
            introSpeed = clamped;
            fireChanged();
        }
    }

    /** Character density as a percentage multiplier on the particle count (25..250). */
    public int introDensity() {
        return introDensity;
    }

    public void setIntroDensity(int percent) {
        int clamped = clamp(percent, MIN_INTRO_DENSITY, MAX_INTRO_DENSITY);
        if (clamped != introDensity) {
            introDensity = clamped;
            fireChanged();
        }
    }

    /** Floating glyph size as a percentage of the default bubble size (60..180). */
    public int introCharSize() {
        return introCharSize;
    }

    public void setIntroCharSize(int percent) {
        int clamped = clamp(percent, MIN_INTRO_CHAR_SIZE, MAX_INTRO_CHAR_SIZE);
        if (clamped != introCharSize) {
            introCharSize = clamped;
            fireChanged();
        }
    }

    /** Transition smoothness, 0..100%; higher values use a longer, gentler assembly. */
    public int introTransition() {
        return introTransition;
    }

    public void setIntroTransition(int percent) {
        int clamped = clamp(percent, MIN_INTRO_TRANSITION, MAX_INTRO_TRANSITION);
        if (clamped != introTransition) {
            introTransition = clamped;
            fireChanged();
        }
    }

    /** Restore the intro to its defaults, firing a single change event. */
    public void resetIntro() {
        if (!introEnabled || introDurationMs != DEFAULT_INTRO_DURATION_MS
                || introParticles != DEFAULT_INTRO_PARTICLES || introSpeed != DEFAULT_INTRO_SPEED
                || introDensity != DEFAULT_INTRO_DENSITY || introCharSize != DEFAULT_INTRO_CHAR_SIZE
                || introTransition != DEFAULT_INTRO_TRANSITION) {
            introEnabled = DEFAULT_INTRO_ENABLED;
            introDurationMs = DEFAULT_INTRO_DURATION_MS;
            introParticles = DEFAULT_INTRO_PARTICLES;
            introSpeed = DEFAULT_INTRO_SPEED;
            introDensity = DEFAULT_INTRO_DENSITY;
            introCharSize = DEFAULT_INTRO_CHAR_SIZE;
            introTransition = DEFAULT_INTRO_TRANSITION;
            fireChanged();
        }
    }

    /** Independent snapshot with the same values (listeners are not copied). */
    public Settings copy() {
        Settings copy = new Settings();
        copy.columns = columns;
        copy.forcedGridRows = forcedGridRows;
        copy.charHeight = charHeight;
        copy.brightness = brightness;
        copy.contrast = contrast;
        copy.palette = palette;
        copy.theme = theme;
        copy.loop = loop;
        copy.introEnabled = introEnabled;
        copy.introDurationMs = introDurationMs;
        copy.introParticles = introParticles;
        copy.introSpeed = introSpeed;
        copy.introDensity = introDensity;
        copy.introCharSize = introCharSize;
        copy.introTransition = introTransition;
        return copy;
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
