package com.alfred.wearbridge.ui.extensions

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.alfred.wearbridge.core.camera.MediaBridgeContract
import com.alfred.wearbridge.core.camera.VoiceRecorderPathPolicy
import com.alfred.wearbridge.core.config.SyncConfig
import com.alfred.wearbridge.core.health.PureJson
import com.alfred.wearbridge.core.watchlink.WatchPluginCommand
import com.alfred.wearbridge.presentation.AppUiAction
import com.alfred.wearbridge.presentation.AppUiState
import com.alfred.wearbridge.ui.compat.CompatAwareSwitchPreference
import com.alfred.wearbridge.ui.components.ActionChip
import com.alfred.wearbridge.ui.components.BridgeActionRow
import com.alfred.wearbridge.ui.components.CardDivider
import com.alfred.wearbridge.ui.components.ConfirmDialog
import com.alfred.wearbridge.ui.components.SectionHeader
import com.alfred.wearbridge.ui.components.SurfaceCard
import com.alfred.wearbridge.ui.theme.WearBridgeTheme
import com.alfred.wearbridge.ui.theme.WearBridgeTokens
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Close
import top.yukonga.miuix.kmp.window.WindowDialog

/**
 * Watch Companion Tools & Automation (Segment 2: "Tools & Plugin"):
 * 1. Watch Companion Enhancements (Voice Recorder boost, ROM/custom recorder auto-archive, remote Camera)
 * 2. Watch Transfer, eSIM & Wallet (Bluedroid/GMS backup & restore, LTE eSIM test mode, Google Wallet)
 * 3. Watch4 One UI 8 Root & Wireless ADB (DirtyFrag/Magisk, Health Platform Dev, Debloat, Shell)
 * 4. Watch Plugin & Firmware (Firmware update, Restart plugin, Open Galaxy Wearable)
 * 5. Wireless ADB-free Watch APK Installer ([WatchApkInstallCard])
 */
