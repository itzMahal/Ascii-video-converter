package com.asciivideo;

import com.sun.jna.Library;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.ptr.IntByReference;
import org.jline.terminal.Terminal;
import org.jline.terminal.TerminalBuilder;
import org.jline.utils.NonBlockingReader;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Entry point of the pure-terminal experience ({@code java -jar ASCIIPlayer.jar video.mp4}).
 *
 * <p>No Swing windows are created. The existing engines are reused unchanged:
 * {@link VideoPlayer} handles decoding, pacing, looping and state, {@link ASCIIConverter}
 * converts frames with the shared palette/theme settings, and {@link AsciiIntro} supplies
 * the first-frame analysis, timeline and choreography parameters. This class only parses
 * command line options, opens the console through JLine (raw keyboard input; ANSI output is
 * written through JLine's terminal writer so it also works on Windows consoles) and, when
 * started without a console, relaunches itself once inside a dedicated terminal window.</p>
 */
public final class TerminalLauncher {

    private static final String GUARD_ENV = "ASCII_PLAYER_LAUNCHED";
    private static final String NO_RELAUNCH_ENV = "ASCII_PLAYER_NO_RELAUNCH";

    private TerminalLauncher() {
    }

    public static void main(String[] args) {
        // The terminal experience never needs a display server; Swing is only used for its
        // event queue / Timer (via VideoPlayer). Headless mode keeps Linux TTYs working.
        if (System.getProperty("java.awt.headless") == null) {
            System.setProperty("java.awt.headless", "true");
        }

        TerminalOptions options;
        try {
            options = parse(args);
        } catch (IllegalArgumentException ex) {
            System.err.println("ASCII Player: " + ex.getMessage());
            System.err.println();
            System.err.println(usage());
            System.exit(2);
            return;
        }
        if (options.showHelp) {
            System.out.println(usage());
            return;
        }

        if (!isWindows() && !isMac() && !isLinux()) {
            // Unknown platform: try to run in place.
        } else if (shouldRelaunch(options)) {
            if (relaunch(args)) {
                return; // the child owns the new terminal window
            }
            // If relaunching failed, fall through and try to run in the current process.
        }

        try {
            Main.loadOpenCv();
        } catch (Throwable error) {
            System.err.println("ASCII Player: OpenCV could not be loaded, so videos cannot be decoded.");
            System.err.println("Details: " + error);
            System.exit(1);
            return;
        }

        TerminalApp.TerminalSession session;
        try {
            session = new JLineSession();
        } catch (Throwable error) {
            System.err.println("ASCII Player: could not open the terminal (" + error + ").");
            System.exit(1);
            return;
        }

        AtomicBoolean restored = new AtomicBoolean(false);
        Thread hook = new Thread(() -> {
            if (restored.compareAndSet(false, true)) {
                session.emergencyRestore();
            }
        }, "ascii-terminal-restore");
        Runtime.getRuntime().addShutdownHook(hook);

        int exitCode = 0;
        try {
            exitCode = TerminalApp.run(session, options);
        } finally {
            restored.set(true);
            try {
                Runtime.getRuntime().removeShutdownHook(hook);
            } catch (IllegalStateException ignored) {
                // JVM is already shutting down
            }
        }
        if (exitCode != 0) {
            System.exit(exitCode);
        } else {
            // AWT's event dispatch thread is non-daemon; exit once the player has closed.
            System.exit(0);
        }
    }

    // ------------------------------------------------------------------
    // Command line
    // ------------------------------------------------------------------

    static TerminalOptions parse(String[] args) {
        TerminalOptions o = new TerminalOptions();
        List<String> list = args == null ? List.of() : Arrays.asList(args);
        boolean positionalOnly = false;
        for (int i = 0; i < list.size(); i++) {
            String raw = list.get(i);
            if (raw == null) {
                continue;
            }
            if (positionalOnly) {
                setVideo(o, raw);
                continue;
            }
            if (raw.equals("--")) {
                positionalOnly = true;
                continue;
            }
            if (!raw.startsWith("-") || raw.equals("-")) {
                setVideo(o, raw);
                continue;
            }
            String name = raw;
            String inline = null;
            int eq = raw.indexOf('=');
            if (raw.startsWith("--") && eq > 0) {
                name = raw.substring(0, eq);
                inline = raw.substring(eq + 1);
            }
            switch (name) {
                case "-h", "--help" -> o.showHelp = true;
                case "--no-relaunch" -> o.noRelaunch = true;
                case "--no-intro" -> o.noIntro = true;
                case "--loop" -> o.loop = Boolean.TRUE;
                case "--no-loop" -> o.loop = Boolean.FALSE;
                case "--seconds" -> {
                    i = consumeValue(list, i, inline, name);
                    o.seconds = parseInt(value(list, i, inline, name), name);
                    if (o.seconds <= 0) {
                        throw new IllegalArgumentException(name + " needs a positive number of seconds");
                    }
                }
                case "--cols", "--columns" -> {
                    i = consumeValue(list, i, inline, name);
                    o.columns = parseInt(value(list, i, inline, name), name);
                    if (o.columns < Settings.MIN_COLUMNS || o.columns > Settings.MAX_COLUMNS) {
                        throw new IllegalArgumentException("--cols must be between "
                                + Settings.MIN_COLUMNS + " and " + Settings.MAX_COLUMNS);
                    }
                }
                case "--layout", "--wide", "--fill" -> {
                    if (name.equals("--layout")) {
                        i = consumeValue(list, i, inline, name);
                        o.layout = TerminalOptions.Layout.parse(value(list, i, inline, name));
                    } else {
                        o.layout = TerminalOptions.Layout.FILL;
                    }
                }
                case "--fit" -> o.layout = TerminalOptions.Layout.FIT;
                case "--fps" -> {
                    i = consumeValue(list, i, inline, name);
                    o.fpsCap = parseInt(value(list, i, inline, name), name);
                    if (o.fpsCap < 1 || o.fpsCap > 240) {
                        throw new IllegalArgumentException("--fps must be between 1 and 240");
                    }
                }
                case "--palette" -> {
                    i = consumeValue(list, i, inline, name);
                    o.palette = parsePalette(value(list, i, inline, name));
                }
                case "--theme" -> {
                    i = consumeValue(list, i, inline, name);
                    o.theme = parseTheme(value(list, i, inline, name));
                }
                case "--brightness" -> {
                    i = consumeValue(list, i, inline, name);
                    o.brightness = parseInt(value(list, i, inline, name), name);
                }
                case "--contrast" -> {
                    i = consumeValue(list, i, inline, name);
                    o.contrast = parseInt(value(list, i, inline, name), name);
                }
                case "--intro-duration" -> {
                    i = consumeValue(list, i, inline, name);
                    double seconds;
                    try {
                        seconds = Double.parseDouble(value(list, i, inline, name).trim());
                    } catch (NumberFormatException ex) {
                        throw new IllegalArgumentException(name + " needs a number of seconds (for example 5 or 4.5)");
                    }
                    if (!(seconds > 0) || Double.isInfinite(seconds)) {
                        throw new IllegalArgumentException(name + " needs a positive number of seconds");
                    }
                    o.introDurationMs = (int) Math.round(seconds * 1000.0);
                }
                case "--intro-particles" -> {
                    i = consumeValue(list, i, inline, name);
                    o.introParticles = parseInt(value(list, i, inline, name), name);
                }
                case "--intro-speed" -> {
                    i = consumeValue(list, i, inline, name);
                    o.introSpeed = parseInt(value(list, i, inline, name), name);
                }
                case "--intro-density" -> {
                    i = consumeValue(list, i, inline, name);
                    o.introDensity = parseInt(value(list, i, inline, name), name);
                }
                case "--intro-char-size" -> {
                    i = consumeValue(list, i, inline, name);
                    o.introCharSize = parseInt(value(list, i, inline, name), name);
                }
                case "--intro-transition" -> {
                    i = consumeValue(list, i, inline, name);
                    o.introTransition = parseInt(value(list, i, inline, name), name);
                }
                case "--color", "--colors" -> {
                    i = consumeValue(list, i, inline, name);
                    try {
                        o.colorMode = TerminalRenderer.ColorMode.parse(value(list, i, inline, name));
                    } catch (IllegalArgumentException ex) {
                        throw new IllegalArgumentException(ex.getMessage());
                    }
                }
                default -> throw new IllegalArgumentException("Unknown option: " + raw
                        + "\nRun with --help to see the available options.");
            }
        }
        if (!o.showHelp && o.video == null) {
            throw new IllegalArgumentException("No input video was provided.");
        }
        return o;
    }

    private static void setVideo(TerminalOptions o, String value) {
        if (o.video != null) {
            throw new IllegalArgumentException("Only one video file can be played at a time (got '"
                    + value + "' after '" + o.video + "').");
        }
        if (value.isBlank()) {
            throw new IllegalArgumentException("The video path is empty.");
        }
        o.video = Path.of(value);
    }

    private static String value(List<String> list, int i, String inline, String name) {
        if (inline != null) {
            return inline;
        }
        return list.get(i);
    }

    private static int consumeValue(List<String> list, int i, String inline, String name) {
        if (inline != null) {
            return i;
        }
        if (i + 1 >= list.size()) {
            throw new IllegalArgumentException(name + " needs a value.");
        }
        return i + 1;
    }

    private static int parseInt(String text, String name) {
        try {
            return Integer.parseInt(text.trim());
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException(name + " needs an integer, got '" + text + "'.");
        }
    }

    private static Settings.Palette parsePalette(String text) {
        for (Settings.Palette p : Settings.Palette.values()) {
            if (p.name().equalsIgnoreCase(text.trim())) {
                return p;
            }
        }
        throw new IllegalArgumentException("Unknown palette '" + text
                + "'. Choose from: PEAK, CLASSIC, BLOCKS, MINIMAL, BINARY.");
    }

    private static Settings.Theme parseTheme(String text) {
        for (Settings.Theme t : Settings.Theme.values()) {
            if (t.name().equalsIgnoreCase(text.trim())) {
                return t;
            }
        }
        throw new IllegalArgumentException("Unknown theme '" + text
                + "'. Choose from: PHOSPHOR, MONO, AMBER, ICE.");
    }

    static String usage() {
        return """
                ASCII Player - cinematic ASCII video in your terminal

                USAGE
                  java -jar ASCIIPlayer.jar [options] <video>

                The video opens through the animated ASCII particle intro (the same
                choreography, settings and first-frame analysis as the desktop app) and
                then plays inside the terminal. No application window is opened.
                By default the picture keeps the video's natural shape (no stretching):
                it uses every terminal row it can and is centred horizontally. The
                status line is a thin overlay on the bottom row shown while paused (or
                briefly after a key press) so playback stays as tall and clean as the
                window allows.

                CONTROLS
                  SPACE   pause / resume; skip the intro while it is playing;
                          restart from the beginning after the video has ended
                  R       restart: replay the intro and video from frame 0
                  + / -   increase / decrease the ASCII resolution
                  W       toggle natural-shape fit (default, no stretch) / wide layout
                          (fills the whole terminal, stretching when needed)
                  F       toggle fullscreen (Windows consoles), or cinema mode
                          (suppresses the paused HUD overlay)
                  ESC     exit (Ctrl+C and Q also quit)

                OPTIONS
                  --no-intro              skip the particle intro
                  --intro-duration SEC    intro length in seconds (3 .. 8, default 5)
                  --intro-particles N     base particle count (200 .. 3000, default 900)
                  --intro-speed PCT       floating speed (30 .. 250, default 100)
                  --intro-density PCT     particle density (25 .. 250, default 100)
                  --intro-char-size PCT   floating glyph weight (60 .. 180, default 100)
                  --intro-transition PCT  assembly smoothness (0 .. 100, default 55)
                  --layout MODE           fit (default: natural shape, no stretch, uses
                                          every row it can, centred) or fill (every
                                          column and row, widest and tallest picture)
                  --cols N                ASCII grid width in characters (40 .. 280);
                                          by default the grid is fitted to the terminal
                  --fps N                 output frame-rate cap, 1 .. 240 (default 120, so
                                          every frame plays at the video's own rate; lower
                                          it for slow terminals or set 30 for 30 fps output)
                  --loop / --no-loop      loop playback when the video ends (default loop)
                  --palette NAME          CLASSIC (default, few bold glyphs),
                                          PEAK, BLOCKS, MINIMAL, BINARY
                  --theme NAME            PHOSPHOR, MONO, AMBER, ICE
                  --brightness N          -100 .. 100
                  --contrast PCT          50 .. 250
                  --color MODE            auto, truecolor or 256
                  --seconds N             run for N seconds and exit (testing / scripts)
                  --no-relaunch           stay in the current process even without a console
                  -h, --help              show this help

                EXAMPLES
                  java -jar ASCIIPlayer.jar myvideo.mp4
                  java -jar ASCIIPlayer.jar --theme AMBER --palette CLASSIC clip.mp4
                  java -jar ASCIIPlayer.jar --no-intro --no-loop --cols 120 clip.mp4
                """;
    }

    // ------------------------------------------------------------------
    // Console detection and relaunching
    // ------------------------------------------------------------------

    private static boolean shouldRelaunch(TerminalOptions options) {
        if (options.noRelaunch) {
            return false;
        }
        if (isTruthy(System.getenv(GUARD_ENV)) || isTruthy(System.getenv(NO_RELAUNCH_ENV))) {
            return false;
        }
        if (isWindows()) {
            try {
                int kind = windowsStdoutKind();
                if (kind == 2) {
                    return false; // stdout is a console (cmd, Windows Terminal, PowerShell)
                }
                if (kind == 0) {
                    return true; // no console attached at all (double-click / javaw)
                }
                // kind == 1: stdout is redirected or a pipe. Git Bash / MSYS pty sessions
                // report pipes here but still benefit from a real console window.
                return isMintty();
            } catch (Throwable ignored) {
                return false;
            }
        }
        if (System.console() != null) {
            return false;
        }
        if (isMac()) {
            return env("TERM_PROGRAM").isEmpty()
                    && env("SSH_TTY").isEmpty() && env("SSH_CONNECTION").isEmpty();
        }
        if (isLinux()) {
            String fd1 = env("TERM").isEmpty() ? "" : readLink("/proc/self/fd/1");
            if (fd1.startsWith("/dev/pts/") || fd1.startsWith("/dev/tty") || fd1.startsWith("/dev/console")) {
                return false;
            }
            if (fd1.startsWith("pipe:") || (fd1.startsWith("/") && !fd1.equals("/dev/null"))) {
                return false; // output was redirected on purpose
            }
            boolean display = !env("DISPLAY").isEmpty() || !env("WAYLAND_DISPLAY").isEmpty();
            return display && env("SSH_CONNECTION").isEmpty() && env("SSH_TTY").isEmpty();
        }
        return false;
    }

    private static boolean isMintty() {
        return !env("MSYSTEM").isEmpty() || env("TERM_PROGRAM").equalsIgnoreCase("mintty");
    }

    private static String readLink(String path) {
        try {
            return Files.readSymbolicLink(Path.of(path)).toString();
        } catch (Throwable ignored) {
            return "";
        }
    }

    /**
     * @return 2 = stdout is a real console, 1 = redirected to a file/pipe, 0 = no stdout
     *         handle at all (for example a javaw launch).
     */
    private static int windowsStdoutKind() {
        Pointer handle = WinKernel32.INSTANCE.GetStdHandle(-11); // STD_OUTPUT_HANDLE
        if (handle == null || Pointer.nativeValue(handle) == 0 || Pointer.nativeValue(handle) == -1L) {
            return 0;
        }
        int type = WinKernel32.INSTANCE.GetFileType(handle);
        if (type == 2) { // FILE_TYPE_CHAR
            IntByReference mode = new IntByReference();
            if (WinKernel32.INSTANCE.GetConsoleMode(handle, mode)) {
                return 2;
            }
            return 0; // NUL or another character device without console mode
        }
        if (type == 1 || type == 3) { // FILE_TYPE_DISK / FILE_TYPE_PIPE
            return 1;
        }
        return 0;
    }

    private static boolean relaunch(String[] rawArgs) {
        try {
            List<String> child = new ArrayList<>();
            child.add(javaBinary());
            child.add("-cp");
            child.add(System.getProperty("java.class.path", ""));
            child.add("com.asciivideo.TerminalLauncher");
            if (rawArgs != null) {
                child.addAll(Arrays.asList(rawArgs));
            }

            ProcessBuilder pb;
            if (isWindows()) {
                List<String> cmd = new ArrayList<>();
                cmd.add("cmd.exe");
                cmd.add("/c");
                cmd.add("start");
                cmd.add("");
                cmd.addAll(child);
                pb = new ProcessBuilder(cmd);
            } else if (isMac()) {
                String script = shellJoin(child);
                String apple = "tell application \"Terminal\" to do script \""
                        + appleEscape(script) + "\"";
                pb = new ProcessBuilder("osascript", "-e", "tell application \"Terminal\" to activate",
                        "-e", apple);
            } else {
                String[] term = findLinuxTerminal();
                if (term == null) {
                    return false;
                }
                List<String> cmd = new ArrayList<>(Arrays.asList(term));
                cmd.addAll(child);
                pb = new ProcessBuilder(cmd);
            }
            pb.environment().put(GUARD_ENV, "1");
            pb.redirectInput(ProcessBuilder.Redirect.INHERIT);
            pb.start();
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String javaBinary() {
        Path home = Path.of(System.getProperty("java.home", ""));
        Path exe = home.resolve("bin").resolve(isWindows() ? "java.exe" : "java");
        return Files.isExecutable(exe) ? exe.toString() : (isWindows() ? "java.exe" : "java");
    }

    /** Finds an installed Linux terminal emulator and the arguments it needs before the command. */
    private static String[] findLinuxTerminal() {
        String[][] candidates = {
                {"x-terminal-emulator", "-e"},
                {"gnome-terminal", "--"},
                {"konsole", "-e"},
                {"xfce4-terminal", "-x"},
                {"alacritty", "-e"},
                {"kitty"},
                {"xterm", "-e"}
        };
        for (String[] candidate : candidates) {
            if (findOnPath(candidate[0]) != null) {
                return candidate;
            }
        }
        return null;
    }

    private static String findOnPath(String binary) {
        String path = System.getenv("PATH");
        if (path == null) {
            return null;
        }
        for (String dir : path.split(java.io.File.pathSeparator)) {
            if (dir.isEmpty()) {
                continue;
            }
            try {
                Path candidate = Path.of(dir).resolve(binary);
                if (Files.isRegularFile(candidate) && Files.isExecutable(candidate)) {
                    return candidate.toString();
                }
            } catch (RuntimeException ignored) {
                // skip malformed PATH entries
            }
        }
        return null;
    }

    private static String shellJoin(List<String> args) {
        StringBuilder sb = new StringBuilder();
        for (String arg : args) {
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append('\'').append(arg.replace("'", "'\\''")).append('\'');
        }
        return sb.toString();
    }

    private static String appleEscape(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    static boolean isMac() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        return os.contains("mac") || os.contains("darwin");
    }

    static boolean isLinux() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("linux");
    }

    private static boolean isTruthy(String value) {
        if (value == null) {
            return false;
        }
        String v = value.trim().toLowerCase(Locale.ROOT);
        return v.equals("1") || v.equals("true") || v.equals("yes");
    }

    private static String env(String key) {
        String value = System.getenv(key);
        return value == null ? "" : value;
    }

    /**
     * Toggles fullscreen in the current console window by sending F11. Supported by
     * Windows Terminal and current Windows consoles. Returns false on other platforms
     * (the caller then falls back to HUD-less cinema mode) or when injection fails.
     */
    static boolean sendF11() {
        if (!isWindows() || Boolean.getBoolean("ascii.no.f11")) {
            return false;
        }
        try {
            WinUser32.INSTANCE.keybd_event((byte) 0x7A, (byte) 0, 0, null);
            Thread.sleep(25);
            WinUser32.INSTANCE.keybd_event((byte) 0x7A, (byte) 0, 2 /* KEYEVENTF_KEYUP */, null);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    // ------------------------------------------------------------------
    // JLine-backed terminal session
    // ------------------------------------------------------------------

    private static final class JLineSession implements TerminalApp.TerminalSession {
        private final Terminal terminal;
        private final NonBlockingReader reader;
        private final PrintWriter out;
        private final AtomicBoolean closed = new AtomicBoolean(false);

        JLineSession() throws IOException {
            Terminal t;
            try {
                t = TerminalBuilder.builder()
                        .name("ascii-player")
                        .system(true)
                        .encoding(StandardCharsets.UTF_8)
                        .jna(true)
                        .jni(true)
                        .exec(true)
                        .jansi(false)
                        .ffm(false)
                        .dumb(true)
                        .build();
            } catch (Throwable error) {
                // Fall back to the dumb provider so the player still works with redirected
                // streams (useful for scripted --seconds runs).
                t = TerminalBuilder.builder()
                        .name("ascii-player")
                        .system(true)
                        .encoding(StandardCharsets.UTF_8)
                        .dumb(true)
                        .build();
            }
            this.terminal = t;
            try {
                terminal.enterRawMode();
            } catch (Throwable ignored) {
                // Not a real terminal (redirected streams): line-buffered input still works.
            }
            this.reader = terminal.reader();
            this.out = terminal.writer();
        }

        @Override
        public int columns() {
            try {
                int w = terminal.getWidth();
                return w > 0 ? w : 120;
            } catch (Throwable ignored) {
                return 120;
            }
        }

        @Override
        public int rows() {
            try {
                int h = terminal.getHeight();
                return h > 0 ? h : 36;
            } catch (Throwable ignored) {
                return 36;
            }
        }

        @Override
        public String type() {
            try {
                return terminal.getType();
            } catch (Throwable ignored) {
                return "unknown";
            }
        }

        @Override
        public int readKey(long timeoutMs) throws IOException {
            int c = reader.read(Math.max(1L, timeoutMs));
            if (c == NonBlockingReader.READ_EXPIRED) {
                return -1;
            }
            if (c < 0) {
                return -2; // EOF / end of input
            }
            if (c == 27) {
                int next = reader.peek(30);
                if (next == '[' || next == 'O') {
                    reader.read(30); // consume '[' or 'O'
                    // Consume parameter/intermediate bytes up to the final byte 0x40..0x7E.
                    for (int i = 0; i < 24; i++) {
                        int b = reader.peek(30);
                        if (b < 0) {
                            break;
                        }
                        if (b >= 0x40 && b <= 0x7E) {
                            reader.read(30);
                            break;
                        }
                        if (b >= 0x20 && b <= 0x3F) {
                            reader.read(30);
                            continue;
                        }
                        break;
                    }
                    return -3; // ignored escape sequence (arrow keys, function keys, ...)
                }
                return 27; // a real Escape key press
            }
            return c;
        }

        @Override
        public void write(String text) {
            if (text != null && !closed.get()) {
                out.print(text);
            }
        }

        @Override
        public void flush() {
            if (!closed.get()) {
                out.flush();
            }
        }

        @Override
        public void emergencyRestore() {
            if (closed.compareAndSet(false, true)) {
                try {
                    out.print("\u001b[0m\u001b[?25h\u001b[?1049l");
                    out.flush();
                } catch (Throwable ignored) {
                    // terminal is already gone
                }
                try {
                    terminal.close();
                } catch (Throwable ignored) {
                    // best effort
                }
            }
        }

        @Override
        public void close() {
            emergencyRestore();
        }
    }

    // ------------------------------------------------------------------
    // JNA bindings for console detection and fullscreen key injection
    // ------------------------------------------------------------------

    private interface WinKernel32 extends Library {
        WinKernel32 INSTANCE = Native.load("kernel32", WinKernel32.class);

        Pointer GetStdHandle(int nStdHandle);

        int GetFileType(Pointer hFile);

        boolean GetConsoleMode(Pointer hConsoleHandle, IntByReference lpMode);
    }

    private interface WinUser32 extends Library {
        WinUser32 INSTANCE = Native.load("user32", WinUser32.class);

        void keybd_event(byte bVk, byte bScan, int dwFlags, Pointer dwExtraInfo);
    }
}
