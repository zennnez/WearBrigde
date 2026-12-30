package com.alfred.wearbridge.core.config

/**
 * App appearance mode. Integer preference values match legacy storage (0..3) for seamless upgrades.
 */
enum class ThemeMode(val prefValue: Int, val label: String) {
    SYSTEM(0, "System"),
    LIGHT(1, "Light"),
    DARK(2, "Dark"),
    MONET(3, "Dynamic Color"),
    ;

    companion object {
        fun fromPrefValue(value: Int): ThemeMode =
            entries.firstOrNull { it.prefValue == value } ?: SYSTEM
    }
}
