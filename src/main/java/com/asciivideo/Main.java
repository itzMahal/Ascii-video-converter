package com.asciivideo;

import org.opencv.core.Core;

import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import java.awt.GraphicsEnvironment;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Locale;

/**
 * Application entry point.
 *
 * <p>Loads the OpenCV native libraries bundled in the Maven dependency, installs
 * the FlatLaf dark theme and opens the converter window. A video path can be passed
 * on the command line to open it immediately; {@code --hide-options} hides the
 * right-hand options sidebar so only the video viewer remains.</p>
 */
public final class Main {

    /** Parsed command-line options for the desktop app (package-private for tests). */
    record CliOptions(Path video, boolean showSidebar, boolean help, boolean resetSettings,
                      Path exportOutput, String format, boolean overwrite, String error) {
        CliOptions(Path video, boolean showSidebar, boolean help, String error) {
            this(video, showSidebar, help, false, null, null, false, error);
        }
    }

    private Main() {
    }

    public static void main(String[] args) {
        CliOptions cli = parseArgs(args);
        if (cli.error() != null) {
            System.err.println(cli.error());
            System.err.println();
            System.err.print(usage());
            System.exit(2);
            return;
        }
        if (cli.help()) {
            System.out.print(usage());
            return;
        }
        // Saved desktop settings are restored for every launch, including --hide-options.
        Settings initialSettings;
        if (cli.resetSettings()) {
            SettingsStore.deleteSaved();
            initialSettings = new Settings();
        } else {
            initialSettings = SettingsStore.load();
        }
        if (cli.exportOutput() != null) {
            // Headless CLI export: no window is opened; saved settings (or defaults after
            // --reset-settings) are used as the render settings snapshot.
            System.exit(runCliExport(cli, initialSettings));
            return;
        }
        if (GraphicsEnvironment.isHeadless()) {
            System.err.println("ASCII Video Converter needs a graphical desktop and cannot run headless.");
            return;
        }
        try {
            loadOpenCv();
        } catch (Throwable error) {
            error.printStackTrace();
            showFatal("OpenCV could not be loaded",
                    "The OpenCV native library could not be loaded, so videos cannot be decoded.\n\n"
                            + "Make sure you run the packaged jar (it bundles the native libraries) or that\n"
                            + "the OpenCV dependency was resolved correctly by Maven.\n\nDetails: "
                            + error);
            return;
        }

        SwingUtilities.invokeLater(() -> {
            try {
                MainWindow.installLookAndFeel();
                MainWindow window = new MainWindow(initialSettings, cli.showSidebar());
                window.setVisible(true);
                if (cli.video() != null) {
                    window.openVideo(cli.video());
                }
            } catch (Throwable error) {
                error.printStackTrace();
                showFatal("ASCII Video Converter failed to start",
                        "An unexpected error occurred while starting the application.\n\nDetails: " + error);
            }
        });
    }

