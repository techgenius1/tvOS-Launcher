# tvOS Launcher (`v2.5.0`)

> 🇹🇷 **Türkçe dokümantasyon ve kurulum rehberi için:** **[README_TR.md (Türkçe)](README_TR.md)**  
> 📦 **Download Latest APK:** **[GitHub Releases](https://github.com/braindeadpt/tvOS-LauncherTuga/releases/latest)**

![tvOS Launcher Header](screenshots_en/Header_EN.jpg)

A fast, lightweight, tvOS 26 & macOS–inspired home screen for Android TV & Google TV — built in pure Java with zero third-party runtime dependencies (**~7.0 MB APK with 20 full languages, `0.0%` background CPU, baked Liquid Glass rendering**). Designed to stay smooth from **Android 6.0 (API 23)** to **Android 14+** even on 1 GB RAM TV boxes while bringing a **resizable Multi-Row Liquid Glass Dock (`50%–150%`, `1–3 rows`) + tvOS 26 Clear Liquid Glass Classic Dock**, **App Lock & Profile PIN Lock (with Boot Lock & Liquid Glass Keypad)**, a **Home Quick Settings Notifications Panel with 1×4 Media Controls**, a **System-Wide All Apps Overlay**, a **macOS 26–inspired Applications Popup**, a **Native Liquid Glass Universal Search & Overlay Search**, rotating **Night Scenes** with **Custom Foreground Depth Cutouts** and **Big Glass Clock or Small Header Clock**, **12 Interactive Home Dashboard Widgets** (including **Memory Cleanup**, **Now in Cinemas**, **Notes & Calendar**, **Bible Verse of the Day**, **Prayer Times**, **Football**, **Cricket**, **Live News**), **Custom Wallpapers (`Single/Multi, Folder Shuffle & Reddit Wallpapers` with Max Resolution option)**, a **Built-In Lock Screen / Idle Screensaver**, an **App Icon Changer & Interactive Icon Editor**, **Automatic GitHub App Updates**, a **built-in PC-free CleanYourTV Debloater**, **Dual-Mode Local ADB (Secure Mode & Android 11+ ADB Wi-Fi TLS/SPAKE2)**, **Recent Apps Switcher (synced with custom names, icons & RAM cleaner)**, **multi-tap (`1x / 2x / 3x`) ScanCode Button Mapper**, and a **1-Click Windows TV Installer**.

---

## ✨ Highlights & Features

- **Native Liquid Glass Universal Search & Home Screen Search Shortcut**
  - Redesigned **Search** in a centered macOS 26–style Liquid Glass modal matching the *Other Apps* UI, complete with voice dictation and keyboard support.
  - Filters **Movies & TV** results to your actually installed streaming apps and active region, plus **Search in Apps** quick launchers and **In-App Results** from installed TV apps' search providers.
  - Toggleable **Search shortcut** button next to the Weather & Control Panel buttons on the Home Screen (**Settings → Home Dashboard / Quick & Home**).

- **Home Dashboard (12 Interactive & Customizable Widgets)**
  - Displays a horizontally scrollable row of Liquid Glass widget tiles with native Liquid Glass detail popups (**Hold OK** on any widget to **Move** or **Disable** directly from the Home Screen, and zero-flash Home button handling):
    - 🧠 **Memory Cleanup**: Live circular usage gauge (`%` ring, used/total memory) with one-tap background app cleanup synchronized with Recent Apps.
    - 🎥 **Now in Cinemas**: Current cinema releases with posters, IMDb ratings, and built-in full-screen trailer playback.
    - 📝 **Notes & Calendar**: Quick TV notes and local / iCal / device Calendar events (with **Vietnamese Lunar Calendar** support when `vi` is active).
    - 📖 **Bible Verse of the Day**: Daily curated verse widget inside the Home Dashboard widgets row with daily midnight/resume refresh (disabled by default alongside Prayer Times; toggleable in Settings).
    - 🕌 **Prayer Times**: Daily schedule (Fajr, Sunrise, Dhuhr, Asr, Maghrib, Isha), live countdown, 10 calculation methods, and **Country/City selector** or **Sync with Weather location** (disabled by default; enable in Setup or Settings).
    - ⚽ **Interactive Football Matches**: Upcoming and live fixtures across global leagues and competitions with dual team logos and D-Pad browsing.
    - 🎬 **Most Watched (Çok İzlenenler)**: Popular and trending movies and TV series across streaming platforms synced with your UI language or custom countries.
    - ⛅ **Weather**: Current temperature, condition, location name, and today's & tomorrow's forecast.
    - 🏏 **Live Cricket Scores**: Real-time international and league cricket match scores and updates.
    - 📰 **Live News**: Curated breaking headlines and top news stories with a **Country selector** (including Vietnam `VN:vi` edition, auto-synced with UI language by default).
    - 🍿 **Top Movies & Series**: Highest-rated trending movies and series recommendations.
  - Fully available and configurable on both **Night Scenes** and **Classic Appearance**.

- **App Lock, Profile PIN & Post-Boot Lock (Liquid Glass Keypad)**
  - **App Lock (`Settings → Apps → App Lock`)**: Set a 4-digit PIN and protect individual apps across Home, Classic Grid, Dock, Recent Apps, All Apps Overlay, Search, and Notifications.
  - **Profile PIN & Boot Lock**: Optional 4-digit PIN per user profile during Initial Setup or in **Settings → People**. Profiles with a PIN require unlocking after boot/reboot and when switching profiles across both Classic and Night Scenes (without re-prompting during normal use or after sleep), rendered on a blurred **Liquid Glass** TV number keypad.

- **Dual Appearance Modes (`Night Scenes` & `Classic`) + Multi-Row Dock**
  - **Night Scenes**: Layered foreground/background depth scenes (*Night*, *Golden Hour*, *Waterline*, *Fog*, *Rainforest Dawn*) or custom wallpapers (including **Custom Foreground PNG Depth Cutouts**) with a giant glass clock (*iPhone Duo*, *iPhone Rounded*, *Tall Glass*) or optional **Small Clock**, personalized greeting, date, live weather, and a dynamically resizing **Liquid Glass Dock (`50%` to `150%`, `1 to 3 rows`)** with smooth squircle icons.
  - **macOS 26 Applications Popup (`Other Apps`), System-Wide All Apps Overlay & Hidden Apps Vault**: Centered frosted-glass Applications modal (also assignable to any remote button via **Button Mapper** as a transparent/blurry **All Apps Overlay** showing all non-hidden apps). Hold **OK** on any app to **Rename**, **Change app icon**, **Move**, **Move to Other Apps**, or **Hide**.
  - **Classic Appearance (tvOS 26 Clear Liquid Glass Dock)**: Crisp `15dp` rounded app tiles, `24dp` spacing, concentric `29dp` translucent optical Liquid Glass dock with specular rim, optional **Compact Square Dock** layout, **Big Clock** with `Left / Center / Right` alignment, and dynamic clock positioning.

- **Expanded Custom Wallpaper Engine (`1–60 Min Intervals` & Max Resolution Option)**
  - **Single & Multi-Wallpaper**: Unlimited wallpaper selection from internal storage or USB drives, custom foreground PNG cutouts, and an optional **Max Native Resolution** mode (`Settings → Appearance & Scenes`) for local and Reddit wallpapers.
  - **Folder Shuffle & Reddit Wallpapers**: Cycle through folders or high-res subreddits with `1–60 minute` intervals and instant "Next Wallpaper" skip.

- **Universal Continue Watching (Enabled by Default)**
  - Enabled out-of-the-box for installed media apps (YouTube, SmartTube, Netflix, Prime Video, Disney+, Apple TV+, HBO Max, Stremio, Nuvio, Lampa, and TV channels) via `TvContract` EPG / Watch Next / Preview channels, `MediaSessionManager`, and notifications, with dock-linked filtering and Stremio/Nuvio popups.

- **Standalone TV Inputs Overlay Panel & Input Manager (`Settings → Control Panel → Inputs`)**
  - Instant input switching overlay with glass UI styling, assignable via Button Mapper or accessible from the Control Panel and Home Dock.
  - **Input Manager**: Hide unused TV/HDMI inputs or assign custom names/labels to any input directly from Settings.

- **Caffeine Mode (`Settings → Advanced`)**
  - Denies Android's idle mode and prevents Android TV's automatic Ambient Mode / screensaver from turning on, keeping your TV awake during long sessions or presentations.

- **Universal Glass Control Panel (`Quick Settings`), Notifications Panel & 1×4 Media Controls**
  - Accessible from the home screen or over **any running app** via Button Mapper with selectable **Blurry** or **Transparent** background modes, vertically centered layout, and top-row `UP` wrap-around to the bottom row.
  - **Notifications Panel (Home Quick Settings)**: View and manage active TV notifications on the left side of Quick Settings, press **Left** again on a focused notification to swipe-delete it, or click the header settings icon to **Hide Apps from Notifications**.
  - **1×4 Media Controls Widget**: Automatically appears below Weather in both Home and Overlay Control Panels during active playback with album art, track info, and Play/Pause-first focus navigation (`|<`, `||`, `>|`). Both Notifications and Media Controls can be toggled in **Settings → Control Panel**.
  - Authentic **Apple TV UI Sound Effects**, **Circular Memory Tile** (tap to clean RAM, hold for Recent Apps), **Configurable Power Tile**, **Extended Weather Panel**, **Inputs**, **Button Mapper**, **Settings**, and **Search**.

- **Recent Apps Switcher Overlay & RAM Cleaner**
  - Open from any app via a mapped remote button or by holding the **RAM** tile in the Control Panel.
  - Displays live memory usage (`RAM used / total`), synchronized custom app names and custom app icons, smooth stacked-deck cards, **DPAD UP** to close individual apps, **Close All**, and foreground app protection when cleaning memory over another app.

- **Multi-Tap Remote Button Mapper, ScanCode Discrimination & 3-Mode Volume Button Hold Fix**
  - Accessibility Service available after user unlock that intercepts remote buttons with independent actions for **Single Tap (1x)**, **Double Tap (2x)**, and **Triple Tap (3x)**, plus **Send Key Code**. Keep Alive can reconnect an enabled service that has failed to bind.
  - **Hardware ScanCode Support & Bluetooth Remote Safety**: Distinguishes buttons that share the same Android keyCode (such as Philips TV *Sources* `scanCode 757` and *Settings* `scanCode 641` on keyCode `#602`) while passing standard gamepad controller buttons and keyboard D-Pad hold inputs through untouched without blocking Bluetooth TV remotes.
  - **Fix Home Button & Instant Boot Priority**: Intercepts Home key presses and launches tvOS Launcher after boot/unlock, without waiting for the OEM launcher.
  - **Universal Volume Button Hold Fix**:
    - **Mode 1 (Standard — Default)**: Smooth volume repeat (`320ms` delay, `85ms` repeat) and instant stopping (`<= 45ms`) on Android 9–14 TVs.
    - **Mode 2 (HY320 / Projector)**: Binder dump watcher with IR pulse-burst handling tailored for Magcubic HY320 and Android 9–12 projectors.
    - **Mode 3 (Onn TV Box)**: Optimized repeat speed and instant release handling specifically tuned for Onn Google TV streaming boxes.

- **CleanYourTV (Beta) — Built-In PC-Free Android TV Debloater & Uninstaller Helper (`Settings → Advanced`)**
  - Downloads the latest **[CleanYourTV](https://github.com/Gathin23/cleanyourtv)** release archive on demand into `Download/cleanyourtv`, extracts TV debloat profiles with a live progress popup, and lets you clean up unneeded model files after selecting your TV to keep storage usage minimal.
  - **Smart OEM Model Detection & ADB Package Similarity Scanner**: Automatically identifies exact or similar models from hardware properties or scans installed vendor packages.
  - **One-Tap Stock Launcher Disabler & Manual Debloater**: Disable stock launchers (*Google TV Home / LauncherX, Android TV Home / Leanback, TCL, Philips, Xiaomi, Sony, Amlogic/Droidlogic*) with safety confirmations and one-tap restore.
  - **Safe Uninstall Helper**: Dedicated **Uninstall tvOS Launcher** option in Advanced Settings that offers to restore debloated apps and re-enable OEM launchers, revokes special permissions cleanly, and opens the system uninstall screen.

- **Settings Backup & Restore (`Settings → System / About / Quick & Home`)**
  - Full backup of launcher preferences, dock order, custom app names, custom icons, button remapping, and scene settings to `Download/tvos-launcher-settings.json`.

- **App Icon Changer & Interactive Icon Editor (`JPG / PNG / ICO`)**
  - Hold **OK** on any app to pick any `.jpg`, `.jpeg`, `.png`, or Windows `.ico` file from internal storage or USB drives with a built-in 14-color rounded-square **App Icon Editor** (live preview, auto edge-color sampling, zoom, and pan).

- **Automatic & Manual GitHub Updates (`Settings → Updates`)**
  - Downloads updates into `Download/tvOSLauncherUpdates` without re-downloading existing files, installs silently via Local ADB (`pm install -r`) in Persistent ADB Mode or via the system PackageInstaller in Secure Mode, and automatically cleans up the update folder on first launch after updating.

- **Dual-Mode Secure Local ADB Setup (with Dynamic Port Discovery & ADB Wi-Fi TLS/SPAKE2)**
  - Automatically scans and connects to your TV's local ADB port (`5555`, `5070`, `adb.tcp.port`) OR pairs natively over **Android 11–14+ Wireless Debugging (ADB Wi-Fi)** using BoringSSL TLS 1.3 + SPAKE2 with guided on-screen pairing.
  - **Secure Mode (Default & Recommended)**: Grants permissions once and immediately closes network ADB (`adb_enabled = 0`).
  - **Persistent ADB Mode**: Keeps network ADB open for runtime debloating, Recent Apps management, and silent background auto-updates.

- **Languages (Full RTL Support for Hebrew & Arabic)**
  - Localized in **English, Turkish, Azerbaijani (Azərbaycan dili), Swedish, Hindi, Spanish, French, German, Italian, Russian, Polish, Portuguese, Brazilian Portuguese (Português do Brasil), Arabic, Japanese, Chinese, Korean (한국어), Hebrew (עברית), and Vietnamese (Tiếng Việt)** with right-to-left UI mirroring for both Hebrew and Arabic.

- **Multi-User Profiles & Live Weather**
  - Up to 3 profiles, each with its own app order, hidden apps, and Continue Watching list, plus a free 5-day weather forecast via Open-Meteo, MET Norway, or wttr.in (no API key required).

- **Ultra-Lightweight, Fast & Legacy Android TV Ready (Android 6.0 – Android 14+)**
  - Pure Android SDK Java — no Gradle, no Kotlin runtime, no AndroidX bloat. Baked Liquid Glass surfaces, lazy Classic view creation, in-place widget refreshes, zero-flash Home presses, and full compatibility from **Android 6.0 (API 23)** up to **Android 14+** TV firmwares.

---

## 📸 Screenshots

### Home Screen, Control Panel & Recent Apps Switcher

| Night Scenes Home & macOS Glass Dock | Glass Control Panel Overlay |
| :---: | :---: |
| ![Home Screen](screenshots_en/Home.png) | ![Control Panel](screenshots_en/controlpanel.png) |

| Recent Apps Switcher & RAM Cleaner |
| :---: |
| ![Recent Apps Switcher](screenshots_en/Recent%20apps.png) |

---

### First-Time Setup Assistant

| 1. Welcome & Language Selection | 2. Profile & Avatar Setup |
| :---: | :---: |
| ![Welcome](screenshots_en/Welcome.png) | ![Profile Setup](screenshots_en/User.png) |

| 3. Appearance Mode (`Night Scenes` / `Classic`) | 4. Weather & Location |
| :---: | :---: |
| ![Appearance Setup](screenshots_en/Apperance.png) | ![Weather Setup](screenshots_en/Weather.png) |

| 5. Easy Setup (Auto ADB) vs. Manual Permissions | 6. Remote Button Mapper Setup (`1x / 2x / 3x`) |
| :---: | :---: |
| ![Complete Setup](screenshots_en/Setup.png) | ![Button Mapper Setup](screenshots_en/buttonmapper.png) |

---

### Home Settings

| Appearance & Scenes (`Dock Size 50%–150%`) | Control Panel (`Quick Settings`) |
| :---: | :---: |
| ![Settings - Appearance and Scenes](screenshots_en/Setting1.png) | ![Settings - Control Panel](screenshots_en/Setting2.png) |

| Button Mapper (`1x / 2x / 3x Tap` & Home Button Fix) | Advanced, ADB Status & Permission Check (`5 / 5`) |
| :---: | :---: |
| ![Settings - Button Mapper](screenshots_en/Setting3.png) | ![Settings - Advanced & ADB](screenshots_en/Setting4.png) |

| CleanYourTV — Disable System Launchers | Automatic & Manual GitHub Updates |
| :---: | :---: |
| ![Settings - Disable System Launchers](screenshots_en/Setting5.png) | ![Settings - Updates](screenshots_en/Setting6.png) |

---

## 🚀 Quick Start (Build & Install)

### Prerequisites
- **JDK 17+** (`javac`, `jar`)
- **Android SDK** with `build-tools;34.0.0` and `platforms;android-34`

### Build on Windows (PowerShell)
```powershell
powershell -ExecutionPolicy Bypass -File .\build.ps1
# Output APK -> build\tvos-launcher-debug.apk
```

### Build on macOS / Linux
```sh
./build.sh
# Output APK -> build/tvos-launcher-debug.apk
```

### 1-Click Windows TV Installer
Double-click [`tools/windows-installer/Install-tvOS-TV.cmd`](tools/windows-installer/Install-tvOS-TV.cmd) to auto-detect TVs on Wi-Fi (`5555` / `5070`), verify TV compatibility (Android 6.0+ / API 23+, TV form-factor, free storage), choose your TV IP/port and default setup options, install the APK, and set Home — or run [`Uninstall-tvOS-TV.cmd`](tools/windows-installer/Uninstall-tvOS-TV.cmd) to cleanly uninstall and restore your TV to its original state.

### Install via ADB
```sh
adb connect <tv-ip>:5555
adb install -r build/tvos-launcher-debug.apk
adb shell am start -n pt.oficinaos.tvlauncher/com.techgenius.tvoslauncher.MainActivity
```

---

## 📚 Documentation

| Document | Description |
|---|---|
| **[Getting started](docs/getting-started.md)** | Install SDK tools, build from source, run on an Android TV or emulator |
| **[Features](docs/features.md)** | Detailed breakdown of launcher features |
| **[Install and set up](docs/install.md)** | Setting as default home screen, ADB permissions, and troubleshooting |
| **[Presentation mode](docs/presentation.md)** | Sending images, videos, and web pages from a browser |
| **[Architecture](docs/architecture.md)** | Code map, zero-dependency build pipeline, and performance design |
| **[Contributing](CONTRIBUTING.md)** | Workflow, code style, design and performance guidelines |

---

## 📋 Requirements

- **Android TV / Google TV 6.0+ (API 23+)**

---

## 🙌 Credits & Acknowledgements

Special thanks to the open-source projects that inspired and contributed to **tvOS Launcher**:

- **[Hume Launcher](https://github.com/petrobot-admin/hume-launcher)** by [@petrobot-admin](https://github.com/petrobot-admin) — Foundation for the zero-dependency Android TV Java architecture, Classic home layout, and system integrations.
- **[Couch TV](https://github.com/Seagey/couch-tv)** by [@Seagey](https://github.com/Seagey) — Design and inspiration for the Night Scenes depth wallpapers, giant glass clock, and glassmorphic Home Settings UI.
- **[CleanYourTV](https://github.com/Gathin23/cleanyourtv)** by [@Gathin23](https://github.com/Gathin23) — Community-curated Android TV / Google TV debloat profiles (`examples/`) and safety guidelines powering the built-in CleanYourTV (Beta) debloater.
- **Inter Typeface** (SIL Open Font License 1.1) & **Project Nayuki QR Code Generator** (MIT License).
- Weather data powered by **Open-Meteo**, **MET Norway**, and **wttr.in**.

---

## 📄 License

Licensed under the **Apache License 2.0** — see [LICENSE](LICENSE) and [NOTICE](NOTICE) for details.