@Composable
fun CompanionToolsSection(
    state: AppUiState,
    onAction: (AppUiAction) -> Unit,
    modifier: Modifier = Modifier,
    onInspectCompatPackage: (String) -> Unit = {},
) {
    val config = state.config
    val effective = state.effectiveConfig
    val archiveEnabled = effective.voiceRecorderAutoArchive
    val hasCustomDir = effective.customVoiceRecorderExportDir.isNotEmpty()
    val rootOk = state.isRootGranted
    val canRoot = state.canRunRoot
    val rootHint = if (rootOk) null else "Requires Root"
    val adb = state.watchAdb
    val canWatchLink = state.watchPlugin.connected && !state.watchPlugin.executing && !state.watchPlugin.silentApkUploading
    val canWatchAutomation = canWatchLink || (adb.connected && !adb.busy)
    val adbReady = adb.connected && !adb.busy
    val adbHint = if (adbReady) null else "Connect Watch Wireless ADB first"

    var showExportDirDialog by remember { mutableStateOf(false) }
    var showTransferGuide by remember { mutableStateOf(false) }
    var showWatch4RootGuide by remember { mutableStateOf(false) }
    var showAdbConnectDialog by remember { mutableStateOf(false) }
    var showAdbShellDialog by remember { mutableStateOf(false) }
    var showDebloatPresetsDialog by remember { mutableStateOf(false) }
    var showCustomLauncherDialog by remember { mutableStateOf(false) }
    var showMagiskManagerDialog by remember { mutableStateOf(false) }
    var showWatchHookSuiteDialog by remember { mutableStateOf(false) }
    val magiskModulePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            onAction(AppUiAction.InstallWatchMagiskModule(uri))
        }
    }

    val archiveTitle = when {
        state.isXiaomiRom && !hasCustomDir -> "Auto-Import to Mi Sound Recorder"
        state.isColorOsRom && !hasCustomDir -> "Auto-Archive to ColorOS Recorder"
        else -> "Auto-Archive Watch Recordings"
    }
    val archiveSummary = when {
        state.isXiaomiRom && !hasCustomDir -> "Automatically archive received watch recordings to the phone recorder folder"
        state.isColorOsRom && !hasCustomDir -> "Copy received watch recordings to standard folder and trigger media scan"
        else -> "Copy received watch recordings to target folder and trigger media scan"
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(WearBridgeTokens.SectionGap),
    ) {
        Column {
            SectionHeader(title = "Watch Companion Enhancements")
            Spacer(Modifier.height(WearBridgeTokens.SectionHeaderGap))
            SurfaceCard {
                CompatAwareSwitchPreference(
                    title = "Watch Recorder Boost",
                    summary = "Enable high-speed Wi-Fi transfer and skip recorder update prompts",
                    checked = config.voiceRecorderEnhanceEnabled,
                    hookCompat = state.hookCompat,
                    configSwitchKey = SyncConfig.KEY_VOICE_RECORDER_ENHANCE_ENABLED,
                    onInspectPackage = onInspectCompatPackage,
                    onCheckedChange = { enabled ->
                        onAction(AppUiAction.ToggleVoiceRecorderEnhance(enabled))
                    },
                )
                CardDivider()
                CompatAwareSwitchPreference(
                    title = archiveTitle,
                    summary = archiveSummary,
                    checked = archiveEnabled,
                    hookCompat = state.hookCompat,
                    configSwitchKey = SyncConfig.KEY_VOICE_RECORDER_MI_IMPORT,
                    onInspectPackage = onInspectCompatPackage,
                    onCheckedChange = { enabled ->
                        onAction(AppUiAction.ToggleVoiceRecorderMiImport(enabled))
                    },
                )
                CardDivider()
                BridgeActionRow(
                    title = "Recording Archive Directory",
                    summary = "${state.resolvedVoiceRecorderExportDir}${if (hasCustomDir) " (Custom)" else " (Default)"}",
                    summaryMaxLines = 2,
                    enabled = archiveEnabled,
                    onClick = { showExportDirDialog = true },
                )
                CardDivider()
                CompatAwareSwitchPreference(
                    title = "Watch Remote Camera",
                    summary = "Unlock remote shutter, video, zoom, and live preview in Camera Controller",
                    checked = config.cameraControllerEnabled,
                    hookCompat = state.hookCompat,
                    configSwitchKey = SyncConfig.KEY_CAMERA_CONTROLLER_ENABLED,
                    onInspectPackage = onInspectCompatPackage,
                    onCheckedChange = { enabled ->
                        onAction(AppUiAction.ToggleCameraController(enabled))
                    },
                )
            }
        }

        Column {
            SectionHeader(title = "Watch Transfer, eSIM & Wallet")
            Spacer(Modifier.height(WearBridgeTokens.SectionHeaderGap))
            SurfaceCard {
                BridgeActionRow(
                    title = "Transfer Watch to New Phone",
                    summary = "Wear OS 4+ migration & automated Root Bluedroid/GMS guide",
                    summaryMaxLines = 2,
                    onClick = { showTransferGuide = true },
                )
                CardDivider()
                BridgeActionRow(
                    title = "Backup Watch Pairing (Root)",
                    summary = rootHint ?: "Auto-enables Watch Airplane Mode (ADB/WatchLink) & saves Bluedroid + GMS node.db",
                    summaryMaxLines = 2,
                    enabled = canRoot,
                    onClick = { onAction(AppUiAction.BackupWatchTransferState) },
                )
                CardDivider()
                BridgeActionRow(
                    title = "Restore Watch Pairing (Root)",
                    summary = rootHint ?: "Restores Bluedroid + GMS node.db + BT stack & Wearable data",
                    summaryMaxLines = 2,
                    enabled = canRoot,
                    onClick = { onAction(AppUiAction.RestoreWatchTransferState) },
                )
                CardDivider()
                BridgeActionRow(
                    title = "Enable Wearable eSIM Test Mode (Root)",
                    summary = rootHint ?: "Patches Wearable esim_test flags, turns off Wi-Fi, & opens Wearable",
                    summaryMaxLines = 2,
                    enabled = canRoot,
                    onClick = { onAction(AppUiAction.AutomateEsimSetup(disableWifi = true)) },
                )
                CardDivider()
                BridgeActionRow(
                    title = "Restore Phone Wi-Fi (Root)",
                    summary = rootHint ?: "Re-enables Wi-Fi after standalone LTE eSIM activation",
                    summaryMaxLines = 1,
                    enabled = canRoot,
                    onClick = { onAction(AppUiAction.SetPhoneWifiEnabled(true)) },
                )
                CardDivider()
                BridgeActionRow(
                    title = "Setup Google Wallet & NFC on Watch",
                    summary = if (canWatchAutomation) {
                        "Enables watch NFC & opens Google Wallet / Payment settings"
                    } else {
                        "Connect WatchLink or Wireless ADB first"
                    },
                    summaryMaxLines = 2,
                    enabled = canWatchAutomation,
                    onClick = { onAction(AppUiAction.SetupWatchGoogleWallet) },
                )
            }
        }

        Column {
            SectionHeader(
                title = "Watch4 One UI 8 Root & Wireless ADB",
                subtitle = if (adb.connected) {
                    "${adb.watchModel.ifBlank { adb.endpoint }} · ${adb.firmwareDisplayId.ifBlank { "ADB Ready" }}"
                } else {
                    adb.statusText
                },
            )
            Spacer(Modifier.height(WearBridgeTokens.SectionHeaderGap))
            SurfaceCard {
                BridgeActionRow(
                    title = if (adb.connected) "Reconnect / Pair Watch Wireless ADB" else "Connect Watch Wireless ADB",
                    summary = if (adb.connected) {
                        "Connected: ${adb.endpoint} · CSC ${adb.cscSalesCode.ifBlank { "-" }} · Root: ${if (adb.watchRootActive) "Magisk" else "No"}"
                    } else {
                        "Pair or connect via IP:port (Watch Settings → Developer options → Wireless debugging)"
                    },
                    summaryMaxLines = 2,
                    enabled = !adb.busy,
                    onClick = { showAdbConnectDialog = true },
                )
                CardDivider()
                BridgeActionRow(
                    title = "Discover Watch ADB (mDNS)",
                    summary = if (adb.discoveredEndpoints.isNotEmpty()) {
                        "Found: ${adb.discoveredEndpoints.joinToString(", ")}"
                    } else {
                        "Probe local adb binary & scan Wi-Fi network for watch debugging"
                    },
                    summaryMaxLines = 2,
                    enabled = !adb.busy,
                    onClick = { onAction(AppUiAction.RefreshWatchAdb) },
                )
                CardDivider()
                BridgeActionRow(
                    title = "Check Watch4 Root Readiness (ADB)",
                    summary = adbHint ?: "Inspect model, JZG3 build, bootloader lock & /sdcard/WearBridge/watch_root",
                    summaryMaxLines = 2,
                    enabled = adbReady,
                    onClick = { onAction(AppUiAction.CheckWatch4RootReadiness) },
                )
                CardDivider()
                BridgeActionRow(
                    title = "Patch boot.img On-Watch (ADB, armeabi-v7a)",
                    summary = adbHint ?: "Pushes boot.img + Magisk from watch_root/ & runs BOOTMODE=false boot_patch.sh",
                    summaryMaxLines = 2,
                    enabled = adbReady,
                    onClick = { onAction(AppUiAction.PatchWatchBootOnWatch) },
                )
                CardDivider()
                BridgeActionRow(
                    title = "Run DirtyFrag Root Exploit (ADB)",
                    summary = adbHint ?: "Pushes DirtyFragSetup & dirtyfrag_exploit from watch_root/ & executes on watch",
                    summaryMaxLines = 2,
                    enabled = adbReady,
                    onClick = { onAction(AppUiAction.RunWatchDirtyFragExploit) },
                )
                CardDivider()
                BridgeActionRow(
                    title = "Install Magisk APK on Watch (ADB)",
                    summary = adbHint ?: "Installs Magisk*.apk (+ gw4-adb-keeper.apk) & clears Magisk setup loop",
                    summaryMaxLines = 2,
                    enabled = adbReady,
                    onClick = { onAction(AppUiAction.InstallWatchMagiskApk) },
                )
                CardDivider()
                BridgeActionRow(
                    title = "Install Magisk Module (.zip, ADB)",
                    summary = adbHint ?: "Pushes selected .zip & runs su -c magisk --install-module headlessly",
                    summaryMaxLines = 2,
                    enabled = adbReady,
                    onClick = {
                        magiskModulePicker.launch(
                            arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"),
                        )
                    },
                )
                CardDivider()
                BridgeActionRow(
                    title = "Manage Magisk (Modules & su, ADB)",
                    summary = adbHint ?: if (adb.magiskVersion.isNotBlank()) {
                        "Magisk ${adb.magiskVersion} · ${adb.magiskModules.size} modules · ${adb.magiskSuPolicies.size} su grants"
                    } else {
                        "Toggle Zygisk/DenyList, enable/remove modules & manage su grants from phone"
                    },
                    summaryMaxLines = 2,
                    enabled = adbReady,
                    onClick = {
                        onAction(AppUiAction.RefreshWatchMagiskState)
                        showMagiskManagerDialog = true
                    },
                )
                CardDivider()
                BridgeActionRow(
                    title = "WatchHook LSPosed & Root Suite",
                    summary = "Push watch module, Tap & Pay / Pay button remap, Camera prep, CSC/Bootloader spoof",
                    summaryMaxLines = 2,
                    onClick = { showWatchHookSuiteDialog = true },
                )
                CardDivider()
                BridgeActionRow(
                    title = "Reboot Watch (ADB)",
                    summary = adbHint ?: "Reboot watch after DirtyFrag flash or troubleshooting",
                    summaryMaxLines = 1,
                    enabled = adbReady,
                    onClick = { onAction(AppUiAction.RebootWatchAdb) },
                )
                CardDivider()
                BridgeActionRow(
                    title = "Health Platform Dev Mode & ADB Keeper",
                    summary = if (canWatchAutomation) {
                        "Enables Health Platform dev mode, adb_wifi_enabled & SHM/LibreWrist sensor perms"
                    } else {
                        "Connect WatchLink or Wireless ADB first"
                    },
                    summaryMaxLines = 2,
                    enabled = canWatchAutomation,
                    onClick = { onAction(AppUiAction.SetupWatchDevAndHealthPlatform) },
                )
                CardDivider()
                BridgeActionRow(
                    title = "Disable Stock Watch SHM (for LibreWrist)",
                    summary = if (canWatchAutomation) "Freezes stock watch SHM without uninstalling" else "Connect WatchLink or Wireless ADB first",
                    summaryMaxLines = 1,
                    enabled = canWatchAutomation,
                    onClick = { onAction(AppUiAction.ToggleStockWatchShm(disableForLibreWrist = true)) },
                )
                CardDivider()
                BridgeActionRow(
                    title = "Enable Stock Watch SHM",
                    summary = if (canWatchAutomation) "Restores stock watch SHM package" else "Connect WatchLink or Wireless ADB first",
                    summaryMaxLines = 1,
                    enabled = canWatchAutomation,
                    onClick = { onAction(AppUiAction.ToggleStockWatchShm(disableForLibreWrist = false)) },
                )
                CardDivider()
                BridgeActionRow(
                    title = "UAD / GitHub Watch Debloat Presets",
                    summary = "Batch freeze/restore Telemetry, Bixby, Factory/Knox, Continuity, Fonts & Faces",
                    summaryMaxLines = 2,
                    onClick = { showDebloatPresetsDialog = true },
                )
                CardDivider()
                BridgeActionRow(
                    title = "Custom Watch Home Screen & Launcher",
                    summary = adbHint ?: "Inspect current watch home/RAM, set custom launcher, or dump packages",
                    summaryMaxLines = 2,
                    enabled = adbReady,
                    onClick = { showCustomLauncherDialog = true },
                )
                CardDivider()
                BridgeActionRow(
                    title = "Run Watch Shell Command (ADB)",
                    summary = adbHint ?: "Execute custom shell or su command directly on the watch",
                    summaryMaxLines = 1,
                    enabled = adbReady,
                    onClick = { showAdbShellDialog = true },
                )
                CardDivider()
                BridgeActionRow(
                    title = "Watch4 One UI 8 Root Setup Guide",
                    summary = "Bootloader unlock, Bifrost JZG3, & /sdcard/WearBridge/watch_root/ staging",
                    summaryMaxLines = 2,
                    onClick = { showWatch4RootGuide = true },
                )
                if (adb.discoveredEndpoints.isNotEmpty()) {
                    for (ep in adb.discoveredEndpoints) {
                        CardDivider()
                        BridgeActionRow(
                            title = "Connect Discovered Watch: $ep",
                            summary = "Tap to connect directly to mDNS endpoint",
                            summaryMaxLines = 1,
                            enabled = !adb.busy,
                            onClick = { onAction(AppUiAction.ConnectWatchAdb(endpoint = ep)) },
                        )
                    }
                }
                if (adb.lastOutput.isNotBlank()) {
                    CardDivider()
                    val previewLines = adb.lastOutput.lines().takeLast(12).joinToString("\n")
                    BridgeActionRow(
                        title = "Latest Watch ADB / Root Output (Tap to Copy)",
                        summary = previewLines,
                        summaryMaxLines = 12,
                        onClick = {
                            onAction(AppUiAction.CopyText("Watch ADB Output", adb.lastOutput))
                        },
                    )
                }
            }
        }

        Column {
            SectionHeader(
                title = "Watch Plugin & Firmware",
                subtitle = state.environment.report.pluginVersion?.let { "Plugin $it" },
            )
            Spacer(Modifier.height(WearBridgeTokens.SectionHeaderGap))
            SurfaceCard {
                BridgeActionRow(
                    title = "Check Watch Firmware Update",
                    summary = rootHint,
                    summaryMaxLines = 1,
                    enabled = canRoot,
                    onClick = { onAction(AppUiAction.OpenWatchFirmwareUpdate) },
                )
                CardDivider()
                BridgeActionRow(
                    title = "Restart Watch Plugin",
                    summary = rootHint,
                    summaryMaxLines = 1,
                    enabled = canRoot,
                    onClick = { onAction(AppUiAction.RestartPlugin) },
                )
                CardDivider()
                BridgeActionRow(
                    title = "Open Galaxy Wearable",
                    summary = null,
                    onClick = { onAction(AppUiAction.OpenWearable) },
                )
            }
        }

        Column {
            SectionHeader(title = "ADB-Free Watch App Installer")
            Spacer(Modifier.height(WearBridgeTokens.SectionHeaderGap))
            WatchApkInstallCard(
                state = state,
                onAction = onAction,
            )
        }
    }

    VoiceRecorderExportDirDialog(
        show = showExportDirDialog,
        currentDir = state.resolvedVoiceRecorderExportDir,
        defaultDir = state.defaultVoiceRecorderExportDir,
        hasRomPreset = effective.hasRomRecorderPreset,
        isXiaomiRom = state.isXiaomiRom,
        isColorOsRom = state.isColorOsRom,
        onSave = { nextDir ->
            showExportDirDialog = false
            onAction(AppUiAction.SetVoiceRecorderExportDir(nextDir))
        },
        onDismiss = { showExportDirDialog = false },
    )

    ConfirmDialog(
        show = showTransferGuide,
        title = "Transfer Watch Without Reset",
        summary = "Option A — Built-in Wear OS 4+ Transfer:\n" +
            "1. Watch: Settings → General → Transfer watch to new phone.\n" +
            "2. Sign in to the SAME Google Account on the new phone & open Galaxy Wearable (keep Wearable Feature Unlock on).\n" +
            "3. Never tap Reset/Unpair if an error pops up mid-transfer; restart Watch Plugin if watch faces hang.\n\n" +
            "Option B — Automated Root Bluedroid + GMS Backup/Restore (same phone / ROM change / Wear OS 3):\n" +
            "1. Tap Backup Watch Pairing (Root) — WearBridge automatically puts the watch in Airplane Mode if WatchLink or Wireless ADB is connected, then backs up Bluedroid, bt_conf.bak, GMS Wear DBs (node.db), Android/data, and Samsung BT/Accessory packages.\n" +
            "2. On the new ROM/phone, sign in to the same Google Account first, then tap Restore Watch Pairing (Root).\n" +
            "3. WearBridge clears GMS conflicts, restores pairing + GMS node keys, brings the watch back online if ADB/WatchLink is ready, and restarts the BT stack.",
        confirmText = "Open Wearable",
        onConfirm = {
            showTransferGuide = false
            onAction(AppUiAction.OpenWearable)
        },
        onDismiss = { showTransferGuide = false },
    )

    ConfirmDialog(
        show = showWatch4RootGuide,
        title = "Watch4 One UI 8 Root (DirtyFrag)",
        summary = "1. Watch: Enable Developer options → OEM unlocking, then reboot to boot menu (hold both buttons → press Power 3x) to unlock bootloader.\n" +
            "2. Wait until post-boot load settles, then connect Watch Wireless ADB above.\n" +
            "3. Place files in /sdcard/WearBridge/watch_root/:\n" +
            "   • boot.img (or boot.img.lz4 / AP_*.tar.md5 from JZG3 matching SM-R860/SM-R870/SM-R890/SM-R895F)\n" +
            "   • Magisk 31.1 APK (Magisk*.apk — armeabi-v7a binaries are auto-extracted)\n" +
            "   • oneui8-r860/, oneui8-r870/, oneui8-r890/, or oneui8-r895/ (dirtyfrag_exploit, df_shellcode.bin, dfroot_w4.ko, splicehelper, classes.dex, dfroot_bootstrap)\n" +
            "   • Optional: gw4-adb-keeper.apk\n" +
            "4. Run Check Watch4 Root Readiness → Patch boot.img On-Watch → Run DirtyFrag Root Exploit (~5 min) → Install Magisk APK.",
        confirmText = "Check Readiness",
        onConfirm = {
            showWatch4RootGuide = false
            if (adbReady) onAction(AppUiAction.CheckWatch4RootReadiness)
        },
        onDismiss = { showWatch4RootGuide = false },
    )

    AdbConnectDialog(
        show = showAdbConnectDialog,
        initialEndpoint = adb.endpoint,
        initialPairEndpoint = adb.pairEndpoint,
        initialPairCode = adb.pairCode,
        onDismiss = { showAdbConnectDialog = false },
        onConnect = { ep, pairEp, pairCode ->
            showAdbConnectDialog = false
            onAction(AppUiAction.ConnectWatchAdb(endpoint = ep, pairEndpoint = pairEp, pairCode = pairCode))
        },
    )

    AdbShellDialog(
        show = showAdbShellDialog,
        watchRootActive = adb.watchRootActive,
        onDismiss = { showAdbShellDialog = false },
        onRun = { cmd, asRoot ->
            showAdbShellDialog = false
            onAction(AppUiAction.RunWatchAdbCommand(command = cmd, asRoot = asRoot))
        },
    )

    DebloatPresetsDialog(
        show = showDebloatPresetsDialog,
        canSendWatchLink = canWatchLink,
        adbConnected = adbReady,
        onDismiss = { showDebloatPresetsDialog = false },
        onRunPackageAction = { action, pkg, preferAdb ->
            showDebloatPresetsDialog = false
            if (preferAdb) {
                val cmd = if (action == "enable") "pm enable $pkg" else "pm disable-user --user 0 $pkg"
                onAction(AppUiAction.RunWatchAdbCommand(command = cmd, asRoot = false))
            } else {
                val args = buildString(96) {
                    append('{')
                    PureJson.appendKey(this, "action", first = true)
                    PureJson.appendString(this, action)
                    PureJson.appendKey(this, "pkg", first = false)
                    PureJson.appendString(this, pkg)
                    append('}')
                }
                onAction(AppUiAction.RunWatchPluginCommand(WatchPluginCommand.PACKAGE_MANAGE, args))
            }
        },
        onRunBatchPreset = { presetId, restore, preferAdb ->
            showDebloatPresetsDialog = false
            onAction(AppUiAction.RunWatchDebloatPreset(presetId = presetId, restore = restore, preferAdb = preferAdb))
        },
    )

    CustomHomeLauncherDialog(
        show = showCustomLauncherDialog,
        adbConnected = adbReady,
        onDismiss = { showCustomLauncherDialog = false },
        onInspectHome = {
            showCustomLauncherDialog = false
            onAction(AppUiAction.InspectWatchHomeLauncher)
        },
        onSetHome = { target ->
            showCustomLauncherDialog = false
            onAction(AppUiAction.SetWatchHomeLauncher(target))
        },
        onDumpPackages = {
            showCustomLauncherDialog = false
            onAction(AppUiAction.DumpWatchPackages)
        },
        onOpenHomeSettings = {
            showCustomLauncherDialog = false
            onAction(AppUiAction.RunWatchAdbCommand("am start -a android.settings.HOME_SETTINGS", asRoot = false))
        },
    )

    WatchMagiskManagerDialog(
        show = showMagiskManagerDialog,
        adb = adb,
        onDismiss = { showMagiskManagerDialog = false },
        onAction = onAction,
    )

    WatchRootLspSuiteDialog(
        show = showWatchHookSuiteDialog,
        adbConnected = adbReady,
        watchHook = state.watchHook,
        onDismiss = { showWatchHookSuiteDialog = false },
        onAction = onAction,
    )
}