    /**
     * Parses the desktop launcher arguments. Accepted forms:
     * {@code [--hide-options] [--video] <video>} and {@code --help}.
     * A bare first argument is still treated as the video path, as before.
     */
    static CliOptions parseArgs(String[] args) {
        // --help anywhere before "--" prints usage even if other options are malformed.
        boolean scanEnd = false;
        for (String raw : args) {
            String a = raw == null ? "" : raw;
            if (!scanEnd && a.equals("--")) {
                scanEnd = true;
            } else if (!scanEnd && (a.equalsIgnoreCase("-h") || a.equalsIgnoreCase("--help") || a.equals("/?"))) {
                return new CliOptions(null, true, true, null);
            }
        }
        Path video = null;
        boolean showSidebar = true;
        boolean help = false;
        boolean resetSettings = false;
        Path exportOutput = null;
        String format = null;
        boolean overwrite = false;
        boolean endOfOptions = false;
        for (int i = 0; i < args.length; i++) {
            String arg = args[i] == null ? "" : args[i];
            if (!endOfOptions && arg.equals("--")) {
                endOfOptions = true;
                continue;
            }
            if (!endOfOptions && arg.startsWith("-") && arg.length() > 1) {
                String key = arg.toLowerCase(Locale.ROOT);
                switch (key) {
                    case "-h", "--help", "/?" -> help = true;
                    case "--hide-options", "--no-options", "--hide-sidebar", "--no-sidebar",
                         "--hide-controls", "--no-controls", "--clean", "--minimal" -> showSidebar = false;
                    case "--reset-settings", "--clear-settings", "--reset-defaults" -> resetSettings = true;
                    case "--overwrite", "--force", "-y" -> overwrite = true;
                    case "--export", "--output", "-o" -> {
                        if (i + 1 >= args.length || args[i + 1] == null || args[i + 1].isBlank()) {
                            return new CliOptions(null, showSidebar, false,
                                    "Option " + arg + " needs an output file path (.mp4 or .gif).");
                        }
                        if (exportOutput != null) {
                            return new CliOptions(null, showSidebar, false,
                                    "Only one export output file can be given at a time.");
                        }
                        Path parsed = toPath(args[++i]);
                        if (parsed == null) {
                            return new CliOptions(null, showSidebar, false,
                                    "Invalid export path '" + args[i] + "'.");
                        }
                        exportOutput = parsed;
                    }
                    case "--format", "--export-format" -> {
                        if (i + 1 >= args.length || args[i + 1] == null || args[i + 1].isBlank()) {
                            return new CliOptions(null, showSidebar, false,
                                    "Option " + arg + " needs a format: mp4 or gif.");
                        }
                        String parsed = normalizeFormat(args[++i]);
                        if (parsed == null) {
                            return new CliOptions(null, showSidebar, false,
                                    "Unsupported export format '" + args[i] + "'. Use mp4 or gif.");
                        }
                        format = parsed;
                    }
                    case "--video", "--open" -> {
                        if (i + 1 >= args.length || args[i + 1] == null || args[i + 1].isBlank()) {
                            return new CliOptions(null, showSidebar, false,
                                    "Option " + arg + " needs a video path.");
                        }
                        if (video != null) {
                            return new CliOptions(null, showSidebar, false,
                                    "Only one video file can be opened at a time.");
                        }
                        Path parsed = toPath(args[++i]);
                        if (parsed == null) {
                            return new CliOptions(null, showSidebar, false,
                                    "Invalid video path '" + args[i] + "'.");
                        }
                        video = parsed;
                    }
                    default -> {
                        if (key.startsWith("--video=") || key.startsWith("--open=")) {
                            String value = arg.substring(arg.indexOf('=') + 1).trim();
                            if (value.isEmpty()) {
                                return new CliOptions(null, showSidebar, false,
                                        "Option " + arg.substring(0, arg.indexOf('=')) + " needs a video path.");
                            }
                            if (video != null) {
                                return new CliOptions(null, showSidebar, false,
                                        "Only one video file can be opened at a time.");
                            }
                            Path parsed = toPath(value);
                            if (parsed == null) {
                                return new CliOptions(null, showSidebar, false,
                                        "Invalid video path '" + value + "'.");
                            }
                            video = parsed;
                        } else if (key.startsWith("--export=") || key.startsWith("--output=")) {
                            String value = arg.substring(arg.indexOf('=') + 1).trim();
                            String option = arg.substring(0, arg.indexOf('='));
                            if (value.isEmpty()) {
                                return new CliOptions(null, showSidebar, false,
                                        "Option " + option + " needs an output file path (.mp4 or .gif).");
                            }
                            if (exportOutput != null) {
                                return new CliOptions(null, showSidebar, false,
                                        "Only one export output file can be given at a time.");
                            }
                            Path parsed = toPath(value);
                            if (parsed == null) {
                                return new CliOptions(null, showSidebar, false,
                                        "Invalid export path '" + value + "'.");
                            }
                            exportOutput = parsed;
                        } else if (key.startsWith("--format=") || key.startsWith("--export-format=")) {
                            String value = arg.substring(arg.indexOf('=') + 1).trim();
                            String option = arg.substring(0, arg.indexOf('='));
                            if (value.isEmpty()) {
                                return new CliOptions(null, showSidebar, false,
                                        "Option " + option + " needs a format: mp4 or gif.");
                            }
                            String parsed = normalizeFormat(value);
                            if (parsed == null) {
                                return new CliOptions(null, showSidebar, false,
                                        "Unsupported export format '" + value + "'. Use mp4 or gif.");
                            }
                            format = parsed;
                        } else {
                            return new CliOptions(null, showSidebar, false,
                                    "Unknown option '" + arg + "'. Run with --help to see the options.");
                        }
                    }
                }
                continue;
            }
            if (arg.isBlank()) {
                continue;
            }
            if (video != null) {
                return new CliOptions(null, showSidebar, false,
                        "Only one video file can be opened at a time.");
            }
            Path parsed = toPath(arg);
            if (parsed == null) {
                return new CliOptions(null, showSidebar, false,
                        "Invalid video path '" + arg + "'.");
            }
            video = parsed;
        }
        if (!help) {
            if (exportOutput != null && video == null) {
                return new CliOptions(null, showSidebar, false,
                        "Option --export needs an input video path (pass the video before or after --export).");
            }
            if (exportOutput == null && format != null) {
                return new CliOptions(null, showSidebar, false,
                        "Option --format can only be used together with --export.");
            }
            if (exportOutput == null && overwrite) {
                return new CliOptions(null, showSidebar, false,
                        "Option --overwrite can only be used together with --export.");
            }
        }
        return new CliOptions(video, showSidebar, help, resetSettings, exportOutput, format, overwrite, null);
    }

