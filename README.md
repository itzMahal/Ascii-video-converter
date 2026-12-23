# ASCII Video Converter

Turn any video into a live, animated ASCII-art stream — the same look as those viral
"Peak Engineering" terminal videos — with a polished dark desktop UI built in **Java 17+**,
**Swing / FlatLaf** and **OpenCV** — or play it entirely inside a terminal with the new
one-command **ASCII Player** launcher.

Pick a video (MP4, AVI, MOV, MKV, WEBM, M4V, WMV, MPG), watch it assemble out of a
cinematic cloud of floating ASCII bubbles and then play back frame by frame as moving
ASCII characters in real time, tune the look live while it plays, go fullscreen, and
export the result as an **MP4 video** or an **animated GIF**.

> Tip: `samples/` contains a ready-made clip for trying both modes:
> `WhatsApp Video 2026-12-21 at 11.14.46 PM.mp4` (368×464, 60 fps, 1586 frames, ~26 s).
> In PowerShell, quote paths that contain spaces:
> `java -jar target\ASCIIPlayer.jar "samples\WhatsApp Video 2026-12-21 at 11.14.46 PM.mp4"`

---

## Features

**Playback**
- Opens MP4 / AVI / other videos through OpenCV's bundled FFmpeg/MSMF decoders. The
  desktop window has **no Upload or Export buttons**: open a clip from the command line
  (a bare video path or `--video PATH`), or optionally with `Ctrl+O` / drag-and-drop.
- Every decoded frame is converted to grayscale, resized to the character grid, brightness /
  contrast adjusted and mapped through a palette ramp — then rasterised with anti-aliased
  glyphs for crisp, dense ASCII art that keeps the video's original aspect ratio.
- Smooth background decoding with frame-dropping when the machine cannot keep up; the UI
  never blocks.
- **No bottom player bar**: the preview fills the entire viewer card. There are no
  transport buttons, progress track, elapsed-time read-out, metadata strip or FPS badge.
  Control playback with `Space` or by clicking the preview; use the sidebar for settings,
  `F11` for fullscreen, and the CLI for opening/exporting.
- **Loop playback** toggle (on by default). With looping off, the clip stops on its last
  frame; press `Space` to replay from the start.
- **Fullscreen** mode (separate borderless window on the current monitor) with a small
  on-screen hint pill. Toggle fullscreen with `F11`.
- Invalid, missing or folder paths produce friendly dialogs instead of crashes; playback
  errors show a readable explanation.

**ASCII intro**
- Opening a video (or replaying from Stop / the end screen) first decodes and analyses the
  **first frame**, then plays a synchronized particle intro that assembles into that exact
  frame before playback begins.
- Hundreds to thousands of ASCII glyph "bubbles" stream in from all four edges in
  staggered waves, float with depth-scaled size, brightness and soft glow, and ride a
  shared inward radial ripple. They then funnel towards the frame along curved, eased
  paths, morphing into each target cell's character and theme colour, landing in a radial
  wave (outer cells first) and settling into the rendered first frame. The final intro
  frame is **pixel-identical** to the paused first frame, so handing over to playback has
  no cut, flash or jump. Works in the window and in fullscreen.
- Everything is driven by one central timeline (delta-time based), so the animation is
  frame-rate independent and keeps working across window resizes.
- Intro controls in the sidebar (also adjustable live before the next open/replay):
  - **ASCII intro** – enable / disable the intro completely (off = videos start instantly).
  - **Intro length** – 3.0 to 8.0 s (default 5.0 s).
  - **Characters** – 200 to 3000 particles (default 900), multiplied by **Intro density**
    (25 % to 250 %, default 100 %) and capped at 4000.
  - **Intro speed** – 30 % to 250 % (default 100 %).
  - **Glyph size** – 60 % to 180 % of the default bubble size (default 100 %).
  - **Transition smoothness** – 0 % to 100 % (default 55 %): higher values give the
    cloud a longer, gentler convergence and settle phase.
- Skip the intro at any time by clicking the preview or pressing `Space`; **Stop** cancels
  it. Disabling the toggle mid-intro ends it gracefully and resumes playback. Exporting
  while the intro runs skips it and exports from frame 0 of the real video.
- Changing the palette, colour theme, resolution, character size, brightness or contrast
  during the intro re-renders frame 0 and smoothly re-targets the cloud to the new target
  frame (finished glyph cells keep their new characters and colours).

**Look & feel controls (all live, also while paused)**
- **Resolution** – 40 to 280 character columns (default 140).
- **Character size** – 6 to 28 px character height (default 14).
- **Palette** – 5 character sets (see below).
- **Color theme** – 4 CRT-style colour themes (see below).
- **Brightness** – −100 to +100.
- **Contrast** – 50 % to 250 %.
- **Reset adjustments** – restores brightness and contrast in one click.
- **Save settings** - stores the current palette, colour theme, resolution, character size,
  brightness, contrast, loop playback and ASCII-intro options for future launches. Use the
  **Save settings** button in the sidebar or `Ctrl+S`; a small “Settings saved” toast
  confirms. Saved values are loaded automatically on every later launch – including
  `--hide-options` launches without the sidebar (`Ctrl+S` still saves).
- **Loop playback** – toggle switch.
- Stylised drop-downs with a live glyph preview for every palette and a colour swatch for
  every theme.

**Export (command line)**
- The desktop window has no Export button; export from the command line instead:
  `java -jar target\ascii-video-converter.jar --export out.mp4 myvideo.mp4` (or `out.gif`).
  The format follows the extension; `--format mp4|gif` forces it and `--overwrite` replaces
  an existing output. The export runs headlessly, prints progress and uses the **saved
  desktop settings** (palette, theme, resolution, character size, brightness, contrast) as
  its render snapshot — so tune and save the look in the window, then export from scripts.
