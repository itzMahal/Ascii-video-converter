package com.asciivideo;

import javax.swing.SwingUtilities;
import javax.swing.Timer;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Path;
import java.util.Locale;

/**
 * The pure-terminal player. It reuses the existing engines ({@link VideoPlayer},
 * {@link VideoProcessor}, {@link ASCIIConverter}, {@link Settings}, {@link AsciiIntro}
 * config/timeline/reveal analysis and the shared intro choreography parameters) and
 * replaces only the presentation layer with ANSI terminal output.
 *
 * <p>All playback, conversion, settings, looping, FPS measurement, frame pacing,
 * error handling and first-frame intro orchestration come from the existing classes.
 * {@link TerminalIntro} and {@link TerminalRenderer} only draw the shared state into a
 * character grid. No Swing window is ever created; the Swing event queue is used only
 * as the single-threaded callback executor that {@link VideoPlayer} already expects.</p>
 */
final class TerminalApp implements VideoPlayer.Listener {

    /** Terminal input/output abstraction; the real implementation wraps JLine. */
    interface TerminalSession extends AutoCloseable {
        int columns();

        int rows();

        /** JLine terminal type (for example {@code xterm-256color}, {@code windows-vtp}). */
        String type();

        /**
         * Reads one key press. Returns a character code, {@code -1} on timeout,
         * {@code -2} on end of input, or {@code -3} for an ignored escape sequence.
         */
        int readKey(long timeoutMs) throws IOException;

        void write(String text) throws IOException;

        void flush() throws IOException;

        /** Best-effort terminal restore for shutdown hooks. */
        void emergencyRestore();

        @Override
        void close();
    }

    private static final int MIN_TERM_COLS = 44;
    private static final int MIN_TERM_ROWS = 12;
    private static final int INTRO_TIMER_MS = 16;
    private static final int HOUSE_TIMER_MS = 120;
    private static final int HUD_RGB_FALLBACK = 0x8FA0B3;
    /**
     * Intro progress (0..1) after which the assembling progress overlay is cleared so the
     * final assembled intro frame is exactly the frame-0 target and the hand-off is seamless.
     */
    private static final double INTRO_HUD_UNTIL = 0.92;
    private static final boolean DEBUG = Boolean.getBoolean("ascii.debug");

    private final TerminalSession session;
    private final TerminalOptions options;
    private final Settings settings = new Settings();
    private final TerminalRenderer renderer;
    private final ASCIIConverter layoutConverter = new ASCIIConverter();
    private final TerminalIntro intro = new TerminalIntro();

    private Timer introTimer;
    private Timer houseTimer;
    /**
     * One-shot timer that draws the newest frame (or the current intro state) as soon as
     * the output frame cap allows. Without it, dropping frames whose arrival happens to be
     * a few milliseconds before the cap would beat against the player's 10 ms ticker and
     * cut the effective frame rate roughly in half.
     */
    private Timer capTimer;
    private boolean capPending;
    private boolean capPendingIntro;
    private VideoPlayer player;

    private VideoProcessor.VideoInfo info;
    private TerminalRenderer.Canvas canvas;
    private int termCols = 120;
    private int termRows = 36;
    private int layoutCols = -1;
    private int layoutRows = -1;
    private int padX;
    private int padY;
    /**
     * Wide layout: every terminal column and row is used (stretching the picture when the
     * terminal is wider than the video). Off by default so the video keeps its natural
     * shape; {@code W} or {@code --layout fill} turns it on.
     */
    private boolean fillLayout;
    private boolean autoLayout = true;
    private int preferredColumns = Settings.DEFAULT_COLUMNS;
    private boolean cinema;
    private long frameIntervalNanos;

    private boolean introActive;
    private boolean pendingIntro;
    private boolean introHold;
    private boolean introPausedPlayback;
    private Settings introRenderSettings;
    private AsciiIntro.Reveal introReveal;
    private long introStartNanos;

    private ASCIIConverter.AsciiFrame lastFrame;
    private String errorMessage;
    private String hudOverride;
    private long hudOverrideUntil;
    private double playerFps;
    private double progressSeconds;
    private boolean hasKnownDuration;
    private long lastWriteNanos;
    private long exitAtNanos = Long.MAX_VALUE;
    private long startedNanos;
    private boolean resyncScheduled;
    /**
     * Set when the player is asked to re-convert while paused (resize, layout, resolution
     * or palette change). The re-converted frame may carry a newer decode index than the
     * frame on screen, so it is let through while late in-flight frames stay ignored.
     */
    private boolean pausedRefreshPending;
    private boolean shutDown;

    private volatile boolean running = true;

    TerminalApp(TerminalSession session, TerminalOptions options) {
        this.session = session;
        this.options = options != null ? options : new TerminalOptions();
        applyOptions();
        String type = null;
        try {
            type = session.type();
        } catch (RuntimeException ignored) {
            // fall through with auto detection
        }
        this.renderer = new TerminalRenderer(settings, this.options.colorMode, type);
        this.intro.configure(settings);
        this.frameIntervalNanos = this.options.fpsCap > 0 ? 1_000_000_000L / this.options.fpsCap : 0L;
    }

