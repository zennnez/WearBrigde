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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.alfred.wearbridge.core.contract.PackageNames
import com.alfred.wearbridge.core.health.PureJson
import com.alfred.wearbridge.core.watchlink.WatchDebloatCatalog
import com.alfred.wearbridge.core.watchlink.WatchPluginCommand
import com.alfred.wearbridge.presentation.AppUiAction
import com.alfred.wearbridge.presentation.AppUiState
import com.alfred.wearbridge.ui.components.CardDivider
import com.alfred.wearbridge.ui.components.CollapsibleSectionCard
import com.alfred.wearbridge.ui.components.ConfirmDialog
import com.alfred.wearbridge.ui.components.WearBridgeIcons
import com.alfred.wearbridge.ui.theme.WearBridgeTheme
import com.alfred.wearbridge.ui.theme.WearBridgeTokens
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Close
import top.yukonga.miuix.kmp.window.WindowDialog

private val silentApkMimeTypes = arrayOf(
    "application/vnd.android.package-archive",
    "application/octet-stream",
)

private data class PendingCommandConfirm(
    val title: String,
    val summary: String,
    val confirmText: String,
    val command: WatchPluginCommand,
    val args: String = "",
)

/**
 * 4 distinct collapsible accordion groups organizing all 55+ watch-side privileged actions:
 * 1. Health Monitor & Labs Unlock (SHM 7 + SHealth Labs 4)
 * 2. System Protection & App Management (OTA 3 + Native Apps 5 + Data Layer Silent APK & Package Manage 5)
 * 3. Battery & Background Control (Power Audit/Doze 6 + Bg Suppress & Tier Debloat 7)
 * 4. Mode Control & System Tuning (Compact dual-action mode/tweak rows + segmented presets + Diagnostics 4 + CSC 5)
 *
 * Uses a unified tactile button hierarchy ([ToolkitCommandChip] & uniform [CompactSegmentButton])
 * so peer watch-plugin operations never mix arbitrary solid-blue, pale-blue, and borderless-white chips.
 */
