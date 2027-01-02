package com.alfred.wearbridge.presentation

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.alfred.wearbridge.BuildConfig
import com.alfred.wearbridge.WearBridgeApp
import com.alfred.wearbridge.core.ModuleStatus
import com.alfred.wearbridge.core.apk.StagedWatchApk
import com.alfred.wearbridge.core.apk.WatchApkPushStage
import com.alfred.wearbridge.core.apk.WatchApkPushStatus
import com.alfred.wearbridge.core.apk.WatchApkTransferMode
import com.alfred.wearbridge.core.apk.WatchApkTransport
import com.alfred.wearbridge.core.camera.MediaBridgeContract
import com.alfred.wearbridge.core.camera.VoiceRecorderPathPolicy
import com.alfred.wearbridge.core.compat.UnitOverride
import com.alfred.wearbridge.core.compat.WearBridgeHookCatalog
import com.alfred.wearbridge.core.config.SyncConfig
import com.alfred.wearbridge.core.config.ThemeMode
import com.alfred.wearbridge.core.contract.PackageNames
import com.alfred.wearbridge.core.ipc.BridgeEmitter
import com.alfred.wearbridge.core.platform.DeviceCapabilities
import com.alfred.wearbridge.core.telemetry.WatchTelemetryState
import com.alfred.wearbridge.core.health.PureJson
import com.alfred.wearbridge.core.watchlink.WatchDebloatCatalog
import com.alfred.wearbridge.core.watchlink.WatchPluginCommand
import com.alfred.wearbridge.core.watchlink.WatchPluginUiState
import com.alfred.wearbridge.core.watchlink.WatchRootModuleCatalog
import com.alfred.wearbridge.data.watchlink.WatchAdbState
import com.alfred.wearbridge.data.watchlink.WatchHookBridgeRepository
import com.alfred.wearbridge.data.watchlink.WatchHookBridgeState
import com.alfred.wearbridge.data.apk.WatchApkStageResult
import com.alfred.wearbridge.data.compat.AppAdaptationUiState
import com.alfred.wearbridge.data.compat.CompatDiagnosticEnv
import com.alfred.wearbridge.data.compat.DiagnosticDumpBuilder
import com.alfred.wearbridge.data.compat.HookCompatUiState
import com.alfred.wearbridge.data.compat.PackageScanOutcome
import com.alfred.wearbridge.data.compat.TargetPackageLabels
import com.alfred.wearbridge.data.config.RemoteConfigPublisher
import io.github.libxposed.service.XposedService
import com.alfred.wearbridge.data.environment.CheckItem
import com.alfred.wearbridge.data.health.HealthBridgeState
import com.alfred.wearbridge.data.keepalive.KeepAliveConfig
import com.alfred.wearbridge.data.shell.ShellResult
import com.alfred.wearbridge.data.telemetry.DailySyncBucket
import com.alfred.wearbridge.data.telemetry.SyncStatsAggregator
import com.alfred.wearbridge.data.telemetry.SyncStatus
import com.alfred.wearbridge.data.update.ApkVerificationResult
import com.alfred.wearbridge.data.update.UpdateChannel
import com.alfred.wearbridge.data.update.UpdateCheckResult
import com.alfred.wearbridge.data.update.UpdateDownloadResult
import com.alfred.wearbridge.data.update.UpdateDownloadState
import com.alfred.wearbridge.data.update.UpdateDownloader
import com.alfred.wearbridge.data.update.UpdateInfo
import com.alfred.wearbridge.data.update.VersionComparator
import com.alfred.wearbridge.data.update.WatchPluginApkVerification
import com.alfred.wearbridge.data.update.WatchPluginUpdateCheckResult
import com.alfred.wearbridge.data.update.WatchPluginUpdateRepository
import com.alfred.wearbridge.data.update.WatchPluginVersionSource
import com.alfred.wearbridge.data.wifi.WifiSyncStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Unidirectional ViewModel for WearBridge.
 *
 * Exposes a single [uiState] stream, a single [effects] stream for Snackbars/Intents/Clipboard,
 * and a single [onAction] intent entry point. Contains zero `Toast` calls.
 */
