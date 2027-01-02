package com.alfred.wearbridge.ui.root

import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import com.alfred.wearbridge.WearBridgeApp
import com.alfred.wearbridge.core.contract.PackageNames
import com.alfred.wearbridge.core.health.PureJson
import com.alfred.wearbridge.core.watchlink.WatchPluginCommand
import com.alfred.wearbridge.presentation.AppUiAction
import com.alfred.wearbridge.presentation.AppUiState
import com.alfred.wearbridge.service.WearBridgeNotificationListenerService
import com.alfred.wearbridge.ui.components.ActionChip
import com.alfred.wearbridge.ui.components.BridgeActionRow
import com.alfred.wearbridge.ui.components.BridgeSwitchRow
import com.alfred.wearbridge.ui.components.CardDivider
import com.alfred.wearbridge.ui.components.CollapsibleSectionCard
import com.alfred.wearbridge.ui.components.ConfirmDialog
import com.alfred.wearbridge.ui.components.PageContainer
import com.alfred.wearbridge.ui.components.SectionHeader
import com.alfred.wearbridge.ui.components.StatusPill
import com.alfred.wearbridge.ui.components.SurfaceCard
import com.alfred.wearbridge.ui.extensions.AdbConnectDialog
import com.alfred.wearbridge.ui.extensions.AdbShellDialog
import com.alfred.wearbridge.ui.extensions.CustomHomeLauncherDialog
import com.alfred.wearbridge.ui.extensions.DebloatPresetsDialog
import com.alfred.wearbridge.ui.extensions.WatchApkInstallCard
import com.alfred.wearbridge.ui.extensions.WatchOsTweaksDialog
import com.alfred.wearbridge.ui.extensions.WatchRootLspSuiteDialog
import com.alfred.wearbridge.ui.extensions.WatchTweakCategory
import com.alfred.wearbridge.ui.theme.WearBridgeTheme
import com.alfred.wearbridge.ui.theme.WearBridgeTokens
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.basic.Text

/**
 * Top-level Root tab for watch rooting (when unrooted) and live Magisk + WatchHook
 * LSPosed management, superuser permissions, module control, and payment/hardware tweaks
 * (when rooted).
 */
