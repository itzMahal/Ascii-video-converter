package com.asciivideo;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/**
 * Terminal-native choreography for the cinematic ASCII intro.
 *
 * <p>It reuses the existing intro configuration ({@link AsciiIntro.Config}), the shared
 * central timeline ({@link AsciiIntro#timelineFor}), the wave / drift / ripple constants
 * and the analysed first-frame target ({@link AsciiIntro.Reveal}, built by
 * {@link AsciiIntro#revealFrom}). Only the final drawing step differs: instead of
 * rasterising glyph sprites with Graphics2D it writes characters and 24-bit colours into
 * a {@link TerminalRenderer.Canvas}. The motion phases mirror the windowed intro
 * (staggered waves from all edges, bubble-like drift on an inward radial ripple, curved
 * eased convergence onto exact target cells, glyph swap and colour cross-fade); the last
 * frame is character-identical to the first frame of normal terminal playback.</p>
 *
 * <p>All methods except the constructor are called on the Swing event dispatch thread.</p>
 */
final class TerminalIntro {

    private static final double TAU = Math.PI * 2.0;
    private static final String DENSE_GLYPHS = "@#$%&8BWM0XQ";
    private static final String LIGHT_GLYPHS = ".:;'`+*~";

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

    private static final class Particle {
        double depth;
        char glyph;
        double alphaBase;
        double pulseFreq;
        double pulsePhase;
        int floatRgb;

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
        double asmAlpha;

        double fx;
        double fy;
    }

    private final AsciiIntro.Config config = new AsciiIntro.Config();
    private final Random random = new Random();
    private final ArrayList<Particle> particles = new ArrayList<>();

    private AsciiIntro.Reveal reveal;
    private AsciiIntro.Timeline timeline = AsciiIntro.timelineFor(config);
    private int cols = 1;
    private int rows = 1;
    private boolean running;
    private double elapsed;

    TerminalIntro() {
    }

    AsciiIntro.Config config() {
        return config;
    }

    /** Copies the shared settings (the same mapping the windowed app uses) into the intro config. */
    void configure(Settings s) {
        config.enabled = s.introEnabled();
        config.durationMs = s.introDurationMs();
        config.particleCount = s.introParticles();
        config.speed = s.introSpeed() / 100.0;
        config.density = s.introDensity() / 100.0;
        config.charSize = s.introCharSize() / 100.0;
        config.transition = s.introTransition() / 100.0;
        timeline = AsciiIntro.timelineFor(config);
    }

    boolean isRunning() {
        return running;
    }

    void stop() {
        running = false;
        particles.clear();
        reveal = null;
        elapsed = 0.0;
    }

    double duration() {
        return timeline.duration;
    }

    void setElapsed(double seconds) {
        this.elapsed = Math.max(0.0, Math.min(timeline.duration, seconds));
    }

    double elapsed() {
        return elapsed;
    }

    double progress() {
        return timeline.duration > 0 ? AsciiIntro.clamp(elapsed / timeline.duration, 0.0, 1.0) : 0.0;
    }

    int particleCount() {
        return particles.size();
    }

    /** Starts a new intro run for the analysed first frame in a {@code cols × rows} grid. */
    void start(AsciiIntro.Reveal target, int cols, int rows) {
        this.reveal = target;
        this.cols = Math.max(1, cols);
        this.rows = Math.max(1, rows);
        this.timeline = AsciiIntro.timelineFor(config);
        this.elapsed = 0.0;
        particles.clear();
        running = false;
        if (!config.enabled || target == null) {
            return;
        }
        planParticles();
        assignTargets();
        running = true;
    }

    /**
     * Replaces the target frame while the intro is running (palette, theme, resolution or
     * terminal resize). Particle flight plans are kept; targets are re-mapped to the new
     * grid, exactly like {@code AsciiIntro.updateReveal}.
     */
    void updateReveal(AsciiIntro.Reveal newReveal) {
        if (newReveal == null) {
            return;
        }
        this.reveal = newReveal;
        this.cols = Math.max(1, newReveal.columns());
        this.rows = Math.max(1, newReveal.rows());
        if (running) {
            assignTargets();
        }
    }

    /** Keeps the current target and re-maps it to a resized grid. */
    void resize(int newCols, int newRows) {
        this.cols = Math.max(1, newCols);
        this.rows = Math.max(1, newRows);
    }

    // ------------------------------------------------------------------
    // Planning
    // ------------------------------------------------------------------

