package com.asciivideo;

import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Converts OpenCV video frames into ASCII cells and rasterises those cells into a
 * {@link BufferedImage}. The class is the performance-critical core of the app:
 *
 * <ol>
 *   <li><b>convert()</b> &ndash; BGR frame &rarr; grayscale &rarr; area-averaged downscale to the
 *       character grid &rarr; contrast/brightness &rarr; compact byte arrays of palette indices.</li>
 *   <li><b>render()</b> &ndash; stamps pre-antialiased glyph masks from a cached atlas into an
 *       int[] pixel buffer. No text layout happens per frame and no per-frame memory is allocated.</li>
 * </ol>
 *
 * <p>All OpenCV scratch buffers and render buffers are reused. Public methods are
 * synchronized; conversion takes a few milliseconds, so contention is negligible.</p>
 */
public final class ASCIIConverter {

    /** Immutable ASCII snapshot of a single video frame. */
    public static final class AsciiFrame {
        private final int columns;
        private final int rows;
        private final byte[] glyphs;
        private final byte[] intensities;
        private final long videoFrame;
        private final double fps;
        private final double timestampSeconds;

        AsciiFrame(int columns, int rows, byte[] glyphs, byte[] intensities, long videoFrame, double fps) {
            this.columns = columns;
            this.rows = rows;
            this.glyphs = glyphs;
            this.intensities = intensities;
            this.videoFrame = videoFrame;
            this.fps = fps;
            this.timestampSeconds = fps > 0 ? videoFrame / fps : 0.0;
        }

        public int columns() {
            return columns;
        }

        public int rows() {
            return rows;
        }

        public int cellCount() {
            return columns * rows;
        }

        /** Palette index (0 = space) of a cell in row-major order. */
        public int glyphIndexAt(int index) {
            return glyphs[index] & 0xFF;
        }

        /** Adjusted gray intensity (0..255) of a cell; used for colour shading. */
        public int intensityAt(int index) {
            return intensities[index] & 0xFF;
        }

        /** Zero-based index of the source frame this snapshot was made from. */
        public long videoFrame() {
            return videoFrame;
        }

        public double timestampSeconds() {
            return timestampSeconds;
        }

        public double sourceFps() {
            return fps;
        }
    }

    // ------------------------------------------------------------------
    // Font selection
    // ------------------------------------------------------------------

    private static volatile String monospaceFamily;

    /** Preferred installed monospace family that can draw ASCII art and block glyphs. */
    public static String monospaceFamily() {
        String family = monospaceFamily;
        if (family == null) {
            family = detectMonospaceFamily();
            monospaceFamily = family;
        }
        return family;
    }

    private static String detectMonospaceFamily() {
        String sample = "ABCxyz0189@#%*+=-:. \u2588\u2593\u2592\u2591\u2554\u2557\u255A\u255D\u2550\u2551";
        String[] candidates = {
                "JetBrains Mono", "Cascadia Mono", "Cascadia Code", "Consolas",
                "DejaVu Sans Mono", "Liberation Mono", "Ubuntu Mono", "Noto Sans Mono",
                "Menlo", "Monaco", "SF Mono", "Andale Mono", "Courier New"
        };
        Set<String> installed = new HashSet<>();
        try {
            installed.addAll(Arrays.asList(GraphicsEnvironment.getLocalGraphicsEnvironment()
                    .getAvailableFontFamilyNames(Locale.ROOT)));
        } catch (Throwable ignored) {
            // Headless or restricted environments: fall through to logical font probing.
        }
        for (String candidate : candidates) {
            boolean present = installed.contains(candidate);
            if (!present) {
                Font probe = new Font(candidate, Font.PLAIN, 12);
                present = candidate.equalsIgnoreCase(probe.getFamily());
            }
            if (!present) {
                continue;
            }
            Font font = new Font(candidate, Font.BOLD, 12);
            if (font.canDisplayUpTo(sample) == -1) {
                return font.getFamily();
            }
        }
        return Font.MONOSPACED;
    }

    /** A font from the selected monospace family. */
    public static Font monospace(int style, float size) {
        return new Font(monospaceFamily(), style, 12).deriveFont(style, size);
    }

    /** A font from the selected monospace family, integer size variant. */
    public static Font monospace(int style, int size) {
        return new Font(monospaceFamily(), style, size);
    }