- CLI exports never open a window, never write to the source file, refuse to overwrite an
  existing output unless `--overwrite` is passed, and exit with a non-zero code on error.
- The optional `Ctrl+E` shortcut still opens the in-window save dialog (MP4 or GIF filter)
  with a modal progress dialog and **Cancel** button, and pauses/resumes playback around the
  export. It skips the intro first so the export always starts from frame 0 of the real video.

**Interface**
- Custom dark FlatLaf theme (near-black blue-grey surfaces, mint-green accent), dark
  title bars, rounded cards, hand-drawn vector icons and a generated multi-size app icon.
- Clean, **header-less and bottom-less** window: no logo, no title/subtitle block, no
  bottom transport/player bar — the preview card (and optional sidebar) fills the frame.
  Upload and export are command-line workflows, so there are no GUI buttons for them; the
  sidebar keeps the **Save settings** button and `Ctrl+S` saves even with the sidebar hidden.
- Resizable window (minimum 1180×700). The controls sidebar becomes scrollable on small
  screens; the preview scales the ASCII image to fit while preserving its aspect ratio.
- **Direct open, no loading screen**: there is no spinner and no *Opening…* text. The pure
  **black empty canvas** (or the previous picture when switching clips) stays until the
  first decoded frame arrives, then the ASCII intro or playback starts immediately. The
  window title switches to the new file name right away. The empty state shows no hint
  text, logo, gradient or dot pattern — just black.
- Stopped state and inline error hints.

**Terminal player (`ASCIIPlayer.jar`)**
- One command launches a pure-terminal cinematic experience: no GUI windows, no taskbar
  entry, just the console — `java -jar target\ASCIIPlayer.jar myvideo.mp4`.
- Plays the **same particle intro** on the terminal grid: glyphs stream in from all edges in
  staggered waves, ride the shared inward radial ripple, converge along curved eased paths
  and assemble into the **exact first video frame** (character-for-character and
  colour-for-colour identical to normal frame-0 playback), then hand over seamlessly to
  playback with no flash or jump.
- Reuses the existing engines rather than duplicating them: `VideoPlayer` for decoding,
  pacing, looping, pause/resume/restart and error handling; `ASCIIConverter` for
  brightness/contrast, palettes, themes, aspect ratio and resolution; `AsciiIntro` for the
  first-frame analysis, shared timeline, wave/ripple constants and easing. Only the final
  drawing step is terminal-native (`TerminalIntro` + `TerminalRenderer`).
- True 24-bit ANSI colour with automatic 256-colour fallback, theme background, cursor
  addressing and optional synchronized-update mode. The **HUD is a thin overlay** on the
  bottom row (file name, elapsed / total time, state, FPS, column count, layout and key
  hints): it is drawn while **paused** (or finished), briefly after a key press, and during
  the first part of the intro — never during normal playback, so the picture keeps every
  terminal row.
- **Natural shape, full height by default:** the ASCII grid keeps the video's aspect
  ratio (no stretching), uses **every terminal row** it can and is centred horizontally.
  A portrait clip on a 120-column terminal therefore becomes a tall, natural-looking
  picture instead of a stretched wide one. Re-fits live when the terminal is resized.
- **Wide fill option:** press `W` or start with `--layout fill` (`--wide`) to make the grid
  use every terminal column and row — the biggest possible picture, stretching it
  horizontally when the terminal is wider than the video.
- **Clear characters by default:** the terminal player starts with the bold 10-glyph
  **Classic** set (` .:-=+*#%@`) instead of the 70-glyph Detailed ramp, which turns into
  visual noise on a large grid. `--palette PEAK` (or `BLOCKS`, `MINIMAL`, `BINARY`) still
  selects another set.
- `+` / `-` change the resolution manually (proportionally, around the centre). The grid
  never exceeds the terminal.
- Controls: `SPACE` pause/resume · `R` restart (replays the intro from frame 0) · `ESC`
  exit · `W` fit/wide layout · `F` fullscreen · `+` / `-` ASCII resolution.
- Fullscreen: on Windows consoles `F` sends `F11` to the focused terminal (works in Windows
  Terminal and current conhost); where that is unavailable it toggles **cinema mode**,
  which suppresses the HUD overlay completely. On Linux/macOS use your terminal's own
  fullscreen shortcut (the movie itself already fills the terminal).
- Keyboard input through **JLine** (raw mode, non-blocking reader, escape-sequence
  filtering) and output through JLine's terminal writer so Windows Unicode glyphs, CMD,
  Windows Terminal, PowerShell and Linux/macOS terminals all work.
- If started without a console (for example double-clicking the JAR), the launcher opens a
  dedicated terminal window once and hands over to it; an environment guard prevents
  duplicate windows. `--no-relaunch` keeps everything in the current process.
- Friendly full-screen messages for missing/corrupt/unsupported files, with `R` to retry
  and `ESC` to exit, plus a "terminal too small" screen instead of corrupted output.

---

## Requirements

| Requirement | Notes |
|---|---|
| **JDK 17 or newer** | Built and tested with JDK 27 using `--release 17`. Any JDK 17+ (Temurin, Oracle, Microsoft OpenJDK…) works. |
| **Maven 3.8+** | Only needed to build. Both produced JARs are self-contained. |
| **Internet access for the first build** | Maven downloads OpenCV (`org.openpnp:opencv:4.9.0-0`, which bundles native libraries for Windows, Linux and macOS), FlatLaf 3.8, JLine 3.25.1 and JNA 5.14.0 from Maven Central. |
| **A terminal (terminal player)** | Any ANSI-capable terminal: Windows Terminal, `cmd.exe`, PowerShell console, Linux/macOS terminal. Does not need a display server (runs headless). |
| **A graphical desktop (desktop app)** | Windows, macOS or Linux with X11/Wayland. Only needed for the Swing GUI (`ascii-video-converter.jar`). |

Check your setup:

```powershell
java -version
mvn -version
```

---

## Build

