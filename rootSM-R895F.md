# Rooting Samsung Galaxy Watch4 Classic LTE (`SM-R895F`) on One UI 8

> [!CAUTION]
> **Read before flashing:** Your `SM-R895F` currently has a **locked bootloader** (`ro.boot.flash.locked=1`, `ro.boot.verifiedbootstate=green`). Flashing a Magisk-patched `boot.img` or running an exploit that writes to `boot` while the bootloader is locked—or using `SM-R860`/`SM-R870` kernel binaries on an LTE `SM-R895F`—can trigger AVB failure, bootloop, or brick the watch.

---

## 1. Observed Device State (`SM-R895F`)

Backed up to `/sdcard/wearbridge/watch_backup/` (`getprop.txt`, `system_info.txt`, `packages.txt`):

- **Model:** `SM-R895F` (Galaxy Watch4 Classic LTE)
- **Firmware Build:** `BP2A.250325.020.R895FXXS2JZG3` (One UI 8 Watch)
- **Bootloader:** `ro.boot.flash.locked=1` (Locked)
- **Verified Boot:** `ro.boot.verifiedbootstate=green`

---

## 2. Step 1 — Download Exact Stock Firmware (Rescue Image)

Before unlocking or modifying anything, download your exact `SM-R895F` stock firmware (`R895FXXS2JZG3` matching your watch's CSC):

1. Use **Bifrost** (on PC or phone) to download and decrypt the exact `SM-R895F` `JZG3` firmware package for your region/CSC.
2. Extract `AP_*.tar.md5` and keep the full `BL` / `AP` / `CSC` files safe so you can recover via **NetOdin** if anything goes wrong.
3. Extract `boot.img.lz4` from `AP_*.tar.md5` and decompress it to `boot.img`.

---

## 3. Step 2 — Unlock the Bootloader (`SM-R895F`)

> [!WARNING]
> Unlocking the bootloader **factory-resets (wipes) the watch** and erases all watch data. Back up anything important first.

1. **Enable Developer Options on the watch:**
   - Open **Settings → About watch → Software information**.
   - Tap **Software version** 7 times until Developer Mode is enabled.
2. **Enable OEM Unlocking (if shown on your CSC/carrier variant):**
   - Open **Settings → Developer options**.
   - Toggle **OEM unlocking** ON.
   - *(Note: Some carrier-locked LTE variants hide or disable OEM unlocking; if OEM unlocking is not available, the bootloader cannot be unlocked via standard steps.)*
3. **Enter Bootloader / Download Mode via hardware buttons:**
   - Power off the watch completely.
   - Hold **both** the **Home (top)** and **Back (bottom)** buttons simultaneously until the screen shows **"Rebooting..."**, then press the **Home (top)** button repeatedly (3–4 times) to open the **Reboot Mode** menu.
   - Use the **Home** button to cycle to **Download** (or **Bootloader**), then **long-press Home** to select it.
4. **Confirm Bootloader Unlock:**
   - When the unlock prompt appears (or from Download Mode, long-press the **Back/Volume** key as prompted on-screen to enter Device Unlock Mode), confirm **Yes** to unlock the bootloader.
   - The watch will wipe and reboot.
5. **Verify unlock after setup:**
   - Re-enable **Developer options → ADB debugging → Wireless debugging**, pair/connect via ADB, and confirm:
     ```sh
     adb shell getprop ro.boot.flash.locked
     ```
   - Expected output: `0` (unlocked).

---

## 4. Step 3 — Patch `boot.img` with Magisk

1. Install **Magisk** (`.apk`) on your phone (or on the watch via ADB).
2. Copy your **exact `SM-R895F` `JZG3` `boot.img`** to `/sdcard/WearBridge/watch_root/boot.img` (or patch it in the Magisk app on your phone: **Install → Select and Patch a File → `boot.img`**).
3. You can also use WearBridge's **Patch boot.img (Watch)** tool once `boot.img` and `boot_patch.sh` / Magisk `armeabi-v7a` tools are staged in `/sdcard/WearBridge/watch_root/`.

---

## 5. Step 4 — Root Method Options (`SM-R895F`)

### Option A: DirtyFrag (`CVE-2026-43284`) over Wi-Fi ADB (XDA #4810633)
- Reference: `[Guide] Root Galaxy Watch 4 on One UI 8` by *MedykPL* on XDA Forums.
- **How it works:** Exploits a page-cache write primitive over Wi-Fi ADB to load `dirtyfrag.ko`, temporarily disable SELinux & DEFEX, and `dd`-flash the Magisk-patched `boot.img` directly to the `boot` partition.
- **Important `SM-R895F` Warning:** Publicly released `JZG3` DirtyFrag binaries (`dirtyfrag_exploit`, `dirtyfrag.ko`) were compiled and tested for **Wi-Fi models (`SM-R860` / `SM-R870`)**. Do **not** blindly run `R860`/`R870` kernel modules on `SM-R895F` unless the XDA thread explicitly confirms `SM-R895F` compatibility or you recompile `dirtyfrag.ko` against `SM-R895F` kernel symbols per `docs/BUILDING.md`.

### Option B: NetOdin over Wireless Download Mode (Standard Watch4 Flash)
1. Repack the Magisk-patched `magisk-boot.img` as `boot.img` inside a `.tar` archive.
2. Boot the watch into **Download (Wireless)** mode using the hardware button menu (Step 2.3), press **Home** twice on the Download screen to start the Wi-Fi AP (`SM-R895F`), and connect your PC to the watch's Wi-Fi AP.
3. Open **NetOdin** on PC, load the patched `boot.img.tar` in the **AP** slot, and flash.
4. Reboot and install the Magisk APK on the watch to complete setup.