class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val appContext: Application
        get() = getApplication()

    private val container = WearBridgeApp.from(app)
    private val configRepository = container.configRepository
    private val eventLogStore = container.eventLogStore
    private val syncStatusStore = container.syncStatusStore
    private val watchTelemetryStore = container.watchTelemetryStore
    private val watchTelemetryNotifier = container.watchTelemetryNotifier
    private val watchExternalPublishers = container.watchExternalPublishers
    private val wearingMuteController = container.wearingMuteController
    private val wifiSyncRepository = container.wifiSyncRepository
    private val watchApkRepository = container.watchApkRepository
    private val watchPluginRepository = container.watchPluginRepository
    private val watchAdbRepository = container.watchAdbRepository
    private val watchHookBridgeRepository = container.watchHookBridgeRepository
    private val environmentRepository = container.environmentRepository
    private val healthBridgeRepository = container.healthBridgeRepository
    private val healthSyncScheduler = container.healthSyncScheduler
    private val keepAliveRepository = container.keepAliveRepository
    private val keepAliveScheduler = container.keepAliveScheduler
    private val updateRepository = container.updateRepository.apply {
        bindPreferences(app)
        watchHookBridgeRepository.onMagiskSnapshot = { ver, zygisk, denylist, modules, policies, apps ->
            watchAdbRepository.applyRemoteMagiskSnapshot(ver, zygisk, denylist, modules, policies, apps)
        }
        watchHookBridgeRepository.onLspSnapshot = { installed, ver, modules ->
            watchAdbRepository.applyRemoteLspSnapshot(installed, ver, modules)
        }
        watchHookBridgeRepository.onAdbWifiDiscovered = { endpoint, enabled ->
            if (enabled && !watchAdbRepository.state.value.connected) {
                viewModelScope.launch(Dispatchers.IO) {
                    val connected = if (endpoint.isNotBlank()) {
                        watchAdbRepository.pairAndConnect(endpoint).first
                    } else {
                        watchAdbRepository.refreshStatus().connected
                    }
                    if (connected) {
                        maybeAutoInstallWatchPlugins(watchAdbRepository.state.value)
                    }
                }
            }
        }
        watchHookBridgeRepository.onWebUiStagedOverBt = { moduleId, localDir ->
            watchAdbRepository.openStagedWebUi(moduleId, localDir)
        }
        watchHookBridgeRepository.onIconsImported = { labels, iconsDir ->
            watchAdbRepository.applyImportedAppIcons(labels, iconsDir)
        }
        watchHookBridgeRepository.onToolkitCommandResult = { _, ok, summary, output ->
            watchPluginRepository.publishExternalResult(null, ok, summary, output)
        }
    }
    private val updateDownloader = container.updateDownloader
    private val updateInstaller = container.updateInstaller
    private val watchPluginUpdateRepository = container.watchPluginUpdateRepository
    private val watchPluginUpdateDownloader = container.watchPluginUpdateDownloader
    private val systemGateway = container.systemGateway
    private val compatRepository = container.compatRepository
    private val compatScanOrchestrator = container.compatScanOrchestrator

    private val _environment = MutableStateFlow(EnvironmentState())
    private val _healthBridge = MutableStateFlow(healthBridgeRepository.cachedAutoSyncState())
    private val _keepAlive = MutableStateFlow(keepAliveRepository.cachedState())
    private val _wifiSyncing = MutableStateFlow(false)
    private val _stagedWatchApk = MutableStateFlow<StagedWatchApk?>(null)
    private val _stagingWatchApk = MutableStateFlow(false)
    private val _watchPluginUpdate = MutableStateFlow(
        watchPluginUpdateRepository.knownVersion().let { known ->
            WatchPluginUpdateState(
                installedVersion = known.version,
                versionSource = known.source,
            )
        },
    )
    private val _update = MutableStateFlow(
        UpdateState(channel = updateRepository.currentChannel()),
    )
    private val _busyTask = MutableStateFlow<String?>(null)
    private val _failureDialog = MutableStateFlow<TaskFailure?>(null)
    private val _adaptationState = MutableStateFlow<AppAdaptationUiState?>(null)
    private val _selectedAdaptationAppId = MutableStateFlow<String?>(null)
    private var adaptationEvalJob: Job? = null
    private var keepAliveRefreshJob: Job? = null
    private var settingsLaunchJob: Job? = null
    private var watchApkTimeoutJob: Job? = null
    private var watchPluginCheckJob: Job? = null
    private var watchPluginInstallJob: Job? = null
    private var watchBatchJob: Job? = null
    private var watchPluginDownloadCancelFlag: AtomicBoolean = AtomicBoolean(false)
    private var activeWatchPluginPush: ActiveWatchPluginPush? = null
    private var updateCheckJob: Job? = null
    private var updateDownloadJob: Job? = null
    private var updateDownloadCancelFlag: AtomicBoolean = AtomicBoolean(false)
    private var pendingInstallAfterPermission: Boolean = false
    private var autoInstallWatchPluginsAttempted: Boolean = false

    private data class ActiveWatchPluginPush(
        val tag: String,
        val version: String,
        val startedAtMs: Long,
    )

    private val _effects = MutableSharedFlow<AppUiEffect>(extraBufferCapacity = 16)
    val effects: SharedFlow<AppUiEffect> = _effects.asSharedFlow()

    private data class PersistedSnapshot(
        val onboarded: Boolean,
        val themeMode: ThemeMode,
        val config: SyncConfig,
        val syncStatus: SyncStatus,
        val dailyBuckets: Map<LocalDate, DailySyncBucket>,
    )

    private data class EphemeralSnapshot(
        val environment: EnvironmentState,
        val healthBridge: HealthBridgeState,
        val update: UpdateState,
        val busyTask: String?,
        val failureDialog: TaskFailure?,
    )

    private data class CompanionSnapshot(
        val watchTelemetry: WatchTelemetryState,
        val wifiSync: WifiSyncUiState,
        val watchApkInstall: WatchApkInstallUiState,
        val hookCompat: HookCompatUiState,
        val watchPlugin: WatchPluginUiState,
        val watchAdb: WatchAdbState,
        val watchHook: WatchHookBridgeState,
        val watchPluginUpdate: WatchPluginUpdateState,
        val deviceCapabilities: DeviceCapabilities,
        val adaptationState: AppAdaptationUiState?,
        val selectedAdaptationAppId: String?,
    )

    private val persistedFlow = combine(
        configRepository.onboarded,
        configRepository.themeMode,
        configRepository.syncConfig,
        syncStatusStore.status,
        syncStatusStore.dailyBuckets,
    ) { onboarded, themeMode, config, status, buckets ->
        PersistedSnapshot(onboarded, themeMode, config, status, buckets)
    }

    private val ephemeralFlow = combine(
        _environment,
        _healthBridge,
        _update,
        _busyTask,
        _failureDialog,
    ) { environment, healthBridge, update, busyTask, failureDialog ->
        EphemeralSnapshot(environment, healthBridge, update, busyTask, failureDialog)
    }

    private val keepAliveFlow = combine(
        _keepAlive,
        keepAliveRepository.config,
    ) { keepAlive, keepAliveConfig ->
        keepAlive.copy(config = keepAliveConfig)
    }

    private val watchApkFlow = combine(
        watchApkRepository.transferMode,
        _stagedWatchApk,
        _stagingWatchApk,
        watchApkRepository.status,
    ) { mode, stagedApk, isStaging, status ->
        status.toUiState(
            transferMode = mode,
            stagedApk = stagedApk,
            isStaging = isStaging,
        )
    }

    private val wifiSyncFlow = combine(
        wifiSyncRepository.status,
        _wifiSyncing,
    ) { wifiStatus, wifiSyncing ->
        wifiStatus.toUiState(isSyncing = wifiSyncing)
    }

    private val platformAdaptationFlow = combine(
        container.deviceCapabilities,
        _adaptationState,
        _selectedAdaptationAppId,
    ) { capabilities, adaptationState, selectedAppId ->
        Triple(capabilities, adaptationState, selectedAppId)
    }

    private val watchPluginCombinedFlow = combine(
        watchPluginRepository.state,
        watchAdbRepository.state,
        watchHookBridgeRepository.state,
        _watchPluginUpdate,
        platformAdaptationFlow,
    ) { plugin, watchAdb, watchHook, pluginUpdate, platformTriple ->
        listOf(plugin, watchAdb, watchHook, pluginUpdate, platformTriple)
    }

    @Suppress("UNCHECKED_CAST")
    private val companionFlow = combine(
        watchTelemetryStore.state,
        wifiSyncFlow,
        watchApkFlow,
        compatRepository.state,
        watchPluginCombinedFlow,
    ) { watchTelemetry, wifiSync, watchApkInstall, hookCompat, combined ->
        val watchPlugin = combined[0] as WatchPluginUiState
        val watchAdb = combined[1] as WatchAdbState
        val watchHook = combined[2] as WatchHookBridgeState
        val watchPluginUpdate = combined[3] as WatchPluginUpdateState
        val (deviceCapabilities, adaptationState, selectedAppId) =
            combined[4] as Triple<DeviceCapabilities, AppAdaptationUiState?, String?>
        CompanionSnapshot(
            watchTelemetry = watchTelemetry,
            wifiSync = wifiSync,
            watchApkInstall = watchApkInstall,
            hookCompat = hookCompat,
            watchPlugin = watchPlugin,
            watchAdb = watchAdb,
            watchHook = watchHook,
            watchPluginUpdate = watchPluginUpdate,
            deviceCapabilities = deviceCapabilities,
            adaptationState = adaptationState,
            selectedAdaptationAppId = selectedAppId,
        )
    }

    val uiState: StateFlow<AppUiState> = combine(
        persistedFlow,
        ephemeralFlow,
        eventLogStore.events,
        keepAliveFlow,
        companionFlow,
    ) { persisted, ephemeral, events, keepAlive, companion ->
        AppUiState(
            onboarded = persisted.onboarded,
            themeMode = persisted.themeMode,
            environment = ephemeral.environment,
            config = persisted.config,
            syncStatus = persisted.syncStatus,
            weeklyTrend = SyncStatsAggregator.buildWeeklyTrend(persisted.dailyBuckets),
            events = events,
            healthBridge = ephemeral.healthBridge,
            keepAlive = keepAlive,
            watchTelemetry = companion.watchTelemetry,
            watchPlugin = companion.watchPlugin,
            watchAdb = companion.watchAdb,
            watchHook = companion.watchHook,
            watchPluginUpdate = companion.watchPluginUpdate,
            wifiSync = companion.wifiSync,
            watchApkInstall = companion.watchApkInstall,
            hookCompat = companion.hookCompat,
            deviceCapabilities = companion.deviceCapabilities,
            adaptationState = companion.adaptationState,
            selectedAdaptationAppId = companion.selectedAdaptationAppId,
            update = ephemeral.update,
            busyTask = ephemeral.busyTask,
            failureDialog = ephemeral.failureDialog,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = AppUiState(
            onboarded = configRepository.onboarded.value,
            themeMode = configRepository.themeMode.value,
            config = configRepository.syncConfig.value,
            syncStatus = syncStatusStore.status.value,
            weeklyTrend = SyncStatsAggregator.buildWeeklyTrend(syncStatusStore.dailyBuckets.value),
            events = eventLogStore.events.value,
            healthBridge = _healthBridge.value,
            keepAlive = _keepAlive.value,
            watchTelemetry = watchTelemetryStore.state.value,
            watchPlugin = watchPluginRepository.state.value,
            watchAdb = watchAdbRepository.state.value,
            watchPluginUpdate = _watchPluginUpdate.value,
            wifiSync = wifiSyncRepository.status.value.toUiState(isSyncing = false),
            watchApkInstall = watchApkRepository.status.value.toUiState(
                transferMode = watchApkRepository.currentTransferMode(),
                stagedApk = null,
                isStaging = false,
            ),
            hookCompat = compatRepository.state.value,
            deviceCapabilities = container.deviceCapabilities.value,
            adaptationState = _adaptationState.value,
            selectedAdaptationAppId = _selectedAdaptationAppId.value,
            update = _update.value,
        ),
    )

    init {
        maybeAutoCheckUpdate()
        observeWatchPluginVersion()
        observeWatchPluginPushStatus()
        observeAdaptationTriggers()
        refreshAdaptationState()
        val cachedTelemetry = watchTelemetryStore.current()
        if (cachedTelemetry.hasBatteryLevel || cachedTelemetry.updatedAtMs > 0L) {
            watchExternalPublishers.publish(
                state = cachedTelemetry,
                config = configRepository.currentSyncConfig(),
            )
        }
        bootstrapWatchHookAndMdns()
    }

    fun onAction(action: AppUiAction) {
        when (action) {
            AppUiAction.RefreshEnvironment -> refreshEnvironment()
            AppUiAction.CompleteOnboarding -> configRepository.setOnboarded(true)
            is AppUiAction.SetThemeMode -> configRepository.setThemeMode(action.mode)
            is AppUiAction.UpdateConfig -> updateSyncConfig(action.transform)
            is AppUiAction.FixCheckItem -> fixCheckItem(action.item)

            AppUiAction.FixAllWithRoot -> runRootAction(
                title = "One-Tap Grant",
                successMessage = "Granted DND access and added to battery whitelist",
            ) { systemGateway.fixAllWithRoot() }

            AppUiAction.GrantDndAccess -> runRootAction(
                title = "Grant DND Access",
                successMessage = "Granted DND access to WearBridge and watch plugin",
            ) { systemGateway.grantDndAccess() }

            AppUiAction.ApplyBatteryWhitelist -> runRootAction(
                title = "Add to Battery Whitelist",
                successMessage = "Added to battery whitelist and allowed background execution",
            ) { systemGateway.applyBatteryWhitelist() }

            AppUiAction.RestartPlugin -> runRootAction(
                title = "Restart Watch Plugin",
                successMessage = "Plugin stopped; opening Galaxy Wearable to relaunch",
                onSuccess = {
                    emitIntent("Galaxy Wearable is not installed") { ctx -> systemGateway.openWearable(ctx) }
                },
            ) { systemGateway.stopPlugin() }

            AppUiAction.OpenWatchFirmwareUpdate -> runRootAction(
                title = "Open Firmware Update",
                successMessage = "Opened watch firmware update page",
            ) { systemGateway.openWatchSoftwareUpdate() }

            AppUiAction.OpenLsposedManager -> runRootAction(
                title = "Open LSPosed Manager",
                successMessage = "Opened LSPosed Manager",
            ) { systemGateway.openLsposedManager() }

            AppUiAction.RepairSpayDatabase -> runRootAction(
                title = "Initialize Samsung Pay Database",
                successMessage = "Initialized; reopen Samsung Pay to apply",
            ) { systemGateway.initGearDatabase() }

            AppUiAction.BackupWatchTransferState -> runAutomatedWatchTransferBackup()

            AppUiAction.RestoreWatchTransferState -> runAutomatedWatchTransferRestore()

            AppUiAction.OpenDndSettings -> emitIntent("Unable to open DND access settings") { ctx ->
                systemGateway.openDndAccessSettings(ctx)
            }

            AppUiAction.RequestBatteryWhitelistApp -> emitIntent("Unable to open battery optimization settings") { ctx ->
                systemGateway.requestIgnoreBatteryOptimizations(ctx)
            }

            is AppUiAction.OpenBatteryConfig -> launchSettingsPreferRoot(
                hasRootRoute = systemGateway.hasRootBatteryConfigRoute(action.packageName, action.label),
                fallbackMessage = "Unable to open app battery settings",
                rootLauncher = { systemGateway.openBatteryConfigViaRoot(action.packageName, action.label) },
            ) { ctx ->
                systemGateway.openBatteryConfig(ctx, action.packageName, action.label)
            }

            AppUiAction.OpenAutostart -> launchSettingsPreferRoot(
                hasRootRoute = systemGateway.hasRootAutostartRoute(),
                fallbackMessage = "Unable to open background & autostart settings",
                rootLauncher = { systemGateway.openAutostartViaRoot() },
            ) { ctx ->
                systemGateway.openAutostart(ctx)
            }

            AppUiAction.OpenAssociateStart -> launchSettingsPreferRoot(
                hasRootRoute = systemGateway.hasRootAssociateStartRoute(),
                fallbackMessage = "Unable to open associated startup settings",
                rootLauncher = { systemGateway.openAssociateStartViaRoot() },
            ) { ctx ->
                systemGateway.openAssociateStart(ctx)
            }

            AppUiAction.OpenWearable -> emitIntent("Galaxy Wearable is not installed") { ctx ->
                systemGateway.openWearable(ctx)
            }

            is AppUiAction.OpenStore -> emitIntent("Unable to open app store") { ctx ->
                systemGateway.openStore(ctx, action.packageName)
            }

            is AppUiAction.OpenAppInfo -> emitIntent("Unable to open app info") { ctx ->
                systemGateway.openAppDetails(ctx, action.packageName)
            }

            is AppUiAction.OpenUrl -> emitIntent("No browser app available") { ctx ->
                systemGateway.openUrl(ctx, action.url)
            }

            // Watch telemetry, modes & auto-mute toggles
            is AppUiAction.ToggleWatchBatteryTelemetry -> {
                updateSyncConfig { it.copy(watchBatteryTelemetry = action.enabled) }
                if (!action.enabled) {
                    watchTelemetryNotifier.cancelChargingOngoing()
                    watchTelemetryNotifier.cancelFullChargeAlert()
                }
                watchExternalPublishers.publish(
                    state = watchTelemetryStore.current(),
                    config = configRepository.currentSyncConfig(),
                    forceBluetooth = true,
                    forceDeviceCenter = true,
                )
            }

            is AppUiAction.ToggleWatchFullChargeAlert -> {
                updateSyncConfig { it.copy(watchFullChargeAlert = action.enabled) }
                if (!action.enabled) {
                    watchTelemetryNotifier.cancelFullChargeAlert()
                }
            }

            is AppUiAction.SetWatchFullChargeThreshold -> {
                val clamped = action.threshold.coerceIn(
                    SyncConfig.MIN_WATCH_FULL_CHARGE_THRESHOLD,
                    SyncConfig.MAX_WATCH_FULL_CHARGE_THRESHOLD,
                )
                updateSyncConfig { it.copy(watchFullChargeThreshold = clamped) }
            }

            is AppUiAction.ToggleWatchDisconnectAlert -> {
                updateSyncConfig { it.copy(watchDisconnectAlert = action.enabled) }
                if (!action.enabled) {
                    watchTelemetryNotifier.cancelDisconnectAlert()
                }
            }

            is AppUiAction.ToggleWatchBluetoothBatteryBroadcast -> {
                updateSyncConfig { it.copy(watchBluetoothBatteryBroadcast = action.enabled) }
                watchExternalPublishers.publish(
                    state = watchTelemetryStore.current(),
                    config = configRepository.currentSyncConfig(),
                    forceBluetooth = true,
                )
            }

            is AppUiAction.ToggleWatchDeviceCenterBridge -> {
                updateSyncConfig { it.copy(watchDeviceCenterBridge = action.enabled) }
                watchExternalPublishers.publish(
                    state = watchTelemetryStore.current(),
                    config = configRepository.currentSyncConfig(),
                    forceDeviceCenter = true,
                )
            }

            is AppUiAction.ToggleTheaterModeSync -> {
                updateSyncConfig { it.copy(theaterModeSync = action.enabled) }
            }

            is AppUiAction.ToggleWearingAutoMute -> {
                updateSyncConfig { it.copy(wearingAutoMutePhone = action.enabled) }
                if (!action.enabled) {
                    wearingMuteController.forceRestoreIfMuted()
                }
            }

            // Root Wi-Fi password sync
            is AppUiAction.ToggleWifiConfigSync -> {
                updateSyncConfig { it.copy(wifiConfigSyncEnabled = action.enabled) }
            }

            AppUiAction.TriggerWifiSync -> runWifiSyncNow()

            // Clock, calendar & companion ecosystem tools
            is AppUiAction.ToggleTimerSync -> {
                updateSyncConfig { it.copy(timerSyncEnabled = action.enabled) }
            }

            is AppUiAction.ToggleWorldClockSync -> {
                updateSyncConfig { it.copy(worldClockSyncEnabled = action.enabled) }
            }

            is AppUiAction.ToggleCalendarEnhance -> {
                updateSyncConfig { it.copy(calendarEnhanceEnabled = action.enabled) }
            }

            is AppUiAction.ToggleVoiceRecorderEnhance -> {
                updateSyncConfig { it.copy(voiceRecorderEnhanceEnabled = action.enabled) }
            }

            is AppUiAction.ToggleVoiceRecorderMiImport -> {
                val effective = container.effectiveConfig()
                updateSyncConfig { current ->
                    if (action.enabled &&
                        !effective.hasRomRecorderPreset &&
                        current.voiceRecorderExportDir.isBlank()
                    ) {
                        current.copy(
                            voiceRecorderMiImport = true,
                            voiceRecorderExportDir = effective.defaultVoiceRecorderExportDir,
                        )
                    } else {
                        current.copy(voiceRecorderMiImport = action.enabled)
                    }
                }
            }

            is AppUiAction.SetVoiceRecorderExportDir -> {
                val trimmed = action.dir.trim()
                if (trimmed.isEmpty()) {
                    updateSyncConfig { it.copy(voiceRecorderExportDir = "") }
                    emitMessage("Restored default recording archive directory")
                } else {
                    val error = VoiceRecorderPathPolicy.validateCustomTargetDir(trimmed)
                    if (error != null) {
                        emitMessage("Invalid directory: $error", isError = true)
                    } else {
                        val normalized = VoiceRecorderPathPolicy.normalizeCustomTargetDir(trimmed)
                        updateSyncConfig { it.copy(voiceRecorderExportDir = normalized) }
                        emitMessage("Recording archive directory updated")
                    }
                }
            }

            is AppUiAction.ToggleCameraController -> {
                updateSyncConfig { it.copy(cameraControllerEnabled = action.enabled) }
                notifyWatchCameraOobeSync()
            }

            is AppUiAction.SetWatchDisplayAlias -> {
                val cleaned = action.alias.trim().take(48)
                updateSyncConfig { it.copy(watchDisplayAlias = cleaned) }
                emitMessage(
                    if (cleaned.isEmpty()) "Watch display alias reset to stock"
                    else "Watch display alias set to \"$cleaned\" (restart Watch Plugin to apply)",
                )
            }

            // Watch APK install push
            is AppUiAction.SelectWatchApk -> selectWatchApk(action.uri)
            AppUiAction.ClearSelectedWatchApk -> clearSelectedWatchApk()
            is AppUiAction.SetWatchApkTransferMode -> watchApkRepository.setTransferMode(action.mode)
            AppUiAction.PushSelectedWatchApk -> pushSelectedWatchApk()

            // Extended unlock suite toggles
            is AppUiAction.ToggleUnlockShmAgeGate -> {
                updateSyncConfig { it.copy(unlockShmAgeGate = action.enabled) }
            }

            is AppUiAction.ToggleUnlockSHealthAdvanced -> {
                updateSyncConfig { it.copy(unlockSHealthAdvanced = action.enabled) }
            }

            AppUiAction.RefreshKeepAliveStatus -> refreshKeepAliveStatus()
            is AppUiAction.UpdateKeepAliveConfig -> updateKeepAliveConfig(action.transform)
            AppUiAction.ApplyKeepAliveNow -> runKeepAliveApply(trigger = "manual")
            AppUiAction.RestoreKeepAliveDefaults -> runKeepAliveRestoreDefaults()

            AppUiAction.RefreshHealthSummary -> refreshHealthSummary()
            AppUiAction.RunHealthSyncNow -> runHealthSyncNow()
            AppUiAction.RequestHealthDump -> runHealthDump()
            AppUiAction.PushToMiHealth -> runHealthPush()

            AppUiAction.RefreshAllCompatAndEnvironment -> refreshAllCompatAndEnvironment()
            is AppUiAction.InspectSupportedApp -> {
                _selectedAdaptationAppId.value = action.appId
            }
            AppUiAction.DismissSupportedAppDetail -> {
                _selectedAdaptationAppId.value = null
            }
            is AppUiAction.ScanAllCompat -> runCompatScanAll(force = action.force)
            is AppUiAction.ScanPackageCompat -> runCompatScanPackage(action.packageName, force = action.force)
            is AppUiAction.ResetUnitCircuitBreaker -> resetUnitCircuitBreaker(action.packageName, action.unitId)
            is AppUiAction.SetUnitOverride -> setUnitOverride(action.packageName, action.unitId, action.override)
            is AppUiAction.RequestLspScope -> requestLspScope(action.packageName)
            is AppUiAction.RestartTargetPackage -> restartTargetPackage(action.packageName)
            is AppUiAction.ExportCompatDiagnostics -> exportCompatDiagnostics(action.packageName)
            is AppUiAction.CopyCompatDiagnosticsSummary -> copyCompatDiagnosticsSummary(action.packageName)

            AppUiAction.SyncAlarmsNow -> {
                if (!configRepository.currentSyncConfig().alarmSync) {
                    emitMessage("Please enable \"Alarm Sync\" first", isError = true)
                } else {
                    val sent = BridgeEmitter.requestAlarmSyncNow(appContext)
                    emitMessage(
                        if (sent) "Requested full alarm sync from watch plugin" else "Failed to send alarm sync request",
                        isError = !sent,
                    )
                }
            }

            is AppUiAction.SimulateWatchSleep -> {
                BridgeEmitter.sendSleepState(appContext, action.sleeping)
                emitMessage(
                    if (action.sleeping) "Sent simulated sleep signal (fallback)" else "Sent simulated wake signal (fallback)",
                )
            }

            AppUiAction.RefreshWatchPlugin -> watchPluginRepository.refreshConnection()
            is AppUiAction.RunWatchPluginCommand -> {
                when {
                    watchPluginRepository.state.value.connected -> {
                        val error = watchPluginRepository.sendCommand(action.command, action.args)
                        if (error != null) emitMessage(error, isError = true)
                    }
                    watchAdbRepository.state.value.connected -> {
                        viewModelScope.launch {
                            val (ok, summary, text) = withContext(Dispatchers.IO) {
                                watchAdbRepository.runWatchToolkitCommandOverAdb(action.command.wire, action.args)
                            }
                            watchPluginRepository.publishExternalResult(action.command, ok, summary, text)
                            emitMessage(summary, isError = !ok)
                        }
                    }
                    watchHookBridgeRepository.state.value.moduleInstalled || watchTelemetryStore.state.value.connectionType.isConnected -> {
                        runWatchAdbTask {
                            watchHookBridgeRepository.sendCommandOverDataLayer(
                                "TOOLKIT_CMD",
                                buildJsonArgs("command" to action.command.wire, "args" to action.args),
                            )
                        }
                    }
                    else -> emitMessage("Connect WatchLink, WatchHook BT, or Wireless ADB first", isError = true)
                }
            }
            is AppUiAction.SilentInstallWatchApk -> {
                when {
                    watchPluginRepository.state.value.connected -> {
                        val error = watchPluginRepository.silentInstallApk(
                            uri = action.uri,
                            downgrade = action.downgrade,
                            grantAll = action.grantAll,
                        )
                        if (error != null) emitMessage(error, isError = true)
                    }
                    watchAdbRepository.state.value.connected -> runWatchAdbTask {
                        val appCtx = getApplication<Application>()
                        val tmp = File(appCtx.cacheDir, "silent_install_watch.apk")
                        try {
                            appCtx.contentResolver.openInputStream(action.uri)?.use { inp ->
                                tmp.outputStream().use { out -> inp.copyTo(out) }
                            } ?: return@runWatchAdbTask (false to "Cannot open APK")
                            watchAdbRepository.installWatchApkFile(tmp, "Silent Watch APK")
                        } finally {
                            tmp.delete()
                        }
                    }
                    watchHookBridgeRepository.state.value.moduleInstalled || watchTelemetryStore.state.value.connectionType.isConnected -> {
                        runWatchAdbTask {
                            val appCtx = getApplication<Application>()
                            val totalBytes = runCatching {
                                appCtx.contentResolver.openAssetFileDescriptor(action.uri, "r")?.use { it.length } ?: -1L
                            }.getOrDefault(-1L)
                            val tid = System.currentTimeMillis().toString()
                            watchHookBridgeRepository.streamFileOverChannel(
                                channelPath = "${WatchHookBridgeRepository.PATH_CH_APK}$tid",
                                openInputStream = {
                                    appCtx.contentResolver.openInputStream(action.uri)
                                        ?: throw IllegalStateException("Cannot open APK")
                                },
                                totalBytes = totalBytes,
                                onProgress = { frac, lbl -> watchAdbRepository.setInstallProgress(frac, lbl) },
                            )
                        }
                    }
                    else -> emitMessage("Connect WatchLink, WatchHook BT, or Wireless ADB first", isError = true)
                }
            }
            AppUiAction.ClearWatchPluginResult -> watchPluginRepository.clearLastResult()
            is AppUiAction.CheckWatchPluginUpdate -> checkWatchPluginUpdate(manual = action.manual)
            is AppUiAction.InstallWatchPluginUpdate -> installWatchPluginUpdate(
                forceRedownload = action.forceRedownload,
            )
            AppUiAction.CancelWatchPluginDownload -> cancelWatchPluginDownload()

            is AppUiAction.AutomateEsimSetup -> runRootAction(
                title = "Enable Hidden eSIM Test Mode (Root)",
                successMessage = if (action.disableWifi) {
                    "Enabled eSIM test flags & disabled phone Wi-Fi; opening Galaxy Wearable"
                } else {
                    "Enabled eSIM test flags; opening Galaxy Wearable"
                },
                onSuccess = {
                    emitIntent("Galaxy Wearable is not installed") { ctx -> systemGateway.openWearable(ctx) }
                },
            ) { systemGateway.automateWearableEsimSetup(disablePhoneWifi = action.disableWifi) }

            is AppUiAction.SetPhoneWifiEnabled -> runRootAction(
                title = if (action.enabled) "Enable Phone Wi-Fi" else "Disable Phone Wi-Fi",
                successMessage = if (action.enabled) "Phone Wi-Fi enabled" else "Phone Wi-Fi disabled",
            ) { systemGateway.setPhoneWifiEnabled(action.enabled) }

            is AppUiAction.RunWatchDebloatPreset -> runWatchDebloatPreset(
                presetId = action.presetId,
                restore = action.restore,
                preferAdb = action.preferAdb,
            )

            AppUiAction.RefreshWatchAdb -> refreshWatchAdb()
            is AppUiAction.ConnectWatchAdb -> connectWatchAdb(
                endpoint = action.endpoint,
                pairEndpoint = action.pairEndpoint,
                pairCode = action.pairCode,
            )
            AppUiAction.SetupWatchGoogleWallet -> setupWatchGoogleWallet()
            AppUiAction.SetupWatchDevAndHealthPlatform -> setupWatchDevAndHealthPlatform()
            is AppUiAction.ToggleStockWatchShm -> toggleStockWatchShm(action.disableForLibreWrist)
            is AppUiAction.RunWatchAdbCommand -> runWatchAdbTask {
                if (watchAdbRepository.state.value.connected) {
                    watchAdbRepository.runCustomShellCommand(action.command, action.asRoot)
                } else {
                    watchHookBridgeRepository.sendCommandOverDataLayer(
                        "RUN_SHELL",
                        buildJsonArgs("command" to action.command),
                    )
                }
            }
            AppUiAction.CheckWatch4RootReadiness -> runWatchAdbTask { watchAdbRepository.checkWatch4RootReadiness() }
            AppUiAction.PatchWatchBootOnWatch -> runWatchAdbTask { watchAdbRepository.patchWatchBootOnWatch() }
            AppUiAction.RunWatchDirtyFragExploit -> runWatchAdbTask { watchAdbRepository.runDirtyFragExploit() }
            AppUiAction.InstallWatchMagiskApk -> runWatchAdbTask { watchAdbRepository.installWatchMagiskApk() }
            is AppUiAction.InstallWatchMagiskModule -> runWatchAdbTask {
                if (watchAdbRepository.state.value.connected) {
                    watchAdbRepository.installWatchMagiskModule(action.uri)
                } else {
                    val appCtx = getApplication<Application>()
                    val totalBytes = runCatching {
                        appCtx.contentResolver.openAssetFileDescriptor(action.uri, "r")?.use { it.length } ?: -1L
                    }.getOrDefault(-1L)
                    val tid = System.currentTimeMillis().toString()
                    try {
                        watchHookBridgeRepository.streamFileOverChannel(
                            channelPath = "${WatchHookBridgeRepository.PATH_CH_MODULE}$tid",
                            openInputStream = {
                                appCtx.contentResolver.openInputStream(action.uri)
                                    ?: throw IllegalStateException("Cannot open module zip")
                            },
                            totalBytes = totalBytes,
                            onProgress = { frac, lbl ->
                                watchAdbRepository.setInstallProgress(
                                    frac,
                                    lbl,
                                    com.alfred.wearbridge.data.watchlink.WatchInstallKind.MAGISK_MODULE,
                                )
                            },
                        )
                    } finally {
                        watchAdbRepository.setInstallProgress(null, "")
                    }
                }
            }
            AppUiAction.RefreshWatchMagiskState -> runWatchAdbTask {
                val res = if (watchAdbRepository.state.value.connected) {
                    val r = watchAdbRepository.refreshWatchMagiskState()
                    if (watchAdbRepository.state.value.watchIconsDir.isBlank() ||
                        watchAdbRepository.state.value.iconsVersion == 0
                    ) {
                        watchAdbRepository.syncWatchAppIconsOverAdb()
                    }
                    r
                } else {
                    watchHookBridgeRepository.sendCommandOverDataLayer("MAGISK_STATUS")
                }
                res
            }
            is AppUiAction.ToggleWatchMagiskModule -> runWatchAdbTask {
                if (watchAdbRepository.state.value.connected) {
                    watchAdbRepository.setWatchMagiskModuleState(action.moduleId, enabled = action.enabled)
                } else {
                    watchHookBridgeRepository.sendCommandOverDataLayer(
                        "MAGISK_MODULE_STATE",
                        buildJsonArgs("moduleId" to action.moduleId, "enabled" to action.enabled),
                    )
                }
            }
            is AppUiAction.RemoveWatchMagiskModule -> runWatchAdbTask {
                if (watchAdbRepository.state.value.connected) {
                    watchAdbRepository.setWatchMagiskModuleState(action.moduleId, remove = action.remove)
                } else {
                    watchHookBridgeRepository.sendCommandOverDataLayer(
                        "MAGISK_MODULE_STATE",
                        buildJsonArgs("moduleId" to action.moduleId, "remove" to action.remove),
                    )
                }
            }
            is AppUiAction.SetWatchMagiskSetting -> runWatchAdbTask {
                if (watchAdbRepository.state.value.connected) {
                    watchAdbRepository.setWatchMagiskSetting(action.key, action.enabled)
                } else {
                    watchHookBridgeRepository.sendCommandOverDataLayer(
                        "MAGISK_SET_SETTING",
                        buildJsonArgs("key" to action.key, "enabled" to action.enabled),
                    )
                }
            }
            is AppUiAction.SetWatchMagiskSuPolicy -> runWatchAdbTask {
                if (watchAdbRepository.state.value.connected) {
                    watchAdbRepository.setWatchMagiskSuPolicy(action.uid, action.policy)
                } else {
                    watchHookBridgeRepository.sendCommandOverDataLayer(
                        "MAGISK_SU_POLICY",
                        buildJsonArgs("uid" to action.uid, "policy" to action.policy),
                    )
                }
            }
            is AppUiAction.GrantWatchMagiskSuPackage -> runWatchAdbTask {
                if (watchAdbRepository.state.value.connected) {
                    watchAdbRepository.grantWatchMagiskSuByPackage(action.packageName, action.grant)
                } else {
                    watchHookBridgeRepository.sendCommandOverDataLayer(
                        "MAGISK_SU_POLICY",
                        buildJsonArgs("packageName" to action.packageName, "policy" to if (action.grant) 2 else 1),
                    )
                }
            }
            AppUiAction.InspectWatchHomeLauncher -> runWatchAdbTask {
                if (watchAdbRepository.state.value.connected) {
                    watchAdbRepository.inspectWatchHomeAndMemory()
                } else {
                    watchHookBridgeRepository.sendCommandOverDataLayer("INSPECT_HOME")
                }
            }
            is AppUiAction.SetWatchHomeLauncher -> runWatchAdbTask {
                if (watchAdbRepository.state.value.connected) {
                    watchAdbRepository.setWatchHomeLauncher(action.componentOrPackage)
                } else {
                    watchHookBridgeRepository.sendCommandOverDataLayer(
                        "SET_HOME",
                        buildJsonArgs("target" to action.componentOrPackage),
                    )
                }
            }
            AppUiAction.DumpWatchPackages -> runWatchAdbTask {
                if (watchAdbRepository.state.value.connected) {
                    watchAdbRepository.dumpWatchPackages()
                } else {
                    watchHookBridgeRepository.sendCommandOverDataLayer("DUMP_PACKAGES")
                }
            }
            AppUiAction.RebootWatchAdb -> runWatchAdbTask {
                if (watchAdbRepository.state.value.connected) {
                    watchAdbRepository.rebootWatch()
                } else {
                    watchHookBridgeRepository.sendCommandOverDataLayer("REBOOT")
                }
            }
            is AppUiAction.InstallWatchCatalogModule -> runWatchAdbTask {
                val spec = WatchRootModuleCatalog.findById(action.moduleId)
                    ?: return@runWatchAdbTask (false to "Unknown module: ${action.moduleId}")
                val (url, tagOrErr) = watchAdbRepository.resolveLatestModuleZipUrl(spec.releasesApiUrl)
                if (url.isNullOrBlank()) {
                    false to "Failed resolving ${spec.name}: $tagOrErr"
                } else if (watchAdbRepository.state.value.connected) {
                    watchAdbRepository.downloadAndInstallMagiskModule(url, "${spec.name} ($tagOrErr)")
                } else {
                    watchHookBridgeRepository.sendCommandOverDataLayer(
                        "INSTALL_MAGISK_MODULE_URL",
                        buildJsonArgs("url" to url),
                    )
                }
            }
            AppUiAction.OpenWatchLsposedManager -> runWatchAdbTask {
                val launchCmd = "am start -c org.lsposed.manager.LAUNCH_MANAGER -a android.intent.action.MAIN com.android.shell/.BugreportWarningActivity 2>/dev/null || " +
                    "monkey -p org.lsposed.manager -c android.intent.category.LAUNCHER 1 2>/dev/null || true"
                if (watchAdbRepository.state.value.connected) {
                    watchAdbRepository.runCustomShellCommand(launchCmd, asRoot = true)
                } else {
                    watchHookBridgeRepository.sendCommandOverDataLayer(
                        "RUN_SHELL",
                        buildJsonArgs("command" to launchCmd),
                    )
                }
            }
            AppUiAction.RefreshWatchLspState -> runWatchAdbTask {
                if (watchAdbRepository.state.value.connected) {
                    watchAdbRepository.refreshWatchLspState()
                } else {
                    watchHookBridgeRepository.sendCommandOverDataLayer("LSP_STATUS")
                }
            }
            is AppUiAction.SetWatchLspModuleEnabled -> runWatchAdbTask {
                if (watchAdbRepository.state.value.connected) {
                    watchAdbRepository.setWatchLspModuleEnabled(action.packageName, action.enabled)
                } else {
                    watchHookBridgeRepository.sendCommandOverDataLayer(
                        "LSP_SET_MODULE",
                        buildJsonArgs("packageName" to action.packageName, "enabled" to action.enabled),
                    )
                }
            }
            is AppUiAction.SetWatchLspScope -> runWatchAdbTask {
                if (watchAdbRepository.state.value.connected) {
                    watchAdbRepository.setWatchLspScope(action.modulePackage, action.targetPackage, action.add)
                } else {
                    watchHookBridgeRepository.sendCommandOverDataLayer(
                        "LSP_SET_SCOPE",
                        buildJsonArgs(
                            "modulePackage" to action.modulePackage,
                            "targetPackage" to action.targetPackage,
                            "add" to action.add,
                        ),
                    )
                }
            }
            is AppUiAction.OpenWatchMagiskWebUi -> runWatchAdbTask {
                if (watchAdbRepository.state.value.connected) {
                    watchAdbRepository.stageModuleWebUi(action.moduleId)
                } else {
                    val mod = action.moduleId
                    if (mod.contains("vector", ignoreCase = true) || mod.contains("lsposed", ignoreCase = true)) {
                        watchAdbRepository.stageBuiltInVectorWebUi(mod)
                    } else if (watchAdbRepository.hasCachedWebUi(mod)) {
                        val cacheDir = File(getApplication<Application>().cacheDir, "magisk_webui/$mod").absolutePath
                        watchAdbRepository.openStagedWebUi(mod, cacheDir)
                        true to "Opened cached WebUI for $mod (BT shell active)"
                    } else {
                        watchHookBridgeRepository.sendCommandOverDataLayer(
                            "STAGE_WEBUI",
                            buildJsonArgs("moduleId" to mod),
                        )
                        // Also fire RUN_SHELL gz+base64 fallback in case watch has older WatchHook APK.
                        val fallbackCmd = "if [ -d '/data/adb/modules/$mod/webroot' ]; then " +
                            "echo \"BT_WEBUI_GZ|$mod|\$(tar -C '/data/adb/modules/$mod/webroot' -cf - . 2>/dev/null | gzip -c | base64 -w 0)\"; fi"
                        watchHookBridgeRepository.sendCommandOverDataLayer(
                            "RUN_SHELL",
                            buildJsonArgs("command" to fallbackCmd),
                        )
                    }
                }
            }
            AppUiAction.DismissWatchMagiskWebUi -> watchAdbRepository.dismissModuleWebUi()
            is AppUiAction.SetWatchSuFilter -> watchAdbRepository.setWatchSuFilter(action.filter, action.showSystem)
            AppUiAction.OptimizeWatch -> runWatchAdbTask {
                if (watchAdbRepository.state.value.connected) {
                    watchAdbRepository.optimizeWatch()
                } else {
                    watchHookBridgeRepository.sendCommandOverDataLayer("OPTIMIZE_WATCH")
                }
            }
            AppUiAction.ClearWatchAdbOutput -> watchAdbRepository.clearLastOutput()
            AppUiAction.RefreshWatchInstalledPackages -> runWatchAdbTask {
                if (watchAdbRepository.state.value.connected) {
                    val pkgs = watchAdbRepository.refreshInstalledWatchPackages()
                    (pkgs.isNotEmpty()) to "Loaded ${pkgs.size} installed watch packages"
                } else {
                    watchHookBridgeRepository.sendCommandOverDataLayer("MAGISK_STATUS")
                }
            }
            AppUiAction.SyncWatchAppIcons -> runWatchAdbTask {
                if (watchAdbRepository.state.value.connected) {
                    watchAdbRepository.syncWatchAppIconsOverAdb()
                } else {
                    watchHookBridgeRepository.sendCommandOverDataLayer("EXPORT_APP_ICONS", buildJsonArgs("stream" to true))
                }
            }
            AppUiAction.GrantNotificationListenerAccess -> {
                val appCtx = getApplication<Application>()
                val comp = com.alfred.wearbridge.service.WearBridgeNotificationListenerService.componentName(appCtx)
                if (_environment.value.report[CheckItem.ROOT] == true) {
                    viewModelScope.launch {
                        val res = withContext(Dispatchers.IO) {
                            com.alfred.wearbridge.data.shell.RootShell.exec("cmd notification allow_listener '$comp' 2>&1")
                        }
                        if (com.alfred.wearbridge.service.WearBridgeNotificationListenerService.isPermissionGranted(appCtx)) {
                            emitMessage("Granted Notification Access to WearBridge")
                        } else {
                            emitMessage(res.text.ifBlank { "Open Notification Access and enable WearBridge" }, isError = true)
                            emitIntent("Cannot open Notification Access settings") { ctx ->
                                ctx.startActivity(
                                    android.content.Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                                )
                                true
                            }
                        }
                    }
                } else {
                    emitIntent("Cannot open Notification Access settings") { ctx ->
                        ctx.startActivity(
                            android.content.Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                        true
                    }
                }
            }

            AppUiAction.PushWatchHookModule -> runWatchAdbTask {
                val cfgJson = watchHookBridgeRepository.state.value.toConfigJson()
                val res = watchAdbRepository.pushAndEnableWatchHookModule(cfgJson)
                if (res.first) {
                    watchHookBridgeRepository.applyAdbStatus(moduleInstalled = true, statusText = res.second)
                }
                res
            }
            AppUiAction.RefreshWatchHookStatus -> refreshWatchHookStatus()
            is AppUiAction.ToggleWatchHookSetting -> {
                val updated = watchHookBridgeRepository.updateSettings { cur ->
                    when (action.key) {
                        "unlockCameraController" -> cur.copy(unlockCameraController = action.enabled)
                        "spoofLockedBootloader" -> cur.copy(spoofLockedBootloader = action.enabled)
                        "unlockWatchShm" -> cur.copy(unlockWatchShm = action.enabled)
                        "spoofManufacturerSamsung" -> cur.copy(spoofManufacturerSamsung = action.enabled)
                        "adbWifiEnabled" -> cur.copy(adbWifiEnabled = action.enabled)
                        "mirrorPhoneNotifications" -> cur.copy(mirrorPhoneNotifications = action.enabled)
                        else -> cur
                    }
                }
                if (action.key == "mirrorPhoneNotifications") {
                    emitMessage(
                        if (action.enabled) {
                            "Phone notification mirroring to WatchHook enabled"
                        } else {
                            "Phone notification mirroring to WatchHook paused"
                        },
                    )
                } else if (action.key == "adbWifiEnabled") {
                    runWatchAdbTask {
                        if (watchAdbRepository.state.value.connected) {
                            watchAdbRepository.runCustomShellCommand(
                                "settings put global adb_wifi_enabled ${if (action.enabled) 1 else 0}; settings put global adb_allowed_connection_time 0",
                                asRoot = true,
                            )
                        } else {
                            watchHookBridgeRepository.sendCommandOverDataLayer(
                                "ENABLE_ADB_WIFI",
                                buildJsonArgs("enabled" to action.enabled, "persist" to true),
                            )
                        }
                    }
                } else {
                    syncWatchHookConfig(updated, restartTargets = false)
                }
            }
            is AppUiAction.SetWatchHookCsc -> {
                val updated = watchHookBridgeRepository.updateSettings {
                    it.copy(cscSpoofCode = action.cscCode.trim().uppercase())
                }
                syncWatchHookConfig(updated, restartTargets = true)
            }
            is AppUiAction.SetWatchPayButtonRemap -> {
                val updated = watchHookBridgeRepository.updateSettings {
                    it.copy(remapPayButtonPkg = action.targetPackage.trim())
                }
                syncWatchHookConfig(updated, restartTargets = false)
            }
            AppUiAction.SyncWatchHookSettings -> syncWatchHookConfig(
                watchHookBridgeRepository.state.value,
                restartTargets = true,
            )
            AppUiAction.QueryWatchPaymentApps -> runWatchAdbTask {
                if (watchAdbRepository.state.value.connected) {
                    val (ok, snap, msg) = watchAdbRepository.queryWatchPaymentApps()
                    if (ok && snap != null) {
                        watchHookBridgeRepository.applyAdbStatus(
                            defaultPayComp = snap.defaultComponent,
                            walletHolders = snap.walletHolders,
                            nfcOn = snap.nfcOn,
                            hceServices = snap.hceServices,
                            statusText = msg,
                        )
                    }
                    ok to msg
                } else {
                    watchHookBridgeRepository.sendCommandOverDataLayer("GET_STATUS")
                }
            }
            is AppUiAction.SetWatchPaymentApp -> runWatchAdbTask {
                val updated = watchHookBridgeRepository.updateSettings { cur ->
                    cur.copy(
                        defaultPaymentComponent = action.component.ifBlank { action.packageName },
                        remapPayButtonPkg = if (action.remapPayButton) {
                            if (action.packageName == PackageNames.SPAY_GEAR) "" else action.packageName
                        } else {
                            cur.remapPayButtonPkg
                        },
                    )
                }
                if (watchAdbRepository.state.value.connected) {
                    watchAdbRepository.setWatchPaymentApp(
                        packageName = action.packageName,
                        component = action.component,
                        updatedConfigJson = updated.toConfigJson(),
                    )
                } else {
                    val args = buildJsonArgs(
                        "packageName" to action.packageName,
                        "component" to action.component,
                        "remapPayButton" to action.remapPayButton,
                    )
                    watchHookBridgeRepository.sendCommandOverDataLayer("SET_PAYMENT_APP", args)
                }
            }
            AppUiAction.PrepWatchCameraController -> runWatchAdbTask {
                if (watchAdbRepository.state.value.connected) {
                    watchAdbRepository.prepWatchCameraController()
                } else {
                    watchHookBridgeRepository.sendCommandOverDataLayer("PREP_CAMERA")
                }
            }
            is AppUiAction.ToggleWatchOtaBlocker -> runWatchAdbTask {
                if (watchAdbRepository.state.value.connected) {
                    val res = watchAdbRepository.toggleWatchOtaBlocker(action.block)
                    if (res.first) {
                        watchHookBridgeRepository.applyAdbStatus(fotaBlocked = action.block, statusText = res.second)
                    }
                    res
                } else {
                    watchHookBridgeRepository.sendCommandOverDataLayer(
                        "TOGGLE_FOTA",
                        buildJsonArgs("block" to action.block),
                    )
                }
            }
            is AppUiAction.SetWatchTweaks -> runWatchAdbTask {
                val args = buildString(96) {
                    append('{')
                    var first = true
                    action.animScale?.let {
                        PureJson.appendKey(this, "animScale", first = first)
                        append(it)
                        first = false
                    }
                    action.screenTimeoutMs?.let {
                        PureJson.appendKey(this, "screenTimeoutMs", first = first)
                        append(it)
                    }
                    append('}')
                }
                if (watchAdbRepository.state.value.connected) {
                    val cmds = buildList {
                        action.animScale?.let { s ->
                            add("settings put global window_animation_scale $s")
                            add("settings put global transition_animation_scale $s")
                            add("settings put global animator_duration_scale $s")
                        }
                        action.screenTimeoutMs?.let { ms ->
                            add("settings put system screen_off_timeout $ms")
                        }
                    }.joinToString("; ")
                    watchAdbRepository.runCustomShellCommand(cmds, asRoot = true)
                } else {
                    watchHookBridgeRepository.sendCommandOverDataLayer("SET_TWEAKS", args)
                }
            }
            AppUiAction.BackupRootedWatchPartitions -> runWatchAdbTask {
                watchAdbRepository.backupRootedWatchPartitions()
            }

            AppUiAction.ClearEventLogs -> {
                eventLogStore.clear()
                emitMessage("App logs cleared")
            }

            AppUiAction.ClearSyncStats -> {
                syncStatusStore.clearRecords()
                emitMessage("Sync statistics reset")
            }

            is AppUiAction.CopyText -> {
                _effects.tryEmit(AppUiEffect.CopyToClipboard(action.label, action.text))
            }

            is AppUiAction.CheckUpdate -> checkUpdate(manual = action.manual)
            is AppUiAction.SetUpdateChannel -> setUpdateChannel(action.channel)
            is AppUiAction.DownloadUpdate -> downloadUpdate(forceRedownload = action.forceRedownload)
            AppUiAction.CancelUpdateDownload -> cancelUpdateDownload()
            AppUiAction.InstallDownloadedUpdate -> installDownloadedUpdate()
            AppUiAction.DismissUpdateBanner -> _update.update { it.copy(dismissedBanner = true) }
            AppUiAction.DismissFailureDialog -> _failureDialog.value = null
        }
    }

    private fun fixCheckItem(item: CheckItem) {
        when (item) {
            CheckItem.ROOT -> refreshEnvironment()
            CheckItem.MODULE -> runRootAction(
                title = "Open LSPosed",
                successMessage = "Enable the module, check its scopes, then reboot your phone",
            ) { systemGateway.openLsposedManager() }

            CheckItem.PLUGIN -> emitIntent("Unable to open app store") { ctx ->
                systemGateway.openStore(ctx, PackageNames.WEARABLE)
            }

            CheckItem.DND_PLUGIN -> runRootAction(
                title = "Grant Plugin DND Access",
                successMessage = "DND access granted",
            ) { systemGateway.grantDndAccess() }

            CheckItem.DND_APP -> emitIntent("Unable to open DND access settings") { ctx ->
                systemGateway.openDndAccessSettings(ctx)
            }

            CheckItem.BATTERY_PLUGIN -> runRootAction(
                title = "Add to Battery Whitelist",
                successMessage = "Added to battery whitelist",
            ) { systemGateway.applyBatteryWhitelist() }

            CheckItem.BATTERY_APP -> emitIntent("Unable to open battery optimization settings") { ctx ->
                systemGateway.requestIgnoreBatteryOptimizations(ctx)
            }
        }
    }

    private fun updateSyncConfig(transform: (SyncConfig) -> SyncConfig) {
        configRepository.updateConfig(transform)
        RemoteConfigPublisher.pushNow()
        healthSyncScheduler.syncPeriodicSchedule(container.effectiveConfig())
    }

    private fun notifyWatchCameraOobeSync() {
        for (pkg in PackageNames.PLUGIN_PACKAGES) {
            try {
                appContext.sendBroadcast(
                    Intent(MediaBridgeContract.ACTION_CAMERA_STATE_PUSH).apply {
                        setPackage(pkg)
                        putExtra(MediaBridgeContract.EXTRA_COMMAND, MediaBridgeContract.EVT_ENABLE_WATCH_APP)
                        putExtra(MediaBridgeContract.EXTRA_TIMESTAMP, System.currentTimeMillis())
                    },
                )
            } catch (_: Throwable) {
            }
        }
    }

    private fun runWifiSyncNow() {
        if (_wifiSyncing.value) return
        if (!configRepository.currentSyncConfig().wifiConfigSyncEnabled) {
            emitMessage("Please enable \"Wi-Fi Password Sync\" first", isError = true)
            return
        }
        _wifiSyncing.value = true
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                wifiSyncRepository.syncSavedNetworksToWatch(force = true)
            }
            _wifiSyncing.value = false
            emitMessage(result.message, isError = !result.ok)
        }
    }

    private fun selectWatchApk(uri: Uri) {
        if (_stagingWatchApk.value || watchApkRepository.currentStatus().stage == WatchApkPushStage.SENDING) {
            return
        }
        _stagingWatchApk.value = true
        watchApkRepository.clearOutcomeForNewSelection()
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                watchApkRepository.stageApkFromUri(uri)
            }
            _stagingWatchApk.value = false
            when (result) {
                is WatchApkStageResult.Ready -> {
                    _stagedWatchApk.value = result.apk
                    emitMessage("Parsed APK: ${result.apk.labelOrPackage}")
                }
                is WatchApkStageResult.Invalid -> {
                    emitMessage(result.reason, isError = true)
                }
            }
        }
    }

    private fun clearSelectedWatchApk() {
        if (_stagingWatchApk.value) return
        _stagedWatchApk.value = null
        watchApkTimeoutJob?.cancel()
        watchApkTimeoutJob = null
        watchApkRepository.clearOutcomeForNewSelection()
        viewModelScope.launch(Dispatchers.IO) {
            watchApkRepository.clearStagedCache()
        }
    }

    private fun pushSelectedWatchApk() {
        val staged = _stagedWatchApk.value
        if (staged == null) {
            emitMessage("Please select a local .apk file first", isError = true)
            return
        }
        if (_stagingWatchApk.value || watchApkRepository.currentStatus().stage == WatchApkPushStage.SENDING) {
            return
        }
        val mode = watchApkRepository.currentTransferMode()
        watchApkRepository.clearOutcomeForNewSelection()
        viewModelScope.launch {
            if (watchAdbRepository.state.value.connected) {
                val (ok, msg) = withContext(Dispatchers.IO) {
                    watchAdbRepository.installWatchApkFile(
                        apkFile = File(staged.stagedFilePath),
                        label = staged.labelOrPackage,
                    )
                }
                watchApkRepository.recordPluginResult(
                    stage = if (ok) WatchApkPushStage.SENT else WatchApkPushStage.FAILED,
                    success = ok,
                    transport = WatchApkTransport.UNKNOWN,
                    appName = staged.displayName,
                    packageName = staged.packageName,
                    fileName = staged.stagedFileName,
                    detail = msg,
                )
                emitMessage(msg, isError = !ok)
                if (ok) return@launch
            }
            if (watchHookBridgeRepository.state.value.moduleInstalled || watchTelemetryStore.state.value.connectionType.isConnected) {
                val (ok, msg) = withContext(Dispatchers.IO) {
                    val f = File(staged.stagedFilePath)
                    val tid = System.currentTimeMillis().toString()
                    try {
                        watchHookBridgeRepository.streamFileOverChannel(
                            channelPath = "${WatchHookBridgeRepository.PATH_CH_APK}$tid",
                            openInputStream = { f.inputStream() },
                            totalBytes = f.length(),
                            onProgress = { frac, lbl ->
                                watchAdbRepository.setInstallProgress(
                                    frac,
                                    lbl,
                                    com.alfred.wearbridge.data.watchlink.WatchInstallKind.APK,
                                )
                            },
                        )
                    } finally {
                        watchAdbRepository.setInstallProgress(null, "")
                    }
                }
                watchApkRepository.recordPluginResult(
                    stage = if (ok) WatchApkPushStage.SENT else WatchApkPushStage.FAILED,
                    success = ok,
                    transport = WatchApkTransport.BLUETOOTH,
                    appName = staged.displayName,
                    packageName = staged.packageName,
                    fileName = staged.stagedFileName,
                    detail = msg,
                )
                emitMessage(msg, isError = !ok)
                if (ok) return@launch
            }
            val result = withContext(Dispatchers.IO) {
                watchApkRepository.pushStagedApk(staged = staged, mode = mode)
            }
            emitMessage(result.message, isError = !result.ok)
            if (result.ok) {
                scheduleWatchApkTimeout(staged)
            }
        }
    }

    private fun scheduleWatchApkTimeout(staged: StagedWatchApk) {
        watchApkTimeoutJob?.cancel()
        val pushId = watchApkRepository.currentPushId()
        val dispatchedAt = watchApkRepository.currentStatus().lastAtMs
        watchApkTimeoutJob = viewModelScope.launch {
            delay(WATCH_APK_ACK_TIMEOUT_MS)
            val afterAck = watchApkRepository.currentStatus()
            val samePushAfterAck = pushId == null || watchApkRepository.currentPushId() == pushId
            if (afterAck.stage == WatchApkPushStage.SENDING &&
                samePushAfterAck &&
                afterAck.lastAtMs >= dispatchedAt &&
                !watchApkRepository.hasActivePluginClaim(pushId)
            ) {
                val msg = watchApkRepository.buildAckTimeoutMessage(pushId)
                watchApkRepository.recordPluginResult(
                    stage = WatchApkPushStage.FAILED,
                    success = false,
                    transport = afterAck.lastTransport,
                    appName = staged.displayName,
                    packageName = staged.packageName,
                    fileName = staged.stagedFileName,
                    detail = msg,
                    pushId = pushId,
                )
                emitMessage(msg, isError = true)
                return@launch
            }

            delay(WATCH_APK_TIMEOUT_MS - WATCH_APK_ACK_TIMEOUT_MS)
            val current = watchApkRepository.currentStatus()
            val samePush = pushId == null || watchApkRepository.currentPushId() == pushId
            if (current.stage == WatchApkPushStage.SENDING && samePush && current.lastAtMs >= dispatchedAt) {
                val msg = "Timed out waiting for watch plugin transfer confirmation; ensure watch is online and nearby, then retry"
                watchApkRepository.recordPluginResult(
                    stage = WatchApkPushStage.FAILED,
                    success = false,
                    transport = current.lastTransport,
                    appName = staged.displayName,
                    packageName = staged.packageName,
                    fileName = staged.stagedFileName,
                    detail = msg,
                    pushId = pushId,
                )
                emitMessage(msg, isError = true)
            }
        }
    }

    private fun refreshEnvironment() {
        syncUpdateInstallPermissionOnResume()
        if (_environment.value.isChecking) return
        _environment.update { it.copy(isChecking = true) }
        viewModelScope.launch {
            val report = withContext(Dispatchers.IO) {
                container.refreshDeviceCapabilities()
                environmentRepository.collect()
            }
            _environment.value = EnvironmentState(report = report, isChecking = false)
            compatScanOrchestrator.refreshLspScope()
            compatScanOrchestrator.launchStaleSweep(force = false)
            refreshAdaptationState()
            if (report[CheckItem.ROOT] == true) {
                refreshKeepAliveStatus()
            } else {
                keepAliveRefreshJob?.cancel()
                keepAliveRefreshJob = null
                _keepAlive.update { it.copy(isLoading = false, hasChecked = true, targets = emptyList()) }
            }
        }
    }

    private fun refreshAllCompatAndEnvironment() {
        refreshEnvironment()
        runCompatScanAll(force = true)
    }

    private fun observeAdaptationTriggers() {
        viewModelScope.launch {
            combine(
                container.deviceCapabilities,
                container.packageMutationTick,
                compatRepository.state,
                configRepository.syncConfig,
                watchPluginRepository.state,
            ) { _, _, _, _, _ -> Unit }.collect {
                refreshAdaptationState()
            }
        }
        viewModelScope.launch {
            combine(
                _watchPluginUpdate,
                _environment,
            ) { _, _ -> Unit }.collect {
                refreshAdaptationState()
            }
        }
    }

    private fun refreshAdaptationState() {
        adaptationEvalJob?.cancel()
        adaptationEvalJob = viewModelScope.launch {
            val evaluated = withContext(Dispatchers.IO) {
                val caps = container.deviceCapabilities.value
                val watchPlugin = watchPluginRepository.state.value
                val watchUpdate = _watchPluginUpdate.value
                val watchVersion = watchPlugin.appVersion.takeIf { it.isNotBlank() }
                    ?: watchUpdate.installedVersion
                val moduleActive = _environment.value.report[CheckItem.MODULE] == true ||
                    ModuleStatus.isActive()
                compatRepository.evaluateAdaptations(
                    capabilities = caps,
                    watchPluginInstalledVersion = watchVersion,
                    watchPluginConnected = watchPlugin.connected,
                    watchPluginLatestVersion = watchUpdate.latestRelease?.version,
                    activeConfig = configRepository.currentSyncConfig(),
                    moduleActive = moduleActive,
                    watchPluginProtocolVersion = if (watchPlugin.connected) 2 else 0,
                    watchPluginCertVerified = watchPlugin.securityError == null,
                    watchPluginSecurityError = watchPlugin.securityError,
                )
            }
            _adaptationState.value = evaluated
        }
    }

    private fun refreshKeepAliveStatus() {
        keepAliveRefreshJob?.cancel()
        _keepAlive.update { it.copy(isLoading = true) }
        keepAliveRefreshJob = viewModelScope.launch {
            val next = withContext(Dispatchers.IO) { keepAliveRepository.inspectStatus() }
            _keepAlive.value = next
        }
    }

    private fun updateKeepAliveConfig(transform: (KeepAliveConfig) -> KeepAliveConfig) {
        val prev = keepAliveRepository.currentConfig()
        val next = keepAliveRepository.updateConfig(transform)
        keepAliveScheduler.syncSchedule(next)

        when {
            !prev.enabled && next.enabled -> {
                if (_environment.value.report[CheckItem.ROOT] == true) {
                    runKeepAliveApply(trigger = "enable")
                } else {
                    emitMessage("Root keep-alive enabled; will harden automatically once Root is granted")
                }
            }

            prev.enabled && !next.enabled -> {
                emitMessage("Root keep-alive scheduled guard disabled")
            }

            prev.includeExtendedApps != next.includeExtendedApps &&
                _environment.value.report[CheckItem.ROOT] == true -> {
                refreshKeepAliveStatus()
            }
        }
    }

    private fun runKeepAliveApply(trigger: String) {
        if (_busyTask.value != null) return
        val title = "Root Keep-Alive"
        _busyTask.value = title
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                keepAliveRepository.applyKeepAlive(trigger = trigger)
            }
            _busyTask.value = null
            if (result.ok) {
                emitMessage(result.summary)
            } else {
                _failureDialog.value = TaskFailure(title, result.detail)
            }
            if (_environment.value.isChecking) {
                refreshKeepAliveStatus()
            } else {
                refreshEnvironment()
            }
        }
    }

    private fun runKeepAliveRestoreDefaults() {
        if (_busyTask.value != null) return
        val title = "Restore System Defaults"
        _busyTask.value = title
        viewModelScope.launch {
            keepAliveScheduler.cancelAll()
            val result = withContext(Dispatchers.IO) {
                keepAliveRepository.restoreDefaults()
            }
            _busyTask.value = null
            if (result.ok) {
                emitMessage(result.summary)
            } else {
                _failureDialog.value = TaskFailure(title, result.detail)
            }
            if (_environment.value.isChecking) {
                refreshKeepAliveStatus()
            } else {
                refreshEnvironment()
            }
        }
    }

    private fun refreshHealthSummary() {
        if (_healthBridge.value.isLoadingSummary) return
        _healthBridge.update { it.copy(isLoadingSummary = true) }
        viewModelScope.launch {
            val summary = withContext(Dispatchers.IO) { healthBridgeRepository.loadSummary() }
            _healthBridge.value = summary
        }
    }

    private fun runHealthSyncNow() {
        if (_busyTask.value != null) return
        _busyTask.value = "Silent Health Sync..."
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                healthBridgeRepository.runSilentSync(
                    trigger = "manual_silent",
                    skipDump = false,
                )
            }
            _busyTask.value = null
            if (result.ok) {
                emitMessage(result.summary)
            } else {
                _failureDialog.value = TaskFailure("Silent Health Sync", result.detail)
            }
            refreshHealthSummary()
        }
    }

    private fun runHealthDump() {
        if (_busyTask.value != null) return
        val title = "Export Watch Health Data"
        _busyTask.value = title
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { healthBridgeRepository.requestDump(fullDump = true) }
            _busyTask.value = null
            if (result.ok) {
                emitMessage(result.summary)
            } else {
                _failureDialog.value = TaskFailure(title, result.detail)
            }
            refreshHealthSummary()
        }
    }

    private fun runHealthPush() {
        if (_busyTask.value != null) return
        val title = "Write to Mi Fitness"
        _busyTask.value = title
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { healthBridgeRepository.pushToMiHealth() }
            _busyTask.value = null
            if (result.ok) {
                emitMessage(result.summary)
            } else {
                _failureDialog.value = TaskFailure(title, result.detail)
            }
            refreshHealthSummary()
        }
    }

    private fun runRootAction(
        title: String,
        successMessage: String = "$title: Done",
        onSuccess: () -> Unit = {},
        operation: () -> ShellResult,
    ) {
        if (_busyTask.value != null) return
        _busyTask.value = title
        viewModelScope.launch {
            val out = withContext(Dispatchers.IO) { operation() }
            _busyTask.value = null
            if (out.ok) {
                emitMessage(successMessage)
                onSuccess()
            } else {
                _failureDialog.value = TaskFailure(title, out.text.ifBlank { "exit=${out.code}" })
            }
            refreshEnvironment()
        }
    }

    private fun maybeAutoCheckUpdate() {
        if (!updateRepository.shouldAutoCheck()) return
        checkUpdate(manual = false)
    }

    private fun setUpdateChannel(channel: UpdateChannel) {
        if (_update.value.channel == channel) return
        updateRepository.setChannel(channel)
        updateCheckJob?.cancel()
        updateCheckJob = null
        cancelUpdateDownload(silent = true)
        _update.value = UpdateState(
            channel = channel,
            isChecking = false,
            available = null,
            statusMessage = null,
            dismissedBanner = false,
            download = UpdateDownloadState.Idle,
        )
        checkUpdate(manual = true, channel = channel)
        if (_watchPluginUpdate.value.hasChecked) {
            checkWatchPluginUpdate(manual = false, channel = channel)
        }
    }

    private fun checkUpdate(
        manual: Boolean,
        channel: UpdateChannel = _update.value.channel,
    ) {
        if (_update.value.isChecking && updateCheckJob?.isActive == true) return
        _update.update {
            it.copy(
                channel = channel,
                isChecking = true,
                statusMessage = if (manual) "Checking ${channel.label} updates…" else it.statusMessage,
            )
        }
        updateCheckJob = viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { updateRepository.check(channel = channel) }
            // Ignore stale result if the user switched channels while the request was in flight.
            if (_update.value.channel != channel) return@launch
            updateRepository.markChecked()
            when (result) {
                is UpdateCheckResult.Available -> {
                    val info = result.info
                    val currentDownload = _update.value.download
                    val nextDownload = when {
                        currentDownload is UpdateDownloadState.Downloading && currentDownload.tag == info.tag ->
                            currentDownload

                        else -> {
                            if (currentDownload is UpdateDownloadState.Downloading) {
                                cancelUpdateDownload(silent = true)
                            }
                            withContext(Dispatchers.IO) { resolveCachedDownloadState(info) }
                        }
                    }
                    _update.value = UpdateState(
                        channel = channel,
                        isChecking = false,
                        available = info,
                        statusMessage = null,
                        dismissedBanner = false,
                        download = nextDownload,
                    )
                    if (manual) {
                        val badge = if (info.isPrerelease) "Beta " else ""
                        emitMessage("New version available: ${badge}${info.tag}")
                    }
                }

                UpdateCheckResult.UpToDate -> {
                    cancelUpdateDownload(silent = true)
                    _update.update {
                        it.copy(
                            channel = channel,
                            isChecking = false,
                            available = null,
                            statusMessage = "${channel.label} is up to date",
                            download = UpdateDownloadState.Idle,
                        )
                    }
                    if (manual) emitMessage("${channel.label} is up to date (${BuildConfig.VERSION_NAME})")
                }

                is UpdateCheckResult.Failed -> {
                    val statusText = "Check failed: ${result.message}"
                    _update.update {
                        it.copy(
                            channel = channel,
                            isChecking = false,
                            statusMessage = statusText,
                        )
                    }
                    if (manual) emitMessage(statusText, isError = true)
                }
            }
        }
    }

    private fun resolveCachedDownloadState(info: UpdateInfo): UpdateDownloadState {
        val cached = updateDownloader.findCachedApk(info) ?: return UpdateDownloadState.Idle
        return when (updateInstaller.verifyApk(cached)) {
            is ApkVerificationResult.Valid -> UpdateDownloadState.ReadyToInstall(
                tag = info.tag,
                filePath = cached.absolutePath,
                fileSizeBytes = cached.length(),
                needsInstallPermission = !updateInstaller.canRequestPackageInstalls(),
            )

            is ApkVerificationResult.Invalid -> {
                cached.delete()
                UpdateDownloadState.Idle
            }
        }
    }

    private fun downloadUpdate(forceRedownload: Boolean) {
        val info = _update.value.available ?: return
        val currentDownload = _update.value.download
        if (!forceRedownload &&
            currentDownload is UpdateDownloadState.Downloading &&
            currentDownload.tag == info.tag &&
            updateDownloadJob?.isActive == true
        ) {
            return
        }

        cancelUpdateDownload(silent = true)
        pendingInstallAfterPermission = false

        val cancelFlag = AtomicBoolean(false)
        updateDownloadCancelFlag = cancelFlag
        _update.update {
            it.copy(
                download = UpdateDownloadState.Downloading(
                    tag = info.tag,
                    downloadedBytes = 0L,
                    totalBytes = info.apkSizeBytes ?: -1L,
                    bytesPerSecond = 0L,
                ),
            )
        }

        updateDownloadJob = viewModelScope.launch {
            if (forceRedownload) {
                withContext(Dispatchers.IO) { updateDownloader.clearApkForTag(info.tag) }
            } else {
                val cachedState = withContext(Dispatchers.IO) { resolveCachedDownloadState(info) }
                if (cachedState is UpdateDownloadState.ReadyToInstall) {
                    if (_update.value.available?.tag == info.tag) {
                        _update.update { it.copy(download = cachedState) }
                        launchInstallOrRequestPermission(File(cachedState.filePath), info.tag)
                    }
                    return@launch
                }
            }

            val result = withContext(Dispatchers.IO) {
                updateDownloader.download(
                    info = info,
                    isCancelled = { cancelFlag.get() || !isActive },
                    onProgress = { downloaded, total, bytesPerSecond ->
                        if (!cancelFlag.get()) {
                            _update.update { state ->
                                if (state.available?.tag != info.tag) return@update state
                                state.copy(
                                    download = UpdateDownloadState.Downloading(
                                        tag = info.tag,
                                        downloadedBytes = downloaded,
                                        totalBytes = total,
                                        bytesPerSecond = bytesPerSecond,
                                    ),
                                )
                            }
                        }
                    },
                )
            }

            if (_update.value.available?.tag != info.tag) return@launch

            when (result) {
                is UpdateDownloadResult.Success -> {
                    val verification = withContext(Dispatchers.IO) {
                        updateInstaller.verifyApk(result.file)
                    }
                    when (verification) {
                        is ApkVerificationResult.Valid -> {
                            val canInstall = updateInstaller.canRequestPackageInstalls()
                            _update.update {
                                it.copy(
                                    download = UpdateDownloadState.ReadyToInstall(
                                        tag = info.tag,
                                        filePath = result.file.absolutePath,
                                        fileSizeBytes = result.fileSizeBytes,
                                        needsInstallPermission = !canInstall,
                                    ),
                                )
                            }
                            launchInstallOrRequestPermission(result.file, info.tag)
                        }

                        is ApkVerificationResult.Invalid -> {
                            withContext(Dispatchers.IO) { result.file.delete() }
                            _update.update {
                                it.copy(download = UpdateDownloadState.Failed(info.tag, verification.reason))
                            }
                            emitMessage(verification.reason, isError = true)
                        }
                    }
                }

                UpdateDownloadResult.Cancelled -> {
                    _update.update { state ->
                        if (state.download is UpdateDownloadState.Downloading) {
                            state.copy(download = UpdateDownloadState.Idle)
                        } else {
                            state
                        }
                    }
                }

                is UpdateDownloadResult.Failed -> {
                    _update.update {
                        it.copy(download = UpdateDownloadState.Failed(info.tag, result.message))
                    }
                    emitMessage("Download failed: ${result.message}", isError = true)
                }
            }
        }
    }

    private fun cancelUpdateDownload(silent: Boolean = false) {
        updateDownloadCancelFlag.set(true)
        updateDownloadJob?.cancel()
        updateDownloadJob = null
        pendingInstallAfterPermission = false
        val wasDownloading = _update.value.download is UpdateDownloadState.Downloading
        if (wasDownloading) {
            _update.update { it.copy(download = UpdateDownloadState.Idle) }
            if (!silent) emitMessage("Update download cancelled")
        }
    }

    private fun installDownloadedUpdate() {
        val ready = _update.value.download as? UpdateDownloadState.ReadyToInstall ?: return
        val file = File(ready.filePath)
        if (!file.isFile) {
            _update.update {
                it.copy(download = UpdateDownloadState.Failed(ready.tag, "Package was cleaned up, please redownload"))
            }
            emitMessage("Package not found, please redownload", isError = true)
            return
        }
        launchInstallOrRequestPermission(file, ready.tag)
    }

    private fun launchInstallOrRequestPermission(file: File, tag: String) {
        if (!updateInstaller.canRequestPackageInstalls()) {
            pendingInstallAfterPermission = true
            _update.update { state ->
                val cur = state.download
                if (cur is UpdateDownloadState.ReadyToInstall && cur.tag == tag) {
                    state.copy(download = cur.copy(needsInstallPermission = true))
                } else {
                    state
                }
            }
            emitMessage("Allow WearBridge to install unknown apps, then return to install")
            emitIntent("Unable to open \"Install unknown apps\" settings") { ctx ->
                updateInstaller.openUnknownSourcesSettings(ctx)
            }
            return
        }
        pendingInstallAfterPermission = false
        _update.update { state ->
            val cur = state.download
            if (cur is UpdateDownloadState.ReadyToInstall && cur.tag == tag && cur.needsInstallPermission) {
                state.copy(download = cur.copy(needsInstallPermission = false))
            } else {
                state
            }
        }
        emitIntent("Unable to launch system installer") { ctx ->
            updateInstaller.launchInstaller(ctx, file)
        }
    }

    private fun syncUpdateInstallPermissionOnResume() {
        val ready = _update.value.download as? UpdateDownloadState.ReadyToInstall ?: return
        val canInstall = updateInstaller.canRequestPackageInstalls()
        if (ready.needsInstallPermission != !canInstall) {
            _update.update { state ->
                val cur = state.download
                if (cur is UpdateDownloadState.ReadyToInstall && cur.tag == ready.tag) {
                    state.copy(download = cur.copy(needsInstallPermission = !canInstall))
                } else {
                    state
                }
            }
        }
        if (pendingInstallAfterPermission) {
            pendingInstallAfterPermission = false
            if (canInstall) {
                val file = File(ready.filePath)
                if (file.isFile) {
                    emitIntent("Unable to launch system installer") { ctx ->
                        updateInstaller.launchInstaller(ctx, file)
                    }
                }
            }
        }
    }

    private fun runCompatScanAll(force: Boolean) {
        viewModelScope.launch {
            val outcomes = withContext(Dispatchers.IO) {
                compatScanOrchestrator.refreshLspScope()
                compatScanOrchestrator.scanStalePackages(force = force)
            }
            val scanned = outcomes.values.count { it is PackageScanOutcome.Scanned }
            val upToDate = outcomes.values.count { it is PackageScanOutcome.UpToDate }
            val failed = outcomes.values.count { it is PackageScanOutcome.Failed }
            val msg = when {
                failed > 0 -> "Compatibility scan done: $scanned updated, $upToDate cached, $failed failed"
                scanned > 0 -> "Compatibility scan done: scanned $scanned target app(s)"
                upToDate > 0 -> "All $upToDate installed app(s) are up to date"
                else -> "No installed target scope apps detected"
            }
            emitMessage(msg, isError = failed > 0)
        }
    }

    private fun runCompatScanPackage(packageName: String, force: Boolean) {
        val label = TargetPackageLabels.displayName(packageName)
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                compatScanOrchestrator.scanPackage(packageName, force = force)
            }
            when (outcome) {
                is PackageScanOutcome.Scanned -> emitMessage("Rescanned $label")
                is PackageScanOutcome.UpToDate -> emitMessage("$label cache is already up to date")
                PackageScanOutcome.NotInstalled -> emitMessage("$label is not installed", isError = true)
                is PackageScanOutcome.Failed -> emitMessage("Failed to scan $label: ${outcome.error}", isError = true)
            }
        }
    }

    private fun resetUnitCircuitBreaker(packageName: String, unitId: String) {
        viewModelScope.launch {
            val nextGen = withContext(Dispatchers.IO) {
                compatRepository.resetCircuitBreaker(packageName, unitId)
            }
            emitMessage("Reset circuit breaker for $unitId (gen #$nextGen); restart target app to take effect")
        }
    }

    private fun setUnitOverride(packageName: String, unitId: String, override: UnitOverride?) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                compatRepository.setUnitOverride(packageName, unitId, override)
            }
            val desc = when (override) {
                UnitOverride.FORCE_DISABLE -> "Force-disabled $unitId"
                UnitOverride.FORCE_ENABLE -> "Enabled safe probe override for $unitId"
                null -> "Restored auto compatibility policy for $unitId"
            }
            emitMessage("$desc; restart target app to take effect")
        }
    }

    private fun requestLspScope(packageName: String) {
        val label = TargetPackageLabels.displayName(packageName)
        val service = RemoteConfigPublisher.currentService()
        if (service == null) {
            emitMessage("LSPosed service not bound; open LSPosed Manager and check $label manually", isError = true)
            return
        }
        try {
            service.requestScope(
                listOf(packageName),
                object : XposedService.OnScopeEventListener {
                    override fun onScopeRequestApproved(approved: List<String>) {
                        viewModelScope.launch(Dispatchers.IO) {
                            compatScanOrchestrator.refreshLspScope()
                        }
                        emitMessage("Added $label to LSPosed scope; restart target app to apply")
                    }

                    override fun onScopeRequestFailed(message: String) {
                        val detail = message.takeIf { it.isNotBlank() }?.let { ": $it" }.orEmpty()
                        emitMessage("Scope request for $label denied$detail", isError = true)
                    }
                },
            )
        } catch (t: Throwable) {
            emitMessage("Unable to request scope: ${t.message ?: t.javaClass.simpleName}", isError = true)
        }
    }

    private fun restartTargetPackage(packageName: String) {
        val label = TargetPackageLabels.displayName(packageName)
        runRootAction(
            title = "Restart $label",
            successMessage = "Stopped $label; hooks will reload on next launch",
        ) { systemGateway.stopPackage(packageName) }
    }

    private fun buildDiagnosticEnv(): CompatDiagnosticEnv = CompatDiagnosticEnv(
        moduleVersionName = BuildConfig.VERSION_NAME,
        moduleVersionCode = BuildConfig.VERSION_CODE,
        xposedApiVersion = ModuleStatus.apiVersion(),
        androidSdkInt = Build.VERSION.SDK_INT,
        deviceModel = "${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE})",
        specRevision = WearBridgeHookCatalog.specRevision,
        romProfile = container.deviceCapabilities.value.profile,
    )

    private fun exportCompatDiagnostics(packageName: String?) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val bundle = DiagnosticDumpBuilder.build(
                        env = buildDiagnosticEnv(),
                        state = compatRepository.state.value,
                        manifests = compatRepository.allManifests(),
                        filterPackageName = packageName,
                        adaptationState = _adaptationState.value,
                    )
                    val file = DiagnosticDumpBuilder.writeToCache(appContext.cacheDir, bundle)
                    val uri = FileProvider.getUriForFile(
                        appContext,
                        "${BuildConfig.APPLICATION_ID}.fileprovider",
                        file,
                    )
                    uri to bundle.fileName
                }
            }
            result.onSuccess { (uri, fileName) ->
                _effects.tryEmit(
                    AppUiEffect.ShareFile(
                        uri = uri,
                        mimeType = "application/json",
                        title = "Export Diagnostics ($fileName)",
                    ),
                )
            }.onFailure { err ->
                emitMessage("Failed to export diagnostics: ${err.message ?: err.javaClass.simpleName}", isError = true)
            }
        }
    }

    private fun copyCompatDiagnosticsSummary(packageName: String?) {
        viewModelScope.launch {
            val bundle = withContext(Dispatchers.IO) {
                DiagnosticDumpBuilder.build(
                    env = buildDiagnosticEnv(),
                    state = compatRepository.state.value,
                    manifests = compatRepository.allManifests(),
                    filterPackageName = packageName,
                    adaptationState = _adaptationState.value,
                )
            }
            val label = packageName?.let { "${TargetPackageLabels.displayName(it)} Diagnostics Summary" } ?: "Compatibility Diagnostics Summary"
            _effects.tryEmit(AppUiEffect.CopyToClipboard(label = label, text = bundle.markdownSummary))
        }
    }

    private fun observeWatchPluginVersion() {
        viewModelScope.launch {
            watchPluginRepository.state.collect { pluginState ->
                val reported = VersionComparator.normalizeVersion(pluginState.appVersion)
                if (reported.isEmpty()) return@collect
                watchPluginUpdateRepository.recordLiveWatchVersion(reported)
                _watchPluginUpdate.update { current ->
                    val latest = current.latestRelease
                    val hasUpdate = latest == null || VersionComparator.isNewer(latest.version, reported)
                    val statusMessage = if (latest != null) {
                        formatWatchPluginUpdateStatus(
                            latest = latest,
                            installedVersion = reported,
                            hasUpdate = hasUpdate,
                        )
                    } else {
                        current.statusMessage
                    }
                    current.copy(
                        installedVersion = reported,
                        versionSource = WatchPluginVersionSource.LIVE_WATCH,
                        hasUpdate = latest != null && hasUpdate,
                        statusMessage = statusMessage,
                    )
                }
            }
        }
    }

    private fun observeWatchPluginPushStatus() {
        viewModelScope.launch {
            watchApkRepository.status.collect { status ->
                val activePush = activeWatchPluginPush ?: return@collect
                if (status.lastAtMs > 0L && status.lastAtMs < activePush.startedAtMs) {
                    return@collect
                }
                when (status.stage) {
                    WatchApkPushStage.SENDING -> {
                        _watchPluginUpdate.update { current ->
                            current.copy(
                                installPhase = WatchPluginInstallPhase.Pushing(
                                    tag = activePush.tag,
                                    transport = status.lastTransport,
                                    detail = status.lastMessage.ifBlank { "Pushing watch plugin ${activePush.tag} to watch…" },
                                ),
                            )
                        }
                    }

                    WatchApkPushStage.SENT -> {
                        if (status.lastSuccess == true) {
                            activeWatchPluginPush = null
                            watchPluginUpdateRepository.recordPushedVersion(activePush.version)
                            val known = watchPluginUpdateRepository.knownVersion()
                            val detail = status.lastMessage.ifBlank {
                                "Watch plugin ${activePush.tag} pushed to watch; tap \"Install\" on your watch to confirm"
                            }
                            _watchPluginUpdate.update { current ->
                                val latest = current.latestRelease
                                val hasUpdate = latest != null && (
                                    known.version == null ||
                                        VersionComparator.isNewer(latest.version, known.version)
                                    )
                                current.copy(
                                    installedVersion = known.version,
                                    versionSource = known.source,
                                    hasUpdate = hasUpdate,
                                    statusMessage = if (latest != null) {
                                        formatWatchPluginUpdateStatus(
                                            latest = latest,
                                            installedVersion = known.version,
                                            hasUpdate = hasUpdate,
                                        )
                                    } else {
                                        current.statusMessage
                                    },
                                    installPhase = WatchPluginInstallPhase.Pushed(
                                        tag = activePush.tag,
                                        detail = detail,
                                        pushedAtMs = status.lastAtMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                                    ),
                                )
                            }
                            emitMessage(detail)
                        }
                    }

                    WatchApkPushStage.FAILED -> {
                        activeWatchPluginPush = null
                        val reason = status.lastMessage.ifBlank { "Failed to push watch plugin to watch" }
                        _watchPluginUpdate.update { current ->
                            current.copy(
                                installPhase = WatchPluginInstallPhase.Failed(
                                    tag = activePush.tag,
                                    message = reason,
                                    canRetryPushOnly = true,
                                ),
                            )
                        }
                    }

                    WatchApkPushStage.IDLE -> {
                        activeWatchPluginPush = null
                        _watchPluginUpdate.update { current ->
                            if (current.installPhase is WatchPluginInstallPhase.Pushing) {
                                current.copy(installPhase = WatchPluginInstallPhase.Idle)
                            } else {
                                current
                            }
                        }
                    }

                    WatchApkPushStage.STAGING -> Unit
                }
            }
        }
    }

    private fun checkWatchPluginUpdate(
        manual: Boolean,
        channel: UpdateChannel = _update.value.channel,
    ) {
        if (_watchPluginUpdate.value.isChecking && watchPluginCheckJob?.isActive == true) return
        _watchPluginUpdate.update {
            it.copy(
                isChecking = true,
                statusMessage = if (manual) "Checking watch plugin updates…" else it.statusMessage,
            )
        }
        watchPluginCheckJob = viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                watchPluginUpdateRepository.check(channel = channel)
            }
            watchPluginUpdateRepository.markChecked()
            when (result) {
                is WatchPluginUpdateCheckResult.Resolved -> {
                    val latest = result.latest
                    val currentPhase = _watchPluginUpdate.value.installPhase
                    val nextPhase = when {
                        currentPhase is WatchPluginInstallPhase.Downloading && currentPhase.tag == latest.tag ->
                            currentPhase

                        currentPhase is WatchPluginInstallPhase.Pushing && currentPhase.tag == latest.tag ->
                            currentPhase

                        currentPhase is WatchPluginInstallPhase.Pushed && currentPhase.tag == latest.tag ->
                            currentPhase

                        else -> withContext(Dispatchers.IO) {
                            resolveCachedWatchPluginPhase(latest)
                        }
                    }
                    val statusText = formatWatchPluginUpdateStatus(
                        latest = latest,
                        installedVersion = result.installedVersion,
                        hasUpdate = result.hasUpdate,
                    )
                    _watchPluginUpdate.update {
                        it.copy(
                            isChecking = false,
                            hasChecked = true,
                            installedVersion = result.installedVersion,
                            versionSource = result.versionSource,
                            latestRelease = latest,
                            hasUpdate = result.hasUpdate,
                            usedPrereleaseFallback = result.usedPrereleaseFallback,
                            statusMessage = statusText,
                            installPhase = nextPhase,
                        )
                    }
                    if (manual) emitMessage(statusText)
                }

                WatchPluginUpdateCheckResult.NoReleaseFound -> {
                    val msg = "No releases found in watch plugin repository"
                    _watchPluginUpdate.update {
                        it.copy(
                            isChecking = false,
                            hasChecked = true,
                            latestRelease = null,
                            hasUpdate = false,
                            usedPrereleaseFallback = false,
                            statusMessage = msg,
                        )
                    }
                    if (manual) emitMessage(msg)
                }

                is WatchPluginUpdateCheckResult.Failed -> {
                    val msg = "Watch plugin check failed: ${result.message}"
                    _watchPluginUpdate.update {
                        it.copy(
                            isChecking = false,
                            hasChecked = true,
                            statusMessage = msg,
                        )
                    }
                    if (manual) emitMessage(msg, isError = true)
                }
            }
        }
    }

    private fun resolveCachedWatchPluginPhase(info: UpdateInfo): WatchPluginInstallPhase {
        val cached = watchPluginUpdateDownloader.findCachedApk(info) ?: return WatchPluginInstallPhase.Idle
        return when (WatchPluginUpdateRepository.verifyDownloadedApk(cached, info)) {
            WatchPluginApkVerification.Valid -> WatchPluginInstallPhase.ReadyToPush(
                tag = info.tag,
                filePath = cached.absolutePath,
                fileSizeBytes = cached.length(),
            )

            is WatchPluginApkVerification.Invalid -> {
                cached.delete()
                WatchPluginInstallPhase.Idle
            }
        }
    }

    private fun installWatchPluginUpdate(forceRedownload: Boolean) {
        if (watchApkRepository.currentStatus().stage == WatchApkPushStage.SENDING) {
            emitMessage("An APK is currently being pushed to the watch; please wait", isError = true)
            return
        }
        val currentPhase = _watchPluginUpdate.value.installPhase
        if (!forceRedownload &&
            (currentPhase is WatchPluginInstallPhase.Downloading ||
                currentPhase is WatchPluginInstallPhase.Verifying ||
                currentPhase is WatchPluginInstallPhase.Pushing) &&
            watchPluginInstallJob?.isActive == true
        ) {
            return
        }

        cancelWatchPluginDownload(silent = true)
        val cancelFlag = AtomicBoolean(false)
        watchPluginDownloadCancelFlag = cancelFlag

        watchPluginInstallJob = viewModelScope.launch {
            val info = _watchPluginUpdate.value.latestRelease ?: run {
                _watchPluginUpdate.update {
                    it.copy(isChecking = true, statusMessage = "Fetching latest watch plugin version…")
                }
                val checked = withContext(Dispatchers.IO) {
                    watchPluginUpdateRepository.check(channel = _update.value.channel)
                }
                watchPluginUpdateRepository.markChecked()
                when (checked) {
                    is WatchPluginUpdateCheckResult.Resolved -> {
                        val statusText = formatWatchPluginUpdateStatus(
                            latest = checked.latest,
                            installedVersion = checked.installedVersion,
                            hasUpdate = checked.hasUpdate,
                        )
                        _watchPluginUpdate.update {
                            it.copy(
                                isChecking = false,
                                hasChecked = true,
                                installedVersion = checked.installedVersion,
                                versionSource = checked.versionSource,
                                latestRelease = checked.latest,
                                hasUpdate = checked.hasUpdate,
                                usedPrereleaseFallback = checked.usedPrereleaseFallback,
                                statusMessage = statusText,
                            )
                        }
                        checked.latest
                    }

                    WatchPluginUpdateCheckResult.NoReleaseFound,
                    is WatchPluginUpdateCheckResult.Failed -> {
                        val cachedFallback = if (forceRedownload) {
                            null
                        } else {
                            withContext(Dispatchers.IO) {
                                watchPluginUpdateDownloader.findLatestCachedApk()?.let { file ->
                                    val tag = file.name
                                        .removePrefix("${UpdateDownloader.WATCH_PLUGIN_FILE_PREFIX}-")
                                        .removeSuffix(".apk")
                                    val fallbackInfo = UpdateInfo(
                                        tag = tag,
                                        version = tag.removePrefix("v"),
                                        releaseUrl = PackageNames.WATCH_PLUGIN_REPO_URL,
                                        notes = "Using cached local WatchLink APK",
                                        publishedAt = "",
                                        isPrerelease = tag.contains("-"),
                                        apkFileName = file.name,
                                    )
                                    val valid = WatchPluginUpdateRepository.verifyDownloadedApk(file, fallbackInfo)
                                    if (valid is WatchPluginApkVerification.Valid) file to fallbackInfo else null
                                }
                            }
                        }
                        if (cachedFallback != null) {
                            _watchPluginUpdate.update { it.copy(isChecking = false, hasChecked = true) }
                            stageAndPushWatchPlugin(cachedFallback.first, cachedFallback.second)
                            return@launch
                        }
                        val msg = when (checked) {
                            WatchPluginUpdateCheckResult.NoReleaseFound ->
                                "No installable release found in watch plugin repository"
                            is WatchPluginUpdateCheckResult.Failed ->
                                "Failed to fetch watch plugin version: ${checked.message}"
                            else -> "Watch plugin release check failed"
                        }
                        _watchPluginUpdate.update {
                            it.copy(isChecking = false, hasChecked = true, statusMessage = msg)
                        }
                        emitMessage(msg, isError = true)
                        return@launch
                    }
                }
            }

            if (forceRedownload) {
                withContext(Dispatchers.IO) { watchPluginUpdateDownloader.clearApkForTag(info.tag) }
            } else {
                val cached = withContext(Dispatchers.IO) {
                    watchPluginUpdateDownloader.findCachedApk(info)?.takeIf { file ->
                        WatchPluginUpdateRepository.verifyDownloadedApk(file, info) is WatchPluginApkVerification.Valid
                    }
                }
                if (cached != null) {
                    stageAndPushWatchPlugin(cached, info)
                    return@launch
                }
            }

            _watchPluginUpdate.update {
                it.copy(
                    installPhase = WatchPluginInstallPhase.Downloading(
                        tag = info.tag,
                        downloadedBytes = 0L,
                        totalBytes = info.apkSizeBytes ?: -1L,
                        bytesPerSecond = 0L,
                    ),
                )
            }

            val downloadResult = withContext(Dispatchers.IO) {
                watchPluginUpdateDownloader.download(
                    info = info,
                    isCancelled = { cancelFlag.get() || !isActive },
                    onProgress = { downloaded, total, bytesPerSecond ->
                        if (!cancelFlag.get()) {
                            _watchPluginUpdate.update { state ->
                                state.copy(
                                    installPhase = WatchPluginInstallPhase.Downloading(
                                        tag = info.tag,
                                        downloadedBytes = downloaded,
                                        totalBytes = total,
                                        bytesPerSecond = bytesPerSecond,
                                    ),
                                )
                            }
                        }
                    },
                )
            }

            when (downloadResult) {
                is UpdateDownloadResult.Success -> {
                    _watchPluginUpdate.update {
                        it.copy(installPhase = WatchPluginInstallPhase.Verifying(info.tag))
                    }
                    val verification = withContext(Dispatchers.IO) {
                        WatchPluginUpdateRepository.verifyDownloadedApk(downloadResult.file, info)
                    }
                    when (verification) {
                        WatchPluginApkVerification.Valid -> {
                            stageAndPushWatchPlugin(downloadResult.file, info)
                        }

                        is WatchPluginApkVerification.Invalid -> {
                            withContext(Dispatchers.IO) { downloadResult.file.delete() }
                            _watchPluginUpdate.update {
                                it.copy(
                                    installPhase = WatchPluginInstallPhase.Failed(
                                        tag = info.tag,
                                        message = verification.reason,
                                    ),
                                )
                            }
                            emitMessage(verification.reason, isError = true)
                        }
                    }
                }

                UpdateDownloadResult.Cancelled -> {
                    _watchPluginUpdate.update { state ->
                        if (state.installPhase is WatchPluginInstallPhase.Downloading) {
                            state.copy(installPhase = WatchPluginInstallPhase.Idle)
                        } else {
                            state
                        }
                    }
                }

                is UpdateDownloadResult.Failed -> {
                    _watchPluginUpdate.update {
                        it.copy(
                            installPhase = WatchPluginInstallPhase.Failed(
                                tag = info.tag,
                                message = downloadResult.message,
                            ),
                        )
                    }
                    emitMessage("Watch plugin download failed: ${downloadResult.message}", isError = true)
                }
            }
        }
    }

    private suspend fun stageAndPushWatchPlugin(apkFile: File, info: UpdateInfo) {
        // Prefer silent Watch Root / ADB installation when Wireless ADB is connected or reachable.
        val adbOnline = withContext(Dispatchers.IO) {
            watchAdbRepository.state.value.connected || watchAdbRepository.refreshStatus().connected
        }
        if (adbOnline) {
            _watchPluginUpdate.update {
                it.copy(
                    installPhase = WatchPluginInstallPhase.Pushing(
                        tag = info.tag,
                        transport = WatchApkTransport.WIFI_DIRECT,
                        detail = "Installing ${info.tag} on watch via ${if (watchAdbRepository.state.value.watchRootActive) "Watch Root" else "ADB"}…",
                    ),
                )
            }
            val (ok, summary) = withContext(Dispatchers.IO) {
                watchAdbRepository.installWatchLinkPlugin(apkFile)
            }
            if (ok) {
                watchPluginUpdateRepository.recordPushedVersion(info.version)
                val known = watchPluginUpdateRepository.knownVersion()
                _watchPluginUpdate.update { current ->
                    val latest = current.latestRelease
                    val hasUpdate = latest != null && (
                        known.version == null ||
                            VersionComparator.isNewer(latest.version, known.version)
                        )
                    current.copy(
                        installedVersion = known.version,
                        versionSource = known.source,
                        hasUpdate = hasUpdate,
                        installPhase = WatchPluginInstallPhase.Pushed(
                            tag = info.tag,
                            detail = summary,
                            pushedAtMs = System.currentTimeMillis(),
                        ),
                    )
                }
                watchPluginRepository.refreshConnection()
                emitMessage(summary)
                return
            }
        }

        // Fallback over Bluetooth/Wi-Fi Direct: ensure phone root whitelists/wakes the watch plugin first.
        withContext(Dispatchers.IO) {
            runCatching { systemGateway.applyBatteryWhitelist() }
        }

        val preferredName = info.apkFileName?.takeIf { it.isNotBlank() }
            ?: UpdateDownloader.apkFileNameForTag(
                tag = info.tag,
                filePrefix = UpdateDownloader.WATCH_PLUGIN_FILE_PREFIX,
            )
        val stageResult = withContext(Dispatchers.IO) {
            watchApkRepository.stageApkFromFile(apkFile, preferredFileName = preferredName)
        }
        val staged = when (stageResult) {
            is WatchApkStageResult.Ready -> stageResult.apk
            is WatchApkStageResult.Invalid -> {
                _watchPluginUpdate.update {
                    it.copy(
                        installPhase = WatchPluginInstallPhase.Failed(
                            tag = info.tag,
                            message = stageResult.reason,
                        ),
                    )
                }
                emitMessage(stageResult.reason, isError = true)
                return
            }
        }

        if (staged.packageName != PackageNames.MODULE) {
            val reason = "Watch plugin package ID mismatch (${staged.packageName})"
            withContext(Dispatchers.IO) { apkFile.delete() }
            _watchPluginUpdate.update {
                it.copy(
                    installPhase = WatchPluginInstallPhase.Failed(
                        tag = info.tag,
                        message = reason,
                    ),
                )
            }
            emitMessage(reason, isError = true)
            return
        }

        val mode = watchApkRepository.currentTransferMode()
        val pushStartedAt = System.currentTimeMillis()
        activeWatchPluginPush = ActiveWatchPluginPush(
            tag = info.tag,
            version = info.version,
            startedAtMs = pushStartedAt,
        )
        _watchPluginUpdate.update {
            it.copy(
                installPhase = WatchPluginInstallPhase.Pushing(
                    tag = info.tag,
                    transport = if (mode.preferWifiDirect) {
                        WatchApkTransport.WIFI_DIRECT
                    } else {
                        WatchApkTransport.BLUETOOTH
                    },
                    detail = "Sending ${info.tag} to watch plugin…",
                ),
            )
        }

        val pushResult = withContext(Dispatchers.IO) {
            watchApkRepository.pushStagedApk(staged = staged, mode = mode)
        }
        emitMessage(pushResult.message, isError = !pushResult.ok)
        if (pushResult.ok) {
            scheduleWatchApkTimeout(staged)
        } else {
            activeWatchPluginPush = null
            _watchPluginUpdate.update {
                it.copy(
                    installPhase = WatchPluginInstallPhase.Failed(
                        tag = info.tag,
                        message = pushResult.message,
                        canRetryPushOnly = true,
                    ),
                )
            }
        }
    }

    private fun cancelWatchPluginDownload(silent: Boolean = false) {
        watchPluginDownloadCancelFlag.set(true)
        watchPluginInstallJob?.cancel()
        watchPluginInstallJob = null
        val wasDownloading = _watchPluginUpdate.value.installPhase is WatchPluginInstallPhase.Downloading
        if (wasDownloading) {
            _watchPluginUpdate.update { it.copy(installPhase = WatchPluginInstallPhase.Idle) }
            if (!silent) emitMessage("Watch plugin download cancelled")
        }
    }

    private fun runAutomatedWatchTransferBackup() {
        if (_busyTask.value != null) return
        viewModelScope.launch {
            _busyTask.value = "Backup Watch Pairing (Root)"
            var watchAirplaneTriggered = false
            if (watchPluginRepository.state.value.connected) {
                val err = watchPluginRepository.sendCommand(
                    WatchPluginCommand.MODE_CONTROL,
                    buildJsonArgs("action" to "airplane", "value" to "on"),
                )
                if (err == null) {
                    watchAirplaneTriggered = true
                    delay(1_200L)
                }
            }
            if (!watchAirplaneTriggered && watchAdbRepository.state.value.connected) {
                watchAirplaneTriggered = withContext(Dispatchers.IO) {
                    watchAdbRepository.setWatchAirplaneMode(true)
                }
            }
            val result = withContext(Dispatchers.IO) { systemGateway.backupWatchTransferState() }
            _busyTask.value = null
            if (result.ok) {
                val suffix = if (watchAirplaneTriggered) {
                    " (watch switched to Airplane Mode automatically)"
                } else {
                    " (tip: keep watch in Airplane Mode until restore completes on the new ROM)"
                }
                emitMessage("Saved bluedroid, BT, Wearable & GMS Wear state$suffix")
            } else {
                _failureDialog.value = TaskFailure(
                    title = "Backup Watch Pairing (Root)",
                    output = result.text.ifBlank { "Exit code ${result.code}" },
                )
            }
        }
    }

    private fun runAutomatedWatchTransferRestore() {
        if (_busyTask.value != null) return
        viewModelScope.launch {
            _busyTask.value = "Restore Watch Pairing (Root)"
            val result = withContext(Dispatchers.IO) { systemGateway.restoreWatchTransferState() }
            _busyTask.value = null
            if (!result.ok) {
                _failureDialog.value = TaskFailure(
                    title = "Restore Watch Pairing (Root)",
                    output = result.text.ifBlank { "Exit code ${result.code}" },
                )
                return@launch
            }
            var airplaneCleared = false
            if (watchAdbRepository.state.value.connected) {
                airplaneCleared = withContext(Dispatchers.IO) {
                    watchAdbRepository.setWatchAirplaneMode(false)
                }
            }
            if (!airplaneCleared && watchPluginRepository.state.value.connected) {
                val err = watchPluginRepository.sendCommand(
                    WatchPluginCommand.MODE_CONTROL,
                    buildJsonArgs("action" to "airplane", "value" to "off"),
                )
                airplaneCleared = err == null
            }
            val suffix = if (airplaneCleared) {
                " (Watch Airplane Mode turned OFF automatically)"
            } else {
                " (turn OFF Watch Airplane Mode now if needed)"
            }
            emitMessage("Restored bluedroid, BT, Wearable & GMS Wear state$suffix")
            emitIntent("Galaxy Wearable is not installed") { ctx -> systemGateway.openWearable(ctx) }
        }
    }

    private fun refreshWatchAdb() {
        viewModelScope.launch {
            val state = withContext(Dispatchers.IO) { watchAdbRepository.refreshStatus() }
            if (state.connected) {
                maybeAutoInstallWatchPlugins(state)
            }
        }
    }

    private fun connectWatchAdb(endpoint: String, pairEndpoint: String, pairCode: String) {
        viewModelScope.launch {
            val (ok, msg) = withContext(Dispatchers.IO) {
                watchAdbRepository.pairAndConnect(endpoint, pairEndpoint, pairCode)
            }
            emitMessage(msg, isError = !ok)
            if (ok) {
                maybeAutoInstallWatchPlugins(watchAdbRepository.state.value)
            }
        }
    }

    /**
     * When Watch ADB + Watch Root (`su`) are connected and WatchLink/WatchHook are missing on
     * the watch, auto-installs and launches them silently once per session.
     */
    private suspend fun maybeAutoInstallWatchPlugins(adbState: WatchAdbState) {
        if (autoInstallWatchPluginsAttempted || !adbState.connected) return
        autoInstallWatchPluginsAttempted = true
        withContext(Dispatchers.IO) {
            if (adbState.watchRootActive &&
                (!watchAdbRepository.isWatchPackageInstalled(PackageNames.MODULE) || watchAdbRepository.isWatchHookUpdateNeeded())
            ) {
                watchAdbRepository.pushAndEnableWatchHookModule(watchHookBridgeRepository.state.value.toConfigJson())
            }
        }
    }

    private fun runWatchDebloatPreset(presetId: String, restore: Boolean, preferAdb: Boolean) {
        val preset = WatchDebloatCatalog.PRESETS.firstOrNull { it.id == presetId } ?: return
        val adbConnected = watchAdbRepository.state.value.connected
        val watchLinkConnected = watchPluginRepository.state.value.connected

        if ((preferAdb || !watchLinkConnected) && adbConnected) {
            viewModelScope.launch {
                val (ok, msg) = withContext(Dispatchers.IO) {
                    watchAdbRepository.runDebloatPreset(preset, restore)
                }
                emitMessage(msg, isError = !ok)
            }
            return
        }

        if (!watchLinkConnected) {
            emitMessage("Connect WatchLink or Wireless ADB first to execute preset on watch", isError = true)
            return
        }

        watchBatchJob?.cancel()
        watchBatchJob = viewModelScope.launch {
            val actionName = if (restore) "enable" else "disable"
            var okCount = 0
            for (pkg in preset.packages) {
                if (!isActive) break
                val err = watchPluginRepository.sendCommand(
                    WatchPluginCommand.PACKAGE_MANAGE,
                    buildJsonArgs("action" to actionName, "pkg" to pkg.packageName),
                )
                if (err != null) {
                    emitMessage("Batch stopped at ${pkg.label}: $err", isError = true)
                    return@launch
                }
                val finished = watchPluginRepository.state.first { !it.executing }
                if (finished.lastResult?.ok == true) {
                    okCount++
                }
                delay(150L)
            }
            emitMessage("${if (restore) "Restored" else "Froze"} $okCount/${preset.packages.size} packages in ${preset.title}")
        }
    }

    private fun setupWatchGoogleWallet() {
        if (watchAdbRepository.state.value.connected) {
            viewModelScope.launch {
                val (ok, msg) = withContext(Dispatchers.IO) { watchAdbRepository.setupGoogleWalletOnWatch() }
                emitMessage(msg, isError = !ok)
            }
            return
        }
        if (watchPluginRepository.state.value.connected) {
            watchBatchJob?.cancel()
            watchBatchJob = viewModelScope.launch {
                val err1 = watchPluginRepository.sendCommand(
                    WatchPluginCommand.PACKAGE_MANAGE,
                    buildJsonArgs("action" to "enable", "pkg" to PackageNames.GOOGLE_WALLET),
                )
                if (err1 != null) {
                    emitMessage(err1, isError = true)
                    return@launch
                }
                watchPluginRepository.state.first { !it.executing }
                val err2 = watchPluginRepository.sendCommand(
                    WatchPluginCommand.DIAGNOSTICS,
                    buildJsonArgs(
                        "action" to "grant_perm",
                        "pkg" to PackageNames.GOOGLE_WALLET,
                        "perm" to "android.permission.NFC",
                    ),
                )
                if (err2 != null) {
                    emitMessage(err2, isError = true)
                } else {
                    emitMessage("Enabled & granted Google Wallet permissions via WatchLink")
                }
            }
            return
        }
        if (watchHookBridgeRepository.state.value.moduleInstalled || watchTelemetryStore.state.value.connectionType.isConnected) {
            runWatchAdbTask {
                watchHookBridgeRepository.sendCommandOverDataLayer(
                    "TOOLKIT_CMD",
                    buildJsonArgs(
                        "command" to WatchPluginCommand.PACKAGE_MANAGE.wire,
                        "args" to buildJsonArgs("action" to "enable", "pkg" to PackageNames.GOOGLE_WALLET),
                    ),
                )
            }
            return
        }
        emitMessage("Connect WatchLink, WatchHook BT, or Wireless ADB first", isError = true)
    }

    private fun setupWatchDevAndHealthPlatform() {
        if (watchAdbRepository.state.value.connected) {
            viewModelScope.launch {
                val (ok, msg) = withContext(Dispatchers.IO) {
                    watchAdbRepository.setupHealthPlatformAndWatch4Dev()
                }
                emitMessage(msg, isError = !ok)
            }
            return
        }
        if (watchPluginRepository.state.value.connected) {
            watchBatchJob?.cancel()
            watchBatchJob = viewModelScope.launch {
                val cmds = listOf(
                    WatchPluginCommand.SYSTEM_TWEAKS to buildJsonArgs("action" to "adb", "enabled" to true),
                    WatchPluginCommand.DIAGNOSTICS to buildJsonArgs(
                        "action" to "grant_perm",
                        "pkg" to "com.gw4root.adbkeeper",
                        "perm" to "android.permission.WRITE_SECURE_SETTINGS",
                    ),
                    WatchPluginCommand.SHM_TOOLKIT to buildJsonArgs("action" to "unlock_all"),
                )
                for ((cmd, args) in cmds) {
                    val err = watchPluginRepository.sendCommand(cmd, args)
                    if (err != null) {
                        emitMessage(err, isError = true)
                        return@launch
                    }
                    watchPluginRepository.state.first { !it.executing }
                    delay(150L)
                }
                emitMessage("Enabled Wireless ADB, granted ADB Keeper, & unlocked SHM via WatchLink")
            }
            return
        }
        if (watchHookBridgeRepository.state.value.moduleInstalled || watchTelemetryStore.state.value.connectionType.isConnected) {
            runWatchAdbTask {
                watchHookBridgeRepository.sendCommandOverDataLayer(
                    "TOOLKIT_CMD",
                    buildJsonArgs(
                        "command" to WatchPluginCommand.SHM_TOOLKIT.wire,
                        "args" to buildJsonArgs("action" to "unlock_all"),
                    ),
                )
            }
            return
        }
        emitMessage("Connect WatchLink, WatchHook BT, or Wireless ADB first", isError = true)
    }

    private fun toggleStockWatchShm(disableForLibreWrist: Boolean) {
        if (watchAdbRepository.state.value.connected) {
            viewModelScope.launch {
                val (ok, msg) = withContext(Dispatchers.IO) {
                    watchAdbRepository.toggleStockWatchShm(disableForLibreWrist)
                }
                emitMessage(msg, isError = !ok)
            }
            return
        }
        if (watchPluginRepository.state.value.connected) {
            val err = watchPluginRepository.sendCommand(
                WatchPluginCommand.PACKAGE_MANAGE,
                buildJsonArgs(
                    "action" to if (disableForLibreWrist) "disable" else "enable",
                    "pkg" to PackageNames.SHM,
                ),
            )
            if (err != null) emitMessage(err, isError = true)
            return
        }
        if (watchHookBridgeRepository.state.value.moduleInstalled || watchTelemetryStore.state.value.connectionType.isConnected) {
            runWatchAdbTask {
                watchHookBridgeRepository.sendCommandOverDataLayer(
                    "TOOLKIT_CMD",
                    buildJsonArgs(
                        "command" to WatchPluginCommand.PACKAGE_MANAGE.wire,
                        "args" to buildJsonArgs(
                            "action" to if (disableForLibreWrist) "disable" else "enable",
                            "pkg" to PackageNames.SHM,
                        ),
                    ),
                )
            }
            return
        }
        emitMessage("Connect WatchLink, WatchHook BT, or Wireless ADB first", isError = true)
    }

    /** When WearBridge opens, ask WatchHook over BT to enable Wireless ADB and connect via endpoint/mDNS. */
    private fun bootstrapWatchHookAndMdns() {
        viewModelScope.launch(Dispatchers.IO) {
            val hookCfg = watchHookBridgeRepository.state.value
            val statusState = watchAdbRepository.refreshStatus()
            if (statusState.connected) {
                maybeAutoInstallWatchPlugins(statusState)
                return@launch
            }
            if (hookCfg.adbWifiEnabled) {
                watchHookBridgeRepository.sendCommandOverDataLayer(
                    "ENABLE_ADB_WIFI",
                    buildJsonArgs("enabled" to true, "persist" to true),
                )
                // Also send RUN_SHELL wake fallback for older WatchHook builds lacking ENABLE_ADB_WIFI.
                val wakeCmd = "cmd wifi set-wifi-enabled enabled 2>/dev/null || svc wifi enable 2>/dev/null || true; " +
                    "settings put global development_settings_enabled 1 2>/dev/null || true; " +
                    "settings put global adb_enabled 1 2>/dev/null || true; " +
                    "settings put global adb_allowed_connection_time 0 2>/dev/null || true; " +
                    "settings put global adb_wifi_enabled 1; sleep 0.6; " +
                    "echo WLAN_IP=\$(ip -o -4 addr show wlan0 2>/dev/null | awk '{print \$4}' | cut -d/ -f1 | head -n 1); " +
                    "echo ADB_PORTS=\$( (ss -tlnp 2>/dev/null || netstat -tlnp 2>/dev/null) | awk '/adbd/{print \$4}' | tr '\n' ' ')"
                watchHookBridgeRepository.sendCommandOverDataLayer(
                    "RUN_SHELL",
                    buildJsonArgs("command" to wakeCmd),
                )
            } else {
                watchHookBridgeRepository.sendCommandOverDataLayer(
                    "GET_STATUS",
                    buildJsonArgs("ensureAdbWifi" to false),
                )
            }
        }
    }

    private fun runWatchAdbCommand(command: String, asRoot: Boolean) {
        viewModelScope.launch {
            val (ok, msg) = withContext(Dispatchers.IO) {
                watchAdbRepository.runCustomShellCommand(command, asRoot)
            }
            emitMessage(msg.lines().lastOrNull().orEmpty().ifBlank { "Done" }, isError = !ok)
        }
    }

    private fun refreshWatchHookStatus() {
        runWatchAdbTask {
            val dlRes = watchHookBridgeRepository.sendCommandOverDataLayer("GET_STATUS")
            if (watchAdbRepository.state.value.connected) {
                val (ok, snap, msg) = watchAdbRepository.queryWatchPaymentApps()
                if (ok && snap != null) {
                    watchHookBridgeRepository.applyAdbStatus(
                        defaultPayComp = snap.defaultComponent,
                        walletHolders = snap.walletHolders,
                        nfcOn = snap.nfcOn,
                        hceServices = snap.hceServices,
                        statusText = msg,
                    )
                }
                ok to msg
            } else {
                dlRes
            }
        }
    }

    private fun syncWatchHookConfig(updated: WatchHookBridgeState, restartTargets: Boolean) {
        runWatchAdbTask {
            val json = updated.toConfigJson(restartTargets = restartTargets)
            if (watchAdbRepository.state.value.connected) {
                val adbRes = watchAdbRepository.syncWatchHookConfigViaAdb(json, restartTargets = restartTargets)
                // Also fire Data Layer sync opportunistically so WatchHook prefs stay in sync.
                watchHookBridgeRepository.sendCommandOverDataLayer("SYNC_CONFIG", json)
                adbRes
            } else {
                watchHookBridgeRepository.sendCommandOverDataLayer("SYNC_CONFIG", json)
            }
        }
    }

    private fun runWatchAdbTask(block: () -> Pair<Boolean, String>) {
        viewModelScope.launch {
            val (ok, msg) = withContext(Dispatchers.IO) { block() }
            val summary = msg.lines().lastOrNull { it.isNotBlank() }.orEmpty().ifBlank { "Done" }
            emitMessage(summary, isError = !ok)
        }
    }

    private fun buildJsonArgs(vararg pairs: Pair<String, Any>): String = buildString(128) {
        append('{')
        pairs.forEachIndexed { idx, (key, value) ->
            PureJson.appendKey(this, key, first = idx == 0)
            when (value) {
                is Boolean -> append(value)
                is Number -> append(value)
                else -> PureJson.appendString(this, value.toString())
            }
        }
        append('}')
    }

    private fun formatWatchPluginUpdateStatus(
        latest: UpdateInfo,
        installedVersion: String?,
        hasUpdate: Boolean,
    ): String = when {
        installedVersion == null -> {
            val badge = if (latest.isPrerelease) "Beta " else ""
            "Latest ${badge}${latest.tag}; ready to download and install on watch"
        }

        hasUpdate -> {
            val badge = if (latest.isPrerelease) "Beta " else ""
            "Watch plugin update available: ${badge}${latest.tag} (current v$installedVersion)"
        }

        else -> "Watch plugin is up to date (v$installedVersion)"
    }

    private fun emitMessage(message: String, isError: Boolean = false) {
        _effects.tryEmit(AppUiEffect.ShowMessage(message = message, isError = isError))
    }

    private fun emitIntent(fallbackMessage: String, launcher: (Context) -> Boolean) {
        _effects.tryEmit(AppUiEffect.LaunchIntent(action = launcher, fallbackMessage = fallbackMessage))
    }

    private fun launchSettingsPreferRoot(
        hasRootRoute: Boolean,
        fallbackMessage: String,
        rootLauncher: () -> Boolean,
        intentLauncher: (Context) -> Boolean,
    ) {
        val rootGranted = _environment.value.report[CheckItem.ROOT] == true
        if (rootGranted && hasRootRoute) {
            if (settingsLaunchJob?.isActive == true) return
            settingsLaunchJob = viewModelScope.launch(Dispatchers.IO) {
                val opened = try {
                    rootLauncher()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    false
                }
                if (!opened && isActive) {
                    emitIntent(fallbackMessage, intentLauncher)
                }
            }
        } else {
            emitIntent(fallbackMessage, intentLauncher)
        }
    }

    private fun WifiSyncStatus.toUiState(isSyncing: Boolean): WifiSyncUiState = WifiSyncUiState(
        isSyncing = isSyncing,
        lastResultText = lastMessage.takeIf { it.isNotBlank() },
        lastSyncedCount = lastNetworkCount,
        lastSyncedAt = lastSyncAtMs,
        lastSuccess = lastSuccess,
    )

    private fun WatchApkPushStatus.toUiState(
        transferMode: WatchApkTransferMode,
        stagedApk: StagedWatchApk?,
        isStaging: Boolean,
    ): WatchApkInstallUiState = WatchApkInstallUiState(
        transferMode = transferMode,
        stagedApk = stagedApk,
        isStaging = isStaging,
        stage = stage,
        lastResultText = lastMessage.takeIf { it.isNotBlank() },
        lastTransport = lastTransport,
        lastAtMs = lastAtMs,
        lastSuccess = lastSuccess,
    )

    companion object {
        private const val WATCH_APK_ACK_TIMEOUT_MS = 10_000L
        private const val WATCH_APK_TIMEOUT_MS = 120_000L
    }
}