From the project root (`D:\Ascii video\ascii-video-converter`):

```powershell
mvn clean package
```

This compiles the thirteen source files and produces two runnable "fat" JARs:

```
target\ascii-video-converter.jar   (~114 MB)  desktop GUI   — Main-Class: com.asciivideo.Main
target\ASCIIPlayer.jar             (~114 MB)  terminal mode — Main-Class: com.asciivideo.TerminalLauncher
```

Both JARs bundle OpenCV (with native libraries for Windows, Linux and macOS), FlatLaf,
JLine and JNA, so either one runs on its own with `java -jar`.

`BUILD SUCCESS` should appear at the end. (The shade plug-in prints a few harmless
warnings about `module-info.class` and `META-INF/MANIFEST.MF` overlapping.)

---

## Terminal mode — one command

```powershell
java -jar target\ASCIIPlayer.jar "samples\WhatsApp Video 2026-12-21 at 11.14.46 PM.mp4"
```

or for any clip:

```powershell
java -jar target\ASCIIPlayer.jar myvideo.mp4
```

What happens:

1. The terminal switches to the alternate screen (black) while OpenCV opens the clip —
   there is no *Opening…* splash screen or loading text.
2. The first frame is decoded, analysed by the shared `AsciiIntro.revealFrom` and the
   particle intro plays **inside the terminal**: glyphs enter from all four edges in
   staggered waves, drift on the shared inward radial ripple, and converge onto their exact
   target cells.
3. When the last particle settles, the screen is character-for-character identical to a
   normal frame-0 render, and `VideoPlayer` starts playing from frame 0 — the hand-off has
   no flicker, jump or redraw difference.
4. On exit the cursor, colours and normal screen are restored (also on Ctrl+C).

### Terminal controls

| Key | Action |
|---|---|
| `Space` | Pause / resume · skip the intro while it plays · replay from the beginning when the video has finished |
| `R` | Restart: replay the intro and video from frame 0 (also retries after a load error) |
| `+` or `=` | Increase the ASCII resolution (more columns; in wide mode grows back to the full terminal) |
| `-` or `_` | Decrease the ASCII resolution (in wide mode scales the filled picture down, centred) |
| `W` | Toggle **fit** layout (natural shape, no stretch, centred; default) and **wide** layout (fills every terminal column and row) |
| `F` | Toggle fullscreen on Windows consoles (sends `F11`); elsewhere, or if unavailable, toggles cinema mode (suppresses the HUD overlay) |
| `Esc` (or `Ctrl+C`, `Q`) | Exit and restore the terminal |

### Terminal options

