# Galaxy Watch Community & XDA Integration Guides

This document consolidates the community XDA workflows integrated into **WearBridge**, prioritizing **automated one-tap actions** executed directly on the phone (via Root/LSPosed) and on the watch (via **WatchLink** and **Wireless ADB**) wherever technically possible.

---

## 1. Transfer / Restore Watch Pairing Without Factory Reset

> Reference: [XDA — \[ROOT\] Backup/Restore Bluetooth Pairing -- No Factory Reset of watch required after migrating rom](https://xdaforums.com/t/root-backup-restore-bluetooth-pairing-no-factory-reset-of-watch-required-after-migrating-rom.4613539/)

### Option A: Built-in Wear OS 4+ Transfer (Different Phone)
1. On the watch (One UI 5+ / Wear OS 4+): **Settings → General → Transfer watch to new phone**.
2. On the new non-Samsung phone, sign in to the **same Google Account**, install Galaxy Wearable + the watch plugin, and open Galaxy Wearable.
3. Keep WearBridge's **Wearable Feature Unlock** enabled so OOBE restore and local Smart Switch backup use AOSP-safe paths.
4. **Do not** tap *Reset* or *Unpair* if an error dialog appears mid-transfer. If watch faces or tiles stay stuck loading afterward, run **System → System Environment → Restart Watch Plugin**.

### Option B: Automated Root Bluedroid + GMS Backup & Restore (ROM Wipe or Wear OS 3)
WearBridge automates the watch & phone steps under **Extensions → Tools & Plugin → Watch Transfer, eSIM & Wallet**:

1. **Before wiping / switching ROMs** — tap **Backup Watch Pairing (Root)**:
   - WearBridge automatically enables **Airplane Mode** on the watch if WatchLink or Wireless ADB is connected (otherwise put the watch in Airplane Mode manually).
   - Backs up `/data/misc/bluedroid/bt_config.conf`, `bt_config.bak` / `bt_conf.bak`, Bluetooth name (`settings get secure bluetooth_name`), GMS Wear OS node databases (`node.db*` / `wearable*` under `/data/data/com.google.android.gms/databases`), internal & external data (`/sdcard/Android/data/...`) for `com.android.bluetooth` / `com.google.android.bluetooth`, `com.samsung.android.app.watchmanager`, `com.samsung.accessory.wmanager`, and installed watch plugins to `/sdcard/WearBridge/watch_transfer_backup`.
2. **After flashing / setting up the new ROM**:
   - Sign in to the **same Google Account** on the phone first and install Galaxy Wearable + your watch plugin.
   - Tap **Restore Watch Pairing (Root)**. WearBridge stops Bluetooth/Wearable/GMS Wear processes, restores `/data/misc/bluedroid/*` with `chown 1002:1002`, `chmod 0660`, and `restorecon`, restores the GMS Wear node DBs and Samsung BT/plugin data, turns off Watch Airplane Mode if WatchLink/ADB is connected, and restarts the Bluetooth stack.

---

## 2. Standalone LTE eSIM Activation (Different Carrier) & Watch Payments

> References:
> - [XDA — Activate LTE Watch 4 standalone / different carrier & Samsung Pay](https://xdaforums.com/t/how-to-activate-ur-lte-watch-4-standalone-different-carrier-as-phone-ditto-for-samsung-pay-module-even-if-carrier-samsung-dont-officially-allow.4469785/)
> - [XDA — Officially install Google Pay through Play Store](https://xdaforums.com/t/officially-install-google-pay-through-play-store.4326823/)

### Automated Standalone LTE eSIM Setup (Non-Samsung / Different Carrier)
In **Extensions → Tools & Plugin → Watch Transfer, eSIM & Wallet** (also in **Unlock → Samsung Pay & Watch Wallet**):
1. Tap **Enable Wearable eSIM Test Mode (Root)**: WearBridge injects Galaxy Wearable's SharedPreferences (`esim_test` / beta eSIM flags), disables phone Wi-Fi for activation while preserving Bluetooth, and opens Galaxy Wearable to add the carrier's SM-DP+ activation code.
2. When eSIM provisioning finishes, tap **Restore Phone Wi-Fi (Root)**.

### Automated Google Pay / Google Wallet Setup on Watch4+
In **Extensions → Tools & Plugin → Watch Transfer, eSIM & Wallet**:
1. Tap **Setup Google Wallet & NFC on Watch**: WearBridge automatically pushes the NFC & Google Wallet configuration over Wireless ADB (`nfc_on`, `nfc_payment_default_component` → `com.google.android.apps.walletnfcrel`, Play Store launch if Wallet is missing, and screen-lock verification) or prompts the WatchLink companion if only WatchLink is online.
2. Ensure a **PIN or Pattern** screen lock is set on the watch when adding cards.

### Samsung Pay Gear (Non-Samsung Phones)
1. Enable **Samsung Pay Gear** in LSPosed scope along with WearBridge's **Skip Forced Update Check** and **Fix CN Account Sign-In** toggles (and **Fix 5.x Database Crash** if downgrading from 8.x to 5.1.x).
2. Ensure both the phone and watch are signed in to the same Samsung Account and a screen lock is set on the watch.

---

## 3. Root Galaxy Watch4 on One UI 8 Watch & Wireless ADB Watch Automation

> Reference: [XDA — \[Guide\] Root Galaxy Watch 4 on One UI 8](https://xdaforums.com/t/guide-root-galaxy-watch-4-on-one-ui-8.4810633/)

WearBridge integrates **Watch4 One UI 8 Root & Wireless ADB** directly under **Extensions → Tools & Plugin**:

- **mDNS Auto-Discovery & Pair/Connect**: Automatically discovers Watch4–8 Wireless Debugging endpoints on the local Wi-Fi network, or pairs/connects via IP:port + 6-digit pairing code using the phone's `adb` binary.
- **Automated On-Watch Boot Patching & DirtyFrag Root**:
  1. Unlock the bootloader on the watch (*Developer options → OEM unlocking*, boot menu via holding both buttons → press Power 3x).
  2. Stage `boot.img` (or `boot.img.lz4` / `AP_*.tar.md5` from Bifrost `JZG3` for `SM-R860`/`SM-R870`), `Magisk*.apk` (31.1 — WearBridge auto-extracts `armeabi-v7a` `magiskboot`/`magiskinit`/`magisk32`/`boot_patch.sh`/`util_functions.sh`/`stub.apk`), [`NoszonyLab/galaxy-watch-wireless-root`](https://github.com/NoszonyLab/galaxy-watch-wireless-root) (`oneui8-r870/` or `oneui8-r860/` containing `dirtyfrag_exploit`, `dirtyfrag.ko`, `splicehelper`, `classes.dex`, `dfroot_bootstrap`), and optional `gw4-adb-keeper.apk` in `/sdcard/WearBridge/watch_root/`.
  3. Tap **Check Watch4 Root Readiness (ADB)** (verifies `JZG3` build, unlocked bootloader, `/proc/loadavg`, and `boot.img` SHA-256) → **Patch boot.img On-Watch (ADB, armeabi-v7a)** → **Run DirtyFrag Root Exploit (ADB)** (launches `classes.dex` `DirtyFragSetup` + `dirtyfrag_exploit` for ~5 min) → **Install Magisk APK on Watch (ADB)** (installs Magisk + `gw4-adb-keeper.apk` and clears Magisk data to bypass the post-reboot setup prompt).
- **Health Platform Dev Mode & Wireless ADB Keeper**: One-tap toggles enable `adb_wifi_enabled`, grant `gw4-adb-keeper` `WRITE_SECURE_SETTINGS`, enable Health Platform Developer Mode (`health_platform_developer_mode`), and grant SHM/LibreWrist sensor permissions.
- **Custom On-Watch ADB / Root Shell**: Execute arbitrary shell commands on the connected watch directly from WearBridge (with optional `su` elevation).

---

## 4. Samsung Health Monitor (SHM) Compatibility & LibreWrist

> Reference: [XDA — \[RESTRICTIONS-REMOVED\] SHM 1.4.1.006 (One UI 6 or less) — End of Support](https://xdaforums.com/t/restrictions-removed-samsung-health-monitor-wearos-phone-watch-1-4-1-006-one-ui6-or-less-9th-apr-2025-end-of-support.4322527/)

- **Legacy Dante63 SHM MOD (`1.4.1.006`)** for One UI 6 Watch or older reached **End of Support on April 9, 2025**.
- **WearBridge** supports stock SHM (`1.3.0` – `1.5.4+`) directly on non-Samsung rooted phones via `ShmRegionHook`, plus one-tap **Disable / Enable Stock Watch SHM** in **Extensions → Tools & Plugin** for clean switching.
- **LibreWrist Coexistence & LSPosed Improvements ([LibreWrist](https://github.com/LibreStatic/LibreWrist))**:
  - LibreWrist handles non-root APK patching for SHM (`*.shm` / `*.shealthmonitor`), Alarm, and Bridge (`*.shmbridge*`) on its own; WearBridge automatically discovers all installed LibreWrist packages in **Keep-Alive** and auto-grants background, overlay, settings, and notification permissions.
  - For LibreWrist **`Samsung Health+` (`*.shealth`)**, when enabled in LSPosed, WearBridge routes it through `SHealthRegionHook` (fixing mainland China SIM / non-China account blocks, `CscChinaRepository.isChinaDevice()`, `FlavorUtil.isChinaApk()`, and `GmsWearableHelper`) and `SHealthDumpHook` (`:remote` process).

---

## 5. AOSP / Google Apps & Automated Watch Debloating

- **AOSP / Google Apps**: WearBridge detects Google Clock (`com.google.android.deskclock`), Google Recorder (`com.google.android.apps.recorder`), Google Camera (`com.google.android.GoogleCamera`), AOSP Camera2 (`com.android.camera2`), LineageOS Aperture (`org.lineageos.aperture`), ColorOS Camera (`com.oplus.camera`), Google Fit (`com.google.android.apps.fitness` via Health Connect), and Google Wallet (`com.google.android.apps.walletnfcrel`).
- **Batch Watch Debloater**: Open **Extensions → Tools & Plugin → Watch4 One UI 8 Root & Wireless ADB → UAD / GitHub Watch Debloat Presets** to execute curated Universal Android Debloater (UAD) & community Galaxy Watch presets (*Telemetry/Diagnostics*, *Bixby Voice*, *Non-Samsung Continuity/Cloud*, *Optional Preloads*) **directly on the watch** via **Wireless ADB** (`pm disable-user` / `pm enable` batch) or **WatchLink** sequential commands, or export the script.

