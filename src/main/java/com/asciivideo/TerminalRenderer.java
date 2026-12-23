package com.asciivideo;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Renders the shared {@link ASCIIConverter.AsciiFrame} / {@link AsciiIntro.Reveal} data
 * into ANSI terminal text. This is the terminal counterpart of the Swing preview: it
 * uses the exact same palette glyphs and theme colour ramp so the final intro frame and
 * the first played video frame are character-for-character and colour-for-colour equal.
 */
final class TerminalRenderer {

    enum ColorMode {
        AUTO, TRUECOLOR, ANSI256;

        static ColorMode parse(String value) {
            if (value == null) {
                return AUTO;
            }
            String v = value.trim().toLowerCase(Locale.ROOT);
            return switch (v) {
                case "auto" -> AUTO;
                case "truecolor", "24bit", "24-bit", "rgb" -> TRUECOLOR;
                case "256", "ansi256", "ansi" -> ANSI256;
                default -> throw new IllegalArgumentException("Unknown colour mode: " + value
                        + " (use auto, truecolor or 256)");
            };
        }
    }

    /** A character grid plus per-cell packed 0xRRGGBB colours. */
    static final class Canvas {
        final int cols;
        final int rows;
        final char[] chars;
        final int[] colors;

        Canvas(int cols, int rows) {
            this.cols = Math.max(1, cols);
            this.rows = Math.max(1, rows);
            this.chars = new char[this.cols * this.rows];
            this.colors = new int[this.cols * this.rows];
            clear();
        }

        void clear() {
            java.util.Arrays.fill(chars, ' ');
            java.util.Arrays.fill(colors, 0);
        }

        void put(int col, int row, char ch, int rgb) {
            if (col < 0 || col >= cols || row < 0 || row >= rows) {
                return;
            }
            int i = row * cols + col;
            chars[i] = ch;
            colors[i] = rgb;
        }
    }

    private final Map<Integer, Integer> ansiCache = new HashMap<>();
    private final boolean syncUpdates;

    private ColorMode requestedMode = ColorMode.AUTO;
    private boolean truecolor = true;
    private char[] ramp = " .".toCharArray();
    private Settings.Theme theme = Settings.Theme.PHOSPHOR;
    private int bgRgb = 0;
    /** Precomputed theme colour per gray intensity (0..255), rebuilt on settings changes. */
    private final int[] colorLut = new int[256];

    // Xterm 256-colour palette (R, G, B components per index).
    private static final int[] X_RGB = new int[256];
    private static final int[] X_G = new int[256];
    private static final int[] X_B = new int[256];

    static {
        int[] base = {
                0x000000, 0x800000, 0x008000, 0x808000, 0x000080, 0x800080, 0x008080, 0xC0C0C0,
                0x808080, 0xFF0000, 0x00FF00, 0xFFFF00, 0x0000FF, 0xFF00FF, 0x00FFFF, 0xFFFFFF
        };
        for (int i = 0; i < 16; i++) {
            X_RGB[i] = (base[i] >> 16) & 0xFF;
            X_G[i] = (base[i] >> 8) & 0xFF;
            X_B[i] = base[i] & 0xFF;
        }
        int[] levels = {0, 95, 135, 175, 215, 255};
        for (int r = 0; r < 6; r++) {
            for (int g = 0; g < 6; g++) {
                for (int b = 0; b < 6; b++) {
                    int idx = 16 + 36 * r + 6 * g + b;
                    X_RGB[idx] = levels[r];
                    X_G[idx] = levels[g];
                    X_B[idx] = levels[b];
                }
            }
        }
        for (int i = 0; i < 24; i++) {
            int v = 8 + 10 * i;
            X_RGB[232 + i] = v;
            X_G[232 + i] = v;
            X_B[232 + i] = v;
        }
    }

    TerminalRenderer(Settings settings, ColorMode mode, String terminalType) {
        this.requestedMode = mode != null ? mode : ColorMode.AUTO;
        this.syncUpdates = terminalType == null
                || !(terminalType.startsWith("windows") && !terminalType.contains("vtp"));
        this.truecolor = resolveTruecolor();
        applySettings(settings);
    }