@Composable
fun WatchPluginToolkitSections(
    state: AppUiState,
    onAction: (AppUiAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = WearBridgeTheme.colors
    val plugin = state.watchPlugin
    val watchPluginReady = plugin.connected &&
        !plugin.executing &&
        !plugin.silentApkUploading &&
        plugin.securityError == null
    val adbReady = state.watchAdb.connected && !state.watchAdb.busy
    val watchHookReady = (state.watchHook.moduleInstalled || state.watchTelemetry.connectionType.isConnected) &&
        !state.watchHook.busy
    val canSend = watchPluginReady || adbReady || watchHookReady

    var pendingConfirm by remember { mutableStateOf<PendingCommandConfirm?>(null) }
    var showPkgDialog by remember { mutableStateOf(false) }
    var showDpiDialog by remember { mutableStateOf(false) }
    var showPermDialog by remember { mutableStateOf(false) }
    var showGestureDialog by remember { mutableStateOf(false) }
    var showBgSuppressDialog by remember { mutableStateOf(false) }
    var showDebloatPresetsDialog by remember { mutableStateOf(false) }
    var showAdbConnectDialog by remember { mutableStateOf(false) }
    var showAdbShellDialog by remember { mutableStateOf(false) }
    var showCustomLauncherDialog by remember { mutableStateOf(false) }

    val silentApkPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            onAction(AppUiAction.SilentInstallWatchApk(uri = uri, downgrade = true, grantAll = false))
        }
    }

    fun dispatch(command: WatchPluginCommand, args: String = "") {
        onAction(AppUiAction.RunWatchPluginCommand(command, args))
    }

    fun askConfirm(
        title: String,
        summary: String,
        confirmText: String,
        command: WatchPluginCommand,
        args: String = "",
    ) {
        pendingConfirm = PendingCommandConfirm(
            title = title,
            summary = summary,
            confirmText = confirmText,
            command = command,
            args = args,
        )
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(WearBridgeTokens.CardGap),
    ) {
        // =====================================================================
        // Accordion 1: Health Monitor & Labs Unlock (SHM + Watch SHealth Labs + Apnea)
        // =====================================================================
        CollapsibleSectionCard(
            title = "Health Monitor & Labs Unlock",
            subtitle = "ECG, Blood Pressure, Sleep Apnea & Health Labs",
            icon = WearBridgeIcons.HeartPulse,
            iconTint = colors.primary,
            iconContainer = colors.primaryContainer,
            initiallyExpanded = false,
        ) {
            ToolkitSubBlock(
                title = "Samsung Health Monitor (SHM)",
            ) {
                ToolkitCommandChip(
                    text = "SHM Status",
                    enabled = canSend,
                    onClick = { dispatch(WatchPluginCommand.SHM_TOOLKIT, argsObj("action" to "status")) },
                )
                ToolkitCommandChip(
                    text = "Unlock All SHM",
                    enabled = canSend,
                    onClick = {
                        askConfirm(
                            title = "Unlock All SHM Features?",
                            summary = "Unlocks Sleep Apnea, IHRN, BP/ECG, and the age gate in one step, and grants required sensor permissions.",
                            confirmText = "Unlock All",
                            command = WatchPluginCommand.SHM_TOOLKIT,
                            args = argsObj("action" to "unlock_all"),
                        )
                    },
                )
                ToolkitCommandChip(
                    text = "Unlock Sleep Apnea",
                    enabled = canSend,
                    onClick = {
                        askConfirm(
                            title = "Unlock Sleep Apnea?",
                            summary = "Writes VERSION_1_AND_2 using the native SHM key on the watch and grants SpO2/sensor permissions.",
                            confirmText = "Unlock",
                            command = WatchPluginCommand.UNLOCK_SLEEP_APNEA,
                        )
                    },
                )
                ToolkitCommandChip(
                    text = "Unlock IHRN",
                    enabled = canSend,
                    onClick = {
                        askConfirm(
                            title = "Unlock IHRN Irregular Rhythm?",
                            summary = "Writes the IHRN enablement flag on the watch and grants background sensor permissions.",
                            confirmText = "Unlock IHRN",
                            command = WatchPluginCommand.SHM_TOOLKIT,
                            args = argsObj("action" to "unlock_ihrn"),
                        )
                    },
                )
                ToolkitCommandChip(
                    text = "Unlock BP / ECG",
                    enabled = canSend,
                    onClick = {
                        askConfirm(
                            title = "Unlock Watch BP / ECG?",
                            summary = "Writes watch-side BP and ECG availability and consent flags, and grants sensor permissions.",
                            confirmText = "Unlock",
                            command = WatchPluginCommand.SHM_TOOLKIT,
                            args = argsObj("action" to "unlock_bp_ecg"),
                        )
                    },
                )
                ToolkitCommandChip(
                    text = "Renew BP Calibration",
                    enabled = canSend,
                    onClick = {
                        askConfirm(
                            title = "Renew 28-Day BP Calibration?",
                            summary = "Refreshes the watch's last BP calibration timestamp to now (requires an initial cuff calibration).",
                            confirmText = "Renew Now",
                            command = WatchPluginCommand.SHM_TOOLKIT,
                            args = argsObj("action" to "renew_bp_cal"),
                        )
                    },
                )
                ToolkitCommandChip(
                    text = "Bypass Age 22 Gate",
                    enabled = canSend,
                    onClick = {
                        askConfirm(
                            title = "Bypass Watch Age 22 Gate?",
                            summary = "Writes an eligible birth year into the watch SHM profile to pass age verification.",
                            confirmText = "Bypass Gate",
                            command = WatchPluginCommand.SHM_TOOLKIT,
                            args = argsObj("action" to "bypass_age"),
                        )
                    },
                )
            }

            CardDivider()

            ToolkitSubBlock(
                title = "Watch Samsung Health Labs",
                subtitle = "Antioxidant · Vascular Load · Sleep Skin Temp",
            ) {
                ToolkitCommandChip(
                    text = "Check Config",
                    enabled = canSend,
                    onClick = { dispatch(WatchPluginCommand.SHEALTH_LABS, argsObj("action" to "status")) },
                )
                ToolkitCommandChip(
                    text = "Unlock Labs",
                    enabled = canSend,
                    onClick = {
                        askConfirm(
                            title = "Unlock Watch Samsung Health Labs?",
                            summary = "Backs up current config and enables Antioxidant Index, Vascular Load, and Sleep/Cycle Skin Temp (requires hardware support).",
                            confirmText = "Unlock",
                            command = WatchPluginCommand.SHEALTH_LABS,
                            args = argsObj("action" to "unlock_labs"),
                        )
                    },
                )
                ToolkitCommandChip(
                    text = "Unlock (with BP Trend)",
                    enabled = canSend,
                    onClick = {
                        askConfirm(
                            title = "Unlock with BP Trend?",
                            summary = "Note: \"BP Trend\" and \"Vascular Load\" are mutually exclusive in Samsung Health. Choose as needed.",
                            confirmText = "Continue",
                            command = WatchPluginCommand.SHEALTH_LABS,
                            args = argsObj("action" to "unlock_labs", "includeBpTrend" to true),
                        )
                    },
                )
                ToolkitCommandChip(
                    text = "Restore Default",
                    enabled = canSend,
                    onClick = { dispatch(WatchPluginCommand.SHEALTH_LABS, argsObj("action" to "restore_labs")) },
                )
            }
        }

        // =====================================================================
        // Accordion 2: System Protection & App Management (OTA + Native Apps + Data Layer APK/Pkg)
        // =====================================================================
        CollapsibleSectionCard(
            title = "System Protection & App Management",
            subtitle = "OTA Guard, Pre-installed Apps & Silent APK Install",
            icon = WearBridgeIcons.PackageInstall,
            iconTint = colors.primary,
            iconContainer = colors.primaryContainer,
            initiallyExpanded = false,
        ) {
            ToolkitSubBlock(
                title = "OTA Update Guard",
            ) {
                ToolkitCommandChip(
                    text = "Check Status",
                    enabled = canSend,
                    onClick = { dispatch(WatchPluginCommand.FOTA_GUARD, argsObj("action" to "status")) },
                )
                ToolkitCommandChip(
                    text = "Freeze OTA",
                    enabled = canSend,
                    onClick = {
                        askConfirm(
                            title = "Freeze Watch OTA Updates?",
                            summary = "Freezes wssyncmldm, SOAgent, and FOTA wizard components. Persists across reboots and can be restored anytime.",
                            confirmText = "Freeze Now",
                            command = WatchPluginCommand.FOTA_GUARD,
                            args = argsObj("action" to "freeze"),
                        )
                    },
                )
                ToolkitCommandChip(
                    text = "Restore OTA",
                    enabled = canSend,
                    onClick = { dispatch(WatchPluginCommand.FOTA_GUARD, argsObj("action" to "restore")) },
                )
            }

            CardDivider()

            ToolkitSubBlock(
                title = "Unlock Hidden Native Apps",
            ) {
                ToolkitCommandChip(
                    text = "Check Status",
                    enabled = canSend,
                    onClick = { dispatch(WatchPluginCommand.NATIVE_APPS, argsObj("action" to "status")) },
                )
                ToolkitCommandChip(
                    text = "Enable All",
                    enabled = canSend,
                    onClick = { dispatch(WatchPluginCommand.NATIVE_APPS, argsObj("action" to "enable_all")) },
                )
                ToolkitCommandChip(
                    text = "Camera Controller",
                    enabled = canSend,
                    onClick = {
                        dispatch(
                            WatchPluginCommand.NATIVE_APPS,
                            argsObj("action" to "enable", "pkg" to "com.samsung.android.watch.cameracontroller"),
                        )
                    },
                )
                ToolkitCommandChip(
                    text = "Portrait Watch Face",
                    enabled = canSend,
                    onClick = {
                        dispatch(
                            WatchPluginCommand.NATIVE_APPS,
                            argsObj("action" to "enable", "pkg" to "com.samsung.android.watch.watchface.portrait"),
                        )
                    },
                )
                ToolkitCommandChip(
                    text = "Reminder",
                    enabled = canSend,
                    onClick = {
                        dispatch(
                            WatchPluginCommand.NATIVE_APPS,
                            argsObj("action" to "enable", "pkg" to "com.samsung.android.app.sreminder"),
                        )
                    },
                )
            }

            CardDivider()

            ToolkitSubBlock(
                title = "Data Layer Silent Install & Debloat",
                subtitle = "Supports downgrade/overwrite (independent of Samsung Plugin)",
            ) {
                ToolkitCommandChip(
                    text = if (plugin.silentApkUploading) {
                        val pct = plugin.silentApkUploadProgress?.let { "${(it * 100).toInt()}%" } ?: "…"
                        "Sending $pct"
                    } else {
                        "Silent Install APK"
                    },
                    enabled = canSend,
                    onClick = { silentApkPicker.launch(silentApkMimeTypes) },
                )
                ToolkitCommandChip(
                    text = "App List",
                    enabled = canSend,
                    onClick = { dispatch(WatchPluginCommand.PACKAGE_MANAGE, argsObj("action" to "list")) },
                )
                ToolkitCommandChip(
                    text = "Safe Debloat",
                    enabled = canSend,
                    onClick = {
                        askConfirm(
                            title = "Run Safe Debloat?",
                            summary = "Freezes diagnostic telemetry (DiagMon/DQAgent), self-test tools, and Bixby voice wake-up to save battery. Restorable anytime.",
                            confirmText = "Debloat",
                            command = WatchPluginCommand.PACKAGE_MANAGE,
                            args = argsObj("action" to "debloat_safe"),
                        )
                    },
                )
                ToolkitCommandChip(
                    text = "Restore Debloated",
                    enabled = canSend,
                    onClick = { dispatch(WatchPluginCommand.PACKAGE_MANAGE, argsObj("action" to "restore_safe")) },
                )
                ToolkitCommandChip(
                    text = "Manage Package",
                    enabled = canSend,
                    onClick = { showPkgDialog = true },
                )
                ToolkitCommandChip(
                    text = "UAD / GitHub Presets",
                    enabled = true,
                    onClick = { showDebloatPresetsDialog = true },
                )
            }
        }

        // =====================================================================
        // Accordion 3: Battery & Background Control (Power Optimize)
        // =====================================================================
        CollapsibleSectionCard(
            title = "Battery & Background Control",
            subtitle = "Power Audit, Deep Doze Tuning & Background Suppression",
            icon = WearBridgeIcons.BatteryBolt,
            iconTint = colors.primary,
            iconContainer = colors.primaryContainer,
            initiallyExpanded = false,
        ) {
            ToolkitSubBlock(
                title = "Power Audit & One-Tap Saver",
                subtitle = "Health and sensor components are automatically exempted",
            ) {
                ToolkitCommandChip(
                    text = "Power Audit",
                    enabled = canSend,
                    onClick = { dispatch(WatchPluginCommand.POWER_OPTIMIZE, argsObj("action" to "audit")) },
                )
                ToolkitCommandChip(
                    text = "Safe Power Saver",
                    enabled = canSend,
                    onClick = {
                        askConfirm(
                            title = "Apply Safe Power Saver?",
                            summary = "Disables always-on Wi-Fi/BLE scanning and auto-timezone, enables 15s cached app freezer, freezes L1 telemetry, and gently curbs redundant cross-device background work (persists across reboots, reversible).",
                            confirmText = "Apply",
                            command = WatchPluginCommand.POWER_OPTIMIZE,
                            args = argsObj("action" to "apply_safe"),
                        )
                    },
                )
                ToolkitCommandChip(
                    text = "Deep Saver + Doze",
                    enabled = canSend,
                    onClick = {
                        askConfirm(
                            title = "Apply Deep Power Saver & Doze Tuning?",
                            summary = "Builds on Safe Power Saver: extends overnight Deep Doze maintenance interval from 28m to 1–3h (health & sensor apps exempted), freezes Bixby Voice, and trims non-core system allowlists. Fully reversible.",
                            confirmText = "Optimize",
                            command = WatchPluginCommand.POWER_OPTIMIZE,
                            args = argsObj("action" to "apply_deep", "includeBixby" to true),
                        )
                    },
                )
                ToolkitCommandChip(
                    text = "Tune Doze/Freezer",
                    enabled = canSend,
                    onClick = {
                        dispatch(
                            WatchPluginCommand.POWER_OPTIMIZE,
                            argsObj("action" to "tune_doze", "mode" to "optimize"),
                        )
                    },
                )
                ToolkitCommandChip(
                    text = "Reset Doze/Scan",
                    enabled = canSend,
                    onClick = {
                        dispatch(
                            WatchPluginCommand.POWER_OPTIMIZE,
                            argsObj("action" to "tune_doze", "mode" to "reset"),
                        )
                    },
                )
                ToolkitCommandChip(
                    text = "Restore All",
                    enabled = canSend,
                    onClick = {
                        askConfirm(
                            title = "Restore All Power & Background Changes?",
                            summary = "Restores all debloated tiers, lifts preset and per-app background restrictions, and resets Doze, radio scans, and system allowlists.",
                            confirmText = "Restore All",
                            command = WatchPluginCommand.POWER_OPTIMIZE,
                            args = argsObj("action" to "restore_all"),
                        )
                    },
                )
            }

            CardDivider()

            ToolkitSubBlock(
                title = "Background Suppression & Tiered Debloat",
            ) {
                ToolkitCommandChip(
                    text = "Suppress 3rd-Party Bg",
                    enabled = canSend,
                    onClick = {
                        askConfirm(
                            title = "Batch Suppress Non-Core Background Apps?",
                            summary = "Sets non-core 3rd-party apps to restricted standby bucket and blocks background wakeups/WakeLocks. Automatically skips Samsung Health, SHM, Health Services, fall detection, sensor-privileged apps, alarms, pay, and WearBridge.",
                            confirmText = "Suppress",
                            command = WatchPluginCommand.POWER_OPTIMIZE,
                            args = argsObj("action" to "suppress_third_party"),
                        )
                    },
                )
                ToolkitCommandChip(
                    text = "Per-App Suppress / Lift",
                    enabled = canSend,
                    onClick = { showBgSuppressDialog = true },
                )
                ToolkitCommandChip(
                    text = "Freeze L1 Telemetry/Ads",
                    enabled = canSend,
                    onClick = {
                        askConfirm(
                            title = "Freeze L1 Telemetry & Ad Components?",
                            summary = "Freezes DiagMon, DQAgent, SelfDiagnostics, Runestone profiling, and Android ad/federated-learning packages.",
                            confirmText = "Freeze",
                            command = WatchPluginCommand.POWER_OPTIMIZE,
                            args = argsObj("action" to "debloat_tier", "tier" to "l1", "mode" to "freeze"),
                        )
                    },
                )
                ToolkitCommandChip(
                    text = "Freeze Bixby Voice",
                    enabled = canSend,
                    onClick = {
                        askConfirm(
                            title = "Freeze Bixby Voice Suite?",
                            summary = "Freezes Bixby core, voice wake-up, and assistant services, clearing wrist-raise bindings and freeing ~110 MB RAM.",
                            confirmText = "Freeze",
                            command = WatchPluginCommand.POWER_OPTIMIZE,
                            args = argsObj("action" to "debloat_tier", "tier" to "bixby", "mode" to "freeze"),
                        )
                    },
                )
                ToolkitCommandChip(
                    text = "Freeze L2 Continuity",
                    enabled = canSend,
                    onClick = {
                        askConfirm(
                            title = "Freeze L2 Cross-Device Continuity?",
                            summary = "Freezes MCFDS, MDEC, SCloud, SmartThings, Buds controller, and glasses extensions unused on non-Samsung phones. Reversible anytime.",
                            confirmText = "Freeze",
                            command = WatchPluginCommand.POWER_OPTIMIZE,
                            args = argsObj("action" to "debloat_tier", "tier" to "l2", "mode" to "freeze"),
                        )
                    },
                )
                ToolkitCommandChip(
                    text = "Freeze SMT TTS",
                    enabled = canSend,
                    onClick = {
                        askConfirm(
                            title = "Freeze Samsung TTS (SMT)?",
                            summary = "Safe to freeze if you don't use watch voice readout, freeing ~160 MB resident RAM. Reversible anytime.",
                            confirmText = "Freeze",
                            command = WatchPluginCommand.POWER_OPTIMIZE,
                            args = argsObj("action" to "debloat_tier", "tier" to "tts", "mode" to "freeze"),
                        )
                    },
                )
                ToolkitCommandChip(
                    text = "Restore Tiers",
                    enabled = canSend,
                    onClick = {
                        dispatch(
                            WatchPluginCommand.POWER_OPTIMIZE,
                            argsObj("action" to "debloat_tier", "tier" to "all", "mode" to "restore"),
                        )
                    },
                )
            }
        }

        // =====================================================================
        // Accordion 4: Mode Control, System Tweaks & CSC Spoof (Modes + Tweaks + Diag + CSC)
        // =====================================================================
        CollapsibleSectionCard(
            title = "Mode Control & System Tuning",
            subtitle = "Mode Toggles, Display Tweaks, Diagnostics & CSC Spoof",
            icon = WearBridgeIcons.WatchTerminal,
            iconTint = colors.primary,
            iconContainer = colors.primaryContainer,
            initiallyExpanded = false,
        ) {
            // Sub-block A: Watch Mode Direct Control with compact dual-action rows
            ToolkitStructuredBlock(
                title = "Watch Mode Control",
                headerAction = {
                    ToolkitCommandChip(
                        text = "Read Modes",
                        enabled = canSend,
                        onClick = { dispatch(WatchPluginCommand.MODE_CONTROL, argsObj("action" to "status")) },
                    )
                },
            ) {
                DualCommandControlRow(
                    title = "Bedtime Mode",
                    enabled = canSend,
                    onEnable = { dispatch(WatchPluginCommand.MODE_CONTROL, argsObj("action" to "bedtime", "value" to "on")) },
                    onDisable = { dispatch(WatchPluginCommand.MODE_CONTROL, argsObj("action" to "bedtime", "value" to "off")) },
                )
                DualCommandControlRow(
                    title = "Theater Mode",
                    enabled = canSend,
                    onEnable = { dispatch(WatchPluginCommand.MODE_CONTROL, argsObj("action" to "theater", "value" to "on")) },
                    onDisable = { dispatch(WatchPluginCommand.MODE_CONTROL, argsObj("action" to "theater", "value" to "off")) },
                )
                DualCommandControlRow(
                    title = "Do Not Disturb",
                    enabled = canSend,
                    onEnable = { dispatch(WatchPluginCommand.MODE_CONTROL, argsObj("action" to "dnd", "value" to "priority")) },
                    onDisable = { dispatch(WatchPluginCommand.MODE_CONTROL, argsObj("action" to "dnd", "value" to "off")) },
                )
                DualCommandControlRow(
                    title = "Power Saving",
                    enabled = canSend,
                    onEnable = { dispatch(WatchPluginCommand.MODE_CONTROL, argsObj("action" to "battery_saver", "value" to "on")) },
                    onDisable = { dispatch(WatchPluginCommand.MODE_CONTROL, argsObj("action" to "battery_saver", "value" to "off")) },
                )
                DualCommandControlRow(
                    title = "Water Lock",
                    enabled = canSend,
                    onEnable = { dispatch(WatchPluginCommand.MODE_CONTROL, argsObj("action" to "water_lock", "value" to "on")) },
                    onDisable = { dispatch(WatchPluginCommand.MODE_CONTROL, argsObj("action" to "water_lock", "value" to "off")) },
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "Airplane Mode",
                        modifier = Modifier.weight(1f),
                        style = WearBridgeTheme.typography.label.copy(fontWeight = FontWeight.Medium),
                        color = colors.inkPrimary,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                    ToolkitCommandChip(
                        text = "Enable Airplane",
                        enabled = canSend,
                        caution = true,
                        onClick = {
                            askConfirm(
                                title = "Enable Watch Airplane Mode?",
                                summary = "Immediately disconnects Bluetooth and Wi-Fi. You will need to turn it off manually on the watch.",
                                confirmText = "Enable",
                                command = WatchPluginCommand.MODE_CONTROL,
                                args = argsObj("action" to "airplane", "value" to "on"),
                            )
                        },
                    )
                }
            }

            CardDivider()

            // Sub-block B: System Tweaks with segmented presets + dual-action rows + custom dialogs
            ToolkitStructuredBlock(
                title = "System Parameter Tuning",
                headerAction = {
                    ToolkitCommandChip(
                        text = "Read Tweaks",
                        enabled = canSend,
                        onClick = { dispatch(WatchPluginCommand.SYSTEM_TWEAKS, argsObj("action" to "status")) },
                    )
                },
            ) {
                PresetActionRow(
                    title = "Animation Scale",
                    enabled = canSend,
                    options = listOf(
                        "0x" to { dispatch(WatchPluginCommand.SYSTEM_TWEAKS, argsObj("action" to "anim", "scale" to "0")) },
                        "0.5x" to { dispatch(WatchPluginCommand.SYSTEM_TWEAKS, argsObj("action" to "anim", "scale" to "0.5")) },
                        "1.0x" to { dispatch(WatchPluginCommand.SYSTEM_TWEAKS, argsObj("action" to "anim", "scale" to "1.0")) },
                    ),
                )
                PresetActionRow(
                    title = "Screen Timeout",
                    enabled = canSend,
                    options = listOf(
                        "15s" to { dispatch(WatchPluginCommand.SYSTEM_TWEAKS, argsObj("action" to "timeout", "ms" to 15_000)) },
                        "2m" to { dispatch(WatchPluginCommand.SYSTEM_TWEAKS, argsObj("action" to "timeout", "ms" to 120_000)) },
                        "5m" to { dispatch(WatchPluginCommand.SYSTEM_TWEAKS, argsObj("action" to "timeout", "ms" to 300_000)) },
                    ),
                )
                PresetActionRow(
                    title = "Font Scale",
                    enabled = canSend,
                    options = listOf(
                        "0.85x" to { dispatch(WatchPluginCommand.SYSTEM_TWEAKS, argsObj("action" to "font", "scale" to "0.85")) },
                        "1.0x" to { dispatch(WatchPluginCommand.SYSTEM_TWEAKS, argsObj("action" to "font", "scale" to "1.0")) },
                        "1.15x" to { dispatch(WatchPluginCommand.SYSTEM_TWEAKS, argsObj("action" to "font", "scale" to "1.15")) },
                        "1.3x" to { dispatch(WatchPluginCommand.SYSTEM_TWEAKS, argsObj("action" to "font", "scale" to "1.3")) },
                    ),
                )
                PresetActionRow(
                    title = "Auto-Resume Apps",
                    enabled = canSend,
                    options = listOf(
                        "15m" to { dispatch(WatchPluginCommand.SYSTEM_TWEAKS, argsObj("action" to "auto_resume", "ms" to 900_000L)) },
                        "2h" to { dispatch(WatchPluginCommand.SYSTEM_TWEAKS, argsObj("action" to "auto_resume", "ms" to 7_200_000L)) },
                        "Never" to { dispatch(WatchPluginCommand.SYSTEM_TWEAKS, argsObj("action" to "auto_resume", "ms" to 2_147_483_647L)) },
                    ),
                )
                DualCommandControlRow(
                    title = "Raise Wrist to Wake",
                    enabled = canSend,
                    onEnable = { dispatch(WatchPluginCommand.SYSTEM_TWEAKS, argsObj("action" to "tilt_wake", "enabled" to true)) },
                    onDisable = { dispatch(WatchPluginCommand.SYSTEM_TWEAKS, argsObj("action" to "tilt_wake", "enabled" to false)) },
                )
                DualCommandControlRow(
                    title = "Touch Screen to Wake",
                    enabled = canSend,
                    onEnable = { dispatch(WatchPluginCommand.SYSTEM_TWEAKS, argsObj("action" to "touch_wake", "enabled" to true)) },
                    onDisable = { dispatch(WatchPluginCommand.SYSTEM_TWEAKS, argsObj("action" to "touch_wake", "enabled" to false)) },
                )
                DualCommandControlRow(
                    title = "Turn Bezel to Wake",
                    enabled = canSend,
                    onEnable = { dispatch(WatchPluginCommand.SYSTEM_TWEAKS, argsObj("action" to "bezel_wake", "enabled" to true)) },
                    onDisable = { dispatch(WatchPluginCommand.SYSTEM_TWEAKS, argsObj("action" to "bezel_wake", "enabled" to false)) },
                )
                DualCommandControlRow(
                    title = "Touch Sensitivity (Glove)",
                    enabled = canSend,
                    onEnable = { dispatch(WatchPluginCommand.SYSTEM_TWEAKS, argsObj("action" to "touch_sensitivity", "enabled" to true)) },
                    onDisable = { dispatch(WatchPluginCommand.SYSTEM_TWEAKS, argsObj("action" to "touch_sensitivity", "enabled" to false)) },
                )
                DualCommandControlRow(
                    title = "Stay Awake While Charging",
                    enabled = canSend,
                    onEnable = { dispatch(WatchPluginCommand.SYSTEM_TWEAKS, argsObj("action" to "stay_awake", "enabled" to true)) },
                    onDisable = { dispatch(WatchPluginCommand.SYSTEM_TWEAKS, argsObj("action" to "stay_awake", "enabled" to false)) },
                )
                DualCommandControlRow(
                    title = "Wireless ADB",
                    enabled = canSend,
                    onEnable = { dispatch(WatchPluginCommand.SYSTEM_TWEAKS, argsObj("action" to "adb", "enabled" to true)) },
                    onDisable = { dispatch(WatchPluginCommand.SYSTEM_TWEAKS, argsObj("action" to "adb", "enabled" to false)) },
                )
                DualCommandControlRow(
                    title = "Mute Off-Wrist",
                    enabled = canSend,
                    onEnable = { dispatch(WatchPluginCommand.SYSTEM_TWEAKS, argsObj("action" to "wrist", "muteOffBody" to true)) },
                    onDisable = { dispatch(WatchPluginCommand.SYSTEM_TWEAKS, argsObj("action" to "wrist", "muteOffBody" to false)) },
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(WearBridgeTokens.ChipSpacing),
                    verticalArrangement = Arrangement.spacedBy(WearBridgeTokens.ChipSpacing),
                ) {
                    ToolkitCommandChip(
                        text = "Adjust DPI",
                        enabled = canSend,
                        onClick = { showDpiDialog = true },
                    )
                    ToolkitCommandChip(
                        text = "Assistant / Gesture",
                        enabled = canSend,
                        onClick = { showGestureDialog = true },
                    )
                }
            }

            CardDivider()

            // Sub-block C: Diagnostics & Permission Grant
            ToolkitSubBlock(
                title = "PC-Free Diagnostics & Permissions",
            ) {
                ToolkitCommandChip(
                    text = "System Snapshot",
                    enabled = canSend,
                    onClick = { dispatch(WatchPluginCommand.DIAGNOSTICS, argsObj("action" to "snapshot")) },
                )
                ToolkitCommandChip(
                    text = "Capture Logcat (150)",
                    enabled = canSend,
                    onClick = { dispatch(WatchPluginCommand.DIAGNOSTICS, argsObj("action" to "logcat", "lines" to 150)) },
                )
                ToolkitCommandChip(
                    text = "SHealth Prefs List",
                    enabled = canSend,
                    onClick = {
                        dispatch(
                            WatchPluginCommand.DIAGNOSTICS,
                            argsObj("action" to "prefs_list", "pkg" to "com.samsung.android.wear.shealth"),
                        )
                    },
                )
                ToolkitCommandChip(
                    text = "Grant Perm / Listener",
                    enabled = canSend,
                    onClick = { showPermDialog = true },
                )
            }

            CardDivider()

            // Sub-block D: Runtime CSC Spoof (Experimental)
            ToolkitSubBlock(
                title = "Runtime CSC Region Spoof (Experimental)",
                subtitle = "In-memory only; resets automatically on watch reboot",
            ) {
                ToolkitCommandChip(
                    text = "Check CSC",
                    enabled = canSend,
                    onClick = { dispatch(WatchPluginCommand.CSC_SPOOF, argsObj("action" to "status")) },
                )
                ToolkitCommandChip(
                    text = "Singapore XSP/SG",
                    enabled = canSend,
                    onClick = {
                        askConfirm(
                            title = "Spoof CSC to Singapore (XSP/SG)?",
                            summary = "Overrides ro.csc sales and country codes in memory and restarts watch Health. Resets automatically on watch reboot.",
                            confirmText = "Spoof Now",
                            command = WatchPluginCommand.CSC_SPOOF,
                            args = argsObj("action" to "spoof", "salesCode" to "XSP", "countryIso" to "SG"),
                        )
                    },
                )
                ToolkitCommandChip(
                    text = "US XAA/US",
                    enabled = canSend,
                    onClick = {
                        askConfirm(
                            title = "Spoof CSC to US (XAA/US)?",
                            summary = "Overrides ro.csc sales and country codes in memory. Resets automatically on watch reboot.",
                            confirmText = "Spoof Now",
                            command = WatchPluginCommand.CSC_SPOOF,
                            args = argsObj("action" to "spoof", "salesCode" to "XAA", "countryIso" to "US"),
                        )
                    },
                )
                ToolkitCommandChip(
                    text = "Korea KOO/KR",
                    enabled = canSend,
                    onClick = {
                        askConfirm(
                            title = "Spoof CSC to Korea (KOO/KR)?",
                            summary = "Overrides ro.csc sales and country codes in memory. Resets automatically on watch reboot.",
                            confirmText = "Spoof Now",
                            command = WatchPluginCommand.CSC_SPOOF,
                            args = argsObj("action" to "spoof", "salesCode" to "KOO", "countryIso" to "KR"),
                        )
                    },
                )
                ToolkitCommandChip(
                    text = "Restore Stock CSC",
                    enabled = canSend,
                    onClick = { dispatch(WatchPluginCommand.CSC_SPOOF, argsObj("action" to "restore")) },
                )
            }
        }

        // =====================================================================
        // Accordion 5: Wireless ADB & Watch Automation (Direct Watch Commands)
        // =====================================================================
        val adb = state.watchAdb
        val canWatchAutomation = canSend || adbReady
        CollapsibleSectionCard(
            title = "Wireless ADB & Watch Automation",
            subtitle = if (adb.connected) {
                "Connected: ${adb.watchModel.ifBlank { adb.endpoint }} · ${adb.firmwareDisplayId}"
            } else {
                "Run Watch4/LibreWrist/Wallet/Debloat commands over Wi-Fi ADB or WatchLink"
            },
            icon = WearBridgeIcons.WatchTerminal,
            iconTint = colors.primary,
            iconContainer = colors.primaryContainer,
            initiallyExpanded = false,
        ) {
            ToolkitSubBlock(
                title = "Wireless ADB Connection",
                subtitle = adb.statusText,
            ) {
                ToolkitCommandChip(
                    text = "Discover / Refresh",
                    enabled = !adb.busy,
                    onClick = { onAction(AppUiAction.RefreshWatchAdb) },
                )
                ToolkitCommandChip(
                    text = if (adb.connected) "Reconnect ADB" else "Pair / Connect IP",
                    enabled = !adb.busy,
                    onClick = { showAdbConnectDialog = true },
                )
                for (ep in adb.discoveredEndpoints) {
                    ToolkitCommandChip(
                        text = "Connect $ep",
                        enabled = !adb.busy,
                        onClick = { onAction(AppUiAction.ConnectWatchAdb(endpoint = ep)) },
                    )
                }
            }

            if (adb.connected) {
                Text(
                    text = "Model: ${adb.watchModel.ifBlank { "-" }} · Build: ${adb.firmwareDisplayId.ifBlank { "-" }} · CSC: ${adb.cscSalesCode.ifBlank { "-" }} · Root: ${if (adb.watchRootActive) "Magisk Active" else "No"}",
                    style = WearBridgeTheme.typography.monoMeta,
                    color = colors.inkSecondary,
                )
            }

            CardDivider()

            ToolkitSubBlock(
                title = "Automated Watch Provisioning (WatchLink or ADB)",
                subtitle = "Automates Health Platform Dev Mode, ADB Keeper, Google Wallet & LibreWrist SHM",
            ) {
                ToolkitCommandChip(
                    text = "Health Platform Dev + ADB Keeper",
                    enabled = canWatchAutomation,
                    onClick = { onAction(AppUiAction.SetupWatchDevAndHealthPlatform) },
                )
                ToolkitCommandChip(
                    text = "Setup Google Wallet + NFC",
                    enabled = canWatchAutomation,
                    onClick = { onAction(AppUiAction.SetupWatchGoogleWallet) },
                )
                ToolkitCommandChip(
                    text = "Disable Stock Watch SHM",
                    enabled = canWatchAutomation,
                    onClick = { onAction(AppUiAction.ToggleStockWatchShm(disableForLibreWrist = true)) },
                )
                ToolkitCommandChip(
                    text = "Enable Stock Watch SHM",
                    enabled = canWatchAutomation,
                    onClick = { onAction(AppUiAction.ToggleStockWatchShm(disableForLibreWrist = false)) },
                )
                ToolkitCommandChip(
                    text = "Run Watch Shell Command",
                    enabled = canWatchAutomation,
                    onClick = { showAdbShellDialog = true },
                )
                ToolkitCommandChip(
                    text = "Check Watch4 Root",
                    enabled = adb.connected && !adb.busy,
                    onClick = { onAction(AppUiAction.CheckWatch4RootReadiness) },
                )
                ToolkitCommandChip(
                    text = "Patch boot.img (Watch)",
                    enabled = adb.connected && !adb.busy,
                    onClick = { onAction(AppUiAction.PatchWatchBootOnWatch) },
                )
                ToolkitCommandChip(
                    text = "Run DirtyFrag Exploit",
                    enabled = adb.connected && !adb.busy,
                    onClick = { onAction(AppUiAction.RunWatchDirtyFragExploit) },
                )
                ToolkitCommandChip(
                    text = "Install Magisk APK",
                    enabled = adb.connected && !adb.busy,
                    onClick = { onAction(AppUiAction.InstallWatchMagiskApk) },
                )
                ToolkitCommandChip(
                    text = "Custom Home Launcher",
                    enabled = canWatchAutomation,
                    onClick = { showCustomLauncherDialog = true },
                )
                ToolkitCommandChip(
                    text = "Reboot Watch",
                    enabled = canWatchAutomation,
                    onClick = { onAction(AppUiAction.RebootWatchAdb) },
                )
            }

            if (adb.lastOutput.isNotBlank()) {
                Text(
                    text = adb.lastOutput.lines().takeLast(6).joinToString("\n"),
                    style = WearBridgeTheme.typography.monoMeta,
                    color = colors.inkSecondary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(WearBridgeTokens.ChipShape)
                        .background(colors.well)
                        .padding(10.dp),
                )
            }
        }
    }

    // Confirm Dialog for sensitive actions
    val activeConfirm = pendingConfirm
    ConfirmDialog(
        show = activeConfirm != null,
        title = activeConfirm?.title.orEmpty(),
        summary = activeConfirm?.summary.orEmpty(),
        confirmText = activeConfirm?.confirmText ?: "Confirm",
        onConfirm = {
            val target = pendingConfirm
            pendingConfirm = null
            if (target != null) {
                dispatch(target.command, target.args)
            }
        },
        onDismiss = { pendingConfirm = null },
    )

    // Dialog 1: Custom Package Manager
    CustomPackageDialog(
        show = showPkgDialog,
        onDismiss = { showPkgDialog = false },
        onExecute = { action, pkg ->
            showPkgDialog = false
            dispatch(WatchPluginCommand.PACKAGE_MANAGE, argsObj("action" to action, "pkg" to pkg))
        },
    )

    // Dialog 1b: UAD / GitHub Watch Debloat Presets (Batch WatchLink + Wireless ADB + Script Copy)
    DebloatPresetsDialog(
        show = showDebloatPresetsDialog,
        canSendWatchLink = watchPluginReady || watchHookReady,
        adbConnected = adbReady,
        installedPackages = state.watchAdb.installedWatchPackages,
        onRefreshInstalled = { onAction(AppUiAction.RefreshWatchInstalledPackages) },
        onDismiss = { showDebloatPresetsDialog = false },
        onRunPackageAction = { action, pkg, _ ->
            onAction(
                AppUiAction.RunWatchPluginCommand(
                    WatchPluginCommand.PACKAGE_MANAGE,
                    argsObj("action" to action, "pkg" to pkg),
                ),
            )
        },
        onRunBatchPreset = { presetId, restore, preferAdb ->
            showDebloatPresetsDialog = false
            onAction(AppUiAction.RunWatchDebloatPreset(presetId = presetId, restore = restore, preferAdb = preferAdb))
        },
    )

    AdbConnectDialog(
        show = showAdbConnectDialog,
        initialEndpoint = state.watchAdb.endpoint,
        initialPairEndpoint = state.watchAdb.pairEndpoint,
        initialPairCode = state.watchAdb.pairCode,
        onDismiss = { showAdbConnectDialog = false },
        onConnect = { ep, pairEp, pairCode ->
            showAdbConnectDialog = false
            onAction(AppUiAction.ConnectWatchAdb(endpoint = ep, pairEndpoint = pairEp, pairCode = pairCode))
        },
    )

    AdbShellDialog(
        show = showAdbShellDialog,
        watchRootActive = state.watchAdb.watchRootActive,
        onDismiss = { showAdbShellDialog = false },
        onRun = { cmd, asRoot ->
            showAdbShellDialog = false
            onAction(AppUiAction.RunWatchAdbCommand(command = cmd, asRoot = asRoot))
        },
    )

    CustomHomeLauncherDialog(
        show = showCustomLauncherDialog,
        adbConnected = state.watchAdb.connected && !state.watchAdb.busy,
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

    // Dialog 2: Custom DPI
    CustomDpiDialog(
        show = showDpiDialog,
        onDismiss = { showDpiDialog = false },
        onExecute = { value ->
            showDpiDialog = false
            dispatch(WatchPluginCommand.SYSTEM_TWEAKS, argsObj("action" to "dpi", "value" to value))
        },
    )

    // Dialog 3: Permission & Notification Listener Grant
    CustomPermissionDialog(
        show = showPermDialog,
        onDismiss = { showPermDialog = false },
        onGrantPermission = { pkg, perm ->
            showPermDialog = false
            dispatch(WatchPluginCommand.DIAGNOSTICS, argsObj("action" to "grant_perm", "pkg" to pkg, "perm" to perm))
        },
        onEnableNotiListener = { comp ->
            showPermDialog = false
            dispatch(WatchPluginCommand.DIAGNOSTICS, argsObj("action" to "enable_noti_listener", "component" to comp))
        },
    )

    // Dialog 4: Assistant / Gesture App Binding
    CustomGestureDialog(
        show = showGestureDialog,
        onDismiss = { showGestureDialog = false },
        onSetAssistant = { comp ->
            showGestureDialog = false
            dispatch(WatchPluginCommand.SYSTEM_TWEAKS, argsObj("action" to "assistant", "component" to comp))
        },
        onSetGestureApp = { comp ->
            showGestureDialog = false
            dispatch(WatchPluginCommand.SYSTEM_TWEAKS, argsObj("action" to "gesture", "launchApp" to comp))
        },
        onSetHomeDoublePress = { comp ->
            showGestureDialog = false
            dispatch(WatchPluginCommand.SYSTEM_TWEAKS, argsObj("action" to "gesture", "homeDoublePress" to comp))
        },
    )

    // Dialog 5: Single-Package Background Suppression
    CustomBgSuppressDialog(
        show = showBgSuppressDialog,
        onDismiss = { showBgSuppressDialog = false },
        onExecute = { action, pkg ->
            showBgSuppressDialog = false
            dispatch(WatchPluginCommand.POWER_OPTIMIZE, argsObj("action" to action, "pkg" to pkg))
        },
    )
}

