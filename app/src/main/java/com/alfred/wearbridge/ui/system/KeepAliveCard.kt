package com.alfred.wearbridge.ui.system

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.alfred.wearbridge.core.contract.PackageNames
import com.alfred.wearbridge.data.environment.CheckItem
import com.alfred.wearbridge.data.keepalive.KeepAliveConfig
import com.alfred.wearbridge.data.keepalive.KeepAliveTargetTier
import com.alfred.wearbridge.data.keepalive.TargetKeepAliveStatus
import com.alfred.wearbridge.presentation.AppUiAction
import com.alfred.wearbridge.presentation.AppUiState
import com.alfred.wearbridge.ui.components.ActionChip
import com.alfred.wearbridge.ui.components.BridgeActionRow
import com.alfred.wearbridge.ui.components.BridgeSwitchRow
import com.alfred.wearbridge.ui.components.CalloutTone
import com.alfred.wearbridge.ui.components.CardDivider
import com.alfred.wearbridge.ui.components.ChoiceChipsRow
import com.alfred.wearbridge.ui.components.ChoiceOption
import com.alfred.wearbridge.ui.components.ConfirmDialog
import com.alfred.wearbridge.ui.components.InlineCallout
import com.alfred.wearbridge.ui.components.MicroBadge
import com.alfred.wearbridge.ui.components.SectionHeader
import com.alfred.wearbridge.ui.components.StatusPill
import com.alfred.wearbridge.ui.components.SurfaceCard
import com.alfred.wearbridge.ui.components.TonalWell
import com.alfred.wearbridge.ui.theme.WearBridgeTheme
import com.alfred.wearbridge.ui.theme.WearBridgeTokens
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Info
import top.yukonga.miuix.kmp.icon.extended.Refresh
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val GuardIntervalOptions = KeepAliveConfig.GUARD_INTERVAL_CHOICES.map { (minutes, label) ->
    ChoiceOption(minutes, label)
}

private val keepAliveTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm")

/**
 * Root Process Keep-Alive Guardian console:
 * - Top KPI strip (Running / OOM Guard / Frozen) + action bar (Run Keep-Alive / Refresh / Restore Defaults)
 * - Managed process live status cards with Doze Whitelist / Bucket / adj -700 pills
 * - Guard policy configuration switches (5 switches + patrol interval) with full summaries
 * - System battery & autostart shortcut card
 */
