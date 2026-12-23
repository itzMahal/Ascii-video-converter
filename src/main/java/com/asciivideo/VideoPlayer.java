package com.asciivideo;

import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Size;
import org.opencv.videoio.VideoWriter;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageTypeSpecifier;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.metadata.IIOMetadata;
import javax.imageio.metadata.IIOMetadataNode;
import javax.imageio.stream.ImageOutputStream;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;

/**
 * Playback engine and export pipeline.
 *
 * <p><b>Threading model.</b> All public control methods ({@link #loadVideo}, {@link #play},
 * {@link #pause}, {@link #stop}, {@link #updateSettings}, {@link #close}) are meant to be
 * called on the Swing event dispatch thread (EDT). Video files are opened on a background
 * loader thread, frames are decoded and converted on a dedicated decode thread paced to the
 * source frame rate, and frames are handed to the UI from a Swing {@link Timer} (also on the
 * EDT). The timer always picks the newest completed frame, so a slow repaint can never build
 * up a backlog or freeze the interface.</p>
 */
public final class VideoPlayer {

    public enum State {
        /** Nothing loaded. */
        EMPTY,
        /** A file is being opened in the background. */
        LOADING,
        PLAYING,
        PAUSED,
        /** Stopped and rewound; the preview is cleared. */
        STOPPED,
        /** Reached the end of the video with looping disabled. */
        FINISHED
    }

    /** All callbacks are invoked on the Swing event dispatch thread. */
    public interface Listener {
        void onStateChanged(State state);

        void onVideoLoaded(VideoProcessor.VideoInfo info);

        void onFrame(ASCIIConverter.AsciiFrame frame);

        void onProgress(double seconds, boolean hasKnownDuration);

        void onFpsChanged(double fps);

        void onError(String message);
    }

    // ------------------------------------------------------------------
    // Export API
    // ------------------------------------------------------------------

    public enum ExportFormat {
        GIF("Animated GIF", "gif"),
        MP4("MP4 video", "mp4");

        private final String displayName;
        private final String extension;

        ExportFormat(String displayName, String extension) {
            this.displayName = displayName;
            this.extension = extension;
        }

        public String displayName() {
            return displayName;
        }

        public String extension() {
            return extension;
        }

        /** Chooses the export format from the output file extension (.gif or .mp4). */
        public static ExportFormat fromFileName(String fileName) {
            return fileName != null && fileName.toLowerCase(Locale.ROOT).endsWith(".gif") ? GIF : MP4;
        }

        @Override
        public String toString() {
            return displayName;
        }
    }

    /** Progress callback for exports. Invoked on the exporting thread, never on the EDT. */
    @FunctionalInterface
    public interface ExportProgress {
        /**
         * @param renderedFrames frames written so far
         * @param totalFrames    expected total, or -1 when the duration is unknown
         * @param message        human readable status line
         */
        void onProgress(int renderedFrames, int totalFrames, String message);
    }

    public static final class ExportCancelledException extends Exception {
        public ExportCancelledException() {
            super("Export cancelled.");
        }
    }

    private static final int TICK_DELAY_MS = 10;
    private static final long FPS_WINDOW_NANOS = 500_000_000L;
    private static final long JOIN_TIMEOUT_MS = 2_000L;

