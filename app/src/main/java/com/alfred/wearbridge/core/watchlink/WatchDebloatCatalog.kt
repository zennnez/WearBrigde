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

    /**
     * Packages that must never be disabled (`never-disable.txt` + `PROTECTED` from community
     * Galaxy Watch debloat toolkits) to prevent bootloops, broken pairing, or missing IME/UI.
     */
    val PROTECTED_PACKAGES: Set<String> = setOf(
        "android",
        "com.android.systemui",
        "com.android.bluetooth",
        "com.android.inputmethod.latin",
        "com.samsung.android.honeyboard",
        "com.google.android.gms",
        "com.google.android.wearable.app",
        "com.samsung.android.app.watchmanager",
        "com.samsung.android.shealthmonitor",
    )

    val PRESETS: List<DebloatPreset> = listOf(
        DebloatPreset(
            id = "uad_telemetry",
            title = "Telemetry, Diagnostics & Logging",
            summary = "DiagMon, DQAgent, SDHMS, Runestone, WatchFace/SystemUI/SHealth loggers & feedback",
            packages = listOf(
                DebloatPackage("com.sec.android.diagmonagent", "DiagMon Agent"),
                DebloatPackage("com.samsung.android.dqagent", "Device Quality Agent"),
                DebloatPackage("com.sec.android.sdhms", "Samsung Device Health Mgr"),
                DebloatPackage("com.samsung.android.watch.selfdiagnostics", "Watch Self Diagnostics"),
                DebloatPackage("com.sec.facatfunction", "Factory AT Function"),
                DebloatPackage("com.samsung.android.rubin.app", "Customization / Runestone"),
                DebloatPackage("com.google.android.feedback", "Google Feedback"),
                DebloatPackage("com.google.android.gms.feedback", "GMS Feedback"),
                DebloatPackage("com.google.android.gms.location.history", "Google Location History"),
                DebloatPackage("com.samsung.android.app.watchmanagerstub", "Watch Manager Stub"),
                DebloatPackage("com.samsung.android.wear.shealth.service.logger", "SHealth Debug Logger"),
                DebloatPackage("com.google.android.apps.wearable.systemui.logging", "SystemUI Logging"),
                DebloatPackage("com.samsung.android.app.watchfacedesigner.feedback", "WatchFace Feedback"),
            ),
        ),
        DebloatPreset(
            id = "bixby_voice",
            title = "Bixby & Voice Assistants",
            summary = "Bixby agent, wake-up listener, IntelliVoice, Vision & Wear Assistant (~110 MB RAM)",
            packages = listOf(
                DebloatPackage("com.samsung.android.bixby.agent", "Bixby Voice Agent"),
                DebloatPackage("com.samsung.android.bixby.wakeup", "Bixby Wake-Up"),
                DebloatPackage("com.samsung.android.intellivoiceservice", "IntelliVoice Service"),
                DebloatPackage("com.samsung.android.bixbyvision.framework", "Bixby Vision"),
                DebloatPackage("com.samsung.android.visionintelligence", "Vision Intelligence"),
                DebloatPackage("com.google.android.wearable.assistant", "Google Assistant Wear"),
            ),
        ),
        DebloatPreset(
            id = "factory_demo_knox",
            title = "Factory, Demo, CTS & Knox",
            summary = "Hardware test menus, store demo loop, CTS stubs, Partner Setup & Knox MDM",
            packages = listOf(
                DebloatPackage("com.sec.android.app.hwmoduletest", "HW Module Test"),
                DebloatPackage("com.sec.android.app.servicemodeapp", "Service Mode"),
                DebloatPackage("com.sec.android.app.wlantest", "WLAN Test"),
                DebloatPackage("com.sec.android.app.factorykeystring", "Factory Keystring"),
                DebloatPackage("com.sec.android.app.parser", "SysDump Parser"),
                DebloatPackage("com.sec.bcservice", "BC Service"),
                DebloatPackage("com.sec.usbsettings", "USB Settings"),
                DebloatPackage("com.samsung.android.providers.factory", "Factory Providers"),
                DebloatPackage("com.google.android.apps.wearable.retailattractloop", "Retail Demo Loop"),
                DebloatPackage("com.samsung.android.wear.demomode", "Wear Demo Mode"),
                DebloatPackage("com.android.cts.ctsshim", "CTS Shim"),
                DebloatPackage("com.android.cts.priv.ctsshim", "CTS Priv Shim"),
                DebloatPackage("com.google.android.partnersetup", "Google Partner Setup"),
                DebloatPackage("com.sds.emm.cloud.knox.samsung", "Knox Cloud EMM"),
                DebloatPackage("com.skms.android.agent", "SKMS Agent"),
            ),
        ),
        DebloatPreset(
            id = "non_samsung_continuity",
            title = "Continuity, Find, Media & IMS",
            summary = "Galaxy Friends, MCFDS, SmartThings, SCloud, Samsung Find, Media Sessions & Wi-Fi IMS",
            packages = listOf(
                DebloatPackage("com.samsung.android.mateagent", "Galaxy Friends"),
                DebloatPackage("com.samsung.android.mcfds", "Multi-Device Continuity"),
                DebloatPackage("com.samsung.android.mdecservice", "Call & Text on Other Devices"),
                DebloatPackage("com.samsung.android.scloud", "Samsung Cloud"),
                DebloatPackage("com.samsung.android.smartthings", "SmartThings"),
                DebloatPackage("com.samsung.android.oneconnect", "SmartThings (OneConnect)"),
                DebloatPackage("com.sec.android.easyMover", "Smart Switch"),
                DebloatPackage("com.sec.android.easyMover.Agent", "Smart Switch Agent"),
                DebloatPackage("com.samsung.android.wear.smartswitchassistant", "Smart Switch Assistant"),
                DebloatPackage("com.samsung.android.dkey", "Samsung Digital Key"),
                DebloatPackage("com.samsung.android.app.find", "Samsung Find"),
                DebloatPackage("com.samsung.android.wearable.media.sessions", "Media Session Listener"),
                DebloatPackage("com.sec.imsservice", "IMS Service (Wi-Fi watch)"),
                DebloatPackage("com.samsung.advp.imssettings", "IMS Settings (Wi-Fi watch)"),
            ),
        ),
        DebloatPreset(
            id = "optional_preloads",
            title = "Optional Apps, Fonts & TTS",
            summary = "Outlook, Reminder, Music, Buds, Galaxy Store, Tips, bundled fonts & TalkBack/TTS",
            packages = listOf(
                DebloatPackage("com.microsoft.office.outlook", "Microsoft Outlook"),
                DebloatPackage("com.samsung.android.app.reminder", "Samsung Reminder"),
                DebloatPackage("com.samsung.android.wearable.music", "Samsung Music"),
                DebloatPackage("com.samsung.android.watch.budscontroller", "Buds Controller"),
                DebloatPackage("com.sec.android.app.samsungapps", "Galaxy Store"),
                DebloatPackage("com.samsung.android.app.tips", "Samsung Tips"),
                DebloatPackage("com.monotype.android.font.chococooky", "ChocoCooky Font"),
                DebloatPackage("com.monotype.android.font.cooljazz", "CoolJazz Font"),
                DebloatPackage("com.monotype.android.font.rosemary", "Rosemary Font"),
                DebloatPackage("com.google.android.marvin.talkback", "TalkBack"),
                DebloatPackage("com.samsung.SMT", "Samsung TTS"),
                DebloatPackage("com.google.android.tts", "Google TTS"),
            ),
        ),
        DebloatPreset(
            id = "watchface_packs",
            title = "Extra Watch Faces & Global Goals",
            summary = "Global Goals packs & extra stock watch faces (keeps core analog/digital/health faces)",
            packages = listOf(
                DebloatPackage("com.samsung.sree", "Global Goals"),
                DebloatPackage("com.samsung.sree.classic", "Global Goals Classic"),
                DebloatPackage("com.samsung.sree.countdown", "Global Goals Countdown"),
                DebloatPackage("com.samsung.sree.digital", "Global Goals Digital"),
                DebloatPackage("com.samsung.sree.spin", "Global Goals Spin"),
                DebloatPackage("com.samsung.android.watch.watchface.animal", "Animal Watch Face"),
                DebloatPackage("com.samsung.android.watch.watchface.endangeredanimal", "Endangered Animal Face"),
                DebloatPackage("com.samsung.android.watch.watchface.aremoji", "AR Emoji Face"),
                DebloatPackage("com.samsung.android.watch.watchface.bitmoji", "Bitmoji Face"),
                DebloatPackage("com.samsung.android.watch.watchface.myphoto", "My Photo Face"),
                DebloatPackage("com.samsung.android.watch.watchface.mystyle", "My Style Face"),
                DebloatPackage("com.samsung.android.watch.watchface.together", "Together Face"),
                DebloatPackage("com.samsung.android.watch.watchface.typography", "Typography Face"),
                DebloatPackage("com.samsung.android.watch.watchface.bespoke", "Bespoke Face"),
                DebloatPackage("com.samsung.android.watch.watchface.superfiction", "Superfiction Face"),
                DebloatPackage("com.samsung.android.watch.watchface.livewallpaper", "Live Wallpaper Face"),
                DebloatPackage("com.samsung.android.watch.watchface.tomcat", "Tomcat Face"),
                DebloatPackage("com.samsung.android.watch.watchface.tickingsound", "Ticking Sound Face"),
            ),
        ),
    )
}