    private boolean resolveTruecolor() {
        if (requestedMode == ColorMode.TRUECOLOR) {
            return true;
        }
        if (requestedMode == ColorMode.ANSI256) {
            return false;
        }
        String colorterm = env("COLORTERM").toLowerCase(Locale.ROOT);
        if (colorterm.contains("truecolor") || colorterm.contains("24bit")) {
            return true;
        }
        String term = env("TERM").toLowerCase(Locale.ROOT);
        if (term.contains("truecolor") || term.contains("24bit") || term.contains("direct")) {
            return true;
        }
        if (!env("WT_SESSION").isEmpty() || !env("WEZTERM_EXECUTABLE").isEmpty()) {
            return true; // Windows Terminal / WezTerm understand 24-bit SGR.
        }
        String program = env("TERM_PROGRAM");
        return program.equalsIgnoreCase("iTerm.app") || program.equalsIgnoreCase("WezTerm")
                || program.equalsIgnoreCase("vscode") || program.equalsIgnoreCase("ghostty");
    }

    private static String env(String key) {
        String value = System.getenv(key);
        return value == null ? "" : value;
    }

    boolean truecolor() {
        return truecolor;
    }

    String modeLabel() {
        return truecolor ? "truecolor" : "256";
    }

    void applySettings(Settings settings) {
        Settings s = settings != null ? settings : new Settings();
        this.ramp = s.palette().ramp().toCharArray();
        this.theme = s.theme();
        this.bgRgb = theme.backgroundRgb();
        for (int v = 0; v < 256; v++) {
            colorLut[v] = theme.colorForIntensity(v);
        }
        this.ansiCache.clear();
    }

    Canvas newCanvas(int cols, int rows) {
        return new Canvas(cols, rows);
    }

    /**
     * Fills the canvas from a converted ASCII frame using the same palette lookup and
     * theme colour ramp as {@link ASCIIConverter#render}. Cells outside the frame stay blank.
     */
    void renderVideo(Canvas c, ASCIIConverter.AsciiFrame frame) {
        c.clear();
        if (frame == null) {
            return;
        }
        final int cols = Math.min(c.cols, frame.columns());
        final int rows = Math.min(c.rows, frame.rows());
        final int rampSize = ramp.length;
        final int[] lut = colorLut;
        for (int row = 0; row < rows; row++) {
            int srcRow = row * frame.columns();
            int dstRow = row * c.cols;
            for (int col = 0; col < cols; col++) {
                int gi = frame.glyphIndexAt(srcRow + col);
                if (gi <= 0) {
                    continue;
                }
                if (gi >= rampSize) {
                    gi = rampSize - 1;
                }
                char ch = ramp[gi];
                if (ch == ' ') {
                    continue;
                }
                c.chars[dstRow + col] = ch;
                c.colors[dstRow + col] = lut[frame.intensityAt(srcRow + col) & 0xFF];
            }
        }
    }

    /**
     * Fills the canvas from an analysed intro target. {@code fade} (0..1) dims the exact
     * target colours while the picture fades in; at 1.0 the result is identical to
     * {@link #renderVideo} on the same frame.
     */
    void renderReveal(Canvas c, AsciiIntro.Reveal reveal, double fade) {
        c.clear();
        if (reveal == null || reveal.columns() != c.cols || reveal.rows() != c.rows) {
            return;
        }
        int cells = c.cols * c.rows;
        boolean full = fade >= 0.999;
        for (int i = 0; i < cells; i++) {
            char glyph = reveal.glyphAt(i);
            if (glyph == 0) {
                continue;
            }
            c.chars[i] = glyph;
            c.colors[i] = full ? reveal.colorAt(i) : scaleRgb(reveal.colorAt(i), fade);
        }
    }

    /** Multiplies the RGB channels of a packed colour; alpha is simulated against black. */
    static int scaleRgb(int rgb, double factor) {
        if (factor >= 0.999) {
            return rgb & 0xFFFFFF;
        }
        if (factor <= 0.001) {
            return 0;
        }
        int r = (int) Math.round(((rgb >> 16) & 0xFF) * factor);
        int g = (int) Math.round(((rgb >> 8) & 0xFF) * factor);
        int b = (int) Math.round((rgb & 0xFF) * factor);
        return (Math.min(255, r) << 16) | (Math.min(255, g) << 8) | Math.min(255, b);
    }

    /** Linear cross-fade of two packed colours. */
    static int mixRgb(int from, int to, double t) {
        if (t <= 0.001) {
            return from & 0xFFFFFF;
        }
        if (t >= 0.999) {
            return to & 0xFFFFFF;
        }
        int r = (int) Math.round(((from >> 16) & 0xFF) + (((to >> 16) & 0xFF) - ((from >> 16) & 0xFF)) * t);
        int g = (int) Math.round(((from >> 8) & 0xFF) + (((to >> 8) & 0xFF) - ((from >> 8) & 0xFF)) * t);
        int b = (int) Math.round((from & 0xFF) + ((to & 0xFF) - (from & 0xFF)) * t);
        return (r << 16) | (g << 8) | b;
    }

