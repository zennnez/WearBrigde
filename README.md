<div align="center">

# WearBridge

**Bring Samsung-exclusive Galaxy Watch ecosystem features to Xiaomi and other non-Samsung Android phones: bidirectional DND, Sleep & Theater mode sync, Alarm / Timer / World Clock / Calendar integration, headless 21-category Health data bridge, 9 Samsung ecosystem unlocks, WatchLink privileged watch toolkit & wireless APK installer, watch voice recorder & remote camera with live preview, system Bluetooth battery & HyperOS focus notifications, DexKit multi-version static compatibility diagnostics, Root Wi-Fi sync, and process keep-alive.**

A modern all-in-one companion suite built with **LSPosed (libxposed API 102+)** and **[miuix](https://github.com/compose-miuix-ui/miuix)**.

![Android](https://img.shields.io/badge/Android-14%2B-3DDC84?logo=android&logoColor=white)
![libxposed](https://img.shields.io/badge/libxposed-API%20102%2B-blue)
![Kotlin](https://img.shields.io/badge/Kotlin-2.5-7F52FF?logo=kotlin&logoColor=white)
![Jetpack Compose](https://img.shields.io/badge/UI-miuix%200.9.4-4285F4)
[![License: CC BY-NC-SA 4.0](https://img.shields.io/badge/License-CC%20BY--NC--SA%204.0-lightgrey.svg)](LICENSE)
[![Release](https://img.shields.io/github/v/release/799953468/WearBrigde?include_prereleases)](https://github.com/799953468/WearBrigde/releases)

</div>

---

## Overview

When using a Galaxy Watch on non-Samsung phones (such as Xiaomi HyperOS, OnePlus, ColorOS, or Pixel), Galaxy Wearable plugins, Samsung Health, Samsung Health Monitor (SHM), and Samsung Pay Gear check the device manufacturer and region, silently disabling many native integration features.

**WearBridge** bridges system-level protocols via LSPosed hooks without modifying the system framework, restoring the full Galaxy Watch ecosystem experience on non-Samsung Android devices alongside a visual companion app for live configuration, telemetry, and Root keep-alive.

---

## Core Features

### 1. DND, Sleep, Theater Mode & Auto-Mute (Sync Center)

- **Bidirectional DND & Sleep Mode Sync**: Automatically enables phone DND when the watch enters Sleep mode or manual DND (supporting *Priority only*, *Alarms only*, or *Total silence*), and syncs phone DND toggles back to the watch
- **Theater Mode Sync**: Automatically syncs watch Theater mode toggles to phone DND and silence states
- **Auto-Mute Phone While Wearing**: Automatically mutes phone notification volume when the watch is worn and the phone screen is off, restoring it when you wake the screen or take off the watch
- **Smart Debounce & Echo Suppression**: Configurable wake debounce (0–10s), echo suppression window (Off–30s), and *"Only restore DND enabled by this module"* so manual DND is never accidentally turned off

### 2. Alarm, Timer, World Clock & Calendar Integration (Sync Center)

- **Xiaomi DeskClock Bidirectional Alarm Sync**: Syncs phone alarms to the Galaxy Watch native Alarm app, pushes ringing alerts with watch dismiss/snooze, and allows toggling, editing time, and deleting phone alarms directly from the watch
- **Bidirectional Timer Sync & Now Bar Live Countdown**: Syncs Xiaomi DeskClock timers with the Galaxy Watch native Timer app, pushing a live Now Bar countdown card with pause/resume/cancel controls from the watch
- **World Clock Sync**: Automatically syncs your Xiaomi DeskClock city list to the watch World Clock
- **Samsung Calendar Enhancements**: Unlocks China holidays, incremental & cross-profile sync, and watch-side event reminder dismissal

### 3. Headless 21-Category Health Data Bridge (Samsung Health → Mi Health)

Runs completely headless in the background via `ContentProvider` incremental export and writes directly to Mi Health **without disturbing foreground apps**, supporting event-driven triggers and a configurable fallback interval (Event-driven only / 30 min / 1 hr / 2 hr / 6 hr):

| Category | Supported Data Types (21 Total) |
|---|---|
| **Core Vitals (9)** | Heart rate, Blood oxygen (SpO2), Stress, Steps, Calories, Floors climbed, Standing, Active minutes, Moderate-to-vigorous intensity |
| **Workouts & Routes (1)** | Workout reports & GPS tracks |
| **Body Composition & BP (2)** | Weight & BIA body composition, Blood pressure |
| **Temperature & Recovery (6)** | Skin temperature, Temperature trend, Resting heart rate, Training load, VO2 Max, Energy score |
| **Sleep & Alerts (3)** | Nighttime sleep (stages, HR, SpO2, respiratory rate & HRV), Naps, Abnormal HR/SpO2 alerts |

### 4. Samsung Ecosystem Unlocks (9 Switches)

Organized by host app with individual on-demand toggles:

- **Galaxy Wearable & Watch Plugins (3)**
  - **Watch Vendor Spoof**: Reports the phone as a Samsung device to the watch to avoid "Samsung phone required" prompts
  - **Wearable Device Unlock**: Runs Galaxy Wearable with Samsung-device logic, unlocking wallet and Samsung Pay Gear entry points
  - **Wearable Region Unlock**: Treats the phone as a non-China model so watch faces and store access global content
- **Samsung Health & Health Monitor (4)**
  - **SHM Region Unlock**: Bypasses CSC/region and Root checks (supports SHM 1.5.4+ using `HK` region policy to unlock Blood Pressure, ECG2 + IHRN, and Sleep Apnea 2.0)
  - **SHM Age Gate Bypass (22+, Optional)**: Optionally bypasses the 22-year-old age restriction in Samsung Health Monitor
  - **Samsung Health Region Unlock**: Bypasses China-account restrictions and GMS wearable transfer blocks, and allows China-region Samsung accounts to use cloud sync on Global Samsung Health APKs
  - **Samsung Health Advanced Unlock**: Caller-aware unlock for `FlavorUtil` and next-gen capabilities (Mindfulness, Sleep Coaching+, Heart Health Score, PHR, Health Connect, etc.) without breaking cloud sync or policy checks
- **Wearable eSIM & Watch Payments Automation (Root / ADB)**:
  - **One-Tap Wearable eSIM Test Mode**: Injects Galaxy Wearable beta/test eSIM flags (`esim_test`), toggles phone Wi-Fi for SM-DP+ provisioning while preserving Bluetooth, and restores Wi-Fi cleanly
  - **One-Tap Google Wallet & NFC Watch Setup**: Configures watch NFC payment defaults (`com.google.android.apps.walletnfcrel`), launches Play Store Wallet if missing, and checks screen-lock prerequisites over Wireless ADB or WatchLink
- **Samsung Pay Gear (2 + Repair Tool)**
  - **Skip Update Check**: Bypasses forced version checks at launch and during card provisioning
  - **Fix Account Login & Token Refresh**: Fixes missing China auth domain and infinite loading spinners on cached accounts
  - **5.x Database One-Click Repair (Root)**: Recreates the missing `inbox_message` table to fix crashes after downgrades or overlay installs while preserving existing cards

> [!WARNING]
> ECG and Blood Pressure monitoring are medical reference features. Using them in regions without regulatory approval may carry compliance and accuracy risks—please evaluate at your own discretion.

### 5. Watch Ecosystem Tools & Companion Plugin Console (Extensions & Plugins)

- **Watch Voice Recorder & Cross-Brand Archive**: Unlocks high-speed Wi-Fi Direct transfer for Watch Voice Recorder, suppresses VoiceNote update prompts, and automatically archives recordings to Xiaomi Sound Recorder, ColorOS Recorder (supports both Standard Recordings and native `Watch Recordings` preset), Google Recorder (`com.google.android.apps.recorder`), or any custom external storage directory with MediaStore indexing
- **Watch Remote Camera & Live Preview**: Unlocks the native Watch Camera Controller app with universal support for Xiaomi Camera (`com.android.camera`), ColorOS/OxygenOS Camera (`com.oplus.camera`), Google/Pixel Camera (`com.google.android.GoogleCamera`), AOSP Camera2 / LineageOS Aperture, and the default system camera—supporting remote shutter, timer shot, video recording, zoom control, live thumbnail feedback, and **Bluetooth RFCOMM H.264 live viewfinder preview with tap-to-focus**
- **Wireless APK Push & Install**: Wirelessly installs local phone APKs onto the watch via Watch Plugin Wi-Fi Direct (with anti-deadlock handshake & high-speed TCP streaming), Bluetooth channel (compatible with `watch7plugin` legacy BT direct push and Android 11+ `FileProvider` visibility warmup), or Wear OS Data Layer—plus online update checking and one-click install for the watch companion plugin
- **WatchLink v2, Watch4 Root & Wireless ADB Automation (`Extensions → Tools & Plugin`)**: Pairs via same-signature Wear OS Data Layer (**WatchLink**) or **Wireless ADB** (`WatchAdbRepository` with mDNS auto-discovery, pair/connect, and optional watch `su` elevation) to automate **Watch4 One UI 8 Root** (readiness check, on-watch `armeabi-v7a` `boot.img` patching, DirtyFrag exploit runner, and Magisk APK install), **12 privileged watch tools**, **Health Platform Dev Mode & Wireless ADB Keeper**, **Stock Watch SHM Freeze/Restore**, **Batch UAD/GitHub Debloat Execution**, and custom on-watch shell commands

### 6. Platform Decoupling, Static Compat Engine, LibreWrist & Migration Tools

- **Cross-ROM Capability Decoupling & App Adaptation Checker**: Built-in `DeviceProfile` / `DeviceCapabilities` platform probing and a 14-state app adaptation matrix that automatically adapts Xiaomi, ColorOS/Oplus, AOSP, and Google apps (Clock, Camera, Recorder, Google Fit via Health Connect, Google Wallet, power/autostart, and `com.android.bluetooth` / `com.google.android.bluetooth`), hiding Xiaomi-only features on non-Xiaomi devices to prevent wasted background jobs and false alarms
- **DexKit Multi-Version Static Compat Scan & Circuit Breaker**: Built-in DexKit 2.0 declarative static scanner and circuit breaker that validates hook compatibility across host APK versions (including R8-obfuscated targets), automatically disabling incompatible hooks with diagnostic details to prevent host crashes after updates
- **Automated Watch Transfer Without Reset (`Extensions → Tools & Plugin`)**: Built-in **Transfer Watch to New Phone** workflow plus automated **Backup Watch Pairing (Root)** / **Restore Watch Pairing (Root)** that switches the watch into/out of Airplane Mode over WatchLink/Wireless ADB and backs up/restores `/data/misc/bluedroid/bt_config.*`, Bluetooth name, GMS Wear OS `node.db*`/`wearable*` databases, system Bluetooth data, and Galaxy Wearable / watch plugin data under `/sdcard/WearBridge/watch_transfer_backup`
- **LibreWrist Coexistence, Permissions & LSPosed Enhancements**: Automatically discovers installed [LibreWrist](https://github.com/LibreStatic/LibreWrist) packages (`io.openshm.patcher*`, `*.shealth` / Samsung Health+, `*.shmbridge*`, `*.shm`), auto-grants required background/overlay/settings/notification permissions during Keep-Alive, and routes LibreWrist `Samsung Health+` (`*.shealth`) through `SHealthRegionHook` + `SHealthDumpHook` (`:remote`) when enabled in LSPosed (leaving non-root SHM/Alarm/Bridge patching to LibreWrist)
- **Watch Battery Telemetry, System Bluetooth Broadcast, Device Center & Focus Notifications**: Displays real-time watch battery level, charging state, power saving mode, wearing state, and Bluetooth/cloud connection status; broadcasts watch battery to Android system Bluetooth (for Bluetooth settings, status bar, and battery widgets); publishes watch cards to HyperOS Converged Device Control Center; posts HyperOS live focus notifications / Super Island during charging; and supports customizable full-charge alert thresholds (85% / 95% / 100%) and instant Bluetooth disconnect alerts
- **Root One-Click Wi-Fi Password Sync**: Reads saved personal Wi-Fi configs from `/data/misc/apexdata/com.android.wifi/WifiConfigStore.xml` via Root (automatically skipping enterprise networks and temporary hotspots) and pushes them to the watch plugin; **plaintext credentials are never written to disk or logs**
- **Root Process Keep-Alive Guard**: Monitors watch plugin, Wearable, Samsung Health, LibreWrist, and WearBridge process states in real time; provides one-click Doze whitelist, standby bucket configuration, periodic background revival, and ROM-specific deep links & anti-freeze guides for HyperOS/MIUI and ColorOS/realme UI (including ColorOS 17 per-app battery control, autostart, and associated startup via Root)
- **Dual Update Channels & In-App Updater**: Switch freely between **Stable** and **Beta** channels, check GitHub Releases automatically, and download, verify, and install APK updates directly inside the app

See [docs/XDA_GUIDES.md](docs/XDA_GUIDES.md) for automated workflows and troubleshooting across **Root Bluedroid/GMS Watch Migration**, **Standalone LTE eSIM & Google/Samsung Pay**, **Galaxy Watch4 One UI 8 Wireless Root (DirtyFrag) & Wireless ADB**, **SHM 1.4.1.006 EOS / LibreWrist**, and **Batch Watch Debloating**.

---

## Requirements

| Item | Requirement |
|---|---|
| **Phone OS** | Android 14+ (API 34+), any non-Samsung device (deeply adapted for Xiaomi HyperOS and ColorOS / realme UI) |
| **Root** | Magisk / KernelSU / APatch |
| **Xposed Framework** | [LSPosed](https://github.com/LSPosed/LSPosed) (Vector / Zygisk, supporting libxposed API 102+) |
| **Watch** | Galaxy Watch paired via Galaxy Wearable (with the corresponding watch plugin installed) |

---

## Installation & Setup

1. Download the latest APK from [Releases](https://github.com/799953468/WearBrigde/releases), or [build from source](#building).
2. Install the APK. If HyperOS/MIUI blocks `adb install`, install via Root:
   ```bash
   adb push app-release.apk /data/local/tmp/
   adb shell su -c 'pm install -r /data/local/tmp/app-release.apk'
   ```
3. Enable **WearBridge** in **LSPosed Manager** and select the needed **12 target scope packages**:

   | Package Name | Purpose |
   |---|---|
   | `com.samsung.wearable.watchuniteplugin` | Galaxy Watch8 / Ultra universal plugin (DND/Sleep/Theater/Battery/Wi-Fi/Alarm/Timer/World Clock/Calendar/Recorder/Camera) |
   | `com.samsung.wearable.watch7plugin` | Galaxy Watch7 plugin (same features, check whichever plugin is installed) |
   | `com.samsung.wearable.watch6plugin` | Galaxy Watch6 plugin (same features) |
   | `com.samsung.android.heartplugin` | Galaxy Watch5 / 5 Pro plugin (same features) |
   | `com.samsung.android.waterplugin` | Galaxy Watch4 / FE plugin (same features) |
   | `com.samsung.android.samsungpay.gear` | Optional: Samsung Pay Gear update check bypass & login fix |
   | `com.samsung.android.shealthmonitor` | Optional: Samsung Health Monitor region unlock & 22-year age gate bypass |
   | `com.sec.android.app.shealth` | Optional: Samsung Health region/advanced unlock & 21-category headless export |
   | `com.mi.health` | Optional: Write 21-category health data silently to Mi Health & HyperOS Device Center |
   | `com.android.deskclock` | Optional: Xiaomi DeskClock alarm, timer & world clock bidirectional sync |
   | `com.android.bluetooth` | Optional: Broadcast watch battery & charging state to system Bluetooth |
   | `com.google.android.bluetooth` | Optional: Pixel / AOSP / Android 14+ Google Bluetooth stack battery broadcast (select whichever BT package your device uses) |

   > This module itself (`cn.com.nameidi.wearbridge`) does **not** need to be checked in its own scope; preferences are pushed live via the libxposed remote preferences service.

4. Reboot the phone (or restart the target host apps).
5. Open WearBridge and follow the permission check guide (**Root One-Click Fix** supported).

---

## App Navigation

WearBridge 2.0 features a HyperOS precision telemetry Bento UI (native miuix Light / Dark / Monet dynamic color themes):

- **Overview**: Live connection, vertical battery gauge & wearing status hero card, quick capability matrix, inline-filterable recent sync timeline, and 7-day trend chart
- **Sync** (*Modes & DND / Clock & Calendar*): Bidirectional DND & Sleep sync, Theater mode & auto-mute while wearing, Xiaomi DeskClock alarm/timer/world clock sync, and Samsung Calendar enhancements
- **Extensions** (*Unlocks / Health Bridge / Tools & Plugins*): 9 host-grouped unlock switches linked with compat status, 21-category headless Health bridge & diagnostics, Watch Recorder / Remote Camera, wireless APK installer, and WatchLink plugin console
- **System** (Two-column console): Environment & multi-version APK compat diagnostics, Root keep-alive & anti-freeze, watch telemetry & Bluetooth battery / Device Center / Focus notifications, Root Wi-Fi password sync, 4-mode theme picker, dual-channel in-app updater, and 12-package scope checklist

---

## Building

Build requirements: **JDK 17**, **Android SDK 37**.

```bash
git clone https://github.com/799953468/WearBrigde.git
cd WearBrigde
./gradlew testDebugUnitTest assembleRelease
# Output: app/build/outputs/apk/release/app-release.apk
```

When no release signing environment variables are configured, release builds fall back to the debug key for easy local installation.

| Stack Component | Version |
|---|---|
| Gradle | 9.9.3 |
| Android Gradle Plugin | 9.5.3 |
| Kotlin / Compose Compiler | 2.5.0 |
| miuix | 0.9.4 |
| libxposed API / Service | 102.0.0 |

---

## Troubleshooting

<details>
<summary><b>Overview says "No plugin hook reports received yet"</b></summary>

- Verify that the watch plugin installed on your phone (`watchuniteplugin`, `watch7plugin`, `watch6plugin`, `heartplugin`, or `waterplugin`) is checked in LSPosed scope.
- Run **Restart Watch Plugin** under **System → System Environment**, or reboot the phone.
- Check LSPosed logs for `[WearBridge]` log lines.
</details>

<details>
<summary><b>Health Bridge times out or imports nothing</b></summary>

- Verify that both `com.sec.android.app.shealth` and `com.mi.health` are checked in LSPosed scope and Root access is granted.
- If Samsung Health has App Lock enabled, or Mi Health has not completed login/region selection yet, open each app manually once to unlock or sign in.
</details>

---

## Disclaimer

WearBridge is an independent open-source project and is not affiliated with or endorsed by Samsung Electronics or Xiaomi. "Galaxy", "Galaxy Watch", "Galaxy Wearable", and "HyperOS" are trademarks of their respective owners. Use responsibly and at your own risk.

## License

Copyright © 2026 [799953468](https://github.com/799953468)

This project is licensed under the **[Creative Commons Attribution-NonCommercial-ShareAlike 4.0 International License (CC BY-NC-SA 4.0)](https://creativecommons.org/licenses/by-nc-sa/4.0/)**. See [LICENSE](LICENSE) for details.

- **Attribution (BY)**: You must give appropriate credit to the original author (799953468) and repository, provide a link to the license, and indicate if changes were made.
- **NonCommercial (NC)**: You may not use this project or any derivative works for commercial purposes.
- **ShareAlike (SA)**: If you remix, transform, or build upon this project, you must distribute your contributions under the same **CC BY-NC-SA 4.0** license.