    private final ASCIIConverter converter = new ASCIIConverter();
    private final Listener listener;
    private final ExecutorService loader = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "ascii-video-loader");
        t.setDaemon(true);
        return t;
    });

    private final Object pauseLock = new Object();
    /** Guards converter state, last source pixels, generation and "decoding" together. */
    private final Object convertLock = new Object();

    private volatile Settings settings = new Settings();
    private volatile State state = State.EMPTY;
    private volatile VideoProcessor processor;
    private volatile VideoProcessor.VideoInfo info;

    private final AtomicLong loadToken = new AtomicLong();
    private final AtomicLong generation = new AtomicLong();
    private volatile boolean decoding;
    private volatile boolean paused;
    /** When set, the decode thread freezes right after publishing its next frame. */
    private volatile boolean holdFirstFrame;
    private Thread decodeThread; // EDT only

    // Last decoded source frame, kept so setting changes can be previewed while paused.
    private final Mat lastSourceFrame = new Mat();
    private boolean lastSourceValid;
    private long lastSourceIndex;
    private double lastSourceFps = 30.0;

    // Frame hand-off from the decode thread to the EDT.
    private final AtomicReference<ASCIIConverter.AsciiFrame> latestFrame = new AtomicReference<>();
    private final AtomicLong frameSeq = new AtomicLong();
    private long deliveredSeq = -1; // EDT only
    private final Timer ticker;
    private long fpsWindowStartNanos; // EDT only
    private int fpsWindowCount; // EDT only

    public VideoPlayer(Listener listener) {
        this.listener = Objects.requireNonNull(listener, "listener");
        converter.applySettings(settings);
        ticker = new Timer(TICK_DELAY_MS, e -> onTick());
        ticker.setCoalesce(true);
        ticker.start();
    }

    // ------------------------------------------------------------------
    // Loading
    // ------------------------------------------------------------------

    /**
     * Opens a video on a background thread, shows its first frame, and starts playing.
     * Any currently loaded video is stopped and closed first.
     */
    public void loadVideo(Path file) {
        loadVideo(file, true);
    }

    /**
     * Opens a video on a background thread and shows its first frame. When {@code autoPlay}
     * is false the player stays {@code PAUSED} on frame 0 until {@link #play()} is called,
     * which lets the UI analyse that frame before playback advances.
     */
    public void loadVideo(Path file, boolean autoPlay) {
        Objects.requireNonNull(file, "file");
        final long token = loadToken.incrementAndGet();

        haltDecodeThread();
        holdFirstFrame = false;
        VideoProcessor previous = processor;
        processor = null;
        info = null;
        if (previous != null) {
            previous.close();
        }
        synchronized (convertLock) {
            lastSourceValid = false;
        }
        latestFrame.set(null);
        frameSeq.incrementAndGet(); // makes the ticker drop any frame still in flight

        setState(State.LOADING);
        try {
            loader.submit(() -> openInBackground(token, file, autoPlay));
        } catch (RuntimeException rejected) {
            if (token == loadToken.get()) {
                setState(State.EMPTY);
                listener.onError("The player is shutting down and cannot open another video.");
            }
        }
    }

    private void openInBackground(long token, Path file, boolean autoPlay) {
        VideoProcessor opened;
        try {
            opened = new VideoProcessor(file);
        } catch (VideoProcessor.VideoException ex) {
            postLoadError(token, ex.getMessage());
            return;
        } catch (RuntimeException ex) {
            postLoadError(token, "Unexpected error while opening the video:\n" + ex.getMessage());
            return;
        }

        if (token != loadToken.get() || Thread.currentThread().isInterrupted()) {
            opened.close();
            return;
        }

        Mat firstFrame = new Mat();
        boolean decoded;
        try {
            decoded = opened.readFrame(firstFrame) && !firstFrame.empty();
        } catch (RuntimeException ex) {
            decoded = false;
        }
        if (!decoded) {
            firstFrame.release();
            opened.close();
            postLoadError(token, "No video frames could be decoded from:\n" + file
                    + "\n\nThe file may be damaged or use a codec that is not installed.");
            return;
        }
        if (token != loadToken.get() || Thread.currentThread().isInterrupted()) {
            firstFrame.release();
            opened.close();
            return;
        }
        SwingUtilities.invokeLater(() -> installLoadedVideo(token, opened, firstFrame, autoPlay));
    }

    private void postLoadError(long token, String message) {
        if (token != loadToken.get()) {
            return;
        }
        SwingUtilities.invokeLater(() -> {
            if (token == loadToken.get()) {
                setState(State.EMPTY);
                listener.onError(message);
            }
        });
    }

    private void installLoadedVideo(long token, VideoProcessor opened, Mat firstFrame, boolean autoPlay) {
        if (token != loadToken.get()) {
            firstFrame.release();
            opened.close();
            return;
        }
        VideoProcessor.VideoInfo videoInfo = opened.info();
        processor = opened;
        info = videoInfo;

        ASCIIConverter.AsciiFrame firstAscii;
        synchronized (convertLock) {
            converter.applySettings(settings);
            firstAscii = converter.convert(firstFrame, 0, videoInfo.fps());
            lastSourceValid = firstAscii != null;
            if (firstAscii != null) {
                firstFrame.copyTo(lastSourceFrame);
                lastSourceIndex = 0;
                lastSourceFps = videoInfo.fps();
            }
        }
        firstFrame.release();

        if (firstAscii == null) {
            processor = null;
            info = null;
            opened.close();
            setState(State.EMPTY);
            listener.onError("The video did not contain a frame that could be converted.");
            return;
        }

        setState(State.PAUSED);
        listener.onVideoLoaded(videoInfo);
        publishFrame(firstAscii);
        listener.onProgress(0.0, videoInfo.hasKnownDuration());
        if (autoPlay) {
            play(); // capture is positioned after frame 0, so decoding continues at frame 1
        }
    }

    // ------------------------------------------------------------------
    // Playback control (EDT)
    // ------------------------------------------------------------------

    public void play() {
        State current = state;
        if (current == State.PLAYING || current == State.LOADING || current == State.EMPTY) {
            return;
        }
        VideoProcessor vp = processor;
        VideoProcessor.VideoInfo videoInfo = info;
        if (vp == null || videoInfo == null) {
            return;
        }

        Thread thread = decodeThread;
        if (current == State.PAUSED && thread != null && thread.isAlive()) {
            // Resume the suspended decode thread.
            holdFirstFrame = false;
            paused = false;
            synchronized (pauseLock) {
                pauseLock.notifyAll();
            }
            setState(State.PLAYING);
            return;
        }

        // Fresh decode thread. STOPPED and freshly loaded videos continue from the current
        // capture position; FINISHED videos are rewound first.
        holdFirstFrame = false;
        if (current == State.FINISHED && !vp.rewind()) {
            listener.onError("The video could not be rewound for replay.");
            return;
        }
        startDecodeThread(vp, videoInfo);
    }

    /**
     * Starts playback like {@link #play()} but freezes on the first frame it decodes: the
     * frame is published as usual, the decode thread suspends and the state turns PAUSED
     * until {@link #play()} is called again. Used when the UI wants to analyse the first
     * frame (the ASCII intro) before the video advances.
     */
    public void playAndHoldFirstFrame() {
        State current = state;
        if (current == State.PLAYING || current == State.LOADING || current == State.EMPTY) {
            return;
        }
        VideoProcessor vp = processor;
        VideoProcessor.VideoInfo videoInfo = info;
        if (vp == null || videoInfo == null) {
            return;
        }
        Thread thread = decodeThread;
        if (current == State.PAUSED && thread != null && thread.isAlive()) {
            // Already suspended on a frame; nothing new to decode.
            return;
        }
        if (current == State.FINISHED && !vp.rewind()) {
            listener.onError("The video could not be rewound for replay.");
            return;
        }
        holdFirstFrame = true;
        startDecodeThread(vp, videoInfo);
    }

    public void pause() {
        if (state != State.PLAYING) {
            return;
        }
        paused = true;
        setState(State.PAUSED);
    }

    public void togglePlayPause() {
        if (state == State.PLAYING) {
            pause();
        } else {
            play();
        }
    }

    /** Stops playback, rewinds the video and clears the preview. */
    public void stop() {
        if (state == State.EMPTY || state == State.LOADING) {
            return;
        }
        haltDecodeThread();
        VideoProcessor vp = processor;
        if (vp != null) {
            vp.rewind();
        }
        synchronized (convertLock) {
            lastSourceValid = false;
        }
        latestFrame.set(null);
        frameSeq.incrementAndGet();
        setState(State.STOPPED);
        VideoProcessor.VideoInfo videoInfo = info;
        listener.onProgress(0.0, videoInfo != null && videoInfo.hasKnownDuration());
    }

    private void startDecodeThread(VideoProcessor vp, VideoProcessor.VideoInfo videoInfo) {
        final long gen = generation.incrementAndGet();
        decoding = true;
        paused = false;
        Thread thread = new Thread(() -> decodeLoop(gen, vp, videoInfo), "ascii-video-decode");
        thread.setDaemon(true);
        decodeThread = thread;
        setState(State.PLAYING);
        thread.start();
    }

    /**
     * Invalidates the current decode thread, wakes it up and waits briefly for it to exit.
     * Synchronising the generation bump with {@link #convertLock} guarantees that no frame
     * from the old thread can be published after this method returns.
     */
    private void haltDecodeThread() {
        synchronized (convertLock) {
            generation.incrementAndGet();
            decoding = false;
        }
        paused = false;
        synchronized (pauseLock) {
            pauseLock.notifyAll();
        }
        Thread thread = decodeThread;
        decodeThread = null;
        if (thread != null && thread != Thread.currentThread()) {
            thread.interrupt();
            try {
                thread.join(JOIN_TIMEOUT_MS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void decodeLoop(long gen, VideoProcessor vp, VideoProcessor.VideoInfo videoInfo) {
        final Mat mat = new Mat();
        final double fps = videoInfo.fps();
        final long frameIntervalNanos = Math.max(1L, (long) (1_000_000_000.0 / fps));
        long nextDeadline = System.nanoTime();
        try {
            while (true) {
                if (gen != generation.get() || !decoding) {
                    break;
                }

                boolean waitedWhilePaused = false;
                synchronized (pauseLock) {
                    while (paused && gen == generation.get() && decoding) {
                        waitedWhilePaused = true;
                        try {
                            pauseLock.wait();
                        } catch (InterruptedException ex) {
                            Thread.currentThread().interrupt();
                            break;
                        }
                    }
                }
                if (gen != generation.get() || !decoding || Thread.currentThread().isInterrupted()) {
                    break;
                }
                if (waitedWhilePaused) {
                    nextDeadline = System.nanoTime(); // resume without a catch-up burst
                }

                long waitNanos = nextDeadline - System.nanoTime();
                if (waitNanos > 300_000L) {
                    LockSupport.parkNanos(waitNanos);
                }
                if (gen != generation.get() || !decoding || Thread.currentThread().isInterrupted()) {
                    break;
                }

                boolean ok = vp.readFrame(mat);
                if (gen != generation.get() || !decoding) {
                    break;
                }
                if (!ok) {
                    if (!settings.loop()) {
                        finishNaturally(gen);
                        break;
                    }
                    // End of stream with looping enabled: rewind and continue seamlessly.
                    boolean rewound = vp.rewind();
                    ok = rewound && vp.readFrame(mat);
                    if (gen != generation.get() || !decoding) {
                        break;
                    }
                    if (!ok) {
                        finishNaturally(gen);
                        break;
                    }
                    nextDeadline = System.nanoTime();
                }

                final long frameIndex = Math.max(0, vp.framesRead() - 1);
                ASCIIConverter.AsciiFrame frame;
                synchronized (convertLock) {
                    if (gen != generation.get() || !decoding) {
                        break;
                    }
                    frame = converter.convert(mat, frameIndex, fps);
                    if (frame != null) {
                        mat.copyTo(lastSourceFrame);
                        lastSourceIndex = frameIndex;
                        lastSourceFps = fps;
                        lastSourceValid = true;
                        publishFrame(frame);
                    }
                }

                if (frame != null && holdFirstFrame) {
                    // Freeze right here: the UI has been handed this frame and can analyse it.
                    holdFirstFrame = false;
                    paused = true;
                    SwingUtilities.invokeLater(() -> {
                        if (gen == generation.get() && state == State.PLAYING) {
                            setState(State.PAUSED);
                        }
                    });
                }

                nextDeadline += frameIntervalNanos;
                long now = System.nanoTime();
                if (nextDeadline < now - 2 * frameIntervalNanos) {
                    nextDeadline = now; // fell behind (e.g. after a long stall): resynchronise
                }
            }
        } catch (RuntimeException ex) {
            final String message = "Playback stopped because a frame could not be decoded:\n" + ex.getMessage();
            SwingUtilities.invokeLater(() -> {
                if (gen == generation.get()) {
                    decoding = false;
                    paused = false;
                    setState(State.EMPTY);
                    listener.onError(message);
                }
            });
        } finally {
            mat.release();
        }
    }

    private void finishNaturally(long gen) {
        SwingUtilities.invokeLater(() -> {
            if (gen == generation.get() && state == State.PLAYING) {
                decoding = false;
                paused = false;
                setState(State.FINISHED);
            }
        });
    }

    // ------------------------------------------------------------------
    // Settings + frame publishing
    // ------------------------------------------------------------------

    /**
     * Applies new settings. The last decoded source frame is immediately re-converted with
     * the new parameters, so brightness, contrast, palette, resolution and character size
     * update live even while playback is paused.
     */
    public void updateSettings(Settings newSettings) {
        final Settings snapshot = (newSettings != null ? newSettings : new Settings()).copy();
        this.settings = snapshot;
        synchronized (convertLock) {
            converter.applySettings(snapshot);
            boolean canPreview = lastSourceValid
                    && (state == State.PAUSED || state == State.PLAYING || state == State.FINISHED);
            if (canPreview) {
                ASCIIConverter.AsciiFrame frame = converter.convert(lastSourceFrame, lastSourceIndex, lastSourceFps);
                if (frame != null) {
                    publishFrame(frame);
                }
            }
        }
    }

    private void publishFrame(ASCIIConverter.AsciiFrame frame) {
        latestFrame.set(frame);
        frameSeq.incrementAndGet(); // written after the frame: the ticker always sees a matching frame
    }

    private void onTick() {
        long seq = frameSeq.get();
        if (seq != deliveredSeq) {
            deliveredSeq = seq;
            ASCIIConverter.AsciiFrame frame = latestFrame.get();
            if (frame != null) {
                listener.onFrame(frame);
                fpsWindowCount++;
                VideoProcessor.VideoInfo videoInfo = info;
                listener.onProgress(frame.timestampSeconds(), videoInfo != null && videoInfo.hasKnownDuration());
            }
        }

        long now = System.nanoTime();
        if (fpsWindowStartNanos == 0L) {
            fpsWindowStartNanos = now;
            fpsWindowCount = 0;
            return;
        }
        long elapsed = now - fpsWindowStartNanos;
        if (elapsed >= FPS_WINDOW_NANOS) {
            double fps = fpsWindowCount * 1_000_000_000.0 / elapsed;
            fpsWindowStartNanos = now;
            fpsWindowCount = 0;
            listener.onFpsChanged(Math.min(fps, 999.0));
        }
    }

    private void setState(State newState) {
        if (state != newState) {
            state = newState;
            listener.onStateChanged(newState);
        }
    }

    public State getState() {
        return state;
    }

    public VideoProcessor.VideoInfo getInfo() {
        return info;
    }

    /** Stops playback, releases the video and native buffers. Call on the EDT when closing the app. */
    public void close() {
        loadToken.incrementAndGet(); // invalidates pending loads
        haltDecodeThread();
        ticker.stop();
        VideoProcessor vp = processor;
        processor = null;
        info = null;
        if (vp != null) {
            vp.close();
        }
        synchronized (convertLock) {
            lastSourceValid = false;
            lastSourceFrame.release();
            converter.close();
        }
        latestFrame.set(null);
        loader.shutdownNow();
        state = State.EMPTY;
    }

    // ------------------------------------------------------------------
    // Export (runs on the caller's worker thread; safe alongside playback)
    // ------------------------------------------------------------------

    /**
     * Renders the whole ASCII animation to a file. This method blocks until the export is
     * finished, so call it from a background/SwingWorker thread. It uses its own
     * {@link VideoProcessor} and {@link ASCIIConverter}, so it never disturbs playback.
     *
     * @param input      source video file
     * @param output     destination file (.gif or .mp4)
     * @param format     output format
     * @param settings   snapshot of the settings to render with
     * @param progress   optional progress callback (invoked on the calling thread)
     * @param cancelled  optional cancellation flag, checked between frames
     * @throws ExportCancelledException when the export was cancelled; partial output is removed
     */
    public static void exportAnimation(Path input, Path output, ExportFormat format, Settings settings,
                                       ExportProgress progress, BooleanSupplier cancelled) throws Exception {
        Objects.requireNonNull(input, "input");
        Objects.requireNonNull(output, "output");
        Objects.requireNonNull(format, "format");
        Settings snapshot = (settings != null ? settings : new Settings()).copy();
        if (format == ExportFormat.GIF) {
            exportGif(input, output, snapshot, progress, cancelled);
        } else {
            exportMp4(input, output, snapshot, progress, cancelled);
        }
    }

    private static void checkCancelled(BooleanSupplier cancelled) throws ExportCancelledException {
        if (Thread.currentThread().isInterrupted() || (cancelled != null && cancelled.getAsBoolean())) {
            throw new ExportCancelledException();
        }
    }

    private static void exportGif(Path input, Path output, Settings settings, ExportProgress progress,
                                  BooleanSupplier cancelled) throws Exception {
        final VideoProcessor processor = new VideoProcessor(input);
        ImageWriter writer = null;
        ImageOutputStream stream = null;
        boolean success = false;
        try {
            VideoProcessor.VideoInfo videoInfo = processor.info();
            ASCIIConverter converter = new ASCIIConverter(settings);

            // GIF stores delays in centiseconds. Derive the output rate from the quantised
            // delay so the exported animation plays at real-time speed.
            int delayCentis = (int) Math.round(100.0 / Math.min(videoInfo.fps(), 25.0));
            delayCentis = Math.max(2, Math.min(100, delayCentis));
            double outputFps = 100.0 / delayCentis;
            double sourceStep = videoInfo.fps() / outputFps;
            long totalFrames = videoInfo.frameCount() > 0
                    ? Math.max(1L, Math.round(videoInfo.frameCount() / sourceStep)) : -1L;

            Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("gif");
            if (!writers.hasNext()) {
                throw new IOException("This Java runtime does not include a GIF encoder.");
            }
            writer = writers.next();
            ImageWriteParam param = writer.getDefaultWriteParam();
            stream = ImageIO.createImageOutputStream(output.toFile());
            if (stream == null) {
                throw new IOException("Cannot write to:\n" + output);
            }
            writer.setOutput(stream);
            writer.prepareWriteSequence(null);

            IIOMetadata metadata = null;
            Mat mat = new Mat();
            int rendered = 0;
            try {
                long readIndex = 0;
                double nextOutputAt = 0.0;
                while (processor.readFrame(mat)) {
                    final long sourceIndex = readIndex++;
                    if (sourceIndex + 1e-6 < nextOutputAt) {
                        continue;
                    }
                    checkCancelled(cancelled);
                    nextOutputAt += sourceStep;
                    ASCIIConverter.AsciiFrame frame = converter.convert(mat, sourceIndex, videoInfo.fps());
                    if (frame == null) {
                        continue;
                    }
                    BufferedImage image = converter.render(frame);
                    if (metadata == null) {
                        metadata = createGifMetadata(writer, param, image, delayCentis);
                    }
                    writer.writeToSequence(new IIOImage(image, null, metadata), param);
                    rendered++;
                    if (progress != null) {
                        progress.onProgress(rendered, totalFrames > Integer.MAX_VALUE ? -1 : (int) totalFrames,
                                "Rendering GIF frame " + rendered
                                        + (totalFrames > 0 ? " of " + totalFrames : ""));
                    }
                }
            } finally {
                mat.release();
            }
            if (rendered == 0) {
                throw new IOException("No frames could be decoded from the source video.");
            }
            writer.endWriteSequence();
            stream.flush();
            success = true;
        } finally {
            if (writer != null) {
                try {
                    writer.dispose();
                } catch (RuntimeException ignored) {
                    // best effort cleanup
                }
            }
            if (stream != null) {
                try {
                    stream.close();
                } catch (IOException ignored) {
                    // best effort cleanup
                }
            }
            processor.close();
            if (!success) {
                try {
                    Files.deleteIfExists(output);
                } catch (IOException ignored) {
                    // best effort cleanup
                }
            }
        }
    }

    private static IIOMetadata createGifMetadata(ImageWriter writer, ImageWriteParam param,
                                                 BufferedImage image, int delayCentis) throws IOException {
        ImageTypeSpecifier type = ImageTypeSpecifier.createFromRenderedImage(image);
        IIOMetadata metadata = writer.getDefaultImageMetadata(type, param);
        String format = metadata.getNativeMetadataFormatName();
        IIOMetadataNode root = (IIOMetadataNode) metadata.getAsTree(format);

        IIOMetadataNode gce = new IIOMetadataNode("GraphicControlExtension");
        gce.setAttribute("disposalMethod", "none");
        gce.setAttribute("userInputFlag", "FALSE");
        gce.setAttribute("transparentColorFlag", "FALSE");
        gce.setAttribute("delayTime", Integer.toString(delayCentis));
        gce.setAttribute("transparentColorIndex", "0");
        root.appendChild(gce);

        // NETSCAPE 2.0 application extension: loop count 0 = loop forever.
        IIOMetadataNode appExtensions = new IIOMetadataNode("ApplicationExtensions");
        IIOMetadataNode app = new IIOMetadataNode("ApplicationExtension");
        app.setAttribute("applicationID", "NETSCAPE");
        app.setAttribute("authenticationCode", "2.0");
        app.setUserObject(new byte[]{1, 0, 0});
        appExtensions.appendChild(app);
        root.appendChild(appExtensions);

        metadata.mergeTree(format, root);
        return metadata;
    }

    private static void exportMp4(Path input, Path output, Settings settings, ExportProgress progress,
                                  BooleanSupplier cancelled) throws Exception {
        final VideoProcessor processor = new VideoProcessor(input);
        VideoWriter writer = null;
        boolean success = false;
        Mat outMat = new Mat();
        try {
            VideoProcessor.VideoInfo videoInfo = processor.info();
            ASCIIConverter converter = new ASCIIConverter(settings);
            double outputFps = Math.max(1.0, Math.min(videoInfo.fps(), 60.0));
            double sourceStep = videoInfo.fps() / outputFps;
            long totalFrames = videoInfo.frameCount() > 0
                    ? Math.max(1L, Math.round(videoInfo.frameCount() / sourceStep)) : -1L;

            Mat mat = new Mat();
            int rendered = 0;
            try {
                long readIndex = 0;
                double nextOutputAt = 0.0;
                while (processor.readFrame(mat)) {
                    final long sourceIndex = readIndex++;
                    if (sourceIndex + 1e-6 < nextOutputAt) {
                        continue;
                    }
                    checkCancelled(cancelled);
                    nextOutputAt += sourceStep;
                    ASCIIConverter.AsciiFrame frame = converter.convert(mat, sourceIndex, videoInfo.fps());
                    if (frame == null) {
                        continue;
                    }
                    BufferedImage image = converter.render(frame);
                    if (writer == null) {
                        writer = new VideoWriter(output.toString(), VideoWriter.fourcc('m', 'p', '4', 'v'),
                                outputFps, new Size(image.getWidth(), image.getHeight()));
                        if (!writer.isOpened()) {
                            writer.release();
                            writer = null;
                            throw new IOException("OpenCV could not create an MP4 encoder on this system.\n"
                                    + "Try exporting as an animated GIF instead.");
                        }
                    }
                    bufferedImageToBgr(image, outMat);
                    writer.write(outMat);
                    rendered++;
                    if (progress != null) {
                        progress.onProgress(rendered, totalFrames > Integer.MAX_VALUE ? -1 : (int) totalFrames,
                                "Rendering MP4 frame " + rendered
                                        + (totalFrames > 0 ? " of " + totalFrames : ""));
                    }
                }
            } finally {
                mat.release();
            }
            if (rendered == 0) {
                throw new IOException("No frames could be decoded from the source video.");
            }
            writer.release();
            writer = null;
            if (!Files.exists(output) || Files.size(output) == 0) {
                throw new IOException("The MP4 encoder did not produce any output.");
            }
            success = true;
        } finally {
            outMat.release();
            if (writer != null) {
                try {
                    writer.release();
                } catch (RuntimeException ignored) {
                    // best effort cleanup
                }
            }
            processor.close();
            if (!success) {
                try {
                    Files.deleteIfExists(output);
                } catch (IOException ignored) {
                    // best effort cleanup
                }
            }
        }
    }

    /** Copies an INT_RGB BufferedImage into an OpenCV CV_8UC3 BGR matrix. */
    private static void bufferedImageToBgr(BufferedImage image, Mat target) {
        final int width = image.getWidth();
        final int height = image.getHeight();
        if (target.rows() != height || target.cols() != width || target.type() != CvType.CV_8UC3) {
            target.create(height, width, CvType.CV_8UC3);
        }
        int[] argbRow = new int[width];
        byte[] bgrRow = new byte[width * 3];
        for (int y = 0; y < height; y++) {
            image.getRGB(0, y, width, 1, argbRow, 0, width);
            for (int x = 0, o = 0; x < width; x++) {
                int rgb = argbRow[x];
                bgrRow[o++] = (byte) rgb;         // blue
                bgrRow[o++] = (byte) (rgb >> 8);  // green
                bgrRow[o++] = (byte) (rgb >> 16); // red
            }
            target.put(y, 0, bgrRow);
        }
    }
}