@Composable
private fun WatchMagiskManagerDialog(
    show: Boolean,
    adb: com.alfred.wearbridge.data.watchlink.WatchAdbState,
    onDismiss: () -> Unit,
    onAction: (AppUiAction) -> Unit,
) {
    if (!show) return
    val colors = WearBridgeTheme.colors
    val type = WearBridgeTheme.typography
    var pkgInput by remember { mutableStateOf("") }
    val busy = adb.busy
    val ready = adb.connected && !busy

    WindowDialog(
        show = true,
        title = "Watch Magisk Manager",
        summary = if (adb.magiskVersion.isNotBlank()) {
            "Magisk ${adb.magiskVersion} (${adb.endpoint})"
        } else {
            "Tap Refresh to read modules & su policies (requires active root)"
        },
        onDismissRequest = onDismiss,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ActionChip(
                    text = if (adb.zygiskEnabled) "Zygisk: ON" else "Zygisk: OFF",
                    prominent = adb.zygiskEnabled,
                    accentColor = if (adb.zygiskEnabled) colors.primary else colors.inkSecondary,
                    enabled = ready,
                    onClick = { onAction(AppUiAction.SetWatchMagiskSetting("zygisk", !adb.zygiskEnabled)) },
                )
                ActionChip(
                    text = if (adb.denylistEnabled) "DenyList: ON" else "DenyList: OFF",
                    prominent = adb.denylistEnabled,
                    accentColor = if (adb.denylistEnabled) colors.primary else colors.inkSecondary,
                    enabled = ready,
                    onClick = { onAction(AppUiAction.SetWatchMagiskSetting("denylist", !adb.denylistEnabled)) },
                )
            }

            Text(
                text = "Modules (${adb.magiskModules.size})",
                style = type.caption,
                color = colors.inkSecondary,
            )
            if (adb.magiskModules.isEmpty()) {
                Text(
                    text = "No modules installed in /data/adb/modules",
                    style = type.monoMeta,
                    color = colors.inkSecondary,
                )
            } else {
                adb.magiskModules.forEach { mod ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = mod.name + if (mod.version.isNotBlank()) " (${mod.version})" else "",
                                style = type.body,
                                color = colors.inkPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "${mod.id} · ${if (mod.pendingRemove) "Remove on reboot" else if (mod.enabled) "Enabled" else "Disabled"}",
                                style = type.monoMeta,
                                color = colors.inkSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        ActionChip(
                            text = if (mod.enabled) "Disable" else "Enable",
                            enabled = ready,
                            onClick = { onAction(AppUiAction.ToggleWatchMagiskModule(mod.id, !mod.enabled)) },
                        )
                        ActionChip(
                            text = if (mod.pendingRemove) "Undo" else "Remove",
                            accentColor = if (mod.pendingRemove) colors.inkSecondary else colors.danger,
                            enabled = ready,
                            onClick = { onAction(AppUiAction.RemoveWatchMagiskModule(mod.id, !mod.pendingRemove)) },
                        )
                    }
                }
            }

            Text(
                text = "Superuser Grants (${adb.magiskSuPolicies.size})",
                style = type.caption,
                color = colors.inkSecondary,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(WearBridgeTokens.CardShape)
                        .background(colors.well)
                        .border(1.dp, colors.controlBorder, WearBridgeTokens.CardShape)
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                ) {
                    if (pkgInput.isEmpty()) {
                        Text(
                            text = "com.package.name",
                            style = type.monoMeta,
                            color = colors.inkSecondary.copy(alpha = 0.6f),
                            maxLines = 1,
                        )
                    }
                    BasicTextField(
                        value = pkgInput,
                        onValueChange = { pkgInput = it },
                        singleLine = true,
                        textStyle = type.monoMeta.copy(color = colors.inkPrimary),
                        cursorBrush = SolidColor(colors.primary),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                ActionChip(
                    text = "Grant su",
                    prominent = true,
                    enabled = ready && pkgInput.trim().isNotEmpty(),
                    onClick = {
                        onAction(AppUiAction.GrantWatchMagiskSuPackage(pkgInput.trim(), grant = true))
                        pkgInput = ""
                    },
                )
            }

            adb.magiskSuPolicies.forEach { pol ->
                val granted = pol.policy == 2
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "${pol.packageName} (${pol.uid})",
                        style = type.monoMeta,
                        color = colors.inkPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    ActionChip(
                        text = if (granted) "Deny" else "Grant",
                        accentColor = if (granted) colors.inkSecondary else colors.primary,
                        enabled = ready,
                        onClick = { onAction(AppUiAction.SetWatchMagiskSuPolicy(pol.uid, if (granted) 1 else 2)) },
                    )
                    ActionChip(
                        text = "Revoke",
                        accentColor = colors.danger,
                        enabled = ready,
                        onClick = { onAction(AppUiAction.SetWatchMagiskSuPolicy(pol.uid, -1)) },
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            ) {
                ActionChip(
                    text = "Close",
                    accentColor = colors.inkSecondary,
                    onClick = onDismiss,
                )
                ActionChip(
                    text = "Refresh",
                    prominent = true,
                    enabled = ready,
                    onClick = { onAction(AppUiAction.RefreshWatchMagiskState) },
                )
            }
        }
    }
}

