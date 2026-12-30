package com.alfred.wearbridge.data.shell

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import com.alfred.wearbridge.core.contract.PackageNames
import com.alfred.wearbridge.core.platform.DeviceProfile
import com.alfred.wearbridge.data.platform.RomPowerAdapter
import java.io.File

/** Snapshot of all Root-dependent environment checks obtained from a single `su` invocation. */
data class BatchedRootChecks(
    val rootGranted: Boolean = false,
    val pluginHasDndAccess: Boolean = false,
    val pluginInDozeWhitelist: Boolean = false,
)

/**
 * Gateway for Root system commands, PackageManager queries, and Android system settings navigation.
 *
 * Root-backed methods block and must be called from an IO dispatcher.
 */
class SystemGateway(
    private val appContext: Context,
    private val shell: ShellExecutor = RootShell,
    private val profileProvider: (() -> DeviceProfile)? = null,
) {
    private val managedTargets: List<String>
        get() = listOf(PackageNames.MODULE) +
            installedPluginPackages().ifEmpty { listOf(activePluginPackage()) }

    // ---------------------------------------------------------------- Checks

    /** Returns all installed Galaxy Watch plugin packages on this device (in priority order). */
    fun installedPluginPackages(): List<String> =
        PackageNames.PLUGIN_PACKAGES.filter { pkg ->
            try {
                appContext.packageManager.getPackageInfo(pkg, 0)
                true
            } catch (_: Throwable) {
                false
            }
        }

    fun activePluginPackage(): String =
        installedPluginPackages().firstOrNull() ?: PackageNames.PLUGIN

    fun pluginVersion(): String? {
        for (pkg in installedPluginPackages()) {
            try {
                return appContext.packageManager.getPackageInfo(pkg, 0).versionName ?: "?"
            } catch (_: PackageManager.NameNotFoundException) {
                // Try the next supported plugin package.
            } catch (_: Throwable) {
                return "?"
            }
        }
        return null
    }

    fun isIgnoringBatteryOptimizations(): Boolean =
        appContext.getSystemService(PowerManager::class.java)
            ?.isIgnoringBatteryOptimizations(appContext.packageName) == true

    /**
     * Evaluates Root access, plugin DND policy access, and plugin Doze allowlist membership across
     * all installed watch plugins in a single `su -M` process spawn.
     */
    fun collectBatchedRootChecks(): BatchedRootChecks {
        val out = shell.exec(
            "echo '$MARKER_UID'",
            "id -u",
            "echo '$MARKER_DND'",
            "settings get secure enabled_notification_policy_access_packages 2>/dev/null || true",
            "dumpsys notification 2>/dev/null | grep -A 4 'Allowed condition providers:' || true",
            "echo '$MARKER_DOZE'",
            "dumpsys deviceidle whitelist 2>/dev/null || true",
            timeoutSec = 30L,
        )
        if (!out.ok) return BatchedRootChecks()
        val plugins = installedPluginPackages().ifEmpty { listOf(activePluginPackage()) }
        return parseBatchedRootChecks(out.text, plugins)
    }

    // ---------------------------------------------------------------- Root operations

    /** Grants notification policy (DND) access to both the companion app and the watch plugin. */
    fun grantDndAccess(): ShellResult =
        shell.exec(*managedTargets.map { "cmd notification allow_dnd $it" }.toTypedArray())

    /** Applies Doze allowlist + active standby bucket + background run permission for both targets. */
    fun applyBatteryWhitelist(): ShellResult = shell.exec(
        *managedTargets.flatMap { pkg ->
            listOf(
                "dumpsys deviceidle whitelist +$pkg",
                "am set-standby-bucket $pkg active 2>/dev/null || cmd usagestats set-standby-bucket $pkg active 2>/dev/null || true",
                "cmd appops set $pkg RUN_ANY_IN_BACKGROUND allow",
            )
        }.toTypedArray(),
    )

    /** Grants DND access and applies battery whitelist in one operation. */
    fun fixAllWithRoot(): ShellResult {
        val dnd = grantDndAccess()
        val battery = applyBatteryWhitelist()
        val combined = listOf(dnd.text, battery.text).filter { it.isNotBlank() }.joinToString("\n")
        return ShellResult(
            code = if (dnd.ok && battery.ok) 0 else 1,
            text = combined,
        )
    }

    /** Force-stops the watch plugin process so hooks reinstall on next launch. */
    fun stopPlugin(): ShellResult = shell.exec("am force-stop ${activePluginPackage()}")

    /** Force-stops a scoped target package via Root so hooks reload cleanly on next launch. */
    fun stopPackage(packageName: String): ShellResult {
        if (packageName !in PackageNames.ALL_HOOK_SCOPES) {
            return ShellResult(1, "Cannot force-stop out-of-scope package: $packageName")
        }
        return shell.exec("am force-stop $packageName")
    }

    /** Opens the watch plugin's internal (non-exported) firmware update page via Root. */
    fun openWatchSoftwareUpdate(): ShellResult {
        val base = "com.samsung.android.companionapps.softwareupdate"
        val pluginPkg = activePluginPackage()
        return shell.exec(
            "am broadcast -a $base.internal.SOFTWARE_UPDATE -n $pluginPkg/$base.internalintent.InternalEventReceiver",
            "am start -n $pluginPkg/$base.ui.activity.checkingforupdate.CheckingForUpdateActivity",
        )
    }

    /** Launches the LSPosed Manager via its official Zygisk shell activity entry point. */
    fun openLsposedManager(): ShellResult = shell.exec(
        "am start -c org.lsposed.manager.LAUNCH_MANAGER -a android.intent.action.MAIN " +
            "com.android.shell/.BugreportWarningActivity",
    )

    /**
     * Repairs Samsung Smart Card (Pay Gear) `spay.db` by ensuring the `inbox_message` table exists.
     *
     * Downgrading from 8.x to 5.x leaves a database lacking `inbox_message`, causing startup crashes.
     * Copies the database to cache, creates the table if missing, and restores UID/mode/SELinux
     * context while preserving all cards and account data.
     */
    fun initGearDatabase(): ShellResult {
        val packageName = PackageNames.SPAY_GEAR
        val gearInfo = try {
            appContext.packageManager.getApplicationInfo(packageName, 0)
        } catch (_: Throwable) {
            return ShellResult(1, "Samsung Pay (Gear) is not installed ($packageName)")
        }

        val appUid = appContext.applicationInfo.uid
        val dbDir = "/data/data/$packageName/databases"
        val dbPath = "$dbDir/spay.db"
        val cacheFile = File(appContext.cacheDir, "spay_init.db")
        try {
            if (cacheFile.exists()) cacheFile.delete()
            cacheFile.createNewFile()
        } catch (t: Throwable) {
            return ShellResult(1, "Unable to create temporary file: ${t.message}")
        }

        val copyIn = shell.exec(
            "am force-stop $packageName",
            "cp $dbPath ${cacheFile.absolutePath}",
            "chown $appUid:$appUid ${cacheFile.absolutePath}",
            "chmod 600 ${cacheFile.absolutePath}",
        )
        if (!copyIn.ok) {
            cacheFile.delete()
            return ShellResult(copyIn.code, "Failed to copy database: ${copyIn.text}")
        }

        try {
            SQLiteDatabase.openDatabase(
                cacheFile.absolutePath,
                null,
                SQLiteDatabase.OPEN_READWRITE,
            ).use { db ->
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS inbox_message (" +
                        "_id INTEGER PRIMARY KEY, rcv_via_push INTEGER, rcv_via_inbox INTEGER, " +
                        "st_delete INTEGER, utms INTEGER)",
                )
            }
        } catch (t: Throwable) {
            cacheFile.delete()
            return ShellResult(1, "Failed to initialize database: ${t.message}")
        }

        val copyBack = shell.exec(
            "rm -f $dbDir/spay.db-journal $dbDir/spay.db-wal $dbDir/spay.db-shm",
            "cp ${cacheFile.absolutePath} $dbPath",
            "chown ${gearInfo.uid}:${gearInfo.uid} $dbPath",
            "chmod 660 $dbPath",
            "restorecon $dbPath",
        )
        cacheFile.delete()
        return if (copyBack.ok) {
            ShellResult(0, "Initialized Samsung Pay (Gear) database (inbox_message)")
        } else {
            ShellResult(copyBack.code, "Failed to write back database: ${copyBack.text}")
        }
    }

    /**
     * Backs up `/data/misc/bluedroid` pairing keys (`bt_config.conf`, `bt_config.bak` / `bt_conf.bak`),
     * Bluetooth discoverable name, system Bluetooth data (`com.android.bluetooth` /
     * `com.google.android.bluetooth`), and Galaxy Wearable + watch plugin internal & external data
     * to `/sdcard/WearBridge/watch_transfer_backup` for migrating ROMs/phones without resetting
     * the watch (XDA 4613539 workflow).
     */
    fun backupWatchTransferState(): ShellResult {
        val backupRoot = "/sdcard/WearBridge/watch_transfer_backup"
        val bluedroidDir = "$backupRoot/bluedroid"
        val appsDir = "$backupRoot/apps"
        val extDir = "$backupRoot/ext_data"
        val candidatePkgs = listOf(
            PackageNames.WEARABLE,
            PackageNames.SAMSUNG_ACCESSORY,
            "com.samsung.accessory.wmanager",
        ) + PackageNames.PLUGIN_PACKAGES + PackageNames.BLUETOOTH_PACKAGES

        val appBackupCmds = candidatePkgs.joinToString("; ") { pkg ->
            "if [ -d /data/data/$pkg ]; then " +
                "am force-stop $pkg 2>/dev/null || true; " +
                "tar --exclude='cache' --exclude='code_cache' --exclude='no_backup' -cf $appsDir/$pkg.tar -C /data/data/$pkg .; " +
                "fi; " +
                "if [ -d /sdcard/Android/data/$pkg ]; then " +
                "tar --exclude='cache' -cf $extDir/$pkg.tar -C /sdcard/Android/data/$pkg .; " +
                "fi"
        }
        val gmsWearBackupCmd = """
            pkill -f 'com\.google\.android\.gms\.wearable' 2>/dev/null || true
            mkdir -p $backupRoot/gms_wear
            rm -f $backupRoot/gms_wear/* 2>/dev/null || true
            for db in /data/data/${PackageNames.GMS}/databases/node.db* /data/data/${PackageNames.GMS}/databases/wearable* /data/data/${PackageNames.GMS}/databases/*cloud*wear*; do
              [ -f "${'$'}db" ] && cp -f "${'$'}db" $backupRoot/gms_wear/
            done || true
            echo "sdk=$(getprop ro.build.version.sdk) bt_mac=$(settings get secure bluetooth_address 2>/dev/null)" > $backupRoot/manifest.txt
        """.trimIndent()
        return shell.exec(
            "mkdir -p $bluedroidDir $appsDir $extDir $backupRoot/gms_wear",
            "if [ ! -f /data/misc/bluedroid/bt_config.conf ]; then " +
                "echo 'Missing /data/misc/bluedroid/bt_config.conf'; exit 1; fi",
            "cp -f /data/misc/bluedroid/bt_config.conf $bluedroidDir/bt_config.conf",
            "for f in /data/misc/bluedroid/bt_config.bak /data/misc/bluedroid/bt_conf.bak; do " +
                "[ -f \"\$f\" ] && cp -f \"\$f\" $bluedroidDir/; done",
            "settings get secure bluetooth_name > $bluedroidDir/bt_name.txt 2>/dev/null || true",
            appBackupCmds,
            gmsWearBackupCmd,
        )
    }

    /**
     * Restores `/data/misc/bluedroid` pairing keys (`1002:1002`, `0660`, `restorecon`), Bluetooth
     * discoverable name, system Bluetooth + Samsung Accessory data, Galaxy Wearable + watch plugin
     * internal & external data, and backed-up GMS Wear OS databases (clearing stale WAL/SHM first).
     */
    fun restoreWatchTransferState(): ShellResult {
        val backupRoot = "/sdcard/WearBridge/watch_transfer_backup"
        val bluedroidDir = "$backupRoot/bluedroid"
        val appsDir = "$backupRoot/apps"
        val extDir = "$backupRoot/ext_data"
        val targetPkgs = listOf(
            PackageNames.WEARABLE,
            PackageNames.SAMSUNG_ACCESSORY,
            "com.samsung.accessory.wmanager",
        ) + PackageNames.PLUGIN_PACKAGES + PackageNames.BLUETOOTH_PACKAGES
        val stopCmds = targetPkgs.joinToString("; ") { "am force-stop $it 2>/dev/null || true" }
        val restoreAppsCmd = targetPkgs.joinToString("; ") { pkg ->
            "if [ -f $appsDir/$pkg.tar ] && [ -d /data/data/$pkg ]; then " +
                "UG=\$(stat -c '%u:%g' /data/data/$pkg) && " +
                "rm -f /data/data/$pkg/databases/*-wal /data/data/$pkg/databases/*-shm 2>/dev/null || true; " +
                "tar -xf $appsDir/$pkg.tar -C /data/data/$pkg && " +
                "chown -R \"\$UG\" /data/data/$pkg && " +
                "restorecon -R /data/data/$pkg 2>/dev/null || true; " +
                "fi; " +
                "if [ -f $extDir/$pkg.tar ]; then " +
                "mkdir -p /sdcard/Android/data/$pkg && " +
                "tar -xf $extDir/$pkg.tar -C /sdcard/Android/data/$pkg 2>/dev/null || true; " +
                "fi"
        }
        val gmsWearRestoreCmd = """
            if [ -d $backupRoot/gms_wear ] && [ -d /data/data/${PackageNames.GMS}/databases ]; then
              pkill -f 'com\.google\.android\.gms\.wearable' 2>/dev/null || true
              pkill -f 'com\.google\.android\.gms\.persistent' 2>/dev/null || true
              GMS_UG=$(stat -c '%u:%g' /data/data/${PackageNames.GMS}/databases)
              rm -f /data/data/${PackageNames.GMS}/databases/node.db* /data/data/${PackageNames.GMS}/databases/wearable* /data/data/${PackageNames.GMS}/databases/*cloud*wear* 2>/dev/null || true
              for db in $backupRoot/gms_wear/*; do
                [ -f "${'$'}db" ] && cp -f "${'$'}db" /data/data/${PackageNames.GMS}/databases/
              done
              chown "${'$'}GMS_UG" /data/data/${PackageNames.GMS}/databases/node.db* /data/data/${PackageNames.GMS}/databases/wearable* 2>/dev/null || true
              chmod 0660 /data/data/${PackageNames.GMS}/databases/node.db* /data/data/${PackageNames.GMS}/databases/wearable* 2>/dev/null || true
              restorecon -R /data/data/${PackageNames.GMS}/databases 2>/dev/null || true
            fi
        """.trimIndent()
        return shell.exec(
            "if [ ! -f $bluedroidDir/bt_config.conf ]; then " +
                "echo 'Backup not found at $bluedroidDir/bt_config.conf'; exit 1; fi",
            "cmd bluetooth_manager disable >/dev/null 2>&1 || svc bluetooth disable >/dev/null 2>&1 || true",
            "sleep 1",
            stopCmds,
            "if [ -s $bluedroidDir/bt_name.txt ]; then " +
                "BT_NAME=\$(tr -d '\\r\\n' < $bluedroidDir/bt_name.txt); " +
                "if [ -n \"\$BT_NAME\" ] && [ \"\$BT_NAME\" != \"null\" ]; then " +
                "settings put secure bluetooth_name \"\$BT_NAME\" 2>/dev/null || true; " +
                "fi; fi",
            "cp -f $bluedroidDir/bt_config.conf /data/misc/bluedroid/bt_config.conf",
            "for f in bt_config.bak bt_conf.bak; do " +
                "[ -f $bluedroidDir/\$f ] && cp -f $bluedroidDir/\$f /data/misc/bluedroid/\$f; done",
            "chown 1002:1002 /data/misc/bluedroid/bt_* && chmod 0660 /data/misc/bluedroid/bt_*",
            "restorecon -R /data/misc/bluedroid 2>/dev/null || true",
            restoreAppsCmd,
            gmsWearRestoreCmd,
            "cmd bluetooth_manager enable >/dev/null 2>&1 || svc bluetooth enable >/dev/null 2>&1 || true",
        )
    }

    /**
     * Automates XDA 4469785 standalone LTE eSIM preparation:
     * 1. Force-stops Galaxy Wearable & active watch plugins.
     * 2. Enables hidden eSIM test/beta preference flags in Wearable/plugin shared_prefs when present
     *    and writes Wearable developer test preferences with proper UID ownership + restorecon.
     * 3. Disables phone Wi-Fi (`svc wifi disable`) so Samsung eSIM provisioning does not stall.
     */
    fun automateWearableEsimSetup(disablePhoneWifi: Boolean = true): ShellResult {
        val wearablePkg = PackageNames.WEARABLE
        val plugins = PackageNames.PLUGIN_PACKAGES.joinToString(" ")
        val wifiCmd = if (disablePhoneWifi) "svc wifi disable 2>/dev/null || true" else "true"
        val prefsPatchScript = """
            am force-stop $wearablePkg 2>/dev/null || true
            for p in $plugins; do am force-stop "${'$'}p" 2>/dev/null || true; done
            patched_count=0
            for pkg in $wearablePkg $plugins; do
              sp="/data/data/${'$'}pkg/shared_prefs"
              [ -d "${'$'}sp" ] || continue
              ug=${'$'}(stat -c '%u:%g' "/data/data/${'$'}pkg")
              for f in "${'$'}sp"/*.xml; do
                [ -f "${'$'}f" ] || continue
                sed -i -E 's/(name="[^"]*(esim|beta_esim|test_mode|mobile_plan_test)[^"]*"[[:space:]]+value=")false"/\1true"/gI' "${'$'}f" 2>/dev/null || true
              done
              if [ "${'$'}pkg" = "$wearablePkg" ]; then
                dev_pref="${'$'}sp/wearable_dev_prefs.xml"
                printf '<?xml version="1.0" encoding="utf-8" standalone="yes" ?>\n<map>\n    <boolean name="is_esim_test_mode" value="true" />\n    <boolean name="beta_esim_activation" value="true" />\n</map>\n' > "${'$'}dev_pref"
              fi
              chown -R "${'$'}ug" "${'$'}sp" 2>/dev/null || true
              restorecon -R "${'$'}sp" 2>/dev/null || true
              patched_count=${'$'}((patched_count + 1))
            done
            echo "Patched eSIM test preferences across ${'$'}patched_count package(s)"
        """.trimIndent()
        return shell.exec(prefsPatchScript, wifiCmd)
    }

    fun setPhoneWifiEnabled(enabled: Boolean): ShellResult =
        shell.exec(if (enabled) "svc wifi enable" else "svc wifi disable")

    // ---------------------------------------------------------------- Settings & App Intents

    private fun launch(context: Context, intent: Intent): Boolean = try {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (_: Throwable) {
        false
    }

    fun openDndAccessSettings(context: Context = appContext): Boolean =
        launch(context, Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))

    fun requestIgnoreBatteryOptimizations(context: Context = appContext): Boolean =
        launch(
            context,
            Intent(
                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:${context.packageName}"),
            ),
        ) || launch(context, Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))

    fun openAppDetails(context: Context = appContext, packageName: String): Boolean =
        launch(
            context,
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")),
        )

    /** Opens the ROM-appropriate per-app battery/background configuration page, falling back to app details. */
    fun openBatteryConfig(
        context: Context = appContext,
        packageName: String,
        label: String,
    ): Boolean = powerAdapter().openBatteryConfig(context, packageName, label)

    /** Opens the ROM-appropriate autostart management page, falling back to battery optimization settings. */
    fun openAutostart(context: Context = appContext): Boolean =
        powerAdapter().openAutostart(context)

    /** Opens the ROM-appropriate associate-startup management page, falling back to autostart settings. */
    fun openAssociateStart(context: Context = appContext): Boolean =
        powerAdapter().openAssociateStart(context)

    fun hasRootBatteryConfigRoute(packageName: String, label: String): Boolean =
        powerAdapter().buildRootBatteryConfigCommands(packageName, label).isNotEmpty()

    fun hasRootAutostartRoute(): Boolean =
        powerAdapter().buildRootAutostartCommands().isNotEmpty()

    fun hasRootAssociateStartRoute(): Boolean =
        powerAdapter().buildRootAssociateStartCommands().isNotEmpty()

    fun openBatteryConfigViaRoot(packageName: String, label: String): Boolean =
        execRootActivityCandidates(powerAdapter().buildRootBatteryConfigCommands(packageName, label))

    fun openAutostartViaRoot(): Boolean =
        execRootActivityCandidates(powerAdapter().buildRootAutostartCommands())

    fun openAssociateStartViaRoot(): Boolean =
        execRootActivityCandidates(powerAdapter().buildRootAssociateStartCommands())

    private fun execRootActivityCandidates(commands: List<String>): Boolean =
        execRootActivityCandidates(shell, commands)

    private fun powerAdapter(): RomPowerAdapter =
        RomPowerAdapter.forProfile(profileProvider?.invoke() ?: DeviceProfile.unknown())

    fun openWearable(context: Context = appContext): Boolean =
        context.packageManager.getLaunchIntentForPackage(PackageNames.WEARABLE)
            ?.let { launch(context, it) }
            ?: false

    fun openUrl(context: Context = appContext, url: String): Boolean =
        launch(context, Intent(Intent.ACTION_VIEW, Uri.parse(url)))

    fun openStore(context: Context = appContext, packageName: String): Boolean =
        launch(context, Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$packageName"))) ||
            launch(
                context,
                Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("https://play.google.com/store/apps/details?id=$packageName"),
                ),
            )

    companion object {
        internal const val MARKER_UID = "__WB_UID__"
        internal const val MARKER_DND = "__WB_DND__"
        internal const val MARKER_DOZE = "__WB_DOZE__"

        internal fun execRootActivityCandidates(
            shell: ShellExecutor,
            commands: List<String>,
        ): Boolean {
            for (cmd in commands) {
                val res = shell.exec(cmd, timeoutSec = 8L)
                if (isAmStartSuccess(res)) return true
                if (isShellTransportOrAuthFailure(res)) return false
            }
            return false
        }

        internal fun isShellTransportOrAuthFailure(res: ShellResult): Boolean {
            if (res.code < 0) return true
            if (res.ok) return false
            val out = res.text
            return !out.contains("Starting:") &&
                !out.contains("Error", ignoreCase = true) &&
                !out.contains("Exception")
        }

        internal fun isAmStartSuccess(res: ShellResult): Boolean {
            if (!res.ok) return false
            val out = res.text
            if (!out.contains("Starting:")) return false
            return !out.contains("Error:", ignoreCase = true) &&
                !out.contains("Error type", ignoreCase = true) &&
                !out.contains("Exception") &&
                !out.contains("Permission Denial", ignoreCase = true) &&
                !out.contains("does not exist", ignoreCase = true) &&
                !out.contains("unable to resolve Intent", ignoreCase = true) &&
                !out.contains("Not allowed to start", ignoreCase = true)
        }

        /** Pure JVM-testable parser for the sectioned output of [collectBatchedRootChecks]. */
        fun parseBatchedRootChecks(output: String, pluginPackage: String): BatchedRootChecks =
            parseBatchedRootChecks(output, listOf(pluginPackage))

        /** Multi-plugin overload verifying every installed watch plugin package has DND & Doze access. */
        fun parseBatchedRootChecks(
            output: String,
            pluginPackages: List<String>,
        ): BatchedRootChecks {
            val sections = mutableMapOf<String, MutableList<String>>()
            var current: MutableList<String>? = null
            for (rawLine in output.lines()) {
                val trimmed = rawLine.trim()
                when (trimmed) {
                    MARKER_UID, MARKER_DND, MARKER_DOZE -> {
                        current = sections.getOrPut(trimmed) { mutableListOf() }
                    }
                    else -> if (trimmed.isNotEmpty()) current?.add(trimmed)
                }
            }

            val rootGranted = sections[MARKER_UID]?.lastOrNull() == "0"
            if (!rootGranted) return BatchedRootChecks()

            val targets = pluginPackages.filter { it.isNotBlank() }.distinct()
            if (targets.isEmpty()) {
                return BatchedRootChecks(rootGranted = true)
            }

            val dndLines = sections[MARKER_DND].orEmpty()
            val dozeLines = sections[MARKER_DOZE].orEmpty()

            val pluginDnd = targets.all { pkg ->
                dndLines.any { line ->
                    if ("(user:" in line && "(user: 0" !in line) return@any false
                    line.substringBefore(" (")
                        .split(':')
                        .any { it.trim() == pkg }
                }
            }

            val pluginDoze = targets.all { pkg ->
                dozeLines.any { line ->
                    line.split(',').getOrNull(1)?.trim() == pkg
                }
            }

            return BatchedRootChecks(
                rootGranted = true,
                pluginHasDndAccess = pluginDnd,
                pluginInDozeWhitelist = pluginDoze,
            )
        }
    }
}
