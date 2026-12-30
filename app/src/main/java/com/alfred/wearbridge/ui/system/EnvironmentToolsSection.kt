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
                    summary = "Non-reset Wear OS 4+ migration guide",
                    onClick = { showTransferGuide = true },
                )
                CardDivider()
                BridgeActionRow(
                    title = "Backup Watch Pairing (Root)",
                    summary = rootHint ?: "Saves bluedroid keys + Wearable/plugin data to /sdcard/WearBridge",
                    summaryMaxLines = 2,
                    enabled = canRoot,
                    onClick = { onAction(AppUiAction.BackupWatchTransferState) },
                )
                CardDivider()
                BridgeActionRow(
                    title = "Restore Watch Pairing (Root)",
                    summary = rootHint ?: "Restores bluedroid keys + Wearable/plugin data without watch reset",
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
            title = "Transfer Watch to New Phone",
            message = "1. On the watch (Wear OS 4+ / One UI 5+): Settings → General → Transfer watch to new phone.\n" +
                "2. Sign in with the SAME Google Account on the new non-Samsung phone and open Galaxy Wearable.\n" +
                "3. Keep Wearable Device Unlock enabled so OOBE restore & local backup stay on AOSP-safe paths.\n" +
                "4. Do NOT tap Reset/Unpair if an error dialog appears mid-transfer; if watch faces/tiles hang afterward, run Restart Watch Plugin.\n" +
                "5. Note: Returning to the same phone or transferring without watch-side trigger requires Root backup of /data/misc/bluedroid + GMS + Wearable/plugin data.",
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
