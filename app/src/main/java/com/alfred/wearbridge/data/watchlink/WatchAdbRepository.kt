package com.alfred.wearbridge.data.watchlink

import android.content.Context
import android.content.SharedPreferences
import com.alfred.wearbridge.core.contract.PackageNames
import com.alfred.wearbridge.core.watchlink.WatchDebloatCatalog
import com.alfred.wearbridge.data.shell.RootShell
import com.alfred.wearbridge.data.shell.ShellExecutor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Live status of the phone-to-watch Wireless ADB automation channel. */
data class WatchAdbState(
    val adbAvailable: Boolean = false,
    val adbPath: String? = null,
    val endpoint: String = "",
    val connected: Boolean = false,
    val watchModel: String = "",
    val firmwareDisplayId: String = "",
    val cscSalesCode: String = "",
    val kernelRelease: String = "",
    val watchRootActive: Boolean = false,
    val busy: Boolean = false,
    val statusText: String = "Idle (Wireless ADB optional if WatchLink is active)",
    val lastOutput: String = "",
    val discoveredEndpoints: List<String> = emptyList(),
)

/**
 * Automates watch-side ADB commands directly from the phone over Wi-Fi ADB (using a local `adb`
 * binary via Root/Termux/Magisk when installed on the phone).
 *
 * Covers operations that cannot run over Data Layer alone or when WatchLink is not yet installed:
 * - Auto-discovering Wireless Debugging endpoints via `adb mdns services`
 * - Pairing (`adb pair`) & connecting (`adb connect`) to the Galaxy Watch
 * - Batch executing UAD / GitHub Galaxy Watch debloat & restore presets
 * - Reading Watch4 One UI 8 firmware & Magisk root readiness (`SM-R860` / `SM-R870` `JZG3`)
 * - Granting `gw4-adb-keeper` (`WRITE_SECURE_SETTINGS`) & enabling `adb_wifi_enabled`
 * - Enabling Health Platform Developer Mode & granting watch SHM/LibreWrist sensor permissions
 * - Enabling watch NFC & launching/configuring Google Wallet (`com.google.android.apps.walletnfcrel`)
 */
