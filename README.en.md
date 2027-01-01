![LiteControl](pic/banner-en.webp)

# <picture><source media="(prefers-color-scheme: dark)" srcset="pic/brand-cast-dark.webp"><img src="pic/brand-cast-light.webp" width="44" align="top" alt="LiteControl brand mark animation"></picture>&nbsp;&nbsp;LiteControl

[简体中文](README.md) | **English**

LiteControl is an **Android-to-Android remote control** app that connects to another phone or tablet over Wireless ADB (LAN) or USB, focusing on low-latency A/V sync, multi-device and multi-window concurrency, and desktop-style app management on resident virtual displays.

- **Compact**: Lightweight APK with no native libraries, requiring only Android 5.0 (API 21) or later
- **Low-latency A/V sync**: **H.264 / H.265 / AV1** video codecs with audio streaming, audio-clock sync, and lag catch-up; four selectable decoder modes (HW-first, SW-first, HW-only, SW-only)
- **Mirror + Desktop Cast modes**: Full main-screen mirroring, or an independent resident virtual display with a native-feeling "Desktop Cast" launcher — app list, favorites, recents cards, and virtual display management in one place
- **Resumable sessions & decoupled cleanup**: Closing a cast only disconnects the video stream without destroying the virtual display; idle displays are released after a default 15 minutes without killing apps (tasks return to the main display and keep running)
- **Liquid Glass UI**: New light/dark palettes with aurora ambient backgrounds, frosted glass cards, capsule buttons and segmented controls, custom liquid switch drawables, unified rounded bottom sheets, and an immersive transparent status bar on standard pages
- **Built-in APK tools**: Push APKs directly to the target, export target APKs as files or pull and install them locally; import/export device configs via file or clipboard, plus batch multi-select management
- **Flexible windows & power automation**: Switch freely between Fullscreen and resizable floating Small windows; theme-aware floating nav capsule with edge snapping and idle fade; built-in keep-awake-with-screen-off helper and power automation

## Screenshots

### Light & Dark Themes
<img src="screenshots/en/overview-themes.webp" alt="Light theme home, dark theme home, parameters and settings" width="100%"/>

### Core Features
<img src="screenshots/en/features-multiwindow.webp" alt="Desktop cast, control panel, small window, recents, app tools and device info" width="100%"/>

### Landscape Mode
<img src="screenshots/en/landscape.webp" alt="Landscape parameters, settings, desktop grid, panel menu, small window and performance HUD" width="100%"/>

## Features

### Liquid Glass UI & Immersive System Bars
- **Aurora backdrop & frosted components**: Light and dark palettes in `ui_colors.xml` (with night-specific tokens) over an aurora gradient root background. Cards use 22dp rounded translucent glass with a specular border; buttons, segmented controls, inputs, and value chips share a unified capsule language.
- **Liquid switch & bottom sheets**: Custom-drawn capsule track with a white circular thumb supporting instant ON/OFF/disabled state updates. Bottom sheets use an opaque 28dp rounded surface, capsule footer buttons, and smooth drag-down/back/outside dismissal animations.
- **Immersive status bar**: Standard pages (Home, Parameters, Settings, Appearance, Local IP) use a fully transparent status bar with the aurora background extending behind the clock and battery icons. Content is padded below the status bar inset automatically, and status bar icon colors follow the theme.
- **Dedicated appearance settings**: Choose Light, Dark, or Follow system, with an optional OLED pure-black mode and instant theme switching.

### Home & Device Management
- **Two-button device card**: **`镜像` (Mirror)** streams the main screen directly, **`桌面投屏` (Desktop Cast)** starts a new independent desktop session; tapping the card body resumes the previous desktop session (or creates one if none exists).
- **Active session cards**: Ongoing background casts appear above the device list with live bitrate and status capsules, a one-tap **Return** action and a close button, with smooth expand/collapse transitions.
- **Three ways to add devices**: Tap **`+`** at the top right (or **Add device** on empty state) to open the add sheet with three tabs:
  - **Direct port** (`端口直连`): Enter IP and port (or `IP:port` in one field), with manual **Scan LAN** for devices with port `5555` open;
  - **Wireless debugging** (`无线调试`): For Android 11+ pairing — enter `IP:pair_port` and the 6-digit pairing code to **Pair & add**, automatically pairing and resolving the connection port (with advanced manual connection-port override);
  - **Local USB** (`本机 USB`): Connect an authorized USB device (with one-tap assistance to enable port-based ADB).
- **Card menu & sorting**: Tap `⋮` or long-press a card for its bottom sheet (Edit config, Install APP, Send file to device, Background resident apps management, Clone device config, confirmed Delete, etc.). Sort mode supports drag or move up/down buttons.
- **Backup & restore**: Export/import device lists via file or clipboard, with **Merge** (deduplicated by UUID) or **Overwrite** modes.