/**
 * Unified stateless command trigger button for all watch-plugin toolkit actions.
 *
 * Renders a crisp bordered tonal button (`colors.well` + `colors.controlBorder` + `colors.inkPrimary`)
 * with >= 48dp accessible touch height, avoiding arbitrary blue-vs-white style mixing across peer actions.
 * Set [caution] = true only for actions with immediate connectivity side-effects (e.g. Airplane Mode).
 */
@Composable
private fun ToolkitCommandChip(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    caution: Boolean = false,
) {
    val colors = WearBridgeTheme.colors
    val containerColor = if (caution) colors.warningContainer else colors.well
    val borderColor = if (caution) {
        colors.warning.copy(alpha = if (colors.isDark) 0.34f else 0.25f)
    } else {
        colors.controlBorder
    }
    val contentColor = if (caution) colors.onWarningContainer else colors.inkPrimary

    Box(
        modifier = modifier
            .heightIn(min = WearBridgeTokens.MinTouchTarget)
            .alpha(if (enabled) 1f else 0.42f)
            .clickable(
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .clip(WearBridgeTokens.ChipShape)
                .background(containerColor)
                .border(WearBridgeTokens.HairlineBorder, borderColor, WearBridgeTokens.ChipShape)
                .padding(horizontal = 13.dp, vertical = 9.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = text,
                style = WearBridgeTheme.typography.label.copy(fontWeight = FontWeight.SemiBold),
                color = contentColor,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Stateful preset selection chip used inside custom input dialogs (`CustomDpiDialog`, `CustomPermissionDialog`).
 */
@Composable
private fun ToolkitPresetChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = WearBridgeTheme.colors
    val containerColor = if (selected) colors.primaryContainer else colors.well
    val borderColor = if (selected) colors.primary else colors.controlBorder
    val borderWidth = if (selected) WearBridgeTokens.SelectedBorder else WearBridgeTokens.HairlineBorder
    val contentColor = if (selected) colors.onPrimaryContainer else colors.inkPrimary

    Box(
        modifier = modifier
            .heightIn(min = 42.dp)
            .clickable(
                role = Role.RadioButton,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .clip(WearBridgeTokens.ChipShape)
                .background(containerColor)
                .border(borderWidth, borderColor, WearBridgeTokens.ChipShape)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = text,
                style = WearBridgeTheme.typography.label.copy(fontWeight = FontWeight.SemiBold),
                color = contentColor,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ToolkitSubBlock(
    title: String,
    subtitle: String? = null,
    content: @Composable () -> Unit,
) {
    val colors = WearBridgeTheme.colors
    val type = WearBridgeTheme.typography
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                style = type.tileTitle,
                color = colors.inkPrimary,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = type.caption,
                    color = colors.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(WearBridgeTokens.ChipSpacing),
            verticalArrangement = Arrangement.spacedBy(WearBridgeTokens.ChipSpacing),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            content()
        }
    }
}

@Composable
private fun ToolkitStructuredBlock(
    title: String,
    subtitle: String? = null,
    headerAction: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val colors = WearBridgeTheme.colors
    val type = WearBridgeTheme.typography
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = title,
                    style = type.tileTitle,
                    color = colors.inkPrimary,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = type.caption,
                        color = colors.inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (headerAction != null) {
                headerAction()
            }
        }
        content()
    }
}

@Composable
private fun DualCommandControlRow(
    title: String,
    enabled: Boolean,
    onEnable: () -> Unit,
    onDisable: () -> Unit,
) {
    val colors = WearBridgeTheme.colors
    val type = WearBridgeTheme.typography

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.45f),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = title,
            modifier = Modifier.weight(1f),
            style = type.label.copy(fontWeight = FontWeight.Medium),
            color = colors.inkPrimary,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
        Row(
            modifier = Modifier
                .clip(WearBridgeTokens.SegmentOuterShape)
                .background(colors.well)
                .border(WearBridgeTokens.HairlineBorder, colors.cardBorder, WearBridgeTokens.SegmentOuterShape)
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CompactSegmentButton(
                label = "On",
                enabled = enabled,
                onClick = onEnable,
            )
            CompactSegmentButton(
                label = "Off",
                enabled = enabled,
                onClick = onDisable,
            )
        }
    }
}