    private void applyOptions() {
        if (options.palette != null) {
            settings.setPalette(options.palette);
        } else {
            // The 70-glyph "Detailed" ramp turns into visual noise on a large, full-width
            // terminal grid. The terminal player defaults to the bold 10-glyph Classic set
            // so the picture stays clear; --palette PEAK still selects the detailed ramp.
            settings.setPalette(Settings.Palette.CLASSIC);
        }
        if (options.theme != null) {
            settings.setTheme(options.theme);
        }
        if (options.loop != null) {
            settings.setLoop(options.loop);
        }
        if (options.brightness != null) {
            settings.setBrightness(options.brightness);
        }
        if (options.contrast != null) {
            settings.setContrast(options.contrast);
        }
        if (options.noIntro) {
            settings.setIntroEnabled(false);
        }
        if (options.introDurationMs != null) {
            settings.setIntroDurationMs(options.introDurationMs);
        }
        if (options.introParticles != null) {
            settings.setIntroParticles(options.introParticles);
        }
        if (options.introSpeed != null) {
            settings.setIntroSpeed(options.introSpeed);
        }
        if (options.introDensity != null) {
            settings.setIntroDensity(options.introDensity);
        }
        if (options.introCharSize != null) {
            settings.setIntroCharSize(options.introCharSize);
        }
        if (options.introTransition != null) {
            settings.setIntroTransition(options.introTransition);
        }
        if (options.layout != null) {
            fillLayout = options.layout == TerminalOptions.Layout.FILL;
        }
        if (options.columns != null) {
            settings.setColumns(options.columns);
            preferredColumns = settings.columns();
            autoLayout = false;
        }
    }

    // ------------------------------------------------------------------
    // Lifecycle (EDT + input loop thread)
    // ------------------------------------------------------------------

    /** Runs the terminal application; blocks on the calling thread until the user exits. */
    static int run(TerminalSession session, TerminalOptions options) {
        TerminalApp app = new TerminalApp(session, options);
        Throwable failure = null;
        try {
            SwingUtilities.invokeAndWait(app::start);
            app.inputLoop();
        } catch (Throwable t) {
            failure = (t instanceof InvocationTargetException ite && ite.getCause() != null) ? ite.getCause() : t;
        } finally {
            try {
                SwingUtilities.invokeAndWait(app::shutdown);
            } catch (Throwable ignored) {
                app.shutdown();
            }
            try {
                session.close();
            } catch (Throwable ignored) {
                // the terminal may already be gone
            }
        }
        if (failure != null) {
            failure.printStackTrace();
            return 1;
        }
        return 0;
    }

    private void start() {
        startedNanos = System.nanoTime();
        termCols = Math.max(20, session.columns());
        termRows = Math.max(6, session.rows());
        if (options.seconds > 0) {
            exitAtNanos = startedNanos + options.seconds * 1_000_000_000L;
        }
        // The intro timer only runs while the intro is active, so playback has the EDT's
        // timer queue to itself (fewer wake-ups means steadier frame pacing).
        introTimer = new Timer(INTRO_TIMER_MS, e -> onIntroTick());
        introTimer.setCoalesce(true);
        capTimer = new Timer(1, e -> onCapTimer());
        capTimer.setRepeats(false);
        houseTimer = new Timer(HOUSE_TIMER_MS, e -> onHouseTick());
        houseTimer.setCoalesce(true);
        houseTimer.start();

        writeRaw(renderer.enterScreen());
        player = new VideoPlayer(this);
        player.updateSettings(settings);
        if (options.video == null) {
            showError("No input video was provided.");
            return;
        }
        startFlow();
    }

    private void shutdown() {
        if (shutDown) {
            return;
        }
        shutDown = true;
        running = false;
        cancelPendingCap();
        if (introTimer != null) {
            introTimer.stop();
        }
        if (capTimer != null) {
            capTimer.stop();
        }
        hudOverride = null;
        if (houseTimer != null) {
            houseTimer.stop();
        }
        if (player != null) {
            try {
                player.close();
            } catch (Throwable ignored) {
                // best effort release of native resources
            }
        }
        writeRaw(renderer.leaveScreen());
    }

    private void inputLoop() throws Exception {
        while (running) {
            int key = session.readKey(100);
            if (key == -2) {
                // End of input (redirected stdin): keep rendering if a timed run was asked for.
                if (options.seconds > 0) {
                    Thread.sleep(50);
                } else {
                    break;
                }
            } else if (key >= 0) {
                handleKey(key);
            }
            if (System.nanoTime() >= exitAtNanos) {
                break;
            }
        }
    }

    private void handleKey(int key) {
        switch (key) {
            case 3, 27, 'q', 'Q' -> running = false; // Ctrl+C, ESC, Q
            case ' ' -> SwingUtilities.invokeLater(this::actionToggle);
            case 'r', 'R' -> SwingUtilities.invokeLater(this::actionRestart);
            case 'f', 'F' -> SwingUtilities.invokeLater(this::actionFullscreen);
            case 'w', 'W' -> SwingUtilities.invokeLater(this::actionLayoutMode);
            case '+', '=' -> SwingUtilities.invokeLater(() -> actionResolution(1));
            case '-', '_' -> SwingUtilities.invokeLater(() -> actionResolution(-1));
            default -> {
                // ignore other keys
            }
        }
    }

