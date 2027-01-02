package com.alfred.wearbridge.ui.sync

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.alfred.wearbridge.core.config.SyncConfig
import com.alfred.wearbridge.data.compat.HookCompatUiState
import com.alfred.wearbridge.presentation.AppUiAction
import com.alfred.wearbridge.service.WearBridgeNotificationListenerService
import com.alfred.wearbridge.ui.compat.CompatAwareSwitchPreference
import com.alfred.wearbridge.ui.components.BridgeActionRow
import com.alfred.wearbridge.ui.components.BridgeSwitchRow
import com.alfred.wearbridge.ui.components.CardDivider
import com.alfred.wearbridge.ui.components.ChoiceChipsRow
import com.alfred.wearbridge.ui.components.ChoiceOption
import com.alfred.wearbridge.ui.components.SectionHeader
import com.alfred.wearbridge.ui.components.SurfaceCard
import com.alfred.wearbridge.ui.theme.WearBridgeTheme
import com.alfred.wearbridge.ui.theme.WearBridgeTokens

private val SuppressWindowOptions = SyncConfig.SUPPRESS_WINDOW_CHOICES.map { ms ->
    val label = if (ms <= 0L) {
        "Off"
    } else {
        "${ms / 1000}s"
    }
    ChoiceOption(ms, label)
}

/** Phone -> Watch reverse DND rules, echo suppression window, and clean plugin restart row. */
@Composable
fun PhoneToWatchCard(
    config: SyncConfig,
    canRunRoot: Boolean,
    rootGranted: Boolean,
    onAction: (AppUiAction) -> Unit,
    modifier: Modifier = Modifier,
    hookCompat: HookCompatUiState = HookCompatUiState(),
    onInspectCompatPackage: ((String) -> Unit)? = null,
    mirrorPhoneNotifications: Boolean = true,
) {
    val colors = WearBridgeTheme.colors
    val context = LocalContext.current
    val notifAccessGranted = WearBridgeNotificationListenerService.isPermissionGranted(context)

    Column(modifier = modifier) {
        SectionHeader(title = "Phone to Watch")
        Spacer(Modifier.height(WearBridgeTokens.SectionHeaderGap))
        SurfaceCard {
            CompatAwareSwitchPreference(
                title = "Sync Phone DND to Watch",
                summary = if (rootGranted) {
                    "Reverse-sync DND to the watch when toggled on the phone"
                } else {
                    "After enabling for the first time, force-stop and reopen the watch plugin"
                },
                checked = config.phoneDndToWatch,
                hookCompat = hookCompat,
                configSwitchKey = SyncConfig.KEY_PHONE_DND_TO_WATCH,
                onInspectPackage = onInspectCompatPackage,
                onCheckedChange = { checked ->
                    onAction(AppUiAction.UpdateConfig { it.copy(phoneDndToWatch = checked) })
                },
            )
            CardDivider()
            ChoiceChipsRow(
                title = "Echo Suppression Window",
                summary = null,
                options = SuppressWindowOptions,
                selected = config.suppressWindowMs,
                enabled = config.phoneDndToWatch,
                accentColor = colors.primary,
                onSelect = { ms ->
                    onAction(AppUiAction.UpdateConfig { it.copy(suppressWindowMs = ms) })
                },
            )
            if (rootGranted) {
                CardDivider()
                BridgeActionRow(
                    title = "Restart Watch Plugin",
                    summary = "Restart the plugin after enabling reverse sync for the first time",
                    summaryMaxLines = 1,
                    enabled = canRunRoot,
                    onClick = { onAction(AppUiAction.RestartPlugin) },
                )
            }
            CardDivider()
            BridgeSwitchRow(
                title = "Phone Notifications → WatchHook (View & Reply)",
                summary = if (notifAccessGranted) {
                    "Mirrors phone notifications to WatchHook with inline voice/keyboard & quick replies"
                } else {
                    "Grant Notification Access below so phone notifications can mirror to WatchHook"
                },
                checked = mirrorPhoneNotifications,
                onCheckedChange = { enabled ->
                    onAction(AppUiAction.ToggleWatchHookSetting("mirrorPhoneNotifications", enabled))
                },
            )
            CardDivider()
            BridgeActionRow(
                title = if (notifAccessGranted) "Notification Access Granted" else "Grant Notification Listener Access",
                summary = if (notifAccessGranted) {
                    "WearBridge can read notifications & send watch replies"
                } else if (rootGranted) {
                    "1-tap Root grant (or Notification Access settings)"
                } else {
                    "Open Notification Access settings for WearBridge"
                },
                summaryMaxLines = 2,
                onClick = { onAction(AppUiAction.GrantNotificationListenerAccess) },
            )
        }
    }
}