class WatchAdbRepository(
    context: Context? = null,
    private val shell: ShellExecutor = RootShell,
) {
    private val prefs: SharedPreferences? =
        context?.applicationContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(
        WatchAdbState(
            endpoint = prefs?.getString(KEY_ENDPOINT, "").orEmpty(),
        ),
    )
    val state: StateFlow<WatchAdbState> = _state.asStateFlow()

    fun setEndpoint(endpoint: String) {
        val clean = endpoint.trim()
        prefs?.edit()?.putString(KEY_ENDPOINT, clean)?.apply()
        _state.update { it.copy(endpoint = clean) }
    }

    /** Probes for a usable `adb` binary on the phone and discovers mDNS watch endpoints. */
    fun refreshStatus(): WatchAdbState {
        val adbBin = resolveAdbBinary()
        if (adbBin == null) {
            val next = _state.value.copy(
                adbAvailable = false,
                adbPath = null,
                connected = false,
                statusText = "No adb binary found on phone (install Termux android-tools or place adb in /data/local/tmp/adb); WatchLink remains available.",
            )
            _state.value = next
            return next
        }

        val mdns = discoverMdnsEndpoints(adbBin)
        val currentEndpoint = _state.value.endpoint.ifBlank { mdns.firstOrNull().orEmpty() }
        if (currentEndpoint.isNotBlank() && _state.value.endpoint.isBlank()) {
            prefs?.edit()?.putString(KEY_ENDPOINT, currentEndpoint)?.apply()
        }

        val probe = if (currentEndpoint.isNotBlank()) {
            probeWatchProperties(adbBin, currentEndpoint)
        } else {
            null
        }

        val next = _state.value.copy(
            adbAvailable = true,
            adbPath = adbBin,
            endpoint = currentEndpoint,
            discoveredEndpoints = mdns,
            connected = probe?.connected == true,
            watchModel = probe?.model.orEmpty(),
            firmwareDisplayId = probe?.displayId.orEmpty(),
            cscSalesCode = probe?.csc.orEmpty(),
            kernelRelease = probe?.kernel.orEmpty(),
            watchRootActive = probe?.rootActive == true,
            statusText = when {
                probe?.connected == true ->
                    "Connected to ${probe.model.ifBlank { currentEndpoint }} (${probe.displayId.ifBlank { "ADB ready" }})"
                mdns.isNotEmpty() ->
                    "Discovered ${mdns.size} Wireless ADB service(s); tap Connect"
                else ->
                    "adb ready ($adbBin); enter watch IP:PORT or tap Discover"
            },
        )
        _state.value = next
        return next
    }

    fun pairAndConnect(
        connectEndpoint: String,
        pairEndpoint: String = "",
        pairCode: String = "",
    ): Pair<Boolean, String> {
        val adbBin = resolveAdbBinary() ?: return false to "No adb binary found on phone"
        val cleanConnect = connectEndpoint.trim()
        if (cleanConnect.isBlank()) return false to "Enter watch Wireless ADB IP:PORT"
        if (!SAFE_ENDPOINT_REGEX.matches(cleanConnect)) return false to "Invalid IP:PORT format"

        _state.update { it.copy(busy = true, statusText = "Connecting to $cleanConnect…") }
        val cmds = mutableListOf<String>()
        val cleanPairEndpoint = pairEndpoint.trim()
        val cleanPairCode = pairCode.trim()
        if (cleanPairEndpoint.isNotBlank() && cleanPairCode.isNotBlank()) {
            if (!SAFE_ENDPOINT_REGEX.matches(cleanPairEndpoint) || !SAFE_CODE_REGEX.matches(cleanPairCode)) {
                _state.update { it.copy(busy = false, statusText = "Invalid pairing IP:PORT or code") }
                return false to "Invalid pairing IP:PORT or code"
            }
            cmds += "${shellQuote(adbBin)} pair ${shellQuote(cleanPairEndpoint)} ${shellQuote(cleanPairCode)}"
        }
        cmds += "${shellQuote(adbBin)} connect ${shellQuote(cleanConnect)}"
        val res = shell.exec(*cmds.toTypedArray(), timeoutSec = 25L)
        setEndpoint(cleanConnect)
        val probe = probeWatchProperties(adbBin, cleanConnect)
        val ok = res.ok && probe.connected
        val status = if (ok) {
            "Connected to ${probe.model.ifBlank { cleanConnect }}"
        } else {
            res.text.ifBlank { "ADB connection failed" }
        }
        _state.update {
            it.copy(
                adbAvailable = true,
                adbPath = adbBin,
                busy = false,
                connected = probe.connected,
                watchModel = probe.model,
                firmwareDisplayId = probe.displayId,
                cscSalesCode = probe.csc,
                kernelRelease = probe.kernel,
                watchRootActive = probe.rootActive,
                statusText = status,
                lastOutput = res.text,
            )
        }
        return ok to status
    }

    fun runDebloatPreset(preset: WatchDebloatCatalog.DebloatPreset, restore: Boolean): Pair<Boolean, String> {
        val (adbBin, serial) = ensureReadyEndpoint() ?: return false to "Watch ADB not connected"
        _state.update {
            it.copy(
                busy = true,
                statusText = "${if (restore) "Restoring" else "Freezing"} ${preset.packages.size} packages on $serial…",
            )
        }
        val script = preset.packages.joinToString("; ") { pkg ->
            val cmd = if (restore) "pm enable ${pkg.packageName}" else "pm disable-user --user 0 ${pkg.packageName}"
            "echo '>>> ${pkg.packageName}'; $cmd 2>&1"
        }
        val res = shell.exec("${shellQuote(adbBin)} -s ${shellQuote(serial)} shell ${shellQuote(script)}", timeoutSec = 30L)
        val summary = if (res.ok) {
            "${if (restore) "Restored" else "Froze"} ${preset.packages.size} packages (${preset.title})"
        } else {
            "ADB preset failed: ${res.text}"
        }
        _state.update { it.copy(busy = false, statusText = summary, lastOutput = res.text) }
        return res.ok to summary
    }

    fun setupGoogleWalletOnWatch(): Pair<Boolean, String> {
        val (adbBin, serial) = ensureReadyEndpoint() ?: return false to "Watch ADB not connected"
        _state.update { it.copy(busy = true, statusText = "Configuring NFC & Google Wallet on watch…") }
        val watchCmd = buildString {
            append("svc nfc enable 2>/dev/null || true; ")
            append("settings put global nfc_on 1 2>/dev/null || true; ")
            append("if pm path ${PackageNames.GOOGLE_WALLET} >/dev/null 2>&1; then ")
            append("echo 'Google Wallet installed; opening NFC Payment settings'; ")
            append("am start -a android.settings.NFC_PAYMENT_SETTINGS 2>/dev/null || true; ")
            append("else ")
            append("echo 'Google Wallet missing; opening Play Store on watch'; ")
            append("am start -a android.intent.action.VIEW -d 'market://details?id=${PackageNames.GOOGLE_WALLET}' 2>/dev/null || true; ")
            append("fi")
        }
        val res = shell.exec("${shellQuote(adbBin)} -s ${shellQuote(serial)} shell ${shellQuote(watchCmd)}", timeoutSec = 20L)
        val summary = if (res.ok) "Watch NFC enabled & Google Wallet configured" else "Watch Wallet setup failed: ${res.text}"
        _state.update { it.copy(busy = false, statusText = summary, lastOutput = res.text) }
        return res.ok to summary
    }

    fun setupHealthPlatformAndWatch4Dev(): Pair<Boolean, String> {
        val (adbBin, serial) = ensureReadyEndpoint() ?: return false to "Watch ADB not connected"
        _state.update { it.copy(busy = true, statusText = "Configuring Health Platform Dev Mode & ADB keeper on watch…") }
        val watchCmd = buildString {
            append("settings put global adb_wifi_enabled 1 2>/dev/null || true; ")
            append("pm grant com.gw4root.adbkeeper android.permission.WRITE_SECURE_SETTINGS 2>/dev/null || true; ")
            append("settings put global health_platform_developer_mode 1 2>/dev/null || true; ")
            append("settings put secure health_platform_developer_mode 1 2>/dev/null || true; ")
            append("for p in \$(pm list packages | cut -d: -f2 | grep -E 'shealthmonitor|\\.shm\$'); do ")
            append("pm grant \$p android.permission.BODY_SENSORS 2>/dev/null || true; ")
            append("pm grant \$p android.permission.ACTIVITY_RECOGNITION 2>/dev/null || true; ")
            append("pm grant \$p android.permission.HIGH_SAMPLING_RATE_SENSORS 2>/dev/null || true; ")
            append("appops set \$p SYSTEM_ALERT_WINDOW allow 2>/dev/null || true; ")
            append("done; ")
            append("echo 'Health Platform dev mode & sensor permissions applied'")
        }
        val res = shell.exec("${shellQuote(adbBin)} -s ${shellQuote(serial)} shell ${shellQuote(watchCmd)}", timeoutSec = 25L)
        val summary = if (res.ok) "Watch ADB keeper, Health Platform Dev Mode & sensor permissions applied" else "Watch dev setup failed: ${res.text}"
        _state.update { it.copy(busy = false, statusText = summary, lastOutput = res.text) }
        return res.ok to summary
    }

    fun toggleStockWatchShm(disableForLibreWrist: Boolean): Pair<Boolean, String> {
        val (adbBin, serial) = ensureReadyEndpoint() ?: return false to "Watch ADB not connected"
        val cmd = if (disableForLibreWrist) {
            "pm disable-user --user 0 ${PackageNames.SHM}"
        } else {
            "pm enable ${PackageNames.SHM}"
        }
        val res = shell.exec("${shellQuote(adbBin)} -s ${shellQuote(serial)} shell ${shellQuote(cmd)}", timeoutSec = 15L)
        val summary = if (res.ok) {
            if (disableForLibreWrist) "Disabled stock watch SHM (LibreWrist ready)" else "Re-enabled stock watch SHM"
        } else {
            "Failed to toggle stock watch SHM: ${res.text}"
        }
        _state.update { it.copy(statusText = summary, lastOutput = res.text) }
        return res.ok to summary
    }

    fun setWatchAirplaneMode(enable: Boolean): Boolean {
        val (adbBin, serial) = ensureReadyEndpoint() ?: return false
        val value = if (enable) "1" else "0"
        val svc = if (enable) "enable" else "disable"
        val res = shell.exec(
            "${shellQuote(adbBin)} -s ${shellQuote(serial)} shell ${shellQuote("cmd connectivity airplane-mode $svc 2>/dev/null || settings put global airplane_mode_on $value")}",
            timeoutSec = 10L,
        )
        return res.ok
    }

    fun runCustomShellCommand(command: String, asRoot: Boolean = false): Pair<Boolean, String> {
        val clean = command.trim()
        if (clean.isBlank()) return false to "Command is blank"
        val (adbBin, serial) = ensureReadyEndpoint() ?: return false to "Watch ADB not connected"
        _state.update { it.copy(busy = true, statusText = "Running watch shell command…") }
        val effectiveCmd = if (asRoot) "su -c ${shellQuote(clean)}" else clean
        val res = shell.exec("${shellQuote(adbBin)} -s ${shellQuote(serial)} shell ${shellQuote(effectiveCmd)}", timeoutSec = 30L)
        val summary = if (res.ok) "Command completed on $serial" else "Command failed (exit=${res.code})"
        _state.update { it.copy(busy = false, statusText = summary, lastOutput = res.text) }
        return res.ok to (res.text.ifBlank { summary })
    }

    fun checkWatch4RootReadiness(): Pair<Boolean, String> {
        val (adbBin, serial) = ensureReadyEndpoint() ?: return false to "Watch ADB not connected"
        _state.update { it.copy(busy = true, statusText = "Checking Watch4 One UI 8 root readiness…") }
        val watchCmd = buildString {
            append("echo MODEL=\$(getprop ro.product.model); ")
            append("echo BUILD=\$(getprop ro.build.display.id); ")
            append("echo CSC=\$(getprop ro.csc.sales_code); ")
            append("echo KERNEL=\$(uname -r); ")
            append("echo FLASH_LOCKED=\$(getprop ro.boot.flash.locked); ")
            append("echo OEM_UNLOCK_SUPPORTED=\$(getprop ro.oem_unlock_supported); ")
            append("echo ADB_WIFI=\$(settings get global adb_wifi_enabled); ")
            append("echo MAGISK_SU=\$(su -v 2>/dev/null || echo none)")
        }
        val watchRes = shell.exec("${shellQuote(adbBin)} -s ${shellQuote(serial)} shell ${shellQuote(watchCmd)}", timeoutSec = 15L)
        val localRes = shell.exec(
            "mkdir -p ${shellQuote(WATCH_ROOT_DIR)} && ls -1 ${shellQuote(WATCH_ROOT_DIR)} 2>/dev/null || true",
            timeoutSec = 5L,
        )
        val combined = buildString {
            appendLine("=== Watch ($serial) ===")
            appendLine(watchRes.text.ifBlank { "(no output)" })
            appendLine("=== Phone Staging ($WATCH_ROOT_DIR) ===")
            append(localRes.text.ifBlank { "(empty — place boot.img, Magisk armeabi-v7a files, DirtyFragSetup, dirtyfrag_exploit, Magisk*.apk here)" })
        }
        val summary = if (watchRes.ok) "Watch4 root readiness checked" else "Watch4 root check failed"
        _state.update { it.copy(busy = false, statusText = summary, lastOutput = combined) }
        return watchRes.ok to combined
    }

    fun patchWatchBootOnWatch(): Pair<Boolean, String> {
        val (adbBin, serial) = ensureReadyEndpoint() ?: return false to "Watch ADB not connected"
        _state.update { it.copy(busy = true, statusText = "Staging & patching boot.img on watch (armeabi-v7a)…") }
        val stageCheck = shell.exec(
            "test -f ${shellQuote("$WATCH_ROOT_DIR/boot.img")} && (test -f ${shellQuote("$WATCH_ROOT_DIR/boot_patch.sh")} || test -d ${shellQuote("$WATCH_ROOT_DIR/magisk-patch")})",
            timeoutSec = 5L,
        )
        if (!stageCheck.ok) {
            val msg = "Missing boot.img or Magisk boot_patch.sh in $WATCH_ROOT_DIR"
            _state.update { it.copy(busy = false, statusText = msg) }
            return false to msg
        }
        val cmds = buildString {
            append("${shellQuote(adbBin)} -s ${shellQuote(serial)} shell 'rm -rf /data/local/tmp/magisk-patch && mkdir -p /data/local/tmp/magisk-patch' && ")
            append("if [ -d ${shellQuote("$WATCH_ROOT_DIR/magisk-patch")} ]; then ${shellQuote(adbBin)} -s ${shellQuote(serial)} push ${shellQuote("$WATCH_ROOT_DIR/magisk-patch/.")} /data/local/tmp/magisk-patch/; fi && ")
            append("for f in boot_patch.sh util_functions.sh magiskboot magiskinit magisk32 stub.apk boot.img; do ")
            append("if [ -f ${shellQuote("$WATCH_ROOT_DIR")}/\"\$f\" ]; then ${shellQuote(adbBin)} -s ${shellQuote(serial)} push ${shellQuote("$WATCH_ROOT_DIR")}/\"\$f\" /data/local/tmp/magisk-patch/\"\$f\"; fi; ")
            append("done && ")
            append("${shellQuote(adbBin)} -s ${shellQuote(serial)} shell 'cd /data/local/tmp/magisk-patch && chmod 0755 * 2>/dev/null || true; BOOTMODE=false sh boot_patch.sh boot.img' && ")
            append("${shellQuote(adbBin)} -s ${shellQuote(serial)} pull /data/local/tmp/magisk-patch/new-boot.img ${shellQuote("$WATCH_ROOT_DIR/new-boot.img")}")
        }
        val res = shell.exec(cmds, timeoutSec = 90L)
        val summary = if (res.ok) "Patched boot.img on watch -> $WATCH_ROOT_DIR/new-boot.img" else "On-watch boot patch failed"
        _state.update { it.copy(busy = false, statusText = summary, lastOutput = res.text) }
        return res.ok to (res.text.ifBlank { summary })
    }

    fun runDirtyFragExploit(): Pair<Boolean, String> {
        val (adbBin, serial) = ensureReadyEndpoint() ?: return false to "Watch ADB not connected"
        _state.update { it.copy(busy = true, statusText = "Pushing & running DirtyFrag exploit on watch…") }
        val stageCheck = shell.exec(
            "test -f ${shellQuote("$WATCH_ROOT_DIR/DirtyFragSetup")} && test -f ${shellQuote("$WATCH_ROOT_DIR/dirtyfrag_exploit")}",
            timeoutSec = 5L,
        )
        if (!stageCheck.ok) {
            val msg = "Missing DirtyFragSetup or dirtyfrag_exploit in $WATCH_ROOT_DIR"
            _state.update { it.copy(busy = false, statusText = msg) }
            return false to msg
        }
        val cmds = buildString {
            append("if [ -f ${shellQuote("$WATCH_ROOT_DIR/dfroot_bootstrap")} ]; then sed -i 's/\\r\$//' ${shellQuote("$WATCH_ROOT_DIR/dfroot_bootstrap")}; fi && ")
            append("for f in DirtyFragSetup dirtyfrag_exploit dfroot_bootstrap new-boot.img; do ")
            append("if [ -f ${shellQuote("$WATCH_ROOT_DIR")}/\"\$f\" ]; then ${shellQuote(adbBin)} -s ${shellQuote(serial)} push ${shellQuote("$WATCH_ROOT_DIR")}/\"\$f\" /data/local/tmp/\"\$f\"; fi; ")
            append("done && ")
            append("${shellQuote(adbBin)} -s ${shellQuote(serial)} shell 'chmod 0755 /data/local/tmp/DirtyFragSetup /data/local/tmp/dirtyfrag_exploit /data/local/tmp/dfroot_bootstrap 2>/dev/null || true; /data/local/tmp/DirtyFragSetup & sleep 2; /data/local/tmp/dirtyfrag_exploit'")
        }
        val res = shell.exec(cmds, timeoutSec = 90L)
        val summary = if (res.ok) "DirtyFrag exploit finished on $serial" else "DirtyFrag exploit failed"
        _state.update { it.copy(busy = false, statusText = summary, lastOutput = res.text) }
        return res.ok to (res.text.ifBlank { summary })
    }

    fun installWatchMagiskApk(): Pair<Boolean, String> {
        val (adbBin, serial) = ensureReadyEndpoint() ?: return false to "Watch ADB not connected"
        _state.update { it.copy(busy = true, statusText = "Installing Magisk APK on watch…") }
        val findApk = shell.exec(
            "ls -1 ${shellQuote(WATCH_ROOT_DIR)}/*[Mm]agisk*.apk 2>/dev/null | head -n 1",
            timeoutSec = 5L,
        )
        val apkPath = findApk.text.lines().firstOrNull()?.trim().orEmpty()
        if (!findApk.ok || apkPath.isBlank()) {
            val msg = "No Magisk*.apk found in $WATCH_ROOT_DIR"
            _state.update { it.copy(busy = false, statusText = msg) }
            return false to msg
        }
        val res = shell.exec(
            "${shellQuote(adbBin)} -s ${shellQuote(serial)} install -r -d ${shellQuote(apkPath)}",
            timeoutSec = 45L,
        )
        val summary = if (res.ok) "Installed Magisk APK on watch ($serial)" else "Magisk APK install failed"
        _state.update { it.copy(busy = false, statusText = summary, lastOutput = res.text) }
        return res.ok to (res.text.ifBlank { summary })
    }

    private fun ensureReadyEndpoint(): Pair<String, String>? {
        val adbBin = _state.value.adbPath ?: resolveAdbBinary() ?: return null
        val endpoint = _state.value.endpoint.trim()
        if (endpoint.isBlank() || !SAFE_ENDPOINT_REGEX.matches(endpoint)) return null
        if (!_state.value.connected) {
            shell.exec("${shellQuote(adbBin)} connect ${shellQuote(endpoint)}", timeoutSec = 10L)
        }
        return adbBin to endpoint
    }

    private fun resolveAdbBinary(): String? {
        val probeCmd = buildString {
            append("for p in \$(command -v adb 2>/dev/null) ")
            append(CANDIDATE_ADB_PATHS.joinToString(" "))
            append("; do if [ -x \"\$p\" ]; then echo \"\$p\"; exit 0; fi; done; exit 1")
        }
        val res = shell.exec(probeCmd, timeoutSec = 5L)
        return if (res.ok) res.text.lines().firstOrNull()?.trim()?.takeIf { it.isNotBlank() } else null
    }

    private fun discoverMdnsEndpoints(adbBin: String): List<String> {
        val res = shell.exec("${shellQuote(adbBin)} mdns services 2>/dev/null || true", timeoutSec = 8L)
        if (!res.ok) return emptyList()
        return MDNS_ENDPOINT_REGEX.findAll(res.text)
            .map { it.value }
            .distinct()
            .toList()
    }

    private data class WatchProbeResult(
        val connected: Boolean,
        val model: String = "",
        val displayId: String = "",
        val csc: String = "",
        val kernel: String = "",
        val rootActive: Boolean = false,
    )

    private fun probeWatchProperties(adbBin: String, endpoint: String): WatchProbeResult {
        val cmd = "${shellQuote(adbBin)} -s ${shellQuote(endpoint)} shell " +
            shellQuote(
                "echo MODEL=\$(getprop ro.product.model); " +
                    "echo DISPLAY=\$(getprop ro.build.display.id); " +
                    "echo CSC=\$(getprop ro.csc.sales_code); " +
                    "echo KERNEL=\$(uname -r); " +
                    "echo ROOT=\$(su -c id 2>/dev/null | grep -c 'uid=0' || echo 0)",
            )
        val res = shell.exec(cmd, timeoutSec = 10L)
        if (!res.ok) return WatchProbeResult(connected = false)
        val map = res.text.lines()
            .mapNotNull { line ->
                val idx = line.indexOf('=')
                if (idx <= 0) null else line.substring(0, idx).trim() to line.substring(idx + 1).trim()
            }
            .toMap()
        if (map["MODEL"].isNullOrBlank() && map["DISPLAY"].isNullOrBlank()) {
            return WatchProbeResult(connected = false)
        }
        return WatchProbeResult(
            connected = true,
            model = map["MODEL"].orEmpty(),
            displayId = map["DISPLAY"].orEmpty(),
            csc = map["CSC"].orEmpty(),
            kernel = map["KERNEL"].orEmpty(),
            rootActive = map["ROOT"] == "1",
        )
    }

    companion object {
        private const val PREFS_NAME = "watch_adb"
        private const val KEY_ENDPOINT = "last_endpoint"
        private const val WATCH_ROOT_DIR = "/sdcard/WearBridge/watch_root"
        private val SAFE_ENDPOINT_REGEX = Regex("^[a-zA-Z0-9._-]+:[0-9]{1,5}$")
        private val SAFE_CODE_REGEX = Regex("^[0-9]{4,8}$")
        private val MDNS_ENDPOINT_REGEX = Regex("\\b\\d{1,3}(?:\\.\\d{1,3}){3}:\\d{2,5}\\b")
        private val CANDIDATE_ADB_PATHS = listOf(
            "/data/local/tmp/adb",
            "/data/adb/adb",
            "/data/data/com.termux/files/usr/bin/adb",
            "/system/bin/adb",
            "/system/xbin/adb",
            "/vendor/bin/adb",
        )

        private fun shellQuote(value: String): String =
            "'" + value.replace("'", "'\"'\"'") + "'"
    }
}