    private static String normalizeFormat(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim().toLowerCase(Locale.ROOT);
        return value.equals("mp4") || value.equals("gif") ? value : null;
    }

    private static Path toPath(String text) {
        try {
            return Path.of(text);
        } catch (java.nio.file.InvalidPathException ex) {
            return null;
        }
    }

    static String usage() {
        return """
                ASCII Video Converter - desktop app

                USAGE
                  java -jar ascii-video-converter.jar [options] [video]

                OPTIONS
                  --hide-options          hide the right-hand options sidebar; only the
                                          video viewer is shown (no header, no bottom
                                          player bar) (aliases: --no-options,
                                          --hide-sidebar, --no-sidebar, --hide-controls,
                                          --clean)
                  --reset-settings        ignore and delete saved settings, starting with
                                          the built-in defaults (aliases:
                                          --clear-settings, --reset-defaults)
                  --video PATH            video file to open immediately (a bare video
                                          path works too; alias: --open)
                  --export PATH           render the video to an ASCII MP4/GIF without
                                          opening the desktop window, using the saved
                                          settings (aliases: --output, -o; also
                                          --export=PATH). The format follows the output
                                          extension (.mp4 or .gif)
                  --format FMT            force export format: mp4 or gif (alias:
                                          --export-format; only with --export)
                  --overwrite             replace an existing export output file
                                          (aliases: --force, -y; only with --export)
                  -h, --help              show this help

                SAVED SETTINGS
                  Click "Save settings" in the sidebar or press Ctrl+S to store palette,
                  theme, resolution, character size, brightness, contrast, loop and intro
                  options. They are loaded automatically on every later launch, including
                  --hide-options, and are also used by --export.

                PLAYBACK CONTROLS (desktop window)
                  Space / click preview    play, pause, skip intro, replay
                  F11                      fullscreen (Esc / F11 exits)
                  Ctrl+S                   save settings
                  Ctrl+O / Ctrl+E          optional open / export dialogs

                EXAMPLES
                  java -jar ascii-video-converter.jar myvideo.mp4
                  java -jar ascii-video-converter.jar --hide-options myvideo.mp4
                  java -jar ascii-video-converter.jar --hide-options --video "C:\\clips\\clip.mp4"
                  java -jar ascii-video-converter.jar --export out.mp4 myvideo.mp4
                  java -jar ascii-video-converter.jar myvideo.mp4 --export out.gif --overwrite
                  java -jar ascii-video-converter.jar --reset-settings myvideo.mp4
                """;
    }

