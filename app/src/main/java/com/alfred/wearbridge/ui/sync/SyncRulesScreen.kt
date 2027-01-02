package com.alfred.wearbridge.ui.sync

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import com.alfred.wearbridge.core.config.SyncConfig
import com.alfred.wearbridge.core.contract.PackageNames
import com.alfred.wearbridge.presentation.AppUiAction
import com.alfred.wearbridge.presentation.AppUiState
import com.alfred.wearbridge.ui.components.CalloutTone
import com.alfred.wearbridge.ui.components.InlineCallout
import com.alfred.wearbridge.ui.components.InstrumentSwitch
import com.alfred.wearbridge.ui.components.PageContainer
import com.alfred.wearbridge.ui.components.PillarHeaderCard
import com.alfred.wearbridge.ui.components.SegmentedTabBar
import com.alfred.wearbridge.ui.components.WearBridgeIcons
import com.alfred.wearbridge.ui.theme.WearBridgeTheme
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Info

/**
 * Legacy secondary module enum retained for navigation state compatibility with [WearBridgeAppRoot].
 */
enum class LinkModule(val title: String) {
    DND_SLEEP("DND & Sleep Sync"),
    MODES_AUTO_MUTE("Theater & Wearing Mute"),
    ALARM_SYNC("Two-Way Alarm Sync"),
    CLOCK_CALENDAR("Timer, World Clock & Calendar"),
}

/**
 * Device Linkage segmented settings screen:
 * - Segment 0 (`DND & Modes`): clean master toggle, Watch -> Phone, Phone -> Watch, Theater & Wearing auto-mute.
 * - Segment 1 (`Clock & Calendar` on adapted clock hosts / `Calendar Plus` on other Android ROMs):
 *   Xiaomi DeskClock alarm/timer/world-clock sync (hidden when unavailable) + universal Calendar enhancement.
 */
@Composable
fun SyncRulesScreen(
    state: AppUiState,
    contentPadding: PaddingValues,
    scrollBehavior: ScrollBehavior,
    onAction: (AppUiAction) -> Unit,
    onOpenSetup: () -> Unit,
    onInspectCompatPackage: (String) -> Unit = {},
    selectedSegment: Int = 0,
    onSelectSegment: (Int) -> Unit = {},
    @Suppress("UNUSED_PARAMETER") activeModule: LinkModule? = null,
    @Suppress("UNUSED_PARAMETER") onOpenModule: (LinkModule) -> Unit = {},
) {
    val config = state.config
    val hasAdaptedClock = state.hasAdaptedClock
    val segmentTitles = listOf("DND & Modes", if (hasAdaptedClock) "Clock & Calendar" else "Calendar Plus")
    val resolvedSegment = when {
        activeModule == LinkModule.ALARM_SYNC || activeModule == LinkModule.CLOCK_CALENDAR -> 1
        activeModule == LinkModule.DND_SLEEP || activeModule == LinkModule.MODES_AUTO_MUTE -> 0
        else -> selectedSegment.coerceIn(0, segmentTitles.lastIndex)
    }

    val deskClockCompat = if (hasAdaptedClock) {
        state.hookCompat.packageSummary(PackageNames.DESKCLOCK)
    } else {
        null
    }
    val deskClockMissingScope = hasAdaptedClock &&
        deskClockCompat != null &&
        deskClockCompat.installed &&
        deskClockCompat.inLspScope == false

    PageContainer(
        contentPadding = contentPadding,
        scrollBehavior = scrollBehavior,
    ) {
        item(key = "sync_segment_bar") {
            SegmentedTabBar(
                tabs = segmentTitles,
                selectedIndex = resolvedSegment,
                onSelect = onSelectSegment,
            )
        }

        if (state.isChecked && !state.isModuleActive) {
            item(key = "inactive_warning") {
                InlineCallout(
                    text = "Module inactive. Enable it in LSPosed and reboot your phone.",
                    tone = CalloutTone.DANGER,
                    icon = MiuixIcons.Info,
                    actionLabel = "Check",
                    onAction = onOpenSetup,
                )
            }
        }

        if (resolvedSegment == 0) {
            item(key = "dnd_master_header") {
                DndMasterHeaderCard(
                    config = config,
                    onAction = onAction,
                )
            }

            item(key = "watch_to_phone") {
                WatchToPhoneCard(
                    config = config,
                    hookCompat = state.hookCompat,
                    onAction = onAction,
                    onInspectCompatPackage = onInspectCompatPackage,
                )
            }

            item(key = "phone_to_watch") {
                PhoneToWatchCard(
                    config = config,
                    canRunRoot = state.canRunRoot,
                    rootGranted = state.isRootGranted,
                    hookCompat = state.hookCompat,
                    mirrorPhoneNotifications = state.watchHook.mirrorPhoneNotifications,
                    onAction = onAction,
                    onInspectCompatPackage = onInspectCompatPackage,
                )
            }

            item(key = "modes_auto_mute") {
                ModesAutoMuteCard(
                    config = config,
                    telemetry = state.watchTelemetry,
                    hookCompat = state.hookCompat,
                    onAction = onAction,
                    onInspectCompatPackage = onInspectCompatPackage,
                )
            }

            item(key = "sync_extras") {
                SyncExtrasCard(
                    config = config,
                    onAction = onAction,
                )
            }
        } else {
            if (deskClockMissingScope) {
                item(key = "clock_scope_callout") {
                    InlineCallout(
                        text = "Xiaomi Clock is not in the LSPosed scope yet. Enable it and reboot to take effect.",
                        tone = CalloutTone.WARNING,
                        icon = MiuixIcons.Info,
                        actionLabel = if (state.isModuleActive) "Request Scope" else null,
                        onAction = { onAction(AppUiAction.RequestLspScope(PackageNames.DESKCLOCK)) },
                    )
                }
            }

            if (hasAdaptedClock) {
                item(key = "alarm_sync_card") {
                    AlarmSyncCard(
                        config = config,
                        canRunRoot = state.canRunRoot,
                        rootGranted = state.isRootGranted,
                        hookCompat = state.hookCompat,
                        onAction = onAction,
                        onInspectCompatPackage = onInspectCompatPackage,
                    )
                }
            }

            item(key = "clock_calendar_card") {
                ClockCalendarCard(
                    config = config,
                    showClockSync = hasAdaptedClock,
                    hookCompat = state.hookCompat,
                    onAction = onAction,
                    onInspectCompatPackage = onInspectCompatPackage,
                )
            }
        }
    }
}

@Composable
private fun DndMasterHeaderCard(
    config: SyncConfig,
    onAction: (AppUiAction) -> Unit,
) {
    val colors = WearBridgeTheme.colors

    PillarHeaderCard(
        title = "DND & Sleep Sync",
        subtitle = if (config.syncEnabled) {
            "Master switch is on; syncing automatically per rules below"
        } else {
            "All two-way DND & Sleep sync is paused"
        },
        icon = WearBridgeIcons.MoonSleep,
        accentColor = if (config.syncEnabled) colors.primary else colors.inkTertiary,
        accentContainer = if (config.syncEnabled) colors.primaryContainer else colors.well,
        trailing = {
            InstrumentSwitch(
                checked = config.syncEnabled,
                onCheckedChange = { checked ->
                    onAction(AppUiAction.UpdateConfig { it.copy(syncEnabled = checked) })
                },
            )
        },
    )
}
