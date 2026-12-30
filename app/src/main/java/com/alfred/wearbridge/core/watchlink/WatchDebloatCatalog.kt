package com.alfred.wearbridge.core.watchlink

/**
 * Curated Galaxy Watch (Wear OS / Watch4–Watch8) debloat presets derived from
 * Universal Android Debloater (UAD) and community GitHub Galaxy Watch debloat scripts.
 *
 * All packages listed here are safe to disable (`pm disable-user --user 0`) without
 * breaking Samsung Health, SHM, Galaxy Wearable pairing, or core system UI.
 */
object WatchDebloatCatalog {

    data class DebloatPackage(
        val packageName: String,
        val label: String,
    )

    data class DebloatPreset(
        val id: String,
        val title: String,
        val summary: String,
        val packages: List<DebloatPackage>,
    ) {
        fun buildAdbDisableScript(): String = buildString {
            appendLine("# $title (Galaxy Watch UAD / GitHub Preset)")
            for (pkg in packages) {
                appendLine("adb shell pm disable-user --user 0 ${pkg.packageName} # ${pkg.label}")
            }
        }.trimEnd()

        fun buildAdbRestoreScript(): String = buildString {
            appendLine("# Restore: $title")
            for (pkg in packages) {
                appendLine("adb shell pm enable ${pkg.packageName}")
            }
        }.trimEnd()
    }

    val PRESETS: List<DebloatPreset> = listOf(
        DebloatPreset(
            id = "uad_telemetry",
            title = "UAD Telemetry & Diagnostics",
            summary = "DiagMon, DQAgent, Runestone profiling, feedback & location history",
            packages = listOf(
                DebloatPackage("com.sec.android.diagmonagent", "DiagMon Agent"),
                DebloatPackage("com.samsung.android.dqagent", "Device Quality Agent"),
                DebloatPackage("com.samsung.android.rubin.app", "Customization / Runestone"),
                DebloatPackage("com.google.android.feedback", "Google Feedback"),
                DebloatPackage("com.google.android.gms.location.history", "Google Location History"),
                DebloatPackage("com.samsung.android.app.watchmanagerstub", "Watch Manager Stub"),
            ),
        ),
        DebloatPreset(
            id = "bixby_voice",
            title = "Bixby & Voice Wake-Up",
            summary = "Bixby agent, wake-up listener, and vision intelligence (~110 MB RAM)",
            packages = listOf(
                DebloatPackage("com.samsung.android.bixby.agent", "Bixby Voice Agent"),
                DebloatPackage("com.samsung.android.bixby.wakeup", "Bixby Wake-Up"),
                DebloatPackage("com.samsung.android.bixbyvision.framework", "Bixby Vision"),
                DebloatPackage("com.samsung.android.visionintelligence", "Vision Intelligence"),
            ),
        ),
        DebloatPreset(
            id = "non_samsung_continuity",
            title = "Non-Samsung Continuity & Cloud",
            summary = "Galaxy Friends, MCFDS, SmartThings, SCloud & Digital Key unused on AOSP/OEM phones",
            packages = listOf(
                DebloatPackage("com.samsung.android.mateagent", "Galaxy Friends"),
                DebloatPackage("com.samsung.android.mcfds", "Multi-Device Continuity"),
                DebloatPackage("com.samsung.android.scloud", "Samsung Cloud"),
                DebloatPackage("com.samsung.android.smartthings", "SmartThings"),
                DebloatPackage("com.sec.android.easyMover.Agent", "Smart Switch Agent"),
                DebloatPackage("com.samsung.android.dkey", "Samsung Digital Key"),
            ),
        ),
        DebloatPreset(
            id = "optional_preloads",
            title = "Optional Preloads (Watch4+)",
            summary = "Outlook, Samsung Reminder, and Samsung Music preloads",
            packages = listOf(
                DebloatPackage("com.microsoft.office.outlook", "Microsoft Outlook"),
                DebloatPackage("com.samsung.android.app.reminder", "Samsung Reminder"),
                DebloatPackage("com.samsung.android.wearable.music", "Samsung Music"),
            ),
        ),
    )
}