    // ------------------------------------------------------------------
    // Keyboard actions (EDT)
    // ------------------------------------------------------------------

    private void actionToggle() {
        if (errorMessage != null || player == null) {
            return;
        }
        if (introActive) {
            finishIntro(); // Space skips the intro, like the windowed app
            return;
        }
        VideoPlayer.State state = player.getState();
        if (state == VideoPlayer.State.LOADING || state == VideoPlayer.State.EMPTY) {
            return;
        }
        if (state == VideoPlayer.State.STOPPED || state == VideoPlayer.State.FINISHED) {
            actionRestart(); // replay from the beginning (with the intro when enabled)
        } else {
            player.togglePlayPause();
        }
    }

    private void actionRestart() {
        if (player == null) {
            return;
        }
        if (errorMessage != null) {
            startFlow();
            return;
        }
        VideoPlayer.State state = player.getState();
        if (state == VideoPlayer.State.LOADING) {
            return; // already opening
        }
        if (info == null) {
            startFlow();
            return;
        }
        // Abort a running intro and restart from frame 0 via the existing hold mechanism.
        cancelPendingCap();
        if (introTimer != null) {
            introTimer.stop();
        }
        intro.stop();
        introActive = false;
        introReveal = null;
        introRenderSettings = null;
        pendingIntro = false;
        introHold = false;
        introPausedPlayback = false;
        lastFrame = null;
        player.stop();
        if (settings.introEnabled()) {
            pendingIntro = true;
            introHold = true;
            player.playAndHoldFirstFrame();
        } else {
            player.play();
        }
    }

    private void actionResolution(int direction) {
        if (errorMessage != null || info == null || player == null) {
            return;
        }
        int oldCols = layoutCols > 0 ? layoutCols : settings.columns();
        int oldRows = layoutRows;
        int base = layoutCols > 0 ? layoutCols : (autoLayout ? settings.columns() : preferredColumns);
        int next = direction > 0
                ? (int) Math.round(base * 1.12 + 0.49)
                : (int) Math.round(base / 1.12);
        next = Math.max(Settings.MIN_COLUMNS, Math.min(Settings.MAX_COLUMNS, next));
        autoLayout = false;
        preferredColumns = next;
        settings.setColumns(next);
        boolean changed = relayout();
        if (layoutCols == oldCols && layoutRows == oldRows) {
            // Already at the largest/smallest resolution that fits this window.
            showHudOverride("Resolution: " + layoutCols + " x " + layoutRows
                    + (direction > 0 ? " (maximum for this window)" : " (minimum)"));
            return;
        }
        if (introActive) {
            intro.resize(layoutCols, layoutRows);
        }
        pushSettingsToPlayer();
        if (introActive) {
            drawIntroNow(currentElapsed());
        } else if (changed && lastFrame != null && lastFrame.columns() == layoutCols && lastFrame.rows() == layoutRows) {
            renderVideoFrame(lastFrame, true);
        }
        showHudOverride("Resolution: " + layoutCols + " x " + layoutRows + " characters");
    }

    /** Switches between the natural-shape fit layout (default) and the big-width fill layout. */
    private void actionLayoutMode() {
        if (errorMessage != null || info == null || player == null) {
            return;
        }
        fillLayout = !fillLayout;
        autoLayout = true;
        boolean changed = relayout();
        if (introActive) {
            intro.resize(layoutCols, layoutRows);
        }
        pushSettingsToPlayer(); // re-converts the current frame in the new grid
        if (introActive) {
            drawIntroNow(currentElapsed());
        } else if (changed && lastFrame != null && lastFrame.columns() == layoutCols
                && lastFrame.rows() == layoutRows) {
            renderVideoFrame(lastFrame, true);
        }
        showHudOverride(fillLayout
                ? "Layout: WIDE - fills the terminal width"
                : "Layout: FIT - keeps the video's natural shape");
    }

    private void actionFullscreen() {
        if (TerminalLauncher.sendF11()) {
            showHudOverride("Fullscreen toggled");
            return;
        }
        // Terminals without a fullscreen key get a cinema mode that suppresses the HUD
        // overlay (the picture already uses every row).
        cinema = !cinema;
        boolean changed = relayout();
        if (introActive) {
            intro.resize(layoutCols, layoutRows);
        }
        if (info != null && player != null && errorMessage == null) {
            pushSettingsToPlayer();
            if (introActive) {
                drawIntroNow(currentElapsed());
            } else if (changed && lastFrame != null && lastFrame.columns() == layoutCols
                    && lastFrame.rows() == layoutRows) {
                renderVideoFrame(lastFrame, true);
            }
        }
        if (!cinema) {
            showHudOverride("Cinema mode off");
        }
    }

    // ------------------------------------------------------------------
    // Layout
    // ------------------------------------------------------------------