    // ------------------------------------------------------------------
    // State
    // ------------------------------------------------------------------

    private Settings config = new Settings();
    private int columns;
    /** Explicit row count from the settings (0 = natural aspect ratio), mirrored from applySettings. */
    private int forcedRows;
    private int charHeight = -1;

    /** Pixel size of one character cell in the rendered image. */
    private int cellW = 1;
    private int cellH = 1;

    private String paletteRamp = "";
    private int paletteLength;
    private final byte[] rampLut = new byte[256];
    private final int[] colorLut = new int[256];
    private int backgroundRgb;

    // Character grid + reusable OpenCV scratch buffers.
    private int gridCols = -1;
    private int gridRows = -1;
    private int gridVideoW = -1;
    private int gridVideoH = -1;
    private int gridCellW = -1;
    private int gridCellH = -1;
    private int gridForcedRows = -1;
    private final Mat gray = new Mat();
    private final Mat small = new Mat();
    private final Mat adjusted = new Mat();
    private byte[] grayBytes = new byte[0];

    /** Immutable metrics of the current character cell, used to align overlays with rendered glyphs. */
    public static final class CellLayout {
        public final int cellWidth;
        public final int cellHeight;
        /** Point size of the glyph font in native output pixels. */
        public final float fontSize;
        /** Baseline offset from the top of a cell in native output pixels. */
        public final int baseline;
        /** Horizontal advance of a monospace character in native output pixels. */
        public final int advance;

        CellLayout(int cellWidth, int cellHeight, float fontSize, int baseline, int advance) {
            this.cellWidth = cellWidth;
            this.cellHeight = cellHeight;
            this.fontSize = fontSize;
            this.baseline = baseline;
            this.advance = advance;
        }
    }

    // Glyph atlas: one antialiased alpha mask per palette character.
    private Font glyphFont;
    private byte[][] glyphMasks = new byte[0][];
    private String atlasRamp = "";
    private int atlasCellW = -1;
    private int atlasCellH = -1;
    private int atlasBaseline = 0;
    private int atlasAdvance = 1;

    // Two alternating output images so the previously returned image stays valid for a repaint.
    private final BufferedImage[] renderBuffers = new BufferedImage[2];
    private int renderToggle;

    public ASCIIConverter() {
        this(new Settings());
    }

    public ASCIIConverter(Settings initial) {
        applySettings(initial != null ? initial : new Settings());
    }

    /**
     * Applies a snapshot of the settings. Cached LUTs are rebuilt immediately; the
     * glyph atlas is rebuilt lazily on the next render.
     */
    public synchronized void applySettings(Settings settings) {
        Settings copy = (settings != null ? settings : new Settings()).copy();
        this.config = copy;
        this.columns = copy.columns();
        this.forcedRows = copy.forcedGridRows();

        Settings.Palette palette = copy.palette();
        this.paletteRamp = palette.ramp();
        this.paletteLength = paletteRamp.length();

        Settings.Theme theme = copy.theme();
        this.backgroundRgb = theme.backgroundRgb();
        for (int v = 0; v < 256; v++) {
            colorLut[v] = theme.colorForIntensity(v);
        }
        for (int v = 0; v < 256; v++) {
            int index = (int) Math.round(v * (paletteLength - 1) / 255.0);
            rampLut[v] = (byte) Math.max(0, Math.min(paletteLength - 1, index));
        }

        if (this.charHeight != copy.charHeight()) {
            this.charHeight = copy.charHeight();
            updateCellMetrics();
        }
    }

