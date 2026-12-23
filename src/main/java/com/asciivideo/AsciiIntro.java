package com.asciivideo;

import javax.swing.Timer;
import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Composite;
import java.awt.Font;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.RadialGradientPaint;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.font.FontRenderContext;
import java.awt.font.GlyphVector;
import java.awt.geom.AffineTransform;
import java.awt.geom.Rectangle2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Synchronized ASCII particle intro.
 *
 * <p>A cloud of ASCII glyphs streams in from all four edges in staggered waves and drifts
 * around the dark stage. Each particle follows a pre-planned path on one central timeline:
 * birth, ease-out flight to a floating anchor, gentle orbital drift modulated by a shared
 * radial wave, then a curved Bezier convergence onto its own cell in the first ASCII frame
 * of the video. On the way it morphs into that cell's character and colour, so the cloud
 * resolves into the real picture. The rendered first frame then takes over underneath the
 * landed glyphs and the preview hands off to playback with no cut.</p>
 *
 * <p>Everything is a pure function of the timeline value {@code elapsed} (delta-time based,
 * independent of frame rate) plus per-particle plan parameters. The animation therefore never
 * accumulates position errors, survives dropped frames and resizes/fullscreen cleanly
 * (floating positions are normalised, targets live in the fitted frame rectangle). The loop
 * runs on its own Swing {@link Timer}; video decoding continues on its worker thread.</p>
 */
public final class AsciiIntro {

    /** Tunable parameters. Values are captured when the intro starts. */
    public static final class Config {
        /** Total length of the intro in milliseconds (default 5 s). */
        public long durationMs = 5_000L;
        /** Base number of floating characters before the density multiplier. */
        public int particleCount = 900;
        /** Global movement multiplier (1.0 = default floating speed). */
        public double speed = 1.0;
        /** Particle-count multiplier (1.0 = default density). */
        public double density = 1.0;
        /** Floating glyph size multiplier (1.0 = default bubble size). */
        public double charSize = 1.0;
        /** Transition smoothness 0..1: higher values use a longer, gentler assembly. */
        public double transition = 0.55;
        /** Set to false to disable the intro completely (videos then start immediately). */
        public boolean enabled = true;
    }

    /**
     * Immutable snapshot of the target ASCII frame the particles assemble into: the rendered
     * first frame plus the per-cell glyph, colour and glyph-atlas geometry.
     */
    public static final class Reveal {
        final BufferedImage image;
        final int width;
        final int height;
        final int columns;
        final int rows;
        final int cellW;
        final int cellH;
        final float fontPx;
        final int baseline;
        final int advance;
        /** Per-cell target glyph, {@code 0} for a space. */
        final char[] glyphs;
        /** Per-cell packed 0xRRGGBB target colour. */
        final int[] colors;
        final int nonSpace;

        private Reveal(BufferedImage image, int columns, int rows, int cellW, int cellH,
                       float fontPx, int baseline, int advance, char[] glyphs, int[] colors, int nonSpace) {
            this.image = image;
            this.width = image.getWidth();
            this.height = image.getHeight();
            this.columns = columns;
            this.rows = rows;
            this.cellW = cellW;
            this.cellH = cellH;
            this.fontPx = fontPx;
            this.baseline = baseline;
            this.advance = advance;
            this.glyphs = glyphs;
            this.colors = colors;
            this.nonSpace = nonSpace;
        }

        /** Number of character cells in the target frame that are not spaces. */
        public int nonSpaceCells() {
            return nonSpace;
        }

        /** Width of the rendered frame in pixels. */
        public int imageWidth() {
            return width;
        }

        /** Height of the rendered frame in pixels. */
        public int imageHeight() {
            return height;
        }

        /** Number of columns in the target character grid. */
        public int columns() {
            return columns;
        }

        /** Number of rows in the target character grid. */
        public int rows() {
            return rows;
        }

        /** Target glyph at a row-major cell index, or {@code 0} for a space. */
        public char glyphAt(int index) {
            return glyphs[index];
        }

        /** Target packed 0xRRGGBB colour at a row-major cell index. */
        public int colorAt(int index) {
            return colors[index];
        }
    }

    /**
     * Central synchronisation timeline of the intro. Both the Swing/Graphics2D renderer and
     * the terminal renderer derive their choreography from this single source of truth.
     */
    public static final class Timeline {
        public final double duration;
        public final double transitionFrac;
        public final double transitionDur;
        public final double convergeWin;
        public final double settleDur;
        public final double assemblyStart;
        public final double convergeEnd;
        public final double spawnEnd;
        public final double speedScale;
        public final double charSizeScale;

        private Timeline(double duration, double transitionFrac, double transitionDur, double convergeWin,
                         double settleDur, double assemblyStart, double convergeEnd, double spawnEnd,
                         double speedScale, double charSizeScale) {
            this.duration = duration;
            this.transitionFrac = transitionFrac;
            this.transitionDur = transitionDur;
            this.convergeWin = convergeWin;
            this.settleDur = settleDur;
            this.assemblyStart = assemblyStart;
            this.convergeEnd = convergeEnd;
            this.spawnEnd = spawnEnd;
            this.speedScale = speedScale;
            this.charSizeScale = charSizeScale;
        }
    }

    /** Derives the intro timeline from a configuration. Pure and safe to call from any renderer. */
    public static Timeline timelineFor(Config config) {
        Config c = config != null ? config : new Config();
        double duration = clamp(c.durationMs / 1000.0, 2.6, 9.5);
        double smooth = clamp(c.transition, 0.0, 1.0);
        // Higher smoothness lengthens the convergence + settle window (26% .. 60% of the run).
        double transitionFrac = 0.26 + 0.34 * smooth;
        double transitionDur = duration * transitionFrac;
        double convergeWin = transitionDur * 0.76;
        double settleDur = transitionDur - convergeWin;
        double assemblyStart = duration - transitionDur;
        double convergeEnd = duration - settleDur;
        double spawnEnd = Math.min(clamp(assemblyStart * 0.40, 0.35, 0.95), Math.max(0.25, assemblyStart * 0.55));
        double speedScale = clamp(c.speed, 0.2, 4.0);
        double charSizeScale = clamp(c.charSize, 0.4, 3.0);
        return new Timeline(duration, transitionFrac, transitionDur, convergeWin, settleDur,
                assemblyStart, convergeEnd, spawnEnd, speedScale, charSizeScale);
    }

