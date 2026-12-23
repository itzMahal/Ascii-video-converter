package com.asciivideo;

import com.formdev.flatlaf.FlatClientProperties;
import com.formdev.flatlaf.FlatDarkLaf;
import com.formdev.flatlaf.FlatLaf;

import javax.swing.AbstractAction;
import javax.swing.ActionMap;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.Icon;
import javax.swing.InputMap;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JRootPane;
import javax.swing.JScrollPane;
import javax.swing.JSlider;
import javax.swing.JTextArea;
import javax.swing.JToggleButton;
import javax.swing.JWindow;
import javax.swing.KeyStroke;
import javax.swing.ListCellRenderer;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.Timer;
import javax.swing.TransferHandler;
import javax.swing.UIManager;
import javax.swing.border.EmptyBorder;
import javax.swing.filechooser.FileNameExtensionFilter;

import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Desktop;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Frame;
import java.awt.GradientPaint;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GraphicsConfiguration;
import java.awt.GraphicsEnvironment;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.LinearGradientPaint;
import java.awt.Point;
import java.awt.RadialGradientPaint;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.datatransfer.DataFlavor;
import java.awt.event.ActionEvent;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseListener;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.geom.Arc2D;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * The application's main window: a clean header-less, transport-less live preview
 * card plus the optional settings sidebar, fullscreen viewer, drag &amp; drop and
 * the optional export workflow. Playback is controlled with Space or by clicking
 * the preview.
 *
 * <p>All Swing work happens on the event dispatch thread. Playback runs in
 * {@link VideoPlayer}; screenshot-worthy ASCII rendering is handled by
 * {@link ASCIIConverter} and export runs in a {@link SwingWorker} while a modal
 * progress dialog keeps the user informed.</p>
 */
public final class MainWindow extends JFrame implements VideoPlayer.Listener {

    // ------------------------------------------------------------------
    // Palette
    // ------------------------------------------------------------------

    private static final Color BG = new Color(0x0A0E13);
    private static final Color PANEL = new Color(0x0F151D);
    private static final Color CARD = new Color(0x121A24);
    private static final Color INSET = new Color(0x0C131B);
    private static final Color BORDER = new Color(0x1E2A38);
    private static final Color BORDER_SOFT = new Color(0x1A2532);
    private static final Color BORDER_LINE = new Color(0x1D2937);
    private static final Color BORDER_STRONG = new Color(0x28394C);
    private static final Color TEXT = new Color(0xE8EEF5);
    private static final Color TEXT_SOFT = new Color(0xBCC8D7);
    private static final Color MUTED = new Color(0x8D9BAD);
    private static final Color FAINT = new Color(0x687A8F);
    private static final Color ACCENT = new Color(0x3CE08C);
    private static final Color ACCENT_HOVER = new Color(0x63EFA6);
    private static final Color ACCENT_PRESSED = new Color(0x2BC777);
    private static final Color ACCENT_INK = new Color(0x04150C);
    private static final Color ACCENT_DIM = new Color(0x1E4634);

    private static final String[] VIDEO_EXTENSIONS = {
            "mp4", "avi", "mov", "mkv", "webm", "m4v", "wmv", "mpg", "mpeg"
    };

    // ------------------------------------------------------------------
    // Fonts
    // ------------------------------------------------------------------

    private static volatile String uiFamily;

    private static String resolveUiFamily() {
        String family = uiFamily;
        if (family == null) {
            String[] candidates = {
                    "Segoe UI Variable Text", "Segoe UI", "Inter", "SF Pro Text",
                    "Helvetica Neue", "Noto Sans", "DejaVu Sans", "Liberation Sans"
            };
            Set<String> installed = new HashSet<>();
            try {
                installed.addAll(Arrays.asList(GraphicsEnvironment.getLocalGraphicsEnvironment()
                        .getAvailableFontFamilyNames(Locale.ROOT)));
            } catch (Throwable ignored) {
                // Headless or restricted environments fall back to the logical font below.
            }
            String chosen = null;
            for (String candidate : candidates) {
                if (installed.contains(candidate)) {
                    chosen = candidate;
                    break;
                }
            }
            if (chosen == null) {
                chosen = Font.SANS_SERIF;
            }
            family = new Font(chosen, Font.PLAIN, 12).getFamily(Locale.ROOT);
            uiFamily = family;
        }
        return family;
    }

    static Font uiFont(int style, float size) {
        return new Font(resolveUiFamily(), style, 12).deriveFont(style, size);
    }

    static Font monoFont(int style, float size) {
        return ASCIIConverter.monospace(style, size);
    }

    // ------------------------------------------------------------------
    // Look and feel
    // ------------------------------------------------------------------

    /** Installs the FlatLaf dark theme and the application's custom UI defaults. */
    public static void installLookAndFeel() {
        FlatLaf.setGlobalExtraDefaults(Collections.singletonMap("@accentColor", "#3CE08C"));
        FlatDarkLaf.setup();

        // Let FlatLaf draw dark title bars on every platform/OS build instead of relying on
        // the native title bar, which Windows only darkens on recent releases.
        JFrame.setDefaultLookAndFeelDecorated(true);
        JDialog.setDefaultLookAndFeelDecorated(true);

        UIManager.put("defaultFont", uiFont(Font.PLAIN, 13f));

        UIManager.put("Component.arc", 12);
        UIManager.put("Button.arc", 12);
        UIManager.put("ToggleButton.arc", 12);
        UIManager.put("TextComponent.arc", 10);
        UIManager.put("CheckBox.arc", 8);
        UIManager.put("ProgressBar.arc", 10);
        UIManager.put("Component.focusWidth", 0);
        UIManager.put("Component.innerFocusWidth", 0);
        UIManager.put("Component.borderColor", BORDER_STRONG);
        UIManager.put("Component.disabledBorderColor", BORDER_SOFT);

        UIManager.put("Panel.background", BG);
        UIManager.put("Label.foreground", TEXT);
        UIManager.put("Label.disabledForeground", MUTED);

        UIManager.put("Button.background", new Color(0x121B25));
        UIManager.put("Button.foreground", TEXT);
        UIManager.put("Button.hoverBackground", new Color(0x1A2634));
        UIManager.put("Button.pressedBackground", new Color(0x0E151E));
        UIManager.put("Button.borderColor", new Color(0x243448));
        UIManager.put("Button.hoverBorderColor", new Color(0x30455C));
        UIManager.put("Button.disabledBackground", new Color(0x0E141B));
        UIManager.put("Button.disabledText", new Color(0x5A6B7E));
        UIManager.put("Button.focusedBorderColor", ACCENT);
        UIManager.put("Button.default.background", new Color(0x121B25));
        UIManager.put("Button.default.foreground", TEXT);
        UIManager.put("Button.default.borderColor", new Color(0x243448));

        UIManager.put("ComboBox.background", INSET);
        UIManager.put("ComboBox.foreground", TEXT);
        UIManager.put("ComboBox.buttonBackground", INSET);
        UIManager.put("ComboBox.buttonArrowColor", MUTED);
        UIManager.put("ComboBox.buttonHoverArrowColor", TEXT);
        UIManager.put("ComboBox.buttonSeparatorColor", new Color(0x1E2B3A));
        UIManager.put("ComboBox.borderColor", new Color(0x243448));
        UIManager.put("ComboBox.hoverBorderColor", new Color(0x30455C));
        UIManager.put("ComboBox.selectionBackground", new Color(0x1B2B3C));
        UIManager.put("ComboBox.selectionForeground", TEXT);
        UIManager.put("ComboBox.disabledBackground", INSET);
        UIManager.put("ComboBox.disabledForeground", FAINT);

        UIManager.put("Slider.trackValueColor", ACCENT);
        UIManager.put("Slider.trackColor", new Color(0x223042));
        UIManager.put("Slider.thumbColor", ACCENT);
        UIManager.put("Slider.hoverThumbColor", ACCENT_HOVER);
        UIManager.put("Slider.pressedThumbColor", ACCENT_PRESSED);
        UIManager.put("Slider.disabledTrackColor", new Color(0x1A2532));
        UIManager.put("Slider.disabledThumbColor", new Color(0x33465A));
        UIManager.put("Slider.trackWidth", 4);
        UIManager.put("Slider.focusWidth", 0);

        UIManager.put("ScrollBar.track", new Color(0x0A0E13));
        UIManager.put("ScrollBar.thumb", new Color(0x263749));
        UIManager.put("ScrollBar.hoverThumbColor", new Color(0x34495E));
        UIManager.put("ScrollBar.pressedThumbColor", new Color(0x3B5269));
        UIManager.put("ScrollBar.width", 10);
        UIManager.put("ScrollBar.showButtons", false);

        UIManager.put("ProgressBar.foreground", ACCENT);
        UIManager.put("ProgressBar.background", new Color(0x1B2837));

        UIManager.put("ToolTip.background", new Color(0x16212E));
        UIManager.put("ToolTip.foreground", TEXT);
        UIManager.put("ToolTip.borderColor", new Color(0x2A3B4F));

        UIManager.put("OptionPane.background", PANEL);
        UIManager.put("OptionPane.messageForeground", TEXT);
    }

    // ------------------------------------------------------------------
    // State
    // ------------------------------------------------------------------

    private final Settings settings;
    private final ASCIIConverter previewConverter = new ASCIIConverter();
    private final AsciiIntro intro = new AsciiIntro();
    private VideoPlayer player;

    private VideoProcessor.VideoInfo displayInfo;
    private ASCIIConverter.AsciiFrame currentFrame;
    private BufferedImage currentImage;
    private File lastDirectory;
    private boolean exporting;
    /** A fresh playback was requested and the intro waits for the first frame to analyse it. */
    private boolean pendingIntro;
    /** Playback is being held on its first frame (auto-play suppressed) until the intro runs. */
    private boolean introHold;
    /** The running intro owns a paused player that must resume when it finishes. */
    private boolean introPausedPlayback;
    /** Render-relevant settings of the current intro target, to skip needless rebuilds. */
    private Settings introRenderSettings;

    /** Whether the right-hand options sidebar is shown (CLI: --hide-options). */
    private final boolean showSidebar;
    private JPanel rootPanel;
    private JScrollPane sidebarScroll;
    private PreviewPanel previewPanel;
    private JFrame fullscreenFrame;
    private PreviewPanel fullscreenPanel;
    private JButton saveButton;
    private JButton resetButton;
    private JWindow toastWindow;
    private Timer toastTimer;
    private JSlider columnsSlider;
    private JSlider charHeightSlider;
    private JSlider brightnessSlider;
    private JSlider contrastSlider;
    private JLabel columnsValue;
    private JLabel charHeightValue;
    private JLabel brightnessValue;
    private JLabel contrastValue;
    private JComboBox<Settings.Palette> paletteCombo;
    private JComboBox<Settings.Theme> themeCombo;
    private ToggleSwitch loopSwitch;
    private ToggleSwitch introSwitch;
    private JSlider introDurationSlider;
    private JSlider introParticlesSlider;
    private JSlider introSpeedSlider;
    private JSlider introDensitySlider;
    private JSlider introCharSizeSlider;
    private JSlider introTransitionSlider;
    private JLabel introDurationValue;
    private JLabel introParticlesValue;
    private JLabel introSpeedValue;
    private JLabel introDensityValue;
    private JLabel introCharSizeValue;
    private JLabel introTransitionValue;

    // ------------------------------------------------------------------
    // Construction
    // ------------------------------------------------------------------