    /**
     * Runs the headless CLI export. The desktop window is not opened, so this works over
     * SSH/CI too. Uses the saved desktop settings (or defaults when --reset-settings was
     * given) as the render snapshot. Returns the process exit code.
     */
    static int runCliExport(CliOptions cli, Settings settings) {
        // Make sure AWT/font rendering never tries to connect to a display for export.
        System.setProperty("java.awt.headless", "true");
        Path input = cli.video().toAbsolutePath().normalize();
        if (!Files.isRegularFile(input)) {
            System.err.println("Input video not found: " + input);
            return 1;
        }
        Path output = cli.exportOutput().toAbsolutePath().normalize();
        String name = output.getFileName() != null ? output.getFileName().toString() : "";
        String lower = name.toLowerCase(Locale.ROOT);
        VideoPlayer.ExportFormat format;
        if (cli.format() != null) {
            format = cli.format().equals("gif") ? VideoPlayer.ExportFormat.GIF : VideoPlayer.ExportFormat.MP4;
            String expectedExt = "." + format.extension();
            if (!lower.endsWith(expectedExt)) {
                if (!name.contains(".")) {
                    name = name + expectedExt;
                    output = output.resolveSibling(name);
                } else {
                    System.err.println("Output file '" + name + "' does not match --format "
                            + cli.format() + " (expected " + expectedExt + ").");
                    return 2;
                }
            }
        } else if (lower.endsWith(".gif")) {
            format = VideoPlayer.ExportFormat.GIF;
        } else if (lower.endsWith(".mp4")) {
            format = VideoPlayer.ExportFormat.MP4;
        } else if (!name.contains(".")) {
            format = VideoPlayer.ExportFormat.MP4;
            name = name + ".mp4";
            output = output.resolveSibling(name);
        } else {
            System.err.println("Unsupported output extension for '" + name
                    + "'. Use .mp4 or .gif (or pass --format mp4|gif).");
            return 2;
        }
        if (output.equals(input)) {
            System.err.println("Refusing to export over the source video: " + input);
            return 2;
        }
        if (Files.isDirectory(output)) {
            System.err.println("Output path is a directory: " + output);
            return 2;
        }
        if (Files.exists(output) && !cli.overwrite()) {
            System.err.println("Output already exists: " + output);
            System.err.println("Pass --overwrite to replace it.");
            return 2;
        }
        try {
            if (output.getParent() != null) {
                Files.createDirectories(output.getParent());
            }
        } catch (IOException ex) {
            System.err.println("Could not create the output folder: " + ex.getMessage());
            return 1;
        }
        try {
            loadOpenCv();
        } catch (Throwable error) {
            System.err.println("OpenCV could not be loaded, so videos cannot be exported: " + error);
            return 1;
        }

        System.out.println("Exporting " + input.getFileName() + " -> " + output);
        System.out.println("Format: " + format.displayName()
                + " | columns=" + settings.columns()
                + " palette=" + settings.palette()
                + " theme=" + settings.theme()
                + " charHeight=" + settings.charHeight()
                + " brightness=" + settings.brightness()
                + " contrast=" + settings.contrast());
        final int[] lastPercent = {-1};
        final long startNanos = System.nanoTime();
        try {
            VideoPlayer.exportAnimation(input, output, format, settings, (rendered, total, message) -> {
                if (total > 0) {
                    int percent = (int) Math.min(100, Math.round(rendered * 100.0 / total));
                    if (percent != lastPercent[0]) {
                        lastPercent[0] = percent;
                        System.out.print("\r  " + message + " (" + percent + "%)");
                        System.out.flush();
                    }
                } else if (rendered == 1 || rendered % 30 == 0) {
                    System.out.print("\r  " + message);
                    System.out.flush();
                }
            }, () -> false);
            System.out.println();
            long size = Files.size(output);
            double seconds = (System.nanoTime() - startNanos) / 1_000_000_000.0;
            System.out.println("Export complete: " + output + " (" + format.displayName()
                    + ", " + formatFileSize(size) + ", "
                    + String.format(Locale.ROOT, "%.1f", seconds) + " s)");
            return 0;
        } catch (Exception ex) {
            System.out.println();
            String detail = ex.getMessage();
            if (detail == null || detail.isBlank()) {
                detail = ex.toString();
            }
            System.err.println("Export failed: " + detail);
            if (format == VideoPlayer.ExportFormat.MP4) {
                System.err.println("Tip: if MP4 encoding is unavailable on this system, export as an animated GIF (.gif) instead.");
            }
            return 1;
        }
    }

    private static String formatFileSize(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        double kb = bytes / 1024.0;
        if (kb < 1024) {
            return String.format(Locale.ROOT, "%.1f KB", kb);
        }
        double mb = kb / 1024.0;
        if (mb < 1024) {
            return String.format(Locale.ROOT, "%.1f MB", mb);
        }
        return String.format(Locale.ROOT, "%.2f GB", mb / 1024.0);
    }

    /**
     * Loads OpenCV. The openpnp artifact ships native binaries inside the jar;
     * {@code OpenCV.loadLocally()} extracts and loads the right one for this
     * platform. As a fallback (for example in IDEs or custom runtimes) we try the
     * regular system library path and, if needed, the bundled loader again.
     */
    static void loadOpenCv() {
        Throwable firstFailure = null;
        try {
            nu.pattern.OpenCV.loadLocally();
            return;
        } catch (Throwable error) {
            firstFailure = error;
        }
        try {
            System.loadLibrary(Core.NATIVE_LIBRARY_NAME);
            return;
        } catch (Throwable secondFailure) {
            firstFailure.addSuppressed(secondFailure);
            if (firstFailure instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (firstFailure instanceof Error err) {
                throw err;
            }
            throw new IllegalStateException("OpenCV native library could not be loaded", firstFailure);
        }
    }

    private static void showFatal(String title, String message) {
        try {
            if (!GraphicsEnvironment.isHeadless()) {
                if (UIManager.getLookAndFeel() == null || !"FlatLaf".equals(UIManager.getLookAndFeel().getName())) {
                    MainWindow.installLookAndFeel();
                }
                JOptionPane.showMessageDialog(null, wrap(message, 64), title, JOptionPane.ERROR_MESSAGE);
                return;
            }
        } catch (Throwable ignored) {
            // Fall through to stderr below.
        }
        System.err.println(title + ": " + message);
    }

    private static String wrap(String message, int width) {
        StringBuilder out = new StringBuilder("<html><body style='width:" + (width * 7) + "px'>");
        for (String line : Arrays.asList(message.split("\n", -1))) {
            out.append(escapeHtml(line)).append("<br>");
        }
        return out.append("</body></html>").toString();
    }

    private static String escapeHtml(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
