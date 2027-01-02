package com.alfred.wearbridge.ui.extensions

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.alfred.wearbridge.core.config.SyncConfig
import com.alfred.wearbridge.core.contract.PackageNames
import com.alfred.wearbridge.presentation.AppUiAction
import com.alfred.wearbridge.presentation.AppUiState
import com.alfred.wearbridge.ui.compat.CompatAwareSwitchPreference
import com.alfred.wearbridge.ui.compat.compatStatePillColors
import com.alfred.wearbridge.ui.components.BridgeActionRow
import com.alfred.wearbridge.ui.components.CardDivider
import com.alfred.wearbridge.ui.components.ConfirmDialog
import com.alfred.wearbridge.ui.components.SectionHeader
import com.alfred.wearbridge.ui.components.SurfaceCard
import com.alfred.wearbridge.ui.theme.WearBridgeTheme
import com.alfred.wearbridge.ui.theme.WearBridgeTokens
import top.yukonga.miuix.kmp.basic.Text

/**
 * Unified Samsung Ecosystem Unlock suite (Segment 0: "Unlock").
 * Organizes all 9 unlock switches into 3 clean, aligned Miuix cards:
 * 1. Galaxy Wearable & Watch Plugin (3 switches + clean management rows)
 * 2. Samsung Health & Health Monitor (4 switches + quiet medical caption)
 * 3. Samsung Pay (2 switches + 5.x Root DB repair aligned on the same left axis)
 */
@Composable
fun UnlockSuiteSection(
    state: AppUiState,
    onAction: (AppUiAction) -> Unit,
    modifier: Modifier = Modifier,
    onInspectCompatPackage: (String) -> Unit = {},
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(WearBridgeTokens.SectionGap),
    ) {
        WearableUnlockSection(
            state = state,
            onAction = onAction,
            onInspectCompatPackage = onInspectCompatPackage,
        )
        HealthUnlockSection(
            state = state,
            onAction = onAction,
            onInspectCompatPackage = onInspectCompatPackage,
        )
        SpayUnlockSection(
            state = state,
            onAction = onAction,
            onInspectCompatPackage = onInspectCompatPackage,
        )
    }
}