    /** Frame plus grid snapshot for one intro run, taken from the analysed first video frame. */
    private static final class Target {
        final double u;
        final double v;
        final char glyph;
        final int rgb;

        Target(double u, double v, char glyph, int rgb) {
            this.u = u;
            this.v = v;
            this.glyph = glyph;
            this.rgb = rgb;
        }
    }

    /** Complete plan and current state slot of one floating character. */
    private static final class Particle {
        // Appearance and depth.
        double depth;
        char glyph;
        double sizeFactorFloat;
        double alphaBase;
        double pulseFreq;
        double pulsePhase;
        double tiltAmp;
        double tiltFreq;
        double tiltPhase;
        int floatRgb;
        boolean glow;

        // Birth, flight to the floating anchor and drift.
        double spawnX;
        double spawnY;
        double anchorX;
        double anchorY;
        double birth;
        double travelDur;
        double c1x;
        double c1y;
        double c2x;
        double c2y;
        double driftAmpX;
        double driftAmpY;
        double driftW1;
        double driftW2;
        double driftPhase1;
        double driftPhase2;
        double waveAmp;
        double wavePhase;

        // Convergence onto the target ASCII cell.
        double targetU;
        double targetV;
        char targetChar;
        int targetRgb;
        double curve;
        double swapU;
        double asmStart;
        double asmDur;
        double asmX;
        double asmY;
        double asmRot;
        double asmSizeFactor;
        double asmAlpha;

        // Scratch output of evalFloat (EDT only).
        double fx;
        double fy;
    }

    /** A pre-rendered, coloured glyph centred on its visual bounds in a square ARGB tile. */
    private static final class Sprite {
        final BufferedImage image;
        final int half;

        Sprite(BufferedImage image) {
            this.image = image;
            this.half = image.getWidth() / 2;
        }
    }

    /** Shape and visual-bounds centre of one glyph at one pixel size. */
    private static final class GlyphShape {
        final GlyphVector vector;
        final double centerX;
        final double centerY;

        GlyphShape(GlyphVector vector) {
            this.vector = vector;
            Rectangle2D bounds = vector.getVisualBounds();
            this.centerX = bounds.getCenterX();
            this.centerY = bounds.getCenterY();
        }
    }

    public static final String GLYPHS = "@#$%&*+01X.@#$%&*+01X./\\<>=?;:";
    private static final int TIMER_DELAY_MS = 16;
    private static final double TAU = Math.PI * 2.0;
    public static final int WAVES = 8;
    /** Maximum fraction of the convergence window by which a particle's landing is delayed. */
    public static final double MAX_DELAY_FRAC = 0.26;
    public static final int MAX_PARTICLES = 4_000;
    private static final int MAX_SPRITES = 12_000;

    public static final int FLOAT_NEAR_RGB = 0xF2F7FF;
    public static final int FLOAT_MID_RGB = 0xD4DEEB;
    public static final int FLOAT_FAR_RGB = 0xA4B5C9;

    /** Angular frequency and radial wave number of the synchronized radial ripple. */
    public static final double WAVE_OMEGA = TAU / 1.7;
    public static final double WAVE_K = TAU * 1.15;

    private static final AlphaComposite[] COMPOSITES = new AlphaComposite[256];

