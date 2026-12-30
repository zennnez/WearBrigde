package com.alfred.wearbridge.ui.system

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.alfred.wearbridge.presentation.AppUiAction
import com.alfred.wearbridge.presentation.AppUiState
import com.alfred.wearbridge.ui.compat.EnvironmentReadinessHeroCard
import com.alfred.wearbridge.ui.compat.HookCompatOverviewCard
import com.alfred.wearbridge.ui.compat.SupportedAppMatrixSection
import com.alfred.wearbridge.ui.components.BridgeActionRow
import com.alfred.wearbridge.ui.components.CardDivider
import com.alfred.wearbridge.ui.components.ConfirmDialog
import com.alfred.wearbridge.ui.components.SectionHeader
import com.alfred.wearbridge.ui.components.SurfaceCard
import com.alfred.wearbridge.ui.theme.WearBridgeTheme
import com.alfred.wearbridge.ui.theme.WearBridgeTokens

/**
 * Unified Environment & Software Adaptation workbench:
 * - Top device profile & readiness KPI hero card ([EnvironmentReadinessHeroCard])
 * - 3-group software adaptation range & installed version comparison matrix ([SupportedAppMatrixSection])
 * - Galaxy Watch + LSPosed framework utilities and DND permission controls
 */
@Composable
fun EnvironmentToolsSection(
    state: AppUiState,
    onAction: (AppUiAction) -> Unit,
    onOpenSetup: () -> Unit,
    modifier: Modifier = Modifier,
    onInspectCompatPackage: (String) -> Unit = {},
) {
    val colors = WearBridgeTheme.colors
    val report = state.environment.report
    val rootOk = state.isRootGranted
    val canRoot = state.canRunRoot
    val rootHint = if (rootOk) null else "Requires Root"
    val dndReady = report.dndOk
    val adaptation = state.adaptationState
    var showTransferGuide by remember { mutableStateOf(false) }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(WearBridgeTokens.SectionGap),
    ) {
        EnvironmentReadinessHeroCard(
            state = state,
            onAction = onAction,
            onOpenSetup = onOpenSetup,
        )

        if (adaptation != null) {
            SupportedAppMatrixSection(
                adaptation = adaptation,
                hookCompat = state.hookCompat,
                isModuleActive = state.isModuleActive,
                onAction = onAction,
                onInspectApp = { appId -> onAction(AppUiAction.InspectSupportedApp(appId)) },
            )
        } else {
            HookCompatOverviewCard(
                compat = state.hookCompat,
                isModuleActive = state.isModuleActive,
                onAction = onAction,
                onInspectPackage = onInspectCompatPackage,
            )
        }

        Column {
            SectionHeader(
                title = "Watch & Framework Tools",
                subtitle = report.pluginVersion?.let { "Plugin $it" },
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
                CardDivider()
                BridgeActionRow(
                    title = "Transfer Watch to New Phone",
                    summary = "Wear OS 4+ migration & Root Bluedroid steps",
                    onClick = { showTransferGuide = true },
                )
                CardDivider()
                BridgeActionRow(
                    title = "Backup Watch Pairing (Root)",
                    summary = rootHint ?: "Saves bluedroid + BT + Wearable/plugin data",
                    summaryMaxLines = 2,
                    enabled = canRoot,
                    onClick = { onAction(AppUiAction.BackupWatchTransferState) },
                )
                CardDivider()
                BridgeActionRow(
                    title = "Restore Watch Pairing (Root)",
                    summary = rootHint ?: "Restores bluedroid + BT + Wearable/plugin data",
                    summaryMaxLines = 2,
                    enabled = canRoot,
                    onClick = { onAction(AppUiAction.RestoreWatchTransferState) },
                )
                CardDivider()
                BridgeActionRow(
                    title = "Open LSPosed Manager",
                    summary = rootHint,
                    summaryMaxLines = 1,
                    enabled = canRoot,
                    onClick = { onAction(AppUiAction.OpenLsposedManager) },
                )
            }
        }

        Column {
            SectionHeader(
                title = "DND & Core Permissions",
                badgeText = when {
                    dndReady -> "Granted"
                    state.isChecked -> "Needed"
                    else -> null
                },
                badgeContentColor = if (dndReady) colors.onSuccessContainer else colors.onWarningContainer,
                badgeContainerColor = if (dndReady) colors.successContainer else colors.warningContainer,
            )
            Spacer(Modifier.height(WearBridgeTokens.SectionHeaderGap))
            SurfaceCard {
                BridgeActionRow(
                    title = "Grant DND Access\u00A0(Root)",
                    summary = rootHint,
                    summaryMaxLines = 1,
                    enabled = canRoot,
                    onClick = { onAction(AppUiAction.GrantDndAccess) },
                )
                CardDivider()
                BridgeActionRow(
                    title = "System DND Settings",
                    summary = null,
                    onClick = { onAction(AppUiAction.OpenDndSettings) },
                )
            }
        }
    }

    if (showTransferGuide) {
        ConfirmDialog(
            title = "Transfer Watch Without Reset",
            message = "Option A — Built-in Wear OS 4+ Transfer:\n" +
                "1. Watch: Settings → General → Transfer watch to new phone.\n" +
                "2. Sign in to the SAME Google Account on the new phone & open Galaxy Wearable (keep Wearable Feature Unlock on).\n" +
                "3. Never tap Reset/Unpair if an error pops up mid-transfer; restart Watch Plugin if watch faces hang.\n\n" +
                "Option B — Automated Root Bluedroid + GMS Backup/Restore (same phone / ROM change / Wear OS 3):\n" +
                "1. Tap Backup Watch Pairing (Root) — WearBridge automatically puts the watch in Airplane Mode if WatchLink or Wireless ADB is connected, then backs up Bluedroid, bt_conf.bak, GMS Wear DBs (node.db), Android/data, and Samsung BT/Accessory packages.\n" +
                "2. On the new ROM/phone, sign in to the same Google Account first, then tap Restore Watch Pairing (Root).\n" +
                "3. WearBridge clears GMS conflicts, restores pairing + GMS node keys, brings the watch back online if ADB/WatchLink is ready, and restarts the BT stack.",
            confirmText = "Open Wearable",
            dismissText = "Close",
            onConfirm = {
                showTransferGuide = false
                onAction(AppUiAction.OpenWearable)
            },
            onDismiss = { showTransferGuide = false },
        )
    }
}