@Composable
fun RootScreen(
    state: AppUiState,
    contentPadding: PaddingValues,
    scrollBehavior: ScrollBehavior,
    onAction: (AppUiAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = WearBridgeTheme.colors
    val type = WearBridgeTheme.typography
    val adb = state.watchAdb
    val watchHook = state.watchHook
    val watchPlugin = state.watchPlugin
    val watchTelemetry = state.watchTelemetry
    val adbReady = adb.connected && !adb.busy
    val watchTelemetryConnected = watchTelemetry.connectionType.isConnected
    val isBtConnected = watchTelemetryConnected || watchPlugin.connected
    val canWatchLink = watchPlugin.connected && !watchPlugin.executing && !watchPlugin.silentApkUploading
    val adbHint = if (adbReady) null else "Connect Watch Wireless ADB first"
    val hookReady = !watchHook.busy
    val magiskBtReady = isBtConnected && watchHook.moduleInstalled && hookReady && !adb.busy
    val magiskReady = adbReady || magiskBtReady
    val watchCommandReady = adbReady || magiskBtReady
    val isWatchRooted = adb.watchRootActive || adb.magiskVersion.isNotBlank() || watchHook.rootActive

    val canRoot = state.canRunRoot
    val rootHint = if (state.isRootGranted) null else "Requires Phone Root"
    val canWatchAutomation = canWatchLink || adbReady || (isBtConnected && watchHook.moduleInstalled && hookReady)
    val watchCmdHint = if (watchCommandReady) null else "Connect Watch ADB or WatchHook BT first"

    var showAdbConnectDialog by remember { mutableStateOf(false) }
    var showTransferGuide by remember { mutableStateOf(false) }
    var showAdbShellDialog by remember { mutableStateOf(false) }
    var showDebloatPresetsDialog by remember { mutableStateOf(false) }
    var showCustomLauncherDialog by remember { mutableStateOf(false) }
    var showWatchHookSuiteDialog by remember { mutableStateOf(false) }
    var selectedTweakCategory by remember { mutableStateOf<WatchTweakCategory?>(null) }

    val suAppFilter = adb.suAppFilter
    val showSystemSuApps = adb.showSystemSuApps

    val magiskModulePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            onAction(AppUiAction.InstallWatchMagiskModule(uri))
        }
    }

    LaunchedEffect(Unit) {
        if (!adb.busy && !adb.connected) {
            onAction(AppUiAction.RefreshWatchAdb)
        }
        if (!watchHook.busy && isBtConnected) {
            onAction(AppUiAction.RefreshWatchHookStatus)
        }
    }

    LaunchedEffect(adb.connected, adb.watchRootActive, watchHook.rootActive) {
        if (adb.connected) {
            if (adb.watchRootActive && adb.magiskModules.isEmpty() && !adb.busy) {
                onAction(AppUiAction.RefreshWatchMagiskState)
                onAction(AppUiAction.RefreshWatchLspState)
            }
            if (!watchHook.busy) {
                onAction(AppUiAction.RefreshWatchHookStatus)
            }
        } else if (watchHook.rootActive && adb.magiskModules.isEmpty() && isBtConnected && !watchHook.busy) {
            onAction(AppUiAction.RefreshWatchMagiskState)
            onAction(AppUiAction.RefreshWatchLspState)
        }
    }

    PageContainer(
        contentPadding = contentPadding,
        scrollBehavior = scrollBehavior,
        modifier = modifier,
    ) {
        item(key = "root_hero_status") {
            SurfaceCard {
                Column(
                    modifier = Modifier.padding(WearBridgeTokens.CardPadding),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Text(
                                text = when {
                                    isWatchRooted && adb.magiskVersion.isNotBlank() -> "Watch Magisk ${adb.magiskVersion}"
                                    isWatchRooted -> "Watch Root Active"
                                    adb.connected -> adb.watchModel.ifBlank { "Watch Connected (Unrooted)" }
                                    isBtConnected -> watchPlugin.model.ifBlank {
                                        watchTelemetry.deviceName.orEmpty().ifBlank { "Galaxy Watch (BT)" }
                                    }
                                    else -> "Watch Root & Magisk"
                                },
                                style = type.heroTitle,
                                color = colors.inkPrimary,
                            )
                            Text(
                                text = when {
                                    adb.connected ->
                                        "${adb.endpoint} · CSC ${adb.cscSalesCode.ifBlank { "-" }} · ${adb.firmwareDisplayId.ifBlank { "ADB Ready" }}"
                                    watchPlugin.connected ->
                                        "WatchLink BT active · Connect Wireless ADB for Magisk & boot flashing"
                                    watchTelemetryConnected -> {
                                        val pct = if (watchTelemetry.batteryLevel >= 0) "${watchTelemetry.batteryLevel}%" else "-"
                                        "BT Connected ($pct) · WatchLink: Offline · ${adb.statusText}"
                                    }
                                    else -> adb.statusText
                                },
                                style = type.monoMeta,
                                color = colors.inkSecondary,
                            )
                        }
                        StatusPill(
                            text = when {
                                isWatchRooted -> "Rooted"
                                adb.connected -> "ADB · Unrooted"
                                watchPlugin.connected -> "WatchLink BT"
                                watchTelemetryConnected -> "BT · ADB Off"
                                else -> "Offline"
                            },
                            contentColor = when {
                                isWatchRooted -> colors.success
                                watchPlugin.connected -> colors.primary
                                adb.connected || watchTelemetryConnected -> colors.warning
                                else -> colors.inkSecondary
                            },
                            containerColor = when {
                                isWatchRooted -> colors.successContainer
                                watchPlugin.connected -> colors.primaryContainer
                                adb.connected || watchTelemetryConnected -> colors.warningContainer
                                else -> colors.well
                            },
                            dotColor = when {
                                isWatchRooted -> colors.success
                                watchPlugin.connected -> colors.primary
                                adb.connected || watchTelemetryConnected -> colors.warning
                                else -> colors.inkTertiary
                            },
                        )
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ActionChip(
                            text = if (adb.connected) "Reconnect / Pair ADB" else "Connect Watch ADB",
                            prominent = !adb.connected,
                            enabled = !adb.busy,
                            onClick = { showAdbConnectDialog = true },
                        )
                        ActionChip(
                            text = "Discover mDNS",
                            enabled = !adb.busy,
                            onClick = { onAction(AppUiAction.RefreshWatchAdb) },
                        )
                        ActionChip(
                            text = "Sync Root & Hooks",
                            enabled = magiskReady || (canWatchLink && hookReady),
                            onClick = {
                                if (magiskReady) {
                                    onAction(AppUiAction.RefreshWatchMagiskState)
                                    onAction(AppUiAction.RefreshWatchLspState)
                                }
                                onAction(AppUiAction.RefreshWatchHookStatus)
                            },
                        )
                        ActionChip(
                            text = "Optimize Watch",
                            enabled = magiskReady,
                            accentColor = colors.success,
                            onClick = { onAction(AppUiAction.OptimizeWatch) },
                        )
                    }

                    if (adb.discoveredEndpoints.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            for (ep in adb.discoveredEndpoints) {
                                ActionChip(
                                    text = "Use $ep",
                                    enabled = !adb.busy,
                                    onClick = { onAction(AppUiAction.ConnectWatchAdb(endpoint = ep)) },
                                )
                            }
                        }
                    }
                }
            }
        }

        if (adb.busy || adb.installProgress != null || watchHook.busy) {
            item(key = "watch_root_progress_banner") {
                SurfaceCard {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            InfiniteProgressIndicator(modifier = Modifier.size(16.dp))
                            Text(
                                text = adb.installProgressLabel
                                    .ifBlank { if (watchHook.busy) watchHook.statusText else adb.statusText },
                                style = type.caption,
                                color = colors.inkPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            adb.installProgress?.let { frac ->
                                Text(
                                    text = "${(frac * 100).toInt().coerceIn(0, 100)}%",
                                    style = type.monoMeta,
                                    color = colors.primary,
                                )
                            }
                        }
                        adb.installProgress?.let { frac ->
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(5.dp)
                                    .clip(WearBridgeTokens.PillShape)
                                    .background(colors.gaugeTrack),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(frac.coerceIn(0f, 1f))
                                        .fillMaxHeight()
                                        .clip(WearBridgeTokens.PillShape)
                                        .background(colors.primary),
                                )
                            }
                        }
                    }
                }
            }
        }

        item(key = "watch_notifications_sync") {
            val notifCtx = LocalContext.current
            val notifAccessGranted = WearBridgeNotificationListenerService.isPermissionGranted(notifCtx)
            Column {
                SectionHeader(title = "Notifications Sync")
                Spacer(Modifier.height(WearBridgeTokens.SectionHeaderGap))
                SurfaceCard {
                    BridgeSwitchRow(
                        title = "Sync Phone Notifications to Watch",
                        summary = if (watchHook.mirrorPhoneNotifications) {
                            if (notifAccessGranted) {
                                "Forwarding phone notifications to Watch notification shade with quick-reply"
                            } else {
                                "Grant Notification Access below to forward notifications"
                            }
                        } else {
                            "Paused — phone notifications will not sync to watch"
                        },
                        checked = watchHook.mirrorPhoneNotifications,
                        onCheckedChange = { enabled ->
                            onAction(AppUiAction.ToggleWatchHookSetting("mirrorPhoneNotifications", enabled))
                        },
                    )
                    if (!notifAccessGranted) {
                        CardDivider()
                        BridgeActionRow(
                            title = "Grant Notification Access",
                            summary = "Required for WearBridge to read and forward phone notifications",
                            summaryMaxLines = 2,
                            onClick = { onAction(AppUiAction.GrantNotificationListenerAccess) },
                        )
                    }
                }
            }
        }

        item(key = "watch_apk_installer") {
            Column {
                SectionHeader(title = "ADB-Free Watch App Installer")
                Spacer(Modifier.height(WearBridgeTokens.SectionHeaderGap))
                WatchApkInstallCard(
                    state = state,
                    onAction = onAction,
                )
            }
        }

        if (!isWatchRooted) {
            item(key = "watch_rooting_actions") {
                Column {
                    SectionHeader(
                        title = "Root Watch4 (One UI 8 / DirtyFrag)",
                        subtitle = "No root detected on watch yet — follow readiness, boot patch, exploit & Magisk install",
                    )
                    Spacer(Modifier.height(WearBridgeTokens.SectionHeaderGap))
                    SurfaceCard {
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
                            title = "Reboot Watch",
                            summary = if (watchCommandReady) "Reboot watch via ${if (adbReady) "ADB" else "WatchHook BT"}" else "Connect Watch ADB or WatchHook BT first",
                            summaryMaxLines = 1,
                            enabled = watchCommandReady,
                            onClick = { onAction(AppUiAction.RebootWatchAdb) },
                        )
                    }
                }
            }
        } else {
            item(key = "watch_magisk_manager") {
                val filteredApps = remember(adb.watchSuApps, suAppFilter, showSystemSuApps) {
                    val q = suAppFilter.trim().lowercase()
                    adb.watchSuApps.filter { app ->
                        val displayName = app.appName.ifBlank { formatPackageLabel(app.packageName) }
                        (showSystemSuApps || !app.isSystem || app.granted) &&
                            (q.isEmpty() || displayName.lowercase().contains(q) || app.packageName.lowercase().contains(q))
                    }
                }
                Column {
                    SectionHeader(
                        title = "Watch Magisk Manager",
                        subtitle = if (adb.magiskVersion.isNotBlank()) {
                            "Magisk ${adb.magiskVersion} · ${adb.magiskModules.size} modules · ${adb.magiskSuPolicies.count { it.policy == 2 }} su grants"
                        } else {
                            "Manage Zygisk, DenyList, Magisk modules, WebUIs & watch app root permissions"
                        },
                    )
                    Spacer(Modifier.height(WearBridgeTokens.SectionHeaderGap))
                    SurfaceCard {
                        Column(
                            modifier = Modifier.padding(WearBridgeTokens.CardPadding),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                ActionChip(
                                    text = if (adb.zygiskEnabled) "Zygisk: ON" else "Zygisk: OFF",
                                    prominent = adb.zygiskEnabled,
                                    accentColor = if (adb.zygiskEnabled) colors.primary else colors.inkSecondary,
                                    enabled = magiskReady,
                                    onClick = { onAction(AppUiAction.SetWatchMagiskSetting("zygisk", !adb.zygiskEnabled)) },
                                )
                                ActionChip(
                                    text = if (adb.denylistEnabled) "DenyList: ON" else "DenyList: OFF",
                                    prominent = adb.denylistEnabled,
                                    accentColor = if (adb.denylistEnabled) colors.primary else colors.inkSecondary,
                                    enabled = magiskReady,
                                    onClick = { onAction(AppUiAction.SetWatchMagiskSetting("denylist", !adb.denylistEnabled)) },
                                )
                                ActionChip(
                                    text = "Install Module (.zip)",
                                    enabled = magiskReady,
                                    onClick = {
                                        magiskModulePicker.launch(
                                            arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"),
                                        )
                                    },
                                )
                                ActionChip(
                                    text = "Refresh Magisk",
                                    enabled = magiskReady,
                                    onClick = { onAction(AppUiAction.RefreshWatchMagiskState) },
                                )
                                ActionChip(
                                    text = "Sync Icons & Names",
                                    enabled = magiskReady,
                                    onClick = { onAction(AppUiAction.SyncWatchAppIcons) },
                                )
                            }

                            Text(
                                text = "Installed Modules (${adb.magiskModules.size})",
                                style = type.caption,
                                color = colors.inkSecondary,
                            )
                            if (adb.magiskModules.isEmpty()) {
                                Text(
                                    text = if (adb.connected) {
                                        "No modules in /data/adb/modules (or tap Refresh Magisk)"
                                    } else {
                                        "Connect Watch Wireless ADB or WatchHook BT to inspect /data/adb/modules"
                                    },
                                    style = type.monoMeta,
                                    color = colors.inkTertiary,
                                )
                            } else {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
                                            if (mod.hasWebUi) {
                                                ActionChip(
                                                    text = "WebUI",
                                                    prominent = true,
                                                    enabled = magiskReady,
                                                    onClick = { onAction(AppUiAction.OpenWatchMagiskWebUi(mod.id)) },
                                                )
                                            }
                                            ActionChip(
                                                text = if (mod.enabled) "Disable" else "Enable",
                                                enabled = magiskReady,
                                                onClick = { onAction(AppUiAction.ToggleWatchMagiskModule(mod.id, !mod.enabled)) },
                                            )
                                            ActionChip(
                                                text = if (mod.pendingRemove) "Undo" else "Remove",
                                                accentColor = if (mod.pendingRemove) colors.inkSecondary else colors.danger,
                                                enabled = magiskReady,
                                                onClick = { onAction(AppUiAction.RemoveWatchMagiskModule(mod.id, !mod.pendingRemove)) },
                                            )
                                        }
                                    }
                                }
                            }

                            CardDivider()

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = "Watch Apps Superuser (${filteredApps.size}/${adb.watchSuApps.size})",
                                    style = type.caption,
                                    color = colors.inkSecondary,
                                )
                                ActionChip(
                                    text = if (showSystemSuApps) "Showing All" else "User + Granted",
                                    accentColor = if (showSystemSuApps) colors.primary else colors.inkSecondary,
                                    onClick = { onAction(AppUiAction.SetWatchSuFilter(suAppFilter, !showSystemSuApps)) },
                                )
                            }
                            RootMonoInputField(
                                value = suAppFilter,
                                onValueChange = { onAction(AppUiAction.SetWatchSuFilter(it, showSystemSuApps)) },
                                placeholder = "Search watch app package (tap app below to toggle su)...",
                                modifier = Modifier.fillMaxWidth(),
                            )
                            if (filteredApps.isEmpty()) {
                                Text(
                                    text = "Tap Refresh Magisk to load watch apps",
                                    style = type.monoMeta,
                                    color = colors.inkTertiary,
                                )
                            } else {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(max = 280.dp)
                                        .clip(WearBridgeTokens.WellShape)
                                        .background(colors.well)
                                        .verticalScroll(rememberScrollState())
                                        .padding(horizontal = 10.dp, vertical = 6.dp),
                                ) {
                                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        filteredApps.forEach { app ->
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clip(WearBridgeTokens.ChipShape)
                                                    .clickable(enabled = magiskReady) {
                                                        onAction(
                                                            AppUiAction.SetWatchMagiskSuPolicy(
                                                                uid = app.uid,
                                                                policy = if (app.granted) 1 else 2,
                                                            ),
                                                        )
                                                    }
                                                    .padding(horizontal = 8.dp, vertical = 8.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            ) {
                                                val displayName = app.appName.ifBlank { formatPackageLabel(app.packageName) }
                                                WatchAppIconBadge(
                                                    packageName = app.packageName,
                                                    displayName = displayName,
                                                    iconsDir = adb.watchIconsDir,
                                                    iconsVersion = adb.iconsVersion,
                                                )
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(
                                                        text = displayName,
                                                        style = type.body,
                                                        color = colors.inkPrimary,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                    Text(
                                                        text = "${app.packageName} · UID ${app.uid}${if (app.isSystem) " · System" else " · User"}",
                                                        style = type.monoMeta,
                                                        color = colors.inkTertiary,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                }
                                                StatusPill(
                                                    text = if (app.granted) "SU ON" else "SU OFF",
                                                    contentColor = if (app.granted) colors.success else colors.inkSecondary,
                                                    containerColor = if (app.granted) colors.successContainer else colors.cardElevated,
                                                    dotColor = if (app.granted) colors.success else colors.inkTertiary,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (isWatchRooted) {
            item(key = "watch_reroot_tools") {
                CollapsibleSectionCard(
                    title = "Re-root & Boot Flashing Tools",
                    subtitle = "DirtyFrag exploit, boot.img patching & Magisk APK recovery",
                    initiallyExpanded = false,
                ) {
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
                        title = "Reboot Watch",
                        summary = if (watchCommandReady) "Reboot watch via ${if (adbReady) "ADB" else "WatchHook BT"}" else "Connect Watch ADB or WatchHook BT first",
                        summaryMaxLines = 1,
                        enabled = watchCommandReady,
                        onClick = { onAction(AppUiAction.RebootWatchAdb) },
                    )
                }
            }
        }

        item(key = "watch_pairing_esim_firmware_root") {
            Column {
                SectionHeader(
                    title = "Watch Pairing, eSIM & Firmware (Root)",
                    subtitle = "Bluedroid/GMS transfer backup, LTE eSIM provisioning & Watch Plugin root ops",
                )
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
                        title = "Check Watch Firmware Update (Root)",
                        summary = rootHint ?: "Trigger Watch Plugin firmware update check",
                        summaryMaxLines = 1,
                        enabled = canRoot,
                        onClick = { onAction(AppUiAction.OpenWatchFirmwareUpdate) },
                    )
                    CardDivider()
                    BridgeActionRow(
                        title = "Restart Watch Plugin (Root)",
                        summary = rootHint ?: "Force-restart Watch Plugin process",
                        summaryMaxLines = 1,
                        enabled = canRoot,
                        onClick = { onAction(AppUiAction.RestartPlugin) },
                    )
                }
            }
        }

        item(key = "watch_hook_wallet_debloat_tweaks") {
            Column {
                SectionHeader(
                    title = "WatchHook, Wallet, Debloat & Tweaks",
                    subtitle = "LSPosed, Google Wallet/Pay NFC, Health Platform Dev, SHM, Debloat & Wear OS tweaks",
                )
                Spacer(Modifier.height(WearBridgeTokens.SectionHeaderGap))
                SurfaceCard {
                    BridgeActionRow(
                        title = "WatchHook LSPosed, CSC & Tap-to-Pay",
                        summary = "Cam Unlock, Bootloader/Samsung Spoof, SHM Unlock, OTA Blocker, CSC & Wallet/GPay remap",
                        summaryMaxLines = 2,
                        onClick = { showWatchHookSuiteDialog = true },
                    )
                    CardDivider()
                    BridgeActionRow(
                        title = "Setup Google Wallet / Google Pay & NFC",
                        summary = if (canWatchAutomation) {
                            "Enables watch NFC & sets Google Wallet / Google Pay payment defaults"
                        } else {
                            "Connect WatchLink, WatchHook BT, or Wireless ADB first"
                        },
                        summaryMaxLines = 2,
                        enabled = canWatchAutomation,
                        onClick = { onAction(AppUiAction.SetupWatchGoogleWallet) },
                    )
                    CardDivider()
                    BridgeActionRow(
                        title = "Health Platform Dev Mode & ADB Keeper",
                        summary = if (canWatchAutomation) {
                            "Enables Health Platform dev mode, adb_wifi_enabled & SHM/LibreWrist sensor perms"
                        } else {
                            "Connect WatchLink, WatchHook BT, or Wireless ADB first"
                        },
                        summaryMaxLines = 2,
                        enabled = canWatchAutomation,
                        onClick = { onAction(AppUiAction.SetupWatchDevAndHealthPlatform) },
                    )
                    CardDivider()
                    BridgeActionRow(
                        title = "Disable Stock Watch SHM (for LibreWrist)",
                        summary = if (canWatchAutomation) "Freezes stock watch SHM without uninstalling" else "Connect WatchLink, WatchHook BT, or Wireless ADB first",
                        summaryMaxLines = 1,
                        enabled = canWatchAutomation,
                        onClick = { onAction(AppUiAction.ToggleStockWatchShm(disableForLibreWrist = true)) },
                    )
                    CardDivider()
                    BridgeActionRow(
                        title = "Enable Stock Watch SHM",
                        summary = if (canWatchAutomation) "Restores stock watch SHM package" else "Connect WatchLink, WatchHook BT, or Wireless ADB first",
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
                        summary = watchCmdHint ?: "Inspect current watch home/RAM, set custom launcher, or dump packages",
                        summaryMaxLines = 2,
                        enabled = watchCommandReady,
                        onClick = { showCustomLauncherDialog = true },
                    )
                    CardDivider()
                    BridgeActionRow(
                        title = "Run Watch Shell Command",
                        summary = watchCmdHint ?: "Execute custom shell or su command via ${if (adbReady) "ADB" else "WatchHook BT"}",
                        summaryMaxLines = 1,
                        enabled = watchCommandReady,
                        onClick = { showAdbShellDialog = true },
                    )
                    CardDivider()
                    BridgeActionRow(
                        title = WatchTweakCategory.APPS.title,
                        summary = WatchTweakCategory.APPS.subtitle,
                        summaryMaxLines = 2,
                        enabled = watchCommandReady,
                        onClick = { selectedTweakCategory = WatchTweakCategory.APPS },
                    )
                    CardDivider()
                    BridgeActionRow(
                        title = WatchTweakCategory.CHARGING_DISPLAY.title,
                        summary = WatchTweakCategory.CHARGING_DISPLAY.subtitle,
                        summaryMaxLines = 2,
                        enabled = watchCommandReady,
                        onClick = { selectedTweakCategory = WatchTweakCategory.CHARGING_DISPLAY },
                    )
                    CardDivider()
                    BridgeActionRow(
                        title = WatchTweakCategory.NETWORK_BT.title,
                        summary = WatchTweakCategory.NETWORK_BT.subtitle,
                        summaryMaxLines = 2,
                        enabled = watchCommandReady,
                        onClick = { selectedTweakCategory = WatchTweakCategory.NETWORK_BT },
                    )
                    CardDivider()
                    BridgeActionRow(
                        title = WatchTweakCategory.ADB_SYSTEM.title,
                        summary = WatchTweakCategory.ADB_SYSTEM.subtitle,
                        summaryMaxLines = 2,
                        enabled = watchCommandReady,
                        onClick = { selectedTweakCategory = WatchTweakCategory.ADB_SYSTEM },
                    )
                }
            }
        }

        item(key = "watch_adb_root_logs") {
            val rawLog = adb.lastOutput.ifBlank { adb.statusText }
            val logLines = remember(rawLog) { rawLog.lines() }
            val logListState = rememberLazyListState()
            val hScrollState = rememberScrollState()
            LaunchedEffect(logLines.size, adb.lastOutput) {
                if (logLines.isNotEmpty() && adb.lastOutput.isNotBlank()) {
                    logListState.scrollToItem(logLines.lastIndex)
                }
            }
            Column {
                SectionHeader(
                    title = "Watch ADB & Root Log Viewer",
                    subtitle = if (adb.lastOutput.isNotBlank()) {
                        "${logLines.size} lines · scrollable terminal output"
                    } else {
                        "Run any watch ADB, Magisk, or shell action to inspect output"
                    },
                )
                Spacer(Modifier.height(WearBridgeTokens.SectionHeaderGap))
                SurfaceCard {
                    Column(
                        modifier = Modifier.padding(WearBridgeTokens.CardPadding),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ActionChip(
                                text = "Copy Log",
                                enabled = adb.lastOutput.isNotBlank(),
                                onClick = { onAction(AppUiAction.CopyText("Watch ADB / Root Output", adb.lastOutput)) },
                            )
                            ActionChip(
                                text = "Clear Log",
                                enabled = adb.lastOutput.isNotBlank(),
                                accentColor = colors.inkSecondary,
                                onClick = { onAction(AppUiAction.ClearWatchAdbOutput) },
                            )
                        }
                        SelectionContainer {
                            LazyColumn(
                                state = logListState,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(260.dp)
                                    .clip(WearBridgeTokens.WellShape)
                                    .background(colors.well)
                                    .horizontalScroll(hScrollState)
                                    .padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                itemsIndexed(logLines) { idx, line ->
                                    Text(
                                        text = "${idx + 1}. $line",
                                        style = type.monoMeta,
                                        color = if (adb.lastOutput.isNotBlank()) colors.inkPrimary else colors.inkTertiary,
                                        softWrap = false,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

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
        canSendWatchLink = canWatchLink || watchHook.moduleInstalled,
        adbConnected = adbReady,
        installedPackages = adb.installedWatchPackages,
        onRefreshInstalled = { onAction(AppUiAction.RefreshWatchInstalledPackages) },
        onDismiss = { showDebloatPresetsDialog = false },
        onRunPackageAction = { action, pkg, _ ->
            val args = buildString(96) {
                append('{')
                PureJson.appendKey(this, "action", first = true)
                PureJson.appendString(this, action)
                PureJson.appendKey(this, "pkg", first = false)
                PureJson.appendString(this, pkg)
                append('}')
            }
            onAction(AppUiAction.RunWatchPluginCommand(WatchPluginCommand.PACKAGE_MANAGE, args))
        },
        onRunBatchPreset = { presetId, restore, preferAdb ->
            showDebloatPresetsDialog = false
            onAction(AppUiAction.RunWatchDebloatPreset(presetId = presetId, restore = restore, preferAdb = preferAdb))
        },
    )

    CustomHomeLauncherDialog(
        show = showCustomLauncherDialog,
        adbConnected = watchCommandReady,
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

    WatchRootLspSuiteDialog(
        show = showWatchHookSuiteDialog,
        adbConnected = adbReady,
        watchHook = state.watchHook,
        onDismiss = { showWatchHookSuiteDialog = false },
        onAction = onAction,
    )

    WatchOsTweaksDialog(
        category = selectedTweakCategory,
        watchCommandReady = watchCommandReady,
        onDismiss = { selectedTweakCategory = null },
        onAction = onAction,
    )

    val appCtx = LocalContext.current
    MagiskWebUiDialog(
        moduleId = adb.webUiModuleId,
        webRootDir = adb.webUiLocalDir,
        knownPackageNames = adb.watchSuApps.map { it.packageName },
        onExecWatchShell = { cmd ->
            val container = WearBridgeApp.from(appCtx)
            if (container.watchAdbRepository.state.value.connected) {
                container.watchAdbRepository.execWatchShellForWebUi(cmd)
            } else {
                container.watchHookBridgeRepository.execShellAndWait(cmd)
            }
        },
        onDismiss = { onAction(AppUiAction.DismissWatchMagiskWebUi) },
    )
}

@Composable
private fun WatchAppIconBadge(
    packageName: String,
    displayName: String,
    iconsDir: String,
    iconsVersion: Int,
) {
    val colors = WearBridgeTheme.colors
    val type = WearBridgeTheme.typography
    val context = LocalContext.current
    val resolvedDir = remember(iconsDir) {
        iconsDir.ifBlank { File(context.cacheDir, "watch_app_icons").absolutePath }
    }
    val iconBitmap by produceState<ImageBitmap?>(initialValue = null, packageName, resolvedDir, iconsVersion) {
        value = withContext(Dispatchers.IO) {
            val file = File(resolvedDir, "$packageName.png")
            if (!file.isFile) return@withContext null
            runCatching { BitmapFactory.decodeFile(file.absolutePath)?.asImageBitmap() }.getOrNull()
        }
    }
    if (iconBitmap != null) {
        Image(
            bitmap = iconBitmap!!,
            contentDescription = displayName,
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape),
        )
    } else {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(colors.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = displayName.take(1).uppercase().ifBlank { "?" },
                style = type.caption.copy(fontWeight = FontWeight.SemiBold),
                color = colors.onPrimaryContainer,
            )
        }
    }
}

@Composable
private fun RootMonoInputField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
) {
    val colors = WearBridgeTheme.colors
    val type = WearBridgeTheme.typography
    Box(
        modifier = modifier
            .clip(WearBridgeTokens.ChipShape)
            .background(colors.well)
            .border(WearBridgeTokens.HairlineBorder, colors.controlBorder, WearBridgeTokens.ChipShape)
            .padding(horizontal = 10.dp, vertical = 9.dp),
    ) {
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
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

private fun formatPackageLabel(pkg: String): String {
    val raw = pkg.substringAfterLast('.').ifBlank { pkg }
    return raw
        .replace('_', ' ')
        .replace(Regex("([a-z])([A-Z])"), "$1 $2")
        .split(' ')
        .filter { it.isNotBlank() }
        .joinToString(" ") { part -> part.replaceFirstChar { it.uppercaseChar() } }
}
