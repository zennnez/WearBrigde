package com.alfred.wearbridge.data.watchlink

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.util.Base64
import com.alfred.wearbridge.core.contract.PackageNames
import com.alfred.wearbridge.core.watchlink.WatchDebloatCatalog
import com.alfred.wearbridge.data.shell.RootShell
import com.alfred.wearbridge.data.shell.ShellExecutor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipFile

/** Installed Magisk module metadata on the watch (`/data/adb/modules/<id>`). */
data class WatchMagiskModule(
    val id: String,
    val name: String,
    val version: String = "",
    val enabled: Boolean = true,
    val pendingRemove: Boolean = false,
    val hasWebUi: Boolean = false,
)

/** Magisk `policies` entry on the watch (`policy`: 2 = grant, 1 = deny). */
data class WatchMagiskSuPolicy(
    val uid: Int,
    val packageName: String = "",
    val policy: Int = 2,
)

/** Watch app entry for one-tap Magisk superuser toggling. */
data class WatchSuApp(
    val uid: Int,
    val packageName: String,
    val appName: String = "",
    val isSystem: Boolean = false,
    val granted: Boolean = false,
)

/** Installed LSPosed module & scope entry on the watch (`/data/adb/lspd/config/modules_config.db`). */
data class WatchLspModule(
    val mid: Int,
    val packageName: String,
    val enabled: Boolean = true,
    val scopes: List<String> = emptyList(),
)

/** Live payment & HCE wallet snapshot queried from the connected watch. */
data class WatchPaymentSnapshot(
    val defaultComponent: String = "",
    val walletHolders: String = "",
    val nfcOn: Boolean = false,
    val hceServices: List<String> = emptyList(),
)

/** Live status of the phone-to-watch Wireless ADB automation channel. */
enum class WatchInstallKind {
    NONE,
    APK,
    MAGISK_MODULE,
    ROOT_TASK,
}