| Option | Meaning |
|---|---|
| `--no-intro` | Skip the particle intro and start playing immediately |
| `--intro-duration SEC` | Intro length in seconds, 3 – 8 (default 5) |
| `--intro-particles N`, `--intro-speed PCT`, `--intro-density PCT`, `--intro-char-size PCT`, `--intro-transition PCT` | Same intro tuning knobs as the desktop sidebar |
| `--layout MODE` | `fit` (default) keeps the video's natural aspect ratio — no stretching — uses every row it can and centres the picture; `fill` uses every terminal column and row for the biggest picture, stretching it when the terminal is wider than the video. `--fit` and `--wide` are shortcuts |
| `--cols N` | Preferred ASCII grid width, 40 – 280 characters (default: largest aspect-fit grid in fit mode, full terminal width in wide mode). Smaller `N` shrinks the picture proportionally and centres it; the grid never exceeds the terminal |
| `--fps N` | Output frame-rate cap, 1 – 240 (default 120, so every frame plays at the video's own rate just like the desktop preview; lower it for slow terminals) |
| `--loop` / `--no-loop` | Loop at the end (default loop) |
| `--palette NAME` | `CLASSIC` (default in the terminal player — 10 bold, clear glyphs), `PEAK` (70-glyph detailed ramp), `BLOCKS`, `MINIMAL`, `BINARY` |
| `--theme NAME` | `PHOSPHOR`, `MONO`, `AMBER`, `ICE` |
| `--brightness N`, `--contrast PCT` | −100 … 100 and 50 … 250 |
| `--color MODE` | `auto` (default), `truecolor` or `256` |
| `--seconds N` | Run for N seconds and exit — useful for scripted/smoke runs |
| `--no-relaunch` | Never open a separate terminal window; run in the current process |
| `-h`, `--help` | Show built-in usage |

Environment variables: `ASCII_PLAYER_LAUNCHED=1` marks a relaunched child (prevents
duplicate windows) and `ASCII_PLAYER_NO_RELAUNCH=1` disables relaunching.

Examples:

```powershell
java -jar target\ASCIIPlayer.jar --theme AMBER --palette CLASSIC clip.mp4
java -jar target\ASCIIPlayer.jar --layout fill clip.mp4         # fill the whole terminal (stretches)
java -jar target\ASCIIPlayer.jar --no-intro --no-loop --cols 100 --fps 24 clip.mp4
java -jar target\ASCIIPlayer.jar --no-relaunch --seconds 8 --cols 60 --fps 10 clip.mp4
```

Notes:

- **Launching from Explorer / double-click / `javaw`:** if there is no console attached,
  `ASCIIPlayer.jar` starts itself once in a new terminal window (`cmd start` on Windows,
  Terminal.app on macOS, a detected terminal emulator on Linux) and exits; the child owns
  the window. Use `--no-relaunch` (or `ASCII_PLAYER_NO_RELAUNCH=1`) to run in place.
- **Fit vs. wide:** fit mode (default) keeps the video's natural proportions, using all
  the rows the window allows and centring the picture, so nothing looks stretched. Wide
  mode (`W`, `--layout fill` or `--wide`) gives the largest possible picture by filling
  every column and row; in a wide terminal that stretches a portrait clip horizontally.
  The paused HUD shows the current mode next to the column count (`52 cols fit` /
  `120 cols wide`). Terminal fonts differ slightly in width-to-height ratio; if a clip
  still looks a little tall or wide, `+` / `-` or zooming the terminal font is the quickest
  tweak.
- **Clear characters:** the terminal player uses the 10-glyph **Classic** set by default
  (`--palette CLASSIC`), avoiding the noisy wall of 70 detailed glyphs on a full-size
  screen. `--palette PEAK`, `BLOCKS`, `MINIMAL` or `BINARY` are one flag away.
- **HUD overlay:** the status line is drawn on the bottom row only while paused/finished,
  briefly after a key press, and during most of the intro. It does not take a row from the
  picture, so pausing and resuming never resizes or jumps the grid.
- **Smoothness:** terminal output is paced to the video's own frame rate by default
  (`--fps 120` cap, so a 60 fps clip draws every frame like the desktop preview). Very
  large terminals or slower consoles can use `--fps 30`, `--fps 45` or `--color 256` to
  reduce the bytes written per frame.
- **Redirected output:** when stdout is redirected to a file or pipe, the terminal player
  runs in place and writes raw UTF-8 ANSI sequences, so `--seconds N` gives a deterministic
  byte stream for tests or recordings.
- **Windows fullscreen:** `F` injects an `F11` key press into the focused console window,
  which toggles fullscreen in Windows Terminal and current conhost. Set
  `-Dascii.no.f11=true` (or use Linux/macOS) to force the cinema-mode fallback.
- **Colours:** `auto` uses 24-bit truecolor where the terminal is known to support it and
  falls back to the 256-colour palette otherwise; `--color truecolor` or `--color 256`
  forces one.
- **JDK 24+:** add `--enable-native-access=ALL-UNNAMED` before `-jar` to silence the
  native-access warnings printed by OpenCV/JLine/JNA.
- Run `java -jar target\ASCIIPlayer.jar --help` for the built-in usage text.

---

## Run

### Option A – the packaged JAR (recommended)

```powershell
java -jar target\ascii-video-converter.jar
```

Open a clip immediately by passing its path as the first argument, hide the right-hand
options sidebar with `--hide-options`, and export headlessly from the command line:

```powershell
java -jar target\ascii-video-converter.jar "samples\WhatsApp Video 2026-12-21 at 11.14.46 PM.mp4"
java -jar target\ascii-video-converter.jar --hide-options "samples\WhatsApp Video 2026-12-21 at 11.14.46 PM.mp4"
java -jar target\ascii-video-converter.jar --hide-options --video "C:\clips\clip.mp4"

# CLI export (no window): uses the saved desktop settings; format follows the extension
java -jar target\ascii-video-converter.jar --export "out\myvideo_ascii.mp4" "samples\WhatsApp Video 2026-12-21 at 11.14.46 PM.mp4"
java -jar target\ascii-video-converter.jar --export "out\myvideo_ascii.gif" "samples\WhatsApp Video 2026-12-21 at 11.14.46 PM.mp4"
java -jar target\ascii-video-converter.jar --export "out\myvideo_ascii.mp4" "myvideo.mp4" --overwrite
java -jar target\ascii-video-converter.jar --help
```

| Desktop CLI option | Meaning |
|---|---|
| `--hide-options` | Hide the right-hand options sidebar; the viewer card uses the full window width (aliases: `--no-options`, `--hide-sidebar`, `--no-sidebar`, `--hide-controls`, `--clean`, `--minimal`) |
| `--video PATH` | Video file to open immediately; a bare `video.mp4` argument works too (alias: `--open PATH`, `--video=PATH`) |
| `--export PATH` | Headless ASCII export to `.mp4` or `.gif` using the saved desktop settings; no desktop window opens (aliases: `--output PATH`, `-o PATH`, `--export=PATH`) |
| `--format mp4\|gif` | Force the export format; if the output path has no extension the matching one is appended (alias: `--export-format`; only with `--export`) |
| `--overwrite` | Replace an existing export output file (aliases: `--force`, `-y`; only with `--export`) |
| `--reset-settings` | Ignore and delete the saved settings file, starting from built-in defaults (aliases: `--clear-settings`, `--reset-defaults`) |
| `-h`, `--help` | Print the desktop launcher usage and exit |

The desktop window intentionally has **no header, logo, bottom player bar, Upload button or
Export button** — supply the video from the command line (as above) and export with
`--export`. Playback is controlled with `Space` or by clicking the preview (`F11` toggles
fullscreen). The sidebar is still built when hidden, so shortcuts (`Space`, `F11`, `Ctrl+O`,
`Ctrl+E`, `Ctrl+S`) and optional in-window export keep working; only the options panel is
left out of the layout. With `--hide-options` the **Save settings** button is not shown, but
`Ctrl+S` still saves. Running the JAR with no arguments keeps the full desktop UI,
including the sidebar.

#### CLI export details

- `--export` runs without a display (works over SSH/CI) and loads the saved desktop settings
  from the file below, so the exported video matches your saved palette, theme, resolution,
  character size, brightness and contrast. Use `--reset-settings --export ...` to export
  with built-in defaults instead.
- Format: `.mp4` → MP4 video, `.gif` → animated GIF; a path without an extension gets
  `.mp4` by default (or `.gif` with `--format gif`). A mismatched extension such as
  `out.mp4 --format gif` is rejected.
- Existing output is refused unless `--overwrite` is passed; exporting over the input video
  is always refused. Progress is printed to stdout, errors to stderr, and the exit code is
  `0` on success, `1` on export failure, `2` on invalid arguments/output conflicts.
- Export runs headlessly using the same `VideoPlayer.exportAnimation` engine as the GUI:
  MP4 uses OpenCV `mp4v` at up to 60 fps; GIF is sampled to at most 25 fps with real-time
  duration preserved.

#### Saved settings (permanent across launches)

Changes you make in the sidebar are remembered after you save them:

- Click **Save settings** in the sidebar, or press `Ctrl+S`. `Ctrl+S` works even when the
  sidebar is hidden with `--hide-options`.
- The app writes a small `settings.properties` file to the current user's configuration
  directory and loads it at every later launch, before the window is built – so the saved
  palette, theme, resolution, character size, brightness, contrast, loop and intro settings
  apply immediately, with or without `--hide-options`.
- To start fresh, launch once with `--reset-settings` (or delete the file below).

| Platform | Saved settings file |
|---|---|
| Windows | `%APPDATA%\AsciiVideoConverter\settings.properties` |
| macOS | `~/Library/Application Support/AsciiVideoConverter/settings.properties` |
| Linux | `$XDG_CONFIG_HOME/ascii-video-converter/settings.properties` (or `~/.config/ascii-video-converter/settings.properties`) |

For a portable or test setup, point `-Dascii.settings.file=<path>` or the
`ASCII_VIDEO_SETTINGS_FILE` environment variable at a custom file. The terminal player
(`ASCIIPlayer.jar`) does not read this file – it keeps its own CLI defaults (`fit` layout,
Classic palette) unless you pass flags.

On **JDK 24 and newer** you may also add `--enable-native-access=ALL-UNNAMED` to silence
JDK native-access warnings printed by OpenCV:

```powershell
java --enable-native-access=ALL-UNNAMED -jar target\ascii-video-converter.jar "samples\WhatsApp Video 2026-12-21 at 11.14.46 PM.mp4"
```

### Option B – Maven exec plug-in (no packaging step)

```powershell
mvn -q compile exec:java
# or open a clip straight away (quote the whole -Dexec.args argument in PowerShell):
mvn -q compile exec:java "-Dexec.args=samples\WhatsApp Video 2026-12-21 at 11.14.46 PM.mp4"
```

(If you use PowerShell, keep the `-Dexec.args=...` argument in double quotes as shown.)

---

## Run from IntelliJ IDEA

1. Start IntelliJ IDEA → **File ▸ Open…** → select `D:\Ascii video\ascii-video-converter\pom.xml`
   → choose **Open as Project**.
2. Wait for the Maven import to finish (progress bar at the bottom right). IntelliJ creates
   a run configuration named **Main** automatically (`com.asciivideo.Main`).
3. Make sure the Project SDK is **JDK 17 or newer** (**File ▸ Project Structure ▸ Project ▸ SDK**).
4. Open `src/main/java/com/asciivideo/Main.java`, click the green ▶ gutter icon next to
   `main`, and choose **Run 'Main.main()'**.
5. *Optional:* to open a sample clip automatically, edit the run configuration
   (**Run ▸ Edit Configurations… ▸ Main**) and put
   `"samples\WhatsApp Video 2026-12-21 at 11.14.46 PM.mp4"` (including quotes) into
   **Program arguments** (using forward slashes works too). Set **Working directory** to
   the project root. To run the terminal player instead, create a run configuration with
   main class `com.asciivideo.TerminalLauncher` and the same arguments.

> No extra VM options are required: `Main` calls `nu.pattern.OpenCV.loadLocally()`, which
> extracts the correct bundled OpenCV native library from the Maven dependency.
> On JDK 24+ you can optionally add `--enable-native-access=ALL-UNNAMED` to **VM options**.

You can also run from the terminal inside IntelliJ (`Alt+F12`):

```powershell
mvn clean package
java -jar target\ascii-video-converter.jar "samples\WhatsApp Video 2026-12-21 at 11.14.46 PM.mp4"
```

---

## Run from VS Code

1. Install the extensions **Extension Pack for Java** (`vscjava.vscode-java-pack`) and
   **Maven for Java** (`vscjava.vscode-maven`).
2. **File ▸ Open Folder…** → `D:\Ascii video\ascii-video-converter`.
3. Wait for the "Java: Importing Maven project" / build job to finish (the Maven panel in the
   sidebar shows `ascii-video-converter`). If needed run **Java: Clean Java Language Server
   Workspace** and reload.
4. Open `src/main/java/com/asciivideo/Main.java` and click the **Run** lens above `main`
   (or press `F5` with `Main.java` focused).
5. Alternative — run in the integrated terminal:

   ```powershell
   mvn clean package
   java -jar target\ascii-video-converter.jar "samples\WhatsApp Video 2026-12-21 at 11.14.46 PM.mp4"
   ```

*Optional launch configuration.* Create `.vscode/launch.json`:

```json
{
  "version": "0.2.0",
  "configurations": [
    {
      "type": "java",
      "name": "ASCII Video Converter",
      "request": "launch",
      "mainClass": "com.asciivideo.Main",
      "projectName": "ascii-video-converter",
      "cwd": "${workspaceFolder}",
      "args": ["samples/WhatsApp Video 2026-12-21 at 11.14.46 PM.mp4"]
    }
  ]
}
```

and press `F5`. (Remove `args` to start with an empty window.)

---

## Trying the sample video

`samples\WhatsApp Video 2026-12-21 at 11.14.46 PM.mp4` is 368 × 464, 60 fps, 1586 frames
(about 26 s). In PowerShell, quote the path because it contains spaces.

**Desktop app**

1. Start the app with the sample from the CLI:
   `java -jar target\ascii-video-converter.jar --hide-options "samples\WhatsApp Video 2026-12-21 at 11.14.46 PM.mp4"`
   (or start it any GUI way above and press `Ctrl+O` to pick the file).
   There is no loading spinner or *Opening…* text: the pure black preview stays while the
   first frame is decoded, then the **ASCII intro** plays: glyph bubbles drift in from the
   edges,
   converge, and assemble into the first frame. Playback starts automatically right after
   the hand-off, and the window title shows
   `WhatsApp Video 2026-12-21 at 11.14.46 PM.mp4` as soon as the clip is opened. Click the
   preview or press `Space` to skip the intro; `Space` or a click on the preview toggles
   pause/play.
3. Let it run. With **Loop playback** on (default) it restarts seamlessly from the start
   after `00:26`.
4. While it plays (or after pausing), try:
   - the **ASCII intro** controls at the bottom of the sidebar (scroll down): switch it off
     to make videos start instantly, or change **Intro length**, **Characters**,
     **Intro speed**, **Intro density**, **Glyph size** and **Transition smoothness**, then
     stop and replay the video (with the intro enabled, press `Space` after playback ends
     or reopen the clip) to replay the intro with the new look;
   - drag **Resolution** to around 100 or 200 – the grid and render size change instantly;
   - drag **Character size** – characters get taller/shorter without changing the grid;
   - **Palette ▸ Blocks** with **Color theme ▸ Amber CRT**;
   - **Palette ▸ Binary** with **Color theme ▸ Mono White**;
   - **Brightness** / **Contrast** sliders, then **Reset adjustments**;
   - pause with `Space` (or by clicking the preview) and resume the same way.
5. Press `F11` for fullscreen. Click the picture to play/pause, press `Esc` / `F11` or
   double-click to return.
6. Press `Ctrl+O` and open any other clip (AVI, MOV, MKV, …) to confirm other containers
   work; the window title updates to the new file name.
7. Export from the command line (no window): `java -jar target\ascii-video-converter.jar --export "out\sample_ascii.mp4" "samples\WhatsApp Video 2026-12-21 at 11.14.46 PM.mp4"` (use `.gif` for an animated image, `--overwrite` to replace an existing file).
   - The CLI prints `Rendering MP4 frame 123 of 1586` progress lines and exits with `0` on
     success, leaving the partial file removed on failure.
   - At the default 140 columns / 14 px characters the MP4 export is 980×546; the GIF
     export is sampled to 25 fps (real-time duration preserved). Both can take a while for
     this 26-second clip. The export uses your saved settings (or defaults after
     `--reset-settings`).
   - The optional in-window `Ctrl+E` dialog still works as a fallback and shows
     path, format and size with **Done** and **Show in folder** when finished.

> You can also drag a video file from Explorer/Finder straight onto the app window.

**Terminal player**

```powershell
java -jar target\ASCIIPlayer.jar "samples\WhatsApp Video 2026-12-21 at 11.14.46 PM.mp4"
```

Watch the glyphs fly in from every edge, ripple and settle into the first frame, then
play. While it runs try `Space` (pause/resume or skip the intro), `R` (restart with the
intro), `W` (wide/fit layout), `+` / `-` (resolution), `F` (fullscreen on Windows, or
cinema mode) and `Esc` (exit). Pausing shows the HUD overlay with time, FPS, column count
and keys. To compare the hand-off with plain playback:

```powershell
java -jar target\ASCIIPlayer.jar --no-intro "samples\WhatsApp Video 2026-12-21 at 11.14.46 PM.mp4"
```

---

## Keyboard & mouse shortcuts

| Input | Action |
|---|---|
| `Space` | Play / pause · skip the intro while it is playing · replay from the end screen |
| `F11` | Enter / exit fullscreen |
| `Esc` | Exit fullscreen (main window) / close pop-ups |
| `Ctrl+O` | Optional in-window fallback: open a video file (primary workflow is the CLI video path / `--video`) |
| `Ctrl+E` | Optional in-window fallback: export the current video via the save dialog (primary workflow is CLI `--export`) |
| `Ctrl+S` | Save current settings for future launches (works with the sidebar hidden too) |
| Click the preview | Play / pause · skip the intro while it is playing |
| Double-click the preview in fullscreen | Exit fullscreen |
| Drag & drop a video onto the window | Open it |

Terminal player (`ASCIIPlayer.jar`):

| Key | Action |
|---|---|
| `Space` | Pause / resume · skip the intro while it is playing · replay from the beginning after the video ends |
| `R` | Restart the intro and video from frame 0 (or retry after a load error) |
| `+` / `=` and `-` / `_` | Increase / decrease the ASCII resolution |
| `W` | Toggle fit (natural shape, no stretch; default) and wide (fill the terminal) layout |
| `F` | Fullscreen on Windows consoles (`F11` injection), otherwise cinema mode (no HUD overlay) |
| `Esc`, `Ctrl+C`, `Q` | Exit and restore the terminal |

---

## Palettes and colour themes

| Palette | Characters (dark → bright) | Look |
|---|---|---|
| **Detailed (Peak)** *(desktop default; `--palette PEAK` in the terminal)* | 70 glyphs: space, punctuation, digits, letters then `*#MW&8%B@$` — the full ramp is the `PEAK` string in `Settings.java` | Dense, detailed tonal art like the viral terminal videos |
| **Classic** *(default in the terminal player)* | ` .:-=+*#%@` | Traditional 10-level ASCII shading — bold and clear at full terminal size |
| **Blocks** | space, then `░▒▓█` | Solid terminal block mosaic |
| **Minimal** | ` .+*#@` | Bold, sparse poster style |
| **Binary** | space, then `01` | Matrix-style binary digits |

| Colour theme | Background | Low intensity → high intensity |
|---|---|---|
| **Phosphor Green** *(default)* | `#030806` | deep green `#1C9156` → pale phosphor `#CCFFDF` |
| **Mono White** | `#06080C` | cool grey `#93A1B5` → white `#FFFFFF` |
| **Amber CRT** | `#0B0703` | amber `#C97A1B` → warm glow `#FFE3B0` |
| **Ice Blue** | `#040A10` | steel blue `#2C8FCE` → pale cyan `#D4F3FF` |

The exported animation uses the palette, colour theme, resolution, character size,
brightness and contrast from the saved desktop settings when you run the CLI `--export`
(or the current settings snapshot if you use the optional `Ctrl+E` dialog).

---

## Export formats

| Format | How it is produced | Notes |
|---|---|---|
| **MP4 video** | OpenCV `VideoWriter` with the `mp4v` codec at the source frame rate (capped at 60 fps). | Plays in VLC, browsers, Windows Media Player, etc. If no MP4 encoder is available on the machine, export as GIF with `--export out.gif` (or use the optional `Ctrl+E` dialog). |
| **Animated GIF** | JDK `ImageIO` GIF writer, looping forever (NETSCAPE 2.0 loop extension). | Frame delay is a multiple of 10 ms, so long clips are sampled to at most 25 fps while keeping real-time speed. GIF is limited to 256 colours per frame, so files can be noticeably larger than the MP4 for noisy footage. |

Exports never write to the source file. CLI exports refuse to replace an existing output
unless `--overwrite` is passed; the optional in-window export asks for confirmation and
blocks closing the window while it runs (cancel it first).

---

## Project structure

```
ascii-video-converter/
├── pom.xml
├── README.md
├── .gitignore
├── samples/
│   └── WhatsApp Video 2026-12-21 at 11.14.46 PM.mp4
└── src/main/java/com/asciivideo/
    ├── Main.java              desktop entry point, CLI parsing (open, --hide-options, --export, --format, --overwrite, --reset-settings), OpenCV loader, LAF install, headless export runner
    ├── MainWindow.java        the entire Swing UI (header-less, bottom-player-less viewer, sidebar, dialogs, fullscreen, intro hand-off, export workflow)
    ├── AsciiIntro.java        shared intro data and timeline (Reveal frame analysis, Config, Timeline, wave/ripple/easing constants) + synchronized particle intro engine for the window
    ├── VideoPlayer.java       playback engine: decode thread, frame pacing, FPS meter, looping, rewind, MP4/GIF export
    ├── VideoProcessor.java    OpenCV VideoCapture wrapper: open/reopen, frame reading, metadata, timestamps
    ├── ASCIIConverter.java    grayscale → brightness/contrast → palette LUT → cached glyph atlas → BufferedImage
    ├── Settings.java          UI-agnostic settings model (sliders, palette, theme, loop, intro) with listeners and snapshots
    ├── SettingsStore.java     per-user persistent settings file (load / atomic save / delete, platform config paths, overrides)
    │
    ├── TerminalLauncher.java  terminal entry point (ASCIIPlayer.jar): CLI parsing, usage, console detection, one-time relaunch, JLine raw-key session, JNA console/F11 helpers
    ├── TerminalApp.java       terminal orchestration/state machine: reuses VideoPlayer on the EDT, intro → playback hand-off, keys, layout/resize, HUD, error/retry, timed runs
    ├── TerminalIntro.java     terminal-cell particle choreography driven by AsciiIntro.Timeline / Reveal and the shared wave, ripple and easing constants
    ├── TerminalRenderer.java  ANSI truecolor / 256-colour rendering, palettes/themes, canvas, synchronized updates, message and error screens
    └── TerminalOptions.java   parsed command-line options for the terminal player
```

The desktop GUI and the terminal player share the same `VideoPlayer`, `VideoProcessor`,
`ASCIIConverter`, `Settings` and `AsciiIntro` code; the terminal classes only add a
terminal-native intro renderer, an ANSI screen renderer and the console launcher.

### How it works

1. **Decode** – `VideoPlayer` runs a single background decode thread per opened clip. A
   dedicated `VideoProcessor` reads frames one by one and timestamps them.
2. **Convert** – each frame is converted to grayscale, resized to the character grid
   (`columns` wide, rows derived from the video aspect ratio and character aspect ratio — or
   an explicit row count when the terminal player's wide layout fills the terminal),
   adjusted with `convertTo` (contrast ×, brightness +) and looked up in a 256-entry LUT
   built from the selected palette ramp.
3. **Render** – `ASCIIConverter` keeps a cached atlas of anti-aliased glyph coverage masks
   for the current font (Consolas or a detected monospace fallback) and size, and rasterises
   each frame into reusable `BufferedImage` buffers with the theme's dim→bright colour ramp.
4. **Intro** – when the intro is enabled the player freezes on frame 0. `AsciiIntro.revealFrom`
   snapshots that rendered frame together with every non-space cell's target glyph, theme
   colour and exact pixel position (derived from the converter's own cell metrics). Every
   particle gets a pre-planned birth wave, curved flight to a floating anchor, gentle drift
   modulated by a shared inward radial ripple, and finally a staggered curved convergence
   onto its target cell, where it swaps to the target glyph and cross-fades to the target
   colour. The rendered frame fades in underneath and the final state reproduces
   `PreviewPanel`'s own video painting pixel for pixel; the intro loop runs on its own
   Swing `Timer` with delta-time steps and the player resumes from the same frame 0.
5. **Present** – the latest frame is handed to the EDT through a Swing `Timer` ticker, which
   drops stale frames and repaints the preview. `PreviewPanel` scales the image smoothly to
   fit the available space; there is no bottom transport bar, so the preview uses the whole
   viewer card.
6. **Re-configure live** – slider/selector changes mutate `Settings`; the player re-converts
   and re-renders the last decoded source frame with the new configuration without seeking, so
   the preview updates instantly even while paused (and mid-intro, where a re-render of
   frame 0 re-targets the cloud).
7. **Export** – `VideoPlayer.exportAnimation` re-opens the source in a `SwingWorker`, walks
   through the frames with the settings snapshot, converts/renders and encodes to MP4 or GIF,
   reporting progress and honouring cancellation.
8. **Terminal pipeline** – `TerminalLauncher` parses options, ensures OpenCV is loaded, opens
   a JLine terminal (raw keyboard input, UTF-8 output) and runs `TerminalApp` on the EDT. The
   app reuses `VideoPlayer` exactly like `MainWindow` does: it loads with `autoPlay=false`,
   receives frame 0, builds an `AsciiIntro.Reveal` from `AsciiIntro.revealFrom`, and drives
   `TerminalIntro` with the shared `AsciiIntro.timelineFor` parameters. `TerminalIntro`
   writes glyphs and packed 24-bit colours into a `TerminalRenderer.Canvas`; `TerminalRenderer`
   converts one canvas into a single ANSI update (cursor-addressed rows, truecolor or
   256-colour escapes, HUD overlay on the bottom row when paused or early in the intro;
   the overlay is cleared before the intro hand-off). The intro is paced against elapsed
   time and the output frame cap; when it ends, `TerminalApp` renders `lastFrame` (frame 0)
   through the normal
   `TerminalRenderer.renderVideo` path, so the last intro canvas equals the first playback
   canvas byte for byte, then resumes `VideoPlayer`. Layout is recomputed on terminal resize
   from the converter's own cell metrics; keys are dispatched to the EDT; errors from the
   player are drawn as a friendly full-screen message with retry/exit hints.

---

## Troubleshooting

| Problem | Solution |
|---|---|
| `OpenCV could not be loaded` dialog at start-up | Run the packaged JAR with `java -jar target\ascii-video-converter.jar` (it bundles the native libraries). If running from an IDE, re-import the Maven project so `org.openpnp:opencv` is on the classpath, and avoid an old `target/` from another machine. |
| `Could not open the video file` | The file may be corrupt or use a codec OpenCV's bundled FFmpeg build cannot decode. Try re-encoding it, or test with a file from `samples\`. |
| MP4 export fails | Some OpenCV builds/OS combinations lack an `mp4v` encoder. Export as **Animated GIF** instead with `--export out.gif` (or choose the GIF filter in the optional `Ctrl+E` dialog). |
| Playback feels slow | Rendering cost grows with **Resolution**; lower it (e.g. 90–110 columns) on integrated graphics or remote desktops. Close other CPU/GPU-heavy apps. The converter runs on background threads, but the display refresh happens on the Swing thread. |
| Intro motion feels choppy | The intro renders on the Swing thread with Java2D. Lower **Characters** (e.g. 500–700) or **Intro density**, or switch **ASCII intro** off for instant playback. On remote desktops / VMs without GPU acceleration software rendering caps the frame rate. |
| I want videos to start instantly | Turn off the **ASCII intro** toggle in the sidebar; the intro is skipped and frame 0 is shown immediately. Existing settings apply from the next open or replay. |
| First frame takes a moment to appear | Videos open directly with no loading screen or *Opening…* text: the pure black preview (or the previous picture) simply stays while OpenCV opens the container and decodes the first frame; large or network-hosted files are slower. With the intro enabled, the first frame then serves as the intro's target before playback starts. |
| JDK prints native-access warnings to the console | Add `--enable-native-access=ALL-UNNAMED` to the `java` command (JDK 24+). These warnings are harmless. |
| `mvn` not recognised in PowerShell | Use Maven from your IDE, add Maven's `bin` folder to `PATH`, or run `mvn.cmd` with its full path. |
| App window appears on a different screen / is tiny | The window opens centred on the primary monitor and clamps itself to the usable desktop area (min. 1180×700). Use `F11` for fullscreen on the current monitor. |
| Terminal: `F` does not make the window fullscreen | On non-Windows systems use the terminal's own fullscreen shortcut (the player already fills the terminal). On Windows, `F` sends `F11` to the focused console window; if that is unavailable it toggles cinema mode (no HUD overlay) instead. |
| Terminal: the picture looks noisy / hard to read | The terminal player defaults to the clear 10-glyph Classic set; make sure `--palette PEAK` is not forcing the dense 70-glyph ramp. Fewer glyphs and more colour contrast read more clearly at full terminal size. To make the terminal text itself larger, zoom the terminal (Windows Terminal: `Ctrl+=` / `Ctrl+scroll`). |
| Terminal: colours look wrong / only 256 shades | Use Windows Terminal or a truecolor-capable terminal, or force a mode with `--color truecolor` / `--color 256`. In `auto`, `COLORTERM=truecolor/24bit`, `WT_SESSION`, `TERM_PROGRAM` and `TERM=xterm-256color/kitty/…` are detected. |
| Terminal: "terminal window is too small" | The player needs at least 44 × 12 characters. Enlarge the window or reduce the terminal font size. |
| Terminal: nothing happens when launched from Explorer / no console | The launcher tries to open a dedicated console window. If that is not possible, run `java -jar target\ASCIIPlayer.jar video.mp4` from `cmd`, PowerShell or Windows Terminal; use `--no-relaunch` to keep everything in the current process. |
| Terminal: no keyboard response in a script | When input is redirected the player reaches end-of-input and exits unless `--seconds N` was passed. Run interactive playback in a real terminal. |
| Terminal: JDK 24+ prints native-access warnings | Add `--enable-native-access=ALL-UNNAMED` before `-jar`; the warnings from OpenCV, JLine and JNA are harmless. |

---

## Notes

- No video data leaves your machine: decoding, rendering and export are fully local.
- Supported inputs are whatever OpenCV's bundled FFmpeg/MSMF can decode — in practice
  H.264/AAC MP4, MPEG-4-part-2 AVI, MOV, MKV and WEBM clips are the most common.
- The GUI and the terminal player are independent entry points in the same JAR set:
  `java -jar target\ascii-video-converter.jar [video]` opens the desktop app, while
  `java -jar target\ASCIIPlayer.jar [options] video` plays in the terminal with no windows.
- The terminal player uses `java.awt.headless=true`: no Swing window, tray icon or taskbar
  entry is created; Swing is used only as the event/timer thread that `VideoPlayer` already
  expects.
- The project intentionally has no test-framework dependency; run the sample clip in both
  modes (and `java -jar target\ASCIIPlayer.jar --help`) to verify decoding, the intro
  hand-off, looping, live controls, fullscreen and export end to end.
