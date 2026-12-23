package com.asciivideo;

import java.nio.file.Path;

/** Parsed command-line options for the terminal experience. */
final class TerminalOptions {
    /**
     * How the ASCII grid is fitted to the terminal. {@link #FIT} keeps the video's natural
     * shape, using every row it can and centring the picture (no stretching); {@link #FILL}
     * uses every column and row, giving the biggest picture but stretching it when the
     * terminal is wider than the video.
     */
    enum Layout {
        FILL, FIT;

        static Layout parse(String text) {
            String v = text == null ? "" : text.trim().toLowerCase(java.util.Locale.ROOT);
            return switch (v) {
                case "fill", "wide", "stretch" -> FILL;
                case "fit", "aspect", "natural" -> FIT;
                default -> throw new IllegalArgumentException("Unknown layout '" + text
                        + "' (use fill or fit)");
            };
        }
    }

    Path video;
    /** Terminal layout: natural shape without stretching (default) or fill the terminal. */
    Layout layout = Layout.FIT;

    boolean noRelaunch;
    boolean noIntro;
    /** Automatic exit after this many seconds (0 = run until the user exits). */
    int seconds;

    Integer columns;
    /**
     * Output frame cap. The default is high enough that every frame the player delivers
     * (at the video's own rate) is drawn, exactly like the desktop preview; lower it with
     * {@code --fps N} for slow terminals or high refresh-rate sources.
     */
    int fpsCap = 120;
    Boolean loop;
    Settings.Palette palette;
    Settings.Theme theme;
    Integer brightness;
    Integer contrast;

    Integer introDurationMs;
    Integer introParticles;
    Integer introSpeed;
    Integer introDensity;
    Integer introCharSize;
    Integer introTransition;

    TerminalRenderer.ColorMode colorMode = TerminalRenderer.ColorMode.AUTO;
    boolean showHelp;
}
