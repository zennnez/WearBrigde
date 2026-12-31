# AGENTS.md — WearBridge Architecture, Scope & Developer Guide

## 1. Overview

**WearBridge** (`cn.com.nameidi.wearbridge`, Java package `com.alfred.wearbridge`) is a **libxposed API 102+** module and Jetpack Compose (`miuix`) companion app that brings Samsung Galaxy Watch ecosystem features to non-Samsung Android phones (Xiaomi HyperOS, ColorOS/OxygenOS, Pixel/AOSP) and automates watch-side configuration over **WatchLink** (Wear OS Data Layer) and **Wireless ADB**.

---

## 2. Build & Test Commands

### Running Gradle on an Android Phone (`/sdcard/WearBrigde`)
Android's `/sdcard` (FUSE / `sdcardfs`) is mounted **`noexec`**, so running `./gradlew` directly in `zsh`/`bash` fails with:
```text
zsh: permission denied: ./gradlew
```
Even though `gradlew` has mode `100755` in Git, invoke it through `sh` (or `bash`) on `/sdcard`, or clone into Termux `$HOME` (`~/WearBrigde`):
```sh
cd /sdcard/WearBrigde
git pull
sh gradlew testDebugUnitTest assembleRelease
```

---

## 3. Repository & Module Architecture

Source root: `app/src/main/java/com/alfred/wearbridge/`

- **`core/`** — Pure Kotlin contracts, config, JSON, compat catalog, and protocol models shared between Xposed hooks and the app UI:
  - `core/contract/PackageNames.kt`: Single source of truth for all hooked, inspected, Watch Plugin, LibreWrist, and AOSP/OEM package names.
  - `core/compat/WearBridgeHookCatalog.kt` & `app/src/main/assets/compat/supported_apps_v1.json`: Declarative DexKit 2.0 hook unit specs, feature flags, and version-range compatibility rules.
  - `core/watchlink/WatchLinkProtocol.kt`, `WatchPluginModels.kt`, `WatchDebloatCatalog.kt`: Wear OS Data Layer mutual-auth protocol and UAD/GitHub Galaxy Watch debloat presets.
- **`hook/`** — libxposed API 102 hook runtime (runs inside target app processes):
  - `hook/HookEntry.kt`: Entry point declared in `META-INF/xposed/java_init.list`. Handles self-hook (`ModuleStatus`), Xiaomi DeskClock pre-guard, `HookOrchestrator.shared.onPackageReady(target)`, and legacy hook modules.
  - `hook/compat/HookOrchestrator.kt`: Loads cached DexKit manifests, evaluates unit overrides & circuit breakers, and installs `ManagedHookModule` units (`WatchCameraControllerHook`, `SHealthRegionHook`, `ShmRegionHook`, `SamsungPayGearHook`, `SupportApiGuardHook`).
  - `hook/unlock/`: Ecosystem unlock hooks (`WatchVendorSpoofHook`, `WearableDeviceHook`, `WearableRegionHook`, `SHealthRegionHook`, `ShmRegionHook`, `SamsungPayGearHook`, `SupportApiGuardHook`).
  - `hook/health/`: Headless 21-category Samsung Health → Mi Health exporter (`SHealthDumpHook`, `SHealthDbReader`, `MiHealthSinkHook`, `MiHealthRecorderClient`, `AutoDumpScheduler`).
  - `hook/dnd/`, `hook/alarm/`, `hook/clock/`, `hook/camera/`, `hook/recorder/`, `hook/bluetooth/`, `hook/telemetry/`, `hook/wifi/`, `hook/apk/`: Feature hooks inside Watch Plugin, DeskClock, and Bluetooth.
- **`data/`** — Companion app repositories & Root/ADB gateways:
  - `data/shell/SystemGateway.kt`: Root shell operations (`backupWatchTransferState`, `restoreWatchTransferState`, `automateWearableEsimSetup`, `setPhoneWifiEnabled`, `initGearDatabase`, `stopPlugin`, `openLsposedManager`, etc.).
  - `data/watchlink/WatchPluginRepository.kt`: Wear OS Data Layer WatchLink v2 client + silent APK channel streamer.
  - `data/watchlink/WatchAdbRepository.kt`: Phone-to-watch Wireless ADB automation (`mDNS` discovery, `adb pair`/`connect`, auto-reconnect, UAD batch debloat, Google Wallet/NFC, Health Platform Dev Mode + ADB Keeper, Stock Watch SHM toggle, Watch4 One UI 8 DirtyFrag root & on-watch `boot.img` patching, custom shell, reboot).
  - `data/keepalive/KeepAliveRepository.kt`: Root Doze whitelist, standby bucket, OOM `-700`, plugin revival, and LibreWrist permission auto-grants.
  - `data/platform/DeviceCapabilityProbe.kt` & `data/compat/`: Probing for Xiaomi/ColorOS/AOSP/Google apps and DexKit static compat scanning.