@Composable
fun KeepAliveCard(
    state: AppUiState,
    onAction: (AppUiAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = WearBridgeTheme.colors
    val type = WearBridgeTheme.typography
    val report = state.environment.report
    val ka = state.keepAlive
    val config = ka.config
    val rootOk = state.isRootGranted
    val canRoot = state.canRunRoot
    val rootHint = if (rootOk) null else "Requires Root"
    val batteryOkCount = listOf(CheckItem.BATTERY_APP, CheckItem.BATTERY_PLUGIN)
        .count { report[it] == true }
    var showRestoreConfirm by remember { mutableStateOf(false) }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(WearBridgeTokens.SectionGap),
    ) {
        // Top 3-metric KPI strip + action bar
        SurfaceCard(
            cornerRadius = WearBridgeTokens.CardRadius,
            borderColor = if (ka.frozenCount > 0) {
                colors.warning.copy(alpha = if (colors.isDark) 0.36f else 0.28f)
            } else {
                Color.Transparent
            },
            contentPadding = PaddingValues(16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                GuardianKpiTile(
                    label = "Running",
                    value = if (rootOk && ka.totalCount > 0) "${ka.runningCount}/${ka.totalCount}" else "--",
                    valueColor = when {
                        !rootOk || ka.totalCount == 0 -> colors.inkTertiary
                        ka.allCoreRunning -> colors.onSuccessContainer
                        else -> colors.inkPrimary
                    },
                    modifier = Modifier.weight(1f),
                )
                GuardianKpiTile(
                    label = "OOM\u00A0Guard",
                    value = if (rootOk && ka.totalCount > 0) "${ka.oomProtectedCount}/${ka.totalCount}" else "--",
                    valueColor = when {
                        !rootOk || ka.totalCount == 0 -> colors.inkTertiary
                        ka.oomProtectedCount > 0 -> colors.primary
                        else -> colors.inkSecondary
                    },
                    modifier = Modifier.weight(1f),
                )
                GuardianKpiTile(
                    label = "Frozen",
                    value = if (rootOk && ka.totalCount > 0) "${ka.frozenCount}" else "--",
                    valueColor = when {
                        !rootOk || ka.totalCount == 0 -> colors.inkTertiary
                        ka.frozenCount > 0 -> colors.onWarningContainer
                        else -> colors.onSuccessContainer
                    },
                    modifier = Modifier.weight(1f),
                )
            }

            Spacer(Modifier.height(12.dp))

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                ActionChip(
                    text = "Run Keep-Alive",
                    prominent = rootOk,
                    enabled = canRoot,
                    accentColor = colors.primary,
                    onClick = { onAction(AppUiAction.ApplyKeepAliveNow) },
                )
                ActionChip(
                    text = if (ka.isLoading) "Refreshing…" else "Refresh",
                    icon = MiuixIcons.Refresh,
                    enabled = rootOk && !ka.isLoading,
                    accentColor = colors.inkSecondary,
                    onClick = { onAction(AppUiAction.RefreshKeepAliveStatus) },
                )
                ActionChip(
                    text = "Restore Defaults",
                    enabled = canRoot,
                    accentColor = colors.danger,
                    onClick = { showRestoreConfirm = true },
                )
            }
        }

        // Managed process live status cards
        Column {
            SectionHeader(
                title = "Managed Process Live Status",
                trailing = {
                    if (ka.isLoading) {
                        InfiniteProgressIndicator(modifier = Modifier.size(16.dp))
                    } else if (ka.lastRunAt > 0L) {
                        Text(
                            text = "Last ${formatKeepAliveTime(ka.lastRunAt)}",
                            style = type.monoMeta,
                            color = colors.inkTertiary,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
            )
            Spacer(Modifier.height(WearBridgeTokens.SectionHeaderGap))
            SurfaceCard(
                contentPadding = PaddingValues(16.dp),
                borderColor = if (ka.frozenCount > 0) {
                    colors.warning.copy(alpha = if (colors.isDark) 0.36f else 0.28f)
                } else {
                    Color.Transparent
                },
            ) {
                if (!rootOk) {
                    Text(
                        text = "Grant Root access to view process status and apply keep-alive",
                        style = type.cardSummary,
                        color = colors.inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else if (!ka.hasChecked && ka.isLoading) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        InfiniteProgressIndicator(modifier = Modifier.size(16.dp))
                        Text(
                            text = "Checking process status…",
                            style = type.cardSummary,
                            color = colors.inkSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                } else if (ka.targets.isEmpty()) {
                    Text(
                        text = "Tap \"Refresh\" above to start checking",
                        style = type.cardSummary,
                        color = colors.inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else {
                    ka.targets.forEachIndexed { index, status ->
                        if (index > 0) {
                            Spacer(Modifier.height(12.dp))
                            CardDivider(inset = 0.dp)
                            Spacer(Modifier.height(12.dp))
                        }
                        TargetStatusRow(status = status)
                    }
                }

                if (ka.lastRunAt > 0L) {
                    val statusTint = when (ka.lastRunOk) {
                        true -> colors.success
                        false -> colors.danger
                        null -> colors.inkSecondary
                    }
                    Spacer(Modifier.height(12.dp))
                    CardDivider(inset = 0.dp)
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .background(statusTint, CircleShape),
                        )
                        Text(
                            text = formatKeepAliveTime(ka.lastRunAt),
                            style = type.monoMeta,
                            color = statusTint,
                            maxLines = 1,
                            softWrap = false,
                        )
                        Text(
                            text = ka.lastRunSummary?.takeIf { it.isNotBlank() }
                                ?: if (ka.lastRunOk == false) "Keep-alive execution error" else "Keep-alive applied",
                            modifier = Modifier.weight(1f),
                            style = type.caption,
                            color = statusTint,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        // Guard policy configuration switches
        Column {
            SectionHeader(
                title = "Guard Policy Configuration",
                badgeText = if (!rootOk) "Root" else null,
                badgeContentColor = colors.onWarningContainer,
                badgeContainerColor = colors.warningContainer,
            )
            Spacer(Modifier.height(WearBridgeTokens.SectionHeaderGap))
            SurfaceCard {
                BridgeSwitchRow(
                    title = "Enable Root Keep-Alive Guard",
                    summary = "Auto-configure battery whitelist, anti-freeze, and periodic patrol",
                    summaryMaxLines = 1,
                    checked = config.enabled,
                    onCheckedChange = { checked ->
                        onAction(AppUiAction.UpdateKeepAliveConfig { it.copy(enabled = checked) })
                    },
                )
                CardDivider()
                BridgeSwitchRow(
                    title = "OOM\u00A0${KeepAliveConfig.TARGET_OOM_ADJ} Process Protection",
                    summary = "Reduce likelihood of being killed by system memory reclamation",
                    summaryMaxLines = 1,
                    checked = config.protectOom,
                    enabled = config.enabled,
                    onCheckedChange = { checked ->
                        onAction(AppUiAction.UpdateKeepAliveConfig { it.copy(protectOom = checked) })
                    },
                )
                CardDivider()
                BridgeSwitchRow(
                    title = "Headless Watch Plugin Revive",
                    summary = "Silently wake the plugin in the background if it exits",
                    summaryMaxLines = 1,
                    checked = config.autoRevivePlugin,
                    enabled = config.enabled,
                    onCheckedChange = { checked ->
                        onAction(AppUiAction.UpdateKeepAliveConfig { it.copy(autoRevivePlugin = checked) })
                    },
                )
                CardDivider()
                BridgeSwitchRow(
                    title = "Apply Keep-Alive on Boot",
                    summary = null,
                    checked = config.applyOnBoot,
                    enabled = config.enabled,
                    onCheckedChange = { checked ->
                        onAction(AppUiAction.UpdateKeepAliveConfig { it.copy(applyOnBoot = checked) })
                    },
                )
                CardDivider()
                val extendedAppNames = buildList {
                    add("Samsung Health")
                    if (state.showHealthBridge) add("Mi Fitness")
                    if (state.hasAdaptedClock) add("Xiaomi Clock")
                }.joinToString(", ")
                BridgeSwitchRow(
                    title = "Also Keep Extended Apps Alive",
                    summary = "Also protect $extendedAppNames",
                    summaryMaxLines = 1,
                    checked = config.includeExtendedApps,
                    enabled = config.enabled,
                    onCheckedChange = { checked ->
                        onAction(AppUiAction.UpdateKeepAliveConfig { it.copy(includeExtendedApps = checked) })
                    },
                )
                CardDivider()
                ChoiceChipsRow(
                    title = "Patrol Interval",
                    summary = null,
                    options = GuardIntervalOptions,
                    selected = config.guardIntervalMin,
                    enabled = config.enabled,
                    accentColor = colors.primary,
                    onSelect = { minutes ->
                        onAction(AppUiAction.UpdateKeepAliveConfig { it.copy(guardIntervalMin = minutes) })
                    },
                )
            }
        }

        // System battery & optional vendor autostart shortcut card
        Column {
            SectionHeader(
                title = if (state.showAutostartEntry) "System Battery & Autostart" else "System Battery & Background",
                badgeText = if (batteryOkCount == 2) "Optimized" else null,
                badgeContentColor = colors.onSuccessContainer,
                badgeContainerColor = colors.successContainer,
            )
            Spacer(Modifier.height(WearBridgeTokens.SectionHeaderGap))
            if (state.isColorOsRom) {
                InlineCallout(
                    text = "ColorOS / realme UI's tombstone freezer (OplusHansManager) may freeze the watch plugin and Samsung Health within seconds of going to the background, delaying health sync or voice memo transfers. Please enable \"Allow background activity + Allow autostart + Allow associated startup + Doze whitelist\" for the apps below, and enable \"Also Keep Extended Apps Alive\" above.",
                    tone = CalloutTone.INFO,
                    icon = MiuixIcons.Info,
                )
                Spacer(Modifier.height(WearBridgeTokens.CardGap))
            }
            val colorOsBatteryHint = if (state.isColorOsRom) {
                "Enable \"Allow background activity\" in Battery usage"
            } else {
                null
            }
            val showSHealthShortcut = state.isColorOsRom ||
                state.hookCompat.packageSummary(PackageNames.SHEALTH)?.installed == true ||
                ka.targets.any { it.target.packageName == PackageNames.SHEALTH }
            SurfaceCard {
                BridgeActionRow(
                    title = "Add to Battery Whitelist",
                    summary = rootHint,
                    summaryMaxLines = 1,
                    enabled = canRoot,
                    onClick = { onAction(AppUiAction.ApplyBatteryWhitelist) },
                )
                CardDivider()
                BridgeActionRow(
                    title = "WearBridge Battery & Background",
                    summary = colorOsBatteryHint,
                    summaryMaxLines = 1,
                    onClick = {
                        onAction(AppUiAction.OpenBatteryConfig(PackageNames.MODULE, "WearBridge"))
                    },
                )
                CardDivider()
                BridgeActionRow(
                    title = "Watch Plugin Battery & Background",
                    summary = colorOsBatteryHint,
                    summaryMaxLines = 1,
                    onClick = {
                        onAction(
                            AppUiAction.OpenBatteryConfig(
                                report.pluginPackage,
                                "Galaxy Wearable Plugin",
                            ),
                        )
                    },
                )
                if (showSHealthShortcut) {
                    CardDivider()
                    BridgeActionRow(
                        title = "Samsung Health Battery & Background",
                        summary = colorOsBatteryHint,
                        summaryMaxLines = 1,
                        onClick = {
                            onAction(
                                AppUiAction.OpenBatteryConfig(
                                    PackageNames.SHEALTH,
                                    "Samsung Health",
                                ),
                            )
                        },
                    )
                }
                if (state.showAutostartEntry) {
                    CardDivider()
                    BridgeActionRow(
                        title = "Autostart Management",
                        summary = if (state.isColorOsRom) {
                            "Enable autostart for WearBridge, Watch Plugin, and Samsung Health"
                        } else {
                            null
                        },
                        summaryMaxLines = 1,
                        onClick = { onAction(AppUiAction.OpenAutostart) },
                    )
                }
                if (state.showAssociateStartEntry) {
                    CardDivider()
                    BridgeActionRow(
                        title = "Associated Startup",
                        summary = if (state.isColorOsRom) {
                            "Allow WearBridge, Watch Plugin, and Samsung Health to launch each other's services and providers in the background"
                        } else {
                            null
                        },
                        summaryMaxLines = 2,
                        onClick = { onAction(AppUiAction.OpenAssociateStart) },
                    )
                }
            }
        }
    }

    ConfirmDialog(
        show = showRestoreConfirm,
        title = "Restore System Defaults?",
        summary = "This will disable the Root keep-alive guard and reset Doze whitelist, standby buckets, and background AppOps for managed apps to system defaults (running processes will not be killed).",
        confirmText = "Restore",
        onConfirm = {
            showRestoreConfirm = false
            onAction(AppUiAction.RestoreKeepAliveDefaults)
        },
        onDismiss = { showRestoreConfirm = false },
    )
}

@Composable
private fun GuardianKpiTile(
    label: String,
    value: String,
    valueColor: Color,
    modifier: Modifier = Modifier,
) {
    val colors = WearBridgeTheme.colors
    val type = WearBridgeTheme.typography
    TonalWell(
        modifier = modifier,
        cornerRadius = WearBridgeTokens.WellRadius,
        containerColor = colors.well,
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 12.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = value,
                style = type.metricValue,
                color = valueColor,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(3.dp))
            Text(
                text = label,
                style = type.caption,
                color = colors.inkSecondary,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun TargetStatusRow(
    status: TargetKeepAliveStatus,
) {
    val colors = WearBridgeTheme.colors
    val type = WearBridgeTheme.typography

    val (pillText, pillFg, pillBg, dotColor) = when {
        status.isFrozen -> Quad(
            "Frozen",
            colors.onWarningContainer,
            colors.warningContainer,
            colors.warning,
        )

        status.isRunning && status.isOomProtected -> Quad(
            "Running · adj ${status.bestOomAdj}",
            colors.onSuccessContainer,
            colors.successContainer,
            colors.success,
        )

        status.isRunning -> Quad(
            "Running · adj ${status.bestOomAdj ?: "?"}",
            colors.onPrimaryContainer,
            colors.primaryContainer,
            colors.primary,
        )

        else -> Quad(
            "Not Running",
            colors.inkTertiary,
            colors.well,
            null,
        )
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = status.target.label,
                        modifier = Modifier.weight(1f, fill = false),
                        style = type.tileTitle,
                        color = colors.inkPrimary,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                    MicroBadge(
                        text = if (status.target.tier == KeepAliveTargetTier.CORE) "Core" else "Extended",
                        contentColor = if (status.target.tier == KeepAliveTargetTier.CORE) {
                            colors.onPrimaryContainer
                        } else {
                            colors.inkSecondary
                        },
                        containerColor = if (status.target.tier == KeepAliveTargetTier.CORE) {
                            colors.primaryContainer
                        } else {
                            colors.well
                        },
                    )
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    text = status.target.packageName,
                    style = type.monoMeta,
                    color = colors.inkTertiary,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            StatusPill(
                text = pillText,
                contentColor = pillFg,
                containerColor = pillBg,
                dotColor = dotColor,
            )
        }

        Spacer(Modifier.height(8.dp))

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            MicroBadge(
                text = if (status.inDozeWhitelist) "Doze Whitelisted" else "Not Whitelisted",
                contentColor = if (status.inDozeWhitelist) colors.onSuccessContainer else colors.onWarningContainer,
                containerColor = if (status.inDozeWhitelist) colors.successContainer else colors.warningContainer,
            )
            MicroBadge(
                text = status.standbyBucket.label,
                contentColor = if (status.standbyBucket.isOptimal) colors.onPrimaryContainer else colors.onWarningContainer,
                containerColor = if (status.standbyBucket.isOptimal) colors.primaryContainer else colors.warningContainer,
            )
            MicroBadge(
                text = if (status.backgroundAllowed) "BG Allowed" else "BG Restricted",
                contentColor = if (status.backgroundAllowed) colors.onSuccessContainer else colors.onWarningContainer,
                containerColor = if (status.backgroundAllowed) colors.successContainer else colors.warningContainer,
            )
            if (status.processes.size > 1) {
                MicroBadge(
                    text = "${status.processes.size} procs",
                    contentColor = colors.inkSecondary,
                    containerColor = colors.well,
                )
            }
        }
    }
}

private data class Quad<A, B, C, D>(
    val first: A,
    val second: B,
    val third: C,
    val fourth: D,
)

private fun formatKeepAliveTime(epochMs: Long): String {
    return keepAliveTimeFormatter.format(
        Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()),
    )
}
