# Rooting Samsung Galaxy Watch4 Classic LTE (`SM-R895F`) on One UI 8

> [!IMPORTANT]
> **Current Status:** Your `SM-R895F` (`BP2A.250325.020.R895FXXS2JZG3`) bootloader is **unlocked**, and your stock `boot.img` (`37,748,736` bytes, `ANDROID!`) has been extracted from `SAMFW.COM_SM-R895F_INU_R895FXXS2JZG3_fac.zip` to `/sdcard/WearBridge/watch_root/boot.img`.

---

## 1. Device & Firmware Details

- **Model:** `SM-R895F` (Galaxy Watch4 Classic LTE)
- **AP Version:** `R895FXXS2JZG3` (`BP2A.250325.020.R895FXXS2JZG3`, One UI 8 Watch / Android 16)
- **CSC Version:** `R895FOXX2JZG3` (`INU`)
- **Firmware Archive:** `/sdcard/WearBrigde/SAMFW.COM_SM-R895F_INU_R895FXXS2JZG3_fac.zip`
- **Watch Info Backup:** `/sdcard/wearbridge/watch_backup/` (`getprop.txt`, `system_info.txt`, `packages.txt`)

---

## 2. How to Unpack Firmware & Extract `boot.img`

The SamFW `.zip` contains 4 `.tar.md5` archives (`BL_...`, `AP_...`, `CP_...`, `CSC_...`). `boot.img.lz4` lives inside `AP_R895FXXS2JZG3_*.tar.md5`:

```sh
mkdir -p /sdcard/WearBridge/watch_root

# 1. Extract boot.img.lz4 directly from AP_*.tar.md5 inside the SamFW zip
unzip -p /sdcard/WearBrigde/SAMFW.COM_SM-R895F_INU_R895FXXS2JZG3_fac.zip \
  "AP_R895FXXS2JZG3_*.tar.md5" | tar -xOf - boot.img.lz4 > /sdcard/WearBridge/watch_root/boot.img.lz4

# 2. Decompress boot.img.lz4 -> boot.img (using lz4, magiskboot, or Python)
lz4 -d -f /sdcard/WearBridge/watch_root/boot.img.lz4 /sdcard/WearBridge/watch_root/boot.img
```

*(Keep the full `BL`, `AP`, `CP`, `CSC` `.tar.md5` files safe as your **NetOdin** rescue firmware.)*

---

## 3. Bootloader Unlock Reference (`SM-R895F`)

> [!WARNING]
> Unlocking the bootloader factory-resets the watch.

1. **Settings → About watch → Software information** → tap **Software version** 7 times.
2. **Settings → Developer options** → enable **OEM unlocking** (if shown) and **ADB debugging** / **Wireless debugging**.
3. Power off completely → hold **Home (top) + Back (bottom)** until **"Rebooting..."**, then press **Home** 3–4 times to open **Reboot Mode**.
4. Select **Download / Bootloader** (long-press **Home**), then follow the on-screen prompt to confirm **Device Unlock**.
5. Verify via ADB: `adb shell getprop ro.boot.flash.locked` returns `0`.

---

## 4. Root Method A — DirtyFrag (`NoszonyLab/galaxy-watch-wireless-root`)

- **Repository:** <https://github.com/NoszonyLab/galaxy-watch-wireless-root>
- **XDA Thread:** `[Guide] Root Galaxy Watch 4 on One UI 8` (Thread `#4810633`)
- **How it works:** Uses DirtyFrag (`CVE-2026-43284`) over Wi-Fi ADB to load `dfroot_w4.ko`, temporarily disable SELinux/DEFEX, and `dd`-write a Magisk 31.1 patched `boot.img` to `/dev/block/by-name/boot`.

### Why `SM-R895F` Needs a Rebuilt `dfroot_w4.ko`
- Prebuilt binaries in `bin/oneui8-r870/` and `bin/oneui8-r860/` only match `R870XXS2JZG3` and `R860XXS2JZG3` (`vermagic` must match `uname -r` on `SM-R895F`, e.g. `5.15.180-...-abR895FXXS2JZG3`).
- Do **not** flash or load `R860`/`R870` `.ko` modules on `SM-R895F` without rebuilding `dfroot_w4.ko` against `SM-R895F` kernel headers and symbol CRCs (`Module.symvers`).