- **`presentation/`** — `AppUiState.kt`, `AppUiAction.kt`, `MainViewModel.kt`, `AppContainer.kt`.
- **`ui/`** — Jetpack Compose (`miuix`) UI organized into 4 main tabs (`WearBridgeAppRoot.kt`):
  1. **Overview (`dashboard/`)**: Watch battery/wearing telemetry, system BT battery broadcast, HyperOS Device Center & focus notifications.
  2. **Sync (`sync/`)**: DND/Sleep/Theater/Auto-Mute, Xiaomi DeskClock Alarm/Timer/WorldClock, Samsung Calendar.
  3. **Ecosystem (`extensions/`)**:
     - *Unlock*: 9 Samsung Ecosystem Unlock switches + 5.x Samsung Pay DB repair.
     - *Health Bridge*: 21-category Samsung Health → Mi Health sync (shown when Xiaomi ROM or `com.mi.health` is installed).
     - *Tools & Plugin*: Companion enhancements (Voice Recorder boost/archive, Remote Camera + RFCOMM H.264 live view), **Watch Transfer, eSIM & Wallet**, **Watch4 One UI 8 Root & Wireless ADB**, **Watch Plugin & Firmware**, **ADB-Free Watch App Installer**, and **WatchLink v2 Advanced Plugin Console** (5 accordions).
  4. **System (`system/`)**: Environment & Compatibility (`EnvironmentReadinessHeroCard`, `SupportedAppMatrixSection`, `Framework Tools`, `DND & Core Permissions`), Keep-Alive Guard, Root Wi-Fi Sync, Logs, Updater.

---

## 4. How the Module Works

1. **LSPosed Process Injection (`HookEntry`)**:
   - When a scoped app starts, `onPackageReady` computes a `fastKey` from the APK paths, SDK, and catalog revision.
   - `HookOrchestrator` checks the DexKit compat cache; if a hook unit previously crashed or failed signature resolution, the circuit breaker disables only that unit without crashing the host app.
   - `HookConfig` reads live preferences via libxposed remote preferences so most toggles take effect immediately or on host restart.
   - For **LibreWrist `Samsung Health+` (`*.shealth`)**, `HookEntry` and `HookOrchestrator` map `PackageNames.isSamsungHealthPackage(pkg)` to `PackageNames.SHEALTH` compat specs and `:remote` process naming, allowing `SHealthRegionHook` and `SHealthDumpHook` to run on LibreWrist's renamed `Samsung Health+` when ticked in LSPosed.
2. **Root & Shell Automation (`SystemGateway` & `KeepAliveRepository`)**:
   - Executes privileged phone-side operations via `RootShell`: Bluedroid (`/data/misc/bluedroid/bt_config.*`) + GMS Wear OS (`node.db*` / `wearable*`) + Samsung BT/Accessory backup & restore, Galaxy Wearable `esim_test` SharedPreferences injection + Wi-Fi toggle, Samsung Pay 5.x `spay.db` repair, Wi-Fi password extraction from `WifiConfigStore.xml`, and Keep-Alive Doze/AppOps/OOM protection (including LibreWrist packages).
3. **Watch-Side Automation (`WatchPluginRepository` & `WatchAdbRepository`)**:
   - **WatchLink v2**: Uses Wear OS `MessageClient` / `ChannelClient` with certificate SHA-256 + HMAC mutual authentication to run 12 privileged watch tools on rooted watches with the matching companion plugin.
   - **Wireless ADB**: Uses a local `adb` binary on the phone (`/data/local/tmp/adb`, `/data/adb/adb`, Termux `adb`, etc.) with `adb mdns services` auto-discovery to run batch UAD debloat, Google Wallet/NFC setup, Health Platform Dev Mode, Stock SHM toggle, Watch4 One UI 8 DirtyFrag rooting, and custom shell commands directly on the watch.

---

## 5. Required LSPosed Scope List

Declared in `app/src/main/resources/META-INF/xposed/scope.list` (`staticScope=true`, `minApiVersion=102`):