    private void updateCellMetrics() {
        float size = Math.max(4f, charHeight * 0.95f);
        Font font = monospace(Font.BOLD, size);
        BufferedImage scratch = new BufferedImage(4, 4, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = scratch.createGraphics();
        g.setFont(font);
        FontMetrics fm = g.getFontMetrics();
        int textHeight = fm.getAscent() + fm.getDescent();
        if (textHeight > charHeight) {
            // Shrink slightly so ascenders and descenders never get clipped by the cell.
            size = size * charHeight / (textHeight + 0.75f);
            font = monospace(Font.BOLD, size);
            g.setFont(font);
            fm = g.getFontMetrics();
        }
        cellW = Math.max(3, fm.charWidth('M'));
        cellH = charHeight;
        glyphFont = font;
        g.dispose();

        gridCols = -1;   // force grid + scratch Mat recreation
        gridRows = -1;
        atlasCellW = -1; // force glyph atlas rebuild
    }

    // ------------------------------------------------------------------
    // Frame -> ASCII cells
    // ------------------------------------------------------------------

    private void ensureGrid(int videoW, int videoH) {
        if (gridCols == columns && gridCols > 0 && gridVideoW == videoW && gridVideoH == videoH
                && gridCellW == cellW && gridCellH == cellH && gridForcedRows == forcedRows) {
            return;
        }
        double aspect = (double) videoW / (double) videoH;
        // (cols * cellW) / (rows * cellH) == video aspect  =>  rows = cols * cellW / (aspect * cellH)
        // A forced row count (terminal "wide" fill) overrides the aspect-derived height.
        int rows = forcedRows > 0 ? forcedRows
                : (int) Math.round(columns * (double) cellW / (aspect * cellH));
        rows = Math.max(1, rows);

        gridCols = columns;
        gridRows = rows;
        gridVideoW = videoW;
        gridVideoH = videoH;
        gridCellW = cellW;
        gridCellH = cellH;
        gridForcedRows = forcedRows;

        gray.release();
        small.release();
        adjusted.release();
        small.create(rows, columns, CvType.CV_8UC1);
        adjusted.create(rows, columns, CvType.CV_8UC1);
        grayBytes = new byte[columns * rows];
    }

    /**
     * Converts a BGR video frame into an {@link AsciiFrame}.
     *
     * @param bgrFrame   decoded source frame (CV_8UC3)
     * @param videoFrame zero-based source frame index (used for timestamps)
     * @param fps        source frame rate, used for timestamps only
     * @return the ASCII snapshot, or {@code null} when the input cannot be converted
     */
    public synchronized AsciiFrame convert(Mat bgrFrame, long videoFrame, double fps) {
        if (bgrFrame == null || bgrFrame.empty()) {
            return null;
        }
        ensureGrid(bgrFrame.cols(), bgrFrame.rows());
        final int cols = gridCols;
        final int rows = gridRows;
        try {
            Imgproc.cvtColor(bgrFrame, gray, Imgproc.COLOR_BGR2GRAY);
            // INTER_AREA averages the source pixels of every cell: crisp, alias-free sampling.
            Imgproc.resize(gray, small, new Size(cols, rows), 0, 0, Imgproc.INTER_AREA);
        } catch (RuntimeException ex) {
            return null;
        }
        // Contrast and brightness in a single, buffer-reusing pass.
        small.convertTo(adjusted, CvType.CV_8UC1, config.contrastFactor(), config.brightnessValue());

        final int cells = cols * rows;
        if (grayBytes.length != cells) {
            grayBytes = new byte[cells];
        }
        adjusted.get(0, 0, grayBytes);

        byte[] glyphs = new byte[cells];
        byte[] intensities = new byte[cells];
        final byte[] lut = rampLut;
        for (int i = 0; i < cells; i++) {
            byte value = grayBytes[i];
            intensities[i] = value;
            glyphs[i] = lut[value & 0xFF];
        }
        return new AsciiFrame(cols, rows, glyphs, intensities, videoFrame, fps);
    }

    /**
     * Returns the cell metrics of the current glyph atlas. Calling this also refreshes the
     * atlas if needed, so the values always match what {@link #render(AsciiFrame)} draws.
     */
    public synchronized CellLayout cellLayout() {
        ensureAtlas();
        float size = glyphFont != null ? glyphFont.getSize2D() : charHeight;
        return new CellLayout(cellW, cellH, size, atlasBaseline, atlasAdvance);
    }

    // ------------------------------------------------------------------
    // ASCII cells -> image
    // ------------------------------------------------------------------

    private void ensureAtlas() {
        if (cellW == atlasCellW && cellH == atlasCellH
                && paletteLength == glyphMasks.length && paletteRamp.equals(atlasRamp)) {
            return;
        }
        final int cw = cellW;
        final int ch = cellH;
        Font font = glyphFont;
        BufferedImage scratch = new BufferedImage(cw, ch, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = scratch.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_OFF);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.setFont(font);
        FontMetrics fm = g.getFontMetrics(font);
        int baseline = (ch - (fm.getAscent() + fm.getDescent())) / 2 + fm.getAscent();
        atlasBaseline = baseline;
        atlasAdvance = fm.charWidth('M');
        int[] argb = ((DataBufferInt) scratch.getRaster().getDataBuffer()).getData();

        byte[][] masks = new byte[paletteLength][];
        for (int i = 0; i < paletteLength; i++) {
            char ch2 = paletteRamp.charAt(i);
            byte[] mask = new byte[cw * ch];
            if (ch2 != ' ') {
                Arrays.fill(argb, 0);
                g.setColor(Color.WHITE);
                int glyphWidth = fm.charWidth(ch2);
                int x = Math.max(0, (cw - glyphWidth) / 2);
                g.drawString(String.valueOf(ch2), x, baseline);
                for (int p = 0; p < mask.length; p++) {
                    mask[p] = (byte) (argb[p] >>> 24);
                }
            }
            masks[i] = mask;
        }
        g.dispose();

        glyphMasks = masks;
        atlasRamp = paletteRamp;
        atlasCellW = cw;
        atlasCellH = ch;
    }

    /**
     * Rasterises an {@link AsciiFrame} using the current settings (palette, theme and
     * character size) into a reusable image. The returned image stays untouched until
     * two further calls to this method, which is enough for Swing to paint it safely.
     */
    public synchronized BufferedImage render(AsciiFrame frame) {
        if (frame == null) {
            return null;
        }
        ensureAtlas();

        final int cw = cellW;
        final int ch = cellH;
        final int cols = frame.columns;
        final int rows = frame.rows;
        final int outW = cols * cw;
        final int outH = rows * ch;

        renderToggle ^= 1;
        BufferedImage image = renderBuffers[renderToggle];
        if (image == null || image.getWidth() != outW || image.getHeight() != outH) {
            image = new BufferedImage(outW, outH, BufferedImage.TYPE_INT_RGB);
            renderBuffers[renderToggle] = image;
        }
        final int[] pixels = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
        final int bg = backgroundRgb;
        final int bgRb = bg & 0xFF00FF;
        final int bgG = bg & 0x00FF00;
        final int[] colors = colorLut;
        final byte[][] masks = glyphMasks;
        final byte[] glyphs = frame.glyphs;
        final byte[] intensities = frame.intensities;

        for (int row = 0; row < rows; row++) {
            final int cellRowStart = row * cols;
            final int pixelRowStart = row * ch * outW;
            for (int col = 0; col < cols; col++) {
                final int cell = cellRowStart + col;
                final int glyph = glyphs[cell] & 0xFF;
                int p = pixelRowStart + col * cw;
                if (glyph == 0) {
                    // Space: plain background for the whole cell, no blending needed.
                    for (int y = 0; y < ch; y++) {
                        Arrays.fill(pixels, p, p + cw, bg);
                        p += outW;
                    }
                    continue;
                }
                // Defensive: a frame produced with a longer ramp (e.g. an old snapshot rendered
                // right as the palette changes) must never index past the current atlas.
                final byte[] mask = masks[Math.min(glyph, masks.length - 1)];
                final int fg = colors[intensities[cell] & 0xFF];
                final int fgRb = fg & 0xFF00FF;
                final int fgG = fg & 0x00FF00;
                for (int y = 0; y < ch; y++) {
                    final int maskRow = y * cw;
                    for (int x = 0; x < cw; x++) {
                        final int a = mask[maskRow + x] & 0xFF;
                        if (a == 0) {
                            pixels[p] = bg;
                        } else if (a == 255) {
                            pixels[p] = fg;
                        } else {
                            final int ia = 255 - a;
                            final int rb = (((fgRb * a) + (bgRb * ia)) >>> 8) & 0xFF00FF;
                            final int gg = (((fgG * a) + (bgG * ia)) >>> 8) & 0x00FF00;
                            pixels[p] = rb | gg;
                        }
                        p++;
                    }
                    p += outW - cw;
                }
            }
        }
        return image;
    }

    /** Releases native scratch buffers. The converter can still be reused afterwards. */
    public synchronized void close() {
        gray.release();
        small.release();
        adjusted.release();
        gridCols = -1;
        gridRows = -1;
    }
}