    static {
        for (int i = 1; i < 256; i++) {
            COMPOSITES[i] = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, i / 255f);
        }
    }

    private final Config config;
    private final Random random = new Random();
    private final ArrayList<Particle> particles = new ArrayList<>();
    private final Map<Integer, Font> fontCache = new HashMap<>();
    private final Map<Long, GlyphShape> shapeCache = new HashMap<>();
    private final Map<Long, Sprite> spriteCache = new LinkedHashMap<>(256, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, Sprite> eldest) {
            return size() > MAX_SPRITES;
        }
    };
    private final Map<Long, double[]> visualCenterCache = new HashMap<>();
    private final Map<Long, Integer> glyphOriginCache = new HashMap<>();
    private Graphics2D metricsGraphics;
    private final FontRenderContext fontContext = new FontRenderContext(null, true, true);
    private final FontRenderContext layoutContext = new FontRenderContext(null, true, false);
    private final AffineTransform baseTransform = new AffineTransform();
    private final AffineTransform workTransform = new AffineTransform();
    private final Timer timer;

    private Runnable repaintAction;
    private Runnable onFinished;

    private Reveal reveal;
    private BufferedImage revealScaled;
    private BufferedImage backdropCache;

    private boolean running;
    private boolean finishNotified;
    private double elapsed;
    private double duration;
    private double assemblyStart;
    private double convergeEnd;
    private double convergeWin;
    private double settleDur;
    private double spawnEnd;
    private double speedScale = 1.0;
    private double charSizeScale = 1.0;

    private long lastTickNanos;
    private long fpsLastNanos;
    private double fpsEma;
    private double paintEma;

    public AsciiIntro() {
        this(new Config());
    }

    public AsciiIntro(Config config) {
        this.config = config != null ? config : new Config();
        timer = new Timer(TIMER_DELAY_MS, e -> tick());
        timer.setCoalesce(true);
    }

    /**
     * Analyses the target frame into the data the intro needs: the rendered image itself and,
     * for every non-space cell, its character, its theme colour and the exact pixel position
     * at which the converter drew the glyph.
     */
    public static Reveal revealFrom(ASCIIConverter.AsciiFrame frame, BufferedImage rendered,
                                    ASCIIConverter.CellLayout layout, Settings settings) {
        if (frame == null || rendered == null || layout == null || settings == null) {
            return null;
        }
        int cols = frame.columns();
        int rows = frame.rows();
        int cells = cols * rows;
        Settings.Palette palette = settings.palette();
        Settings.Theme theme = settings.theme();
        int rampSize = palette.size();
        char[] glyphs = new char[cells];
        int[] colors = new int[cells];
        int nonSpace = 0;
        for (int i = 0; i < cells; i++) {
            int index = frame.glyphIndexAt(i);
            if (index <= 0) {
                continue;
            }
            if (index >= rampSize) {
                index = rampSize - 1;
            }
            char ch = palette.charAt(index);
            if (ch == ' ') {
                continue;
            }
            glyphs[i] = ch;
            // Exact same intensity -> colour LUT the converter used to render this cell.
            colors[i] = theme.colorForIntensity(frame.intensityAt(i));
            nonSpace++;
        }
        BufferedImage copy = new BufferedImage(rendered.getWidth(), rendered.getHeight(), BufferedImage.TYPE_INT_RGB);
        Graphics2D g = copy.createGraphics();
        try {
            g.drawImage(rendered, 0, 0, null);
        } finally {
            g.dispose();
        }
        return new Reveal(copy, cols, rows, layout.cellWidth, layout.cellHeight,
                layout.fontSize, layout.baseline, layout.advance, glyphs, colors, nonSpace);
    }

    /** Called about 60 times a second to repaint the preview panel(s). */
    public void setRepaintAction(Runnable repaintAction) {
        this.repaintAction = repaintAction;
    }

    /** Invoked once on the EDT when the animation (or a skip) has finished. */
    public void setOnFinished(Runnable onFinished) {
        this.onFinished = onFinished;
    }

    public boolean isRunning() {
        return running;
    }

    /** The live configuration; it is read when {@link #start(Reveal)} runs. */
    public Config config() {
        return config;
    }

    /** Measured update rate of the intro loop, for diagnostics. */
    public double measuredFps() {
        return fpsEma;
    }

    /** Average time spent in {@link #paint} per frame, for diagnostics. */
    public double paintMillis() {
        return paintEma;
    }

    /** Timeline progress from 0 to 1. */
    public double progress() {
        return duration > 0 ? clamp(elapsed / duration, 0.0, 1.0) : 0.0;
    }

    /** Number of planned characters in the current run. */
    public int particleCount() {
        return particles.size();
    }

    // ------------------------------------------------------------------
    // Run control
    // ------------------------------------------------------------------

    /**
     * Starts the intro for the analysed first frame. {@code targetReveal} must not be null;
     * the timeline, particle plans and assembly targets are built immediately.
     */
    public void start(Reveal targetReveal) {
        timer.stop();
        running = false;
        finishNotified = false;
        elapsed = 0.0;
        reveal = targetReveal;
        revealScaled = null;
        particles.clear();
        if (!config.enabled || targetReveal == null || targetReveal.image == null) {
            fireFinished();
            return;
        }

        computeTimeline();
        planParticles();
        assignTargets(reveal);

        long now = System.nanoTime();
        lastTickNanos = now;
        fpsLastNanos = now;
        fpsEma = 0.0;
        paintEma = 0.0;
        running = true;
        timer.start();
        repaint();
    }

    /**
     * Replaces the target frame while the intro is running (for example when the user changes
     * the palette or character size during the intro). Particle plans are kept; targets are
     * rebuilt against the new frame.
     */
    public void updateReveal(Reveal newReveal) {
        if (!running || newReveal == null || newReveal.image == null) {
            return;
        }
        reveal = newReveal;
        revealScaled = null;
        assignTargets(reveal);
        repaint();
    }

    /** Skips to the end of the animation, notifying the listener immediately. */
    public void finishNow() {
        if (!running) {
            return;
        }
        elapsed = duration;
        finish();
    }

    /** Cancels the animation without notifying the listener. */
    public void stop() {
        running = false;
        timer.stop();
        reveal = null;
        revealScaled = null;
        particles.clear();
    }

    // ------------------------------------------------------------------
    // Central timeline
    // ------------------------------------------------------------------

    private void computeTimeline() {
        Timeline tl = timelineFor(config);
        duration = tl.duration;
        convergeWin = tl.convergeWin;
        settleDur = tl.settleDur;
        assemblyStart = tl.assemblyStart;
        convergeEnd = tl.convergeEnd;
        spawnEnd = tl.spawnEnd;
        speedScale = tl.speedScale;
        charSizeScale = tl.charSizeScale;
    }

    private void tick() {
        if (!running) {
            return;
        }
        long now = System.nanoTime();
        double rawDt = (now - lastTickNanos) / 1_000_000_000.0;
        lastTickNanos = now;
        if (rawDt <= 0) {
            return;
        }
        // Timeline advances by delta time; a long stall (occluded window) never teleports particles.
        elapsed += Math.min(rawDt, 0.05);

        long fpsDelta = now - fpsLastNanos;
        if (fpsDelta >= 250_000_000L) {
            double instant = 1.0 / rawDt;
            fpsEma = fpsEma == 0.0 ? instant : fpsEma * 0.7 + instant * 0.3;
            fpsLastNanos = now;
        }

        if (elapsed >= duration) {
            finish();
            return;
        }
        repaint();
    }

    private void finish() {
        if (!running) {
            return;
        }
        running = false;
        timer.stop();
        elapsed = duration;
        repaint();
        fireFinished();
    }

    private void fireFinished() {
        if (finishNotified) {
            return;
        }
        finishNotified = true;
        if (onFinished != null) {
            onFinished.run();
        }
    }

    private void repaint() {
        if (repaintAction != null) {
            repaintAction.run();
        }
    }

    // ------------------------------------------------------------------
    // Particle planning
    // ------------------------------------------------------------------

    private void planParticles() {
        particles.clear();
        int wanted = (int) Math.round(config.particleCount * clamp(config.density, 0.05, 4.0));
        int count = Math.max(40, Math.min(MAX_PARTICLES, wanted));
        particles.ensureCapacity(count);

        double waveGap = spawnEnd / WAVES;
        double driftRate = 0.60 + 0.40 * speedScale;

        for (int i = 0; i < count; i++) {
            Particle p = new Particle();
            p.depth = random.nextDouble();
            double nearness = 1.0 - p.depth;
            p.glyph = GLYPHS.charAt(random.nextInt(GLYPHS.length()));

            double baseFactor = (0.62 + 1.25 * Math.pow(nearness, 1.45)) * (0.85 + random.nextDouble() * 0.30);
            p.sizeFactorFloat = baseFactor * charSizeScale;
            p.alphaBase = Math.min(0.97,
                    0.34 + 0.62 * Math.pow(nearness, 1.15) * (0.80 + random.nextDouble() * 0.25));
            p.floatRgb = p.depth < 0.34 ? FLOAT_NEAR_RGB : (p.depth < 0.68 ? FLOAT_MID_RGB : FLOAT_FAR_RGB);
            p.glow = p.depth < 0.20;
            p.pulseFreq = 0.6 + random.nextDouble() * 1.6;
            p.pulsePhase = random.nextDouble() * TAU;
            if (p.depth < 0.52) {
                // Only the larger, nearer bubbles tumble; the far dust stays upright and cheap.
                p.tiltAmp = (0.20 + random.nextDouble() * 0.30) * (random.nextBoolean() ? 1.0 : -1.0);
            } else {
                p.tiltAmp = 0.0;
            }
            p.tiltFreq = (0.45 + random.nextDouble() * 0.95) * driftRate;
            p.tiltPhase = random.nextDouble() * TAU;

            // Staggered waves released over the first part of the intro.
            int wave = i % WAVES;
            p.birth = wave * waveGap + random.nextDouble() * 0.045;

            boolean seededInside = random.nextDouble() < 0.16;
            if (seededInside) {
                p.anchorX = 0.06 + random.nextDouble() * 0.88;
                p.anchorY = 0.06 + random.nextDouble() * 0.88;
                double ang = random.nextDouble() * TAU;
                double dist = 0.08 + random.nextDouble() * 0.14;
                p.spawnX = clamp(p.anchorX + Math.cos(ang) * dist, -0.03, 1.03);
                p.spawnY = clamp(p.anchorY + Math.sin(ang) * dist, -0.03, 1.03);
                p.travelDur = clamp((0.45 + random.nextDouble() * 0.35) / (0.55 + 0.45 * speedScale), 0.22, 1.2);
            } else {
                int edge = ((i / WAVES) + wave) % 4;
                double along = 0.03 + random.nextDouble() * 0.94;
                double margin = 0.035;
                switch (edge) {
                    case 0 -> {
                        p.spawnX = along;
                        p.spawnY = -margin;
                    }
                    case 1 -> {
                        p.spawnX = 1.0 + margin;
                        p.spawnY = along;
                    }
                    case 2 -> {
                        p.spawnX = along;
                        p.spawnY = 1.0 + margin;
                    }
                    default -> {
                        p.spawnX = -margin;
                        p.spawnY = along;
                    }
                }
                p.anchorX = 0.06 + random.nextDouble() * 0.88;
                p.anchorY = 0.06 + random.nextDouble() * 0.88;
                double dist = Math.hypot(p.anchorX - p.spawnX, p.anchorY - p.spawnY);
                double base = (0.42 + 0.42 * dist) * (0.85 + random.nextDouble() * 0.30)
                        / (0.55 + 0.45 * speedScale);
                double maxDur = Math.max(0.26, assemblyStart - p.birth - 0.10);
                p.travelDur = clamp(base, 0.26, maxDur);
            }

            // Planned curved flight from the edge to the floating anchor.
            double dx = p.anchorX - p.spawnX;
            double dy = p.anchorY - p.spawnY;
            double len = Math.hypot(dx, dy);
            double bend = (random.nextBoolean() ? 1.0 : -1.0) * (0.10 + random.nextDouble() * 0.28) * len;
            double nx = len > 1e-6 ? -dy / len : 0.0;
            double ny = len > 1e-6 ? dx / len : 0.0;
            p.c1x = p.spawnX + dx * 0.30 + nx * bend;
            p.c1y = p.spawnY + dy * 0.30 + ny * bend;
            p.c2x = p.spawnX + dx * 0.72 - nx * bend * 0.55;
            p.c2y = p.spawnY + dy * 0.72 - ny * bend * 0.55;

            // Gentle floating drift around the anchor (starts at zero on arrival).
            p.driftAmpX = 0.014 + random.nextDouble() * 0.030;
            p.driftAmpY = 0.011 + random.nextDouble() * 0.025;
            p.driftW1 = (0.45 + random.nextDouble() * 0.75) * driftRate;
            p.driftW2 = (0.40 + random.nextDouble() * 0.70) * driftRate;
            p.driftPhase1 = random.nextDouble() * TAU;
            p.driftPhase2 = random.nextDouble() * TAU;
            p.waveAmp = 0.005 + random.nextDouble() * 0.007;
            p.wavePhase = (random.nextDouble() - 0.5) * 0.7;
            p.curve = (random.nextDouble() - 0.5) * 0.62;
            p.swapU = 0.55 + random.nextDouble() * 0.06;
            particles.add(p);
        }
    }

    /**
     * Maps every particle onto one cell of the target ASCII frame. When there are fewer
     * particles than glyph cells a uniform random subset is used; when there are more, the
     * remaining particles share cells (identical glyph, colour and destination, so landed
     * duplicates coincide exactly). Landing is delayed in a radial wave: outer cells land
     * first, the centre last.
     */
    private void assignTargets(Reveal r) {
        int count = particles.size();
        if (count == 0) {
            return;
        }
        List<Target> targets = new ArrayList<>();
        if (r != null && r.columns > 0 && r.rows > 0 && r.width > 0 && r.height > 0) {
            int cols = r.columns;
            int rows = r.rows;
            int cells = cols * rows;
            for (int cell = 0; cell < cells; cell++) {
                char glyph = r.glyphs[cell];
                if (glyph == 0) {
                    continue;
                }
                int col = cell % cols;
                int row = cell / cols;
                double[] vc = visualCenter(glyph, r.fontPx);
                // The converter's atlas draws each glyph at max(0, (cellW - charWidth)/2).
                double px = col * r.cellW + glyphOriginX(glyph, r.fontPx, r.cellW) + vc[0];
                double py = row * r.cellH + r.baseline + vc[1];
                targets.add(new Target(clamp(px / r.width, 0.0, 1.0), clamp(py / r.height, 0.0, 1.0),
                        glyph, r.colors[cell]));
            }
            if (targets.isEmpty()) {
                // A completely dark frame has no glyph cells; settle onto a clean grid that
                // dissolves into the real (blank) frame.
                for (int cell = 0; cell < cells; cell++) {
                    int col = cell % cols;
                    int row = cell / cols;
                    char glyph = GLYPHS.charAt((col * 7 + row * 13) % GLYPHS.length());
                    double px = col * r.cellW + r.cellW * 0.5;
                    double py = row * r.cellH + r.cellH * 0.5;
                    targets.add(new Target(clamp(px / r.width, 0.0, 1.0), clamp(py / r.height, 0.0, 1.0),
                            glyph, FLOAT_NEAR_RGB));
                }
            }
        }
        if (targets.isEmpty()) {
            for (int k = 0; k < 64; k++) {
                targets.add(new Target((k % 8 + 0.5) / 8.0, (k / 8 + 0.5) / 8.0, '.', FLOAT_NEAR_RGB));
            }
        }
        Collections.shuffle(targets, random);

        double maxDelay = MAX_DELAY_FRAC * convergeWin;
        for (int i = 0; i < count; i++) {
            Particle p = particles.get(i);
            Target t = targets.get(i % targets.size());
            p.targetU = t.u;
            p.targetV = t.v;
            p.targetChar = t.glyph;
            p.targetRgb = t.rgb;

            double dx = (t.u - 0.5) * 1.15;
            double dy = (t.v - 0.5) * 1.55;
            double radius = clamp(Math.hypot(dx, dy), 0.0, 1.0);
            double delayNorm = clamp(0.72 * (1.0 - radius) + 0.28 * random.nextDouble(), 0.0, 1.0);
            p.asmStart = assemblyStart + delayNorm * maxDelay;
            p.asmDur = Math.max(0.18, convergeEnd - p.asmStart);

            // Capture the floating state at the moment convergence begins so the Bezier path
            // continues from exactly where the particle was drifting (no jump).
            evalFloat(p, p.asmStart);
            p.asmX = p.fx;
            p.asmY = p.fy;
            p.asmRot = floatRotation(p, p.asmStart);
            p.asmSizeFactor = floatSizeFactor(p, p.asmStart);
            p.asmAlpha = floatAlpha(p, p.asmStart);
        }
    }

    // ------------------------------------------------------------------
    // Analytic particle state (pure functions of timeline time t)
    // ------------------------------------------------------------------

    /** Writes the floating position of {@code p} at timeline time {@code t} into fx/fy. */
    private void evalFloat(Particle p, double t) {
        double local = t - p.birth;
        if (local <= 0) {
            p.fx = p.spawnX;
            p.fy = p.spawnY;
            return;
        }
        double q = clamp(local / p.travelDur, 0.0, 1.0);
        double e = 1.0 - (1.0 - q) * (1.0 - q) * (1.0 - q); // ease-out cubic
        double om = 1.0 - e;
        double bx = om * om * om * p.spawnX + 3.0 * om * om * e * p.c1x
                + 3.0 * om * e * e * p.c2x + e * e * e * p.anchorX;
        double by = om * om * om * p.spawnY + 3.0 * om * om * e * p.c1y
                + 3.0 * om * e * e * p.c2y + e * e * e * p.anchorY;

        // The cloud calms down (less turbulence, gentler bobbing) as assembly approaches.
        double order = smoothstep(assemblyStart - 0.90, assemblyStart - 0.05, t);
        double arrival = local - p.travelDur;
        if (arrival > 0) {
            double ramp = smoothstep(0.0, 0.70, arrival) * (1.0 - 0.45 * order);
            bx += p.driftAmpX * ramp
                    * (Math.sin(p.driftW1 * arrival + p.driftPhase1) - Math.sin(p.driftPhase1));
            by += p.driftAmpY * ramp
                    * (Math.cos(p.driftW2 * arrival + p.driftPhase2) - Math.cos(p.driftPhase2));
        }

        double cx = bx - 0.5;
        double cy = by - 0.5;
        double r = Math.hypot(cx, cy);
        if (r > 1e-4) {
            // Synchronized radial ripple travelling inward toward the centre through the cloud
            // (constant phase omega*t + k*r -> radius shrinks as time advances).
            double ageFade = smoothstep(0.0, 0.55, local);
            double wave = p.waveAmp * ageFade
                    * Math.sin(WAVE_OMEGA * speedScale * t + WAVE_K * r + p.wavePhase);
            bx += cx / r * wave;
            by += cy / r * wave;

            // A gentle collective inward pull prepares the wave of landings.
            double gather = smoothstep(assemblyStart - 0.95, assemblyStart - 0.05, t);
            double pull = 0.085 * gather;
            bx -= cx * pull;
            by -= cy * pull;
        }
        p.fx = bx;
        p.fy = by;
    }

    private double floatAlpha(Particle p, double t) {
        double local = t - p.birth;
        if (local <= 0) {
            return 0.0;
        }
        double fadeIn = smoothstep(0.0, 0.36, local);
        double order = smoothstep(assemblyStart - 0.80, assemblyStart, t);
        double pulseAmp = 0.24 * (1.0 - 0.65 * order);
        double pulse = 1.0 - pulseAmp
                + pulseAmp * Math.sin(p.pulseFreq * (0.60 + 0.40 * speedScale) * local + p.pulsePhase);
        return clamp(p.alphaBase * fadeIn * pulse, 0.0, 1.0);
    }

    private double floatSizeFactor(Particle p, double t) {
        double local = Math.max(0.0, t - p.birth);
        double order = smoothstep(assemblyStart - 0.80, assemblyStart, t);
        double breath = 1.0 + 0.035 * (1.0 - 0.5 * order)
                * Math.sin(0.9 * local * (0.60 + 0.40 * speedScale) + p.pulsePhase * 1.7);
        return p.sizeFactorFloat * breath;
    }

    private double floatRotation(Particle p, double t) {
        if (p.tiltAmp == 0.0) {
            return 0.0;
        }
        double local = Math.max(0.0, t - p.birth);
        double order = smoothstep(assemblyStart - 0.80, assemblyStart, t);
        return p.tiltAmp * (1.0 - 0.45 * order) * smoothstep(0.0, 0.5, local)
                * Math.sin(p.tiltFreq * local + p.tiltPhase);
    }

    // ------------------------------------------------------------------
    // Painting
    // ------------------------------------------------------------------

    /**
     * Paints the intro over the whole component. The caller should already have clipped the
     * rounded preview corners when the window is not fullscreen.
     */
    public void paint(Graphics2D g, int width, int height, boolean fullscreen) {
        if (!running || width <= 0 || height <= 0) {
            return;
        }
        long paintStart = System.nanoTime();
        try {
            paintFrame(g, width, height, fullscreen);
        } finally {
            double ms = (System.nanoTime() - paintStart) / 1_000_000.0;
            paintEma = paintEma == 0.0 ? ms : paintEma * 0.9 + ms * 0.1;
        }
    }

    private void paintFrame(Graphics2D g, int width, int height, boolean fullscreen) {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);

        boolean assembling = elapsed >= assemblyStart;
        double gprog = assembling ? clamp((elapsed - assemblyStart) / Math.max(1e-6, convergeWin), 0.0, 1.0) : 0.0;
        double imageAlpha = assembling ? smoothstep(0.80, 0.97, gprog) : 0.0;
        // The window backdrop fades in with the picture so that the final intro frame and the
        // preview's own paintVideo() output match exactly at the hand-off.
        double backdropAlpha = fullscreen ? 1.0 : (assembling ? smoothstep(0.78, 0.97, gprog) : 0.0);

        // Stage: pure black while the cloud floats; the real preview backdrop fades in at the end.
        g.setColor(Color.BLACK);
        g.fillRect(0, 0, width, height);
        if (!fullscreen && backdropAlpha > 0.003) {
            drawBackdrop(g, width, height, backdropAlpha);
        }

        Reveal r = reveal;
        if (r == null) {
            return;
        }
        Rectangle fit = fitRect(width, height, fullscreen, r.width, r.height);
        Composite savedComposite = g.getComposite();
        AffineTransform savedTransform = g.getTransform();

        if (imageAlpha >= 0.999) {
            // Exact same paints as PreviewPanel.paintVideo() -> a cut-free hand-off.
            drawVideoFrame(g, fit, r.image, fullscreen);
        } else if (imageAlpha > 0.003) {
            drawRevealBlend(g, fit, r, imageAlpha, backdropAlpha, fullscreen);
        }

        if (!assembling || gprog < 1.0) {
            drawParticles(g, width, height, fit, r);
        }

        g.setTransform(savedTransform);
        g.setComposite(savedComposite);
    }

    private void drawParticles(Graphics2D g, int width, int height, Rectangle fit, Reveal r) {
        final double t = elapsed;
        final boolean assembling = t >= assemblyStart;
        final double basePx = r.fontPx * (fit.width / (double) r.width);
        baseTransform.setTransform(g.getTransform());

        for (Particle p : particles) {
            if (t < p.birth) {
                continue;
            }
            if (!assembling || t < p.asmStart) {
                // Floating phase (also used while an assembly wave has not reached this particle).
                evalFloat(p, t);
                double x = p.fx * width;
                double y = p.fy * height;
                double factor = floatSizeFactor(p, t);
                double rotation = floatRotation(p, t);
                double alpha = floatAlpha(p, t);
                if (alpha < 0.012) {
                    continue;
                }
                drawGlyph(g, p.glyph, x, y, clampPx(basePx * factor), rotation, p.floatRgb, alpha, p.glow);
                continue;
            }

            // Convergence along a curved Bezier onto the exact target glyph cell.
            double u = clamp((t - p.asmStart) / p.asmDur, 0.0, 1.0);
            if (u >= 1.0) {
                continue;
            }
            double e = smootherstep(u);
            double sx = p.asmX * width;
            double sy = p.asmY * height;
            double tx = fit.x + p.targetU * fit.width;
            double ty = fit.y + p.targetV * fit.height;
            double dx = tx - sx;
            double dy = ty - sy;
            double len = Math.hypot(dx, dy);
            double bend = p.curve * len;
            double nx = len > 1e-6 ? -dy / len : 0.0;
            double ny = len > 1e-6 ? dx / len : 0.0;
            double c1x = sx + dx * 0.28 + nx * bend;
            double c1y = sy + dy * 0.28 + ny * bend;
            double c2x = sx + dx * 0.74 - nx * bend * 0.55;
            double c2y = sy + dy * 0.74 - ny * bend * 0.55;
            double om = 1.0 - e;
            double x = om * om * om * sx + 3.0 * om * om * e * c1x
                    + 3.0 * om * e * e * c2x + e * e * e * tx;
            double y = om * om * om * sy + 3.0 * om * om * e * c1y
                    + 3.0 * om * e * e * c2y + e * e * e * ty;

            double rotation = p.asmRot * (1.0 - smoothstep(0.0, 0.52, u));
            double factor = lerp(p.asmSizeFactor, 1.0, smoothstep(0.05, 0.74, u));
            double alphaIn = lerp(p.asmAlpha, 1.0, smoothstep(0.08, 0.72, u));
            double fadeOut = 1.0 - smoothstep(0.84, 0.98, u);
            double alpha = clamp(alphaIn, 0.0, 1.0) * fadeOut;
            if (alpha < 0.012) {
                continue;
            }
            int px = clampPx(basePx * factor);
            boolean targetGlyph = u >= p.swapU;
            char glyph = targetGlyph ? p.targetChar : p.glyph;
            double colorMix = smoothstep(0.58, 0.84, u);
            if (colorMix <= 0.001) {
                boolean glow = p.glow && !targetGlyph;
                drawGlyph(g, glyph, x, y, px, rotation, p.floatRgb, alpha, glow);
            } else if (colorMix >= 0.999) {
                drawGlyph(g, glyph, x, y, px, rotation, p.targetRgb, alpha, false);
            } else {
                // Colour cross-fade: white cloud glyph -> target theme colour for this cell.
                drawGlyph(g, glyph, x, y, px, rotation, p.floatRgb, alpha * (1.0 - colorMix), false);
                drawGlyph(g, glyph, x, y, px, rotation, p.targetRgb, alpha * colorMix, false);
            }
        }
        g.setTransform(baseTransform);
    }

    private void drawGlyph(Graphics2D g, char glyph, double x, double y, int px,
                           double rotation, int rgb, double alpha, boolean glow) {
        int alphaByte = (int) Math.round(clamp(alpha, 0.0, 1.0) * 255.0);
        if (alphaByte < 3) {
            return;
        }
        Sprite sprite = sprite(glyph, px, glow, rgb);
        g.setComposite(COMPOSITES[alphaByte]);
        if (Math.abs(rotation) < 0.012) {
            // Axis-aligned fast path: plain integer blit, no transform change.
            g.setTransform(baseTransform);
            g.drawImage(sprite.image, (int) Math.round(x) - sprite.half,
                    (int) Math.round(y) - sprite.half, null);
        } else {
            workTransform.setTransform(baseTransform);
            workTransform.translate(x, y);
            workTransform.rotate(rotation);
            g.setTransform(workTransform);
            g.drawImage(sprite.image, -sprite.half, -sprite.half, null);
        }
    }

    /**
     * Returns (and lazily rasterises) a coloured glyph tile centred on the glyph's visual
     * bounds. Near glyphs bake a soft two-layer halo into the tile so every particle is a
     * single blit regardless of glow or colour.
     */
    private Sprite sprite(char glyph, int px, boolean glow, int rgb) {
        long key = ((long) (rgb & 0xFFFFFF) << 24) | ((long) (glyph & 0xFFFF) << 8)
                | ((glow ? 1L : 0L) << 7) | (px & 0x7F);
        Sprite sprite = spriteCache.get(key);
        if (sprite != null) {
            return sprite;
        }
        GlyphShape main = glyphShape(glyph, px);
        Rectangle2D ink = main.vector.getVisualBounds();
        double extent = Math.max(ink.getWidth(), ink.getHeight());
        int side = Math.max(9, (int) Math.ceil(extent * (glow ? 1.62 : 0.86)) + 6);
        if ((side & 1) == 0) {
            side++; // odd size keeps the glyph centred on a pixel after integer blits
        }
        BufferedImage image = new BufferedImage(side, side, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            float center = side / 2f;
            if (glow) {
                drawShape(g, glyphShape(glyph, Math.min(96, (int) Math.round(px * 1.50))), center, rgb, 0.12f);
                drawShape(g, glyphShape(glyph, Math.min(96, (int) Math.round(px * 1.22))), center, rgb, 0.18f);
            }
            drawShape(g, main, center, rgb, 1.0f);
        } finally {
            g.dispose();
        }
        sprite = new Sprite(image);
        spriteCache.put(key, sprite); // the LRU map evicts the coldest tile above MAX_SPRITES
        return sprite;
    }

    private static void drawShape(Graphics2D g, GlyphShape shape, float center, int rgb, float alpha) {
        int a = Math.max(1, Math.min(255, Math.round(alpha * 255f)));
        g.setColor(new Color((a << 24) | (rgb & 0xFFFFFF), true));
        g.drawGlyphVector(shape.vector, (float) (center - shape.centerX), (float) (center - shape.centerY));
    }

    private GlyphShape glyphShape(char glyph, int px) {
        long key = ((long) px << 32) | (glyph & 0xFFFFL);
        GlyphShape shape = shapeCache.get(key);
        if (shape == null) {
            Font font = fontCache.computeIfAbsent(px, size -> ASCIIConverter.monospace(Font.BOLD, size));
            GlyphVector vector = font.createGlyphVector(fontContext, new char[]{glyph});
            shape = new GlyphShape(vector);
            shapeCache.put(key, shape);
        }
        return shape;
    }

    /**
     * Visual-bounds centre of a glyph in cell-local native pixels, measured with the same
     * font the converter's atlas uses. Adding it to the converter's cell origin (x, baseline)
     * gives the exact point at which the rendered frame shows that glyph's visual centre.
     */
    private double[] visualCenter(char glyph, float fontPx) {
        long key = ((long) Float.floatToIntBits(fontPx) << 16) | (glyph & 0xFFFFL);
        double[] center = visualCenterCache.get(key);
        if (center == null) {
            Font font = ASCIIConverter.monospace(Font.BOLD, fontPx);
            GlyphVector vector = font.createGlyphVector(layoutContext, new char[]{glyph});
            Rectangle2D bounds = vector.getVisualBounds();
            center = new double[]{bounds.getCenterX(), bounds.getCenterY()};
            visualCenterCache.put(key, center);
        }
        return center;
    }

    /**
     * Horizontal origin (inside the cell) at which ASCIIConverter's glyph atlas draws
     * {@code glyph}: {@code max(0, (cellW - fm.charWidth(glyph)) / 2)}.
     */
    private int glyphOriginX(char glyph, float fontPx, int cellW) {
        long key = ((long) Float.floatToIntBits(fontPx) << 24) ^ ((long) (cellW & 0xFF) << 16)
                ^ (glyph & 0xFFFFL);
        Integer cached = glyphOriginCache.get(key);
        if (cached != null) {
            return cached;
        }
        if (metricsGraphics == null) {
            BufferedImage probe = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
            metricsGraphics = probe.createGraphics();
            metricsGraphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                    RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            metricsGraphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING,
                    RenderingHints.VALUE_ANTIALIAS_ON);
            metricsGraphics.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS,
                    RenderingHints.VALUE_FRACTIONALMETRICS_OFF);
            metricsGraphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        }
        Font font = ASCIIConverter.monospace(Font.BOLD, fontPx);
        metricsGraphics.setFont(font);
        int glyphWidth = metricsGraphics.getFontMetrics(font).charWidth(glyph);
        int origin = Math.max(0, (cellW - glyphWidth) / 2);
        glyphOriginCache.put(key, origin);
        return origin;
    }

    // ------------------------------------------------------------------
    // Frame hand-off painting
    // ------------------------------------------------------------------

    private void drawVideoFrame(Graphics2D g, Rectangle fit, BufferedImage image, boolean fullscreen) {
        if (!fullscreen) {
            g.setColor(new Color(0, 0, 0, 70));
            g.fill(new RoundRectangle2D.Float(fit.x - 4, fit.y - 2, fit.width + 8, fit.height + 8, 8, 8));
        }
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.drawImage(image, fit.x, fit.y, fit.width, fit.height, null);
        if (!fullscreen) {
            g.setColor(new Color(0x2A3C50));
            g.setStroke(new BasicStroke(1f));
            g.drawRect(fit.x - 1, fit.y - 1, fit.width + 1, fit.height + 1);
        }
    }

    private void drawRevealBlend(Graphics2D g, Rectangle fit, Reveal r, double imageAlpha,
                                 double chromeAlpha, boolean fullscreen) {
        if (revealScaled == null || revealScaled.getWidth() != fit.width
                || revealScaled.getHeight() != fit.height) {
            revealScaled = new BufferedImage(fit.width, fit.height, BufferedImage.TYPE_INT_RGB);
            Graphics2D sg = revealScaled.createGraphics();
            try {
                sg.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                sg.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
                sg.drawImage(r.image, 0, 0, fit.width, fit.height, null);
            } finally {
                sg.dispose();
            }
        }
        Composite saved = g.getComposite();
        try {
            if (!fullscreen) {
                g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER,
                        (float) clamp(chromeAlpha * 70.0 / 255.0, 0.0, 1.0)));
                g.setColor(new Color(0, 0, 0, 255));
                g.fill(new RoundRectangle2D.Float(fit.x - 4, fit.y - 2, fit.width + 8, fit.height + 8, 8, 8));
            }
            g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, (float) clamp(imageAlpha, 0.0, 1.0)));
            g.drawImage(revealScaled, fit.x, fit.y, null);
            if (!fullscreen) {
                g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, (float) clamp(chromeAlpha, 0.0, 1.0)));
                g.setColor(new Color(0x2A3C50));
                g.setStroke(new BasicStroke(1f));
                g.drawRect(fit.x - 1, fit.y - 1, fit.width + 1, fit.height + 1);
            }
        } finally {
            g.setComposite(saved);
        }
    }

    private void drawBackdrop(Graphics2D g, int width, int height, double alpha) {
        if (backdropCache == null || backdropCache.getWidth() != width || backdropCache.getHeight() != height) {
            backdropCache = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
            Graphics2D b = backdropCache.createGraphics();
            try {
                b.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                b.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
                // Mirrors PreviewPanel.paintBackdrop() for the non-fullscreen video view.
                b.setPaint(new GradientPaint(0f, 0f, new Color(0x0C1721), width, height, new Color(0x05090D)));
                b.fillRect(0, 0, width, height);
                float radius = Math.max(width, height) * 0.72f;
                b.setPaint(new RadialGradientPaint(new Point(0, 0), radius, new float[]{0f, 1f},
                        new Color[]{new Color(60, 224, 140, 20), new Color(60, 224, 140, 0)}));
                b.fillRect(0, 0, width, height);
                b.setColor(new Color(255, 255, 255, 11));
                final int step = 24;
                for (int y = step / 2; y < height; y += step) {
                    for (int x = step / 2; x < width; x += step) {
                        b.fillRect(x, y, 2, 2);
                    }
                }
            } finally {
                b.dispose();
            }
        }
        Composite saved = g.getComposite();
        g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, (float) clamp(alpha, 0.0, 1.0)));
        g.drawImage(backdropCache, 0, 0, null);
        g.setComposite(saved);
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    /**
     * Same fit calculation and integer rounding as PreviewPanel.paintVideo(), so the final
     * intro frame and the first painted video frame land on exactly the same pixels.
     */
    private static Rectangle fitRect(int width, int height, boolean fullscreen, int imageWidth, int imageHeight) {
        final int pad = fullscreen ? 0 : 14;
        double availW = Math.max(1.0, width - pad * 2.0);
        double availH = Math.max(1.0, height - pad * 2.0);
        double scale = Math.min(availW / imageWidth, availH / imageHeight);
        if (!fullscreen) {
            scale = Math.min(1.0, scale);
        }
        int drawW = Math.max(1, (int) Math.round(imageWidth * scale));
        int drawH = Math.max(1, (int) Math.round(imageHeight * scale));
        int x = (width - drawW) / 2;
        int y = (height - drawH) / 2;
        return new Rectangle(x, y, drawW, drawH);
    }

    private static int clampPx(double px) {
        return (int) Math.max(5.0, Math.min(96.0, Math.round(px)));
    }

    public static double smootherstep(double x) {
        double t = clamp(x, 0.0, 1.0);
        return t * t * t * (t * (t * 6.0 - 15.0) + 10.0);
    }

    public static double smoothstep(double edge0, double edge1, double x) {
        double t = clamp((x - edge0) / Math.max(1e-6, edge1 - edge0), 0.0, 1.0);
        return t * t * (3.0 - 2.0 * t);
    }

    public static double lerp(double a, double b, double t) {
        return a + (b - a) * t;
    }

    public static double clamp(double value, double min, double max) {
        return value < min ? min : (value > max ? max : value);
    }
}
