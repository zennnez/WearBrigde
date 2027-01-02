package com.alfred.wearbridge.ui.extensions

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
 * Watch Companion Tools (Segment 2: "Tools & Plugin", non-root companion features):
 * 1. Watch Companion Enhancements (Voice Recorder boost, ROM/custom recorder auto-archive, remote Camera, Alias)
 * 2. Companion & Migration (Galaxy Wearable launcher, non-root transfer guide)
 *
 * All root-required, Watch ADB, WatchHook, Wallet/eSIM, Firmware, and log options live in the Root tab.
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

    var showExportDirDialog by remember { mutableStateOf(false) }
    var showWatchAliasDialog by remember { mutableStateOf(false) }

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
                CardDivider()
                BridgeActionRow(
                    title = "Watch Display Name Override",
                    summary = config.watchDisplayAlias.ifBlank { "Stock watch name (tap to set custom Galaxy Wearable alias)" },
                    summaryMaxLines = 2,
                    onClick = { showWatchAliasDialog = true },
                )
            }
        }

        Column {
            SectionHeader(
                title = "Galaxy Wearable & Companion",
                subtitle = state.environment.report.pluginVersion?.let { "Plugin $it · Root tools live in Root tab" }
                    ?: "Root tools, ADB & logs live in Root tab",
            )
            Spacer(Modifier.height(WearBridgeTokens.SectionHeaderGap))
            SurfaceCard {
                BridgeActionRow(
                    title = "Open Galaxy Wearable",
                    summary = "Launch companion app (root backup, firmware, ADB, and tweaks moved to Root tab)",
                    summaryMaxLines = 2,
                    onClick = { onAction(AppUiAction.OpenWearable) },
                )
            }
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

    WatchDisplayAliasDialog(
        show = showWatchAliasDialog,
        currentAlias = config.watchDisplayAlias,
        onSave = { alias ->
            showWatchAliasDialog = false
            onAction(AppUiAction.SetWatchDisplayAlias(alias))
        },
        onDismiss = { showWatchAliasDialog = false },
    )
}

@Composable
internal fun Watch4RootGuideDialog(
    show: Boolean,
    adbReady: Boolean,
    onDismiss: () -> Unit,
    onCheckReadiness: () -> Unit,
) {
    ConfirmDialog(
        show = show,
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
            if (adbReady) onCheckReadiness() else onDismiss()
        },
        onDismiss = onDismiss,
    )
}

@Composable
private fun WatchDisplayAliasDialog(
    show: Boolean,
    currentAlias: String,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = WearBridgeTheme.colors
    val type = WearBridgeTheme.typography
    var draft by remember(show, currentAlias) { mutableStateOf(currentAlias) }

    WindowDialog(
        show = show,
        title = "Watch Display Name Override",
        summary = "Overrides the watch alias shown inside Galaxy Wearable (blank = stock name). Restart Watch Plugin to apply.",
        onDismissRequest = onDismiss,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(WearBridgeTokens.ChipShape)
                    .background(colors.well)
                    .border(WearBridgeTokens.HairlineBorder, colors.controlBorder, WearBridgeTokens.ChipShape)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                if (draft.isEmpty()) {
                    Text(
                        text = "e.g. Galaxy Watch4 Classic",
                        style = type.monoMeta,
                        color = colors.inkTertiary,
                        maxLines = 1,
                    )
                }
                BasicTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    singleLine = true,
                    textStyle = type.monoMeta.copy(color = colors.inkPrimary),
                    cursorBrush = SolidColor(colors.primary),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                TextButton(
                    text = "Reset Stock",
                    onClick = { onSave("") },
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    text = "Save",
                    onClick = { onSave(draft.trim()) },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.textButtonColorsPrimary(),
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