    private void planParticles() {
        particles.clear();
        int wanted = (int) Math.round(config.particleCount * AsciiIntro.clamp(config.density, 0.05, 4.0));
        int count = Math.max(40, Math.min(AsciiIntro.MAX_PARTICLES, wanted));
        particles.ensureCapacity(count);

        final AsciiIntro.Timeline tl = timeline;
        final double waveGap = tl.spawnEnd / AsciiIntro.WAVES;
        final double driftRate = 0.60 + 0.40 * tl.speedScale;
        final String glyphs = AsciiIntro.GLYPHS;
        final double charSize = AsciiIntro.clamp(tl.charSizeScale, 0.4, 3.0);

        for (int i = 0; i < count; i++) {
            Particle p = new Particle();
            p.depth = random.nextDouble();
            double nearness = 1.0 - p.depth;
            p.glyph = pickGlyph(glyphs, charSize);

            p.alphaBase = Math.min(0.97,
                    0.34 + 0.62 * Math.pow(nearness, 1.15) * (0.80 + random.nextDouble() * 0.25));
            p.floatRgb = p.depth < 0.34 ? AsciiIntro.FLOAT_NEAR_RGB
                    : (p.depth < 0.68 ? AsciiIntro.FLOAT_MID_RGB : AsciiIntro.FLOAT_FAR_RGB);
            p.pulseFreq = 0.6 + random.nextDouble() * 1.6;
            p.pulsePhase = random.nextDouble() * TAU;

            // Staggered waves released over the first part of the intro.
            int wave = i % AsciiIntro.WAVES;
            p.birth = wave * waveGap + random.nextDouble() * 0.045;

            boolean seededInside = random.nextDouble() < 0.16;
            if (seededInside) {
                p.anchorX = 0.06 + random.nextDouble() * 0.88;
                p.anchorY = 0.06 + random.nextDouble() * 0.88;
                double ang = random.nextDouble() * TAU;
                double dist = 0.08 + random.nextDouble() * 0.14;
                p.spawnX = AsciiIntro.clamp(p.anchorX + Math.cos(ang) * dist, -0.03, 1.03);
                p.spawnY = AsciiIntro.clamp(p.anchorY + Math.sin(ang) * dist, -0.03, 1.03);
                p.travelDur = AsciiIntro.clamp((0.45 + random.nextDouble() * 0.35)
                        / (0.55 + 0.45 * tl.speedScale), 0.22, 1.2);
            } else {
                // Cycle through the four edges so every wave comes from all directions.
                int edge = ((i / AsciiIntro.WAVES) + wave) % 4;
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
                        / (0.55 + 0.45 * tl.speedScale);
                double maxDur = Math.max(0.26, tl.assemblyStart - p.birth - 0.10);
                p.travelDur = AsciiIntro.clamp(base, 0.26, maxDur);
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
     * Terminal cells have a fixed size, so the "glyph size" control is applied as visual
     * weight: smaller values favour light punctuation-like glyphs, larger values favour
     * dense, bright glyphs; 100 % uses the exact shared floating glyph set.
     */
    private char pickGlyph(String shared, double charSize) {
        double r = random.nextDouble();
        if (charSize > 1.0 && r < Math.min(0.85, (charSize - 1.0) / 1.8)) {
            return DENSE_GLYPHS.charAt(random.nextInt(DENSE_GLYPHS.length()));
        }
        if (charSize < 1.0 && r < Math.min(0.85, (1.0 - charSize) / 0.6)) {
            return LIGHT_GLYPHS.charAt(random.nextInt(LIGHT_GLYPHS.length()));
        }
        return shared.charAt(random.nextInt(shared.length()));
    }

    /** Maps particles onto the non-space cells of the target reveal; outer cells land first. */
    private void assignTargets() {
        int count = particles.size();
        if (count == 0) {
            return;
        }
        final AsciiIntro.Timeline tl = timeline;
        int rcols = reveal != null ? reveal.columns() : cols;
        int rrows = reveal != null ? reveal.rows() : rows;
        List<Target> targets = new ArrayList<>();
        if (reveal != null && rcols > 0 && rrows > 0) {
            int cells = rcols * rrows;
            for (int cell = 0; cell < cells; cell++) {
                char glyph = reveal.glyphAt(cell);
                if (glyph == 0) {
                    continue;
                }
                int col = cell % rcols;
                int row = cell / rcols;
                targets.add(new Target((col + 0.5) / rcols, (row + 0.5) / rrows,
                        glyph, reveal.colorAt(cell)));
            }
        }
        if (targets.isEmpty()) {
            // Completely dark frame (or no reveal): settle onto a clean synthetic grid that
            // dissolves into the real blank frame during the reveal fade.
            int gc = Math.max(1, cols);
            int gr = Math.max(1, rows);
            String glyphs = AsciiIntro.GLYPHS;
            for (int cell = 0; cell < gc * gr; cell++) {
                int col = cell % gc;
                int row = cell / gc;
                char glyph = glyphs.charAt((col * 7 + row * 13) % glyphs.length());
                targets.add(new Target((col + 0.5) / gc, (row + 0.5) / gr,
                        glyph, AsciiIntro.FLOAT_NEAR_RGB));
            }
        }
        Collections.shuffle(targets, random);

        double maxDelay = AsciiIntro.MAX_DELAY_FRAC * tl.convergeWin;
        for (int i = 0; i < count; i++) {
            Particle p = particles.get(i);
            Target t = targets.get(i % targets.size());
            p.targetU = t.u;
            p.targetV = t.v;
            p.targetChar = t.glyph;
            p.targetRgb = t.rgb;

            double dx = (t.u - 0.5) * 1.15;
            double dy = (t.v - 0.5) * 1.55;
            double radius = AsciiIntro.clamp(Math.hypot(dx, dy), 0.0, 1.0);
            double delayNorm = AsciiIntro.clamp(0.72 * (1.0 - radius) + 0.28 * random.nextDouble(), 0.0, 1.0);
            p.asmStart = tl.assemblyStart + delayNorm * maxDelay;
            p.asmDur = Math.max(0.18, tl.convergeEnd - p.asmStart);

            // Capture the floating state at convergence start so the Bezier has no jump.
            evalFloat(p, p.asmStart);
            p.asmX = p.fx;
            p.asmY = p.fy;
            p.asmAlpha = floatAlpha(p, p.asmStart);
        }
    }

    // ------------------------------------------------------------------
    // Analytic particle state (same formulas as the windowed intro)
    // ------------------------------------------------------------------

    private void evalFloat(Particle p, double t) {
        final AsciiIntro.Timeline tl = timeline;
        double local = t - p.birth;
        if (local <= 0) {
            p.fx = p.spawnX;
            p.fy = p.spawnY;
            return;
        }
        double q = AsciiIntro.clamp(local / p.travelDur, 0.0, 1.0);
        double e = 1.0 - (1.0 - q) * (1.0 - q) * (1.0 - q); // ease-out cubic
        double om = 1.0 - e;
        double bx = om * om * om * p.spawnX + 3.0 * om * om * e * p.c1x
                + 3.0 * om * e * e * p.c2x + e * e * e * p.anchorX;
        double by = om * om * om * p.spawnY + 3.0 * om * om * e * p.c1y
                + 3.0 * om * e * e * p.c2y + e * e * e * p.anchorY;

        double order = AsciiIntro.smoothstep(tl.assemblyStart - 0.90, tl.assemblyStart - 0.05, t);
        double arrival = local - p.travelDur;
        if (arrival > 0) {
            double ramp = AsciiIntro.smoothstep(0.0, 0.70, arrival) * (1.0 - 0.45 * order);
            bx += p.driftAmpX * ramp
                    * (Math.sin(p.driftW1 * arrival + p.driftPhase1) - Math.sin(p.driftPhase1));
            by += p.driftAmpY * ramp
                    * (Math.cos(p.driftW2 * arrival + p.driftPhase2) - Math.cos(p.driftPhase2));
        }

        double cx = bx - 0.5;
        double cy = by - 0.5;
        double r = Math.hypot(cx, cy);
        if (r > 1e-4) {
            // Synchronised radial ripple travelling inward toward the centre of the cloud.
            double ageFade = AsciiIntro.smoothstep(0.0, 0.55, local);
            double wave = p.waveAmp * ageFade
                    * Math.sin(AsciiIntro.WAVE_OMEGA * tl.speedScale * t + AsciiIntro.WAVE_K * r + p.wavePhase);
            bx += cx / r * wave;
            by += cy / r * wave;

            double gather = AsciiIntro.smoothstep(tl.assemblyStart - 0.95, tl.assemblyStart - 0.05, t);
            double pull = 0.085 * gather;
            bx -= cx * pull;
            by -= cy * pull;
        }
        p.fx = bx;
        p.fy = by;
    }

    private double floatAlpha(Particle p, double t) {
        final AsciiIntro.Timeline tl = timeline;
        double local = t - p.birth;
        if (local <= 0) {
            return 0.0;
        }
        double fadeIn = AsciiIntro.smoothstep(0.0, 0.36, local);
        double order = AsciiIntro.smoothstep(tl.assemblyStart - 0.80, tl.assemblyStart, t);
        double pulseAmp = 0.24 * (1.0 - 0.65 * order);
        double pulse = 1.0 - pulseAmp
                + pulseAmp * Math.sin(p.pulseFreq * (0.60 + 0.40 * tl.speedScale) * local + p.pulsePhase);
        return AsciiIntro.clamp(p.alphaBase * fadeIn * pulse, 0.0, 1.0);
    }

    // ------------------------------------------------------------------
    // Drawing into a terminal canvas
    // ------------------------------------------------------------------

    /**
     * Paints the intro for timeline time {@code t} into the content canvas. Before the
     * convergence window this is only the floating cloud; during convergence the target
     * frame fades in underneath and particles land on it; at {@code t >= duration} the
     * canvas is exactly {@link TerminalRenderer#renderVideo} of the first frame.
     */
    void render(double t, TerminalRenderer.Canvas canvas, TerminalRenderer renderer) {
        if (!running || reveal == null || canvas == null) {
            return;
        }
        final AsciiIntro.Timeline tl = timeline;
        final double time = AsciiIntro.clamp(t, 0.0, tl.duration);
        this.elapsed = time;
        canvas.clear();

        boolean assembling = time >= tl.assemblyStart;
        double gprog = assembling
                ? AsciiIntro.clamp((time - tl.assemblyStart) / Math.max(1e-6, tl.convergeWin), 0.0, 1.0)
                : 0.0;
        double targetFade = assembling ? AsciiIntro.smoothstep(0.80, 0.97, gprog) : 0.0;
        if (targetFade > 0.003 && reveal.columns() == canvas.cols && reveal.rows() == canvas.rows) {
            renderer.renderReveal(canvas, reveal, targetFade);
        }
        if (!assembling || gprog < 1.0) {
            drawParticles(canvas, time, assembling);
        }
    }

    private void drawParticles(TerminalRenderer.Canvas canvas, double t, boolean assembling) {
        final AsciiIntro.Timeline tl = timeline;
        final int cols = canvas.cols;
        final int rows = canvas.rows;
        final double trailDepth = 0.22 * Math.max(0.6, Math.min(1.6, tl.charSizeScale));

        for (Particle p : particles) {
            if (t < p.birth) {
                continue;
            }
            if (!assembling || t < p.asmStart) {
                // Floating phase (also used while its landing wave has not started yet).
                evalFloat(p, t);
                double alpha = floatAlpha(p, t);
                if (alpha < 0.04) {
                    continue;
                }
                double x = p.fx * cols;
                double y = p.fy * rows;
                int col = (int) Math.floor(x);
                int row = (int) Math.floor(y);
                int rgb = TerminalRenderer.scaleRgb(p.floatRgb, alpha);
                if (col >= 0 && col < cols && row >= 0 && row < rows) {
                    canvas.put(col, row, p.glyph, rgb);
                }
                if (p.depth < trailDepth) {
                    // Short, dim trail behind the nearest bubbles (motion blur / glow).
                    evalFloat(p, t - 0.055);
                    int tc = (int) Math.floor(p.fx * cols);
                    int tr = (int) Math.floor(p.fy * rows);
                    if ((tc != col || tr != row) && tc >= 0 && tc < cols && tr >= 0 && tr < rows
                            && canvas.chars[tr * cols + tc] == ' ') {
                        char trailGlyph = p.depth < 0.10 ? '.' : ':';
                        canvas.put(tc, tr, trailGlyph,
                                TerminalRenderer.scaleRgb(p.floatRgb, alpha * 0.34));
                    }
                }
                continue;
            }

            // Convergence along a curved Bezier onto the exact target cell centre.
            double u = AsciiIntro.clamp((t - p.asmStart) / p.asmDur, 0.0, 1.0);
            if (u >= 1.0) {
                continue;
            }
            double e = AsciiIntro.smootherstep(u);
            double sx = p.asmX * cols;
            double sy = p.asmY * rows;
            double tx = p.targetU * cols;
            double ty = p.targetV * rows;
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

            double alphaIn = AsciiIntro.lerp(p.asmAlpha, 1.0, AsciiIntro.smoothstep(0.08, 0.72, u));
            double fadeOut = 1.0 - AsciiIntro.smoothstep(0.84, 0.98, u);
            double alpha = AsciiIntro.clamp(alphaIn, 0.0, 1.0) * fadeOut;
            if (alpha < 0.04) {
                continue;
            }
            boolean targetGlyph = u >= p.swapU;
            char glyph = targetGlyph ? p.targetChar : p.glyph;
            double colorMix = AsciiIntro.smoothstep(0.58, 0.84, u);
            int rgb = TerminalRenderer.mixRgb(p.floatRgb, p.targetRgb, colorMix);
            rgb = TerminalRenderer.scaleRgb(rgb, alpha);
            int col = (int) Math.floor(x);
            int row = (int) Math.floor(y);
            if (col >= 0 && col < cols && row >= 0 && row < rows) {
                canvas.put(col, row, glyph, rgb);
            }
        }
    }
}