| Package Name | Role / Why It Must Be in Scope |
|---|---|
| `com.samsung.wearable.watchuniteplugin` | Galaxy Watch5/6/7/8/Ultra unified Watch Plugin (Watch Vendor Spoof, Wearable Unlock, DND/Sleep/Theater, Alarm/Timer/WorldClock/Calendar, Voice Recorder, Remote Camera, Wi-Fi Sync, Wireless APK Push, Telemetry) |
| `com.samsung.wearable.watch7plugin` | Galaxy Watch7 / Watch Ultra plugin (same hook suite) |
| `com.samsung.wearable.watch6plugin` | Galaxy Watch6 plugin (same hook suite) |
| `com.samsung.android.heartplugin` | Galaxy Watch5 / Watch5 Pro plugin (`WearOS_heartRelease`) |
| `com.samsung.android.waterplugin` | Galaxy Watch4 / Watch4 Classic / FE plugin (`waterplugin` 2.2.11.24x+) |
| `com.samsung.android.samsungpay.gear` | Samsung Pay Gear (skip forced update check, fix CN account sign-in/token refresh) |
| `com.samsung.android.shealthmonitor` | Stock Samsung Health Monitor (region unlock to `HK`, root/signature bypass, optional 22+ age gate bypass, ECG/BP/IHRN/SA 2.0) |
| `com.sec.android.app.shealth` | Samsung Health (CN account/SIM unblock, GMS Wearable transport fix, caller-aware `FlavorUtil`, `CscChinaRepository`, Health Connect gate, headless 21-category dump in `:remote`) |
| `com.mi.health` | Mi Fitness / Xiaomi Health (`MiHealthSinkHook` for headless 21-category health data import; Xiaomi ROMs only) |
| `com.android.deskclock` | Xiaomi DeskClock (bidirectional alarm & timer sync; guarded by `HookCapabilities.isAdaptedXiaomiDeskClock` so AOSP/LineageOS DeskClock is safely skipped) |
| `com.android.bluetooth` | AOSP/OEM System Bluetooth (`BluetoothBatteryHook` for watch battery level broadcast) |
| `com.google.android.bluetooth` | Google/Mainline Bluetooth APEX (`BluetoothBatteryHook` for Android 13+ / Pixel / AOSP) |

### Additional Optional Scope Targets (Manual Tick in LSPosed)
- **WearBridge itself (`cn.com.nameidi.wearbridge`)**: Required so `ModuleStatus.isActive()` and `apiVersion()` report active in the UI.
- **LibreWrist `Samsung Health+` (`<prefix>.shealth`)**: If you use LibreWrist's renamed `Samsung Health+` APK and want WearBridge's China-SIM/account unlocks (`SHealthRegionHook`) or `:remote` health dump (`SHealthDumpHook`), tick `<prefix>.shealth` in LSPosed. *(LibreWrist's `*.shm`, `*.shmbridge*`, and `*.alarm` are handled by LibreWrist itself and do not need LSPosed scope.)*

### Non-Scoped Apps Inspected Without Xposed Injection
These apps are queried via `PackageManager` (`<queries>` + `QUERY_ALL_PACKAGES` in `AndroidManifest.xml`) for Keep-Alive, Remote Camera, Voice Recorder archive, eSIM/Wallet, or Health Connect adaptation—they do **not** go in `scope.list`:
- `com.samsung.android.app.watchmanager` (Galaxy Wearable), `com.samsung.accessory`
- `com.oplus.camera` (ColorOS/OxygenOS Camera), `com.google.android.GoogleCamera`, `com.android.camera`, `com.android.camera2`, `org.lineageos.aperture`
- `com.coloros.soundrecorder`, `com.android.soundrecorder`, `com.google.android.apps.recorder`
- `com.google.android.deskclock`, `com.google.android.apps.fitness` (Google Fit), `com.google.android.apps.walletnfcrel` (Google Wallet)
- `io.openshm.patcher*`, `*.shm`, `*.shmbridge*` (LibreWrist Keep-Alive & permission auto-grants)

---

## 6. Developer Rules & Guardrails

1. **Never invent obfuscated class/method names**: Any R8-obfuscated Samsung target must be verified against bytecode/DexKit or guarded with fallback/circuit-breaker checks (`HookOrchestrator`).
2. **Keep UI consistent**: New phone/watch actions belong in `Extensions → Tools & Plugin` (`CompanionToolsSection.kt`) using `SectionHeader` + `SurfaceCard` + `BridgeActionRow` + `CardDivider`, and/or `WatchPluginToolkitSections.kt`.
3. **Preserve comments & docstrings**: Keep existing documentation intact unless directly changing the documented behavior.
4. **Update `docs/XDA_GUIDES.md` & `README.md`** whenever user-facing workflows or scope requirements change.