    /**
     * Whether the HUD should be drawn as an overlay on the bottom terminal row of the next
     * frame. The picture always owns every terminal row; the HUD is not given a row of its
     * own, so showing or hiding it never changes the layout. It is shown while paused or
     * finished, for transient key-feedback messages, and during the first part of the
     * intro (progress + skip hint); during playback it is hidden.
     */
    private boolean hudOverlay() {
        if (cinema) {
            return false;
        }
        if (hudOverride != null && System.nanoTime() < hudOverrideUntil) {
            return true;
        }
        if (introActive) {
            return intro.progress() < INTRO_HUD_UNTIL;
        }
        if (player == null) {
            return false;
        }
        VideoPlayer.State st = player.getState();
        return st == VideoPlayer.State.PAUSED || st == VideoPlayer.State.FINISHED;
    }

    private boolean tooSmall() {
        return termCols < MIN_TERM_COLS || termRows < MIN_TERM_ROWS || layoutRows > termRows;
    }

    /**
     * Computes the character grid for the terminal. The picture always uses every terminal
     * row it can (the HUD is an overlay, not a reserved row). In the default fit layout the
     * video's aspect ratio is preserved (using the converter's own cell metrics): the grid
     * is as tall as the window allows without exceeding its width, and the picture is
     * centred. In the wide (fill) layout the grid uses every terminal column and row, so
     * the picture is as large as the window even for portrait clips (the converter samples
     * the video straight into that grid, stretching it when the terminal is wider than the
     * video). Returns true when the canvas changed.
     */
    private boolean relayout() {
        int tc = Math.max(20, session.columns());
        int tr = Math.max(6, session.rows());
        boolean sizeChanged = tc != termCols || tr != termRows;
        termCols = tc;
        termRows = tr;
        if (info == null) {
            return sizeChanged;
        }
        int avail = Math.max(1, termRows);

        layoutConverter.applySettings(settings);
        ASCIIConverter.CellLayout cl = layoutConverter.cellLayout();
        int cols;
        int rows;
        if (fillLayout) {
            // Keep at least MIN_COLUMNS so Settings.setColumns() never clamps the grid out
            // of sync with the canvas (tiny terminals show the resize message instead).
            int fullCols = Math.max(Settings.MIN_COLUMNS, Math.min(Settings.MAX_COLUMNS, termCols));
            int fullRows = avail;
            if (autoLayout) {
                cols = fullCols;
                rows = fullRows;
            } else {
                int want = Math.max(Settings.MIN_COLUMNS, Math.min(Settings.MAX_COLUMNS, preferredColumns));
                cols = Math.max(Settings.MIN_COLUMNS, Math.min(want, fullCols));
                // Manual + / - scale the filled grid down proportionally, centred on screen.
                rows = (int) Math.round(cols * (double) fullRows / Math.max(1, fullCols));
                rows = Math.max(1, Math.min(fullRows, rows));
            }
            padX = Math.max(0, (termCols - cols) / 2);
            padY = Math.max(0, (avail - rows) / 2);
        } else {
            double cellAspect = cl.cellWidth / (double) Math.max(1, cl.cellHeight);
            double aspect = info.width() / (double) Math.max(1, info.height());
            // Largest natural-shape grid that fits both the terminal width and height.
            int maxFit = (int) Math.floor(avail * aspect / cellAspect);
            maxFit = Math.max(1, Math.min(Math.min(termCols, Settings.MAX_COLUMNS), maxFit));
            int want = autoLayout ? maxFit
                    : Math.max(Settings.MIN_COLUMNS, Math.min(Settings.MAX_COLUMNS, preferredColumns));
            cols = Math.max(Settings.MIN_COLUMNS, Math.min(want, Math.max(Settings.MIN_COLUMNS, maxFit)));
            rows = (int) Math.round(cols * cl.cellWidth / (aspect * Math.max(1, cl.cellHeight)));
            rows = Math.max(1, Math.min(avail, rows));
            padX = Math.max(0, (termCols - cols) / 2);
            padY = Math.max(0, (avail - rows) / 2);
        }
        if (cols != settings.columns()) {
            settings.setColumns(cols);
        }
        if (rows != settings.forcedGridRows()) {
            settings.setForcedGridRows(rows);
        }
        layoutConverter.applySettings(settings);
        cl = layoutConverter.cellLayout();

        boolean changed = canvas == null || cols != layoutCols || rows != layoutRows;
        layoutCols = cols;
        layoutRows = rows;
        renderer.applySettings(settings);
        if (changed) {
            canvas = renderer.newCanvas(cols, rows);
        }
        return changed || sizeChanged;
    }

    private void handleResize() {
        relayout();
        if (errorMessage != null) {
            writeRaw(renderer.errorScreen(errorMessage, termCols, termRows));
            return;
        }
        if (info == null || player == null) {
            return;
        }
        if (introActive) {
            intro.resize(layoutCols, layoutRows);
            pushSettingsToPlayer(); // republishes frame 0 -> rebuilds the intro target
            drawIntroNow(currentElapsed());
        } else {
            pushSettingsToPlayer(); // republishes the current frame in the new layout
            if (lastFrame != null && lastFrame.columns() == layoutCols && lastFrame.rows() == layoutRows) {
                renderVideoFrame(lastFrame, true);
            }
        }
    }

