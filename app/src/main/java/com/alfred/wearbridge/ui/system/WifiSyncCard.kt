package com.alfred.wearbridge.ui.system

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.alfred.wearbridge.presentation.AppUiAction
import com.alfred.wearbridge.presentation.AppUiState
import com.alfred.wearbridge.ui.components.BridgeActionRow
import com.alfred.wearbridge.ui.components.BridgeSwitchRow
import com.alfred.wearbridge.ui.components.CardDivider
import com.alfred.wearbridge.ui.components.SectionHeader
import com.alfred.wearbridge.ui.components.SurfaceCard
import com.alfred.wearbridge.ui.theme.WearBridgeTokens
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val wifiSyncTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm")

/**
 * Aligned Root Wi-Fi password sync preference rows rendered inside the
 * "Watch & System Integration" card on System Home.
 */
@Composable
fun WifiSyncInlineBlock(
    state: AppUiState,
    onAction: (AppUiAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val config = state.config
    val wifi = state.wifiSync
    val rootOk = state.isRootGranted
    val canRoot = state.canRunRoot

    val syncStatusSummary = when {
        !rootOk -> "Root access required to read saved personal Wi-Fi"
        wifi.isSyncing -> "Reading and pushing personal Wi-Fi profiles…"
        wifi.lastSuccess != null -> {
            val base = wifi.lastResultText?.takeIf { it.isNotBlank() }
                ?: if (wifi.lastSuccess == true && wifi.lastSyncedCount > 0) {
                    "Synced ${wifi.lastSyncedCount} networks"
                } else if (wifi.lastSuccess == true) {
                    "Sync completed"
                } else {
                    "Last sync failed"
                }
            if (wifi.lastSyncedAt > 0L) {
                "${formatWifiSyncTime(wifi.lastSyncedAt)} · $base"
            } else {
                base
            }
        }
        else -> "Skips enterprise & hotspot networks; passwords never written to disk"
    }

    Column(modifier = modifier.fillMaxWidth()) {
        BridgeSwitchRow(
            title = "Root Wi-Fi Password Sync",
            summary = syncStatusSummary,
            summaryMaxLines = 1,
            checked = config.wifiConfigSyncEnabled,
            onCheckedChange = { enabled ->
                onAction(AppUiAction.ToggleWifiConfigSync(enabled))
            },
        )

        if (config.wifiConfigSyncEnabled) {
            CardDivider()
            BridgeActionRow(
                title = if (wifi.isSyncing) "Syncing Wi-Fi Profiles…" else "Sync Wi-Fi to Watch Now",
                summary = if (!rootOk) "Requires Root" else null,
                summaryMaxLines = 1,
                enabled = canRoot && !wifi.isSyncing,
                showChevron = !wifi.isSyncing,
                endActions = if (wifi.isSyncing) {
                    {
                        InfiniteProgressIndicator(modifier = Modifier.size(16.dp))
                    }
                } else {
                    null
                },
                onClick = { onAction(AppUiAction.TriggerWifiSync) },
            )
        }
    }
}

/**
 * Standalone Root Wi-Fi password sync card preserved for compatibility with direct route access.
 */
@Composable
fun WifiSyncCard(
    state: AppUiState,
    onAction: (AppUiAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        SectionHeader(title = "Root Wi-Fi Password Sync")
        Spacer(Modifier.height(WearBridgeTokens.SectionHeaderGap))
        SurfaceCard {
            WifiSyncInlineBlock(
                state = state,
                onAction = onAction,
            )
        }
    }
}

private fun formatWifiSyncTime(epochMs: Long): String {
    return wifiSyncTimeFormatter.format(
        Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()),
    )
}