@Composable
private fun VoiceRecorderExportDirDialog(
    show: Boolean,
    currentDir: String,
    defaultDir: String,
    hasRomPreset: Boolean,
    isXiaomiRom: Boolean,
    isColorOsRom: Boolean,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = WearBridgeTheme.colors
    val type = WearBridgeTheme.typography
    var draft by remember(show, currentDir) { mutableStateOf(currentDir) }
    var focused by remember { mutableStateOf(false) }

    val trimmed = draft.trim()
    val validationError = VoiceRecorderPathPolicy.validateCustomTargetDir(trimmed)
    val canSave = validationError == null && (hasRomPreset || trimmed.isNotEmpty())

    val presets: List<Pair<String, String>> = buildList {
        when {
            isXiaomiRom -> {
                add("Mi Recorder" to MediaBridgeContract.DEFAULT_MI_SOUND_RECORDER_DIR)
                add("Generic" to MediaBridgeContract.DEFAULT_GENERIC_SOUND_RECORDER_DIR)
            }

            isColorOsRom -> {
                add("Standard" to MediaBridgeContract.DEFAULT_COLOROS_SOUND_RECORDER_DIR)
                add("Watch" to MediaBridgeContract.DEFAULT_COLOROS_WATCH_RECORDER_DIR)
                add("Meetings" to "/sdcard/Music/Recordings/Meeting Recordings")
                add("Generic" to MediaBridgeContract.DEFAULT_GENERIC_SOUND_RECORDER_DIR)
            }

            else -> {
                add("Generic" to MediaBridgeContract.DEFAULT_GENERIC_SOUND_RECORDER_DIR)
                add("ColorOS Std" to MediaBridgeContract.DEFAULT_COLOROS_SOUND_RECORDER_DIR)
            }
        }
    }

    WindowDialog(
        show = show,
        title = "Recording Archive Directory",
        summary = "Watch recordings are automatically copied here and scanned by MediaStore (must be under /sdcard/...).",
        onDismissRequest = onDismiss,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(WearBridgeTokens.ChipShape)
                    .background(colors.well)
                    .border(
                        width = if (focused) WearBridgeTokens.SelectedBorder else WearBridgeTokens.HairlineBorder,
                        color = when {
                            validationError != null -> colors.danger
                            focused -> colors.primary
                            else -> colors.controlBorder
                        },
                        shape = WearBridgeTokens.ChipShape,
                    )
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(modifier = Modifier.weight(1f)) {
                    if (draft.isEmpty()) {
                        Text(
                            text = defaultDir,
                            style = type.monoMeta,
                            color = colors.inkTertiary,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    BasicTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        singleLine = true,
                        textStyle = type.monoMeta.copy(color = colors.inkPrimary),
                        cursorBrush = SolidColor(colors.primary),
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { focusState -> focused = focusState.isFocused },
                    )
                }
                if (draft.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(WearBridgeTokens.PillShape)
                            .background(colors.wellPressed)
                            .clickable(
                                role = Role.Button,
                                onClick = { draft = "" },
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = MiuixIcons.Close,
                            contentDescription = "Clear input",
                            modifier = Modifier.size(14.dp),
                            tint = colors.inkSecondary,
                        )
                    }
                }
            }

            if (validationError != null) {
                Text(
                    text = validationError,
                    style = type.caption,
                    color = colors.danger,
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                presets.forEach { (label, path) ->
                    ActionChip(
                        text = label,
                        prominent = trimmed == path,
                        accentColor = if (trimmed == path) colors.primary else colors.inkSecondary,
                        onClick = { draft = path },
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                TextButton(
                    text = "Reset Default",
                    onClick = { onSave(if (hasRomPreset) "" else defaultDir) },
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    text = "Save",
                    enabled = canSave,
                    onClick = {
                        val toPersist = if (hasRomPreset &&
                            (trimmed.isEmpty() || VoiceRecorderPathPolicy.normalizeCustomTargetDir(trimmed) == defaultDir)
                        ) {
                            ""
                        } else {
                            trimmed
                        }
                        onSave(toPersist)
                    },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                )
            }
        }
    }
}