    public MainWindow() {
        this(new Settings(), true);
    }

    /**
     * @param showSidebar whether the right-hand options sidebar is shown; when false the
     *                    viewer card uses the full window width and the options panel is
     *                    not part of the layout
     */
    public MainWindow(boolean showSidebar) {
        this(new Settings(), showSidebar);
    }

    /**
     * @param initialSettings settings to start with (saved settings when launched through
     *                        {@link Main}); {@code null} means built-in defaults
     * @param showSidebar     whether the right-hand options sidebar is shown
     */
    public MainWindow(Settings initialSettings, boolean showSidebar) {
        super("Player");
        this.settings = initialSettings != null ? initialSettings : new Settings();
        this.showSidebar = showSidebar;
        previewConverter.applySettings(settings);
        settings.addListener(this::onSettingsChanged);

        buildUi();
        installShortcuts();
        installDropTargets(rootPanel);

        intro.setRepaintAction(this::repaintPreviews);
        intro.setOnFinished(this::onIntroFinished);
        applyIntroSettings();

        player = new VideoPlayer(this);
        // Push the startup/saved settings into the player before any video is opened;
        // otherwise it keeps its own default Settings until the user changes a control.
        player.updateSettings(settings);
        applyState(player.getState());

        setIconImages(createAppIcons());
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                shutdown();
            }
        });

        Rectangle usable = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
        if (showSidebar) {
            setMinimumSize(new Dimension(1180, 700));
            int width = Math.min(1380, Math.max(960, usable.width));
            int height = Math.min(840, Math.max(640, usable.height));
            setMinimumSize(new Dimension(Math.min(1180, width), Math.min(700, height)));
            setSize(width, height);
        } else {
            // Without the options sidebar the viewer can use the whole width and the
            // window no longer needs to be wide enough for the 346 px controls column.
            setMinimumSize(new Dimension(720, 540));
            int width = Math.min(1240, Math.max(760, usable.width));
            int height = Math.min(840, Math.max(600, usable.height));
            setMinimumSize(new Dimension(Math.min(720, width), Math.min(540, height)));
            setSize(width, height);
        }
        setLocationRelativeTo(null);
    }

    /** True when the right-hand options sidebar is part of the window. */
    public boolean isSidebarVisible() {
        return sidebarScroll != null && sidebarScroll.getParent() != null;
    }

    private void buildUi() {
        rootPanel = new JPanel(new BorderLayout(0, 0));
        rootPanel.setBackground(BG);
        rootPanel.setBorder(new EmptyBorder(14, 14, 14, 14));
        setContentPane(rootPanel);

        // No header/brand bar: the viewer card (and optional sidebar) fills the window.
        JPanel content = new JPanel(new BorderLayout(16, 0));
        content.setOpaque(false);
        rootPanel.add(content, BorderLayout.CENTER);

        content.add(buildViewerCard(), BorderLayout.CENTER);
        // Build the controls even when hidden so every listener and sync method keeps a
        // valid component; with --hide-options it is simply not added to the layout.
        sidebarScroll = buildSidebar();
        if (showSidebar) {
            content.add(sidebarScroll, BorderLayout.EAST);
        }
    }

    // ------------------------------------------------------------------
    // Viewer card
    // ------------------------------------------------------------------

    private JComponent buildViewerCard() {
        RoundedPanel card = new RoundedPanel(CARD, BORDER, 18);
        card.setLayout(new BorderLayout());
        card.setBorder(new EmptyBorder(1, 1, 1, 1));

        // No bottom transport/player bar: the preview fills the whole card.
        // Playback is controlled from the sidebar, Space / click on the preview,
        // F11 for fullscreen and the CLI.
        previewPanel = new PreviewPanel(false);
        previewPanel.setPreferredSize(new Dimension(760, 460));
        card.add(previewPanel, BorderLayout.CENTER);
        return card;
    }

    private static String primaryRoundStyle(int arc) {
        return "arc: " + arc + "; background: #3CE08C; foreground: #04150C;"
                + " hoverBackground: #63EFA6; pressedBackground: #2BC777;"
                + " borderColor: #3CE08C; hoverBorderColor: #63EFA6; pressedBorderColor: #2BC777;"
                + " focusedBorderColor: #3CE08C; disabledBorderColor: #1C3A2C;"
                + " disabledBackground: #1C3A2C; disabledText: #6B8A7A;"
                + " margin: 0,0,0,0; minimumWidth: 0;";
    }

    private static String secondaryRoundStyle(int arc) {
        return "arc: " + arc + "; background: #131C27; foreground: #E8EEF5;"
                + " hoverBackground: #1D2A39; pressedBackground: #0E151E;"
                + " borderColor: #243448; hoverBorderColor: #33495F; pressedBorderColor: #33495F;"
                + " focusedBorderColor: #3CE08C; disabledBorderColor: #1A2532;"
                + " disabledBackground: #0F161F; disabledText: #5A6B7E;"
                + " margin: 0,0,0,0; minimumWidth: 0;";
    }

    // ------------------------------------------------------------------
    // Sidebar
    // ------------------------------------------------------------------

    private JScrollPane buildSidebar() {
        RoundedPanel card = new RoundedPanel(CARD, BORDER, 18);
        card.setLayout(new BoxLayout(card, BoxLayout.Y_AXIS));
        card.setBorder(new EmptyBorder(18, 18, 18, 18));

        JLabel heading = new JLabel("Controls");
        heading.setFont(uiFont(Font.BOLD, 15f));
        heading.setForeground(TEXT);
        heading.setAlignmentX(Component.LEFT_ALIGNMENT);
        card.add(heading);
        card.add(Box.createVerticalStrut(12));

        columnsSlider = createSlider(Settings.MIN_COLUMNS, Settings.MAX_COLUMNS, settings.columns());
        columnsValue = valueLabel(settings.columns() + " cols");
        columnsSlider.addChangeListener(e -> settings.setColumns(columnsSlider.getValue()));
        card.add(sliderControl("Resolution", columnsValue, columnsSlider));
        card.add(Box.createVerticalStrut(9));

        charHeightSlider = createSlider(Settings.MIN_CHAR_HEIGHT, Settings.MAX_CHAR_HEIGHT, settings.charHeight());
        charHeightValue = valueLabel(settings.charHeight() + " px");
        charHeightSlider.addChangeListener(e -> settings.setCharHeight(charHeightSlider.getValue()));
        card.add(sliderControl("Character size", charHeightValue, charHeightSlider));
        card.add(Box.createVerticalStrut(12));

        paletteCombo = new JComboBox<>(Settings.Palette.values());
        styleCombo(paletteCombo);
        paletteCombo.setRenderer(new PaletteRenderer());
        paletteCombo.setSelectedItem(settings.palette());
        paletteCombo.addActionListener(e -> {
            Object selected = paletteCombo.getSelectedItem();
            if (selected instanceof Settings.Palette palette) {
                settings.setPalette(palette);
            }
        });
        card.add(comboRow("Palette", paletteCombo));
        card.add(Box.createVerticalStrut(8));

        themeCombo = new JComboBox<>(Settings.Theme.values());
        styleCombo(themeCombo);
        themeCombo.setRenderer(new ThemeRenderer());
        themeCombo.setSelectedItem(settings.theme());
        themeCombo.addActionListener(e -> {
            Object selected = themeCombo.getSelectedItem();
            if (selected instanceof Settings.Theme theme) {
                settings.setTheme(theme);
            }
        });
        card.add(comboRow("Color theme", themeCombo));
        card.add(Box.createVerticalStrut(14));

        card.add(horizontalLine());
        card.add(Box.createVerticalStrut(12));

        brightnessSlider = createSlider(Settings.MIN_BRIGHTNESS, Settings.MAX_BRIGHTNESS, settings.brightness());
        brightnessValue = valueLabel(formatSigned(settings.brightness()));
        brightnessSlider.addChangeListener(e -> settings.setBrightness(brightnessSlider.getValue()));
        card.add(sliderControl("Brightness", brightnessValue, brightnessSlider));
        card.add(Box.createVerticalStrut(9));

        contrastSlider = createSlider(Settings.MIN_CONTRAST, Settings.MAX_CONTRAST, settings.contrast());
        contrastValue = valueLabel(settings.contrast() + "%");
        contrastSlider.addChangeListener(e -> settings.setContrast(contrastSlider.getValue()));
        card.add(sliderControl("Contrast", contrastValue, contrastSlider));
        card.add(Box.createVerticalStrut(10));

        resetButton = createButton("Reset adjustments", Glyph.Kind.RESET, false);
        resetButton.setFont(uiFont(Font.BOLD, 12.5f));
        resetButton.setPreferredSize(new Dimension(180, 34));
        resetButton.setMaximumSize(new Dimension(Integer.MAX_VALUE, 34));
        resetButton.setAlignmentX(Component.LEFT_ALIGNMENT);
        resetButton.setEnabled(settings.brightness() != Settings.DEFAULT_BRIGHTNESS
                || settings.contrast() != Settings.DEFAULT_CONTRAST);
        resetButton.setToolTipText("Restore default brightness and contrast");
        resetButton.addActionListener(e -> settings.resetImageAdjustments());
        card.add(resetButton);
        card.add(Box.createVerticalStrut(8));

        saveButton = createButton("Save settings", Glyph.Kind.SAVE, false);
        saveButton.setFont(uiFont(Font.BOLD, 12.5f));
        saveButton.setPreferredSize(new Dimension(180, 34));
        saveButton.setMaximumSize(new Dimension(Integer.MAX_VALUE, 34));
        saveButton.setAlignmentX(Component.LEFT_ALIGNMENT);
        saveButton.setToolTipText("Save all current settings for future launches (Ctrl+S)");
        saveButton.addActionListener(e -> saveSettings());
        card.add(saveButton);
        card.add(Box.createVerticalStrut(14));

        card.add(horizontalLine());
        card.add(Box.createVerticalStrut(12));

        loopSwitch = new ToggleSwitch(settings.loop(), value -> settings.setLoop(value));
        card.add(loopRow());
        card.add(Box.createVerticalStrut(14));

        card.add(horizontalLine());
        card.add(Box.createVerticalStrut(12));

        introSwitch = new ToggleSwitch(settings.introEnabled(), value -> settings.setIntroEnabled(value));
        card.add(introRow());
        card.add(Box.createVerticalStrut(10));

        introDurationSlider = createSlider(Settings.MIN_INTRO_DURATION_MS,
                Settings.MAX_INTRO_DURATION_MS, settings.introDurationMs());
        introDurationValue = valueLabel(formatIntroDuration(settings.introDurationMs()));
        introDurationSlider.addChangeListener(e -> settings.setIntroDurationMs(introDurationSlider.getValue()));
        card.add(sliderControl("Intro length", introDurationValue, introDurationSlider));
        card.add(Box.createVerticalStrut(8));

        introParticlesSlider = createSlider(Settings.MIN_INTRO_PARTICLES,
                Settings.MAX_INTRO_PARTICLES, settings.introParticles());
        introParticlesValue = valueLabel(Integer.toString(settings.introParticles()));
        introParticlesSlider.addChangeListener(e -> settings.setIntroParticles(introParticlesSlider.getValue()));
        card.add(sliderControl("Characters", introParticlesValue, introParticlesSlider));
        card.add(Box.createVerticalStrut(8));

        introSpeedSlider = createSlider(Settings.MIN_INTRO_SPEED, Settings.MAX_INTRO_SPEED, settings.introSpeed());
        introSpeedValue = valueLabel(settings.introSpeed() + "%");
        introSpeedSlider.addChangeListener(e -> settings.setIntroSpeed(introSpeedSlider.getValue()));
        card.add(sliderControl("Intro speed", introSpeedValue, introSpeedSlider));
        card.add(Box.createVerticalStrut(8));

        introDensitySlider = createSlider(Settings.MIN_INTRO_DENSITY,
                Settings.MAX_INTRO_DENSITY, settings.introDensity());
        introDensityValue = valueLabel(settings.introDensity() + "%");
        introDensitySlider.addChangeListener(e -> settings.setIntroDensity(introDensitySlider.getValue()));
        card.add(sliderControl("Intro density", introDensityValue, introDensitySlider));
        card.add(Box.createVerticalStrut(8));

        introCharSizeSlider = createSlider(Settings.MIN_INTRO_CHAR_SIZE,
                Settings.MAX_INTRO_CHAR_SIZE, settings.introCharSize());
        introCharSizeValue = valueLabel(settings.introCharSize() + "%");
        introCharSizeSlider.addChangeListener(e -> settings.setIntroCharSize(introCharSizeSlider.getValue()));
        card.add(sliderControl("Glyph size", introCharSizeValue, introCharSizeSlider));
        card.add(Box.createVerticalStrut(8));

        introTransitionSlider = createSlider(Settings.MIN_INTRO_TRANSITION,
                Settings.MAX_INTRO_TRANSITION, settings.introTransition());
        introTransitionValue = valueLabel(settings.introTransition() + "%");
        introTransitionSlider.addChangeListener(e -> settings.setIntroTransition(introTransitionSlider.getValue()));
        card.add(sliderControl("Transition smoothness", introTransitionValue, introTransitionSlider));
        card.add(Box.createVerticalStrut(14));

        card.add(buildTipBox());
        card.add(Box.createVerticalGlue());

        JScrollPane scroll = new JScrollPane(card);
        scroll.setBorder(null);
        scroll.setOpaque(false);
        scroll.getViewport().setOpaque(false);
        scroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.setVerticalScrollBarPolicy(JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED);
        scroll.getVerticalScrollBar().setUnitIncrement(18);
        scroll.setPreferredSize(new Dimension(346, 0));
        scroll.setMaximumSize(new Dimension(346, Integer.MAX_VALUE));
        scroll.getVerticalScrollBar().setOpaque(false);
        return scroll;
    }

    private JSlider createSlider(int min, int max, int value) {
        JSlider slider = new JSlider(min, max, value);
        slider.setOpaque(false);
        slider.setPaintTicks(false);
        slider.setPaintLabels(false);
        slider.setPaintTrack(true);
        slider.setFocusable(false);
        slider.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        slider.setPreferredSize(new Dimension(200, 28));
        return slider;
    }

    private JLabel valueLabel(String text) {
        JLabel label = new JLabel(text);
        label.setFont(monoFont(Font.BOLD, 12f));
        label.setForeground(ACCENT);
        label.setHorizontalAlignment(JLabel.RIGHT);
        return label;
    }

    private JPanel sliderControl(String title, JLabel value, JSlider slider) {
        JPanel panel = new JPanel(new BorderLayout(0, 3));
        panel.setOpaque(false);
        panel.setAlignmentX(Component.LEFT_ALIGNMENT);

        JPanel header = new JPanel(new BorderLayout(8, 0));
        header.setOpaque(false);
        JLabel name = new JLabel(title);
        name.setFont(uiFont(Font.PLAIN, 13f));
        name.setForeground(TEXT_SOFT);
        header.add(name, BorderLayout.WEST);
        header.add(value, BorderLayout.EAST);
        panel.add(header, BorderLayout.NORTH);
        panel.add(slider, BorderLayout.CENTER);

        int height = panel.getPreferredSize().height;
        panel.setMaximumSize(new Dimension(Integer.MAX_VALUE, height));
        return panel;
    }

    private void styleCombo(JComboBox<?> combo) {
        combo.setFont(uiFont(Font.PLAIN, 13f));
        combo.setForeground(TEXT);
        combo.setFocusable(false);
        combo.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        combo.setPreferredSize(new Dimension(188, 36));
        combo.setMaximumRowCount(6);
    }

    private JPanel comboRow(String title, JComboBox<?> combo) {
        JPanel row = new JPanel(new BorderLayout(10, 0));
        row.setOpaque(false);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        JLabel label = new JLabel(title);
        label.setFont(uiFont(Font.PLAIN, 13f));
        label.setForeground(TEXT_SOFT);
        row.add(label, BorderLayout.WEST);
        row.add(combo, BorderLayout.EAST);
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 36));
        return row;
    }

    private JComponent horizontalLine() {
        JPanel line = new JPanel();
        line.setBackground(BORDER_LINE);
        line.setPreferredSize(new Dimension(10, 1));
        line.setMaximumSize(new Dimension(Integer.MAX_VALUE, 1));
        line.setMinimumSize(new Dimension(10, 1));
        line.setAlignmentX(Component.LEFT_ALIGNMENT);
        return line;
    }

    private JPanel loopRow() {
        JPanel row = new JPanel(new BorderLayout(10, 0));
        row.setOpaque(false);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);

        JPanel texts = new JPanel();
        texts.setOpaque(false);
        texts.setLayout(new BoxLayout(texts, BoxLayout.Y_AXIS));
        JLabel title = new JLabel("Loop playback");
        title.setFont(uiFont(Font.BOLD, 13f));
        title.setForeground(TEXT);
        JLabel subtitle = new JLabel("Restart automatically at the end");
        subtitle.setFont(uiFont(Font.PLAIN, 12f));
        subtitle.setForeground(MUTED);
        texts.add(title);
        texts.add(Box.createVerticalStrut(2));
        texts.add(subtitle);

        JPanel switchHolder = new JPanel(new GridBagLayout());
        switchHolder.setOpaque(false);
        switchHolder.add(loopSwitch);
        row.add(texts, BorderLayout.CENTER);
        row.add(switchHolder, BorderLayout.EAST);
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 42));
        return row;
    }

    private JPanel introRow() {
        JPanel row = new JPanel(new BorderLayout(10, 0));
        row.setOpaque(false);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);

        JPanel texts = new JPanel();
        texts.setOpaque(false);
        texts.setLayout(new BoxLayout(texts, BoxLayout.Y_AXIS));
        JLabel title = new JLabel("ASCII intro");
        title.setFont(uiFont(Font.BOLD, 13f));
        title.setForeground(TEXT);
        JLabel subtitle = new JLabel("Character cloud before playback");
        subtitle.setFont(uiFont(Font.PLAIN, 12f));
        subtitle.setForeground(MUTED);
        texts.add(title);
        texts.add(Box.createVerticalStrut(2));
        texts.add(subtitle);

        JPanel switchHolder = new JPanel(new GridBagLayout());
        switchHolder.setOpaque(false);
        switchHolder.add(introSwitch);
        row.add(texts, BorderLayout.CENTER);
        row.add(switchHolder, BorderLayout.EAST);
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 42));
        return row;
    }

    private JPanel buildTipBox() {
        RoundedPanel tip = new RoundedPanel(new Color(0x0D1722), new Color(0x1B2C3D), 12);
        tip.setLayout(new BoxLayout(tip, BoxLayout.Y_AXIS));
        tip.setBorder(new EmptyBorder(10, 12, 10, 12));
        tip.setAlignmentX(Component.LEFT_ALIGNMENT);

        JLabel heading = new JLabel("QUICK KEYS");
        heading.setFont(monoFont(Font.BOLD, 10f));
        heading.setForeground(FAINT);
        heading.setAlignmentX(Component.LEFT_ALIGNMENT);
        tip.add(heading);
        tip.add(Box.createVerticalStrut(7));
        tip.add(tipRow("Space", "Play / pause"));
        tip.add(Box.createVerticalStrut(4));
        tip.add(tipRow("F11", "Fullscreen"));
        tip.add(Box.createVerticalStrut(4));
        tip.add(tipRow("Ctrl+S", "Save settings"));

        tip.setMaximumSize(new Dimension(Integer.MAX_VALUE, tip.getPreferredSize().height));
        return tip;
    }

    private JPanel tipRow(String key, String description) {
        JPanel row = new JPanel(new BorderLayout(8, 0));
        row.setOpaque(false);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);

        JLabel keyLabel = new JLabel(key);
        keyLabel.setFont(monoFont(Font.BOLD, 11f));
        keyLabel.setForeground(ACCENT);
        keyLabel.setPreferredSize(new Dimension(50, 16));

        JLabel descLabel = new JLabel(description);
        descLabel.setFont(uiFont(Font.PLAIN, 12f));
        descLabel.setForeground(MUTED);

        row.add(keyLabel, BorderLayout.WEST);
        row.add(descLabel, BorderLayout.CENTER);
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 18));
        return row;
    }

    // ------------------------------------------------------------------
    // Buttons, shortcuts, drag & drop
    // ------------------------------------------------------------------

    private static JButton createButton(String text, Glyph.Kind icon, boolean primary) {
        JButton button = new JButton(text, icon != null ? new Glyph(icon, 16) : null);
        button.setFont(uiFont(Font.BOLD, 13f));
        button.setFocusable(false);
        button.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        button.setIconTextGap(8);
        if (primary) {
            button.putClientProperty(FlatClientProperties.STYLE, primaryRoundStyle(12));
        }
        return button;
    }

    private void installShortcuts() {
        JRootPane root = getRootPane();
        InputMap inputMap = root.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW);
        ActionMap actionMap = root.getActionMap();

        bindKey(inputMap, actionMap, KeyStroke.getKeyStroke(KeyEvent.VK_SPACE, 0),
                "togglePlayback", e -> togglePlayback());
        bindKey(inputMap, actionMap, KeyStroke.getKeyStroke(KeyEvent.VK_F11, 0),
                "toggleFullscreen", e -> toggleFullscreen());
        bindKey(inputMap, actionMap, KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
                "exitFullscreen", e -> {
                    if (fullscreenFrame != null) {
                        exitFullscreen();
                    }
                });
        bindKey(inputMap, actionMap, KeyStroke.getKeyStroke(KeyEvent.VK_O, InputEvent.CTRL_DOWN_MASK),
                "openVideo", e -> chooseAndOpenVideo());
        bindKey(inputMap, actionMap, KeyStroke.getKeyStroke(KeyEvent.VK_E, InputEvent.CTRL_DOWN_MASK),
                "exportAnimation", e -> startExportWorkflow());
        bindKey(inputMap, actionMap, KeyStroke.getKeyStroke(KeyEvent.VK_S, InputEvent.CTRL_DOWN_MASK),
                "saveSettings", e -> saveSettings());
    }

    private static void bindKey(InputMap inputMap, ActionMap actionMap, KeyStroke keyStroke,
                                String name, Consumer<ActionEvent> handler) {
        inputMap.put(keyStroke, name);
        actionMap.put(name, new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                handler.accept(e);
            }
        });
    }

    private final TransferHandler dropHandler = new TransferHandler() {
        @Override
        public boolean canImport(TransferSupport support) {
            return !exporting && support.isDataFlavorSupported(DataFlavor.javaFileListFlavor);
        }

        @Override
        public boolean importData(TransferSupport support) {
            if (!canImport(support)) {
                return false;
            }
            try {
                Object data = support.getTransferable().getTransferData(DataFlavor.javaFileListFlavor);
                if (data instanceof List<?> files) {
                    for (Object item : files) {
                        if (item instanceof File file) {
                            openVideo(file.toPath());
                            return true;
                        }
                    }
                }
            } catch (Exception ex) {
                showError("Could not open the dropped file", String.valueOf(ex.getMessage()));
            }
            return false;
        }
    };

    private void installDropTargets(Component component) {
        if (component instanceof JComponent jc) {
            jc.setTransferHandler(dropHandler);
        }
        if (component instanceof java.awt.Container container) {
            for (Component child : container.getComponents()) {
                installDropTargets(child);
            }
        }
    }

    private static List<BufferedImage> createAppIcons() {
        int[] sizes = {16, 24, 32, 48, 64, 128, 256};
        List<BufferedImage> icons = new ArrayList<>();
        for (int size : sizes) {
            BufferedImage image = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = image.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);

            double arc = size * 0.46;
            RoundRectangle2D plate = new RoundRectangle2D.Double(0.5, 0.5, size - 1.0, size - 1.0, arc, arc);
            g.setColor(new Color(0x0E1720));
            g.fill(plate);
            g.setColor(new Color(0x243448));
            g.setStroke(new BasicStroke(Math.max(1f, size * 0.035f)));
            g.draw(plate);

            g.setColor(ACCENT);
            g.setStroke(new BasicStroke(Math.max(1.4f, size * 0.075f),
                    BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            Path2D chevron = new Path2D.Float();
            chevron.moveTo(size * 0.20, size * 0.31);
            chevron.lineTo(size * 0.45, size * 0.50);
            chevron.lineTo(size * 0.20, size * 0.69);
            g.draw(chevron);
            Path2D underscore = new Path2D.Float();
            underscore.moveTo(size * 0.53, size * 0.69);
            underscore.lineTo(size * 0.80, size * 0.69);
            g.draw(underscore);
            g.dispose();
            icons.add(image);
        }
        return icons;
    }

    // ------------------------------------------------------------------
    // Opening videos
    // ------------------------------------------------------------------

    private void chooseAndOpenVideo() {
        if (exporting) {
            return;
        }
        JFileChooser chooser = new JFileChooser(lastDirectory != null ? lastDirectory : new File("."));
        chooser.setDialogTitle("Choose a video to convert");
        FileNameExtensionFilter videoFilter = new FileNameExtensionFilter(
                "Video files (MP4, AVI, MOV, MKV, WEBM, M4V, WMV, MPG)", VIDEO_EXTENSIONS);
        chooser.addChoosableFileFilter(videoFilter);
        chooser.setFileFilter(videoFilter);
        chooser.setAcceptAllFileFilterUsed(true);
        int result = chooser.showOpenDialog(activeWindow());
        if (result == JFileChooser.APPROVE_OPTION && chooser.getSelectedFile() != null) {
            File selected = chooser.getSelectedFile();
            lastDirectory = selected.getParentFile();
            openVideo(selected.toPath());
        }
    }

    /** Opens a video file, replacing any video that is currently loaded. */
    public void openVideo(Path file) {
        if (file == null || exporting) {
            return;
        }
        if (fullscreenFrame != null) {
            exitFullscreen();
        }
        Path normalized = file.toAbsolutePath().normalize();
        if (!Files.exists(normalized)) {
            showError("Video not found", "The video file does not exist:\n\n" + normalized);
            return;
        }
        if (Files.isDirectory(normalized)) {
            showError("Not a video file", "Please choose a video file, not a folder:\n\n" + normalized);
            return;
        }
        if (normalized.getParent() != null) {
            lastDirectory = normalized.getParent().toFile();
        }
        String name = normalized.getFileName() != null ? normalized.getFileName().toString() : normalized.toString();
        displayInfo = null;
        currentFrame = null;
        currentImage = null;
        cancelIntro();
        // Direct open: no loading screen or "Opening…" title. The previous picture (or the
        // pure black empty canvas) stays until the first decoded frame arrives, then the intro or
        // playback starts immediately.
        setTitle(name);
        // With the intro enabled the player opens the file on its first frame and waits
        // there: the intro analyses that exact frame, assembles into it, then resumes playback.
        boolean withIntro = settings.introEnabled();
        pendingIntro = withIntro;
        introHold = withIntro;
        if (player != null) {
            player.loadVideo(normalized, !withIntro);
        }
    }

    // ------------------------------------------------------------------
    // Animated character intro
    // ------------------------------------------------------------------

    /** Copies the configurable intro parameters into the animation engine. */
    private void applyIntroSettings() {
        AsciiIntro.Config config = intro.config();
        config.enabled = settings.introEnabled();
        config.durationMs = settings.introDurationMs();
        config.particleCount = settings.introParticles();
        config.speed = settings.introSpeed() / 100.0;
        config.density = settings.introDensity() / 100.0;
        config.charSize = settings.introCharSize() / 100.0;
        config.transition = settings.introTransition() / 100.0;
    }

    /**
     * Starts the intro for the analysed first frame of the video. The player is already
     * frozen on that frame (state PAUSED); the intro's finish callback resumes it.
     */
    private void startIntro(ASCIIConverter.AsciiFrame frame, BufferedImage image) {
        AsciiIntro.Reveal reveal = AsciiIntro.revealFrom(frame, image, previewConverter.cellLayout(), settings);
        if (reveal == null) {
            if (player != null && player.getState() == VideoPlayer.State.PAUSED) {
                player.play();
            }
            return;
        }
        introHold = false;
        introPausedPlayback = true;
        if (player != null && player.getState() == VideoPlayer.State.PLAYING) {
            player.pause();
        }
        introRenderSettings = settings.copy();
        intro.start(reveal);
        if (!intro.isRunning()) {
            // The engine declined to run (disabled): let playback continue immediately.
            onIntroFinished();
            return;
        }
        repaintPreviews();
    }

    /** Drops the intro and any pending start without resuming playback (stop, error, new file). */
    private void cancelIntro() {
        boolean wasRunning = intro.isRunning();
        intro.stop();
        pendingIntro = false;
        introHold = false;
        introPausedPlayback = false;
        introRenderSettings = null;
        if (wasRunning) {
            repaintPreviews();
        }
    }

    /** Called on the EDT when the intro has assembled into the first frame. */
    private void onIntroFinished() {
        boolean resume = introPausedPlayback;
        introPausedPlayback = false;
        introRenderSettings = null;
        repaintPreviews();
        if (resume && !exporting && player != null && player.getState() == VideoPlayer.State.PAUSED) {
            player.play();
        }
    }

    /** True when a setting that changes the rendered ASCII target differs from the intro's. */
    private boolean introTargetOutdated() {
        Settings then = introRenderSettings;
        if (then == null) {
            return true;
        }
        return then.palette() != settings.palette()
                || then.theme() != settings.theme()
                || then.columns() != settings.columns()
                || then.charHeight() != settings.charHeight()
                || then.brightness() != settings.brightness()
                || then.contrast() != settings.contrast();
    }

    private void repaintPreviews() {
        if (previewPanel != null) {
            previewPanel.repaint();
        }
        if (fullscreenPanel != null) {
            fullscreenPanel.repaint();
        }
    }

    // ------------------------------------------------------------------
    // Settings
    // ------------------------------------------------------------------

    private void onSettingsChanged(Settings s) {
        if (columnsValue == null) {
            return; // UI is still being constructed
        }
        columnsValue.setText(s.columns() + " cols");
        charHeightValue.setText(s.charHeight() + " px");
        brightnessValue.setText(formatSigned(s.brightness()));
        contrastValue.setText(s.contrast() + "%");
        setSliderSilently(columnsSlider, s.columns());
        setSliderSilently(charHeightSlider, s.charHeight());
        setSliderSilently(brightnessSlider, s.brightness());
        setSliderSilently(contrastSlider, s.contrast());
        if (!Objects.equals(paletteCombo.getSelectedItem(), s.palette())) {
            paletteCombo.setSelectedItem(s.palette());
        }
        if (!Objects.equals(themeCombo.getSelectedItem(), s.theme())) {
            themeCombo.setSelectedItem(s.theme());
        }
        loopSwitch.setSelected(s.loop());
        introSwitch.setSelected(s.introEnabled());
        introDurationValue.setText(formatIntroDuration(s.introDurationMs()));
        introParticlesValue.setText(Integer.toString(s.introParticles()));
        introSpeedValue.setText(s.introSpeed() + "%");
        introDensityValue.setText(s.introDensity() + "%");
        introCharSizeValue.setText(s.introCharSize() + "%");
        introTransitionValue.setText(s.introTransition() + "%");
        setSliderSilently(introDurationSlider, s.introDurationMs());
        setSliderSilently(introParticlesSlider, s.introParticles());
        setSliderSilently(introSpeedSlider, s.introSpeed());
        setSliderSilently(introDensitySlider, s.introDensity());
        setSliderSilently(introCharSizeSlider, s.introCharSize());
        setSliderSilently(introTransitionSlider, s.introTransition());
        if (!s.introEnabled()) {
            pendingIntro = false; // a held first frame will simply start playing in onFrame
            if (intro.isRunning()) {
                boolean resume = introPausedPlayback;
                intro.stop();
                introPausedPlayback = false;
                introHold = false;
                introRenderSettings = null;
                repaintPreviews();
                if (resume && !exporting && player != null && player.getState() == VideoPlayer.State.PAUSED) {
                    player.play();
                }
            }
        }
        applyIntroSettings();
        resetButton.setEnabled(s.brightness() != Settings.DEFAULT_BRIGHTNESS
                || s.contrast() != Settings.DEFAULT_CONTRAST);

        previewConverter.applySettings(s);
        // Let the player re-convert the last decoded source frame and publish it: it owns the
        // frame indices, so the re-render always matches the new ramp, resolution and theme.
        if (player != null) {
            player.updateSettings(s);
        }
    }

    private static void setSliderSilently(JSlider slider, int value) {
        if (slider.getValue() != value) {
            slider.setValue(value);
        }
    }

    private static String formatSigned(int value) {
        return value > 0 ? "+" + value : Integer.toString(value);
    }

    private static String formatIntroDuration(int millis) {
        return String.format(Locale.ROOT, "%.1f s", millis / 1000.0);
    }

    // ------------------------------------------------------------------
    // VideoPlayer.Listener + state presentation
    // ------------------------------------------------------------------

    private void togglePlayback() {
        if (player == null || exporting) {
            return;
        }
        if (intro.isRunning()) {
            // A click or Space skips the intro; finishing resumes the frozen video.
            intro.finishNow();
            return;
        }
        VideoPlayer.State state = player.getState();
        if (state == VideoPlayer.State.PLAYING || state == VideoPlayer.State.PAUSED
                || state == VideoPlayer.State.STOPPED || state == VideoPlayer.State.FINISHED) {
            if (state == VideoPlayer.State.STOPPED || state == VideoPlayer.State.FINISHED) {
                if (settings.introEnabled()) {
                    // Replay from the start: decode frame 0, freeze there and assemble into it.
                    cancelIntro();
                    pendingIntro = true;
                    introHold = true;
                    player.playAndHoldFirstFrame();
                    return;
                }
                player.togglePlayPause();
                return;
            }
            if (pendingIntro) {
                // The play command arrived before the held first frame started the intro.
                pendingIntro = false;
                introHold = false;
            }
            player.togglePlayPause();
        }
    }

    @Override
    public void onStateChanged(VideoPlayer.State state) {
        applyState(state);
    }

    private void applyState(VideoPlayer.State state) {
        if (state == null || previewPanel == null) {
            return;
        }
        switch (state) {
            case EMPTY -> {
                displayInfo = null;
                currentFrame = null;
                currentImage = null;
                setView(ViewAction.EMPTY, "");
                setTitle("Player");
            }
            case LOADING -> {
                // Direct open: keep the current picture (or empty state) with no loading
                // spinner or "Opening video…" text; the first frame replaces it directly.
            }
            case PLAYING, PAUSED, FINISHED -> {
                // The preview itself is the only visual state; no transport bar to update.
            }
            case STOPPED -> {
                currentFrame = null;
                currentImage = null;
                setView(ViewAction.STOPPED, displayInfo != null ? displayInfo.fileName() : "");
            }
            default -> {
                // All states are covered above.
            }
        }
    }

    @Override
    public void onVideoLoaded(VideoProcessor.VideoInfo info) {
        displayInfo = info;
        setTitle(info.fileName());
    }

    @Override
    public void onFrame(ASCIIConverter.AsciiFrame frame) {
        if (frame == null) {
            return;
        }
        currentFrame = frame;
        BufferedImage image = previewConverter.render(frame);
        if (image == null) {
            return;
        }
        if (pendingIntro) {
            pendingIntro = false;
            showVideo(image);
            if (!introHold) {
                return;
            }
            if (frame.videoFrame() == 0 && settings.introEnabled() && !intro.isRunning()) {
                // The first decoded frame is the target the intro analyses and assembles into.
                startIntro(frame, image);
            } else {
                // The intro was switched off while the video was opening: just start playing.
                introHold = false;
                if (player != null && player.getState() == VideoPlayer.State.PAUSED) {
                    player.play();
                }
            }
            return;
        }
        if (intro.isRunning()) {
            // Playback is held on frame 0 while the intro runs. Frames arriving now are
            // re-renders triggered by settings changes; rebuild the target only if needed.
            if (frame.videoFrame() == 0 && introTargetOutdated()) {
                showVideo(image);
                AsciiIntro.Reveal reveal = AsciiIntro.revealFrom(frame, image,
                        previewConverter.cellLayout(), settings);
                if (reveal != null) {
                    introRenderSettings = settings.copy();
                    intro.updateReveal(reveal);
                }
            }
            return;
        }
        if (introHold) {
            introHold = false;
            if (player != null && player.getState() == VideoPlayer.State.PAUSED) {
                player.play();
            }
        }
        showVideo(image);
    }

    @Override
    public void onProgress(double seconds, boolean hasKnownDuration) {
        // No bottom transport bar; playback state is driven by the preview and keyboard.
    }

    @Override
    public void onFpsChanged(double fps) {
        // No FPS badge; the CLI/terminal player reports its own frame rate.
    }

    @Override
    public void onError(String message) {
        // The player has already switched to EMPTY (or kept its previous state) before calling us.
        cancelIntro();
        if (player != null && player.getState() == VideoPlayer.State.EMPTY) {
            applyState(VideoPlayer.State.EMPTY);
        }
        showError("Playback problem", message);
    }

    private enum ViewAction { EMPTY, STOPPED }

    private void setView(ViewAction action, String detail) {
        applyView(previewPanel, action, detail);
        if (fullscreenFrame != null && fullscreenPanel != null) {
            applyView(fullscreenPanel, action, detail);
        }
    }

    private static void applyView(PreviewPanel panel, ViewAction action, String detail) {
        if (panel == null) {
            return;
        }
        switch (action) {
            case EMPTY -> panel.setEmpty();
            case STOPPED -> panel.setStopped(detail);
        }
    }

    private void showVideo(BufferedImage image) {
        currentImage = image;
        previewPanel.setVideo(image);
        if (fullscreenFrame != null && fullscreenPanel != null) {
            fullscreenPanel.setVideo(image);
        }
    }

    // ------------------------------------------------------------------
    // Fullscreen
    // ------------------------------------------------------------------

    private void toggleFullscreen() {
        if (fullscreenFrame != null) {
            exitFullscreen();
        } else {
            enterFullscreen();
        }
    }

    private void enterFullscreen() {
        if (fullscreenFrame != null || previewPanel == null) {
            return;
        }
        GraphicsConfiguration gc = getGraphicsConfiguration();
        JFrame frame = new JFrame("Fullscreen", gc);
        frame.setUndecorated(true);
        frame.setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
        frame.setBackground(Color.BLACK);

        fullscreenPanel = new PreviewPanel(true);
        fullscreenPanel.copyStateFrom(previewPanel);
        frame.setContentPane(fullscreenPanel);
        installDropTargets(fullscreenPanel);
        frame.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                exitFullscreen();
            }
        });
        installFullscreenKeys(frame.getRootPane());

        fullscreenFrame = frame;
        Rectangle bounds = gc != null
                ? gc.getBounds()
                : GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
        frame.setBounds(bounds);
        frame.setVisible(true);
        frame.toFront();
        fullscreenPanel.requestFocusInWindow();
    }

    private void installFullscreenKeys(JRootPane root) {
        InputMap inputMap = root.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW);
        ActionMap actionMap = root.getActionMap();
        bindKey(inputMap, actionMap, KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
                "exitFullscreen", e -> exitFullscreen());
        bindKey(inputMap, actionMap, KeyStroke.getKeyStroke(KeyEvent.VK_F11, 0),
                "exitFullscreenF11", e -> exitFullscreen());
        bindKey(inputMap, actionMap, KeyStroke.getKeyStroke(KeyEvent.VK_SPACE, 0),
                "fullscreenPlayPause", e -> togglePlayback());
    }

    private void exitFullscreen() {
        JFrame frame = fullscreenFrame;
        if (frame == null) {
            return;
        }
        fullscreenFrame = null;
        fullscreenPanel = null;
        frame.dispose();
        toFront();
        requestFocus();
    }

    // ------------------------------------------------------------------
    // Export workflow
    // ------------------------------------------------------------------

    private void startExportWorkflow() {
        if (exporting || player == null) {
            return;
        }
        VideoProcessor.VideoInfo info = player.getInfo();
        if (info == null) {
            return;
        }
        if (intro.isRunning()) {
            intro.finishNow(); // skip the intro so export starts from the real video
        }
        if (fullscreenFrame != null) {
            exitFullscreen();
        }

        File startDirectory = lastDirectory;
        if (startDirectory == null && info.path().getParent() != null) {
            startDirectory = info.path().getParent().toFile();
        }
        JFileChooser chooser = new JFileChooser(startDirectory != null ? startDirectory : new File("."));
        chooser.setDialogTitle("Export ASCII animation");
        FileNameExtensionFilter mp4Filter = new FileNameExtensionFilter("MP4 video (*.mp4)", "mp4");
        FileNameExtensionFilter gifFilter = new FileNameExtensionFilter("Animated GIF (*.gif)", "gif");
        chooser.addChoosableFileFilter(mp4Filter);
        chooser.addChoosableFileFilter(gifFilter);
        chooser.setFileFilter(mp4Filter);
        chooser.setAcceptAllFileFilterUsed(false);
        chooser.setSelectedFile(new File(chooser.getCurrentDirectory(),
                stripExtension(info.fileName()) + "_ascii.mp4"));

        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION || chooser.getSelectedFile() == null) {
            return;
        }
        File chosen = chooser.getSelectedFile();
        File parent = chosen.getParentFile() != null ? chosen.getParentFile() : startDirectory;
        if (parent == null) {
            parent = new File(".");
        }
        lastDirectory = parent;

        boolean gifFilterSelected = chooser.getFileFilter() == gifFilter;
        String name = chosen.getName();
        String lower = name.toLowerCase(Locale.ROOT);
        if (!lower.endsWith(".mp4") && !lower.endsWith(".gif")) {
            name = name + (gifFilterSelected ? ".gif" : ".mp4");
        }
        Path output = new File(parent, name).toPath().toAbsolutePath().normalize();
        VideoPlayer.ExportFormat format = VideoPlayer.ExportFormat.fromFileName(name);
        Path input = info.path().toAbsolutePath().normalize();

        if (output.equals(input)) {
            showMessage("Export", "Choose a different file name. Exporting over the source video would overwrite it.",
                    JOptionPane.WARNING_MESSAGE);
            return;
        }
        if (Files.isDirectory(output)) {
            showMessage("Export", "The selected destination is a folder. Please choose a file name.\n\n" + output,
                    JOptionPane.ERROR_MESSAGE);
            return;
        }
        if (Files.exists(output)) {
            int confirm = JOptionPane.showConfirmDialog(this,
                    "\"" + output.getFileName() + "\" already exists.\nDo you want to replace it?",
                    "Replace existing file?", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
            if (confirm != JOptionPane.YES_OPTION) {
                return;
            }
        }
        beginExport(input, output, format);
    }

    private void beginExport(Path input, Path output, VideoPlayer.ExportFormat format) {
        final boolean wasPlaying = player.getState() == VideoPlayer.State.PLAYING;
        exporting = true;
        if (wasPlaying) {
            player.pause();
        } else {
            applyState(player.getState());
        }

        final Settings snapshot = settings.copy();
        final AtomicBoolean cancelRequested = new AtomicBoolean(false);
        final ExportDialog dialog = new ExportDialog(this, format, output);

        SwingWorker<Void, ExportProgressUpdate> worker = new SwingWorker<>() {
            @Override
            protected Void doInBackground() throws Exception {
                VideoPlayer.exportAnimation(input, output, format, snapshot,
                        (rendered, total, message) -> {
                            if (isCancelled()) {
                                cancelRequested.set(true);
                            }
                            publish(new ExportProgressUpdate(rendered, total, message));
                        },
                        () -> cancelRequested.get() || isCancelled());
                return null;
            }

            @Override
            protected void process(List<ExportProgressUpdate> chunks) {
                if (!chunks.isEmpty()) {
                    dialog.update(chunks.get(chunks.size() - 1));
                }
            }

            @Override
            protected void done() {
                dialog.dispose();
                exporting = false;

                boolean cancelled = false;
                Throwable failure = null;
                try {
                    get();
                } catch (CancellationException ex) {
                    cancelled = true;
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    cancelled = true;
                } catch (ExecutionException ex) {
                    Throwable cause = ex.getCause();
                    if (cause instanceof VideoPlayer.ExportCancelledException) {
                        cancelled = true;
                    } else {
                        failure = cause != null ? cause : ex;
                    }
                }

                boolean completeFile = cancelled && hasContent(output);
                if (completeFile) {
                    cancelled = false;
                }

                VideoPlayer.State stateNow = player.getState();
                if (wasPlaying && stateNow == VideoPlayer.State.PAUSED) {
                    player.play();
                } else {
                    applyState(stateNow);
                }

                if (cancelled) {
                    showMessage("Export cancelled", "The export was cancelled and the incomplete file was removed.",
                            JOptionPane.INFORMATION_MESSAGE);
                } else if (failure != null) {
                    String detail = failure.getMessage();
                    if (detail == null || detail.isBlank()) {
                        detail = failure.toString();
                    }
                    if (format == VideoPlayer.ExportFormat.MP4) {
                        detail += "\n\nTip: if MP4 encoding is unavailable on this system, export as an animated GIF instead.";
                    }
                    showMessage("Export failed", detail, JOptionPane.ERROR_MESSAGE);
                } else {
                    showExportSuccess(output, format);
                }
            }
        };

        dialog.setCancelAction(() -> {
            cancelRequested.set(true);
            worker.cancel(true);
            dialog.showCancelling();
        });
        worker.execute();
        dialog.setVisible(true);
    }

    private void showExportSuccess(Path output, VideoPlayer.ExportFormat format) {
        String size;
        try {
            size = formatFileSize(Files.size(output));
        } catch (IOException ex) {
            size = "unknown size";
        }
        String message = "Your ASCII animation is ready.\n\n" + output + "\n\n"
                + format.displayName() + "  ·  " + size;
        Object[] options = {"Done", "Show in folder"};
        int choice = JOptionPane.showOptionDialog(this, messageArea(message), "Export complete",
                JOptionPane.DEFAULT_OPTION, JOptionPane.INFORMATION_MESSAGE, null, options, options[0]);
        if (choice == 1) {
            try {
                File folder = output.getParent() != null ? output.getParent().toFile() : null;
                if (folder != null && Desktop.isDesktopSupported()
                        && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
                    Desktop.getDesktop().open(folder);
                } else {
                    showMessage("Show in folder", "The export was saved to:\n\n" + output,
                            JOptionPane.INFORMATION_MESSAGE);
                }
            } catch (Exception ex) {
                showMessage("Could not open the folder",
                        "The export was saved to:\n\n" + output + "\n\n" + ex.getMessage(),
                        JOptionPane.WARNING_MESSAGE);
            }
        }
    }

    private static boolean hasContent(Path file) {
        try {
            return Files.exists(file) && Files.size(file) > 0;
        } catch (IOException ex) {
            return false;
        }
    }

    private static String stripExtension(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    private static String formatFileSize(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        if (bytes < 1024 * 1024) {
            return String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0);
        }
        return String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0));
    }

    // ------------------------------------------------------------------
    // Dialogs and shutdown
    // ------------------------------------------------------------------

    private Window activeWindow() {
        return fullscreenFrame != null ? fullscreenFrame : this;
    }

    // ------------------------------------------------------------------
    // Saving settings
    // ------------------------------------------------------------------

    /**
     * Saves the current settings to the per-user settings file and confirms with a small
     * toast, so the same palette, theme, resolution and intro choices are restored on the
     * next launch (including launches with {@code --hide-options}).
     */
    void saveSettings() {
        try {
            Path file = SettingsStore.save(settings);
            if (saveButton != null) {
                saveButton.setToolTipText("Settings saved to " + file + " (Ctrl+S)");
            }
            showToast("Settings saved");
        } catch (Exception ex) {
            showError("Could not save settings",
                    "The settings could not be written to:\n\n" + SettingsStore.settingsFile()
                            + "\n\nDetails: " + ex.getMessage());
        }
    }

    /** Exposed for diagnostics/tests: the live settings model. */
    Settings settingsView() {
        return settings;
    }

    /** Shows a small, focus-stealing-free confirmation near the bottom of the window. */
    void showToast(String message) {
        if (toastTimer != null) {
            toastTimer.stop();
        }
        if (toastWindow != null) {
            toastWindow.dispose();
            toastWindow = null;
        }
        if (!isShowing()) {
            return;
        }
        JWindow popup = new JWindow(this);
        popup.setFocusableWindowState(false);
        JLabel label = new JLabel(message, JLabel.CENTER);
        label.setFont(uiFont(Font.BOLD, 13f));
        label.setForeground(TEXT);
        label.setOpaque(true);
        label.setBackground(new Color(0x16232F));
        label.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(new Color(0x2A4258)),
                new EmptyBorder(9, 18, 9, 18)));
        popup.setContentPane(label);
        popup.pack();
        int x = getX() + (getWidth() - popup.getWidth()) / 2;
        int y = getY() + getHeight() - popup.getHeight() - 46;
        popup.setLocation(x, y);
        popup.setVisible(true);
        toastWindow = popup;
        Timer timer = new Timer(1800, e -> {
            popup.dispose();
            if (toastWindow == popup) {
                toastWindow = null;
            }
        });
        timer.setRepeats(false);
        toastTimer = timer;
        timer.start();
    }

    private void showError(String title, String message) {
        showMessage(title, message, JOptionPane.ERROR_MESSAGE);
    }

    private void showMessage(String title, String message, int messageType) {
        JOptionPane.showMessageDialog(activeWindow(), messageArea(message), title, messageType);
    }

    private static JTextArea messageArea(String message) {
        String text = (message == null || message.isBlank()) ? "An unexpected error occurred." : message.trim();
        String[] lines = text.split("\n", -1);

        int widest = 0;
        for (String line : lines) {
            widest = Math.max(widest, line.length());
        }
        final int columns = Math.max(32, Math.min(62, widest + 1));
        int rows = 0;
        for (String line : lines) {
            rows += Math.max(1, (line.length() + columns - 1) / columns);
        }

        JTextArea area = new JTextArea(text);
        area.setEditable(false);
        area.setFocusable(false);
        area.setOpaque(false);
        area.setFont(uiFont(Font.PLAIN, 13f));
        area.setForeground(TEXT);
        area.setLineWrap(true);
        area.setWrapStyleWord(true);
        area.setColumns(columns);
        area.setRows(Math.min(18, rows));
        area.setBorder(new EmptyBorder(2, 2, 2, 2));
        return area;
    }

    private void shutdown() {
        if (exporting) {
            return;
        }
        intro.stop();
        if (toastTimer != null) {
            toastTimer.stop();
            toastTimer = null;
        }
        if (toastWindow != null) {
            toastWindow.dispose();
            toastWindow = null;
        }
        if (fullscreenFrame != null) {
            exitFullscreen();
        }
        if (player != null) {
            player.close();
        }
        previewConverter.close();
        dispose();
        System.exit(0);
    }

    // ==================================================================
    // Nested components
    // ==================================================================

    /** Rounded card with a hairline border; also scrolls cleanly inside a viewport. */
    private static class RoundedPanel extends JPanel implements javax.swing.Scrollable {
        private final Color fill;
        private final Color outline;
        private final int arc;

        RoundedPanel(Color fill, Color outline, int arc) {
            this.fill = fill;
            this.outline = outline;
            this.arc = arc;
            setOpaque(false);
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
                float w = getWidth();
                float h = getHeight();
                if (w <= 0 || h <= 0) {
                    return;
                }
                RoundRectangle2D shape = new RoundRectangle2D.Float(0.5f, 0.5f, w - 1f, h - 1f, arc, arc);
                g2.setColor(fill);
                g2.fill(shape);
                if (outline != null) {
                    g2.setColor(outline);
                    g2.setStroke(new BasicStroke(1f));
                    g2.draw(shape);
                }
            } finally {
                g2.dispose();
            }
        }

        @Override
        public Dimension getPreferredScrollableViewportSize() {
            return getPreferredSize();
        }

        @Override
        public int getScrollableUnitIncrement(Rectangle visibleRect, int orientation, int direction) {
            return 18;
        }

        @Override
        public int getScrollableBlockIncrement(Rectangle visibleRect, int orientation, int direction) {
            return Math.max(48, (orientation == javax.swing.SwingConstants.VERTICAL
                    ? visibleRect.height : visibleRect.width) - 24);
        }

        @Override
        public boolean getScrollableTracksViewportWidth() {
            return true;
        }

        @Override
        public boolean getScrollableTracksViewportHeight() {
            return false;
        }
    }

    /**
     * The large preview surface. It paints the empty/stopped states, the live ASCII
     * image (never upscaled in the window, fitted to fill in fullscreen) and the small
     * control hints of the fullscreen viewer. There is no loading spinner/text: videos
     * open directly into the intro or the first frame.
     */
    private final class PreviewPanel extends JPanel {
        private final boolean fullscreenMode;
        private View view = View.EMPTY;
        private BufferedImage image;
        private String detail = "";

        PreviewPanel(boolean fullscreenMode) {
            this.fullscreenMode = fullscreenMode;
            setOpaque(false);
            setDoubleBuffered(true);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            addMouseListener(new MouseAdapter() {
                @Override
                public void mouseClicked(MouseEvent e) {
                    if (!SwingUtilities.isLeftMouseButton(e)) {
                        return;
                    }
                    if (PreviewPanel.this.fullscreenMode && e.getClickCount() >= 2) {
                        exitFullscreen();
                        return;
                    }
                    togglePlayback();
                }
            });
        }

        void setEmpty() {
            view = View.EMPTY;
            image = null;
            detail = "";
            repaint();
        }

        void setStopped(String fileName) {
            view = View.STOPPED;
            image = null;
            detail = fileName == null ? "" : fileName;
            repaint();
        }

        void setVideo(BufferedImage frame) {
            view = View.VIDEO;
            image = frame;
            detail = "";
            repaint();
        }

        void copyStateFrom(PreviewPanel other) {
            view = other.view;
            image = other.image;
            detail = other.detail;
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
                int w = getWidth();
                int h = getHeight();
                if (w <= 0 || h <= 0) {
                    return;
                }
                // The intro paints its own black stage (and fades in the preview backdrop at the
                // end), so the backdrop underneath it is skipped entirely during the animation.
                if (intro.isRunning()) {
                    Shape introClip = g2.getClip();
                    if (!fullscreenMode) {
                        g2.clip(new RoundRectangle2D.Float(0f, 0f, w, h + 20f, 18f, 18f));
                    }
                    intro.paint(g2, w, h, fullscreenMode);
                    g2.setClip(introClip);
                    return;
                }
                paintBackdrop(g2, w, h);
                switch (view) {
                    case VIDEO -> {
                        if (image != null) {
                            paintVideo(g2, w, h);
                        }
                    }
                    case STOPPED -> paintStopped(g2, w, h);
                    case EMPTY -> {
                        // Pure black empty canvas: no hint text, logo or pattern.
                    }
                }
                if (fullscreenMode && view == View.VIDEO) {
                    paintFullscreenHint(g2, w, h);
                }
            } finally {
                g2.dispose();
            }
        }

        private void paintBackdrop(Graphics2D g, int w, int h) {
            Shape savedClip = g.getClip();
            if (!fullscreenMode) {
                g.clip(new RoundRectangle2D.Float(0f, 0f, w, h + 20f, 18f, 18f));
            }
            if (view == View.EMPTY || (fullscreenMode && view == View.VIDEO)) {
                // Empty state (and fullscreen video) is complete black: no gradient, glow or dots.
                g.setColor(Color.BLACK);
                g.fillRect(0, 0, w, h);
            } else {
                g.setPaint(new GradientPaint(0f, 0f, new Color(0x0C1721), w, h, new Color(0x05090D)));
                g.fillRect(0, 0, w, h);
                float radius = Math.max(w, h) * 0.72f;
                g.setPaint(new RadialGradientPaint(new Point(0, 0), radius, new float[]{0f, 1f},
                        new Color[]{new Color(60, 224, 140, 20), new Color(60, 224, 140, 0)}));
                g.fillRect(0, 0, w, h);
                g.setColor(new Color(255, 255, 255, 11));
                final int step = 24;
                for (int y = step / 2; y < h; y += step) {
                    for (int x = step / 2; x < w; x += step) {
                        g.fillRect(x, y, 2, 2);
                    }
                }
            }
            g.setClip(savedClip);
        }

        private void paintVideo(Graphics2D g, int w, int h) {
            final int pad = fullscreenMode ? 0 : 14;
            double availW = Math.max(1.0, w - pad * 2.0);
            double availH = Math.max(1.0, h - pad * 2.0);
            double scale = Math.min(availW / image.getWidth(), availH / image.getHeight());
            if (!fullscreenMode) {
                scale = Math.min(1.0, scale);
            }
            int drawW = Math.max(1, (int) Math.round(image.getWidth() * scale));
            int drawH = Math.max(1, (int) Math.round(image.getHeight() * scale));
            int x = (w - drawW) / 2;
            int y = (h - drawH) / 2;

            if (!fullscreenMode) {
                // Soft drop shadow + hairline frame around the art.
                g.setColor(new Color(0, 0, 0, 70));
                g.fill(new RoundRectangle2D.Float(x - 4, y - 2, drawW + 8, drawH + 8, 8, 8));
            }
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.drawImage(image, x, y, drawW, drawH, null);
            if (!fullscreenMode) {
                g.setColor(new Color(0x2A3C50));
                g.setStroke(new BasicStroke(1f));
                g.drawRect(x - 1, y - 1, drawW + 1, drawH + 1);
            }
        }

        private void paintStopped(Graphics2D g, int w, int h) {
            int cx = w / 2;
            int cy = h / 2 - 38;
            int size = 52;
            g.setColor(new Color(0x0E1924));
            g.fill(new Ellipse2D.Float(cx - size / 2f, cy - size / 2f, size, size));
            g.setColor(new Color(0x263749));
            g.setStroke(new BasicStroke(1.2f));
            g.draw(new Ellipse2D.Float(cx - size / 2f, cy - size / 2f, size, size));
            g.setColor(ACCENT);
            g.fill(new RoundRectangle2D.Float(cx - 7f, cy - 7f, 14f, 14f, 4f, 4f));

            Font headFont = uiFont(Font.BOLD, 17f);
            g.setFont(headFont);
            FontMetrics fm = g.getFontMetrics();
            String headline = "Playback stopped";
            g.setColor(TEXT);
            g.drawString(headline, cx - fm.stringWidth(headline) / 2, cy + size / 2 + 36);

            Font subFont = uiFont(Font.PLAIN, 12.5f);
            g.setFont(subFont);
            fm = g.getFontMetrics();
            String sub = "Press Space to start again from the beginning";
            g.setColor(MUTED);
            g.drawString(sub, cx - fm.stringWidth(sub) / 2, cy + size / 2 + 59);

            if (!detail.isBlank()) {
                Font tinyFont = uiFont(Font.PLAIN, 12f);
                g.setFont(tinyFont);
                fm = g.getFontMetrics();
                String shown = ellipsize(detail, fm, Math.max(120, w - 80));
                g.setColor(FAINT);
                g.drawString(shown, cx - fm.stringWidth(shown) / 2, cy + size / 2 + 82);
            }
        }

        private void paintFullscreenHint(Graphics2D g, int w, int h) {
            String hint = "SPACE  Play / Pause     ·     ESC  Exit fullscreen";
            Font font = uiFont(Font.BOLD, 12f);
            g.setFont(font);
            FontMetrics fm = g.getFontMetrics();
            int textW = fm.stringWidth(hint);
            int padX = 20;
            int boxW = textW + padX * 2;
            int boxH = 34;
            int x = (w - boxW) / 2;
            int y = h - boxH - 24;

            g.setColor(new Color(0, 0, 0, 150));
            g.fill(new RoundRectangle2D.Float(x, y, boxW, boxH, boxH, boxH));
            g.setColor(new Color(255, 255, 255, 36));
            g.setStroke(new BasicStroke(1f));
            g.draw(new RoundRectangle2D.Float(x + 0.5f, y + 0.5f, boxW - 1f, boxH - 1f, boxH, boxH));
            g.setColor(new Color(232, 238, 245, 225));
            g.drawString(hint, x + padX, y + (boxH - fm.getHeight()) / 2 + fm.getAscent());
        }

        private String ellipsize(String text, FontMetrics fm, int maxWidth) {
            if (text == null || fm.stringWidth(text) <= maxWidth) {
                return text == null ? "" : text;
            }
            final String dots = "…";
            int dotsW = fm.stringWidth(dots);
            int low = 0;
            int high = text.length();
            while (low < high) {
                int mid = (low + high + 1) / 2;
                if (fm.stringWidth(text.substring(0, mid)) + dotsW <= maxWidth) {
                    low = mid;
                } else {
                    high = mid - 1;
                }
            }
            return text.substring(0, low) + dots;
        }
    }

    private enum View { EMPTY, STOPPED, VIDEO }

    /** Small animated-look toggle switch bound to the loop setting. */
    private static final class ToggleSwitch extends JComponent {
        private boolean selected;
        private final Consumer<Boolean> onChange;

        ToggleSwitch(boolean initial, Consumer<Boolean> onChange) {
            this.selected = initial;
            this.onChange = onChange;
            setOpaque(false);
            setPreferredSize(new Dimension(46, 24));
            setMinimumSize(new Dimension(46, 24));
            setMaximumSize(new Dimension(46, 24));
            setFocusable(false);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            addMouseListener(new MouseAdapter() {
                @Override
                public void mouseClicked(MouseEvent e) {
                    if (!isEnabled() || !SwingUtilities.isLeftMouseButton(e)) {
                        return;
                    }
                    selected = !selected;
                    repaint();
                    if (ToggleSwitch.this.onChange != null) {
                        ToggleSwitch.this.onChange.accept(selected);
                    }
                }
            });
        }

        boolean isSelected() {
            return selected;
        }

        void setSelected(boolean value) {
            if (selected != value) {
                selected = value;
                repaint();
            }
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
                float w = getWidth();
                float th = Math.min(26f, getHeight() - 2f);
                float ty = (getHeight() - th) / 2f;
                float tw = w - 2f;

                g2.setColor(selected ? ACCENT : new Color(0x1B2836));
                g2.fill(new RoundRectangle2D.Float(1f, ty, tw, th, th, th));
                if (!selected) {
                    g2.setColor(new Color(0x31455A));
                    g2.setStroke(new BasicStroke(1f));
                    g2.draw(new RoundRectangle2D.Float(1.5f, ty + 0.5f, tw - 1f, th - 1f, th, th));
                }

                float d = th - 7f;
                float kx = selected ? (w - 1f - 3.5f - d) : (1f + 3.5f);
                float ky = ty + 3.5f;
                g2.setColor(new Color(0, 0, 0, 60));
                g2.fill(new Ellipse2D.Float(kx, ky + 1f, d, d));
                g2.setColor(selected ? new Color(0xF2FFF9) : new Color(0x8D9BAD));
                g2.fill(new Ellipse2D.Float(kx, ky, d, d));
            } finally {
                g2.dispose();
            }
        }
    }

    /** Crisp vector icons drawn with Java2D so the app has no external icon assets. */
    private static final class Glyph implements Icon {
        enum Kind { PLAY, PAUSE, STOP, UPLOAD, EXPORT, FULLSCREEN, RESET, SAVE }

        private final Kind kind;
        private final int size;

        Glyph(Kind kind, int size) {
            this.kind = kind;
            this.size = size;
        }

        @Override
        public int getIconWidth() {
            return size;
        }

        @Override
        public int getIconHeight() {
            return size;
        }

        @Override
        public void paintIcon(Component c, Graphics g, int x, int y) {
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
                Color color;
                if (c != null && !c.isEnabled()) {
                    Color disabled = UIManager.getColor("Button.disabledText");
                    color = disabled != null ? disabled : new Color(0x5A6B7E);
                } else if (c != null) {
                    color = c.getForeground();
                } else {
                    color = TEXT;
                }
                g2.setColor(color);

                final float s = size;
                final float ox = x;
                final float oy = y;
                switch (kind) {
                    case PLAY -> {
                        Path2D p = new Path2D.Float();
                        p.moveTo(ox + s * 0.28, oy + s * 0.17);
                        p.lineTo(ox + s * 0.86, oy + s * 0.50);
                        p.lineTo(ox + s * 0.28, oy + s * 0.83);
                        p.closePath();
                        g2.fill(p);
                        g2.setStroke(new BasicStroke(s * 0.10f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                        g2.draw(p);
                    }
                    case PAUSE -> {
                        float barW = s * 0.22f;
                        float barH = s * 0.56f;
                        float gap = s * 0.14f;
                        float sx = ox + (s - (barW * 2f + gap)) / 2f;
                        float sy = oy + (s - barH) / 2f;
                        g2.fill(new RoundRectangle2D.Float(sx, sy, barW, barH, barW * 0.55f, barW * 0.55f));
                        g2.fill(new RoundRectangle2D.Float(sx + barW + gap, sy, barW, barH,
                                barW * 0.55f, barW * 0.55f));
                    }
                    case STOP -> {
                        float sz = s * 0.46f;
                        g2.fill(new RoundRectangle2D.Float(ox + (s - sz) / 2f, oy + (s - sz) / 2f,
                                sz, sz, sz * 0.28f, sz * 0.28f));
                    }
                    case UPLOAD -> {
                        float sw = Math.max(1.5f, s * 0.095f);
                        g2.setStroke(new BasicStroke(sw, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                        float cx = ox + s / 2f;
                        float top = oy + s * 0.15f;
                        float bottom = oy + s * 0.60f;
                        Path2D arrow = new Path2D.Float();
                        arrow.moveTo(cx, bottom);
                        arrow.lineTo(cx, top);
                        arrow.moveTo(cx - s * 0.22f, top + s * 0.21f);
                        arrow.lineTo(cx, top);
                        arrow.lineTo(cx + s * 0.22f, top + s * 0.21f);
                        g2.draw(arrow);
                        Path2D tray = new Path2D.Float();
                        tray.moveTo(ox + s * 0.15f, oy + s * 0.62f);
                        tray.lineTo(ox + s * 0.15f, oy + s * 0.84f);
                        tray.lineTo(ox + s * 0.85f, oy + s * 0.84f);
                        tray.lineTo(ox + s * 0.85f, oy + s * 0.62f);
                        g2.draw(tray);
                    }
                    case EXPORT -> {
                        float sw = Math.max(1.5f, s * 0.095f);
                        g2.setStroke(new BasicStroke(sw, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                        float cx = ox + s / 2f;
                        float top = oy + s * 0.15f;
                        float bottom = oy + s * 0.61f;
                        Path2D arrow = new Path2D.Float();
                        arrow.moveTo(cx, top);
                        arrow.lineTo(cx, bottom);
                        arrow.moveTo(cx - s * 0.22f, bottom - s * 0.21f);
                        arrow.lineTo(cx, bottom);
                        arrow.lineTo(cx + s * 0.22f, bottom - s * 0.21f);
                        g2.draw(arrow);
                        Path2D tray = new Path2D.Float();
                        tray.moveTo(ox + s * 0.15f, oy + s * 0.64f);
                        tray.lineTo(ox + s * 0.15f, oy + s * 0.85f);
                        tray.lineTo(ox + s * 0.85f, oy + s * 0.85f);
                        tray.lineTo(ox + s * 0.85f, oy + s * 0.64f);
                        g2.draw(tray);
                    }
                    case FULLSCREEN -> {
                        float sw = Math.max(1.5f, s * 0.10f);
                        g2.setStroke(new BasicStroke(sw, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                        float m = s * 0.18f;
                        float left = ox + m;
                        float right = ox + s - m;
                        float top = oy + m;
                        float bottom = oy + s - m;
                        float len = s * 0.21f;
                        Path2D p = new Path2D.Float();
                        p.moveTo(left, top + len);
                        p.lineTo(left, top);
                        p.lineTo(left + len, top);
                        p.moveTo(right - len, top);
                        p.lineTo(right, top);
                        p.lineTo(right, top + len);
                        p.moveTo(left, bottom - len);
                        p.lineTo(left, bottom);
                        p.lineTo(left + len, bottom);
                        p.moveTo(right - len, bottom);
                        p.lineTo(right, bottom);
                        p.lineTo(right, bottom - len);
                        g2.draw(p);
                    }
                    case SAVE -> {
                        float sw = Math.max(1.5f, s * 0.10f);
                        g2.setStroke(new BasicStroke(sw, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                        float m = s * 0.16f;
                        g2.draw(new RoundRectangle2D.Float(ox + m, oy + m, s - 2f * m, s - 2f * m,
                                s * 0.18f, s * 0.18f));
                        Path2D check = new Path2D.Float();
                        check.moveTo(ox + s * 0.31f, oy + s * 0.52f);
                        check.lineTo(ox + s * 0.44f, oy + s * 0.66f);
                        check.lineTo(ox + s * 0.70f, oy + s * 0.37f);
                        g2.draw(check);
                    }
                    case RESET -> {
                        float sw = Math.max(1.5f, s * 0.10f);
                        g2.setStroke(new BasicStroke(sw, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                        float m = s * 0.19f;
                        float radius = (s - 2f * m) / 2f;
                        float cx = ox + s / 2f;
                        float cy = oy + s / 2f;
                        g2.draw(new Arc2D.Float(cx - radius, cy - radius, radius * 2f, radius * 2f,
                                55f, 270f, Arc2D.OPEN));
                        double theta = Math.toRadians(-35.0);
                        float px = (float) (cx + radius * Math.cos(theta));
                        float py = (float) (cy - radius * Math.sin(theta));
                        float tx = (float) -Math.sin(theta);
                        float ty = (float) -Math.cos(theta);
                        float len = s * 0.21f;
                        float nx = -ty;
                        float ny = tx;
                        Path2D head = new Path2D.Float();
                        head.moveTo(px - tx * len * 0.2f + nx * len, py - ty * len * 0.2f + ny * len);
                        head.lineTo(px + tx * len * 0.9f, py + ty * len * 0.9f);
                        head.lineTo(px - tx * len * 0.2f - nx * len, py - ty * len * 0.2f - ny * len);
                        g2.draw(head);
                    }
                }
            } finally {
                g2.dispose();
            }
        }
    }

    private static final class PaletteRenderer extends JLabel implements ListCellRenderer<Settings.Palette> {
        PaletteRenderer() {
            setOpaque(true);
            setFont(uiFont(Font.PLAIN, 13f));
            setBorder(new EmptyBorder(7, 10, 7, 10));
        }

        @Override
        public Component getListCellRendererComponent(JList<? extends Settings.Palette> list,
                                                      Settings.Palette value, int index,
                                                      boolean isSelected, boolean cellHasFocus) {
            setText(value == null ? "" : value.displayName());
            setBackground(isSelected ? new Color(0x1D2D3F) : INSET);
            setForeground(TEXT);
            return this;
        }
    }

    private static final class ThemeRenderer extends JPanel implements ListCellRenderer<Settings.Theme> {
        private final JLabel nameLabel = new JLabel();
        private final JLabel swatchLabel = new JLabel();
        private final Icon[] swatches;

        ThemeRenderer() {
            super(new BorderLayout(9, 0));
            setOpaque(true);
            setBorder(new EmptyBorder(7, 10, 7, 10));
            swatchLabel.setPreferredSize(new Dimension(26, 14));
            swatchLabel.setOpaque(false);
            nameLabel.setFont(uiFont(Font.PLAIN, 13f));
            add(swatchLabel, BorderLayout.WEST);
            add(nameLabel, BorderLayout.CENTER);

            Settings.Theme[] themes = Settings.Theme.values();
            swatches = new Icon[themes.length];
            for (int i = 0; i < themes.length; i++) {
                swatches[i] = createSwatch(themes[i]);
            }
        }

        private static Icon createSwatch(Settings.Theme theme) {
            return new Icon() {
                @Override
                public int getIconWidth() {
                    return 26;
                }

                @Override
                public int getIconHeight() {
                    return 14;
                }

                @Override
                public void paintIcon(Component c, Graphics g, int x, int y) {
                    Graphics2D g2 = (Graphics2D) g.create();
                    try {
                        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                        RoundRectangle2D shape = new RoundRectangle2D.Float(x + 0.5f, y + 1.5f, 25f, 11f, 11f, 11f);
                        g2.setPaint(new GradientPaint(x, y, theme.dimColor(), x + 26f, y, theme.brightColor()));
                        g2.fill(shape);
                        g2.setColor(new Color(0xB8FFFFFF, true));
                        g2.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.35f));
                        g2.setStroke(new BasicStroke(1f));
                        g2.draw(shape);
                    } finally {
                        g2.dispose();
                    }
                }
            };
        }

        @Override
        public Component getListCellRendererComponent(JList<? extends Settings.Theme> list,
                                                      Settings.Theme value, int index,
                                                      boolean isSelected, boolean cellHasFocus) {
            setBackground(isSelected ? new Color(0x1D2D3F) : INSET);
            if (value == null) {
                nameLabel.setText("");
                swatchLabel.setIcon(null);
            } else {
                nameLabel.setText(value.displayName());
                nameLabel.setForeground(TEXT);
                swatchLabel.setIcon(swatches[value.ordinal()]);
            }
            return this;
        }
    }

    private record ExportProgressUpdate(int rendered, int total, String message) {
    }

    /** Modal progress dialog shown while an export runs on a SwingWorker thread. */
    private static final class ExportDialog extends JDialog {
        private final JProgressBar progressBar;
        private final JLabel statusLabel;
        private final JLabel percentLabel;
        private final JButton cancelButton;
        private Runnable cancelAction;
        private boolean cancelRequested;

        ExportDialog(Window owner, VideoPlayer.ExportFormat format, Path output) {
            super(owner, "Exporting ASCII animation", java.awt.Dialog.ModalityType.APPLICATION_MODAL);
            setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);

            JPanel root = new JPanel(new BorderLayout(0, 0));
            root.setBackground(PANEL);
            root.setBorder(new EmptyBorder(22, 24, 18, 24));

            JPanel top = new JPanel();
            top.setOpaque(false);
            top.setLayout(new BoxLayout(top, BoxLayout.Y_AXIS));

            JLabel eyebrow = new JLabel("EXPORT  ·  " + format.displayName().toUpperCase(Locale.ROOT));
            eyebrow.setFont(monoFont(Font.BOLD, 10.5f));
            eyebrow.setForeground(ACCENT);
            eyebrow.setAlignmentX(Component.LEFT_ALIGNMENT);

            JLabel title = new JLabel("Rendering your ASCII animation");
            title.setFont(uiFont(Font.BOLD, 17f));
            title.setForeground(TEXT);
            title.setAlignmentX(Component.LEFT_ALIGNMENT);

            JLabel target = new JLabel("To: " + shorten(output.toString(), 58));
            target.setFont(uiFont(Font.PLAIN, 12f));
            target.setForeground(MUTED);
            target.setAlignmentX(Component.LEFT_ALIGNMENT);
            target.setToolTipText(output.toString());

            top.add(eyebrow);
            top.add(Box.createVerticalStrut(6));
            top.add(title);
            top.add(Box.createVerticalStrut(5));
            top.add(target);
            top.add(Box.createVerticalStrut(20));
            root.add(top, BorderLayout.NORTH);

            JPanel middle = new JPanel();
            middle.setOpaque(false);
            middle.setLayout(new BoxLayout(middle, BoxLayout.Y_AXIS));

            progressBar = new JProgressBar(0, 100);
            progressBar.setPreferredSize(new Dimension(432, 8));
            progressBar.setMaximumSize(new Dimension(Integer.MAX_VALUE, 10));
            progressBar.setAlignmentX(Component.LEFT_ALIGNMENT);
            progressBar.setBorder(null);
            progressBar.setValue(0);
            progressBar.setStringPainted(false);
            middle.add(progressBar);
            middle.add(Box.createVerticalStrut(12));

            JPanel statusRow = new JPanel(new BorderLayout(12, 0));
            statusRow.setOpaque(false);
            statusRow.setAlignmentX(Component.LEFT_ALIGNMENT);
            statusRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, 20));

            statusLabel = new JLabel("Preparing frames…");
            statusLabel.setFont(uiFont(Font.PLAIN, 12.5f));
            statusLabel.setForeground(TEXT_SOFT);

            percentLabel = new JLabel(" ");
            percentLabel.setFont(monoFont(Font.BOLD, 12f));
            percentLabel.setForeground(ACCENT);
            percentLabel.setHorizontalAlignment(JLabel.RIGHT);

            statusRow.add(statusLabel, BorderLayout.CENTER);
            statusRow.add(percentLabel, BorderLayout.EAST);
            middle.add(statusRow);
            root.add(middle, BorderLayout.CENTER);

            JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
            buttons.setOpaque(false);
            buttons.setBorder(new EmptyBorder(20, 0, 0, 0));
            cancelButton = new JButton("Cancel");
            cancelButton.setFont(uiFont(Font.BOLD, 13f));
            cancelButton.setFocusable(false);
            cancelButton.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            cancelButton.setPreferredSize(new Dimension(104, 34));
            cancelButton.putClientProperty(FlatClientProperties.STYLE, secondaryRoundStyle(12));
            buttons.add(cancelButton);
            root.add(buttons, BorderLayout.SOUTH);

            setContentPane(root);
            addWindowListener(new WindowAdapter() {
                @Override
                public void windowClosing(WindowEvent e) {
                    requestCancel();
                }
            });
            getRootPane().registerKeyboardAction(e -> requestCancel(),
                    KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), JComponent.WHEN_IN_FOCUSED_WINDOW);
            pack();
            setResizable(false);
            setLocationRelativeTo(owner);
        }

        void setCancelAction(Runnable action) {
            this.cancelAction = action;
            cancelButton.addActionListener(e -> requestCancel());
        }

        private void requestCancel() {
            if (cancelRequested) {
                return;
            }
            cancelRequested = true;
            if (cancelAction != null) {
                cancelAction.run();
            }
        }

        void showCancelling() {
            statusLabel.setText("Cancelling export…");
            percentLabel.setText(" ");
            cancelButton.setEnabled(false);
            cancelButton.setText("Cancelling…");
        }

        void update(ExportProgressUpdate update) {
            if (cancelRequested) {
                return;
            }
            if (update.total() > 0) {
                int percent = (int) Math.max(0, Math.min(100,
                        Math.round(update.rendered() * 100.0 / update.total())));
                progressBar.setIndeterminate(false);
                progressBar.setValue(percent);
                percentLabel.setText(percent + "%");
                statusLabel.setText("Rendering frame " + update.rendered() + " of " + update.total() + "…");
            } else {
                progressBar.setIndeterminate(true);
                percentLabel.setText(update.rendered() + " frames");
                statusLabel.setText("Rendering frame " + update.rendered() + "…");
            }
        }

        private static String shorten(String text, int max) {
            if (text == null || text.length() <= max) {
                return text == null ? "" : text;
            }
            return "…" + text.substring(text.length() - max + 1);
        }
    }

}
