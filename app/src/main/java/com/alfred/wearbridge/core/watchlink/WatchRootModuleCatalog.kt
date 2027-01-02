package com.alfred.wearbridge.core.watchlink

/** Curated Magisk, Zygisk, and LSPosed modules suited for rooted Wear OS / Galaxy Watches. */
data class WatchRootModuleSpec(
    val id: String,
    val name: String,
    val category: String,
    val summary: String,
    val releasesApiUrl: String,
    val repoUrl: String,
    val magiskModuleIdHints: List<String>,
)

object WatchRootModuleCatalog {
    val MODULES: List<WatchRootModuleSpec> = listOf(
        WatchRootModuleSpec(
            id = "rezygisk",
            name = "ReZygisk",
            category = "Zygisk",
            summary = "Open-source Zygisk implementation for Magisk & KernelSU",
            releasesApiUrl = "https://api.github.com/repos/PerformanC/ReZygisk/releases/latest",
            repoUrl = "https://github.com/PerformanC/ReZygisk",
            magiskModuleIdHints = listOf("rezygisk", "zygisksu"),
        ),
        WatchRootModuleSpec(
            id = "vector_lsposed",
            name = "Vector (LSPosed)",
            category = "LSPosed",
            summary = "Modern Zygisk LSPosed framework required for WatchHook hooks",
            releasesApiUrl = "https://api.github.com/repos/JingMatrix/Vector/releases/latest",
            repoUrl = "https://github.com/JingMatrix/Vector",
            magiskModuleIdHints = listOf("zygisk_lsposed", "lsposed", "zygisk_vector", "vector"),
        ),
        WatchRootModuleSpec(
            id = "play_integrity_fork",
            name = "PlayIntegrityFork",
            category = "Wallet & Integrity",
            summary = "Play Integrity fix for Google Wallet & Play Store on rooted watches",
            releasesApiUrl = "https://api.github.com/repos/osm0sis/PlayIntegrityFork/releases/latest",
            repoUrl = "https://github.com/osm0sis/PlayIntegrityFork",
            magiskModuleIdHints = listOf("playintegrityfix"),
        ),
        WatchRootModuleSpec(
            id = "tricky_store",
            name = "TrickyStore",
            category = "Wallet & Integrity",
            summary = "Hardware keystore & bootloader state spoof for Wallet & Samsung Pay",
            releasesApiUrl = "https://api.github.com/repos/5ec1cff/TrickyStore/releases/latest",
            repoUrl = "https://github.com/5ec1cff/TrickyStore",
            magiskModuleIdHints = listOf("tricky_store"),
        ),
        WatchRootModuleSpec(
            id = "zygisk_assistant",
            name = "Zygisk-Assistant",
            category = "Root Hiding",
            summary = "Open-source Zygisk root hiding for banking & watch payment apps",
            releasesApiUrl = "https://api.github.com/repos/snake-4/Zygisk-Assistant/releases/latest",
            repoUrl = "https://github.com/snake-4/Zygisk-Assistant",
            magiskModuleIdHints = listOf("zygisk-assistant", "zygisk_assistant"),
        ),
    )

    fun findById(id: String): WatchRootModuleSpec? = MODULES.firstOrNull { it.id == id }
}
