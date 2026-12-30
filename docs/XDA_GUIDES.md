# Galaxy Watch Community & XDA Integration Guides

This document consolidates the community XDA workflows integrated into **WearBridge**, along with step-by-step instructions for features that run on the watch or outside LSPosed hooks.

---

## 1. Transfer / Restore Watch Pairing Without Factory Reset

> Reference: [XDA — \[ROOT\] Backup/Restore Bluetooth Pairing -- No Factory Reset of watch required after migrating rom](https://xdaforums.com/t/root-backup-restore-bluetooth-pairing-no-factory-reset-of-watch-required-after-migrating-rom.4613539/)

### Option A: Built-in Wear OS 4+ Transfer (Different Phone)
1. On the watch (One UI 5+ / Wear OS 4+): **Settings → General → Transfer watch to new phone**.
2. On the new non-Samsung phone, sign in to the **same Google Account**, install Galaxy Wearable + the watch plugin, and open Galaxy Wearable.
3. Keep WearBridge's **Wearable Feature Unlock** enabled so OOBE restore and local Smart Switch backup use AOSP-safe paths.
4. **Do not** tap *Reset* or *Unpair* if an error dialog appears mid-transfer. If watch faces or tiles stay stuck loading afterward, run **System → System Environment → Restart Watch Plugin**.

### Option B: Root Bluedroid Backup & Restore (Same Phone, ROM Wipe, or Wear OS 3)
WearBridge automates the core Root steps under **System → System Environment → Watch & Framework Tools**:

1. **Before wiping / switching ROMs**:
   - Turn on **Airplane Mode** on the watch and set it aside.
   - Tap **Backup Watch Pairing (Root)** in WearBridge. This saves:
     - `/data/misc/bluedroid/bt_config.conf`, `bt_config.bak` / `bt_conf.bak`
     - System Bluetooth discoverable name (`settings get secure bluetooth_name`)
     - App internal data (`/data/data/...`) and external data (`/sdcard/Android/data/...`) for `com.android.bluetooth` / `com.google.android.bluetooth`, `com.samsung.android.app.watchmanager`, and installed watch plugins
     - Saved under `/sdcard/WearBridge/watch_transfer_backup`.
2. **After flashing / setting up the new ROM**:
   - Sign in to the **same Google Account** on the phone first and install Galaxy Wearable + your watch plugin.
   - Tap **Restore Watch Pairing (Root)** in WearBridge. WearBridge automatically disables Bluetooth, restores `/data/misc/bluedroid/*` with `chown 1002:1002`, `chmod 0660`, and `restorecon`, restores the Bluetooth name and app data, and re-enables Bluetooth.
   - Turn off **Airplane Mode** on the watch and open Galaxy Wearable (reboot once if needed).
   - *Optional*: If cross-ROM GMS Wear OS sync still shows disconnected nodes, restore `com.google.android.gms` DATA/Expansion/Media via Swift Backup (only on the same Android version & Google Account).

---

## 2. Standalone LTE eSIM Activation (Different Carrier) & Watch Payments

> References:
> - [XDA — Activate LTE Watch 4 standalone / different carrier & Samsung Pay](https://xdaforums.com/t/how-to-activate-ur-lte-watch-4-standalone-different-carrier-as-phone-ditto-for-samsung-pay-module-even-if-carrier-samsung-dont-officially-allow.4469785/)
> - [XDA — Officially install Google Pay through Play Store](https://xdaforums.com/t/officially-install-google-pay-through-play-store.4326823/)

### Standalone LTE eSIM on a Different Carrier
1. Open **Galaxy Wearable** → **Menu (`≡`)** → **About Galaxy Wearable**.
2. Tap the **"Galaxy Wearable"** title **5 times rapidly** to open the hidden developer menu.
3. Scroll past *eSIM test* and enable **experimental / beta eSIM activation**, then close and reopen Galaxy Wearable.
4. Temporarily turn **OFF phone Wi-Fi** during activation (keeping Bluetooth ON, and watch Wi-Fi set to *Auto*).
5. Open **Watch Settings → Mobile Plans → `⋮` → Add a mobile plan → Use code → Enter an activation code instead**, and enter your carrier's SM-DP+ URL + activation code.

### Google Pay / Google Wallet on Watch4+
1. Open Google Play Store on the watch and install **Google Wallet / Google Pay** (`com.google.android.apps.walletnfcrel`)—no ADB sideload is required in supported regions.
2. Set a **PIN or Pattern** screen lock on the watch.
3. Verify NFC default: **Watch Settings → Connections → NFC → On → Payment → Google Pay**.

### Samsung Pay Gear (Non-Samsung Phones)
1. Enable **Samsung Pay Gear** in LSPosed scope along with WearBridge's **Skip Forced Update Check** and **Fix CN Account Sign-In** toggles (and **Fix 5.x Database Crash** if downgrading from 8.x to 5.1.x).
2. Ensure both the phone and watch are signed in to the same Samsung Account and a screen lock is set on the watch.

---

## 3. Root Galaxy Watch4 on One UI 8 Watch (DirtyFrag / Wireless ADB)

> Reference: [XDA — \[Guide\] Root Galaxy Watch 4 on One UI 8](https://xdaforums.com/t/guide-root-galaxy-watch-4-on-one-ui-8.4810633/)

WearBridge's **WatchLink (WearDirtyFrag)** toolkit runs 12 privileged watch tools on rooted watches. To root a Galaxy Watch4 (`SM-R860` / `SM-R870`, One UI 8 Watch `R860XXS2JZG3` / `R870XXS2JZG3`, kernel `5.15.180`) wirelessly without Odin or soldering:

1. **Unlock Bootloader**: Enable Developer options (*Settings → About watch → Software → tap Software version*), toggle **OEM unlocking**, reboot to boot menu (hold both buttons until *Rebooting…*, then press Power 3x), and accept bootloader unlock (wipes watch).
2. **Fetch Matching Stock Firmware**: Use Bifrost for your exact model (`SM-R860` / `SM-R870`) and CSC (`ro.csc.sales_code`) matching `JZG3`, then unpack `boot.img.lz4` from `AP_*.tar.md5`.
3. **Patch `boot.img` On-Watch (`armeabi-v7a`)**: Never patch on the phone (`arm64` mismatches break 32-bit watch userland). Push Magisk 31.1 `armeabi-v7a` binaries + `boot_patch.sh` to `/data/local/tmp/magisk-patch` and run:
   ```bash
   BOOTMODE=false sh boot_patch.sh boot.img
   ```
4. **Flash via DirtyFrag (CVE-2026-43284)**: Use [`NoszonyLab/galaxy-watch-wireless-root`](https://github.com/NoszonyLab/galaxy-watch-wireless-root) (`bin/oneui8` for `SM-R870`, `bin/oneui8-r860` for `SM-R860`; ensure LF line endings on `dfroot_bootstrap`). Run `DirtyFragSetup` in terminal 1 and `/data/local/tmp/dirtyfrag_exploit` in terminal 2 within 5 minutes, then factory reset if needed on first boot and install Magisk 31.1 APK on the watch.
5. **Pair with WearBridge**: Install the matching `WearDirtyFrag` watch companion plugin via **Extensions → WatchLink** for privileged SHM, SHealth Labs, CSC spoof, silent APK install, and debloating.

---

## 4. Samsung Health Monitor (SHM) Compatibility & LibreWrist

> Reference: [XDA — \[RESTRICTIONS-REMOVED\] SHM 1.4.1.006 (One UI 6 or less) — End of Support](https://xdaforums.com/t/restrictions-removed-samsung-health-monitor-wearos-phone-watch-1-4-1-006-one-ui6-or-less-9th-apr-2025-end-of-support.4322527/)

- **Legacy Dante63 SHM MOD (`1.4.1.006`)** for One UI 6 Watch or older reached **End of Support on April 9, 2025**.
- **WearBridge** supports stock SHM (`1.3.0` – `1.5.4+`) directly on non-Samsung rooted phones via `ShmRegionHook` (and WatchLink SHM Deep Unlock on rooted watches).
- **Non-root / One UI 8–9 Watch alternative**: [LibreWrist](https://github.com/LibreStatic/LibreWrist) patches SHM (`*.shm` / `*.shealthmonitor`), `Samsung Health+` (`*.shealth`), and `SHM Bridge` (`*.shmbridge*`) without root. WearBridge automatically detects installed LibreWrist packages in **Keep-Alive** and supports hooking LibreWrist `Samsung Health+` (`*.shealth`) when ticked in LSPosed.

---

## 5. AOSP / Google Apps & Galaxy Watch Debloating

- **AOSP / Google Apps**: WearBridge detects Google Clock (`com.google.android.deskclock`), Google Recorder (`com.google.android.apps.recorder`), Google Camera (`com.google.android.GoogleCamera`), AOSP Camera2 (`com.android.camera2`), LineageOS Aperture (`org.lineageos.aperture`), ColorOS Camera (`com.oplus.camera`), Google Fit (`com.google.android.apps.fitness` via Health Connect), and Google Wallet (`com.google.android.apps.walletnfcrel`).
- **Watch Debloat Presets**: Open **Extensions → WatchLink → App Manager & Debloat → UAD / GitHub Presets** to freeze safe Universal Android Debloater (UAD) & community Galaxy Watch packages (*Telemetry/Diagnostics*, *Bixby Voice*, *Non-Samsung Continuity/Cloud*, *Optional Preloads*) or copy Wireless ADB disable/restore scripts.
