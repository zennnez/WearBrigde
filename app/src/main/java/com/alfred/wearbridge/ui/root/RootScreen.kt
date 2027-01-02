package com.alfred.wearbridge.ui.root

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.alfred.wearbridge.WearBridgeApp
import com.alfred.wearbridge.core.contract.PackageNames
import com.alfred.wearbridge.presentation.AppUiAction
import com.alfred.wearbridge.presentation.AppUiState
import com.alfred.wearbridge.ui.components.ActionChip
import com.alfred.wearbridge.ui.components.BridgeActionRow
import com.alfred.wearbridge.ui.components.CardDivider
import com.alfred.wearbridge.ui.components.CollapsibleSectionCard
import com.alfred.wearbridge.ui.components.PageContainer
import com.alfred.wearbridge.ui.components.SectionHeader
import com.alfred.wearbridge.ui.components.StatusPill
import com.alfred.wearbridge.ui.components.SurfaceCard
import com.alfred.wearbridge.ui.extensions.AdbConnectDialog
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

    var showAdbConnectDialog by remember { mutableStateOf(false) }

    var suAppFilter by remember { mutableStateOf("") }
    var showSystemSuApps by remember { mutableStateOf(true) }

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
                val installedIds = remember(adb.magiskModules) {
                    adb.magiskModules.map { it.id.lowercase() }.toSet()
                }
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
                            if (adb.busy || adb.installProgress != null) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(WearBridgeTokens.WellShape)
                                        .background(colors.well)
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        InfiniteProgressIndicator(modifier = Modifier.size(16.dp))
                                        Text(
                                            text = adb.installProgressLabel.ifBlank { adb.statusText },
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
                                    text = if (installedIds.any { it.contains("zygisk") }) "Reinstall ReZygisk" else "Install ReZygisk",
                                    prominent = installedIds.none { it.contains("zygisk") },
                                    enabled = magiskReady,
                                    onClick = { onAction(AppUiAction.InstallWatchCatalogModule("rezygisk")) },
                                )
                                ActionChip(
                                    text = if (installedIds.any { it.contains("lsposed") || it.contains("vector") }) "Reinstall LSPosed" else "Install LSPosed",
                                    prominent = installedIds.none { it.contains("lsposed") || it.contains("vector") },
                                    enabled = magiskReady,
                                    onClick = { onAction(AppUiAction.InstallWatchCatalogModule("vector_lsposed")) },
                                )
                                ActionChip(
                                    text = "Install Module (.zip)",
                                    enabled = adbReady,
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
                                                    enabled = adbReady,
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
                                    onClick = { showSystemSuApps = !showSystemSuApps },
                                )
                            }
                            RootMonoInputField(
                                value = suAppFilter,
                                onValueChange = { suAppFilter = it },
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
                                                Column(modifier = Modifier.weight(1f)) {
                                                    val displayName = app.appName.ifBlank { formatPackageLabel(app.packageName) }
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

            item(key = "watch_lsposed_manager") {
                var selectedScopeMod by remember { mutableStateOf("") }
                var scopeTargetInput by remember { mutableStateOf("") }
                Column {
                    SectionHeader(
                        title = "Watch LSPosed Manager",
                        subtitle = if (adb.lspInstalled) {
                            "LSPosed ${adb.lspVersion.ifBlank { "Active" }} · ${adb.lspModules.size} modules (managed from phone)"
                        } else {
                            "Install LSPosed in Watch Magisk Manager above or tap Refresh"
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
                                    text = "Refresh LSPosed",
                                    prominent = true,
                                    enabled = magiskReady,
                                    onClick = { onAction(AppUiAction.RefreshWatchLspState) },
                                )
                                ActionChip(
                                    text = "Open on Watch",
                                    enabled = watchCommandReady,
                                    onClick = { onAction(AppUiAction.OpenWatchLsposedManager) },
                                )
                            }

                            if (adb.lspModules.isEmpty()) {
                                Text(
                                    text = if (adb.lspInstalled) {
                                        "No LSPosed modules found (or tap Refresh LSPosed)"
                                    } else {
                                        "LSPosed not detected yet — install ReZygisk + LSPosed in Watch Magisk Manager above"
                                    },
                                    style = type.monoMeta,
                                    color = colors.inkTertiary,
                                )
                            } else {
                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    adb.lspModules.forEach { mod ->
                                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            ) {
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(
                                                        text = mod.packageName,
                                                        style = type.body,
                                                        color = colors.inkPrimary,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                    Text(
                                                        text = "${if (mod.enabled) "Enabled" else "Disabled"} · ${mod.scopes.size} scope(s)",
                                                        style = type.monoMeta,
                                                        color = colors.inkSecondary,
                                                    )
                                                }
                                                ActionChip(
                                                    text = if (mod.enabled) "Disable" else "Enable",
                                                    enabled = magiskReady,
                                                    onClick = {
                                                        onAction(
                                                            AppUiAction.SetWatchLspModuleEnabled(
                                                                mod.packageName,
                                                                !mod.enabled,
                                                            ),
                                                        )
                                                    },
                                                )
                                                ActionChip(
                                                    text = if (selectedScopeMod == mod.packageName) "Done" else "Scope",
                                                    accentColor = if (selectedScopeMod == mod.packageName) colors.primary else colors.inkSecondary,
                                                    enabled = magiskReady,
                                                    onClick = {
                                                        selectedScopeMod = if (selectedScopeMod == mod.packageName) "" else mod.packageName
                                                    },
                                                )
                                            }
                                            if (mod.scopes.isNotEmpty()) {
                                                FlowRow(
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                                ) {
                                                    mod.scopes.forEach { targetPkg ->
                                                        ActionChip(
                                                            text = "${targetPkg.substringAfterLast('.')} ×",
                                                            accentColor = colors.inkSecondary,
                                                            enabled = magiskReady,
                                                            onClick = {
                                                                onAction(
                                                                    AppUiAction.SetWatchLspScope(
                                                                        mod.packageName,
                                                                        targetPkg,
                                                                        add = false,
                                                                    ),
                                                                )
                                                            },
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            if (selectedScopeMod.isNotEmpty()) {
                                val currentScopes = adb.lspModules
                                    .firstOrNull { it.packageName == selectedScopeMod }
                                    ?.scopes
                                    ?.toSet()
                                    .orEmpty()
                                val scopeQuery = scopeTargetInput.trim().lowercase()
                                val scopeCandidates = remember(adb.watchSuApps, scopeQuery, currentScopes) {
                                    adb.watchSuApps.filter { app ->
                                        scopeQuery.isEmpty() || app.packageName.lowercase().contains(scopeQuery)
                                    }.sortedByDescending { it.packageName in currentScopes }
                                }
                                CardDivider()
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    RootMonoInputField(
                                        value = scopeTargetInput,
                                        onValueChange = { scopeTargetInput = it },
                                        placeholder = "Search or enter scope pkg for ${selectedScopeMod.substringAfterLast('.')}",
                                        modifier = Modifier.weight(1f),
                                    )
                                    ActionChip(
                                        text = "Add Scope",
                                        prominent = true,
                                        enabled = magiskReady && scopeTargetInput.trim().isNotEmpty(),
                                        onClick = {
                                            onAction(
                                                AppUiAction.SetWatchLspScope(
                                                    selectedScopeMod,
                                                    scopeTargetInput.trim(),
                                                    add = true,
                                                ),
                                            )
                                            scopeTargetInput = ""
                                        },
                                    )
                                }
                                if (scopeCandidates.isNotEmpty()) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(max = 220.dp)
                                            .clip(WearBridgeTokens.WellShape)
                                            .background(colors.well)
                                            .verticalScroll(rememberScrollState())
                                            .padding(horizontal = 10.dp, vertical = 6.dp),
                                    ) {
                                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            scopeCandidates.forEach { app ->
                                                val inScope = app.packageName in currentScopes
                                                Row(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .clip(WearBridgeTokens.ChipShape)
                                                        .clickable(enabled = magiskReady) {
                                                            onAction(
                                                                AppUiAction.SetWatchLspScope(
                                                                    selectedScopeMod,
                                                                    app.packageName,
                                                                    add = !inScope,
                                                                ),
                                                            )
                                                        }
                                                        .padding(horizontal = 8.dp, vertical = 7.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                ) {
                                                    Text(
                                                        text = app.packageName,
                                                        style = type.monoMeta,
                                                        color = colors.inkPrimary,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        modifier = Modifier.weight(1f),
                                                    )
                                                    StatusPill(
                                                        text = if (inScope) "IN SCOPE" else "ADD",
                                                        contentColor = if (inScope) colors.primary else colors.inkSecondary,
                                                        containerColor = if (inScope) colors.primaryContainer else colors.cardElevated,
                                                        dotColor = if (inScope) colors.primary else colors.inkTertiary,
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
    }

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

    val appCtx = LocalContext.current
    MagiskWebUiDialog(
        moduleId = adb.webUiModuleId,
        webRootDir = adb.webUiLocalDir,
        onExecWatchShell = { cmd ->
            WearBridgeApp.from(appCtx).watchAdbRepository.execWatchShellForWebUi(cmd)
        },
        onDismiss = { onAction(AppUiAction.DismissWatchMagiskWebUi) },
    )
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