### Kernel Source for `SM-R895F` (`Exynos W920` / `5.15.180`)
1. **Official Samsung Open Source Release Center (Exact `R895FXXS2JZG3` Kernel Source):**
   - Portal: <https://opensource.samsung.com>
   - Search **`SM-R895F`** (or wearable group `SM-R865F/SM-R875F/SM-R885F/SM-R895F`) and download the **`R895FXXS2JZG3`** open-source kernel archive.
2. **GitHub Repositories (Build Chain & Exynos W920 Kernel Reference):**
   - DirtyFrag module source, `Module.symvers.watch4`, & `docs/BUILDING.md`: <https://github.com/NoszonyLab/galaxy-watch-wireless-root>
   - Exynos W920 (`exynos5515`) Watch4 kernel tree reference: <https://github.com/techyminati/android_kernel_samsung_exynos5515>
   - Samsung OSRC kernel mirror reference: <https://github.com/djb77/samsung-kernel>

### Rebuilding `dfroot_w4.ko` for `SM-R895F` (from `docs/BUILDING.md`)
1. Extract `vmlinux` / symbol CRCs from your `SM-R895F` kernel build into `src/Module.symvers.watch4`.
2. Ensure `$KDIR` (`SM-R895F` `5.15.180` kernel tree) has `autoconf.h` with `CONFIG_DEBUG_INFO_BTF_MODULES=1` and `CONFIG_PAHOLE_VERSION=119`, and `vermagic` matches `adb shell uname -r` on `SM-R895F`.
3. Build the module with AOSP clang (`r450784e`):
   ```sh
   PATH="$KERNEL_TC:$PATH" make -C "$KDIR" M="$(pwd)/src" \
     CC="$KERNEL_TC/clang" LD="$KERNEL_TC/ld.lld" AR="$KERNEL_TC/llvm-ar" \
     NM="$KERNEL_TC/llvm-nm" OBJCOPY="$KERNEL_TC/llvm-objcopy" STRIP="$KERNEL_TC/llvm-strip" \
     LLVM=1 LLVM_IAS=1 ARCH=arm64 CROSS_COMPILE=aarch64-linux-gnu- \
     KBUILD_EXTRA_SYMBOLS="$(pwd)/src/Module.symvers.watch4" modules
   "$KERNEL_TC/llvm-strip" --strip-unneeded src/dfroot_w4.ko
   strings src/dfroot_w4.ko | grep vermagic
   ```
4. Patch `/sdcard/WearBridge/watch_root/boot.img` with **Magisk 31.1** (`magisk-boot.img`), place the rebuilt `dfroot_w4.ko` + `oneui8-r870` userland files in `/sdcard/WearBridge/watch_root/`, and run DirtyFrag over Wireless ADB.

---

## 5. Root Method B — BakaSU (`XDA #4811570`, `galaxy-watch-bakasu-boot-build`)

- **XDA Thread:** `[GUIDE][ROOT] How to Root Your Galaxy Watch with BakaSU` (Thread `#4811570`)
- **How it works:** Builds a custom **BakaSU (KernelSU)** `boot.img` `.tar.md5` via GitHub Actions (`galaxy-watch-bakasu-boot-build`), signed with your own `AVB_PRIVATE_KEY_B64`, and flashes it directly in **Wireless Download Mode** using **Brokkr Flash** (no `dfroot_w4.ko` exploit needed).
- **Suitability for `SM-R895F`:** BakaSU primarily targets **Galaxy Watch 6 / 7 / 8**, and requires a **matching Samsung kernel source + `galaxy-watch-bakasu-boot-build` device workflow** for your exact model (`SM-R895F` `5.15.180` `JZG3`). Check `galaxy-watch-bakasu-boot-build` for whether `SM-R895F` / Watch4 (`exynos5515`) is supported before flashing; do **not** flash a Watch6/7/8 `boot.img` on `SM-R895F`.

---

## 6. Warning: Do Not Flash Unsigned `boot.img` Directly via NetOdin
Per `NoszonyLab`: Samsung Verified Boot (**SVB**) rejects unsigned/Magisk-only `boot.img` flashed via NetOdin/Brokkr in Download Mode. Use DirtyFrag (`dd` to `boot` with unlocked bootloader) **or** a properly AVB-signed BakaSU `.tar.md5` built specifically for `SM-R895F`.