@Composable
private fun PresetActionRow(
    title: String,
    enabled: Boolean,
    options: List<Pair<String, () -> Unit>>,
) {
    val colors = WearBridgeTheme.colors
    val type = WearBridgeTheme.typography

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.45f),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = title,
            modifier = Modifier.weight(1f),
            style = type.label.copy(fontWeight = FontWeight.Medium),
            color = colors.inkPrimary,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
        Row(
            modifier = Modifier
                .clip(WearBridgeTokens.SegmentOuterShape)
                .background(colors.well)
                .border(WearBridgeTokens.HairlineBorder, colors.cardBorder, WearBridgeTokens.SegmentOuterShape)
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            options.forEach { (label, action) ->
                CompactSegmentButton(
                    label = label,
                    enabled = enabled,
                    onClick = action,
                )
            }
        }
    }
}

@Composable
private fun CompactSegmentButton(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val colors = WearBridgeTheme.colors
    val type = WearBridgeTheme.typography
    Box(
        modifier = Modifier
            .heightIn(min = 38.dp)
            .clip(WearBridgeTokens.SegmentInnerShape)
            .background(colors.card)
            .border(WearBridgeTokens.HairlineBorder, colors.cardBorder, WearBridgeTokens.SegmentInnerShape)
            .clickable(
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 11.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = type.chip.copy(fontWeight = FontWeight.SemiBold),
            color = colors.inkPrimary,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ToolkitInputField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
) {
    val colors = WearBridgeTheme.colors
    val type = WearBridgeTheme.typography
    var focused by remember { mutableStateOf(false) }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = WearBridgeTokens.MinTouchTarget)
            .clip(WearBridgeTokens.ChipShape)
            .background(colors.well)
            .border(
                width = if (focused) WearBridgeTokens.SelectedBorder else WearBridgeTokens.HairlineBorder,
                color = if (focused) colors.primary else colors.controlBorder,
                shape = WearBridgeTokens.ChipShape,
            )
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(modifier = Modifier.weight(1f)) {
            if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    style = type.monoMeta,
                    color = colors.inkTertiary,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = type.monoMeta.copy(color = colors.inkPrimary),
                cursorBrush = SolidColor(colors.primary),
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { state -> focused = state.isFocused },
            )
        }
        if (value.isNotEmpty()) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(WearBridgeTokens.PillShape)
                    .background(colors.wellPressed)
                    .clickable(
                        role = Role.Button,
                        onClick = { onValueChange("") },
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
}

@Composable
private fun CustomPackageDialog(
    show: Boolean,
    onDismiss: () -> Unit,
    onExecute: (action: String, pkg: String) -> Unit,
) {
    var pkg by remember(show) { mutableStateOf("") }
    val valid = pkg.trim().contains('.')
    WindowDialog(
        show = show,
        title = "Manage Watch Package",
        summary = "Enter full package name to freeze, enable, or uninstall (core system packages are protected).",
        onDismissRequest = onDismiss,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ToolkitInputField(
                value = pkg,
                onValueChange = { pkg = it },
                placeholder = "e.g. com.samsung.android.bixby.agent",
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TextButton(
                    text = "Freeze",
                    enabled = valid,
                    onClick = { onExecute("disable", pkg.trim()) },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                )
                TextButton(
                    text = "Enable",
                    enabled = valid,
                    onClick = { onExecute("enable", pkg.trim()) },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                )
                TextButton(
                    text = "Uninstall",
                    enabled = valid,
                    onClick = { onExecute("uninstall", pkg.trim()) },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                )
            }
            TextButton(
                text = "Cancel",
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun CustomDpiDialog(
    show: Boolean,
    onDismiss: () -> Unit,
    onExecute: (value: String) -> Unit,
) {
    var dpi by remember(show) { mutableStateOf("320") }
    WindowDialog(
        show = show,
        title = "Adjust Watch Display Density (DPI)",
        summary = "Lower values fit more content on screen. Allowed range: 240–440; resettable anytime.",
        onDismissRequest = onDismiss,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ToolkitInputField(
                value = dpi,
                onValueChange = { dpi = it.filter(Char::isDigit).take(3) },
                placeholder = "240–440, e.g. 300 / 320 / 340",
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(WearBridgeTokens.ChipSpacing),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                listOf("280", "300", "320", "340").forEach { preset ->
                    ToolkitPresetChip(
                        text = preset,
                        selected = dpi == preset,
                        onClick = { dpi = preset },
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TextButton(
                    text = "Reset Default",
                    onClick = { onExecute("reset") },
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    text = "Apply DPI",
                    enabled = (dpi.toIntOrNull() ?: 0) in 240..440,
                    onClick = { onExecute(dpi) },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                )
            }
        }
    }
}

@Composable
private fun CustomPermissionDialog(
    show: Boolean,
    onDismiss: () -> Unit,
    onGrantPermission: (pkg: String, perm: String) -> Unit,
    onEnableNotiListener: (component: String) -> Unit,
) {
    var pkg by remember(show) { mutableStateOf("") }
    var perm by remember(show) { mutableStateOf("android.permission.WRITE_SECURE_SETTINGS") }

    WindowDialog(
        show = show,
        title = "Grant Watch Permissions & Listener",
        summary = "Enter package and permission name to grant; or enter pkg/ServiceClass to enable notification listener.",
        onDismissRequest = onDismiss,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            ToolkitInputField(
                value = pkg,
                onValueChange = { pkg = it },
                placeholder = "Package (or pkg/ServiceClass)",
            )
            ToolkitInputField(
                value = perm,
                onValueChange = { perm = it },
                placeholder = "Permission, e.g. android.permission.WRITE_SECURE_SETTINGS",
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(WearBridgeTokens.ChipSpacing),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                listOf(
                    "WRITE_SECURE_SETTINGS" to "android.permission.WRITE_SECURE_SETTINGS",
                    "Bg Sensors" to "android.permission.BODY_SENSORS_BACKGROUND",
                    "Overlay" to "android.permission.SYSTEM_ALERT_WINDOW",
                    "Write Settings" to "android.permission.WRITE_SETTINGS",
                ).forEach { (label, fullPerm) ->
                    ToolkitPresetChip(
                        text = label,
                        selected = perm == fullPerm,
                        onClick = { perm = fullPerm },
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TextButton(
                    text = "Notif Listener",
                    enabled = pkg.trim().contains('/'),
                    onClick = { onEnableNotiListener(pkg.trim()) },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                )
                TextButton(
                    text = "Grant Perm",
                    enabled = pkg.trim().contains('.') && !pkg.trim().contains('/') && perm.trim().length >= 4,
                    onClick = { onGrantPermission(pkg.trim(), perm.trim()) },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                )
            }
            TextButton(
                text = "Cancel",
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun CustomGestureDialog(
    show: Boolean,
    onDismiss: () -> Unit,
    onSetAssistant: (component: String) -> Unit,
    onSetGestureApp: (component: String) -> Unit,
    onSetHomeDoublePress: (component: String) -> Unit = {},
) {
    var component by remember(show) { mutableStateOf("") }
    val presets = remember {
        listOf(
            "Camera" to "com.samsung.android.watch.cameracontroller",
            "Wallet" to "com.google.android.apps.walletnfcrel",
            "GPay" to "com.google.android.apps.nbu.paisa.user",
            "Flashlight" to "com.samsung.android.watch.flashlight",
            "Clear" to "",
        )
    }
    WindowDialog(
        show = show,
        title = "Custom Assistant & Gesture Launch",
        summary = "Pick a preset or enter target package/component (leave blank and submit to clear).",
        onDismissRequest = onDismiss,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(WearBridgeTokens.ChipSpacing),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                presets.forEach { (label, target) ->
                    ToolkitPresetChip(
                        text = label,
                        selected = component == target,
                        onClick = { component = target },
                    )
                }
            }
            ToolkitInputField(
                value = component,
                onValueChange = { component = it },
                placeholder = "e.g. pkg or pkg/class (blank clears)",
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TextButton(
                    text = "Assistant",
                    onClick = { onSetAssistant(component.trim()) },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                )
                TextButton(
                    text = "Gesture",
                    onClick = { onSetGestureApp(component.trim()) },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                )
                TextButton(
                    text = "Home 2x",
                    onClick = { onSetHomeDoublePress(component.trim()) },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                )
            }
            TextButton(
                text = "Cancel",
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun CustomBgSuppressDialog(
    show: Boolean,
    onDismiss: () -> Unit,
    onExecute: (action: String, pkg: String) -> Unit,
) {
    var pkg by remember(show) { mutableStateOf("") }
    val valid = pkg.trim().contains('.')
    WindowDialog(
        show = show,
        title = "Watch App Background Control",
        summary = "Suppressing puts the app into the restricted bucket and blocks background runs/WakeLocks (foreground launch still works; core system and health sensor apps are protected).",
        onDismissRequest = onDismiss,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ToolkitInputField(
                value = pkg,
                onValueChange = { pkg = it },
                placeholder = "e.g. com.tencent.watchwechat",
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TextButton(
                    text = "Suppress Bg",
                    enabled = valid,
                    onClick = { onExecute("suppress_bg", pkg.trim()) },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                )
                TextButton(
                    text = "Lift Limit",
                    enabled = valid,
                    onClick = { onExecute("release_bg", pkg.trim()) },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                )
            }
            TextButton(
                text = "Cancel",
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
internal fun DebloatPresetsDialog(
    show: Boolean,
    canSendWatchLink: Boolean,
    adbConnected: Boolean,
    installedPackages: Set<String> = emptySet(),
    onRefreshInstalled: () -> Unit = {},
    onDismiss: () -> Unit,
    onRunPackageAction: (action: String, pkg: String, preferAdb: Boolean) -> Unit,
    onRunBatchPreset: (presetId: String, restore: Boolean, preferAdb: Boolean) -> Unit,
) {
    val colors = WearBridgeTheme.colors
    val type = WearBridgeTheme.typography
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current
    var selectedId by remember(show) { mutableStateOf(WatchDebloatCatalog.PRESETS.first().id) }
    var copiedMessage by remember(show) { mutableStateOf<String?>(null) }
    var showMissing by remember(show) { mutableStateOf(false) }
    var preferAdb by remember(show, adbConnected, canSendWatchLink) {
        mutableStateOf(adbConnected || !canSendWatchLink)
    }
    androidx.compose.runtime.LaunchedEffect(show, adbConnected, canSendWatchLink) {
        if (show && (adbConnected || canSendWatchLink)) {
            onRefreshInstalled()
        }
    }
    val preset = WatchDebloatCatalog.PRESETS.firstOrNull { it.id == selectedId }
        ?: WatchDebloatCatalog.PRESETS.first()
    val installedInPreset = remember(preset, installedPackages) {
        if (installedPackages.isEmpty()) preset.packages else preset.packages.filter { it.packageName in installedPackages }
    }
    val visiblePackages = remember(preset, installedPackages, showMissing) {
        if (installedPackages.isEmpty() || showMissing) preset.packages else installedInPreset
    }
    val canRunBatch = if (preferAdb) adbConnected else canSendWatchLink

    WindowDialog(
        show = show,
        title = "UAD / GitHub Watch Debloat",
        summary = "Run curated Galaxy Watch debloat presets directly on your watch via Wireless ADB or WatchHook/WatchLink.",
        onDismissRequest = onDismiss,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for (item in WatchDebloatCatalog.PRESETS) {
                    val active = item.id == preset.id
                    Box(
                        modifier = Modifier
                            .clip(WearBridgeTokens.PillShape)
                            .background(if (active) colors.primaryContainer else colors.well)
                            .border(
                                width = if (active) WearBridgeTokens.SelectedBorder else WearBridgeTokens.HairlineBorder,
                                color = if (active) colors.primary else colors.controlBorder,
                                shape = WearBridgeTokens.PillShape,
                            )
                            .clickable(role = Role.Tab) {
                                selectedId = item.id
                                copiedMessage = null
                            }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Text(
                            text = item.title,
                            style = type.microBadge.copy(fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal),
                            color = if (active) colors.onPrimaryContainer else colors.inkSecondary,
                        )
                    }
                }
            }
            Text(
                text = preset.summary,
                style = type.caption,
                color = colors.inkSecondary,
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val transportOptions = listOf(
                    true to if (adbConnected) "Transport: Wireless ADB" else "Wireless ADB (Offline)",
                    false to if (canSendWatchLink) "Transport: BT Plugin" else "BT Plugin (Offline)",
                )
                for ((isAdb, label) in transportOptions) {
                    val selected = preferAdb == isAdb
                    Box(
                        modifier = Modifier
                            .clip(WearBridgeTokens.PillShape)
                            .background(if (selected) colors.primaryContainer else colors.well)
                            .border(
                                width = if (selected) WearBridgeTokens.SelectedBorder else WearBridgeTokens.HairlineBorder,
                                color = if (selected) colors.primary else colors.controlBorder,
                                shape = WearBridgeTokens.PillShape,
                            )
                            .clickable(role = Role.Tab) { preferAdb = isAdb }
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                    ) {
                        Text(
                            text = label,
                            style = type.microBadge.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal),
                            color = if (selected) colors.onPrimaryContainer else colors.inkSecondary,
                        )
                    }
                }
                if (installedPackages.isNotEmpty()) {
                    ToolkitCommandChip(
                        text = if (showMissing) "Hide Missing" else "Show Missing (${preset.packages.size - installedInPreset.size})",
                        enabled = true,
                        onClick = { showMissing = !showMissing },
                    )
                }
            }
            Text(
                text = if (installedPackages.isNotEmpty()) {
                    "Installed on watch: ${installedInPreset.size}/${preset.packages.size} packages"
                } else {
                    "All ${preset.packages.size} preset packages shown (connect ADB or WatchHook to filter)"
                },
                style = type.monoMeta,
                color = colors.inkTertiary,
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 220.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (visiblePackages.isEmpty()) {
                    Text(
                        text = "All packages in ${preset.title} are already removed or not installed on your watch.",
                        style = type.caption,
                        color = colors.inkTertiary,
                    )
                } else {
                    for (pkg in visiblePackages) {
                        val isInstalled = installedPackages.isEmpty() || pkg.packageName in installedPackages
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = pkg.label + if (!isInstalled) " (Missing)" else "",
                                    style = type.caption.copy(fontWeight = FontWeight.Medium),
                                    color = if (isInstalled) colors.inkPrimary else colors.inkTertiary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = pkg.packageName,
                                    style = type.monoMeta,
                                    color = colors.inkTertiary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            ToolkitCommandChip(
                                text = "Freeze",
                                enabled = canRunBatch && isInstalled,
                                onClick = { onRunPackageAction("disable", pkg.packageName, preferAdb) },
                            )
                            ToolkitCommandChip(
                                text = "Uninstall",
                                enabled = canRunBatch && isInstalled,
                                caution = true,
                                onClick = { onRunPackageAction("uninstall", pkg.packageName, preferAdb) },
                            )
                        }
                    }
                }
            }
            copiedMessage?.let { msg ->
                Text(
                    text = msg,
                    style = type.caption,
                    color = colors.primary,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TextButton(
                    text = "Freeze All (${visiblePackages.size})",
                    enabled = canRunBatch && visiblePackages.isNotEmpty(),
                    onClick = { onRunBatchPreset(preset.id, false, preferAdb) },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                )
                TextButton(
                    text = "Restore All",
                    enabled = canRunBatch,
                    onClick = { onRunBatchPreset(preset.id, true, preferAdb) },
                    modifier = Modifier.weight(1f),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TextButton(
                    text = "Copy ADB Disable",
                    onClick = {
                        clipboard.setText(AnnotatedString(preset.buildAdbDisableScript()))
                        copiedMessage = "Copied ${preset.packages.size} disable commands"
                    },
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    text = "Copy ADB Restore",
                    onClick = {
                        clipboard.setText(AnnotatedString(preset.buildAdbRestoreScript()))
                        copiedMessage = "Copied ${preset.packages.size} restore commands"
                    },
                    modifier = Modifier.weight(1f),
                )
            }
            TextButton(
                text = "Close",
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
internal fun AdbConnectDialog(
    show: Boolean,
    initialEndpoint: String,
    initialPairEndpoint: String = "",
    initialPairCode: String = "",
    onDismiss: () -> Unit,
    onConnect: (endpoint: String, pairEndpoint: String, pairCode: String) -> Unit,
) {
    val colors = WearBridgeTheme.colors
    val type = WearBridgeTheme.typography
    var endpoint by remember(show, initialEndpoint) { mutableStateOf(initialEndpoint) }
    var pairCode by remember(show) { mutableStateOf(if (initialEndpoint.isBlank()) initialPairCode else "") }
    val valid = endpoint.trim().isNotEmpty()
    val hasPairingCode = pairCode.trim().isNotEmpty()

    WindowDialog(
        show = show,
        title = "Connect Watch Wireless ADB",
        summary = "Enter IP:port from Watch Wireless debugging. Leave pairing code blank once already paired; when pairing, enter the pairing IP:port + 6-digit code.",
        onDismissRequest = onDismiss,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            ToolkitInputField(
                value = endpoint,
                onValueChange = { endpoint = it },
                placeholder = "IP:port (e.g. 192.168.1.155:40687)",
            )
            ToolkitInputField(
                value = pairCode,
                onValueChange = { pairCode = it },
                placeholder = "Pairing code (optional, 6 digits)",
            )
            Text(
                text = "After initial pairing, connect with IP:port only (or tap Discover mDNS).",
                style = type.caption,
                color = colors.inkSecondary,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TextButton(
                    text = "Cancel",
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    text = if (hasPairingCode) "Pair & Connect" else "Connect",
                    enabled = valid,
                    onClick = {
                        onConnect(
                            endpoint.trim(),
                            if (hasPairingCode) endpoint.trim() else "",
                            pairCode.trim(),
                        )
                    },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                )
            }
        }
    }
}

@Composable
internal fun AdbShellDialog(
    show: Boolean,
    watchRootActive: Boolean,
    onDismiss: () -> Unit,
    onRun: (command: String, asRoot: Boolean) -> Unit,
) {
    val colors = WearBridgeTheme.colors
    val type = WearBridgeTheme.typography
    var command by remember(show) { mutableStateOf("") }
    var asRoot by remember(show, watchRootActive) { mutableStateOf(false) }
    val valid = command.trim().isNotEmpty()

    WindowDialog(
        show = show,
        title = "Run Watch ADB Command",
        summary = "Execute a shell command directly on the connected Galaxy Watch over Wireless ADB.",
        onDismissRequest = onDismiss,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            ToolkitInputField(
                value = command,
                onValueChange = { command = it },
                placeholder = "e.g. pm list packages -d",
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ToolkitCommandChip(
                    text = "Disabled Pkgs",
                    onClick = { command = "pm list packages -d" },
                )
                ToolkitCommandChip(
                    text = "Health Pkgs",
                    onClick = { command = "pm list packages | grep -E 'health|wallet|pay'" },
                )
                ToolkitCommandChip(
                    text = "Build / Props",
                    onClick = { command = "getprop ro.product.model; getprop ro.build.version.release" },
                )
                Box(
                    modifier = Modifier
                        .clip(WearBridgeTokens.PillShape)
                        .background(if (asRoot) colors.primaryContainer else colors.well)
                        .border(
                            width = if (asRoot) WearBridgeTokens.SelectedBorder else WearBridgeTokens.HairlineBorder,
                            color = if (asRoot) colors.primary else colors.controlBorder,
                            shape = WearBridgeTokens.PillShape,
                        )
                        .clickable(role = Role.Checkbox) { asRoot = !asRoot }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = if (asRoot) "Run via su: ON" else if (watchRootActive) "Run via su: OFF" else "Run via su (root): OFF",
                        style = type.microBadge.copy(fontWeight = if (asRoot) FontWeight.SemiBold else FontWeight.Normal),
                        color = if (asRoot) colors.onPrimaryContainer else colors.inkSecondary,
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TextButton(
                    text = "Cancel",
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    text = "Execute",
                    enabled = valid,
                    onClick = { onRun(command.trim(), asRoot) },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                )
            }
        }
    }
}

@Composable
internal fun CustomHomeLauncherDialog(
    show: Boolean,
    adbConnected: Boolean,
    onDismiss: () -> Unit,
    onInspectHome: () -> Unit,
    onSetHome: (String) -> Unit,
    onDumpPackages: () -> Unit,
    onOpenHomeSettings: () -> Unit,
) {
    val colors = WearBridgeTheme.colors
    val type = WearBridgeTheme.typography
    var launcherPkg by remember(show) { mutableStateOf("") }
    val valid = launcherPkg.trim().isNotEmpty() && adbConnected

    WindowDialog(
        show = show,
        title = "Custom Watch Home Screen",
        summary = "Inspect active Wear OS home launcher & RAM, switch to a custom launcher (e.g. Flattery, Forigon, com.siddh.watchhome), reset to Samsung One UI Watch Home, or dump watch packages.",
        onDismissRequest = onDismiss,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ToolkitCommandChip(
                    text = "Inspect Home & RAM",
                    enabled = adbConnected,
                    onClick = onInspectHome,
                )
                ToolkitCommandChip(
                    text = "Reset Stock Watch Home",
                    enabled = adbConnected,
                    onClick = { onSetHome("stock") },
                )
                ToolkitCommandChip(
                    text = "Watch Home Settings",
                    enabled = adbConnected,
                    onClick = onOpenHomeSettings,
                )
                ToolkitCommandChip(
                    text = "Dump Watch Packages",
                    enabled = adbConnected,
                    onClick = onDumpPackages,
                )
            }
            ToolkitInputField(
                value = launcherPkg,
                onValueChange = { launcherPkg = it },
                placeholder = "Custom launcher pkg or component (e.g. com.siddh.watchhome)",
            )
            Text(
                text = "Uses `cmd package set-home-activity` & `cmd role add-role-holder` over Wireless ADB. Protected system packages (GMS, SystemUI, IME, Wearable) are never disabled.",
                style = type.caption,
                color = colors.inkSecondary,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TextButton(
                    text = "Cancel",
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    text = "Set Home",
                    enabled = valid,
                    onClick = { onSetHome(launcherPkg.trim()) },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                )
            }
        }
    }
}

@Composable
internal fun WatchRootLspSuiteDialog(
    show: Boolean,
    adbConnected: Boolean,
    watchHook: com.alfred.wearbridge.data.watchlink.WatchHookBridgeState,
    onDismiss: () -> Unit,
    onAction: (AppUiAction) -> Unit,
) {
    if (!show) return
    val colors = WearBridgeTheme.colors
    val type = WearBridgeTheme.typography
    val ready = !watchHook.busy
    var cscInput by remember(show, watchHook.cscSpoofCode) { mutableStateOf(watchHook.cscSpoofCode) }
    var customPayPkg by remember(show, watchHook.remapPayButtonPkg) { mutableStateOf(watchHook.remapPayButtonPkg) }

    WindowDialog(
        show = true,
        title = "WatchHook LSPosed & Root Suite",
        summary = watchHook.statusText,
        onDismissRequest = onDismiss,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = "Module: ${if (watchHook.moduleActive) "LSPosed Active" else if (watchHook.moduleInstalled) "Installed" else "Not pushed"} · Root: ${if (watchHook.rootActive) "Active" else "Check"} · NFC: ${if (watchHook.nfcOn) "ON" else "OFF"}",
                style = type.monoMeta,
                color = colors.inkSecondary,
            )

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ToolkitCommandChip(
                    text = "Push WatchHook APK (ADB)",
                    enabled = adbConnected && ready,
                    onClick = { onAction(AppUiAction.PushWatchHookModule) },
                )
                ToolkitCommandChip(
                    text = "Refresh Watch Status",
                    enabled = ready,
                    onClick = { onAction(AppUiAction.RefreshWatchHookStatus) },
                )
                ToolkitCommandChip(
                    text = "Prep Watch Camera",
                    enabled = ready,
                    onClick = { onAction(AppUiAction.PrepWatchCameraController) },
                )
                ToolkitCommandChip(
                    text = "Backup Boot & State (ADB)",
                    enabled = adbConnected && ready,
                    onClick = { onAction(AppUiAction.BackupRootedWatchPartitions) },
                )
            }

            Text(
                text = "Tap & Pay Default & Hardware Pay Button Remap",
                style = type.caption,
                color = colors.inkSecondary,
            )
            Text(
                text = "Current Pay: ${watchHook.defaultPaymentComponent.ifBlank { "unknown" }} | Button Remap: ${watchHook.remapPayButtonPkg.ifBlank { "Stock Samsung Pay" }}",
                style = type.monoMeta,
                color = colors.inkTertiary,
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ToolkitCommandChip(
                    text = "Use Google Wallet",
                    enabled = ready,
                    onClick = {
                        onAction(
                            AppUiAction.SetWatchPaymentApp(
                                packageName = PackageNames.GOOGLE_WALLET,
                                component = "com.google.android.apps.walletnfcrel/com.google.android.gms.tapandpay.hce.service.TpHceService",
                                remapPayButton = true,
                            ),
                        )
                    },
                )
                ToolkitCommandChip(
                    text = "Use Google Pay",
                    enabled = ready,
                    onClick = {
                        onAction(
                            AppUiAction.SetWatchPaymentApp(
                                packageName = PackageNames.GOOGLE_PAY,
                                component = "",
                                remapPayButton = true,
                            ),
                        )
                    },
                )
                ToolkitCommandChip(
                    text = "Use Samsung Pay",
                    enabled = ready,
                    onClick = {
                        onAction(
                            AppUiAction.SetWatchPaymentApp(
                                packageName = PackageNames.SPAY_GEAR,
                                component = "",
                                remapPayButton = true,
                            ),
                        )
                    },
                )
                ToolkitCommandChip(
                    text = "Query HCE Apps",
                    enabled = ready,
                    onClick = { onAction(AppUiAction.QueryWatchPaymentApps) },
                )
                for (svc in watchHook.hceServices.take(4)) {
                    val pkg = svc.substringBefore('/')
                    ToolkitCommandChip(
                        text = "Set ${pkg.substringAfterLast('.')}",
                        enabled = ready,
                        onClick = {
                            onAction(
                                AppUiAction.SetWatchPaymentApp(
                                    packageName = pkg,
                                    component = svc,
                                    remapPayButton = true,
                                ),
                            )
                        },
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(modifier = Modifier.weight(1f)) {
                    ToolkitInputField(
                        value = customPayPkg,
                        onValueChange = { customPayPkg = it },
                        placeholder = "Pay button remap pkg (blank=stock)",
                    )
                }
                ToolkitCommandChip(
                    text = "Remap",
                    enabled = ready,
                    onClick = { onAction(AppUiAction.SetWatchPayButtonRemap(customPayPkg.trim())) },
                )
            }

            Text(
                text = "LSPosed Watch Hooks & System Tweaks",
                style = type.caption,
                color = colors.inkSecondary,
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ToolkitCommandChip(
                    text = "Cam Unlock: ${if (watchHook.unlockCameraController) "ON" else "OFF"}",
                    enabled = ready,
                    onClick = {
                        onAction(
                            AppUiAction.ToggleWatchHookSetting(
                                "unlockCameraController",
                                !watchHook.unlockCameraController,
                            ),
                        )
                    },
                )
                ToolkitCommandChip(
                    text = "Bootloader Spoof: ${if (watchHook.spoofLockedBootloader) "ON" else "OFF"}",
                    enabled = ready,
                    onClick = {
                        onAction(
                            AppUiAction.ToggleWatchHookSetting(
                                "spoofLockedBootloader",
                                !watchHook.spoofLockedBootloader,
                            ),
                        )
                    },
                )
                ToolkitCommandChip(
                    text = "SHM Unlock: ${if (watchHook.unlockWatchShm) "ON" else "OFF"}",
                    enabled = ready,
                    onClick = {
                        onAction(
                            AppUiAction.ToggleWatchHookSetting(
                                "unlockWatchShm",
                                !watchHook.unlockWatchShm,
                            ),
                        )
                    },
                )
                ToolkitCommandChip(
                    text = "ADB Wi-Fi (BT): ${if (watchHook.adbWifiEnabled) "ON" else "OFF"}",
                    enabled = ready,
                    onClick = {
                        onAction(
                            AppUiAction.ToggleWatchHookSetting(
                                "adbWifiEnabled",
                                !watchHook.adbWifiEnabled,
                            ),
                        )
                    },
                )
                ToolkitCommandChip(
                    text = "Spoof Samsung: ${if (watchHook.spoofManufacturerSamsung) "ON" else "OFF"}",
                    enabled = ready,
                    onClick = {
                        onAction(
                            AppUiAction.ToggleWatchHookSetting(
                                "spoofManufacturerSamsung",
                                !watchHook.spoofManufacturerSamsung,
                            ),
                        )
                    },
                )
                ToolkitCommandChip(
                    text = "Block Watch OTA",
                    enabled = ready,
                    onClick = { onAction(AppUiAction.ToggleWatchOtaBlocker(true)) },
                )
                ToolkitCommandChip(
                    text = "Restore Watch OTA",
                    enabled = ready,
                    onClick = { onAction(AppUiAction.ToggleWatchOtaBlocker(false)) },
                )
                ToolkitCommandChip(
                    text = "0.5x Anim + 30s Screen",
                    enabled = ready,
                    onClick = { onAction(AppUiAction.SetWatchTweaks(animScale = 0.5, screenTimeoutMs = 30_000L)) },
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(modifier = Modifier.weight(1f)) {
                    ToolkitInputField(
                        value = cscInput,
                        onValueChange = { cscInput = it },
                        placeholder = "Watch CSC spoof (KOO, XAA, INS, blank=off)",
                    )
                }
                ToolkitCommandChip(
                    text = "Set CSC",
                    enabled = ready,
                    onClick = { onAction(AppUiAction.SetWatchHookCsc(cscInput.trim())) },
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TextButton(
                    text = "Close",
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    text = "Sync & Restart Targets",
                    enabled = ready,
                    onClick = { onAction(AppUiAction.SyncWatchHookSettings) },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                )
            }
        }
    }
}

internal enum class WatchTweakCategory(
    val title: String,
    val subtitle: String,
) {
    APPS(
        title = "Apps, Background & Permissions",
        subtitle = "Phantom process killer, auto-resume timeout, file picker & permission auto-revoke",
    ),
    CHARGING_DISPLAY(
        title = "Charging, Sounds & Display",
        subtitle = "System sounds, charging vibration/animation, animation scale & screen timeout",
    ),
    NETWORK_BT(
        title = "Network, Wi-Fi & Bluetooth",
        subtitle = "Captive portal, aggressive Wi-Fi, Hi-Perf region & Bluetooth AAC tuning",
    ),
    ADB_SYSTEM(
        title = "ADB & Misc System",
        subtitle = "Prevent ADB auth revocation, network ADB 5555 & storage/tethering tweaks",
    ),
}

@Composable
internal fun WatchOsTweaksDialog(
    category: WatchTweakCategory?,
    watchCommandReady: Boolean,
    onDismiss: () -> Unit,
    onAction: (AppUiAction) -> Unit,
) {
    if (category == null) return
    val colors = WearBridgeTheme.colors
    val type = WearBridgeTheme.typography
    var permPkg by remember(category) { mutableStateOf("") }
    var wifiCountry by remember(category) { mutableStateOf("AU") }

    WindowDialog(
        show = true,
        title = category.title,
        summary = category.subtitle,
        onDismissRequest = onDismiss,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 460.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            when (category) {
                WatchTweakCategory.APPS -> {
                    WatchTweakItem(
                        title = "Stop Killing Background Apps (Root)",
                        summary = "Disables phantom process monitor & cached apps freezer via device_config + settings",
                        enabled = watchCommandReady,
                        onApply = {
                            onAction(
                                AppUiAction.RunWatchAdbCommand(
                                    "/system/bin/device_config set_sync_disabled_for_tests persistent; " +
                                        "/system/bin/device_config put activity_manager max_phantom_processes 2147483647; " +
                                        "settings put global settings_enable_monitor_phantom_procs false; " +
                                        "/system/bin/device_config put activity_manager_native_boot use_freezer false; " +
                                        "settings put global cached_apps_freezer disabled; " +
                                        "settings put global end_action_app_error 0; " +
                                        "settings put secure secure_overlay_settings 1; echo BG_KILLER_RELAXED",
                                    asRoot = true,
                                ),
                            )
                        },
                    )
                    WatchTweakItem(
                        title = "Prevent Bounce-Back to Watch Face",
                        summary = "Sets wear_activity_auto_resume_timeout_ms to max so apps stay open",
                        enabled = watchCommandReady,
                        onApply = {
                            onAction(
                                AppUiAction.RunWatchAdbCommand(
                                    "settings put global wear_activity_auto_resume_timeout_ms 2147483647; " +
                                        "settings put global wear_activity_auto_resume_timeout_set_by_user 1; echo AUTO_RESUME_SET",
                                    asRoot = true,
                                ),
                            )
                        },
                    )
                    WatchTweakItem(
                        title = "Fix Missing File Picker (Material Files)",
                        summary = "Disables wearable frameworkpackagestubs & grants Material Files appops (87/92/59/60)",
                        enabled = watchCommandReady,
                        onApply = {
                            onAction(
                                AppUiAction.RunWatchAdbCommand(
                                    "pm disable com.google.android.wearable.frameworkpackagestubs 2>/dev/null || true; " +
                                        "for op in 87 92 59 60; do appops set me.zhanghai.android.files \$op allow 2>/dev/null || true; done; echo FILE_PICKER_FIXED",
                                    asRoot = true,
                                ),
                            )
                        },
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "Prevent App Permission Auto-Revoke",
                            style = type.body,
                            color = colors.inkPrimary,
                        )
                        Text(
                            text = "Denies appops 96, 97, 98 for the target package so Wear OS stops stripping permissions",
                            style = type.caption,
                            color = colors.inkSecondary,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(modifier = Modifier.weight(1f)) {
                                ToolkitInputField(
                                    value = permPkg,
                                    onValueChange = { permPkg = it },
                                    placeholder = "Package (e.g. com.example.app)",
                                )
                            }
                            ToolkitCommandChip(
                                text = "Apply",
                                enabled = watchCommandReady && permPkg.trim().matches(Regex("[A-Za-z0-9._-]+")),
                                onClick = {
                                    val pkg = permPkg.trim()
                                    onAction(
                                        AppUiAction.RunWatchAdbCommand(
                                            "appops set $pkg 96 deny; appops set $pkg 97 deny; appops set $pkg 98 deny; echo PERM_LOCKED:$pkg",
                                            asRoot = true,
                                        ),
                                    )
                                },
                            )
                        }
                    }
                }

                WatchTweakCategory.CHARGING_DISPLAY -> {
                    WatchTweakItem(
                        title = "Disable Watch System Sounds",
                        summary = "Creates /data/media/0/Alarms/1.ogg & silences lock, unlock, dock, charging & low battery sounds",
                        enabled = watchCommandReady,
                        onApply = {
                            onAction(
                                AppUiAction.RunWatchAdbCommand(
                                    "mkdir -p /data/media/0/Alarms && touch /data/media/0/Alarms/1.ogg && " +
                                        "for k in wireless_charging_started_sound unlock_sound trusted_sound low_battery_sound lock_sound desk_undock_sound desk_dock_sound car_dock_sound car_undock_sound charging_started_sound; do " +
                                        "settings put global \$k /data/media/0/Alarms/1.ogg; done; " +
                                        "settings put global dock_sounds_enabled 0; " +
                                        "settings put global dock_sounds_enabled_when_accessbility 1; " +
                                        "settings put global low_battery_sound_timeout 0; " +
                                        "settings put global power_sounds_enabled 0; " +
                                        "settings put secure charging_sounds_enabled 0; echo SOUNDS_DISABLED",
                                    asRoot = true,
                                ),
                            )
                        },
                    )
                    WatchTweakItem(
                        title = "Disable Charging Vibration",
                        summary = "Sets secure charging_vibration_enabled = 0",
                        enabled = watchCommandReady,
                        onApply = {
                            onAction(
                                AppUiAction.RunWatchAdbCommand(
                                    "settings put secure charging_vibration_enabled 0; echo CHARGE_VIB_OFF",
                                    asRoot = true,
                                ),
                            )
                        },
                    )
                    WatchTweakItem(
                        title = "Disable Charging Animation",
                        summary = "Sets system sys_charge_ui_showing = 0",
                        enabled = watchCommandReady,
                        onApply = {
                            onAction(
                                AppUiAction.RunWatchAdbCommand(
                                    "settings put system sys_charge_ui_showing 0; echo CHARGE_UI_OFF",
                                    asRoot = true,
                                ),
                            )
                        },
                    )
                    WatchTweakItem(
                        title = "0.5x Animation Scale + 30s Screen Timeout",
                        summary = "Speeds up watch UI transitions & sets 30s display timeout",
                        enabled = watchCommandReady,
                        onApply = {
                            onAction(AppUiAction.SetWatchTweaks(animScale = 0.5, screenTimeoutMs = 30_000L))
                        },
                    )
                }

                WatchTweakCategory.NETWORK_BT -> {
                    WatchTweakItem(
                        title = "Fix Wi-Fi & Captive Portal Disconnections",
                        summary = "Sets MIUI 204 captive portal, disables Wi-Fi sleep/power-save & keeps BLE/Wi-Fi scan active",
                        enabled = watchCommandReady,
                        onApply = {
                            onAction(
                                AppUiAction.RunWatchAdbCommand(
                                    "settings delete global captive_portal_https_url 2>/dev/null || true; " +
                                        "settings delete global captive_portal_http_url 2>/dev/null || true; " +
                                        "settings put global captive_portal_http_url http://connect.rom.miui.com/generate_204; " +
                                        "settings put global captive_portal_https_url https://connect.rom.miui.com/generate_204; " +
                                        "settings put global captive_portal_mode 0; " +
                                        "settings put global wifi_always_requested 1; " +
                                        "settings put global wifi_max_dhcp_retry_count 9; " +
                                        "settings put global wifi_networks_available_notification_on 1; " +
                                        "settings put global wifi_on 1; " +
                                        "settings put global wifi_power_save 2147483647; " +
                                        "settings put global wifi_scan_always_enabled 1; " +
                                        "settings put global wifi_sleep_policy 2; " +
                                        "settings put global wifi_wakeup_enabled 1; " +
                                        "settings put global auto_wifi 1; " +
                                        "settings put system clockwork_wifi_setting on; " +
                                        "settings put system cw_enable_wifi_when_charging 1; " +
                                        "settings put global ble_scan_always_enabled 1; " +
                                        "setprop persist.bluetooth.showdeviceswithoutnames true; " +
                                        "settings put secure location_mode 3; " +
                                        "settings put global is_display_bluetooth_ledevice 1; " +
                                        "settings put global non_persistent_mac_randomization_force_enabled 0; " +
                                        "settings put global auto_time 1; settings put global auto_time_zone 1; echo NET_FIXED",
                                    asRoot = true,
                                ),
                            )
                        },
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "Wi-Fi Hi-Perf Mode & Country Code",
                            style = type.body,
                            color = colors.inkPrimary,
                        )
                        Text(
                            text = "Enables cmd wifi force-hi-perf-mode and sets Wi-Fi regulatory country code",
                            style = type.caption,
                            color = colors.inkSecondary,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(modifier = Modifier.weight(1f)) {
                                ToolkitInputField(
                                    value = wifiCountry,
                                    onValueChange = { wifiCountry = it.uppercase().take(2) },
                                    placeholder = "Country code (e.g. AU, US, IN)",
                                )
                            }
                            ToolkitCommandChip(
                                text = "Apply",
                                enabled = watchCommandReady && wifiCountry.trim().matches(Regex("[A-Z]{2}")),
                                onClick = {
                                    val cc = wifiCountry.trim()
                                    onAction(
                                        AppUiAction.RunWatchAdbCommand(
                                            "cmd wifi force-hi-perf-mode enabled; cmd wifi force-country-code enabled $cc; echo WIFI_CC=$cc",
                                            asRoot = true,
                                        ),
                                    )
                                },
                            )
                        }
                    }
                    WatchTweakItem(
                        title = "Bluetooth Headphone AAC Tuning (No Root)",
                        summary = "Sets persist.bluetooth.a2dp_offload.cap sbc-aac & AAC VBR frame control to reduce audio stutter",
                        enabled = watchCommandReady,
                        onApply = {
                            onAction(
                                AppUiAction.RunWatchAdbCommand(
                                    "setprop persist.bluetooth.a2dp_offload.cap sbc-aac; " +
                                        "setprop persist.vendor.bt.aac_frm_ctl.enabled true; " +
                                        "setprop persist.vendor.qcom.bluetooth.a2dp_offload_cap sbc-aac; " +
                                        "setprop persist.vendor.qcom.bluetooth.aac_vbr_ctl.enabled false; " +
                                        "setprop bluetooth.a2dp.source.aptx_hd_priority.config -1; " +
                                        "setprop bluetooth.a2dp.source.aptx_priority.config -1; " +
                                        "setprop bluetooth.a2dp.source.ldac_priority.config -1; " +
                                        "setprop persist.vendor.bt.aac_vbr_frm_ctl.enabled true; " +
                                        "setprop qcom.hw.aac.encoder true 2>/dev/null || true; " +
                                        "setprop vendor.audio.hw.aac.encoder false 2>/dev/null || true; " +
                                        "setprop vendor.audio.offload.multiaac.enable true 2>/dev/null || true; echo BT_AAC_TUNED",
                                    asRoot = false,
                                ),
                            )
                        },
                    )
                }

                WatchTweakCategory.ADB_SYSTEM -> {
                    WatchTweakItem(
                        title = "Prevent ADB Authorization Revocation",
                        summary = "Sets adb_allowed_connection_time = 0 & disables ADB/ART install verification",
                        enabled = watchCommandReady,
                        onApply = {
                            onAction(
                                AppUiAction.RunWatchAdbCommand(
                                    "settings put global development_settings_enabled 1; " +
                                        "settings put global adb_enabled 1; " +
                                        "settings put global adb_allowed_connection_time 0; " +
                                        "settings put global verifier_verify_adb_installs 0; " +
                                        "settings put global art_verifier_verify_debuggable 0; " +
                                        "settings put global debug_app null; echo ADB_AUTH_LOCKED",
                                    asRoot = true,
                                ),
                            )
                        },
                    )
                    WatchTweakItem(
                        title = "Enable Network ADB (Port 5555)",
                        summary = "Sets service.adb.tcp.port=5555 & persist.service.adb.enable=1",
                        enabled = watchCommandReady,
                        onApply = {
                            onAction(
                                AppUiAction.RunWatchAdbCommand(
                                    "setprop service.adb.tcp.port 5555; setprop persist.service.adb.enable 1; echo ADB_5555_ON",
                                    asRoot = true,
                                ),
                            )
                        },
                    )
                    WatchTweakItem(
                        title = "Misc System & Storage Tweaks",
                        summary = "Disables stay-on-plugged/low-power trigger/storage threshold & fixes /data/local/tmp perms",
                        enabled = watchCommandReady,
                        onApply = {
                            onAction(
                                AppUiAction.RunWatchAdbCommand(
                                    "rm -rf /data/system/xedge 2>/dev/null || true; " +
                                        "settings put global stay_on_while_plugged_in 0; " +
                                        "settings put secure charging_sounds_enabled 0; " +
                                        "settings put global low_power_trigger_level 0; " +
                                        "settings put system font_scale 1.0; " +
                                        "settings put system shown_max_brightness_dialog 0; " +
                                        "settings put global sms_short_code_confirmation false; " +
                                        "settings put global sms_outgoing_check_max_count 2147483647; " +
                                        "settings put global sms_outgoing_check_interval_ms 1; " +
                                        "settings put global tether_supported true; " +
                                        "settings put global sys_storage_threshold_percentage 0; " +
                                        "settings put global sys_storage_threshold_max_bytes 0; " +
                                        "chmod -Rf 771 /data/local/tmp && chown shell /data/local/tmp/ && chgrp shell /data/local/tmp && " +
                                        "chcon -R u:object_r:shell_data_file:s0 /data/local/tmp 2>/dev/null || true; echo MISC_TWEAKS_APPLIED",
                                    asRoot = true,
                                ),
                            )
                        },
                    )
                }
            }

            TextButton(
                text = "Close",
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun WatchTweakItem(
    title: String,
    summary: String,
    enabled: Boolean,
    onApply: () -> Unit,
) {
    val colors = WearBridgeTheme.colors
    val type = WearBridgeTheme.typography
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(text = title, style = type.body, color = colors.inkPrimary)
            Text(text = summary, style = type.caption, color = colors.inkSecondary)
        }
        ToolkitCommandChip(
            text = "Apply",
            enabled = enabled,
            onClick = onApply,
        )
    }
}

private fun argsObj(vararg pairs: Pair<String, Any>): String {
    return buildString(128) {
        append('{')
        pairs.forEachIndexed { idx, (key, value) ->
            PureJson.appendKey(this, key, first = idx == 0)
            when (value) {
                is Boolean -> append(value)
                is Number -> append(value)
                else -> PureJson.appendString(this, value.toString())
            }
        }
        append('}')
    }
}