    /** Escape sequence that clears the screen, hides the cursor and sets the theme background. */
    String enterScreen() {
        return "\u001b[?1049h\u001b[2J\u001b[H" + backgroundSequence() + "\u001b[?25l";
    }

    /** Escape sequence that restores colours, the cursor and the user's normal screen. */
    String leaveScreen() {
        return "\u001b[0m\u001b[?25h\u001b[?1049l\u001b[0m";
    }

    private String backgroundSequence() {
        int r = (bgRgb >> 16) & 0xFF;
        int g = (bgRgb >> 8) & 0xFF;
        int b = bgRgb & 0xFF;
        if (truecolor) {
            return "\u001b[48;2;" + r + ";" + g + ";" + b + "m";
        }
        return "\u001b[48;5;" + ansi256(r, g, b) + "m";
    }

    /**
     * Converts a canvas to one full-screen ANSI update, centred horizontally with
     * {@code padX} spaces and aligned to the top row; the optional HUD is written on the
     * bottom terminal row. Cursor addressing is used instead of newlines so the screen
     * never scrolls.
     */
    String toAnsi(Canvas c, int padX, int termCols, int termRows, String hudLine, int hudRgb) {
        return toAnsi(c, padX, 0, termCols, termRows, hudLine, hudRgb);
    }

    /**
     * Same as {@link #toAnsi(Canvas, int, int, int, String, int)} with an additional top
     * padding of {@code padY} blank rows, used when a manually reduced grid is centred
     * vertically in the terminal.
     *
     * <p>The HUD line is a pure overlay on the last terminal row: it is written even when
     * the picture reaches that row (the whole picture normally uses every terminal row),
     * in which case it replaces the bottom picture row for that update. Passing
     * {@code null} redraws the uncovered picture row again.</p>
     */
    String toAnsi(Canvas c, int padX, int padY, int termCols, int termRows, String hudLine, int hudRgb) {
        // Pre-size for the worst case (one 24-bit SGR escape per cell) so the buffer never
        // has to grow or copy during the hot per-frame path.
        StringBuilder sb = new StringBuilder(c.cols * c.rows * (truecolor ? 22 : 10) + 512);
        if (syncUpdates) {
            sb.append("\u001b[?2026h");
        }
        sb.append("\u001b[H");
        sb.append(backgroundSequence());
        int lastFg = -1;
        int top = Math.max(0, Math.min(padY, Math.max(0, termRows - c.rows)));
        for (int row = 0; row < top; row++) {
            // Wipe rows above a vertically centred picture so old content never lingers there.
            if (row > 0) {
                sb.append("\u001b[").append(row + 1).append(";1H");
            }
            sb.append("\u001b[2K");
        }

        for (int row = 0; row < c.rows; row++) {
            int screenRow = top + row;
            if (screenRow > 0) {
                sb.append("\u001b[").append(screenRow + 1).append(";1H");
            }
            if (padX > 0) {
                sb.append(" ".repeat(padX));
            }
            int rowStart = row * c.cols;
            int end = c.cols;
            while (end > 0 && c.chars[rowStart + end - 1] == ' ') {
                end--;
            }
            for (int col = 0; col < end; col++) {
                char ch = c.chars[rowStart + col];
                if (ch == ' ') {
                    sb.append(' ');
                    continue;
                }
                int rgb = c.colors[rowStart + col] & 0xFFFFFF;
                if (rgb != lastFg) {
                    appendFg(sb, rgb);
                    lastFg = rgb;
                }
                sb.append(ch);
            }
            sb.append("\u001b[39m\u001b[K");
            lastFg = -1;
        }

        int contentEnd = top + c.rows; // first terminal row below the picture (0-based)
        if (hudLine != null && termRows > 0) {
            if (contentEnd < termRows - 1) {
                sb.append("\u001b[").append(contentEnd + 1).append(";1H\u001b[J");
            }
            sb.append("\u001b[").append(termRows).append(";1H");
            String line = truncate(hudLine, Math.max(1, termCols));
            if ((hudRgb & 0xFFFFFF) != lastFg) {
                appendFg(sb, hudRgb & 0xFFFFFF);
            }
            sb.append(line).append("\u001b[39m\u001b[K");
        } else if (contentEnd < termRows) {
            sb.append("\u001b[").append(contentEnd + 1).append(";1H\u001b[J");
        }
        sb.append("\u001b[0m");
        if (syncUpdates) {
            sb.append("\u001b[?2026l");
        }
        return sb.toString();
    }