### Desktop Cast: Resident Displays, Recents & App Management
- **Independent resident launcher**: Runs on a dedicated resident virtual display without taking over the target's main screen. App list supports **Favorites**, **All apps**, **keyword search**, cached instant rendering, and on-demand icon loading.
- **Tap to open an app fullscreen**: Tapping an app opens it inside the current desktop session. The host window stays in immersive fullscreen — local status bar and navigation bar hidden and content filling edge-to-edge with no top inset band.
- **Recents / multitasking layer**: Open the **Recents** card view with video-proportional card scaling, downward drag damping with spring-back, and upward swipe-to-dismiss. The header shows a live memory summary (this display / used / total) and **Clear all**; card data shares a single task parser with the virtual display manager.
- **Rich long-press & app menus**: Long-press an app for a bottom sheet with Favorite/Unfavorite, **Multi-select mode** (batch favorite/export/install), copy package ID, export APK to controller, or pull and install locally. The **Extended display manager** sheet lists all virtual displays with their running tasks and supports force-closing displays (cleanly ending active casts before releasing the display).
- **Residency & cleanup rules**: Closing a desktop cast disconnects only the scrcpy stream; the virtual display stays resident for 15 minutes for instant re-entry. Idle timeout release or manual display cleanup releases only the display container — apps move back to the target's main display background instead of being force-stopped (explicit "end background apps" actions remain available).
- **Landscape grid**: Landscape desktop expands into a multi-column app grid while keeping the floating nav capsule.

### Detailed Parameters & Power Automation
- **Grouped parameter page**: Options organized into **Basics (`基础与行为`) / Media (`投屏与画质`) / Power (`电源操作`)** groups — capsule tabs at the top in portrait and a 182dp left category rail in landscape. Switching groups never loses unsaved edits; a capsule Save button and a confirmed **Reset to default** action sit at the bottom.
- **Quality & codec**: Max size, max FPS, bitrate, H.264 / H.265 / AV1 codecs, HW/SW decoder mode, audio, drag-to-resize virtual display, custom width/height/PPI (one-tap fill with local values), and bottom-sheet option pickers.
- **Keep-awake with screen off & reliable touch**: Built-in target-side `ScreenOffControl` helper refreshes `userActivity` periodically when turning the physical panel off so the system never enters Doze and drops injected touches. Screen state is determined from real SurfaceFlinger `powerMode` to avoid the "turning backlight on gets immediately turned back off" bug.
- **Power automation**: Wake / screen-off-on-connect, wake/sleep and lock/unlock after connect or on disconnect, configurable delays, and auto-reconnect on unexpected drops; backlight and screen toggles are directly accessible in the cast panel.

### In-Cast Control Experience
- **Unified floating nav capsule** (shared visual design across Fullscreen, Desktop Cast, and SmallView):
  - Frosted glass capsule following the theme (light glass with dark icons in light mode, dark glass with light icons in dark mode) with 5 icon buttons: **Hide / snap to edge, Back, Home, Recents, Menu (`⋮`)**.
  - Draggable, snaps to left/right edges into a compact edge handle (draggable along the edge, tap to restore, theme-aware surface and primary arrow for contrast), and fades to semi-transparent (`0.34` alpha) after 3 seconds of inactivity before restoring on touch.
  - Fullscreen and Small windows stay in immersive fullscreen with local system status bar and navigation bar hidden.
