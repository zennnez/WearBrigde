package com.alfred.wearbridge.core.watchlink

/** Commands the phone can send to the DirtyFrag watch plugin. */
enum class WatchPluginCommand(
    val wire: String,
    val title: String,
    val description: String,
) {
    UNLOCK_SLEEP_APNEA(
        wire = "UNLOCK_SLEEP_APNEA",
        title = "Unlock Sleep Apnea",
        description = "Check watch runtime environment, then unlock SHM Sleep Apnea monitoring and grant blood oxygen permissions",
    ),
    FOTA_GUARD(
        wire = "FOTA_GUARD",
        title = "OTA Update Guard",
        description = "One-tap freeze or restore watch system update components to prevent security patches from blocking privilege escalation",
    ),
    NATIVE_APPS(
        wire = "NATIVE_APPS",
        title = "Native Hidden Apps",
        description = "Enable or restore disabled Camera Controller, Portrait Watch Face, and Samsung Life Assistant",
    ),
    SILENT_INSTALL_APK(
        wire = "SILENT_INSTALL_APK",
        title = "Silent APK Install",
        description = "Stream APKs over Data Layer for tap-free silent install, overwrite, or downgrade on the watch",
    ),
    PACKAGE_MANAGE(
        wire = "PACKAGE_MANAGE",
        title = "App Manager & Debloat",
        description = "One-tap debloat/restore diagnostic telemetry preloads, or freeze, enable, and uninstall watch apps by package name",
    ),
    SHM_TOOLKIT(
        wire = "SHM_TOOLKIT",
        title = "SHM Deep Unlock",
        description = "Unlock IHRN irregular heart rhythm, BP/ECG readiness flags, 28-day BP calibration renewal, and age restrictions via SHM KeyStore",
    ),
    SHEALTH_LABS(
        wire = "SHEALTH_LABS",
        title = "Samsung Health Labs",
        description = "Read and unlock watch Samsung Health experimental toggles such as antioxidant index, vascular load, and cycle skin temperature",
    ),
    SYSTEM_TWEAKS(
        wire = "SYSTEM_TWEAKS",
        title = "System Tweaks",
        description = "Adjust animation scales, screen timeout, DPI, wrist detection, wireless debugging, and gesture assistant",
    ),
    MODE_CONTROL(
        wire = "MODE_CONTROL",
        title = "Watch Mode Control",
        description = "Directly read and toggle Sleep Mode, Theater Mode, Do Not Disturb, Power Saving, Water Lock, and Airplane Mode",
    ),
    DIAGNOSTICS(
        wire = "DIAGNOSTICS",
        title = "Diagnostics & Permissions",
        description = "Capture watch snapshots and Logcat without a PC, and grant sensitive permissions and notification listener access to third-party watch apps",
    ),
    CSC_SPOOF(
        wire = "CSC_SPOOF",
        title = "Runtime Region Spoof",
        description = "Temporarily patch ro.csc sales and country codes in memory without modifying EFS; automatically reverts on reboot",
    ),
    POWER_OPTIMIZE(
        wire = "POWER_OPTIMIZE",
        title = "Battery & Background Optimization",
        description = "Battery health check, Deep Doze and freezer tuning, per-app/batch background restriction, and tiered debloating",
    ),
    ;

    companion object {
        fun fromWire(value: String?): WatchPluginCommand? =
            entries.firstOrNull { it.wire == value }
    }
}

/** Final result returned by the watch plugin for one command. */
data class WatchPluginResult(
    val command: WatchPluginCommand?,
    val ok: Boolean,
    val title: String,
    val summary: String,
    val text: String,
    val receivedAtMs: Long,
)

/** Live UI state of the watch plugin Data Layer link. */
data class WatchPluginUiState(
    val connected: Boolean = false,
    val model: String = "",
    val sdk: Int = 0,
    val appVersion: String = "",
    val appVersionCode: Int = 0,
    val executing: Boolean = false,
    val isRefreshing: Boolean = false,
    val activeCommand: WatchPluginCommand? = null,
    val activeCommandId: String? = null,
    val statusText: String = "Waiting for watch plugin to open...",
    val progressLines: List<String> = emptyList(),
    val lastResult: WatchPluginResult? = null,
    val securityError: String? = null,
    val verifiedCertFingerprint: String = "",
    val silentApkUploading: Boolean = false,
    val silentApkUploadProgress: Float? = null,
    val silentApkFileName: String = "",
)