    /**
     * Hands the current settings to the player. While paused, the re-converted frame is
     * flagged so it is accepted even if its decode index is newer than the shown frame.
     */
    private void pushSettingsToPlayer() {
        if (player == null) {
            return;
        }
        if (player.getState() == VideoPlayer.State.PAUSED) {
            pausedRefreshPending = true;
        }
        player.updateSettings(settings);
    }

    private void onHouseTick() {
        if (!running) {
            return;
        }
        if (System.nanoTime() >= exitAtNanos) {
            running = false;
            return;
        }
        if (session.columns() != termCols || session.rows() != termRows) {
            handleResize();
        }
        // A transient key-feedback message expired: while paused/finished no frame arrives
        // to repaint the HUD, so redraw the normal status line now.
        if (hudOverride != null && System.nanoTime() >= hudOverrideUntil) {
            hudOverride = null;
            if (!introActive && errorMessage == null && player != null && canvas != null
                    && lastFrame != null && lastFrame.columns() == layoutCols
                    && lastFrame.rows() == layoutRows) {
                VideoPlayer.State st = player.getState();
                if (st == VideoPlayer.State.PAUSED || st == VideoPlayer.State.FINISHED) {
                    renderVideoFrame(lastFrame, true);
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // VideoPlayer.Listener (all callbacks arrive on the EDT)
    // ------------------------------------------------------------------

    @Override
    public void onStateChanged(VideoPlayer.State state) {
        if (state != VideoPlayer.State.PAUSED) {
            pausedRefreshPending = false;
        }
        if (state == VideoPlayer.State.PAUSED || state == VideoPlayer.State.PLAYING
                || state == VideoPlayer.State.FINISHED) {
            if (!introActive && errorMessage == null && lastFrame != null && canvas != null
                    && lastFrame.columns() == layoutCols && lastFrame.rows() == layoutRows) {
                renderVideoFrame(lastFrame, true);
            }
        }
    }

    @Override
    public void onVideoLoaded(VideoProcessor.VideoInfo videoInfo) {
        this.info = videoInfo;
        this.progressSeconds = 0.0;
        this.hasKnownDuration = videoInfo.hasKnownDuration();
        relayout();
        // Re-convert frame 0 in the terminal-sized grid; the first frame then arrives via onFrame.
        player.updateSettings(settings);
    }

    @Override
    public void onFrame(ASCIIConverter.AsciiFrame frame) {
        if (DEBUG) {
            System.err.println("[dbg] onFrame " + (frame == null ? "null"
                    : frame.videoFrame() + " " + frame.columns() + "x" + frame.rows()
                    + " layout=" + layoutCols + "x" + layoutRows + " pendingIntro=" + pendingIntro
                    + " introActive=" + introActive + " err=" + errorMessage));
        }
        if (frame == null || errorMessage != null) {
            return;
        }
        if (frame.columns() != layoutCols || frame.rows() != layoutRows) {
            // A frame converted with an older layout arrived (for example before the
            // terminal-sized grid was applied). Ask the player to re-convert the same frame.
            if (!resyncScheduled) {
                resyncScheduled = true;
                SwingUtilities.invokeLater(() -> {
                    resyncScheduled = false;
                    if (player != null && info != null && errorMessage == null) {
                        pushSettingsToPlayer();
                    }
                });
            }
            return;
        }
        long shownFrameIndex = lastFrame != null ? lastFrame.videoFrame() : -1L;

        if (pendingIntro && frame.videoFrame() == 0 && !introActive) {
            lastFrame = frame;
            pendingIntro = false;
            if (settings.introEnabled()) {
                startIntro(frame);
            } else {
                introHold = false;
                renderVideoFrame(frame, true);
            }
            return;
        }
        if (introActive) {
            lastFrame = frame;
            if (frame.videoFrame() == 0 && introTargetOutdated()) {
                rebuildIntroTarget(frame);
            }
            return;
        }
        if (player == null || player.getState() != VideoPlayer.State.PLAYING) {
            // A frame decoded just before a pause can still arrive here; keep the paused
            // canvas frozen (and keep lastFrame on the frame actually being shown).
            // Re-conversions of that frame (triggered by updateSettings after a resize,
            // layout or palette change or a replay) share its source index and are still
            // accepted so live edits work while paused.
            if (player == null || shownFrameIndex < 0
                    || (frame.videoFrame() != shownFrameIndex && !pausedRefreshPending)) {
                return;
            }
            pausedRefreshPending = false;
        }
        pausedRefreshPending = false;
        lastFrame = frame;
        renderVideoFrame(frame, false);
    }

    @Override
    public void onProgress(double seconds, boolean knownDuration) {
        this.progressSeconds = Math.max(0.0, seconds);
        this.hasKnownDuration = knownDuration;
    }

    @Override
    public void onFpsChanged(double fps) {
        this.playerFps = fps;
    }

    @Override
    public void onError(String message) {
        info = null;
        showError(message);
    }

    // ------------------------------------------------------------------
    // Intro orchestration (same hand-off contract as MainWindow)
    // ------------------------------------------------------------------

    private void startFlow() {
        errorMessage = null;
        cancelPendingCap();
        if (introTimer != null) {
            introTimer.stop();
        }
        intro.stop();
        introActive = false;
        introReveal = null;
        introRenderSettings = null;
        introPausedPlayback = false;
        pendingIntro = settings.introEnabled();
        introHold = pendingIntro;
        hudOverride = null;
        lastFrame = null;
        info = null;
        canvas = null;
        layoutCols = -1;
        layoutRows = -1;
        progressSeconds = 0.0;
        playerFps = 0.0;
        hasKnownDuration = false;
        // Direct open: no "Opening …" splash screen. The terminal stays black (the launcher
        // already entered the alternate screen) until the first frame triggers the intro or
        // playback starts.
        if (options.video == null) {
            showError("No input video was provided.");
            return;
        }
        player.loadVideo(options.video, !pendingIntro);
    }

    private void showError(String message) {
        errorMessage = message == null || message.isBlank() ? "The video could not be played." : message;
        cancelPendingCap();
        if (introTimer != null) {
            introTimer.stop();
        }
        pendingIntro = false;
        introHold = false;
        introPausedPlayback = false;
        intro.stop();
        introActive = false;
        introReveal = null;
        introRenderSettings = null;
        lastFrame = null;
        writeRaw(renderer.errorScreen(errorMessage, termCols, termRows));
    }

    private boolean introTargetOutdated() {
        Settings then = introRenderSettings;
        if (then == null) {
            return true;
        }
        return then.palette() != settings.palette()
                || then.theme() != settings.theme()
                || then.columns() != settings.columns()
                || then.forcedGridRows() != settings.forcedGridRows()
                || then.charHeight() != settings.charHeight()
                || then.brightness() != settings.brightness()
                || then.contrast() != settings.contrast();
    }

    private void startIntro(ASCIIConverter.AsciiFrame frame) {
        if (DEBUG) {
            System.err.println("[dbg] startIntro " + frame.columns() + "x" + frame.rows());
        }
        cancelPendingCap();
        Settings snap = settings.copy();
        layoutConverter.applySettings(snap);
        BufferedImage image = layoutConverter.render(frame);
        AsciiIntro.Reveal reveal = image != null
                ? AsciiIntro.revealFrom(frame, image, layoutConverter.cellLayout(), snap)
                : null;
        if (reveal == null) {
            introHold = false;
            if (player != null && player.getState() == VideoPlayer.State.PAUSED) {
                player.play();
            }
            return;
        }
        if (player != null && player.getState() == VideoPlayer.State.PLAYING) {
            player.pause();
        }
        introHold = false;
        introPausedPlayback = true;
        introRenderSettings = snap;
        introReveal = reveal;
        intro.configure(snap);
        intro.start(reveal, layoutCols, layoutRows);
        if (!intro.isRunning()) {
            // Disabled: hand straight over to playback.
            introPausedPlayback = false;
            introRenderSettings = null;
            introReveal = null;
            if (player != null && player.getState() == VideoPlayer.State.PAUSED) {
                player.play();
            }
            renderVideoFrame(frame, true);
            return;
        }
        introActive = true;
        introStartNanos = System.nanoTime();
        drawIntroNow(0.0);
        if (introTimer != null) {
            introTimer.start();
        }
    }

    private void rebuildIntroTarget(ASCIIConverter.AsciiFrame frame) {
        Settings snap = settings.copy();
        layoutConverter.applySettings(snap);
        BufferedImage image = layoutConverter.render(frame);
        if (image == null) {
            return;
        }
        AsciiIntro.Reveal reveal = AsciiIntro.revealFrom(frame, image, layoutConverter.cellLayout(), snap);
        if (reveal == null || reveal.columns() != layoutCols || reveal.rows() != layoutRows) {
            return; // a later re-rendered frame will carry the matching layout
        }
        intro.updateReveal(reveal);
        introReveal = reveal;
        introRenderSettings = snap;
        if (canvas == null || canvas.cols != layoutCols || canvas.rows != layoutRows) {
            canvas = renderer.newCanvas(layoutCols, layoutRows);
        }
        drawIntroNow(currentElapsed());
    }

    private double currentElapsed() {
        return (System.nanoTime() - introStartNanos) / 1_000_000_000.0;
    }

    private void onIntroTick() {
        if (!introActive) {
            return;
        }
        double elapsed = currentElapsed();
        if (elapsed >= intro.duration()) {
            finishIntro();
            return;
        }
        drawIntroAt(elapsed);
    }

    /** Frame-capped intro draw used by the periodic intro timer. */
    private void drawIntroAt(double elapsed) {
        if (!introActive || canvas == null || errorMessage != null) {
            return;
        }
        // Pace terminal output to the configured frame cap; if this tick is a little early,
        // schedule the draw for the exact moment the cap allows instead of dropping it.
        if (frameIntervalNanos > 0 && lastWriteNanos != 0) {
            long since = System.nanoTime() - lastWriteNanos;
            if (since < frameIntervalNanos) {
                scheduleCap(frameIntervalNanos - since, true);
                return;
            }
        }
        drawIntroNow(elapsed);
    }

    /** Draws the intro immediately (used for ticks that are due and for explicit redraws). */
    private void drawIntroNow(double elapsed) {
        if (!introActive || canvas == null || errorMessage != null) {
            return;
        }
        cancelPendingCap();
        if (tooSmall()) {
            writeRaw(tooSmallScreen());
            lastWriteNanos = System.nanoTime();
            return;
        }
        if (canvas.cols != layoutCols || canvas.rows != layoutRows) {
            canvas = renderer.newCanvas(layoutCols, layoutRows);
        }
        intro.render(elapsed, canvas, renderer);
        writeRaw(renderer.toAnsi(canvas, padX, padY, termCols, termRows,
                hudOverlay() ? buildHud(true) : null, hudRgb()));
        lastWriteNanos = System.nanoTime();
    }

    /** Ends the intro (naturally or via skip) and hands over to the exact first video frame. */
    private void finishIntro() {
        if (!introActive) {
            return;
        }
        introActive = false;
        if (introTimer != null) {
            introTimer.stop();
        }
        intro.stop();
        boolean resume = introPausedPlayback;
        introPausedPlayback = false;
        introRenderSettings = null;
        introReveal = null;
        pendingIntro = false;
        introHold = false;
        if (resume && player != null && player.getState() == VideoPlayer.State.PAUSED) {
            player.play();
        }
        // The first played frame is frame 0; render it with the same renderer as the intro
        // target, so the screen does not change at the hand-off.
        if (lastFrame != null && canvas != null && lastFrame.columns() == layoutCols
                && lastFrame.rows() == layoutRows) {
            renderVideoFrame(lastFrame, true);
        }
    }

    // ------------------------------------------------------------------
    // Drawing
    // ------------------------------------------------------------------

    private void renderVideoFrame(ASCIIConverter.AsciiFrame frame, boolean force) {
        if (canvas == null || errorMessage != null || frame == null) {
            return;
        }
        if (frame.columns() != layoutCols || frame.rows() != layoutRows) {
            return;
        }
        long now = System.nanoTime();
        if (force) {
            cancelPendingCap();
        } else if (frameIntervalNanos > 0 && lastWriteNanos != 0) {
            long since = now - lastWriteNanos;
            if (since < frameIntervalNanos) {
                // Arrived a hair before the cap allows: keep it as the newest frame and draw
                // it on time instead of dropping it (dropping would beat against the 10 ms
                // player ticker and halve the effective frame rate).
                scheduleCap(frameIntervalNanos - since, false);
                return;
            }
        }
        if (DEBUG) {
            System.err.printf(java.util.Locale.ROOT, "[dbg] draw frame=%d at=%.1fms since=%.1fms%n",
                    frame.videoFrame(), (now - startedNanos) / 1e6,
                    lastWriteNanos == 0 ? -1.0 : (now - lastWriteNanos) / 1e6);
        }
        if (tooSmall()) {
            writeRaw(tooSmallScreen());
            lastWriteNanos = System.nanoTime();
            return;
        }
        if (canvas.cols != layoutCols || canvas.rows != layoutRows) {
            canvas = renderer.newCanvas(layoutCols, layoutRows);
        }
        renderer.renderVideo(canvas, frame);
        writeRaw(renderer.toAnsi(canvas, padX, padY, termCols, termRows,
                hudOverlay() ? buildHud(false) : null, hudRgb()));
        // Measure from after the write so a slow console does not make the next frame
        // "due" before this one has even reached the terminal.
        lastWriteNanos = System.nanoTime();
    }

    private void scheduleCap(long remainingNanos, boolean intro) {
        if (capPending || capTimer == null) {
            return;
        }
        capPending = true;
        capPendingIntro = intro;
        int delayMs = (int) Math.max(1L, Math.min(1000L, (remainingNanos + 999_999L) / 1_000_000L));
        if (DEBUG) {
            System.err.printf(java.util.Locale.ROOT, "[dbg] cap schedule remaining=%.1fms delayMs=%d intro=%b at=%.1fms%n",
                    remainingNanos / 1e6, delayMs, intro, (System.nanoTime() - startedNanos) / 1e6);
        }
        capTimer.setInitialDelay(delayMs);
        capTimer.restart();
    }

    private void cancelPendingCap() {
        capPending = false;
        capPendingIntro = false;
        if (capTimer != null) {
            capTimer.stop();
        }
    }

    private void onCapTimer() {
        capPending = false;
        boolean intro = capPendingIntro;
        capPendingIntro = false;
        if (DEBUG) {
            System.err.printf(java.util.Locale.ROOT, "[dbg] cap fire intro=%b at=%.1fms%n",
                    intro, (System.nanoTime() - startedNanos) / 1e6);
        }
        if (!running || shutDown) {
            return;
        }
        if (intro) {
            if (introActive) {
                drawIntroNow(currentElapsed());
            }
            return;
        }
        if (!introActive && errorMessage == null && lastFrame != null
                && lastFrame.columns() == layoutCols && lastFrame.rows() == layoutRows) {
            // lastFrame always holds the newest frame received from the player.
            renderVideoFrame(lastFrame, false);
        }
    }

    private String buildHud(boolean introMode) {
        long now = System.nanoTime();
        if (hudOverride != null && now < hudOverrideUntil) {
            return " " + hudOverride;
        }
        String name = info != null ? info.fileName()
                : (options.video != null && options.video.getFileName() != null
                ? options.video.getFileName().toString() : "");
        StringBuilder sb = new StringBuilder(" ").append(name);
        if (introMode) {
            int pct = (int) Math.round(intro.progress() * 100.0);
            sb.append("  ASSEMBLING ").append(pct).append('%');
            sb.append("   SPACE skip  R restart  +/- resolution  W wide/fit  F fullscreen  ESC exit");
        } else {
            sb.append("  ");
            if (hasKnownDuration && info != null) {
                // Prefer the timestamp of the frame actually on screen so the clock never
                // lags a frame behind (notably when a looping clip wraps back to 00:00).
                double shown = lastFrame != null ? lastFrame.timestampSeconds() : progressSeconds;
                sb.append(VideoProcessor.VideoInfo.formatTime(shown))
                        .append(" / ")
                        .append(VideoProcessor.VideoInfo.formatTime(info.durationSeconds()));
            } else {
                sb.append(VideoProcessor.VideoInfo.formatTime(progressSeconds)).append(" / --:--");
            }
            sb.append("  ");
            VideoPlayer.State st = player != null ? player.getState() : VideoPlayer.State.EMPTY;
            if (st == VideoPlayer.State.PAUSED) {
                sb.append("|| PAUSED  ");
            } else if (st == VideoPlayer.State.FINISHED) {
                sb.append("FINISHED  ");
            }
            sb.append(String.format(Locale.ROOT, "%.0f FPS", playerFps));
            sb.append("  ").append(layoutCols > 0 ? layoutCols : settings.columns()).append(" cols");
            sb.append(fillLayout ? " wide" : " fit");
            sb.append("   SPACE pause  R restart  +/- resolution  W wide/fit  F fullscreen  ESC exit");
        }
        return sb.toString();
    }

    private int hudRgb() {
        Settings.Theme theme = settings.theme();
        if (theme == null) {
            return HUD_RGB_FALLBACK;
        }
        return TerminalRenderer.mixRgb(theme.dimColor().getRGB(), 0xFFFFFF, 0.58);
    }

    private String tooSmallScreen() {
        int top = Math.max(1, termRows / 2 - 1);
        return "\u001b[2J\u001b[H" + "\r\n".repeat(top)
                + "  ASCII Player: terminal window is too small.\r\n"
                + "  Resize to at least " + MIN_TERM_COLS + " x " + MIN_TERM_ROWS
                + " (currently " + termCols + " x " + termRows + ").\r\n";
    }

    private void showHudOverride(String text) {
        hudOverride = text;
        hudOverrideUntil = System.nanoTime() + 1_600_000_000L;
        if (introActive) {
            drawIntroNow(currentElapsed());
        } else if (lastFrame != null && canvas != null && lastFrame.columns() == layoutCols
                && lastFrame.rows() == layoutRows && errorMessage == null) {
            renderVideoFrame(lastFrame, true);
        }
    }

    private void writeRaw(String text) {
        if (text == null) {
            return;
        }
        try {
            session.write(text);
            session.flush();
        } catch (IOException ex) {
            running = false;
        }
    }

    /** Exposed for diagnostics/tests: the terminal grid width in characters. */
    int gridColumns() {
        return layoutCols;
    }

    /** Exposed for diagnostics/tests: the terminal grid height in characters. */
    int gridRows() {
        return layoutRows;
    }

    /** Exposed for diagnostics/tests: current row-major content canvas. */
    TerminalRenderer.Canvas canvas() {
        return canvas;
    }

    /** Exposed for diagnostics/tests: the video path currently loaded. */
    Path videoPath() {
        return options.video;
    }

    /** Exposed for diagnostics/tests: whether the intro is currently playing. */
    boolean introActive() {
        return introActive;
    }

    /** Exposed for diagnostics/tests: last error shown, or {@code null}. */
    String errorMessage() {
        return errorMessage;
    }

    /** Exposed for diagnostics/tests: the video metadata of the loaded clip. */
    VideoProcessor.VideoInfo videoInfo() {
        return info;
    }

    /** Exposed for diagnostics/tests: the live settings model. */
    Settings settingsView() {
        return settings;
    }

    /** Exposed for diagnostics/tests: whether cinema (HUD-less) mode is active. */
    boolean cinemaMode() {
        return cinema;
    }

    /** Exposed for diagnostics/tests: whether the application has shut down. */
    boolean isShutDown() {
        return shutDown;
    }

    /** Exposed for diagnostics/tests: current playback state, or EMPTY without a player. */
    VideoPlayer.State playerState() {
        return player != null ? player.getState() : VideoPlayer.State.EMPTY;
    }

    /** Exposed for diagnostics/tests: intro progress (0..1), or -1 when no intro is active. */
    double introProgress() {
        return introActive ? intro.progress() : -1.0;
    }

    /** Exposed for diagnostics/tests: the player's last reported playback position. */
    double playbackProgressSeconds() {
        return progressSeconds;
    }

    /** Exposed for diagnostics/tests: last polled terminal width. */
    int termColumns() {
        return termCols;
    }

    /** Exposed for diagnostics/tests: last polled terminal height. */
    int termRows() {
        return termRows;
    }
}