- **Liquid Glass grouped control panel** (opened via the capsule's menu button or top handle):
  - `304dp` wide, 20dp rounded frosted glass popup centered horizontally above the bottom capsule, with high enough glass opacity so background app icons never bleed through text. Tapping outside the panel and capsule dismisses it.
  - **Identical layout in portrait and landscape**: Landscape does not use segmented filters (`Window / Performance / Navigation`) — both orientations show the same **two groups of 6 rounded squircle tiles** stacked vertically (icon above label, equal-weight columns):
    - **Window mode**: `切换小窗 / 全屏` (Switch to small window / Fullscreen, label swaps with state), `最小化` (Minimize), `关闭投屏` (Close cast — soft red danger tile).
    - **Display & device**: `旋转屏幕` (Rotate screen), `电源键` (Power key), `关闭背光 / 开启背光` (Turn backlight off/on — highlighted accent tile while backlight is on, with live state hint).
  - **No bottom "Navigation & apps" group inside the panel** — Back, Home, and Recents live exclusively on the floating nav capsule.
  - Header shows device name and cast mode, green connection dot, live FPS/bitrate metrics, and a top-right close button.
- **Floating Small window (SmallView)**: Top handle (drag to move, tap to toggle menu with a slim 16dp touch zone so buttons aren't blocked), in-window floating capsule, proportional resizing with crash-proof EXACTLY measurement, and a unified single-row top bar (device name, battery/screen status, search, virtual display manager, refresh) with an expandable full-width search bar.
- **Concurrent instances**: Multiple independent casting windows or small windows on the same target device never overwrite each other's configs. Some app actions support **Open in independent small window**, launching a brand-new isolated instance.

### Customizable Performance HUD
- **Dark rounded glass card**: Aligned "label + monospace value" rows (highlighted FPS) with toggleable titles.
- **Rich metrics**: Local stream/decode stats (FPS, bitrate, resolution, codec, HW/SW mode, decode latency, dropped frames, errors, decoder name) and on-demand remote stats (CPU, memory, battery, temperature, charging, Wi-Fi RSSI, ping), with localized labels.
- **Multi-scene mounting & position memory**: Works in Fullscreen, Desktop Cast, and Small windows (docks below the search bar on the right in Desktop Cast by default and detaches from anchor once dragged), remembers positions, and runs independently from the decode pipeline.

### Settings & Utilities
- **Clean categorized settings**: Categories plus Appearance and a **Permissions & keep-alive** checker page (battery whitelist, OEM autostart/battery-kill guides, overlay and runtime permission status). Landscape Settings uses a left category rail.
- **Keep-screen-on policy**: Unified controls across Fullscreen and Small window modes with configurable idle timeout.
- **Utilities & in-app updates**: View and copy local IP addresses (portrait and landscape friendly), analyze and clear caches by source, and check for updates against `smanx/litecontrol` GitHub Releases (GitHub original URL plus mirror speed-test selection, automatic download/install, and multi-release aggregated changelog sheet).

## Getting Started

### 1. Prepare the Target Device
1. Enable **Developer options → Wireless debugging** on the target (or enable network ADB via USB once so port `5555` listens).
2. Keep both devices on the same Wi-Fi/LAN, or connect them with a USB cable.

### 2. Add a Device
- Tap **`+`** at the top right of the home page:
  - Choose **Direct port** (`端口直连`) for an IP/port device (or `IP:port`), optionally using **Scan LAN**;
  - Choose **Wireless debugging** (`无线调试`) on Android 11+ to pair with `IP:pair_port` and the 6-digit pairing code.
- For direct connections, tap **Connect & add** (`连接并添加`) to save and test back to Home, or **Save & configure** (`保存并配置`) to jump straight into parameters.
- Accept the **Allow USB/wireless debugging?** prompt on the target device on first connect.

### 3. Cast & Control
- Tap **镜像 (Mirror)** on the card to stream the main screen directly, or **桌面投屏 (Desktop Cast)** to enter the independent desktop (or tap the card body to resume the desktop session).
- Tap **`⋮`** on the floating capsule (or the top handle in Desktop/Small windows) to open the centered control panel; tap outside it to dismiss.
- Back, Home, Recents, and hiding the nav capsule are handled on the bottom floating capsule. Pressing Back on the desktop home screen only shakes the app icons instead of exiting the session, preventing accidental disconnects.

## Download & Requirements
- GitHub Releases: <https://github.com/smanx/litecontrol/releases>
- Repository: `git@github.com:smanx/litecontrol.git` (<https://github.com/smanx/litecontrol>)
- Requirements: Controller on Android 5.0 (API 21)+; target on Android 5.0 (API 21)+ (advanced virtual display or audio features depend on the target Android version).

## Building

The Android project lives in the `easycontrol/` subdirectory and builds with the Gradle Wrapper — no AppCompat or Material library dependencies.

**Clone**
```bash
git clone git@github.com:smanx/litecontrol.git
cd litecontrol/easycontrol
```

**Requirements**
- JDK 17 or newer (AGP 8.2.2)
- Android SDK 34 with matching Build-Tools
- Set `sdk.dir=<your Android SDK path>` in `easycontrol/local.properties`

**Command-line build**
```bash
# Run from litecontrol/easycontrol

# Debug APK
./gradlew assembleDebug

# Release APK (unsigned output in app/build/outputs/apk/release/)
./gradlew assembleRelease
```
You can also open `easycontrol/` directly in Android Studio. Release builds automatically compile and bundle the server component into `res/raw`.

## Feedback

Found a bug or have a feature suggestion? Open an issue on GitHub:
<https://github.com/smanx/litecontrol/issues>

## License & Acknowledgments

- Licensed under **GPL-3.0** — see [`LICENSE`](LICENSE).
- Early codebase derived from the open-source [Easycontrol](https://github.com/mingzhixian/Easycontrol) project and now maintained independently; thanks to its original author and the open-source community.
- ADB protocol reference: [adbDocumentation](https://github.com/cstyan/adbDocumentation).