    private void appendFg(StringBuilder sb, int rgb) {
        int r = (rgb >> 16) & 0xFF;
        int g = (rgb >> 8) & 0xFF;
        int b = rgb & 0xFF;
        if (truecolor) {
            sb.append("\u001b[38;2;").append(r).append(';').append(g).append(';').append(b).append('m');
        } else {
            sb.append("\u001b[38;5;").append(ansi256(r, g, b)).append('m');
        }
    }

    private int ansi256(int r, int g, int b) {
        int key = ((r & 0xFF) << 16) | ((g & 0xFF) << 8) | (b & 0xFF);
        Integer cached = ansiCache.get(key);
        if (cached != null) {
            return cached;
        }
        int best = 0;
        int bestDist = Integer.MAX_VALUE;
        for (int i = 0; i < 256; i++) {
            int dr = X_RGB[i] - r;
            int dg = X_G[i] - g;
            int db = X_B[i] - b;
            int dist = dr * dr * 3 + dg * dg * 4 + db * db * 2;
            if (dist < bestDist) {
                bestDist = dist;
                best = i;
            }
        }
        if (ansiCache.size() > 8192) {
            ansiCache.clear();
        }
        ansiCache.put(key, best);
        return best;
    }

    /**
     * Builds a clean, friendly error screen (used for invalid, missing, unsupported or
     * undecodable videos) with a retry/exit hint.
     */
    String errorScreen(String message, int termCols, int termRows) {
        return messageScreen("ASCII PLAYER", message, "ESC  exit      R  retry", termCols, termRows);
    }

    /** Centred heading + wrapped body + dim hint line, used for errors and loading. */
    String messageScreen(String heading, String body, String hint, int termCols, int termRows) {
        StringBuilder sb = new StringBuilder();
        sb.append("\u001b[2J\u001b[H\u001b[?25l");
        int width = Math.max(30, termCols);
        List<String> lines = new ArrayList<>();
        String text = body == null ? "" : body.replace("\r", "");
        for (String raw : text.split("\n", -1)) {
            if (raw.isEmpty()) {
                lines.add("");
                continue;
            }
            lines.addAll(wrap(raw, Math.max(20, width - 6)));
        }
        int bodyLines = 2 + lines.size() + 2;
        int top = Math.max(0, (termRows - bodyLines) / 2);
        int left = Math.min(2, Math.max(0, width - 20));
        int accent = theme.brightColor().getRGB() & 0xFFFFFF;
        int normal = mixRgb(theme.dimColor().getRGB(), 0xFFFFFF, 0.75);
        int dim = mixRgb(theme.dimColor().getRGB(), bgRgb, 0.35);

        StringBuilder out = new StringBuilder();
        for (int i = 0; i < top; i++) {
            out.append("\r\n");
        }
        out.append(" ".repeat(left));
        appendFg(out, accent);
        out.append(heading);
        out.append("\u001b[39m\r\n\r\n");
        for (String line : lines) {
            out.append(" ".repeat(left));
            appendFg(out, normal);
            out.append(line);
            out.append("\u001b[39m\r\n");
        }
        out.append("\r\n");
        out.append(" ".repeat(left));
        appendFg(out, dim);
        out.append(hint == null ? "" : hint);
        out.append("\u001b[0m\r\n");
        sb.append(out);
        return sb.toString();
    }

    static String truncate(String s, int max) {
        if (s == null) {
            return "";
        }
        return s.length() <= max ? s : s.substring(0, Math.max(0, max));
    }

    static List<String> wrap(String text, int width) {
        List<String> out = new ArrayList<>();
        StringBuilder line = new StringBuilder();
        for (String word : text.split("\\s+")) {
            if (word.isEmpty()) {
                continue;
            }
            if (line.length() > 0 && line.length() + 1 + word.length() > width) {
                out.add(line.toString());
                line.setLength(0);
            }
            while (word.length() > width) {
                if (line.length() > 0) {
                    out.add(line.toString());
                    line.setLength(0);
                }
                out.add(word.substring(0, width));
                word = word.substring(width);
            }
            if (line.length() > 0) {
                line.append(' ');
            }
            line.append(word);
        }
        if (line.length() > 0) {
            out.add(line.toString());
        }
        return out;
    }
}
