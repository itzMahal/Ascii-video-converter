package com.asciivideo;

import org.opencv.core.Mat;
import org.opencv.videoio.VideoCapture;
import org.opencv.videoio.Videoio;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/**
 * Thin, defensive wrapper around OpenCV's {@link VideoCapture}.
 *
 * <p>Responsibilities: open supported video files, expose validated metadata,
 * decode frames sequentially, rewind for looping and translate low level OpenCV
 * failures into readable {@link VideoException}s. All access is synchronized so a
 * decode thread and a UI thread can never touch the native capture at once.</p>
 */
public final class VideoProcessor implements AutoCloseable {

    /** Immutable metadata for an opened video. */
    public record VideoInfo(Path path, int width, int height, double fps, long frameCount, double durationSeconds) {

        public boolean hasKnownDuration() {
            return durationSeconds > 0 && !Double.isInfinite(durationSeconds);
        }

        public String fileName() {
            Path name = path.getFileName();
            return name == null ? path.toString() : name.toString();
        }

        /** Formats seconds as mm:ss (or h:mm:ss for long videos), rounding down. */
        public static String formatTime(double seconds) {
            if (!(seconds > 0) || Double.isInfinite(seconds)) {
                return "00:00";
            }
            long total = (long) Math.floor(seconds + 1e-6);
            long hours = total / 3600;
            long minutes = (total % 3600) / 60;
            long secs = total % 60;
            if (hours > 0) {
                return String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, secs);
            }
            return String.format(Locale.ROOT, "%02d:%02d", minutes, secs);
        }
    }

    /** A friendly, user-presentable error raised while opening or decoding a video. */
    public static final class VideoException extends Exception {
        public VideoException(String message) {
            super(message);
        }

        public VideoException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private static final double FALLBACK_FPS = 30.0;
    private static final long MAX_REASONABLE_FRAMES = 100_000_000L;

    private final Path path;
    private final String source;
    private final VideoCapture capture = new VideoCapture();

    private boolean open;
    private int framesRead;
    private VideoInfo info;

    public VideoProcessor(Path path) throws VideoException {
        if (path == null) {
            throw new VideoException("No video file was selected.");
        }
        this.path = path.toAbsolutePath().normalize();
        if (!Files.exists(this.path)) {
            throw new VideoException("File not found:\n" + this.path);
        }
        if (!Files.isRegularFile(this.path)) {
            throw new VideoException("The selected path is not a file:\n" + this.path);
        }
        this.source = this.path.toString();
        openCapture();
    }

    private void openCapture() throws VideoException {
        try {
            boolean opened = capture.open(source);
            if (!opened || !capture.isOpened()) {
                throw new VideoException("Could not open the video file.\n\n" + path
                        + "\n\nIt may be corrupt, or it may use a container or codec that is not available on this computer.");
            }
            open = true;

            int width = (int) Math.round(capture.get(Videoio.CAP_PROP_FRAME_WIDTH));
            int height = (int) Math.round(capture.get(Videoio.CAP_PROP_FRAME_HEIGHT));
            double fps = sanitizeFps(capture.get(Videoio.CAP_PROP_FPS));
            long frameCount = Math.round(capture.get(Videoio.CAP_PROP_FRAME_COUNT));

            // Probe one real frame. This proves that the codec can actually decode the
            // stream (not just parse the container) and corrects bogus header metadata.
            Mat probe = new Mat();
            boolean decoded;
            try {
                decoded = capture.read(probe) && !probe.empty();
                if (decoded) {
                    width = probe.cols();
                    height = probe.rows();
                }
            } catch (RuntimeException ex) {
                decoded = false;
            } finally {
                probe.release();
            }
            if (!decoded) {
                throw new VideoException("The file was opened but no video frames could be decoded.\n\n" + path
                        + "\n\nThis usually means the video uses a codec that is not installed on this computer.");
            }
            if (width <= 0 || height <= 0) {
                throw new VideoException("The video reported invalid dimensions (" + width + " x " + height + ").");
            }
            if (!safeRewind()) {
                throw new VideoException("The video could not be rewound to its first frame after opening.");
            }
            if (frameCount <= 0 || frameCount > MAX_REASONABLE_FRAMES) {
                frameCount = -1;
            }
            double duration = frameCount > 0 ? frameCount / fps : -1.0;
            info = new VideoInfo(this.path, width, height, fps, frameCount, duration);
        } catch (VideoException ex) {
            close();
            throw ex;
        } catch (RuntimeException ex) {
            close();
            throw new VideoException("OpenCV failed while opening the video file.\n\n" + path
                    + "\n\nDetails: " + ex.getMessage(), ex);
        }
    }

    private static double sanitizeFps(double raw) {
        if (Double.isNaN(raw) || Double.isInfinite(raw) || raw < 1.0 || raw > 240.0) {
            return FALLBACK_FPS;
        }
        return raw;
    }

    /**
     * Reads the next frame into {@code target}.
     *
     * @return true when a frame was decoded, false at end of stream or on a decode error
     */
    public synchronized boolean readFrame(Mat target) {
        if (!open || target == null) {
            return false;
        }
        boolean ok;
        try {
            ok = capture.read(target) && !target.empty();
        } catch (RuntimeException ex) {
            ok = false;
        }
        if (ok) {
            framesRead++;
        }
        return ok;
    }

    /** Number of frames consumed since the last successful rewind. */
    public synchronized int framesRead() {
        return framesRead;
    }

    /** Seeks back to the first frame. Falls back to reopening the file if seeking is unsupported. */
    public synchronized boolean rewind() {
        if (!open) {
            return false;
        }
        return safeRewind();
    }

    /**
     * Restarts decoding from the first frame. Some backends (notably MSMF on Windows)
     * report success when seeking with {@code CAP_PROP_POS_FRAMES} but then fail to
     * decode anything, so a rewind always reopens the capture, which is reliable.
     */
    private boolean safeRewind() {
        return reopen();
    }

    private boolean reopen() {
        try {
            capture.release();
            framesRead = 0;
            boolean opened = capture.open(source) && capture.isOpened();
            if (!opened) {
                open = false;
            }
            return opened;
        } catch (RuntimeException ex) {
            open = false;
            return false;
        }
    }

    public synchronized VideoInfo info() {
        return info;
    }

    public Path path() {
        return path;
    }

    public synchronized boolean isOpen() {
        return open;
    }

    @Override
    public synchronized void close() {
        open = false;
        framesRead = 0;
        try {
            capture.release();
        } catch (RuntimeException ignored) {
            // Releasing a native capture must never mask the original error.
        }
    }
}