data class WatchAdbState(
    val adbAvailable: Boolean = false,
    val adbPath: String? = null,
    val endpoint: String = "",
    val pairEndpoint: String = "",
    val pairCode: String = "",
    val connected: Boolean = false,
    val watchModel: String = "",
    val firmwareDisplayId: String = "",
    val cscSalesCode: String = "",
    val kernelRelease: String = "",
    val watchRootActive: Boolean = false,
    val magiskVersion: String = "",
    val zygiskEnabled: Boolean = false,
    val denylistEnabled: Boolean = false,
    val magiskModules: List<WatchMagiskModule> = emptyList(),
    val magiskSuPolicies: List<WatchMagiskSuPolicy> = emptyList(),
    val watchSuApps: List<WatchSuApp> = emptyList(),
    val lspInstalled: Boolean = false,
    val lspVersion: String = "",
    val lspModules: List<WatchLspModule> = emptyList(),
    val webUiModuleId: String = "",
    val webUiLocalDir: String = "",
    val watchIconsDir: String = "",
    val iconsVersion: Int = 0,
    val suAppFilter: String = "",
    val showSystemSuApps: Boolean = true,
    val installedWatchPackages: Set<String> = emptySet(),
    val installProgress: Float? = null,
    val installProgressLabel: String = "",
    val installKind: WatchInstallKind = WatchInstallKind.NONE,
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
    private val appContext: Context? = context?.applicationContext
    private val prefs: SharedPreferences? =
        appContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val discoveryLock = Any()

    private val _state = MutableStateFlow(
        WatchAdbState(
            endpoint = prefs?.getString(KEY_ENDPOINT, "").orEmpty(),
            suAppFilter = prefs?.getString(KEY_SU_FILTER, "").orEmpty(),
            showSystemSuApps = prefs?.getBoolean(KEY_SU_SHOW_SYSTEM, true) ?: true,
        ),
    )
    val state: StateFlow<WatchAdbState> = _state.asStateFlow()

    fun setWatchSuFilter(filter: String, showSystem: Boolean) {
        prefs?.edit()
            ?.putString(KEY_SU_FILTER, filter)
            ?.putBoolean(KEY_SU_SHOW_SYSTEM, showSystem)
            ?.apply()
        _state.update { it.copy(suAppFilter = filter, showSystemSuApps = showSystem) }
    }

    fun setEndpoint(endpoint: String) {
        val clean = endpoint.trim()
        prefs?.edit()?.putString(KEY_ENDPOINT, clean)?.apply()
        _state.update { it.copy(endpoint = clean) }
    }

    private fun saveConnectionDetails(endpoint: String, pairEndpoint: String, pairCode: String) {
        val cleanEndpoint = endpoint.trim()
        val cleanPairEndpoint = pairEndpoint.trim()
        val cleanPairCode = pairCode.trim()
        prefs?.edit()
            ?.putString(KEY_ENDPOINT, cleanEndpoint)
            ?.putString(KEY_PAIR_ENDPOINT, cleanPairEndpoint)
            ?.putString(KEY_PAIR_CODE, cleanPairCode)
            ?.apply()
        _state.update {
            it.copy(
                endpoint = cleanEndpoint,
                pairEndpoint = cleanPairEndpoint,
                pairCode = cleanPairCode,
            )
        }
    }

    private fun clearPairingDetails(connectedEndpoint: String) {
        val cleanEndpoint = connectedEndpoint.trim()
        prefs?.edit()
            ?.putString(KEY_ENDPOINT, cleanEndpoint)
            ?.remove(KEY_PAIR_ENDPOINT)
            ?.remove(KEY_PAIR_CODE)
            ?.apply()
        _state.update {
            it.copy(
                endpoint = cleanEndpoint,
                pairEndpoint = "",
                pairCode = "",
            )
        }
    }

    /** Probes for a usable `adb` binary on the phone and discovers mDNS watch endpoints. */
    fun refreshStatus(): WatchAdbState {
        _state.update { it.copy(busy = true) }
        val adbBin = resolveAdbBinary()
        if (adbBin == null) {
            val next = _state.value.copy(
                adbAvailable = false,
                adbPath = null,
                connected = false,
                busy = false,
                statusText = "No adb binary found on phone (install Termux android-tools or place adb in /data/local/tmp/adb); WatchLink remains available.",
            )
            _state.value = next
            return next
        }

        val devRes = shell.exec("${adbBinCmd(adbBin)} devices 2>/dev/null || true", timeoutSec = 5L)
        val onlineNet = devRes.text.lines()
            .mapNotNull { line ->
                val parts = line.trim().split(Regex("\\s+"))
                if (parts.size >= 2 && parts[1] == "device" && SAFE_ENDPOINT_REGEX.matches(parts[0])) parts[0] else null
            }

        val mdns = discoverMdnsEndpoints(adbBin)
        var currentEndpoint = onlineNet.firstOrNull { it == _state.value.endpoint }
            ?: onlineNet.firstOrNull()
            ?: _state.value.endpoint.ifBlank { mdns.firstOrNull().orEmpty() }
        if (currentEndpoint.isNotBlank() && _state.value.endpoint.isBlank()) {
            prefs?.edit()?.putString(KEY_ENDPOINT, currentEndpoint)?.apply()
        }

        var probe = if (currentEndpoint.isNotBlank()) {
            probeWatchProperties(adbBin, currentEndpoint)
        } else {
            null
        }
        if (probe?.connected != true) {
            val candidates = (listOf(currentEndpoint) + mdns).filter { it.isNotBlank() && SAFE_ENDPOINT_REGEX.matches(it) }.distinct()
            for (candidate in candidates) {
                val connRes = shell.exec("${adbBinCmd(adbBin)} connect ${shellQuote(candidate)}", timeoutSec = 8L)
                if (connRes.ok && !connRes.text.contains("failed", ignoreCase = true) && !connRes.text.contains("cannot", ignoreCase = true)) {
                    val candidateProbe = probeWatchProperties(adbBin, candidate)
                    if (candidateProbe.connected) {
                        currentEndpoint = candidate
                        setEndpoint(candidate)
                        probe = candidateProbe
                        break
                    }
                }
            }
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
            busy = false,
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
        val cleanInput = connectEndpoint.trim()
        val cleanPairTarget = pairEndpoint.trim().ifBlank { cleanInput }
        val cleanPairCode = pairCode.trim()
        saveConnectionDetails(cleanInput, if (cleanPairCode.isNotBlank()) cleanPairTarget else "", cleanPairCode)
        val adbBin = resolveAdbBinary() ?: return false to "No adb binary found on phone"
        if (cleanInput.isBlank()) return false to "Enter watch Wireless ADB IP:PORT"
        if (!SAFE_ENDPOINT_REGEX.matches(cleanInput)) return false to "Invalid IP:PORT format"

        _state.update { it.copy(busy = true, statusText = "Connecting to $cleanInput…") }
        var targetEndpoint = cleanInput
        var pairOutput = ""
        if (cleanPairCode.isNotBlank()) {
            if (!SAFE_ENDPOINT_REGEX.matches(cleanPairTarget) || !SAFE_CODE_REGEX.matches(cleanPairCode)) {
                _state.update { it.copy(busy = false, statusText = "Invalid pairing IP:PORT or code") }
                return false to "Invalid pairing IP:PORT or code"
            }
            val pairRes = shell.exec(
                "${adbBinCmd(adbBin)} pair ${shellQuote(cleanPairTarget)} ${shellQuote(cleanPairCode)}",
                timeoutSec = 20L,
            )
            pairOutput = pairRes.text
            if (!pairRes.ok) {
                val msg = pairOutput.ifBlank { "ADB pairing failed" }
                _state.update { it.copy(busy = false, statusText = msg, lastOutput = pairOutput) }
                return false to msg
            }
            // If user entered the pairing IP:port as the single IP:port field, resolve the main debug port via mDNS.
            if (cleanPairTarget == cleanInput) {
                val hostIp = cleanInput.substringBefore(':')
                val mdns = discoverMdnsEndpoints(adbBin)
                targetEndpoint = mdns.firstOrNull { it.startsWith("$hostIp:") && it != cleanPairTarget }
                    ?: mdns.firstOrNull()
                    ?: cleanInput
            }
        }

        var res = shell.exec("${adbBinCmd(adbBin)} connect ${shellQuote(targetEndpoint)}", timeoutSec = 15L)
        var probe = probeWatchProperties(adbBin, targetEndpoint)
        if (!probe.connected && cleanPairCode.isNotBlank()) {
            // Wear OS TLS pairing sometimes requires a fresh adb server + mDNS re-probe before connect succeeds.
            shell.exec(
                "${adbBinCmd(adbBin)} kill-server >/dev/null 2>&1 || true",
                "${adbBinCmd(adbBin)} start-server >/dev/null 2>&1 || true",
                timeoutSec = 15L,
            )
            val hostIp = cleanInput.substringBefore(':')
            val mdns = discoverMdnsEndpoints(adbBin)
            targetEndpoint = mdns.firstOrNull { it.startsWith("$hostIp:") && it != cleanPairTarget }
                ?: targetEndpoint
            res = shell.exec("${adbBinCmd(adbBin)} connect ${shellQuote(targetEndpoint)}", timeoutSec = 15L)
            probe = probeWatchProperties(adbBin, targetEndpoint)
        }
        val ok = res.ok && probe.connected
        if (ok) {
            clearPairingDetails(targetEndpoint)
        }
        val combinedOut = listOf(pairOutput, res.text).filter { it.isNotBlank() }.joinToString("\n")
        val status = if (ok) {
            "Connected to ${probe.model.ifBlank { targetEndpoint }}"
        } else {
            combinedOut.ifBlank { "ADB connection failed" }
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
                lastOutput = combinedOut,
            )
        }
        return ok to status
    }

    /** Queries installed watch packages (`pm list packages`) so Debloater hides missing packages. */
    fun refreshInstalledWatchPackages(): Set<String> {
        val (adbBin, serial) = ensureReadyEndpoint() ?: return _state.value.installedWatchPackages
        val res = shell.exec(
            "${adbBinCmd(adbBin)} -s ${shellQuote(serial)} shell 'pm list packages 2>/dev/null'",
            timeoutSec = 15L,
        )
        if (!res.ok) return _state.value.installedWatchPackages
        val pkgs = res.text.lines()
            .mapNotNull { line ->
                val raw = line.trim()
                if (raw.startsWith("package:")) raw.removePrefix("package:").trim() else null
            }
            .filter { it.isNotEmpty() }
            .toSet()
        if (pkgs.isNotEmpty()) {
            _state.update { it.copy(installedWatchPackages = pkgs) }
        }
        return pkgs
    }

    /** Executes single-package `disable`, `enable`, or `uninstall` cleanly (handling `--user 0`). */
    fun runDebloatPackageAction(action: String, packageName: String): Pair<Boolean, String> {
        val pkg = packageName.trim()
        if (!pkg.matches(Regex("^[a-zA-Z0-9._-]+$"))) return false to "Invalid package name: $pkg"
        if (action != "enable" && pkg in WatchDebloatCatalog.PROTECTED_PACKAGES) {
            return false to "Refused: $pkg is a core watch package"
        }
        val (adbBin, serial) = ensureReadyEndpoint() ?: return false to "Watch ADB not connected"
        _state.update { it.copy(busy = true, statusText = "Running $action on $pkg…") }
        val watchCmd = when (action) {
            "enable" -> "pm enable ${shellQuote(pkg)} 2>&1"
            "disable" -> "pm disable-user --user 0 ${shellQuote(pkg)} 2>&1"
            "uninstall" ->
                "if ! pm path ${shellQuote(pkg)} >/dev/null 2>&1; then echo 'NOT_INSTALLED: $pkg'; exit 1; fi; " +
                    "(pm uninstall -k --user 0 ${shellQuote(pkg)} 2>&1 || pm uninstall ${shellQuote(pkg)} 2>&1)"
            else -> return false to "Unsupported package action: $action"
        }
        val res = shell.exec("${adbBinCmd(adbBin)} -s ${shellQuote(serial)} shell ${shellQuote(watchCmd)}", timeoutSec = 20L)
        val out = res.text
        val missing = out.contains("NOT_INSTALLED:")
        val failed = missing || !res.ok || out.contains("Failure", ignoreCase = true) || out.contains("DELETE_FAILED", ignoreCase = true)
        val summary = when {
            missing -> "$pkg is already missing / not installed on watch"
            action == "uninstall" && !failed -> "Uninstalled $pkg for user 0"
            action == "disable" && !failed -> "Froze $pkg"
            action == "enable" && !failed -> "Enabled $pkg"
            else -> "Package $action failed for $pkg: ${out.lines().firstOrNull { it.isNotBlank() }.orEmpty()}"
        }
        _state.update { cur ->
            val updatedInstalled = if (action == "uninstall" && (!failed || missing)) {
                cur.installedWatchPackages - pkg
            } else {
                cur.installedWatchPackages
            }
            cur.copy(
                busy = false,
                installedWatchPackages = updatedInstalled,
                statusText = summary,
                lastOutput = out.ifBlank { summary },
            )
        }
        return !failed to summary
    }

    /** Executes `WatchPluginCommand` equivalents directly over ADB/su when WatchLink is not installed. */
    fun runWatchToolkitCommandOverAdb(commandWire: String, argsJson: String): Triple<Boolean, String, String> {
        val (adbBin, serial) = ensureReadyEndpoint() ?: return Triple(false, "Watch ADB not connected", "")
        val args = runCatching {
            if (argsJson.isBlank()) org.json.JSONObject() else org.json.JSONObject(argsJson)
        }.getOrElse { org.json.JSONObject() }
        if (commandWire == "PACKAGE_MANAGE") {
            val act = args.optString("action", "list")
            if (act in setOf("disable", "enable", "uninstall")) {
                val r = runDebloatPackageAction(act, args.optString("pkg", ""))
                return Triple(r.first, r.second, _state.value.lastOutput)
            }
        }
        _state.update { it.copy(busy = true, statusText = "Running $commandWire over ADB…") }
        val shellScript = buildToolkitShellForAdb(commandWire, args)
        val res = shell.exec("${adbBinCmd(adbBin)} -s ${shellQuote(serial)} shell ${shellQuote(shellScript)}", timeoutSec = 30L)
        val ok = res.ok && !res.text.contains("Failure", ignoreCase = true)
        val summary = res.text.lines().lastOrNull { it.isNotBlank() } ?: "$commandWire finished"
        _state.update { it.copy(busy = false, statusText = summary, lastOutput = res.text.ifBlank { summary }) }
        return Triple(ok, summary, res.text)
    }

    private fun buildToolkitShellForAdb(commandWire: String, args: org.json.JSONObject): String = when (commandWire) {
        "SHM_TOOLKIT", "UNLOCK_SLEEP_APNEA" -> {
            val act = if (commandWire == "UNLOCK_SLEEP_APNEA") "unlock_apnea" else args.optString("action", "status")
            val pkg = PackageNames.SHM
            if (act == "status") {
                "echo PKG=\$(pm path $pkg 2>/dev/null); " +
                    "echo HP_DEV_GLOBAL=\$(settings get global health_platform_developer_mode); " +
                    "echo HP_DEV_WEAR=\$(settings get global wear_health_platform_dev_mode); " +
                    "echo CSC=\$(getprop ro.csc.sales_code) BOOT_LOCKED=\$(getprop ro.boot.flash.locked); " +
                    "su -c 'for f in /data/user/0/$pkg/shared_prefs/*.xml; do [ -f \"\$f\" ] || continue; " +
                    "echo \"--- \$(basename \"\$f\") ---\"; grep -E \"<(boolean|int|long|string)\" \"\$f\" 2>/dev/null | head -n 25; done'"
            } else {
                "dumpsys deviceidle whitelist +$pkg 2>/dev/null || true; " +
                    "pm grant $pkg android.permission.BODY_SENSORS 2>/dev/null || true; " +
                    "pm grant $pkg android.permission.BODY_SENSORS_BACKGROUND 2>/dev/null || true; " +
                    "settings put global health_platform_developer_mode 1 2>/dev/null || true; " +
                    "settings put secure health_platform_developer_mode 1 2>/dev/null || true; " +
                    "settings put global wear_health_platform_dev_mode 1 2>/dev/null || true; " +
                    "am force-stop $pkg 2>/dev/null || true; echo SHM_TOOLKIT_${act}_DONE"
            }
        }
        "SHEALTH_LABS" -> {
            val act = args.optString("action", "status")
            val pkg = "com.samsung.android.wear.shealth"
            if (act == "status") {
                "echo SHEALTH=\$(pm path $pkg 2>/dev/null); " +
                    "echo HP_DEV_WEAR=\$(settings get global wear_health_platform_dev_mode); " +
                    "su -c 'for f in /data/user/0/$pkg/shared_prefs/*.xml; do [ -f \"\$f\" ] || continue; " +
                    "case \"\$f\" in *Firebase*|*Analytics*|*firebase*) continue ;; esac; " +
                    "echo \"--- \$(basename \"\$f\") ---\"; grep -E \"<(boolean|int|long|string)\" \"\$f\" 2>/dev/null | head -n 30; done'"
            } else {
                "settings put global wear_health_platform_dev_mode 1 2>/dev/null || true; " +
                    "pm grant $pkg android.permission.BODY_SENSORS 2>/dev/null || true; " +
                    "pm grant $pkg android.permission.ACTIVITY_RECOGNITION 2>/dev/null || true; " +
                    "am force-stop $pkg 2>/dev/null || true; echo SHEALTH_LABS_${act}_DONE"
            }
        }
        "FOTA_GUARD" -> {
            val act = args.optString("action", "status")
            if (act == "status") {
                "pm list packages -e com.wssyncmldm com.sec.android.soagent; echo ===DISABLED===; pm list packages -d com.wssyncmldm com.sec.android.soagent"
            } else {
                val op = if (act == "restore") "pm enable" else "pm disable-user --user 0"
                "su -c 'for p in com.wssyncmldm com.sec.android.soagent com.samsung.android.wearable.setupwizard.fota; do $op \"\$p\" 2>&1 || true; done'"
            }
        }
        "NATIVE_APPS" -> {
            val act = args.optString("action", "status")
            val pkg = args.optString("pkg", "")
            val targets = listOf(
                "com.samsung.android.watch.cameracontroller",
                "com.samsung.android.watch.watchface.portrait",
                "com.samsung.android.app.sreminder",
            )
            when {
                act == "status" -> targets.joinToString("; ") { p -> "echo \"$p=\$(pm list packages -e $p | wc -l)\"" }
                act == "enable_all" -> targets.joinToString("; ") { p -> "pm enable $p 2>&1 || true" }
                else -> "pm enable ${shellQuote(pkg)} 2>&1"
            }
        }
        "POWER_OPTIMIZE" -> {
            when (args.optString("action", "audit")) {
                "audit" -> "dumpsys battery 2>/dev/null | head -n 25; pm list packages -d | wc -l; settings get global cached_apps_freezer"
                "apply_safe", "tune_doze" -> "settings put global wifi_scan_always_enabled 0; settings put global ble_scan_always_enabled 0; settings put global cached_apps_freezer enabled; echo SAFE_SAVER_APPLIED"
                "apply_deep" -> "settings put global wifi_scan_always_enabled 0; settings put global ble_scan_always_enabled 0; settings put global cached_apps_freezer enabled; settings put global device_idle_constants inactive_to=300000,light_after_inactive_to=60000,min_deep_maintenance_time=3600000; echo DEEP_SAVER_APPLIED"
                else -> "settings delete global device_idle_constants 2>/dev/null || true; settings put global wifi_scan_always_enabled 1; settings put global ble_scan_always_enabled 1; echo POWER_RESTORED"
            }
        }
        "MODE_CONTROL" -> {
            val act = args.optString("action", "status")
            val v = if (args.optString("value") == "on" || args.optString("value") == "priority") 1 else 0
            when (act) {
                "status" -> "echo ZEN=\$(settings get global zen_mode); echo THEATER=\$(settings get global theater_mode_on); echo BEDTIME=\$(settings get global bedtime_mode_on); echo POWER_SAVE=\$(settings get global low_power)"
                "bedtime" -> "settings put global bedtime_mode_on $v; echo BEDTIME=$v"
                "theater" -> "settings put global theater_mode_on $v; echo THEATER=$v"
                "dnd" -> "cmd notification set_dnd ${if (v == 1) "priority" else "off"}; echo DND=$v"
                "battery_saver" -> "settings put global low_power $v; echo LOW_POWER=$v"
                "water_lock" -> "settings put system clockwork_water_lock_state $v 2>/dev/null || true; echo WATER_LOCK=$v"
                else -> "cmd connectivity airplane-mode ${if (v == 1) "enable" else "disable"} 2>/dev/null || true"
            }
        }
        "SYSTEM_TWEAKS" -> {
            when (args.optString("action", "status")) {
                "status" ->
                    "echo ANIM=\$(settings get global animator_duration_scale); " +
                        "echo TIMEOUT=\$(settings get system screen_off_timeout); " +
                        "echo ADB_WIFI=\$(settings get global adb_wifi_enabled); " +
                        "echo ASSISTANT=\$(settings get secure assistant); " +
                        "echo VOICE_SVC=\$(settings get secure voice_interaction_service); " +
                        "echo GESTURE_ON=\$(settings get global setting_gesture_launch_on); " +
                        "echo GESTURE_APP=\$(settings get global setting_gesture_launch_app); " +
                        "echo HOME_2X=\$(settings get global setting_home_key_double_press); " +
                        "echo FONT_SCALE=\$(settings get system font_scale); " +
                        "echo TILT_WAKE=\$(settings get global ambient_tilt_to_wake); " +
                        "echo TOUCH_WAKE=\$(settings get global ambient_touch_to_wake); " +
                        "echo BEZEL_WAKE=\$(settings get global setting_wake_by_turning_bezel); " +
                        "echo TOUCH_SENS=\$(settings get system setting_touch_sensitivity_on); " +
                        "echo STAY_AWAKE=\$(settings get global stay_on_while_plugged_in); " +
                        "echo AUTO_RESUME=\$(settings get global wear_activity_auto_resume_timeout_ms); " +
                        "echo FREEZER=\$(settings get global cached_apps_freezer); wm density"
                "anim" -> {
                    val s = args.optString("scale", "0.5")
                    "settings put global window_animation_scale $s; settings put global transition_animation_scale $s; settings put global animator_duration_scale $s; echo ANIM=$s"
                }
                "timeout" -> {
                    val ms = args.optLong("ms", 30_000L)
                    "settings put system screen_off_timeout $ms; echo TIMEOUT=$ms"
                }
                "adb" -> {
                    val v = if (args.optBoolean("enabled", true)) 1 else 0
                    "settings put global adb_wifi_enabled $v; settings put global adb_allowed_connection_time 0; echo ADB_WIFI=$v"
                }
                "font" -> {
                    val s = args.optString("scale", "1.0").toDoubleOrNull()?.coerceIn(0.7, 1.5) ?: 1.0
                    "settings put system font_scale $s; settings put system device_font_scale $s; echo FONT_SCALE=$s"
                }
                "tilt_wake" -> {
                    val v = if (args.optBoolean("enabled", true)) 1 else 0
                    "settings put global ambient_tilt_to_wake $v; echo TILT_WAKE=$v"
                }
                "touch_wake" -> {
                    val v = if (args.optBoolean("enabled", true)) 1 else 0
                    "settings put global ambient_touch_to_wake $v; echo TOUCH_WAKE=$v"
                }
                "bezel_wake" -> {
                    val v = if (args.optBoolean("enabled", true)) 1 else 0
                    "settings put global setting_wake_by_turning_bezel $v; echo BEZEL_WAKE=$v"
                }
                "touch_sensitivity" -> {
                    val v = if (args.optBoolean("enabled", false)) 1 else 0
                    "settings put system setting_touch_sensitivity_on $v; echo TOUCH_SENS=$v"
                }
                "stay_awake" -> {
                    val v = if (args.optBoolean("enabled", false)) 7 else 0
                    "settings put global stay_on_while_plugged_in $v; echo STAY_AWAKE=$v"
                }
                "auto_resume" -> {
                    val ms = args.optLong("ms", 2147483647L)
                    "settings put global wear_activity_auto_resume_timeout_ms $ms; settings put global wear_activity_auto_resume_timeout_set_by_user 1; echo AUTO_RESUME=$ms"
                }
                "density" -> {
                    val d = args.optString("dpi", "0").toIntOrNull() ?: 0
                    if (d in 160..480) "wm density $d" else "wm density reset"
                }
                "assistant" -> {
                    val comp = args.optString("component", "").trim()
                    if (comp.isBlank()) {
                        "settings delete secure assistant 2>/dev/null || true; settings delete secure voice_interaction_service 2>/dev/null || true; echo ASSISTANT_CLEARED=1"
                    } else {
                        "settings put secure assistant ${shellQuote(comp)}; settings put secure voice_interaction_service ${shellQuote(comp)}; echo ASSISTANT=$comp"
                    }
                }
                "gesture" -> {
                    val app = args.optString("launchApp", "").trim()
                    val home2x = args.optString("homeDoublePress", "").trim()
                    if (home2x.isNotEmpty()) {
                        "settings put global setting_home_key_double_press ${shellQuote(home2x)}; echo HOME_2X=$home2x"
                    } else if (app.isBlank()) {
                        "settings put global setting_gesture_launch_on 0; settings delete global setting_gesture_launch_app 2>/dev/null || true; echo GESTURE_CLEARED=1"
                    } else {
                        "settings put global setting_gesture_launch_on 1; settings put global setting_gesture_launch_app ${shellQuote(app)}; echo GESTURE_APP=$app"
                    }
                }
                "wrist" -> {
                    val mute = args.optBoolean("muteOffBody", true)
                    "settings put global mute_streams_affected ${if (mute) 1 else 0} 2>/dev/null || true; echo WRIST_MUTE=$mute"
                }
                else -> "echo TWEAK_APPLIED"
            }
        }
        "DIAGNOSTICS" -> when (args.optString("action", "snapshot")) {
            "logcat" -> "logcat -d -t ${args.optInt("lines", 150).coerceIn(20, 400)}"
            "prefs_list" -> "su -c 'for f in /data/user/0/com.samsung.android.wear.shealth/shared_prefs/*.xml; do [ -f \"\$f\" ] || continue; " +
                "case \"\$f\" in *Firebase*|*Analytics*|*firebase*) continue ;; esac; " +
                "echo \"=== \$(basename \"\$f\") ===\"; grep -E \"<(boolean|int|long|string)\" \"\$f\" 2>/dev/null | head -n 30; done'"
            else -> "getprop ro.product.model; getprop ro.build.display.id; getprop ro.csc.sales_code; uptime; free -m"
        }
        "CSC_SPOOF" -> "echo SALES=\$(getprop ro.csc.sales_code); echo ISO=\$(getprop ro.csc.countryiso_code)"
        else -> "echo PACKAGE_MANAGE_LIST; pm list packages -e --user 0 | head -n 40"
    }

    fun runDebloatPreset(preset: WatchDebloatCatalog.DebloatPreset, restore: Boolean): Pair<Boolean, String> {
        val (adbBin, serial) = ensureReadyEndpoint() ?: return false to "Watch ADB not connected"
        val targetPackages = if (restore) {
            preset.packages
        } else {
            preset.packages.filterNot { it.packageName in WatchDebloatCatalog.PROTECTED_PACKAGES }
        }
        if (targetPackages.isEmpty()) {
            return false to "No eligible packages in ${preset.title}"
        }
        _state.update {
            it.copy(
                busy = true,
                statusText = "${if (restore) "Restoring" else "Freezing"} ${targetPackages.size} packages on $serial…",
            )
        }
        val script = buildString {
            for (pkg in targetPackages) {
                val cmd = if (restore) "pm enable ${pkg.packageName}" else "pm disable-user --user 0 ${pkg.packageName}"
                append("echo '>>> ${pkg.packageName}'; ")
                append("if pm path ${pkg.packageName} >/dev/null 2>&1; then $cmd 2>&1 || true; else echo 'SKIP: not installed'; fi; ")
            }
            append("echo DEBLOAT_DONE=1")
        }
        val res = shell.exec("${adbBinCmd(adbBin)} -s ${shellQuote(serial)} shell ${shellQuote(script)}", timeoutSec = 45L)
        val ok = res.ok && res.text.contains("DEBLOAT_DONE=1")
        val summary = if (ok) {
            "${if (restore) "Restored" else "Froze"} ${targetPackages.size} packages (${preset.title})"
        } else {
            "ADB preset failed: ${res.text}"
        }
        _state.update { it.copy(busy = false, statusText = summary, lastOutput = res.text) }
        return res.ok to summary
    }

    fun setupGoogleWalletOnWatch(): Pair<Boolean, String> {
        val (adbBin, serial) = ensureReadyEndpoint() ?: return false to "Watch ADB not connected"
        _state.update { it.copy(busy = true, statusText = "Configuring NFC, Google Wallet & Google Pay on watch…") }
        val watchCmd = buildString {
            append("svc nfc enable 2>/dev/null || true; ")
            append("settings put global nfc_on 1 2>/dev/null || true; ")
            append("pm grant ${PackageNames.GOOGLE_WALLET} android.permission.NFC 2>/dev/null || true; ")
            append("pm grant ${PackageNames.GOOGLE_PAY} android.permission.NFC 2>/dev/null || true; ")
            append("if pm path ${PackageNames.GOOGLE_WALLET} >/dev/null 2>&1; then ")
            append("settings put secure nfc_payment_default_component com.google.android.apps.walletnfcrel/com.google.android.gms.tapandpay.hce.service.TpHceService 2>/dev/null || true; ")
            append("cmd role add-role-holder android.app.role.WALLET ${PackageNames.GOOGLE_WALLET} 2>/dev/null || true; ")
            append("echo 'Google Wallet installed; opening NFC Payment settings'; ")
            append("am start -a android.settings.NFC_PAYMENT_SETTINGS 2>/dev/null || monkey -p ${PackageNames.GOOGLE_WALLET} -c android.intent.category.LAUNCHER 1 2>/dev/null || true; ")
            append("elif pm path ${PackageNames.GOOGLE_PAY} >/dev/null 2>&1; then ")
            append("cmd role add-role-holder android.app.role.WALLET ${PackageNames.GOOGLE_PAY} 2>/dev/null || true; ")
            append("echo 'Google Pay installed; opening Google Pay & NFC settings'; ")
            append("monkey -p ${PackageNames.GOOGLE_PAY} -c android.intent.category.LAUNCHER 1 2>/dev/null || am start -a android.settings.NFC_PAYMENT_SETTINGS 2>/dev/null || true; ")
            append("else ")
            append("echo 'Google Wallet/Pay missing; opening Play Store on watch (ensure watch screen lock PIN/Pattern is set)'; ")
            append("am start -a android.intent.action.VIEW -d 'market://details?id=${PackageNames.GOOGLE_WALLET}' 2>/dev/null || true; ")
            append("fi; ")
            append("echo NFC_STATE=\$(settings get global nfc_on 2>/dev/null); ")
            append("echo PAY_DEFAULT=\$(settings get secure nfc_payment_default_component 2>/dev/null)")
        }
        val res = shell.exec("${adbBinCmd(adbBin)} -s ${shellQuote(serial)} shell ${shellQuote(watchCmd)}", timeoutSec = 25L)
        val summary = if (res.ok) "Watch NFC enabled & Google Wallet/Pay configured" else "Watch Wallet/Pay setup failed: ${res.text}"
        _state.update { it.copy(busy = false, statusText = summary, lastOutput = res.text) }
        return res.ok to summary
    }

    fun setupHealthPlatformAndWatch4Dev(): Pair<Boolean, String> {
        val (adbBin, serial) = ensureReadyEndpoint() ?: return false to "Watch ADB not connected"
        _state.update { it.copy(busy = true, statusText = "Configuring Health Platform Dev Mode & ADB keeper on watch…") }
        val watchCmd = buildString {
            append("settings put global adb_wifi_enabled 1 2>/dev/null || true; ")
            append("settings put global adb_allowed_connection_time 0 2>/dev/null || true; ")
            append("pm grant com.gw4root.adbkeeper android.permission.WRITE_SECURE_SETTINGS 2>/dev/null || true; ")
            append("settings put global health_platform_developer_mode 1 2>/dev/null || true; ")
            append("settings put secure health_platform_developer_mode 1 2>/dev/null || true; ")
            append("settings put global wear_health_platform_dev_mode 1 2>/dev/null || true; ")
            append("for p in \$(pm list packages | cut -d: -f2 | grep -E 'shealthmonitor|\\.shm\$|\\.shmbridge|wear\\.shealth|watchdirtyfrag'); do ")
            append("dumpsys deviceidle whitelist +\"\$p\" 2>/dev/null || true; ")
            append("appops set \"\$p\" RUN_IN_BACKGROUND allow 2>/dev/null || true; ")
            append("appops set \"\$p\" RUN_ANY_IN_BACKGROUND allow 2>/dev/null || true; ")
            append("appops set \"\$p\" SYSTEM_ALERT_WINDOW allow 2>/dev/null || true; ")
            append("pm grant \"\$p\" android.permission.BODY_SENSORS 2>/dev/null || true; ")
            append("pm grant \"\$p\" android.permission.BODY_SENSORS_BACKGROUND 2>/dev/null || true; ")
            append("pm grant \"\$p\" android.permission.ACTIVITY_RECOGNITION 2>/dev/null || true; ")
            append("pm grant \"\$p\" android.permission.HIGH_SAMPLING_RATE_SENSORS 2>/dev/null || true; ")
            append("pm grant \"\$p\" android.permission.POST_NOTIFICATIONS 2>/dev/null || true; ")
            append("done; ")
            append("echo ADB_TIMEOUT=\$(settings get global adb_allowed_connection_time); ")
            append("echo HP_DEV_GLOBAL=\$(settings get global health_platform_developer_mode); ")
            append("echo 'Health Platform dev mode, ADB keeper, Doze whitelist & sensor permissions applied'")
        }
        val res = shell.exec("${adbBinCmd(adbBin)} -s ${shellQuote(serial)} shell ${shellQuote(watchCmd)}", timeoutSec = 30L)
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
        val res = shell.exec("${adbBinCmd(adbBin)} -s ${shellQuote(serial)} shell ${shellQuote(cmd)}", timeoutSec = 15L)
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
            "${adbBinCmd(adbBin)} -s ${shellQuote(serial)} shell ${shellQuote("cmd connectivity airplane-mode $svc 2>/dev/null || settings put global airplane_mode_on $value")}",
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
        val res = shell.exec("${adbBinCmd(adbBin)} -s ${shellQuote(serial)} shell ${shellQuote(effectiveCmd)}", timeoutSec = 30L)
        val summary = if (res.ok) "Command completed on $serial" else "Command failed (exit=${res.code})"
        _state.update { it.copy(busy = false, statusText = summary, lastOutput = res.text) }
        return res.ok to (res.text.ifBlank { summary })
    }

    fun inspectWatchHomeAndMemory(): Pair<Boolean, String> {
        val (adbBin, serial) = ensureReadyEndpoint() ?: return false to "Watch ADB not connected"
        _state.update { it.copy(busy = true, statusText = "Inspecting watch home launcher & RAM…") }
        val watchCmd = buildString {
            append("echo HOME=\$(cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME 2>/dev/null | tail -n 1); ")
            append("echo LAUNCHERS=; cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.HOME 2>/dev/null || true; ")
            append("echo RAM=; grep -E 'MemTotal|MemFree|MemAvailable' /proc/meminfo 2>/dev/null; ")
            append("echo DISABLED_COUNT=\$(pm list packages -d 2>/dev/null | wc -l)")
        }
        val res = shell.exec("${adbBinCmd(adbBin)} -s ${shellQuote(serial)} shell ${shellQuote(watchCmd)}", timeoutSec = 20L)
        val summary = if (res.ok) "Inspected watch home & RAM on $serial" else "Inspection failed: ${res.text}"
        _state.update { it.copy(busy = false, statusText = summary, lastOutput = res.text.ifBlank { summary }) }
        return res.ok to (res.text.ifBlank { summary })
    }

    fun setWatchHomeLauncher(componentOrPackage: String): Pair<Boolean, String> {
        val clean = componentOrPackage.trim()
        if (clean.isBlank()) return false to "Enter a launcher package or component"
        if (!SAFE_COMPONENT_REGEX.matches(clean)) return false to "Invalid package/component name"
        val (adbBin, serial) = ensureReadyEndpoint() ?: return false to "Watch ADB not connected"
        _state.update { it.copy(busy = true, statusText = "Setting watch home launcher to $clean…") }
        val watchCmd = if (clean == "stock") {
            "TARGET=''; for p in com.samsung.android.wearable.sysui com.samsung.android.wearable.launcher; do " +
                "if pm path \"\$p\" >/dev/null 2>&1; then TARGET=\"\$p\"; break; fi; done; " +
                "if [ -n \"\$TARGET\" ]; then " +
                "COMP=\$(cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME \"\$TARGET\" 2>/dev/null | tail -n 1); " +
                "if [ -n \"\$COMP\" ] && [ \"\$COMP\" != \"No activity found\" ]; then cmd package set-home-activity \"\$COMP\" 2>&1; fi; " +
                "cmd role add-role-holder android.app.role.HOME \"\$TARGET\" 2>&1 || true; fi; " +
                "echo HOME=\$(cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME 2>/dev/null | tail -n 1)"
        } else {
            val pkgName = clean.substringBefore('/')
            if (clean.contains('/')) {
                "cmd package set-home-activity ${shellQuote(clean)} 2>&1; " +
                    "cmd role add-role-holder android.app.role.HOME ${shellQuote(pkgName)} 2>&1 || true; " +
                    "echo HOME=\$(cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME 2>/dev/null | tail -n 1)"
            } else {
                "COMP=\$(cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME ${shellQuote(pkgName)} 2>/dev/null | tail -n 1); " +
                    "if [ -n \"\$COMP\" ] && [ \"\$COMP\" != \"No activity found\" ]; then cmd package set-home-activity \"\$COMP\" 2>&1; fi; " +
                    "cmd role add-role-holder android.app.role.HOME ${shellQuote(pkgName)} 2>&1 || true; " +
                    "echo HOME=\$(cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME 2>/dev/null | tail -n 1)"
            }
        }
        val res = shell.exec("${adbBinCmd(adbBin)} -s ${shellQuote(serial)} shell ${shellQuote(watchCmd)}", timeoutSec = 20L)
        val summary = if (res.ok) "Updated watch home launcher ($clean)" else "Failed to set watch home: ${res.text}"
        _state.update { it.copy(busy = false, statusText = summary, lastOutput = res.text.ifBlank { summary }) }
        return res.ok to summary
    }

    fun dumpWatchPackages(): Pair<Boolean, String> {
        val (adbBin, serial) = ensureReadyEndpoint() ?: return false to "Watch ADB not connected"
        _state.update { it.copy(busy = true, statusText = "Dumping installed & disabled watch packages…") }
        val watchCmd = "echo ===ENABLED===; pm list packages -e --user 0 2>/dev/null | sort; echo ===DISABLED===; pm list packages -d 2>/dev/null | sort"
        val res = shell.exec("${adbBinCmd(adbBin)} -s ${shellQuote(serial)} shell ${shellQuote(watchCmd)}", timeoutSec = 20L)
        val count = res.text.lines().count { it.startsWith("package:") }
        val summary = if (res.ok) "Dumped $count watch packages" else "Package dump failed: ${res.text}"
        _state.update { it.copy(busy = false, statusText = summary, lastOutput = res.text.ifBlank { summary }) }
        return res.ok to summary
    }

    fun rebootWatch(): Pair<Boolean, String> {
        val (adbBin, serial) = ensureReadyEndpoint() ?: return false to "Watch ADB not connected"
        _state.update { it.copy(busy = true, statusText = "Rebooting $serial…") }
        val res = shell.exec("${adbBinCmd(adbBin)} -s ${shellQuote(serial)} reboot", timeoutSec = 15L)
        val summary = if (res.ok) "Rebooting watch ($serial)…" else "Watch reboot failed: ${res.text}"
        _state.update {
            it.copy(
                busy = false,
                connected = if (res.ok) false else it.connected,
                statusText = summary,
                lastOutput = res.text.ifBlank { summary },
            )
        }
        return res.ok to summary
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
            append("echo LOADAVG=\$(cat /proc/loadavg 2>/dev/null); ")
            append("echo ADB_WIFI=\$(settings get global adb_wifi_enabled); ")
            append("echo MAGISK_SU=\$(su -v 2>/dev/null || echo none)")
        }
        val watchRes = shell.exec("${adbBinCmd(adbBin)} -s ${shellQuote(serial)} shell ${shellQuote(watchCmd)}", timeoutSec = 15L)
        val localRes = shell.exec(
            "mkdir -p ${shellQuote(WATCH_ROOT_DIR)} && ls -la ${shellQuote(WATCH_ROOT_DIR)} 2>/dev/null || true; " +
                "if [ -f ${shellQuote("$WATCH_ROOT_DIR/boot.img")} ]; then echo BOOT_SHA256=\$(sha256sum ${shellQuote("$WATCH_ROOT_DIR/boot.img")} | cut -d' ' -f1); fi",
            timeoutSec = 5L,
        )
        val buildLine = watchRes.text.lines().firstOrNull { it.startsWith("BUILD=") }?.substringAfter('=').orEmpty()
        val lockedLine = watchRes.text.lines().firstOrNull { it.startsWith("FLASH_LOCKED=") }?.substringAfter('=').orEmpty()
        val load1m = watchRes.text.lines().firstOrNull { it.startsWith("LOADAVG=") }
            ?.substringAfter('=')?.trim()?.substringBefore(' ')?.toDoubleOrNull() ?: 0.0
        val warnings = buildList {
            if (buildLine.isNotBlank() && !buildLine.endsWith("JZG3")) {
                add("WARNING: Build '$buildLine' is not JZG3 — stock DirtyFrag binaries will NOT match this kernel!")
            }
            if (lockedLine == "1") {
                add("WARNING: Bootloader is still LOCKED (ro.boot.flash.locked=1). Unlock bootloader first!")
            }
            if (load1m > 3.5) {
                add("NOTICE: Watch CPU load is high ($load1m). Wait 1–2 min after boot before running DirtyFrag so SA processes don't stall in state D.")
            }
        }
        val combined = buildString {
            appendLine("=== Watch ($serial) ===")
            appendLine(watchRes.text.ifBlank { "(no output)" })
            if (warnings.isNotEmpty()) {
                appendLine("=== Pre-Flight Warnings ===")
                warnings.forEach { appendLine(it) }
            }
            appendLine("=== Phone Staging ($WATCH_ROOT_DIR) ===")
            append(localRes.text.ifBlank { "(empty — place boot.img or AP_*.tar.md5, Magisk*.apk, oneui8-r860/r870/r890/r895 files, gw4-adb-keeper.apk)" })
        }
        val summary = warnings.firstOrNull() ?: if (watchRes.ok) "Watch4 root readiness checked" else "Watch4 root check failed"
        _state.update { it.copy(busy = false, statusText = summary, lastOutput = combined) }
        return watchRes.ok to summary
    }

    fun patchWatchBootOnWatch(): Pair<Boolean, String> {
        val (adbBin, serial) = ensureReadyEndpoint() ?: return false to "Watch ADB not connected"
        _state.update { it.copy(busy = true, statusText = "Extracting Magisk armeabi-v7a & patching boot.img on watch…") }

        extractMagiskArmeabiTools(File(WATCH_ROOT_DIR))

        val prepCmd = buildString {
            append("mkdir -p ${shellQuote(WATCH_ROOT_DIR)} && ")
            append("if [ ! -f ${shellQuote("$WATCH_ROOT_DIR/boot.img")} ] && [ ! -f ${shellQuote("$WATCH_ROOT_DIR/boot.img.lz4")} ] && ls ${shellQuote(WATCH_ROOT_DIR)}/AP_*.tar.md5 >/dev/null 2>&1; then ")
            append("AP_TAR=\$(ls -1 ${shellQuote(WATCH_ROOT_DIR)}/AP_*.tar.md5 | head -n 1); ")
            append("tar -xf \"\$AP_TAR\" -C ${shellQuote(WATCH_ROOT_DIR)} boot.img.lz4 2>/dev/null || true; ")
            append("fi && ")
            append("if [ ! -f ${shellQuote("$WATCH_ROOT_DIR/boot.img")} ] && [ -f ${shellQuote("$WATCH_ROOT_DIR/boot.img.lz4")} ] && command -v lz4 >/dev/null 2>&1; then ")
            append("lz4 -d -f ${shellQuote("$WATCH_ROOT_DIR/boot.img.lz4")} ${shellQuote("$WATCH_ROOT_DIR/boot.img")}; ")
            append("fi && ")
            append("if [ -f ${shellQuote("$WATCH_ROOT_DIR/boot_patch.sh")} ]; then sed -i 's/\\r\$//' ${shellQuote("$WATCH_ROOT_DIR/boot_patch.sh")} 2>/dev/null || true; fi && ")
            append("if [ -f ${shellQuote("$WATCH_ROOT_DIR/magisk-patch/boot_patch.sh")} ]; then sed -i 's/\\r\$//' ${shellQuote("$WATCH_ROOT_DIR/magisk-patch/boot_patch.sh")} 2>/dev/null || true; fi && ")
            append("(test -f ${shellQuote("$WATCH_ROOT_DIR/boot.img")} || test -f ${shellQuote("$WATCH_ROOT_DIR/boot.img.lz4")}) && ")
            append("(test -f ${shellQuote("$WATCH_ROOT_DIR/boot_patch.sh")} || test -f ${shellQuote("$WATCH_ROOT_DIR/magisk-patch/boot_patch.sh")})")
        }
        val stageCheck = shell.exec(prepCmd, timeoutSec = 35L)
        if (!stageCheck.ok) {
            val msg = "Missing boot.img/boot.img.lz4/AP_*.tar.md5 or Magisk*.apk/boot_patch.sh in $WATCH_ROOT_DIR"
            _state.update { it.copy(busy = false, statusText = msg, lastOutput = stageCheck.text) }
            return false to msg
        }
        val cmds = buildString {
            append("${adbBinCmd(adbBin)} -s ${shellQuote(serial)} shell 'rm -rf /data/local/tmp/magisk-patch && mkdir -p /data/local/tmp/magisk-patch' && ")
            append("if [ -d ${shellQuote("$WATCH_ROOT_DIR/magisk-patch")} ]; then ${adbBinCmd(adbBin)} -s ${shellQuote(serial)} push ${shellQuote("$WATCH_ROOT_DIR/magisk-patch/.")} /data/local/tmp/magisk-patch/; fi && ")
            append("for f in boot_patch.sh util_functions.sh magiskboot magiskinit magisk init-ld magisk32 stub.apk boot.img boot.img.lz4; do ")
            append("if [ -f ${shellQuote("$WATCH_ROOT_DIR")}/\"\$f\" ]; then ${adbBinCmd(adbBin)} -s ${shellQuote(serial)} push ${shellQuote("$WATCH_ROOT_DIR")}/\"\$f\" /data/local/tmp/magisk-patch/\"\$f\"; fi; ")
            append("done && ")
            append("${adbBinCmd(adbBin)} -s ${shellQuote(serial)} shell 'cd /data/local/tmp/magisk-patch && chmod 0755 * 2>/dev/null || true; ")
            append("if [ ! -s boot.img ] && [ -s boot.img.lz4 ]; then ./magiskboot decompress boot.img.lz4 boot.img; fi && ")
            append("echo WATCH_BOOT_SHA256=\$(sha256sum boot.img | cut -d\" \" -f1) && ")
            append("BOOTMODE=false sh boot_patch.sh boot.img && test -s new-boot.img' && ")
            append("${adbBinCmd(adbBin)} -s ${shellQuote(serial)} pull /data/local/tmp/magisk-patch/new-boot.img ${shellQuote("$WATCH_ROOT_DIR/magisk-boot.img")} && ")
            append("cp -f ${shellQuote("$WATCH_ROOT_DIR/magisk-boot.img")} ${shellQuote("$WATCH_ROOT_DIR/new-boot.img")} && ")
            append("test -s ${shellQuote("$WATCH_ROOT_DIR/magisk-boot.img")}")
        }
        val res = shell.exec(cmds, timeoutSec = 180L)
        val summary = if (res.ok) "Patched boot.img on watch -> $WATCH_ROOT_DIR/magisk-boot.img" else "On-watch boot patch failed"
        _state.update { it.copy(busy = false, statusText = summary, lastOutput = res.text) }
        return res.ok to (res.text.ifBlank { summary })
    }

    fun runDirtyFragExploit(): Pair<Boolean, String> {
        val (adbBin, serial) = ensureReadyEndpoint() ?: return false to "Watch ADB not connected"
        _state.update { it.copy(busy = true, statusText = "Verifying Watch4 model, JZG3 build & bootloader before DirtyFrag…") }
        val probe = probeWatchProperties(adbBin, serial)
        val preRes = shell.exec(
            "${adbBinCmd(adbBin)} -s ${shellQuote(serial)} shell 'echo LOCKED=\$(getprop ro.boot.flash.locked); echo LOAD=\$(cat /proc/loadavg 2>/dev/null)'",
            timeoutSec = 8L,
        ).text
        val lockCheck = preRes.lines().firstOrNull { it.startsWith("LOCKED=") }?.substringAfter('=').orEmpty().trim()
        if (probe.displayId.isNotBlank() && !probe.displayId.endsWith("JZG3")) {
            val msg = "Aborted: Build '${probe.displayId}' is not JZG3 (DirtyFrag binaries only match R860/R870/R890/R895F JZG3)"
            _state.update { it.copy(busy = false, statusText = msg) }
            return false to msg
        }
        if (lockCheck == "1") {
            val msg = "Aborted: Watch bootloader is locked (ro.boot.flash.locked=1)"
            _state.update { it.copy(busy = false, statusText = msg) }
            return false to msg
        }

        val modelDir = when {
            probe.model.contains("R860", ignoreCase = true) -> "$WATCH_ROOT_DIR/oneui8-r860"
            probe.model.contains("R890", ignoreCase = true) -> "$WATCH_ROOT_DIR/oneui8-r890"
            probe.model.contains("R895", ignoreCase = true) -> "$WATCH_ROOT_DIR/oneui8-r895"
            else -> "$WATCH_ROOT_DIR/oneui8-r870"
        }
        val stageCheck = shell.exec(
            "SRC_DIR=${shellQuote(WATCH_ROOT_DIR)}; " +
                "if [ -d ${shellQuote(modelDir)} ]; then SRC_DIR=${shellQuote(modelDir)}; fi; " +
                "test -f \"\$SRC_DIR/dirtyfrag_exploit\" && test -f \"\$SRC_DIR/df_shellcode.bin\" && test -f \"\$SRC_DIR/classes.dex\" && " +
                "(test -f \"\$SRC_DIR/dfroot_w4.ko\" || test -f \"\$SRC_DIR/dfroot.ko\" || test -f \"\$SRC_DIR/dirtyfrag.ko\") && " +
                "(test -s ${shellQuote("$WATCH_ROOT_DIR/magisk-boot.img")} || test -s ${shellQuote("$WATCH_ROOT_DIR/new-boot.img")})",
            timeoutSec = 5L,
        )
        if (!stageCheck.ok) {
            val msg = "Missing dirtyfrag_exploit, df_shellcode.bin, classes.dex, dfroot_w4.ko, or magisk-boot.img in $WATCH_ROOT_DIR (or $modelDir)"
            _state.update { it.copy(busy = false, statusText = msg) }
            return false to msg
        }

        _state.update { it.copy(statusText = "Running DirtyFragSetup + dirtyfrag_exploit on watch (~5 min)…") }
        val cmds = buildString {
            append("SRC_DIR=${shellQuote(WATCH_ROOT_DIR)}; ")
            append("if [ -d ${shellQuote(modelDir)} ]; then SRC_DIR=${shellQuote(modelDir)}; fi; ")
            append("if [ -f \"\$SRC_DIR/dfroot_bootstrap\" ]; then sed -i 's/\\r\$//' \"\$SRC_DIR/dfroot_bootstrap\"; fi; ")
            append("for f in dirtyfrag_exploit df_shellcode.bin splicehelper classes.dex dfroot_bootstrap; do ")
            append("if [ -f \"\$SRC_DIR/\$f\" ]; then ${adbBinCmd(adbBin)} -s ${shellQuote(serial)} push \"\$SRC_DIR/\$f\" /data/local/tmp/\"\$f\"; ")
            append("elif [ -f ${shellQuote("$WATCH_ROOT_DIR")}/\"\$f\" ]; then ${adbBinCmd(adbBin)} -s ${shellQuote(serial)} push ${shellQuote("$WATCH_ROOT_DIR")}/\"\$f\" /data/local/tmp/\"\$f\"; fi; ")
            append("done && ")
            append("KO_SRC=\"\$SRC_DIR/dfroot_w4.ko\"; ")
            append("if [ ! -f \"\$KO_SRC\" ]; then KO_SRC=\"\$SRC_DIR/dfroot.ko\"; fi; ")
            append("if [ ! -f \"\$KO_SRC\" ]; then KO_SRC=\"\$SRC_DIR/dirtyfrag.ko\"; fi; ")
            append("if [ ! -f \"\$KO_SRC\" ]; then KO_SRC=${shellQuote("$WATCH_ROOT_DIR/dfroot_w4.ko")}; fi; ")
            append("${adbBinCmd(adbBin)} -s ${shellQuote(serial)} push \"\$KO_SRC\" /data/local/tmp/dfroot.ko && ")
            append("if [ -s ${shellQuote("$WATCH_ROOT_DIR/magisk-boot.img")} ]; then ${adbBinCmd(adbBin)} -s ${shellQuote(serial)} push ${shellQuote("$WATCH_ROOT_DIR/magisk-boot.img")} /data/local/tmp/magisk-boot.img; ")
            append("else ${adbBinCmd(adbBin)} -s ${shellQuote(serial)} push ${shellQuote("$WATCH_ROOT_DIR/new-boot.img")} /data/local/tmp/magisk-boot.img; fi && ")
            append("${adbBinCmd(adbBin)} -s ${shellQuote(serial)} shell 'chmod 0755 /data/local/tmp/dirtyfrag_exploit /data/local/tmp/splicehelper /data/local/tmp/dfroot_bootstrap 2>/dev/null || true; ")
            append("rm -f /data/local/tmp/df_setup.log; ")
            append("CLASSPATH=/data/local/tmp/classes.dex app_process /system/bin DirtyFragSetup >/data/local/tmp/df_setup.log 2>&1 & ")
            append("SETUP_PID=\$!; for i in \$(seq 1 20); do grep -q \"OK encap=\" /data/local/tmp/df_setup.log 2>/dev/null && break; sleep 1; done; /data/local/tmp/dirtyfrag_exploit; EX_CODE=\$?; ")
            append("kill \$SETUP_PID 2>/dev/null || true; ")
            append("echo \"=== /dev markers ===\"; ls -la /dev/df* 2>/dev/null || echo none; ")
            append("echo \"=== df_setup.log ===\"; tail -n 20 /data/local/tmp/df_setup.log 2>/dev/null || true; ")
            append("exit \$EX_CODE'")
        }
        val res = shell.exec(cmds, timeoutSec = 340L)
        val summary = if (res.ok) "DirtyFrag exploit completed on $serial — tap Reboot Watch" else "DirtyFrag exploit failed (reboot watch before retrying)"
        _state.update { it.copy(busy = false, statusText = summary, lastOutput = res.text) }
        return res.ok to (res.text.ifBlank { summary })
    }

    fun installWatchMagiskApk(): Pair<Boolean, String> {
        val (adbBin, serial) = ensureReadyEndpoint() ?: return false to "Watch ADB not connected"
        _state.update {
            it.copy(
                busy = true,
                installProgress = 0.25f,
                installProgressLabel = "Installing Magisk APK on $serial…",
                installKind = WatchInstallKind.ROOT_TASK,
                statusText = "Installing Magisk & ADB Keeper APKs on watch…",
            )
        }
        val findApk = shell.exec(
            "ls -1 ${shellQuote(WATCH_ROOT_DIR)}/*[Mm]agisk*.apk 2>/dev/null | head -n 1",
            timeoutSec = 5L,
        )
        val apkPath = findApk.text.lines().firstOrNull()?.trim().orEmpty()
        if (!findApk.ok || apkPath.isBlank()) {
            val msg = "No Magisk*.apk found in $WATCH_ROOT_DIR"
            _state.update { it.copy(busy = false, installProgress = null, installProgressLabel = "", installKind = WatchInstallKind.NONE, statusText = msg) }
            return false to msg
        }
        val cmds = buildString {
            append("${adbBinCmd(adbBin)} -s ${shellQuote(serial)} install -r -d ${shellQuote(apkPath)}; ")
            append("if [ -f ${shellQuote("$WATCH_ROOT_DIR/gw4-adb-keeper.apk")} ]; then ")
            append("${adbBinCmd(adbBin)} -s ${shellQuote(serial)} install -r -d ${shellQuote("$WATCH_ROOT_DIR/gw4-adb-keeper.apk")} && ")
            append("${adbBinCmd(adbBin)} -s ${shellQuote(serial)} shell 'pm grant com.gw4root.adbkeeper android.permission.WRITE_SECURE_SETTINGS 2>/dev/null || true'; ")
            append("fi; ")
            append("${adbBinCmd(adbBin)} -s ${shellQuote(serial)} shell 'echo MAGISK_SU=\$(su -c id 2>/dev/null || echo inactive); ")
            append("if su -c id >/dev/null 2>&1; then ")
            append("rm -rf /data/local/tmp/magisk-patch /data/local/tmp/dirtyfrag* /data/local/tmp/dfroot_bootstrap /data/local/tmp/df_setup.log /data/local/tmp/classes.dex /data/local/tmp/splicehelper /data/local/tmp/magisk-boot.img 2>/dev/null || true; ")
            append("pm clear com.topjohnwu.magisk 2>/dev/null || true; ")
            append("monkey -p com.topjohnwu.magisk -c android.intent.category.LAUNCHER 1 2>/dev/null || true; ")
            append("fi'")
        }
        val res = shell.exec(cmds, timeoutSec = 60L)
        val summary = if (res.ok) "Installed Magisk APK (& ADB Keeper if present) on $serial" else "Magisk APK install failed"
        _state.update { it.copy(busy = false, installProgress = null, installProgressLabel = "", installKind = WatchInstallKind.NONE, statusText = summary, lastOutput = res.text) }
        return res.ok to (res.text.ifBlank { summary })
    }

    /** Push and silently install an arbitrary local APK onto the watch via ADB (with `su pm install` fallback). */
    fun installWatchApkFile(apkFile: File, label: String): Pair<Boolean, String> {
        if (!apkFile.isFile || apkFile.length() <= 0L) return false to "APK file not found"
        val (adbBin, serial) = ensureReadyEndpoint() ?: return false to "Watch ADB not connected"
        _state.update {
            it.copy(
                busy = true,
                installProgress = 0.35f,
                installProgressLabel = "Installing $label via ADB…",
                installKind = WatchInstallKind.APK,
                statusText = "Installing $label on $serial…",
            )
        }
        var installRes = shell.exec(
            "${adbBinCmd(adbBin)} -s ${shellQuote(serial)} install -r -d ${shellQuote(apkFile.absolutePath)}",
            timeoutSec = 90L,
        )
        if (!installRes.ok) {
            _state.update { it.copy(installProgress = 0.7f, installProgressLabel = "Retrying $label via Watch Root…", installKind = WatchInstallKind.APK) }
            val remoteTmp = "/data/local/tmp/wearbridge-watch-app.apk"
            val rootCmd = "${adbBinCmd(adbBin)} -s ${shellQuote(serial)} push ${shellQuote(apkFile.absolutePath)} $remoteTmp && " +
                "${adbBinCmd(adbBin)} -s ${shellQuote(serial)} shell " +
                shellQuote("su -c 'pm install -r -d -g $remoteTmp' ; rm -f $remoteTmp")
            val rootRes = shell.exec(rootCmd, timeoutSec = 90L)
            if (rootRes.ok && rootRes.text.contains("Success")) {
                installRes = rootRes
            }
        }
        val ok = installRes.ok
        val summary = if (ok) "Installed $label on $serial" else "APK install failed: ${installRes.text}"
        _state.update { it.copy(busy = false, installProgress = null, installProgressLabel = "", installKind = WatchInstallKind.NONE, statusText = summary, lastOutput = installRes.text) }
        return ok to summary
    }

    /** Clears the displayed Watch ADB / Root command log output. */
    fun clearLastOutput() {
        _state.update { it.copy(lastOutput = "") }
    }

    /** Updates install progress banner for BT or ADB installs. */
    fun setInstallProgress(
        progress: Float?,
        label: String,
        kind: WatchInstallKind = if (progress == null) WatchInstallKind.NONE else WatchInstallKind.APK,
    ) {
        _state.update {
            it.copy(
                busy = progress != null,
                installProgress = progress,
                installProgressLabel = label,
                installKind = if (progress == null) WatchInstallKind.NONE else kind,
                statusText = if (label.isNotBlank()) label else it.statusText,
            )
        }
    }

    /** Push a user-selected Magisk module `.zip` to the watch and install it via `magisk --install-module`. */
    fun installWatchMagiskModule(uri: Uri): Pair<Boolean, String> {
        val (adbBin, serial) = ensureReadyEndpoint() ?: return false to "Watch ADB not connected"
        val ctx = appContext ?: return false to "Application context unavailable"
        _state.update {
            it.copy(
                busy = true,
                installProgress = 0.08f,
                installProgressLabel = "Staging Magisk module .zip…",
                installKind = WatchInstallKind.MAGISK_MODULE,
                statusText = "Staging Magisk module .zip for $serial…",
            )
        }
        val tempZip = File(ctx.cacheDir, "watch_magisk_module.zip")
        return try {
            val uriSize = runCatching {
                ctx.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
            }.getOrDefault(-1L)
            var copied = 0L
            ctx.contentResolver.openInputStream(uri)?.use { input ->
                tempZip.outputStream().use { output ->
                    val buf = ByteArray(16 * 1024)
                    var lastEmit = 0L
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        output.write(buf, 0, read)
                        copied += read
                        val now = System.currentTimeMillis()
                        if (now - lastEmit > 100L) {
                            lastEmit = now
                            val frac = if (uriSize > 0L) (copied.toFloat() / uriSize).coerceIn(0f, 1f) else 0.5f
                            val pct = if (uriSize > 0L) " (${(frac * 100).toInt()}%)" else " (${copied / 1024} KB)"
                            _state.update {
                                it.copy(
                                    installProgress = 0.08f + frac * 0.37f,
                                    installProgressLabel = "Reading module .zip$pct…",
                                )
                            }
                        }
                    }
                }
            } ?: 0L
            if (copied <= 0L || !tempZip.isFile) {
                val msg = "Selected Magisk module .zip could not be read"
                _state.update { it.copy(busy = false, installProgress = null, installProgressLabel = "", installKind = WatchInstallKind.NONE, statusText = msg) }
                return false to msg
            }
            installWatchMagiskModuleFile(adbBin, serial, tempZip)
        } catch (e: Exception) {
            val msg = "Magisk module install failed: ${e.message ?: "unknown error"}"
            _state.update { it.copy(busy = false, installProgress = null, installProgressLabel = "", installKind = WatchInstallKind.NONE, statusText = msg) }
            false to msg
        } finally {
            tempZip.delete()
        }
    }

    /** Resolves the latest `.zip` asset URL from a GitHub `releases/latest` endpoint (preferring `-release.zip`). */
    fun resolveLatestModuleZipUrl(apiUrl: String): Pair<String?, String> {
        return try {
            val conn = (java.net.URL(apiUrl).openConnection() as java.net.HttpURLConnection).apply {
                connectTimeout = 12_000
                readTimeout = 15_000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "WearBridge")
            }
            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) return null to "GitHub API HTTP $code"
            val root = org.json.JSONObject(body)
            val assets = root.optJSONArray("assets") ?: return null to "No release assets found"
            val urls = buildList {
                for (i in 0 until assets.length()) {
                    val u = assets.optJSONObject(i)?.optString("browser_download_url", "").orEmpty()
                    if (u.endsWith(".zip", ignoreCase = true)) add(u)
                }
            }
            val picked = urls.firstOrNull { it.contains("release", ignoreCase = true) } ?: urls.firstOrNull()
            if (picked != null) picked to root.optString("tag_name", "latest") else null to "No .zip asset in release"
        } catch (t: Throwable) {
            null to (t.message ?: t.javaClass.simpleName)
        }
    }

    /** Downloads a `.zip` Magisk/Zygisk/LSPosed module from [downloadUrl] and installs it on watch over ADB with live progress. */
    fun downloadAndInstallMagiskModule(downloadUrl: String, label: String): Pair<Boolean, String> {
        val (adbBin, serial) = ensureReadyEndpoint() ?: return false to "Watch ADB not connected"
        val ctx = appContext ?: return false to "Application context unavailable"
        _state.update {
            it.copy(
                busy = true,
                installProgress = 0.05f,
                installProgressLabel = "Connecting to download $label…",
                installKind = WatchInstallKind.MAGISK_MODULE,
                statusText = "Downloading $label…",
            )
        }
        val tempZip = File(ctx.cacheDir, "watch_catalog_module.zip")
        return try {
            val conn = (java.net.URL(downloadUrl).openConnection() as java.net.HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 60_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "WearBridge")
            }
            val totalBytes = conn.contentLengthLong.takeIf { it > 0L } ?: -1L
            conn.inputStream.use { input ->
                tempZip.outputStream().use { output ->
                    val buf = ByteArray(16 * 1024)
                    var downloaded = 0L
                    var lastEmit = 0L
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        output.write(buf, 0, read)
                        downloaded += read
                        val now = System.currentTimeMillis()
                        if (now - lastEmit > 120L) {
                            lastEmit = now
                            val frac = if (totalBytes > 0L) (downloaded.toFloat() / totalBytes).coerceIn(0f, 1f) else 0.35f
                            val pct = if (totalBytes > 0L) " (${(frac * 100).toInt()}%)" else ""
                            _state.update {
                                it.copy(
                                    installProgress = 0.05f + frac * 0.65f,
                                    installProgressLabel = "Downloading $label$pct…",
                                )
                            }
                        }
                    }
                }
            }
            _state.update {
                it.copy(
                    installProgress = 0.8f,
                    installProgressLabel = "Pushing & installing $label on $serial…",
                    installKind = WatchInstallKind.MAGISK_MODULE,
                    statusText = "Installing $label on $serial…",
                )
            }
            installWatchMagiskModuleFile(adbBin, serial, tempZip)
        } catch (t: Throwable) {
            val msg = "$label install failed: ${t.message ?: t.javaClass.simpleName}"
            _state.update { it.copy(busy = false, installProgress = null, installProgressLabel = "", installKind = WatchInstallKind.NONE, statusText = msg) }
            false to msg
        } finally {
            tempZip.delete()
        }
    }

    private fun installWatchMagiskModuleFile(adbBin: String, serial: String, zipFile: File): Pair<Boolean, String> {
        val remoteZip = "/data/local/tmp/watch_magisk_module.zip"
        _state.update {
            it.copy(
                installProgress = 0.6f,
                installProgressLabel = "Pushing ${zipFile.name} (${zipFile.length() / 1024} KB) to $serial…",
                installKind = WatchInstallKind.MAGISK_MODULE,
                statusText = "Pushing Magisk module to $serial…",
            )
        }
        val pushRes = shell.exec(
            "${adbBinCmd(adbBin)} -s ${shellQuote(serial)} push ${shellQuote(zipFile.absolutePath)} $remoteZip",
            timeoutSec = 60L,
        )
        if (!pushRes.ok) {
            val msg = "Push module failed: ${pushRes.text}"
            _state.update { it.copy(busy = false, installProgress = null, installProgressLabel = "", installKind = WatchInstallKind.NONE, statusText = msg, lastOutput = pushRes.text) }
            return false to msg
        }
        _state.update {
            it.copy(
                installProgress = 0.85f,
                installProgressLabel = "Installing via magisk --install-module…",
                installKind = WatchInstallKind.MAGISK_MODULE,
                statusText = "Running magisk --install-module on $serial…",
            )
        }
        val res = shell.exec(
            "${adbBinCmd(adbBin)} -s ${shellQuote(serial)} shell 'su -c \"PATH=/debug_ramdisk:/sbin:/system_ext/bin:\\\$PATH magisk --install-module $remoteZip\"; RC=\$?; rm -f $remoteZip; exit \$RC'",
            timeoutSec = 90L,
        )
        val detail = res.text.lines().lastOrNull { it.isNotBlank() }.orEmpty()
        val summary = if (res.ok) {
            "Installed Magisk module on $serial (reboot watch to activate)"
        } else {
            "Magisk module install failed${if (detail.isNotBlank()) ": $detail" else ""}"
        }
        _state.update { it.copy(busy = false, installProgress = null, installProgressLabel = "", installKind = WatchInstallKind.NONE, statusText = summary, lastOutput = res.text) }
        return res.ok to summary
    }

    /** Executes curated One UI 8 Watch optimization script over ADB (telemetry freeze, 0.5x anim, Doze whitelist, phantom procs). */
    fun optimizeWatch(): Pair<Boolean, String> {
        val (adbBin, serial) = ensureReadyEndpoint() ?: return false to "Watch ADB not connected"
        _state.update {
            it.copy(
                busy = true,
                installProgress = 0.35f,
                installProgressLabel = "Optimizing watch performance, Doze & telemetry…",
                installKind = WatchInstallKind.ROOT_TASK,
                statusText = "Optimizing watch ($serial)…",
            )
        }
        val watchCmd = buildString {
            append("su -c '")
            append("settings put global window_animation_scale 0.5; ")
            append("settings put global transition_animation_scale 0.5; ")
            append("settings put global animator_duration_scale 0.5; ")
            append("/system/bin/device_config set_sync_disabled_for_tests persistent 2>/dev/null || true; ")
            append("/system/bin/device_config put activity_manager max_phantom_processes 2147483647 2>/dev/null || true; ")
            append("settings put global settings_enable_monitor_phantom_procs false 2>/dev/null || true; ")
            append("settings put global wear_activity_auto_resume_timeout_ms 2147483647 2>/dev/null || true; ")
            append("settings put global wear_activity_auto_resume_timeout_set_by_user 1 2>/dev/null || true; ")
            append("settings put global wifi_scan_always_enabled 0 2>/dev/null || true; ")
            append("settings put global ble_scan_always_enabled 0 2>/dev/null || true; ")
            append("settings put global low_power_trigger_level 0 2>/dev/null || true; ")
            append("settings put global sys_storage_threshold_percentage 0 2>/dev/null || true; ")
            append("settings put global adb_enabled 1 2>/dev/null || true; ")
            append("settings put global adb_wifi_enabled 1 2>/dev/null || true; ")
            append("settings put global adb_allowed_connection_time 0 2>/dev/null || true; ")
            append("settings put global verifier_verify_adb_installs 0 2>/dev/null || true; ")
            append("for p in cn.com.nameidi.wearbridge com.samsung.android.watch.cameracontroller com.samsung.android.shealthmonitor com.samsung.android.wear.shealth com.gw4root.adbkeeper; do ")
            append("dumpsys deviceidle whitelist +\"\$p\" 2>/dev/null || true; ")
            append("am set-standby-bucket \"\$p\" active 2>/dev/null || true; done; ")
            append("pm grant com.gw4root.adbkeeper android.permission.WRITE_SECURE_SETTINGS 2>/dev/null || true; ")
            append("for b in com.samsung.slsi.telephony.silentlogging com.samsung.android.watch.runestone.app com.android.adservices.api com.android.federatedcompute.services com.android.ondevicepersonalization.services com.sec.android.app.personalization com.samsung.android.aircommandmanager; do ")
            append("pm path \"\$b\" >/dev/null 2>&1 && pm disable-user --user 0 \"\$b\" 2>/dev/null || true; done; ")
            append("chmod -Rf 771 /data/local/tmp 2>/dev/null || true; ")
            append("echo OPTIMIZE_OK=1'")
        }
        val res = shell.exec("${adbBinCmd(adbBin)} -s ${shellQuote(serial)} shell ${shellQuote(watchCmd)}", timeoutSec = 40L)
        val ok = res.ok && res.text.contains("OPTIMIZE_OK=1")
        val summary = if (ok) {
            "Watch optimized (0.5x anim, phantom procs off, Doze whitelist, telemetry frozen)"
        } else {
            "Watch optimize failed: ${res.text}"
        }
        _state.update {
            it.copy(
                busy = false,
                installProgress = null,
                installProgressLabel = "",
                statusText = summary,
                lastOutput = res.text,
            )
        }
        return ok to summary
    }

    /** Query Magisk version, Zygisk/DenyList toggles, installed modules, `su` policies, and all watch apps. */
    fun refreshWatchMagiskState(): Pair<Boolean, String> {
        val (adbBin, serial) = ensureReadyEndpoint() ?: return false to "Watch ADB not connected"
        _state.update { it.copy(busy = true, statusText = "Reading watch Magisk modules & apps…") }
        val script = buildString {
            append("PATH=/debug_ramdisk:/sbin:/system_ext/bin:\$PATH; ")
            append("echo MAGISK_VER=\$(su -c 'magisk -v 2>/dev/null || magisk -V 2>/dev/null' 2>/dev/null || magisk -v 2>/dev/null || echo ''); ")
            append("echo ZYGISK=\$(su -c \"magisk --sqlite \\\"SELECT value FROM settings WHERE key='zygisk';\\\"\" 2>/dev/null | head -n 1); ")
            append("echo ZYGISK_DAEMON=\$(su -c 'pidof zygiskd >/dev/null 2>&1 || pgrep -f \"rezygisk|zygiskd\" >/dev/null 2>&1; [ \$? -eq 0 ] && echo 1 || echo 0' 2>/dev/null | head -n 1); ")
            append("echo DENYLIST=\$(su -c \"magisk --sqlite \\\"SELECT value FROM settings WHERE key='denylist';\\\"\" 2>/dev/null | head -n 1); ")
            append("su -c 'for d in /data/adb/modules/*; do [ -d \"\$d\" ] || continue; id=\$(basename \"\$d\"); ")
            append("name=\$(grep -m1 \"^name=\" \"\$d/module.prop\" 2>/dev/null | cut -d= -f2- | tr \"|\\r\\n\" \"   \"); ")
            append("ver=\$(grep -m1 \"^version=\" \"\$d/module.prop\" 2>/dev/null | cut -d= -f2- | tr \"|\\r\\n\" \"   \"); ")
            append("en=1; [ -f \"\$d/disable\" ] && en=0; rem=0; [ -f \"\$d/remove\" ] && rem=1; ")
            append("web=0; ([ -f \"\$d/webroot/index.html\" ] || [ -f \"\$d/webroot/index.htm\" ]) && web=1; ")
            append("echo \"MOD|\$id|\${name:-\$id}|\$ver|\$en|\$rem|\$web\"; done' 2>/dev/null || true; ")
            append("su -c 'magisk --sqlite \"SELECT uid,policy FROM policies ORDER BY uid;\"' 2>/dev/null | sed 's/^/POL|/' || true; ")
            append("pm list packages -3 2>/dev/null | sed 's/^/USR|/' || true; ")
            append("pm list packages -U 2>/dev/null | sed 's/^/PKG|/' || true")
        }
        val res = shell.exec("${adbBinCmd(adbBin)} -s ${shellQuote(serial)} shell ${shellQuote(script)}", timeoutSec = 25L)
        val lines = res.text.lines()
        val magiskVer = lines.firstOrNull { it.startsWith("MAGISK_VER=") }?.substringAfter('=')?.trim().orEmpty()
        val magiskZygisk = lines.firstOrNull { it.startsWith("ZYGISK=") }?.substringAfter("value=")?.trim() == "1"
        val zygiskDaemon = lines.firstOrNull { it.startsWith("ZYGISK_DAEMON=") }?.substringAfter('=')?.trim() == "1"
        val denylist = lines.firstOrNull { it.startsWith("DENYLIST=") }?.substringAfter("value=")?.trim() == "1"
        val userPkgs = lines.filter { it.startsWith("USR|") }
            .map { it.removePrefix("USR|").removePrefix("package:").trim() }
            .filter { it.isNotEmpty() }
            .toSet()
        val pkgUidPairs = lines.filter { it.startsWith("PKG|") }.mapNotNull { line ->
            val pkg = line.substringAfter("package:").substringBefore(' ').trim()
            val uid = line.substringAfter("uid:", "").substringBefore(',').trim().toIntOrNull()
            if (pkg.isNotEmpty() && uid != null) pkg to uid else null
        }
        val uidToPkg = mutableMapOf<Int, String>()
        pkgUidPairs.forEach { (pkg, uid) -> if (uid !in uidToPkg) uidToPkg[uid] = pkg }
        val modules = lines.filter { it.startsWith("MOD|") }.mapNotNull { line ->
            val parts = line.split('|')
            if (parts.size < 6) return@mapNotNull null
            WatchMagiskModule(
                id = parts[1].trim(),
                name = parts[2].trim().ifEmpty { parts[1].trim() },
                version = parts[3].trim(),
                enabled = parts[4].trim() == "1",
                pendingRemove = parts[5].trim() == "1",
                hasWebUi = parts.getOrNull(6)?.trim() == "1",
            )
        }
        val policyByUid = mutableMapOf<Int, Int>()
        val policies = lines.filter { it.startsWith("POL|") }.mapNotNull { line ->
            val raw = line.removePrefix("POL|")
            val uid = raw.substringAfter("uid=", "").substringBefore('|').trim().toIntOrNull() ?: return@mapNotNull null
            val pol = raw.substringAfter("policy=", "").substringBefore('|').trim().toIntOrNull() ?: 2
            policyByUid[uid] = pol
            WatchMagiskSuPolicy(
                uid = uid,
                packageName = uidToPkg[uid] ?: "uid:$uid",
                policy = pol,
            )
        }
        val zygisk = magiskZygisk || zygiskDaemon || modules.any {
            it.enabled && (
                it.id.contains("rezygisk", ignoreCase = true) ||
                    it.id.contains("zygisksu", ignoreCase = true) ||
                    it.id.contains("zygisknext", ignoreCase = true) ||
                    it.id.contains("neozygisk", ignoreCase = true)
                )
        }
        val existingLabels = _state.value.watchSuApps.associate { it.packageName to it.appName }
        val suApps = pkgUidPairs
            .distinctBy { it.first }
            .map { (pkg, uid) ->
                WatchSuApp(
                    uid = uid,
                    packageName = pkg,
                    appName = existingLabels[pkg].orEmpty(),
                    isSystem = pkg !in userPkgs,
                    granted = policyByUid[uid] == 2,
                )
            }
            .sortedWith(compareByDescending<WatchSuApp> { it.granted }.thenBy { it.isSystem }.thenBy { it.packageName })
        val ok = res.ok && magiskVer.isNotBlank()
        val summary = if (ok) {
            "Magisk $magiskVer: ${modules.size} modules, ${policies.size} su grants, ${suApps.size} apps"
        } else {
            "Watch Magisk root inactive or unreadable"
        }
        val iconsDir = appContext?.let { File(it.cacheDir, "watch_app_icons") }
        val cachedLabels = iconsDir?.let { loadCachedLabels(File(it, "labels.json")) }.orEmpty()
        val enrichedSuApps = if (cachedLabels.isEmpty()) {
            suApps
        } else {
            suApps.map { app ->
                val lbl = cachedLabels[app.packageName].orEmpty()
                if (lbl.isNotBlank()) app.copy(appName = lbl) else app
            }
        }
        _state.update {
            it.copy(
                busy = false,
                watchRootActive = ok || it.watchRootActive,
                magiskVersion = magiskVer,
                zygiskEnabled = zygisk,
                denylistEnabled = denylist,
                magiskModules = modules.map { m ->
                    val isVectorOrLsp = m.id.contains("vector", ignoreCase = true) ||
                        m.id.contains("lsposed", ignoreCase = true)
                    if (isVectorOrLsp && !m.hasWebUi) m.copy(hasWebUi = true) else m
                },
                magiskSuPolicies = policies,
                watchSuApps = enrichedSuApps,
                watchIconsDir = iconsDir?.absolutePath ?: it.watchIconsDir,
                installedWatchPackages = pkgUidPairs.map { p -> p.first }.toSet(),
                statusText = summary,
                lastOutput = res.text,
            )
        }
        return ok to summary
    }

    /** Triggers WatchHook on the watch to export app labels + 40x40 PNG icons and pulls them over ADB. */
    fun syncWatchAppIconsOverAdb(): Pair<Boolean, String> {
        val (adbBin, serial) = ensureReadyEndpoint() ?: return false to "Watch ADB not connected"
        val ctx = appContext ?: return false to "Application context unavailable"
        val iconsDir = File(ctx.cacheDir, "watch_app_icons")
        iconsDir.mkdirs()
        val cacheOwnerCmd = "OWNER=\$(stat -c '%u:%g' ${shellQuote(ctx.cacheDir.absolutePath)} 2>/dev/null || echo ''); "
        val triggerRes = shell.exec(
            "${adbBinCmd(adbBin)} -s ${shellQuote(serial)} shell " +
                shellQuote(
                    "am broadcast -n cn.com.nameidi.wearbridge/.WatchHookCommandReceiver " +
                        "-a cn.com.nameidi.wearbridge.watchhook.ACTION_COMMAND --es cmd EXPORT_APP_ICONS >/dev/null 2>&1 || true; " +
                        "for i in 1 2 3 4 5 6; do test -s /data/local/tmp/wearbridge_icons.tar && break; sleep 0.5; done; " +
                        "test -s /data/local/tmp/wearbridge_icons.tar && echo ICONS_READY=1",
                ),
            timeoutSec = 15L,
        )
        if (!triggerRes.ok || !triggerRes.text.contains("ICONS_READY=1")) {
            return false to "WatchHook icon export unavailable (push WatchHook APK first)"
        }
        val pullCmd = cacheOwnerCmd +
            "${adbBinCmd(adbBin)} -s ${shellQuote(serial)} exec-out 'cat /data/local/tmp/wearbridge_icons.tar 2>/dev/null' " +
            "| tar -xf - -C ${shellQuote(iconsDir.absolutePath)} && " +
            "if [ -n \"\$OWNER\" ]; then chown -R \"\$OWNER\" ${shellQuote(iconsDir.absolutePath)} 2>/dev/null || true; fi && " +
            "chmod -R a+rX ${shellQuote(iconsDir.absolutePath)} && test -f ${shellQuote("${iconsDir.absolutePath}/labels.json")}"
        val pullRes = shell.exec(pullCmd, timeoutSec = 20L)
        if (!pullRes.ok) {
            return false to "Failed pulling watch icons: ${pullRes.text}"
        }
        val labels = loadCachedLabels(File(iconsDir, "labels.json"))
        applyImportedAppIcons(labels, iconsDir.absolutePath)
        return true to "Synced ${labels.size} watch app names & icons"
    }

    fun applyImportedAppIcons(labels: Map<String, String>, iconsDir: String) {
        _state.update { cur ->
            val updatedApps = cur.watchSuApps.map { app ->
                val lbl = labels[app.packageName].orEmpty()
                if (lbl.isNotBlank()) app.copy(appName = lbl) else app
            }
            cur.copy(
                watchSuApps = updatedApps,
                watchIconsDir = iconsDir.ifBlank { cur.watchIconsDir },
                iconsVersion = cur.iconsVersion + 1,
                installedWatchPackages = if (labels.isNotEmpty()) labels.keys else cur.installedWatchPackages,
            )
        }
    }

    private fun loadCachedLabels(file: File): Map<String, String> {
        if (!file.isFile) return emptyMap()
        return runCatching {
            val obj = org.json.JSONObject(file.readText(Charsets.UTF_8))
            buildMap {
                obj.keys().forEach { k ->
                    val v = obj.optString(k, "").trim()
                    if (v.isNotEmpty()) put(k, v)
                }
            }
        }.getOrDefault(emptyMap())
    }

    fun hasCachedWebUi(moduleId: String): Boolean {
        val ctx = appContext ?: return false
        val dir = File(ctx.cacheDir, "magisk_webui/$moduleId")
        return File(dir, "index.html").isFile || File(dir, "index.htm").isFile
    }

    /** Extracts `/data/adb/modules/[moduleId]/webroot` (or built-in Vector WebUI) so phone WebView renders cleanly. */
    fun stageModuleWebUi(moduleId: String): Pair<Boolean, String> {
        if (!moduleId.matches(Regex("[A-Za-z0-9._-]+"))) return false to "Invalid module id"
        val ctx = appContext ?: return false to "Application context unavailable"
        val outDir = File(ctx.cacheDir, "magisk_webui/$moduleId")
        val isVectorOrLsp = moduleId.contains("vector", ignoreCase = true) ||
            moduleId.contains("lsposed", ignoreCase = true)
        val endpoint = ensureReadyEndpoint()
        if (endpoint == null) {
            if (isVectorOrLsp) return stageBuiltInVectorWebUi(moduleId)
            if (File(outDir, "index.html").isFile) {
                _state.update { it.copy(busy = false, webUiModuleId = moduleId, webUiLocalDir = outDir.absolutePath) }
                return true to outDir.absolutePath
            }
            return false to "Watch ADB not connected"
        }
        val (adbBin, serial) = endpoint
        _state.update { it.copy(busy = true, statusText = "Loading WebUI for $moduleId…") }
        val checkDir = shell.exec(
            "${adbBinCmd(adbBin)} -s ${shellQuote(serial)} shell " +
                shellQuote("su -c 'if [ -f /data/adb/modules/$moduleId/webroot/index.html ] || [ -f /data/adb/modules/$moduleId/webroot/index.htm ]; then echo HAS_WEB=1; else echo HAS_WEB=0; fi'"),
            timeoutSec = 10L,
        )
        if (!checkDir.text.contains("HAS_WEB=1") && isVectorOrLsp) {
            return stageBuiltInVectorWebUi(moduleId)
        }
        val tmpTar = File(ctx.cacheDir, "stage_webui_$moduleId.tar")
        val dumpCmd = "${adbBinCmd(adbBin)} -s ${shellQuote(serial)} exec-out " +
            shellQuote("su -c 'tar -C /data/adb/modules/$moduleId/webroot -cf - . 2>/dev/null' 2>/dev/null") +
            " > ${shellQuote(tmpTar.absolutePath)} && chmod 0644 ${shellQuote(tmpTar.absolutePath)} && test -s ${shellQuote(tmpTar.absolutePath)}"
        val res = shell.exec(dumpCmd, timeoutSec = 25L)
        if (res.ok && tmpTar.isFile && tmpTar.length() > 0L) {
            runCatching {
                FileInputStream(tmpTar).use { fis -> extractTarStreamToDir(fis, outDir) }
                val idx = File(outDir, "index.html")
                val htm = File(outDir, "index.htm")
                if (!idx.isFile && htm.isFile) htm.copyTo(idx, overwrite = true)
            }
        }
        tmpTar.delete()
        val ok = File(outDir, "index.html").isFile
        _state.update { it.copy(busy = false) }
        return if (ok) {
            _state.update { it.copy(webUiModuleId = moduleId, webUiLocalDir = outDir.absolutePath) }
            true to outDir.absolutePath
        } else {
            false to "Failed loading WebUI for $moduleId: ${res.text}"
        }
    }

    private fun extractTarStreamToDir(rawStream: InputStream, destDir: File) {
        destDir.deleteRecursively()
        destDir.mkdirs()
        val destCanonical = destDir.canonicalFile
        BufferedInputStream(rawStream).use { input ->
            val hdr = ByteArray(512)
            while (readFullyBytes(input, hdr)) {
                if (hdr.all { it == 0.toByte() }) break
                val name = extractTarString(hdr, 0, 100).trimStart('.', '/').trim()
                val sizeStr = extractTarString(hdr, 124, 12).trim()
                val size = sizeStr.toLongOrNull(8) ?: 0L
                val typeFlag = hdr[156].toInt().toChar()
                if (name.isNotEmpty() && typeFlag != '5' && typeFlag != 'x' && typeFlag != 'g') {
                    val outFile = File(destCanonical, name).canonicalFile
                    if (outFile.path.startsWith(destCanonical.path)) {
                        outFile.parentFile?.mkdirs()
                        outFile.outputStream().use { fos ->
                            val buf = ByteArray(8192)
                            var left = size
                            while (left > 0L) {
                                val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                                if (n <= 0) break
                                fos.write(buf, 0, n)
                                left -= n
                            }
                        }
                    } else {
                        skipExactTarBytes(input, size)
                    }
                } else if (size > 0L) {
                    skipExactTarBytes(input, size)
                }
                val rem = (size % 512L).toInt()
                if (rem > 0) skipExactTarBytes(input, (512 - rem).toLong())
            }
        }
    }

    private fun readFullyBytes(input: InputStream, buf: ByteArray): Boolean {
        var off = 0
        while (off < buf.size) {
            val n = input.read(buf, off, buf.size - off)
            if (n <= 0) return false
            off += n
        }
        return true
    }

    private fun skipExactTarBytes(input: InputStream, total: Long) {
        var left = total
        val buf = ByteArray(2048)
        while (left > 0L) {
            val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
            if (n <= 0) break
            left -= n
        }
    }

    private fun extractTarString(buf: ByteArray, offset: Int, len: Int): String {
        var end = offset
        val limit = minOf(buf.size, offset + len)
        while (end < limit && buf[end] != 0.toByte()) end++
        return String(buf, offset, end - offset, Charsets.UTF_8)
    }

    fun stageBuiltInVectorWebUi(moduleId: String): Pair<Boolean, String> {
        val ctx = appContext ?: return false to "Application context unavailable"
        val outDir = File(ctx.cacheDir, "magisk_webui/$moduleId")
        return try {
            outDir.deleteRecursively()
            outDir.mkdirs()
            val htmlBytes = ctx.assets.open("vector_webui/index.html").use { it.readBytes() }
            File(outDir, "index.html").writeBytes(htmlBytes)
            _state.update { it.copy(busy = false, webUiModuleId = moduleId, webUiLocalDir = outDir.absolutePath) }
            true to outDir.absolutePath
        } catch (t: Throwable) {
            _state.update { it.copy(busy = false) }
            false to "Failed preparing Vector WebUI: ${t.message}"
        }
    }

    fun openStagedWebUi(moduleId: String, localDir: String) {
        if (localDir == "__BUILTIN__") {
            stageBuiltInVectorWebUi(moduleId)
        } else {
            _state.update { it.copy(busy = false, webUiModuleId = moduleId, webUiLocalDir = localDir) }
        }
    }

    fun dismissModuleWebUi() {
        _state.update { it.copy(webUiModuleId = "", webUiLocalDir = "") }
    }

    fun execWatchShellForWebUi(command: String): Pair<Boolean, String> {
        val (adbBin, serial) = ensureReadyEndpoint() ?: return false to "Watch ADB not connected"
        val b64 = Base64.encodeToString(command.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        val res = shell.exec(
            "${adbBinCmd(adbBin)} -s ${shellQuote(serial)} shell ${shellQuote("echo $b64 | base64 -d | su")}",
            timeoutSec = 25L,
        )
        return res.ok to res.text
    }

    /** Updates Magisk UI state from a Bluetooth WatchHook Data Layer snapshot. */
    fun applyRemoteMagiskSnapshot(
        magiskVersion: String,
        zygiskEnabled: Boolean,
        denylistEnabled: Boolean,
        modules: List<WatchMagiskModule>,
        suPolicies: List<WatchMagiskSuPolicy>,
        watchSuApps: List<WatchSuApp> = emptyList(),
    ) {
        _state.update { cur ->
            val existingLabels = cur.watchSuApps.associate { it.packageName to it.appName }
            val mergedApps = if (watchSuApps.isNotEmpty()) {
                watchSuApps.map { app ->
                    if (app.appName.isNotBlank()) app else app.copy(appName = existingLabels[app.packageName].orEmpty())
                }
            } else {
                cur.watchSuApps
            }
            cur.copy(
                watchRootActive = magiskVersion.isNotBlank() || cur.watchRootActive,
                magiskVersion = magiskVersion.ifBlank { cur.magiskVersion },
                zygiskEnabled = zygiskEnabled,
                denylistEnabled = denylistEnabled,
                magiskModules = modules.map { m ->
                    val isVectorOrLsp = m.id.contains("vector", ignoreCase = true) ||
                        m.id.contains("lsposed", ignoreCase = true)
                    if (isVectorOrLsp && !m.hasWebUi) m.copy(hasWebUi = true) else m
                },
                magiskSuPolicies = suPolicies,
                watchSuApps = mergedApps,
                installedWatchPackages = if (mergedApps.isNotEmpty()) {
                    mergedApps.map { it.packageName }.toSet()
                } else {
                    cur.installedWatchPackages
                },
            )
        }
    }

    /** Updates LSPosed UI state from a Bluetooth WatchHook Data Layer snapshot. */
    fun applyRemoteLspSnapshot(
        lspInstalled: Boolean,
        lspVersion: String,
        modules: List<WatchLspModule>,
    ) {
        _state.update { cur ->
            cur.copy(
                lspInstalled = lspInstalled,
                lspVersion = lspVersion.ifBlank { cur.lspVersion },
                lspModules = modules,
            )
        }
    }

    /** Queries watch LSPosed / Vector modules & scopes via `/data/adb/lspd/cli --json` (or `sqlite3` fallback). */
    fun refreshWatchLspState(): Pair<Boolean, String> {
        val (adbBin, serial) = ensureReadyEndpoint() ?: return false to "Watch ADB not connected"
        _state.update { it.copy(busy = true, statusText = "Reading watch LSPosed modules & scopes…") }
        val script = buildString {
            append("LSP_DIR=\$(ls -d /data/adb/modules/*lsposed* /data/adb/modules/*vector* 2>/dev/null | head -n 1); ")
            append("LSP_VER=''; if [ -n \"\$LSP_DIR\" ] && [ ! -f \"\$LSP_DIR/disable\" ]; then ")
            append("LSP_VER=\$(grep -m1 '^version=' \"\$LSP_DIR/module.prop\" 2>/dev/null | cut -d= -f2-); ")
            append("echo \"LSP_INSTALLED=1\"; echo \"LSP_VER=\${LSP_VER:-active}\"; else echo \"LSP_INSTALLED=0\"; fi; ")
            append("if [ -x /data/adb/lspd/cli ]; then ")
            append("echo 'CLI_STATUS='; su -c '/data/adb/lspd/cli --json status' 2>/dev/null || true; ")
            append("echo 'CLI_MODS='; MODS_JSON=\$(su -c '/data/adb/lspd/cli --json modules ls' 2>/dev/null || true); echo \"\$MODS_JSON\"; ")
            append("for mp in \$(echo \"\$MODS_JSON\" | grep -oE '\"PACKAGE\":\"[^\"]+\"' | cut -d'\"' -f4); do ")
            append("echo \"CLI_SCOPE|\$mp|\$(su -c \"/data/adb/lspd/cli --json scope ls \$mp\" 2>/dev/null | tr -d '\\n')\"; ")
            append("done; ")
            append("elif [ -f /data/adb/lspd/config/modules_config.db ] && command -v sqlite3 >/dev/null 2>&1; then ")
            append("su -c 'sqlite3 /data/adb/lspd/config/modules_config.db \"SELECT '\''MOD|'\'' || mid || '\''|'\'' || module_pkg_name || '\''|'\'' || enabled FROM modules ORDER BY mid;\"'; ")
            append("su -c 'sqlite3 /data/adb/lspd/config/modules_config.db \"SELECT '\''SCP|'\'' || mid || '\''|'\'' || app_pkg_name FROM scope WHERE user_id=0 ORDER BY mid,app_pkg_name;\"'; ")
            append("fi")
        }
        val res = shell.exec("${adbBinCmd(adbBin)} -s ${shellQuote(serial)} shell ${shellQuote(script)}", timeoutSec = 25L)
        val rawText = res.text
        val lines = rawText.lines()
        val installedDir = lines.firstOrNull { it.startsWith("LSP_INSTALLED=") }?.substringAfter('=')?.trim() == "1"
        var ver = lines.firstOrNull { it.startsWith("LSP_VER=") }?.substringAfter('=')?.trim().orEmpty()
        var installed = installedDir

        val scopesByPkg = mutableMapOf<String, List<String>>()
        lines.filter { it.startsWith("CLI_SCOPE|") }.forEach { line ->
            val parts = line.split('|', limit = 3)
            if (parts.size == 3) {
                val mp = parts[1].trim()
                val arr = runCatching { org.json.JSONObject(parts[2]).optJSONArray("data") }.getOrNull()
                if (arr != null) {
                    scopesByPkg[mp] = buildList {
                        for (i in 0 until arr.length()) {
                            val item = arr.opt(i)
                            val pkgName = when (item) {
                                is String -> item.substringBefore('/').trim()
                                is org.json.JSONObject -> item.optString(
                                    "APP_PACKAGE",
                                    item.optString("PACKAGE", item.optString("packageName", "")),
                                ).substringBefore('/').trim()
                                else -> ""
                            }
                            if (pkgName.isNotEmpty()) add(pkgName)
                        }
                    }
                }
            }
        }

        val cliStatusBlock = rawText.substringAfter("CLI_STATUS=", "").substringBefore("CLI_MODS=", "").trim()
        if (cliStatusBlock.startsWith("{")) {
            val statusData = runCatching { org.json.JSONObject(cliStatusBlock).optJSONObject("data") }.getOrNull()
            if (statusData != null) {
                installed = true
                val fv = statusData.optString("Framework Version", "")
                if (fv.isNotBlank()) ver = fv
            }
        }

        val cliModsBlock = rawText.substringAfter("CLI_MODS=", "").substringBefore("CLI_SCOPE|", "").trim()
        val modules = if (cliModsBlock.startsWith("{")) {
            val arr = runCatching { org.json.JSONObject(cliModsBlock).optJSONArray("data") }.getOrNull()
            buildList {
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val m = arr.optJSONObject(i) ?: continue
                        val pkg = m.optString("PACKAGE", m.optString("APP_PACKAGE", "")).trim()
                        val uid = m.optInt("UID", i)
                        val statusStr = m.optString("STATUS", "").lowercase()
                        if (pkg.isNotEmpty()) {
                            add(
                                WatchLspModule(
                                    mid = uid,
                                    packageName = pkg,
                                    enabled = statusStr == "enabled",
                                    scopes = scopesByPkg[pkg].orEmpty(),
                                ),
                            )
                        }
                    }
                }
            }
        } else {
            val scopesByMid = mutableMapOf<Int, MutableList<String>>()
            lines.filter { it.startsWith("SCP|") }.forEach { line ->
                val parts = line.split('|')
                if (parts.size >= 3) {
                    val mid = parts[1].trim().toIntOrNull() ?: return@forEach
                    val pkg = parts[2].trim()
                    if (pkg.isNotEmpty()) scopesByMid.getOrPut(mid) { mutableListOf() }.add(pkg)
                }
            }
            lines.filter { it.startsWith("MOD|") }.mapNotNull { line ->
                val parts = line.split('|')
                if (parts.size < 4) return@mapNotNull null
                val mid = parts[1].trim().toIntOrNull() ?: return@mapNotNull null
                val pkg = parts[2].trim()
                if (pkg.isEmpty()) return@mapNotNull null
                WatchLspModule(
                    mid = mid,
                    packageName = pkg,
                    enabled = parts[3].trim() == "1",
                    scopes = scopesByMid[mid].orEmpty(),
                )
            }
        }
        val summary = if (installed) {
            "LSPosed $ver: ${modules.size} modules"
        } else {
            "LSPosed / Vector not installed on watch"
        }
        _state.update {
            it.copy(
                busy = false,
                lspInstalled = installed,
                lspVersion = ver,
                lspModules = modules,
                statusText = summary,
                lastOutput = res.text,
            )
        }
        return res.ok to summary
    }

    /** Enables or disables an LSPosed module on the watch via `/data/adb/lspd/cli` or `sqlite3`. */
    fun setWatchLspModuleEnabled(packageName: String, enabled: Boolean): Pair<Boolean, String> {
        val (adbBin, serial) = ensureReadyEndpoint() ?: return false to "Watch ADB not connected"
        if (!packageName.matches(Regex("[A-Za-z0-9._]+"))) return false to "Invalid module package"
        val en = if (enabled) 1 else 0
        val verb = if (enabled) "enable" else "disable"
        _state.update { it.copy(busy = true, statusText = "Updating LSPosed $packageName…") }
        val cmd = "su -c 'if [ -x /data/adb/lspd/cli ]; then /data/adb/lspd/cli modules $verb $packageName; " +
            "elif [ -f /data/adb/lspd/config/modules_config.db ] && command -v sqlite3 >/dev/null 2>&1; then " +
            "sqlite3 /data/adb/lspd/config/modules_config.db \"UPDATE modules SET enabled=$en WHERE module_pkg_name='\''$packageName'\'';\"; " +
            "else exit 1; fi'"
        val res = shell.exec("${adbBinCmd(adbBin)} -s ${shellQuote(serial)} shell ${shellQuote(cmd)}", timeoutSec = 15L)
        if (!res.ok) {
            _state.update { it.copy(busy = false, statusText = "Failed updating LSPosed module", lastOutput = res.text) }
            return false to (res.text.ifBlank { "Failed updating LSPosed module" })
        }
        return refreshWatchLspState()
    }

    /** Adds or removes a target app package from an LSPosed module's scope on the watch. */
    fun setWatchLspScope(modulePackage: String, targetPackage: String, add: Boolean): Pair<Boolean, String> {
        val (adbBin, serial) = ensureReadyEndpoint() ?: return false to "Watch ADB not connected"
        if (!modulePackage.matches(Regex("[A-Za-z0-9._]+")) || !targetPackage.matches(Regex("[A-Za-z0-9._]+"))) {
            return false to "Invalid package name"
        }
        _state.update { it.copy(busy = true, statusText = "${if (add) "Adding" else "Removing"} $targetPackage scope…") }
        val cliVerb = if (add) "add" else "rm"
        val sql = if (add) {
            "INSERT OR IGNORE INTO scope(mid,app_pkg_name,user_id) SELECT mid,'$targetPackage',0 FROM modules WHERE module_pkg_name='$modulePackage';"
        } else {
            "DELETE FROM scope WHERE app_pkg_name='$targetPackage' AND user_id=0 AND mid IN (SELECT mid FROM modules WHERE module_pkg_name='$modulePackage');"
        }
        val cmd = "su -c 'if [ -x /data/adb/lspd/cli ]; then /data/adb/lspd/cli scope $cliVerb $modulePackage $targetPackage/0; " +
            "elif command -v sqlite3 >/dev/null 2>&1; then sqlite3 /data/adb/lspd/config/modules_config.db \"$sql\"; " +
            "else exit 1; fi'"
        val res = shell.exec("${adbBinCmd(adbBin)} -s ${shellQuote(serial)} shell ${shellQuote(cmd)}", timeoutSec = 15L)
        if (!res.ok) {
            _state.update { it.copy(busy = false, statusText = "Failed updating LSPosed scope", lastOutput = res.text) }
            return false to (res.text.ifBlank { "Failed updating LSPosed scope" })
        }
        return refreshWatchLspState()
    }

    /** Enable/disable or mark/unmark a Magisk module on the watch for removal on next reboot. */
    fun setWatchMagiskModuleState(
        moduleId: String,
        enabled: Boolean? = null,
        remove: Boolean? = null,
    ): Pair<Boolean, String> {
        val (adbBin, serial) = ensureReadyEndpoint() ?: return false to "Watch ADB not connected"
        if (!moduleId.matches(Regex("[A-Za-z0-9._-]+"))) return false to "Invalid module id: $moduleId"
        val dir = "/data/adb/modules/$moduleId"
        val ops = buildList {
            if (enabled != null) add(if (enabled) "rm -f \"$dir/disable\"" else "touch \"$dir/disable\"")
            if (remove != null) add(if (remove) "touch \"$dir/remove\"" else "rm -f \"$dir/remove\"")
        }.joinToString(" && ")
        if (ops.isEmpty()) return true to "No change"
        _state.update { it.copy(busy = true, statusText = "Updating Magisk module $moduleId…") }
        val res = shell.exec("${adbBinCmd(adbBin)} -s ${shellQuote(serial)} shell 'su -c '\''test -d \"$dir\" && $ops'\'''", timeoutSec = 15L)
        if (!res.ok) {
            _state.update { it.copy(busy = false, statusText = "Failed updating $moduleId", lastOutput = res.text) }
            return false to (res.text.ifBlank { "Failed updating $moduleId" })
        }
        return refreshWatchMagiskState()
    }

    /** Update a boolean Magisk `settings` entry (`zygisk` or `denylist`). */
    fun setWatchMagiskSetting(key: String, enabled: Boolean): Pair<Boolean, String> {
        val (adbBin, serial) = ensureReadyEndpoint() ?: return false to "Watch ADB not connected"
        if (key != "zygisk" && key != "denylist") return false to "Unsupported Magisk setting: $key"
        _state.update { it.copy(busy = true, statusText = "Setting Magisk $key=${if (enabled) 1 else 0}…") }
        val v = if (enabled) 1 else 0
        val res = shell.exec(
            "${adbBinCmd(adbBin)} -s ${shellQuote(serial)} shell 'su -c \"magisk --sqlite \\\"REPLACE INTO settings(key,value) VALUES('\''$key'\'',$v);\\\"\"'",
            timeoutSec = 15L,
        )
        if (!res.ok) {
            _state.update { it.copy(busy = false, statusText = "Failed updating $key", lastOutput = res.text) }
            return false to (res.text.ifBlank { "Failed updating $key" })
        }
        return refreshWatchMagiskState()
    }

    /** Set or delete a Magisk `policies` entry (`policy`: 2 = grant, 1 = deny, <0 = delete). */
    fun setWatchMagiskSuPolicy(uid: Int, policy: Int): Pair<Boolean, String> {
        val (adbBin, serial) = ensureReadyEndpoint() ?: return false to "Watch ADB not connected"
        _state.update { it.copy(busy = true, statusText = "Updating su policy for uid $uid…") }
        val sql = if (policy < 0) {
            "DELETE FROM policies WHERE uid=$uid;"
        } else {
            "REPLACE INTO policies(uid,policy,until,logging,notification) VALUES($uid,$policy,0,1,1);"
        }
        val res = shell.exec(
            "${adbBinCmd(adbBin)} -s ${shellQuote(serial)} shell 'su -c \"magisk --sqlite \\\"$sql\\\"\"'",
            timeoutSec = 15L,
        )
        if (!res.ok) {
            _state.update { it.copy(busy = false, statusText = "Failed updating su policy", lastOutput = res.text) }
            return false to (res.text.ifBlank { "Failed updating su policy" })
        }
        return refreshWatchMagiskState()
    }

    /** Resolve a watch package name to its UID and grant/deny `su` in Magisk's policy DB. */
    fun grantWatchMagiskSuByPackage(packageName: String, grant: Boolean = true): Pair<Boolean, String> {
        val (adbBin, serial) = ensureReadyEndpoint() ?: return false to "Watch ADB not connected"
        val cleanPkg = packageName.trim()
        if (!cleanPkg.matches(Regex("[A-Za-z0-9._]+"))) return false to "Invalid package name"
        _state.update { it.copy(busy = true, statusText = "Resolving UID for $cleanPkg…") }
        val uidRes = shell.exec(
            "${adbBinCmd(adbBin)} -s ${shellQuote(serial)} shell 'pm list packages -U ${shellQuote(cleanPkg)} | head -n 1'",
            timeoutSec = 10L,
        )
        val uid = uidRes.text.substringAfter("uid:", "").substringBefore(',').trim().toIntOrNull()
            ?: run {
                _state.update { it.copy(busy = false, statusText = "Package $cleanPkg not found on watch") }
                return false to "Package $cleanPkg not found on watch"
            }
        return setWatchMagiskSuPolicy(uid, if (grant) 2 else 1)
    }

    /** Checks whether [packageName] is installed on the connected watch over ADB. */
    fun isWatchPackageInstalled(packageName: String): Boolean {
        val cleanPkg = packageName.trim()
        if (!cleanPkg.matches(Regex("^[a-zA-Z0-9._]+$"))) return false
        val (adbBin, serial) = ensureReadyEndpoint() ?: return false
        val res = shell.exec(
            "${adbBinCmd(adbBin)} -s ${shellQuote(serial)} shell pm path ${shellQuote(cleanPkg)} 2>/dev/null || true",
            timeoutSec = 8L,
        )
        return res.ok && res.text.contains("package:")
    }

    /** Launches [packageName]'s main activity on the connected watch over ADB. */
    fun launchWatchPackage(packageName: String): Boolean {
        val cleanPkg = packageName.trim()
        if (!cleanPkg.matches(Regex("^[a-zA-Z0-9._]+$"))) return false
        val (adbBin, serial) = ensureReadyEndpoint() ?: return false
        val res = shell.exec(
            "${adbBinCmd(adbBin)} -s ${shellQuote(serial)} shell monkey -p ${shellQuote(cleanPkg)} -c android.intent.category.LAUNCHER 1 2>/dev/null || true",
            timeoutSec = 8L,
        )
        return res.ok
    }

    /**
     * Installs [apkFile] (e.g. `WearDirtyFrag` WatchLink plugin) onto the watch via ADB (with
     * `su -c pm install` watch-root fallback), whitelists it from Doze, and launches it so it
     * initiates its Bluetooth Wear OS Data Layer handshake immediately.
     */
    fun installWatchLinkPlugin(apkFile: File): Pair<Boolean, String> {
        if (!apkFile.isFile || apkFile.length() <= 0L) {
            return false to "Cached WatchLink APK file not found"
        }
        val (adbBin, serial) = ensureReadyEndpoint() ?: return false to "Watch ADB not connected"
        _state.update { it.copy(busy = true, statusText = "Installing WatchLink plugin on $serial…") }

        var installRes = shell.exec(
            "${adbBinCmd(adbBin)} -s ${shellQuote(serial)} install -r -d ${shellQuote(apkFile.absolutePath)}",
            timeoutSec = 90L,
        )
        var usedWatchRoot = false
        if (!installRes.ok) {
            // Fallback to watch root pm install when package installer over ADB rejects.
            val remoteTmp = "/data/local/tmp/wearbridge-watchlink.apk"
            val rootCmd = "${adbBinCmd(adbBin)} -s ${shellQuote(serial)} push ${shellQuote(apkFile.absolutePath)} $remoteTmp && " +
                "${adbBinCmd(adbBin)} -s ${shellQuote(serial)} shell " +
                shellQuote("su -c 'pm install -r -d -g $remoteTmp' ; rm -f $remoteTmp")
            val rootRes = shell.exec(rootCmd, timeoutSec = 90L)
            if (rootRes.ok && rootRes.text.contains("Success")) {
                installRes = rootRes
                usedWatchRoot = true
            } else {
                val msg = "WatchLink ADB install failed: ${installRes.text.ifBlank { rootRes.text }}"
                _state.update { it.copy(busy = false, statusText = msg, lastOutput = "${installRes.text}\n${rootRes.text}") }
                return false to msg
            }
        }

        val postCmd = "su -c 'dumpsys deviceidle whitelist +${PackageNames.MODULE} 2>/dev/null || true; " +
            "pm grant ${PackageNames.MODULE} android.permission.POST_NOTIFICATIONS 2>/dev/null || true' 2>/dev/null || true; " +
            "monkey -p ${PackageNames.MODULE} -c android.intent.category.LAUNCHER 1 2>/dev/null || true"
        val postRes = shell.exec("${adbBinCmd(adbBin)} -s ${shellQuote(serial)} shell ${shellQuote(postCmd)}", timeoutSec = 20L)
        val probe = probeWatchProperties(adbBin, serial)
        val method = if (usedWatchRoot || probe.rootActive) "Watch Root + ADB" else "ADB"
        val summary = "WatchLink installed & launched via $method ($serial)"
        _state.update {
            it.copy(
                busy = false,
                connected = probe.connected || it.connected,
                watchRootActive = probe.rootActive || it.watchRootActive,
                statusText = summary,
                lastOutput = "${installRes.text}\n${postRes.text}",
            )
        }
        return true to summary
    }

    /**
     * Pushes the bundled `wearbridge-watchhook.apk` LSPosed module from `:app` assets to the watch,
     * grants Magisk `su` permission, writes [configJson] to `/data/system/wearbridge_watchhook.json`,
     * registers it in LSPosed's `modules_config.db` when present, and preps Watch Camera Controller.
     */
    fun pushAndEnableWatchHookModule(configJson: String): Pair<Boolean, String> {
        val (adbBin, serial) = ensureReadyEndpoint() ?: return false to "Watch ADB not connected"
        val ctx = appContext ?: return false to "Application context unavailable"
        _state.update {
            it.copy(
                busy = true,
                installProgress = 0.2f,
                installProgressLabel = "Extracting bundled WatchHook APK…",
                statusText = "Extracting bundled WatchHook LSPosed module…",
            )
        }
        val tempApk = File(ctx.cacheDir, "wearbridge-watchhook.apk")
        return try {
            val bytes = ctx.assets.open("watchhook/wearbridge-watchhook.apk").use { input ->
                tempApk.outputStream().use { output -> input.copyTo(output) }
            }
            if (bytes <= 0L || !tempApk.isFile) {
                val msg = "Bundled WatchHook APK missing from assets"
                _state.update { it.copy(busy = false, installProgress = null, installProgressLabel = "", statusText = msg) }
                return false to msg
            }

            _state.update {
                it.copy(
                    installProgress = 0.55f,
                    installProgressLabel = "Installing WatchHook APK on $serial…",
                    statusText = "Installing WatchHook module on $serial…",
                )
            }
            val installRes = shell.exec(
                "${adbBinCmd(adbBin)} -s ${shellQuote(serial)} install -r -d ${shellQuote(tempApk.absolutePath)}",
                timeoutSec = 60L,
            )
            if (!installRes.ok) {
                val msg = "WatchHook APK install failed: ${installRes.text}"
                _state.update {
                    it.copy(
                        busy = false,
                        installProgress = null,
                        installProgressLabel = "",
                        statusText = msg,
                        lastOutput = installRes.text,
                    )
                }
                return false to msg
            }

            _state.update {
                it.copy(
                    installProgress = 0.8f,
                    installProgressLabel = "Granting su & LSPosed scope…",
                    statusText = "Configuring WatchHook su & LSPosed scope…",
                )
            }
            grantWatchMagiskSuByPackage(WATCHHOOK_PKG, grant = true)

            val safeJson = shellQuote(configJson)
            val setupCmd = buildString {
                append("su -c '")
                append("printf \"%s\" $safeJson > /data/system/wearbridge_watchhook.json && chmod 0644 /data/system/wearbridge_watchhook.json; ")
                append("cp -f /data/system/wearbridge_watchhook.json /data/local/tmp/wearbridge_watchhook.json && chmod 0644 /data/local/tmp/wearbridge_watchhook.json; ")
                append("dumpsys deviceidle whitelist +$WATCHHOOK_PKG 2>/dev/null || true; ")
                append("pm grant $WATCHHOOK_PKG android.permission.POST_NOTIFICATIONS 2>/dev/null || true; ")
                append("dumpsys deviceidle whitelist +com.samsung.android.watch.cameracontroller 2>/dev/null || true; ")
                append("pm grant com.samsung.android.watch.cameracontroller android.permission.BLUETOOTH_CONNECT 2>/dev/null || true; ")
                append("pm grant com.samsung.android.watch.cameracontroller android.permission.BLUETOOTH_SCAN 2>/dev/null || true; ")
                append("pm grant com.samsung.android.watch.cameracontroller android.permission.POST_NOTIFICATIONS 2>/dev/null || true; ")
                append("LSPD=0; [ -d /data/adb/lspd ] && LSPD=1; echo LSPD_PRESENT=\$LSPD; ")
                append("if [ -x /data/adb/lspd/cli ]; then ")
                append("/data/adb/lspd/cli modules enable $WATCHHOOK_PKG 2>/dev/null || true; ")
                append("/data/adb/lspd/cli scope add $WATCHHOOK_PKG $WATCHHOOK_PKG/0 com.samsung.android.watch.cameracontroller/0 com.samsung.android.wearable.sysui/0 com.samsung.android.shealthmonitor/0 com.samsung.android.wear.shealth/0 com.samsung.android.samsungpay.gear/0 com.samsung.android.cidmanager/0 2>/dev/null || true; ")
                append("echo LSPD_DB_ENABLED=1; ")
                append("elif [ \"\$LSPD\" = \"1\" ] && [ -f /data/adb/lspd/config/modules_config.db ] && command -v sqlite3 >/dev/null 2>&1; then ")
                append("MID=\$(sqlite3 /data/adb/lspd/config/modules_config.db \"SELECT mid FROM modules WHERE module_pkg_name='$WATCHHOOK_PKG' LIMIT 1;\"); ")
                append("if [ -n \"\$MID\" ]; then ")
                append("sqlite3 /data/adb/lspd/config/modules_config.db \"UPDATE modules SET enabled=1 WHERE mid=\$MID;\"; ")
                append("for s in $WATCHHOOK_PKG com.samsung.android.watch.cameracontroller com.samsung.android.wearable.sysui com.samsung.android.shealthmonitor com.samsung.android.wear.shealth com.samsung.android.samsungpay.gear com.samsung.android.cidmanager; do ")
                append("sqlite3 /data/adb/lspd/config/modules_config.db \"INSERT OR IGNORE INTO scope(mid,app_pkg_name,user_id) VALUES(\$MID,'\$s',0);\"; ")
                append("done; echo LSPD_DB_ENABLED=1; fi; fi")
                append("'")
            }
            val setupRes = shell.exec("${adbBinCmd(adbBin)} -s ${shellQuote(serial)} shell ${shellQuote(setupCmd)}", timeoutSec = 25L)
            val lspdPresent = setupRes.text.contains("LSPD_PRESENT=1")
            val lspdEnabled = setupRes.text.contains("LSPD_DB_ENABLED=1")
            val summary = when {
                lspdEnabled -> "WatchHook installed, su granted, & enabled in LSPosed (reboot watch to activate hooks)"
                lspdPresent -> "WatchHook installed & su granted — enable it in watch LSPosed Manager & reboot"
                else -> "WatchHook installed & su granted — install Zygisk-LSPosed in Magisk Manager for hooks"
            }
            prefs?.edit()?.putLong(KEY_WATCHHOOK_BYTES, bytes)?.apply()
            _state.update {
                it.copy(
                    busy = false,
                    installProgress = null,
                    installProgressLabel = "",
                    statusText = summary,
                    lastOutput = "${installRes.text}\n${setupRes.text}",
                )
            }
            true to summary
        } catch (t: Throwable) {
            val msg = "Push WatchHook failed: ${t.message ?: t.javaClass.simpleName}"
            _state.update { it.copy(busy = false, installProgress = null, installProgressLabel = "", statusText = msg) }
            false to msg
        } finally {
            tempApk.delete()
        }
    }

    /** True when the bundled `wearbridge-watchhook.apk` asset differs in size from what we last pushed to the watch. */
    fun isWatchHookUpdateNeeded(): Boolean {
        val ctx = appContext ?: return false
        val currentSize = runCatching {
            ctx.assets.open("watchhook/wearbridge-watchhook.apk").use { it.readBytes().size.toLong() }
        }.getOrDefault(-1L)
        if (currentSize <= 0L) return false
        val lastPushed = prefs?.getLong(KEY_WATCHHOOK_BYTES, -1L) ?: -1L
        return currentSize != lastPushed
    }

    /** Writes [configJson] directly to `/data/system/wearbridge_watchhook.json` on rooted watch over ADB. */
    fun syncWatchHookConfigViaAdb(configJson: String, restartTargets: Boolean = false): Pair<Boolean, String> {
        val (adbBin, serial) = ensureReadyEndpoint() ?: return false to "Watch ADB not connected"
        _state.update { it.copy(busy = true, statusText = "Syncing WatchHook config to $serial…") }
        val restartCmd = if (restartTargets) {
            "am force-stop com.samsung.android.watch.cameracontroller 2>/dev/null || true; " +
                "am force-stop com.samsung.android.shealthmonitor 2>/dev/null || true; " +
                "am force-stop com.samsung.android.wear.shealth 2>/dev/null || true; "
        } else {
            ""
        }
        val watchCmd = "su -c 'printf \"%s\" ${shellQuote(configJson)} > /data/system/wearbridge_watchhook.json && " +
            "chmod 0644 /data/system/wearbridge_watchhook.json && " +
            "cp -f /data/system/wearbridge_watchhook.json /data/local/tmp/wearbridge_watchhook.json && " +
            "chmod 0644 /data/local/tmp/wearbridge_watchhook.json; ${restartCmd}echo SYNC_OK=1'"
        val res = shell.exec("${adbBinCmd(adbBin)} -s ${shellQuote(serial)} shell ${shellQuote(watchCmd)}", timeoutSec = 20L)
        val ok = res.ok && res.text.contains("SYNC_OK=1")
        val summary = if (ok) "WatchHook config synced to watch" else "Config sync failed (grant watch root)"
        _state.update { it.copy(busy = false, statusText = summary, lastOutput = res.text) }
        return ok to summary
    }

    /** Queries current NFC Tap & Pay default component, WALLET role holder, and installed HCE services. */
    fun queryWatchPaymentApps(): Triple<Boolean, WatchPaymentSnapshot?, String> {
        val (adbBin, serial) = ensureReadyEndpoint() ?: return Triple(false, null, "Watch ADB not connected")
        _state.update { it.copy(busy = true, statusText = "Querying watch NFC & payment apps…") }
        val watchCmd = buildString {
            append("echo DEF_PAY=\$(settings get secure nfc_payment_default_component 2>/dev/null); ")
            append("echo WALLET_ROLE=\$(cmd role get-role-holders android.app.role.WALLET 2>/dev/null | tr '\n' ' '); ")
            append("echo NFC=\$(settings get global nfc_on 2>/dev/null); ")
            append("pm query-services --brief -a android.nfc.cardemulation.action.HOST_APDU_SERVICE 2>/dev/null | grep '/' || true")
        }
        val res = shell.exec("${adbBinCmd(adbBin)} -s ${shellQuote(serial)} shell ${shellQuote(watchCmd)}", timeoutSec = 15L)
        if (!res.ok) {
            _state.update { it.copy(busy = false, statusText = "Failed querying watch payment apps", lastOutput = res.text) }
            return Triple(false, null, "Failed querying watch payment apps")
        }
        val lines = res.text.lines()
        val defPay = lines.firstOrNull { it.startsWith("DEF_PAY=") }?.substringAfter('=')?.trim().orEmpty()
        val walletRole = lines.firstOrNull { it.startsWith("WALLET_ROLE=") }?.substringAfter('=')?.trim().orEmpty()
        val nfcOn = lines.firstOrNull { it.startsWith("NFC=") }?.substringAfter('=')?.trim() == "1"
        val hce = lines.map { it.trim() }.filter { it.contains('/') && !it.startsWith("DEF_PAY=") }.distinct()
        val snap = WatchPaymentSnapshot(
            defaultComponent = defPay,
            walletHolders = walletRole,
            nfcOn = nfcOn,
            hceServices = hce,
        )
        val summary = "Pay default: ${defPay.substringBefore('/').ifBlank { "none" }} (${hce.size} HCE services)"
        _state.update { it.copy(busy = false, statusText = summary, lastOutput = res.text) }
        return Triple(true, snap, summary)
    }

    /** Switches default Tap & Pay service + WALLET role on watch and syncs Pay button remap config. */
    fun setWatchPaymentApp(
        packageName: String,
        component: String,
        updatedConfigJson: String,
    ): Pair<Boolean, String> {
        val (adbBin, serial) = ensureReadyEndpoint() ?: return false to "Watch ADB not connected"
        val cleanPkg = packageName.trim()
        if (!cleanPkg.matches(Regex("^[a-zA-Z0-9._]+$"))) return false to "Invalid package name"
        val cleanComp = component.trim()
        if (cleanComp.isNotBlank() && !SAFE_COMPONENT_REGEX.matches(cleanComp)) {
            return false to "Invalid payment service component"
        }
        _state.update { it.copy(busy = true, statusText = "Setting watch Tap & Pay to $cleanPkg…") }
        val cmd = buildString {
            append("svc nfc enable 2>/dev/null || true; ")
            append("settings put global nfc_on 1 2>/dev/null || true; ")
            if (cleanComp.isNotBlank()) {
                append("settings put secure nfc_payment_default_component ${shellQuote(cleanComp)}; ")
            }
            append("cmd role add-role-holder android.app.role.WALLET ${shellQuote(cleanPkg)} 2>/dev/null || true; ")
            append("pm grant ${shellQuote(cleanPkg)} android.permission.NFC 2>/dev/null || true; ")
            append("su -c 'printf \"%s\" ${shellQuote(updatedConfigJson)} > /data/system/wearbridge_watchhook.json && chmod 0644 /data/system/wearbridge_watchhook.json' 2>/dev/null || true; ")
            append("echo DEF_PAY=\$(settings get secure nfc_payment_default_component 2>/dev/null); ")
            append("echo WALLET_ROLE=\$(cmd role get-role-holders android.app.role.WALLET 2>/dev/null)")
        }
        val res = shell.exec("${adbBinCmd(adbBin)} -s ${shellQuote(serial)} shell ${shellQuote(cmd)}", timeoutSec = 20L)
        val summary = if (res.ok) "Watch Tap & Pay switched to $cleanPkg" else "Failed setting watch payment app"
        _state.update { it.copy(busy = false, statusText = summary, lastOutput = res.text) }
        return res.ok to summary
    }

    /** Grants Bluetooth/notification permissions and Doze whitelist to watch Camera Controller + WatchHook. */
    fun prepWatchCameraController(): Pair<Boolean, String> {
        val (adbBin, serial) = ensureReadyEndpoint() ?: return false to "Watch ADB not connected"
        _state.update { it.copy(busy = true, statusText = "Prepping rooted watch Camera Controller…") }
        val cmd = "su -c '" +
            "pm enable com.samsung.android.watch.cameracontroller 2>/dev/null || true; " +
            "pm grant com.samsung.android.watch.cameracontroller android.permission.BLUETOOTH_CONNECT 2>/dev/null || true; " +
            "pm grant com.samsung.android.watch.cameracontroller android.permission.BLUETOOTH_SCAN 2>/dev/null || true; " +
            "pm grant com.samsung.android.watch.cameracontroller android.permission.POST_NOTIFICATIONS 2>/dev/null || true; " +
            "dumpsys deviceidle whitelist +com.samsung.android.watch.cameracontroller 2>/dev/null || true; " +
            "dumpsys deviceidle whitelist +$WATCHHOOK_PKG 2>/dev/null || true; " +
            "am set-standby-bucket com.samsung.android.watch.cameracontroller active 2>/dev/null || true; " +
            "echo CAM_PREP=1'"
        val res = shell.exec("${adbBinCmd(adbBin)} -s ${shellQuote(serial)} shell ${shellQuote(cmd)}", timeoutSec = 20L)
        val ok = res.ok && res.text.contains("CAM_PREP=1")
        val summary = if (ok) "Watch Camera Controller prepped (perms + Doze whitelist)" else "Watch Camera prep failed"
        _state.update { it.copy(busy = false, statusText = summary, lastOutput = res.text) }
        return ok to summary
    }

    /** Freezes or restores watch FOTA / OTA update packages via root. */
    fun toggleWatchOtaBlocker(block: Boolean): Pair<Boolean, String> {
        val (adbBin, serial) = ensureReadyEndpoint() ?: return false to "Watch ADB not connected"
        _state.update { it.copy(busy = true, statusText = "${if (block) "Blocking" else "Restoring"} watch OTA packages…") }
        val op = if (block) "pm disable-user --user 0" else "pm enable"
        val cmd = "su -c 'for p in com.wssyncmldm com.sec.android.soagent com.samsung.android.wearable.setupwizard.fota; do $op \"\$p\" 2>&1 || true; done'"
        val res = shell.exec("${adbBinCmd(adbBin)} -s ${shellQuote(serial)} shell ${shellQuote(cmd)}", timeoutSec = 20L)
        val summary = if (res.ok) {
            if (block) "Watch OTA updates blocked" else "Watch OTA updates restored"
        } else {
            "Watch OTA toggle failed"
        }
        _state.update { it.copy(busy = false, statusText = summary, lastOutput = res.text) }
        return res.ok to summary
    }

    /** Backs up rooted watch `boot` (and `vbmeta` if present), props, packages, and Magisk modules to phone storage. */
    fun backupRootedWatchPartitions(): Pair<Boolean, String> {
        val (adbBin, serial) = ensureReadyEndpoint() ?: return false to "Watch ADB not connected"
        _state.update { it.copy(busy = true, statusText = "Backing up rooted watch boot image & state…") }
        val backupDir = "$WATCH_ROOT_DIR/backups/${System.currentTimeMillis()}"
        val cmd = buildString {
            append("mkdir -p ${shellQuote(backupDir)} && ")
            append("${adbBinCmd(adbBin)} -s ${shellQuote(serial)} shell 'getprop' > ${shellQuote("$backupDir/getprop.txt")} && ")
            append("${adbBinCmd(adbBin)} -s ${shellQuote(serial)} shell 'pm list packages -f --user 0' > ${shellQuote("$backupDir/packages.txt")} && ")
            append("${adbBinCmd(adbBin)} -s ${shellQuote(serial)} shell 'su -c \"ls -la /data/adb/modules && dd if=/dev/block/by-name/boot of=/data/local/tmp/backup-boot.img 2>&1 && chmod 0644 /data/local/tmp/backup-boot.img\"' && ")
            append("${adbBinCmd(adbBin)} -s ${shellQuote(serial)} pull /data/local/tmp/backup-boot.img ${shellQuote("$backupDir/boot.img")} && ")
            append("${adbBinCmd(adbBin)} -s ${shellQuote(serial)} shell 'rm -f /data/local/tmp/backup-boot.img' && ")
            append("ls -lh ${shellQuote(backupDir)}")
        }
        val res = shell.exec(cmd, timeoutSec = 90L)
        val summary = if (res.ok) "Backed up watch boot.img & state to $backupDir" else "Watch backup failed (requires watch root)"
        _state.update { it.copy(busy = false, statusText = summary, lastOutput = res.text) }
        return res.ok to summary
    }

    private fun extractMagiskArmeabiTools(rootDir: File) {
        try {
            if (!rootDir.exists()) rootDir.mkdirs()
            val outDir = File(rootDir, "magisk-patch")
            val apkFile = rootDir.listFiles()
                ?.firstOrNull { it.isFile && it.name.contains("magisk", ignoreCase = true) && it.name.endsWith(".apk", ignoreCase = true) }
                ?: return
            val targetMap = mapOf(
                "assets/boot_patch.sh" to "boot_patch.sh",
                "assets/util_functions.sh" to "util_functions.sh",
                "assets/stub.apk" to "stub.apk",
                "lib/armeabi-v7a/libmagiskboot.so" to "magiskboot",
                "lib/armeabi-v7a/libmagiskinit.so" to "magiskinit",
                "lib/armeabi-v7a/libmagisk.so" to "magisk",
                "lib/armeabi-v7a/libinit-ld.so" to "init-ld",
                "lib/armeabi-v7a/libmagisk32.so" to "magisk32",
            )
            if (!outDir.exists()) outDir.mkdirs()
            ZipFile(apkFile).use { zip ->
                for ((entryPath, destName) in targetMap) {
                    val entry = zip.getEntry(entryPath) ?: continue
                    val destFile = File(outDir, destName)
                    if (!destFile.exists() || destFile.length() == 0L) {
                        zip.getInputStream(entry).use { input ->
                            destFile.outputStream().use { output ->
                                input.copyTo(output)
                            }
                        }
                    }
                }
            }
        } catch (_: Throwable) {
            // Fall back to shell/manual files if direct storage access is restricted by scoped storage.
        }
    }

    private fun ensureReadyEndpoint(): Pair<String, String>? {
        val adbBin = _state.value.adbPath ?: resolveAdbBinary() ?: return null
        val saved = _state.value.endpoint.trim()

        // 1. Check already-connected network ADB devices first (ports change on Wear OS reboot).
        val devRes = shell.exec("${adbBinCmd(adbBin)} devices 2>/dev/null || true", timeoutSec = 5L)
        val onlineNet = devRes.text.lines()
            .mapNotNull { line ->
                val parts = line.trim().split(Regex("\\s+"))
                if (parts.size >= 2 && parts[1] == "device" && SAFE_ENDPOINT_REGEX.matches(parts[0])) parts[0] else null
            }
        if (saved.isNotBlank() && saved in onlineNet) {
            return adbBin to saved
        }
        val firstOnline = onlineNet.firstOrNull()
        if (firstOnline != null) {
            setEndpoint(firstOnline)
            return adbBin to firstOnline
        }

        // 2. Try saved endpoint, then fall back to live mDNS service discovery.
        if (saved.isNotBlank() && SAFE_ENDPOINT_REGEX.matches(saved)) {
            val connRes = shell.exec("${adbBinCmd(adbBin)} connect ${shellQuote(saved)}", timeoutSec = 8L)
            if (connRes.ok && !connRes.text.contains("failed", ignoreCase = true) && !connRes.text.contains("cannot", ignoreCase = true)) {
                return adbBin to saved
            }
        }
        val mdns = discoverMdnsEndpoints(adbBin)
        for (candidate in mdns) {
            val connRes = shell.exec("${adbBinCmd(adbBin)} connect ${shellQuote(candidate)}", timeoutSec = 8L)
            if (connRes.ok && !connRes.text.contains("failed", ignoreCase = true) && !connRes.text.contains("cannot", ignoreCase = true)) {
                setEndpoint(candidate)
                return adbBin to candidate
            }
        }
        return if (saved.isNotBlank() && SAFE_ENDPOINT_REGEX.matches(saved)) adbBin to saved else null
    }

    private fun resolveAdbBinary(): String? {
        val probeCmd = buildString {
            append("for p in \$(command -v adb 2>/dev/null) ")
            append(CANDIDATE_ADB_PATHS.joinToString(" "))
            append("; do if [ -x \"\$p\" ] && HOME=/data/local/tmp \"\$p\" version >/dev/null 2>&1; then echo \"\$p\"; exit 0; fi; done; exit 1")
        }
        val res = shell.exec(probeCmd, timeoutSec = 5L)
        return if (res.ok) res.text.lines().firstOrNull()?.trim()?.takeIf { it.isNotBlank() } else null
    }

    private fun discoverMdnsEndpoints(@Suppress("UNUSED_PARAMETER") adbBin: String): List<String> =
        synchronized(discoveryLock) {
            // Android 16+ blocks local multicast/NSD unless ACCESS_LOCAL_NETWORK is allowed.
            shell.exec("cmd appops set ${PackageNames.MODULE} ACCESS_LOCAL_NETWORK allow 2>/dev/null || true", timeoutSec = 4L)
            val discovered = linkedSetOf<String>()
            discovered += discoverMdnsViaRootShell()
            discovered += discoverMdnsViaUdp()
            discovered += discoverMdnsViaNsd()
            discovered.filter { SAFE_ENDPOINT_REGEX.matches(it) }.distinct()
        }

    private fun discoverMdnsViaRootShell(): List<String> {
        val pyCmd = "PY=''; for p in /data/user/0/com.agy/files/usr/bin/python /data/data/com.termux/files/usr/bin/python \$(command -v python3 2>/dev/null) \$(command -v python 2>/dev/null); do " +
            "if [ -x \"\$p\" ]; then PY=\"\$p\"; break; fi; done; " +
            "[ -n \"\$PY\" ] || exit 0; " +
            "\"\$PY\" -c 'import socket\n" +
            "s=socket.socket(socket.AF_INET,socket.SOCK_DGRAM)\n" +
            "s.settimeout(1.6)\n" +
            "q=b\"\\x00\\x00\\x00\\x00\\x00\\x01\\x00\\x00\\x00\\x00\\x00\\x00\\x10_adb-tls-connect\\x04_tcp\\x05local\\x00\\x00\\x0c\\x00\\x01\"\n" +
            "s.sendto(q,(\"224.0.0.251\",5353))\n" +
            "while True:\n" +
            " try:\n" +
            "  d,a=s.recvfrom(4096)\n" +
            "  ps=[(d[i+14]<<8)|d[i+15] for i in range(len(d)-16) if d[i:i+2]==b\"\\x00\\x21\" and d[i+2] in (0,0x80) and d[i+3]==1]\n" +
            "  for p in reversed(ps): print(f\"{a[0]}:{p}\")\n" +
            " except Exception: break' 2>/dev/null || true"
        val res = shell.exec(pyCmd, timeoutSec = 6L)
        if (!res.ok) return emptyList()
        return res.text.lines()
            .map { it.trim() }
            .filter { SAFE_ENDPOINT_REGEX.matches(it) }
            .distinct()
    }

    private fun discoverMdnsViaUdp(): List<String> {
        val localIps = runCatching {
            Collections.list(NetworkInterface.getNetworkInterfaces())
                .flatMap { Collections.list(it.inetAddresses) }
                .filterIsInstance<Inet4Address>()
                .mapNotNull { it.hostAddress }
                .toSet()
        }.getOrDefault(emptySet())

        val wifiLock = runCatching {
            val wm = appContext?.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            wm?.createMulticastLock("wearbridge_mdns")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }.getOrNull()

        val found = linkedSetOf<String>()
        try {
            runCatching {
                DatagramSocket().use { socket ->
                    socket.soTimeout = 1500
                    val query = buildMdnsPtrQuery("_adb-tls-connect._tcp.local")
                    val group = InetAddress.getByName("224.0.0.251")
                    socket.send(DatagramPacket(query, query.size, group, 5353))
                    val buf = ByteArray(4096)
                    val deadline = System.currentTimeMillis() + 1600L
                    while (System.currentTimeMillis() < deadline) {
                        val packet = DatagramPacket(buf, buf.size)
                        try {
                            socket.receive(packet)
                        } catch (_: Throwable) {
                            break
                        }
                        val senderIp = packet.address?.hostAddress?.trim().orEmpty()
                        if (senderIp.isBlank() || senderIp.contains(':') || senderIp in localIps) continue
                        val ports = parseSrvPorts(buf, packet.length)
                        // Reverse so newest service instance (e.g. "(2)") is tried before stale cached ports.
                        for (port in ports.asReversed()) {
                            found += "$senderIp:$port"
                        }
                    }
                }
            }
        } finally {
            runCatching { wifiLock?.release() }
        }
        return found.toList()
    }

    private fun buildMdnsPtrQuery(service: String): ByteArray {
        val labels = service.split('.').filter { it.isNotEmpty() }
        val qnameLen = labels.sumOf { 1 + it.length } + 1
        val out = ByteArray(12 + qnameLen + 4)
        out[5] = 1 // QDCOUNT = 1
        var idx = 12
        for (label in labels) {
            val bytes = label.toByteArray(Charsets.US_ASCII)
            out[idx++] = bytes.size.toByte()
            System.arraycopy(bytes, 0, out, idx, bytes.size)
            idx += bytes.size
        }
        out[idx++] = 0 // root
        out[idx++] = 0
        out[idx++] = 12 // QTYPE = PTR
        out[idx++] = 0
        out[idx] = 1 // QCLASS = IN
        return out
    }

    private fun parseSrvPorts(data: ByteArray, length: Int): List<Int> {
        val ports = mutableListOf<Int>()
        var i = 0
        while (i <= length - 16) {
            val typeHi = data[i].toInt() and 0xFF
            val typeLo = data[i + 1].toInt() and 0xFF
            val clsHi = data[i + 2].toInt() and 0xFF
            val clsLo = data[i + 3].toInt() and 0xFF
            if (typeHi == 0x00 && typeLo == 0x21 && (clsHi == 0x00 || clsHi == 0x80) && clsLo == 0x01) {
                val port = ((data[i + 14].toInt() and 0xFF) shl 8) or (data[i + 15].toInt() and 0xFF)
                if (port in 1024..65535 && port !in ports) {
                    ports += port
                }
                i += 16
            } else {
                i++
            }
        }
        return ports
    }

    @Suppress("DEPRECATION")
    private fun discoverMdnsViaNsd(): List<String> {
        val ctx = appContext ?: return emptyList()
        val nsd = runCatching { ctx.getSystemService(Context.NSD_SERVICE) as? NsdManager }.getOrNull()
            ?: return emptyList()
        val found = Collections.synchronizedSet(linkedSetOf<String>())
        val latch = CountDownLatch(1)
        val discoveryActive = AtomicBoolean(false)
        val resolveQueue = ArrayDeque<NsdServiceInfo>()
        val resolving = AtomicBoolean(false)

        fun pumpResolve() {
            val next = synchronized(resolveQueue) {
                if (resolving.get() || resolveQueue.isEmpty()) null else {
                    resolving.set(true)
                    resolveQueue.removeFirst()
                }
            } ?: return
            runCatching {
                nsd.resolveService(
                    next,
                    object : NsdManager.ResolveListener {
                        override fun onResolveFailed(info: NsdServiceInfo?, errorCode: Int) {
                            resolving.set(false)
                            pumpResolve()
                        }

                        override fun onServiceResolved(info: NsdServiceInfo?) {
                            runCatching {
                                val host = info?.host?.hostAddress?.trim().orEmpty()
                                val port = info?.port ?: 0
                                if (host.isNotBlank() && port in 1..65535 && !host.contains(':')) {
                                    found += "$host:$port"
                                }
                            }
                            resolving.set(false)
                            pumpResolve()
                        }
                    },
                )
            }.onFailure {
                resolving.set(false)
                pumpResolve()
            }
        }

        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String?) {
                discoveryActive.set(true)
            }

            override fun onDiscoveryStopped(serviceType: String?) {
                discoveryActive.set(false)
                latch.countDown()
            }

            override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) {
                discoveryActive.set(false)
                latch.countDown()
            }

            override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) {
                discoveryActive.set(false)
                latch.countDown()
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo?) {}

            override fun onServiceFound(serviceInfo: NsdServiceInfo?) {
                if (serviceInfo == null) return
                synchronized(resolveQueue) {
                    if (resolveQueue.size < 8) {
                        resolveQueue.addLast(serviceInfo)
                    }
                }
                pumpResolve()
            }
        }
        val started = runCatching {
            nsd.discoverServices("_adb-tls-connect._tcp", NsdManager.PROTOCOL_DNS_SD, listener)
            true
        }.getOrDefault(false)
        if (!started) return emptyList()
        runCatching { latch.await(1800L, TimeUnit.MILLISECONDS) }
        if (discoveryActive.compareAndSet(true, false)) {
            runCatching { nsd.stopServiceDiscovery(listener) }
        }
        return found.toList()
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
        val cmd = "${adbBinCmd(adbBin)} -s ${shellQuote(endpoint)} shell " +
            shellQuote(
                "PATH=/debug_ramdisk:/sbin:/system_ext/bin:\$PATH; " +
                    "echo MODEL=\$(getprop ro.product.model); " +
                    "echo DISPLAY=\$(getprop ro.build.display.id); " +
                    "echo CSC=\$(getprop ro.csc.sales_code); " +
                    "echo KERNEL=\$(uname -r); " +
                    "echo MAGISK=\$(magisk -v 2>/dev/null || true); " +
                    "echo HAS_MAGISK=\$([ -e /debug_ramdisk/magisk -o -d /data/adb/magisk ] && echo 1 || echo 0); " +
                    "echo ROOT=\$(su -c id 2>/dev/null | grep -c 'uid=0' >/dev/null && echo 1 || echo 0)",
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
            rootActive = map["ROOT"] == "1" || !map["MAGISK"].isNullOrBlank() || map["HAS_MAGISK"] == "1",
        )
    }

    companion object {
        private const val PREFS_NAME = "watch_adb"
        private const val KEY_ENDPOINT = "last_endpoint"
        private const val KEY_PAIR_ENDPOINT = "last_pair_endpoint"
        private const val KEY_PAIR_CODE = "last_pair_code"
        private const val KEY_WATCHHOOK_BYTES = "last_watchhook_bytes"
        private const val KEY_SU_FILTER = "su_app_filter"
        private const val KEY_SU_SHOW_SYSTEM = "su_show_system_apps"
        private const val WATCH_ROOT_DIR = "/sdcard/WearBridge/watch_root"
        private const val WATCHHOOK_PKG = "cn.com.nameidi.wearbridge"
        private val SAFE_ENDPOINT_REGEX = Regex("^[a-zA-Z0-9._-]+:[0-9]{1,5}$")
        private val SAFE_CODE_REGEX = Regex("^[0-9]{4,8}$")
        private val SAFE_COMPONENT_REGEX = Regex("^[a-zA-Z0-9._]+(?:/[a-zA-Z0-9._$]+)?$")
        private val MDNS_ENDPOINT_REGEX = Regex("\\b\\d{1,3}(?:\\.\\d{1,3}){3}:\\d{2,5}\\b")
        private val CANDIDATE_ADB_PATHS = listOf(
            "/data/local/tmp/adb",
            "/data/adb/adb",
            "/data/user/0/com.agy/files/usr/bin/adb",
            "/data/data/com.agy/files/usr/bin/adb",
            "/data/user/0/com.termux/files/usr/bin/adb",
            "/data/data/com.termux/files/usr/bin/adb",
            "/system/bin/adb",
            "/system/xbin/adb",
            "/vendor/bin/adb",
        )

        private fun adbBinCmd(adbBin: String): String =
            "env HOME=/data/local/tmp ADB_MDNS_OPENSCREEN=0 ${shellQuote(adbBin)}"

        private fun shellQuote(value: String): String =
            "'" + value.replace("'", "'\"'\"'") + "'"
    }
}
