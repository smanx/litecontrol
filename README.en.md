# LiteControl

[简体中文](README.md) | **English**

LiteControl is an **Android-to-Android remote control** app that connects to another phone or tablet over Wireless ADB (LAN) or USB, focusing on low-latency A/V sync, multi-device and multi-window concurrency, and flexible single-app sessions.

- **Compact**: APK under 1 MB, requiring only Android 5.0 (API 21) or later
- **Low-latency A/V sync**: **H.264 / H.265 / AV1** video codecs with audio streaming, audio-clock sync, and lag catch-up; four selectable decoder modes (HW-first, SW-first, HW-only, SW-only)
- **Multi-device & multi-window**: Control multiple phones simultaneously, or stream the same phone into several independent windows at once (Mirror, Extended display, or Single app), each running with isolated settings
- **Single-app isolation & resumable sessions**: Per-app isolated configs; on disconnect, an app can keep running on its fixed-resolution resident virtual display and resume right where you left off—no restart (configurable keep-alive duration and max count)
- **Built-in APK tools**: Push APKs directly to the target, export target APKs as files or pull and install them locally; import/export device configs via file or clipboard
- **Flexible windows & power automation**: Switch freely between Fullscreen, resizable floating window, and Mini bubble with edge snapping and idle fade; automatic wake, backlight, lock/unlock, and reconnect on connect or disconnect

## Screenshots

| Home (Quick Cast) | LAN Scan | App Menu | Device Console |
| :---: | :---: | :---: | :---: |
| <img src="screenshots/en/home.png" alt="Home" width="200"/> | <img src="screenshots/en/lan-scan.png" alt="LAN Scan" width="200"/> | <img src="screenshots/en/app-menu.png" alt="App Menu" width="200"/> | <img src="screenshots/en/device-console.png" alt="Device Console" width="200"/> |
| **Device Settings** | **Floating Window** | **Cast Control Menu** | **Performance HUD** |
| <img src="screenshots/en/device-settings.png" alt="Device Settings" width="200"/> | <img src="screenshots/en/small-window.png" alt="Floating Window" width="200"/> | <img src="screenshots/en/cast-menu.png" alt="Cast Control Menu" width="200"/> | <img src="screenshots/en/cast-hud.png" alt="Performance HUD" width="200"/> |

## Features

### Clean Home & Device Management
- **One-tap quick casting**: Mirror, Extend, or Single app buttons right on each device card; tap the card body to open the device console.
- **Active session card**: Ongoing background casts appear on the home page with **Open** (return to stream) and **Close** (disconnect) actions.
- **Three ways to add devices**: Tap **`+`** (top right) to open the manual add sheet — it never auto-scans. Enter Wireless ADB details (supports `IP:port`), tap **Scan LAN** manually when needed, or switch to the **USB** tab for wired devices.
- **Card menu & sorting**: Tap `⋮` or long-press a card for its bottom-sheet menu (Edit settings, Send file, Reset resolution, Clone, confirmed Delete), or tap **Sort** to drag-and-drop handles into your preferred order.
- **Backup & restore**: Export/import device lists via file or clipboard, with **Merge** (deduplicated by UUID) or **Overwrite** modes.

### Three Cast Modes & Device Console
- **Mirror screen**: Full duplicate of the target display with resolution adaptation.
- **Extended display**: Independent virtual display without taking over the target's main screen.
- **Single app**: Stream one specific app, with **Favorites**, **Recent**, instant keyword search, and **per-app custom configs** isolated by device and package.
- **Concurrent instances**: Run multiple independent casting instances on the same target device at once.
- **Built-in APK tools**: Push and install an APK onto the target (from a local file or an app installed on the controller), export an APK from the target as a file, or pull and install it locally.
- **Seamless app switching**: Switch target apps on the fly during Single app or Extended display sessions.

### Detailed Parameters & Power Automation
- **Grouped settings tabs**: Config options organized into **Basics / Media / Power** tabs that never lose unsaved edits when switching tabs.
- **Quality & codec**: Max size (follow resolution or custom pixels), max FPS, bitrate, H.264 / H.265 / AV1 codecs, HW/SW decoder mode selection, audio, drag-to-resize virtual display, and custom width/height/PPI (one-tap fill with local values).
- **Power & key automation**: Wake/light-off on connect, and ADB wake/sleep, lock/unlock after connect or on disconnect (mutually exclusive pairs) with adjustable execution delays, plus auto-reconnect on unexpected drops.

### In-Cast Control Experience
- **Grouped floating card menu**: Text-labeled grouped control card (Window / Display & device / Navigation & apps) so you never have to guess icons.
  - Window: To single app (mirror only), Minimize, switch Window/Fullscreen, Close cast.
  - Display & device: Rotate, Auto-rotate toggle, Power, Light off.
  - Navigation & apps: Back, Home, Recents, Hide/Show nav, plus Switch app at the end in non-mirror modes.
- **Flexible entry points**: Bottom-left menu key with balanced back/home/recents spacing when the nav bar is shown, or a draggable blue floating button when the nav bar is hidden.
- **Edge snapping & idle fade**: Floating buttons snap into `16×44dp` edge strips near screen edges (3 dots on fullscreen entry, bar indicator on Mini) and turn semi-transparent after 3 seconds of inactivity; tap to restore.
- **Flexible view modes**: Switch freely between Fullscreen, resizable/movable floating Small window, and background Mini two-button bubble.

### Customizable Performance HUD
- **Modern dark rounded panel**: Vertical layout with aligned labels and monospace values (blue FPS highlight), or horizontal capsule bar with separators.
- **Rich metrics**: Local stream/decode stats (FPS, bitrate, resolution, codec, HW/SW mode, decode latency, dropped frames, errors, decoder name) and on-demand remote stats (CPU, memory, battery, temperature, charging, Wi-Fi RSSI, ping), all with localized labels.
- **Draggable & position memory**: Independent saved positions for vertical and horizontal modes, toggleable label titles, running independently from the decode pipeline.

### System & Utilities
- **Keep-screen-on policy**: Unified card for Fullscreen, Floating window, and Floating button modes, **off by default on fresh installs**; configurable idle timeout (≥10 seconds) when keep-awake is off.
- **Utilities**: View & copy local IP addresses, analyze and clear caches by source, and check for updates against `smanx/litecontrol` GitHub Releases.

## Getting Started

### 1. Prepare the Target Device
1. On the target Android device, enable **Developer options → Wireless debugging** (or enable network ADB over USB once, listening on default port `5555`).
2. Keep both devices on the same Wi-Fi/LAN, or connect them directly with a USB cable for wired ADB.

### 2. Add a Device
- Tap **`+`** at the top right of the home page to enter the IP and port manually (or `IP:port` directly in the address field). Alternatively, tap **Scan LAN** inside the sheet to search for devices with port `5555` open on your network.
- Tap **Add** to save and return to Home, or **Save & configure** to save and jump straight into device parameters.
- On the first connection, accept the **Allow USB/wireless debugging?** prompt on the target device.

### 3. Cast & Control
- Tap **Mirror / Extend** on the card to start casting immediately, or **Single app** to pick an app first. Tap elsewhere on the card to open the console for all apps and APK tools.
- During casting, tap the bottom-left **`⋮`** (when the nav bar is visible) or the floating circle button to open the grouped control card.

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

# Debug APK (ready to install and run)
./gradlew assembleDebug

# Release APK (unsigned output in app/build/outputs/apk/release/, sign it yourself before installing)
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