@Composable
fun WearableUnlockSection(
    state: AppUiState,
    onAction: (AppUiAction) -> Unit,
    modifier: Modifier = Modifier,
    onInspectCompatPackage: (String) -> Unit = {},
) {
    val colors = WearBridgeTheme.colors
    val type = WearBridgeTheme.typography
    val config = state.config
    val canRoot = state.canRunRoot

    val pluginPkg = state.environment.report.pluginPackage
    val pluginCompat = state.hookCompat.packageSummary(pluginPkg)
    val shortPkgName = pluginPkg.substringAfterLast('.')
    val pluginVersionMeta = buildString {
        append(shortPkgName.ifBlank { pluginPkg })
        val ver = pluginCompat?.versionName?.takeIf { pluginCompat.installed && it.isNotBlank() }
        if (ver != null) {
            append(" v")
            append(ver)
        }
    }
    val pluginCompatPill = pluginCompat?.takeIf { it.installed && it.autoDisabledCount > 0 }?.let {
        compatStatePillColors(it)
    }

    Column(modifier = modifier.fillMaxWidth()) {
        SectionHeader(
            title = "Galaxy Wearable & Watch Plugin",
            badgeText = pluginCompatPill?.label,
            badgeContentColor = pluginCompatPill?.fg ?: colors.primary,
            badgeContainerColor = pluginCompatPill?.bg ?: colors.primaryContainer,
            trailing = if (pluginCompatPill == null) {
                {
                    Text(
                        text = pluginVersionMeta,
                        style = type.caption,
                        color = colors.inkTertiary,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            } else {
                null
            },
        )
        Spacer(Modifier.height(WearBridgeTokens.SectionHeaderGap))
        SurfaceCard {
            CompatAwareSwitchPreference(
                title = "Watch Vendor Spoof",
                summary = "Identify as a Samsung phone to the watch and hide non-Samsung prompts",
                checked = config.watchVendorSpoof,
                hookCompat = state.hookCompat,
                configSwitchKey = SyncConfig.KEY_WATCH_VENDOR_SPOOF,
                onInspectPackage = onInspectCompatPackage,
                onCheckedChange = { enabled ->
                    onAction(AppUiAction.UpdateConfig { it.copy(watchVendorSpoof = enabled) })
                },
            )
            CardDivider()
            CompatAwareSwitchPreference(
                title = "Wearable Feature Unlock",
                summary = "Enable Wallet and Samsung Pay entry points on the watch",
                checked = config.wearableDeviceUnlock,
                hookCompat = state.hookCompat,
                configSwitchKey = SyncConfig.KEY_WEARABLE_DEVICE_UNLOCK,
                onInspectPackage = onInspectCompatPackage,
                onCheckedChange = { enabled ->
                    onAction(AppUiAction.UpdateConfig { it.copy(wearableDeviceUnlock = enabled) })
                },
            )
            CardDivider()
            CompatAwareSwitchPreference(
                title = "Wearable Store Region Unlock",
                summary = "Access global watch faces and Galaxy Store wearable content",
                checked = config.wearableRegionUnlock,
                hookCompat = state.hookCompat,
                configSwitchKey = SyncConfig.KEY_WEARABLE_REGION_UNLOCK,
                onInspectPackage = onInspectCompatPackage,
                onCheckedChange = { enabled ->
                    onAction(AppUiAction.UpdateConfig { it.copy(wearableRegionUnlock = enabled) })
                },
            )
            if (state.isRootGranted) {
                CardDivider()
                BridgeActionRow(
                    title = "Restart Watch Plugin",
                    summary = "Restart the plugin to apply the unlock toggles above immediately",
                    summaryMaxLines = 1,
                    enabled = canRoot,
                    onClick = { onAction(AppUiAction.RestartPlugin) },
                )
            }
            CardDivider()
            BridgeActionRow(
                title = "Open Galaxy Wearable",
                summary = null,
                onClick = { onAction(AppUiAction.OpenWearable) },
            )
        }
    }
}

@Composable
fun HealthUnlockSection(
    state: AppUiState,
    onAction: (AppUiAction) -> Unit,
    modifier: Modifier = Modifier,
    onInspectCompatPackage: (String) -> Unit = {},
) {
    val colors = WearBridgeTheme.colors
    val type = WearBridgeTheme.typography
    val config = state.config

    val shealthCompat = state.hookCompat.packageSummary(PackageNames.SHEALTH)
    val shmCompat = state.hookCompat.packageSummary(PackageNames.SHM)
    val healthAlertCount = (shealthCompat?.autoDisabledCount ?: 0) + (shmCompat?.autoDisabledCount ?: 0)

    Column(modifier = modifier.fillMaxWidth()) {
        SectionHeader(
            title = "Samsung Health & Health Monitor",
            badgeText = if (healthAlertCount > 0) "$healthAlertCount Disabled" else null,
            badgeContentColor = colors.onDangerContainer,
            badgeContainerColor = colors.dangerContainer,
        )
        Spacer(Modifier.height(WearBridgeTokens.SectionHeaderGap))
        SurfaceCard {
            CompatAwareSwitchPreference(
                title = "ECG & BP Region Unlock",
                summary = "Bypass region restrictions in Samsung Health Monitor (SHM)",
                checked = config.shmRegionUnlock,
                hookCompat = state.hookCompat,
                configSwitchKey = SyncConfig.KEY_SHM_REGION_UNLOCK,
                onInspectPackage = onInspectCompatPackage,
                onCheckedChange = { enabled ->
                    onAction(AppUiAction.UpdateConfig { it.copy(shmRegionUnlock = enabled) })
                },
            )
            CardDivider()
            CompatAwareSwitchPreference(
                title = "Bypass Age 22 Gate",
                summary = "Allow accounts under 22 to start BP and ECG onboarding",
                checked = config.unlockShmAgeGate,
                hookCompat = state.hookCompat,
                configSwitchKey = SyncConfig.KEY_UNLOCK_SHM_AGE_GATE,
                onInspectPackage = onInspectCompatPackage,
                onCheckedChange = { enabled ->
                    onAction(AppUiAction.ToggleUnlockShmAgeGate(enabled))
                },
            )
            CardDivider()
            CompatAwareSwitchPreference(
                title = "Samsung Health Region Unlock",
                summary = "Ignore CN account restrictions and hide feature limit prompts",
                checked = config.shealthRegionUnlock,
                hookCompat = state.hookCompat,
                configSwitchKey = SyncConfig.KEY_SHEALTH_REGION_UNLOCK,
                onInspectPackage = onInspectCompatPackage,
                onCheckedChange = { enabled ->
                    onAction(AppUiAction.UpdateConfig { it.copy(shealthRegionUnlock = enabled) })
                },
            )
            CardDivider()
            CompatAwareSwitchPreference(
                title = "Samsung Health Advanced Features",
                summary = "Enable Sleep Coaching+, Heart Health, and Health Connect",
                checked = config.unlockSHealthAdvanced,
                hookCompat = state.hookCompat,
                configSwitchKey = SyncConfig.KEY_UNLOCK_SHEALTH_ADVANCED,
                onInspectPackage = onInspectCompatPackage,
                onCheckedChange = { enabled ->
                    onAction(AppUiAction.ToggleUnlockSHealthAdvanced(enabled))
                },
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = "ECG and blood pressure data are for reference only and do not replace professional medical diagnosis.",
            style = type.caption,
            color = colors.inkTertiary,
            modifier = Modifier.padding(horizontal = 6.dp),
        )
    }
}

@Composable
fun SpayUnlockSection(
    state: AppUiState,
    onAction: (AppUiAction) -> Unit,
    modifier: Modifier = Modifier,
    onInspectCompatPackage: (String) -> Unit = {},
) {
    val colors = WearBridgeTheme.colors
    val config = state.config
    val rootOk = state.isRootGranted
    val canRoot = state.canRunRoot
    var showRepairConfirm by remember { mutableStateOf(false) }

    val spayCompat = state.hookCompat.packageSummary(PackageNames.SPAY_GEAR)
    val spayAlertPill = spayCompat?.takeIf { it.installed && it.autoDisabledCount > 0 }?.let {
        compatStatePillColors(it)
    }
    val watchConnected = state.watchPlugin.connected || state.watchAdb.connected ||
        state.watchHook.moduleInstalled || state.watchTelemetry.connectionType.isConnected

    Column(modifier = modifier.fillMaxWidth()) {
        SectionHeader(
            title = "Samsung Pay & Watch Wallet",
            badgeText = spayAlertPill?.label,
            badgeContentColor = spayAlertPill?.fg ?: colors.onDangerContainer,
            badgeContainerColor = spayAlertPill?.bg ?: colors.dangerContainer,
        )
        Spacer(Modifier.height(WearBridgeTokens.SectionHeaderGap))
        SurfaceCard {
            CompatAwareSwitchPreference(
                title = "Skip Forced Update Check",
                summary = "Prevent mandatory upgrade prompts on launch or card setup",
                checked = config.spayUpdateCheckDisabled,
                hookCompat = state.hookCompat,
                configSwitchKey = SyncConfig.KEY_SPAY_UPDATE_CHECK_DISABLED,
                onInspectPackage = onInspectCompatPackage,
                onCheckedChange = { enabled ->
                    onAction(AppUiAction.UpdateConfig { it.copy(spayUpdateCheckDisabled = enabled) })
                },
            )
            CardDivider()
            CompatAwareSwitchPreference(
                title = "Fix CN Account Sign-In",
                summary = "Resolve missing auth domains and infinite loading on cached accounts",
                checked = config.spaySkipAccountCheck,
                hookCompat = state.hookCompat,
                configSwitchKey = SyncConfig.KEY_SPAY_SKIP_ACCOUNT_CHECK,
                onInspectPackage = onInspectCompatPackage,
                onCheckedChange = { enabled ->
                    onAction(AppUiAction.UpdateConfig { it.copy(spaySkipAccountCheck = enabled) })
                },
            )
            CardDivider()
            BridgeActionRow(
                title = "Fix 5.x Database Crash",
                summary = if (rootOk) {
                    "Create missing tables while preserving existing cards"
                } else {
                    "Root permission required"
                },
                summaryMaxLines = 1,
                enabled = canRoot,
                onClick = { showRepairConfirm = true },
            )
            CardDivider()
            BridgeActionRow(
                title = "Enable Wearable eSIM Test Mode (Root)",
                summary = if (rootOk) {
                    "Patches Wearable eSIM beta flags, turns off Wi-Fi, & opens Wearable"
                } else {
                    "Root permission required"
                },
                summaryMaxLines = 2,
                enabled = canRoot,
                onClick = { onAction(AppUiAction.AutomateEsimSetup(disableWifi = true)) },
            )
            CardDivider()
            BridgeActionRow(
                title = "Restore Phone Wi-Fi (Root)",
                summary = if (rootOk) "Re-enables Wi-Fi after eSIM activation" else "Root permission required",
                summaryMaxLines = 1,
                enabled = canRoot,
                onClick = { onAction(AppUiAction.SetPhoneWifiEnabled(true)) },
            )
            CardDivider()
            BridgeActionRow(
                title = "Setup Google Wallet / Google Pay & NFC",
                summary = if (watchConnected) {
                    "Enables watch NFC & configures Google Wallet / Google Pay"
                } else {
                    "Connect WatchLink or Wireless ADB first"
                },
                summaryMaxLines = 2,
                enabled = watchConnected,
                onClick = { onAction(AppUiAction.SetupWatchGoogleWallet) },
            )
        }
    }

    ConfirmDialog(
        show = showRepairConfirm,
        title = "Repair Samsung Pay Database?",
        summary = "Stops Samsung Pay and creates the missing inbox_message table in spay.db to fix startup crashes after downgrading or installing 5.x. Existing cards and account data are preserved.",
        confirmText = "Start Repair",
        onConfirm = {
            showRepairConfirm = false
            onAction(AppUiAction.RepairSpayDatabase)
        },
        onDismiss = { showRepairConfirm = false },
    )
}
