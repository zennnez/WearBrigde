package com.alfred.wearbridge.data.apk

import android.content.SharedPreferences
import com.alfred.wearbridge.core.apk.StagedWatchApk
import com.alfred.wearbridge.core.apk.WatchApkPushStage
import com.alfred.wearbridge.core.apk.WatchApkTransferMode
import com.alfred.wearbridge.core.apk.WatchApkTransport
import com.alfred.wearbridge.core.contract.PackageNames
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchApkRepositoryTest {

    private val sampleApk = StagedWatchApk(
        displayName = "Watch Demo",
        packageName = "com.example.watchdemo",
        versionName = "1.0.0",
        versionCode = 10L,
        sizeBytes = 123_456L,
        stagedFileName = "watch_demo.apk",
        stagedFilePath = "/cache/watch_apks/watch_demo.apk",
    )

    @Test
    fun pushFailsCleanlyWhenNoWatchPluginInstalled() {
        val prefs = FakePrefs()
        val repo = WatchApkRepository(
            prefsOverride = prefs,
            installedPluginFinder = { emptyList() },
            broadcastSender = { _, _, _ -> true },
            nowMs = { 10_000L },
        )

        val result = repo.pushStagedApk(sampleApk, WatchApkTransferMode.AUTO)
        assertFalse(result.ok)
        assertEquals(WatchApkPushStage.FAILED, repo.currentStatus().stage)
        assertEquals(false, repo.currentStatus().lastSuccess)
        assertEquals("com.example.watchdemo", repo.currentStatus().lastPackageName)
    }

    @Test
    fun pushDispatchesToInstalledPluginsAndHandlesPluginCallbacks() {
        val prefs = FakePrefs()
        val dispatched = mutableListOf<Triple<String, StagedWatchApk, WatchApkTransferMode>>()
        val primaryPlugin = PackageNames.PLUGIN_PACKAGES.first()
        val installed = listOf(primaryPlugin)
        val repo = WatchApkRepository(
            prefsOverride = prefs,
            installedPluginFinder = { installed },
            broadcastSender = { pkg, apk, mode ->
                dispatched.add(Triple(pkg, apk, mode))
                true
            },
            nowMs = { 20_000L },
        )

        repo.setTransferMode(WatchApkTransferMode.BLUETOOTH_ONLY)
        assertEquals(WatchApkTransferMode.BLUETOOTH_ONLY, repo.currentTransferMode())

        val result = repo.pushStagedApk(sampleApk)
        assertTrue(result.ok)
        assertEquals(1, dispatched.size)
        assertEquals(primaryPlugin, dispatched.first().first)
        assertEquals(WatchApkTransferMode.BLUETOOTH_ONLY, dispatched.first().third)
        assertEquals(WatchApkPushStage.SENDING, repo.currentStatus().stage)
        assertEquals(WatchApkTransport.BLUETOOTH, repo.currentStatus().lastTransport)
        assertNull(repo.currentStatus().lastSuccess)

        // Plugin reports progress
        repo.recordPluginResult(
            stage = WatchApkPushStage.SENDING,
            success = null,
            transport = WatchApkTransport.BLUETOOTH,
            appName = null,
            packageName = null,
            fileName = null,
            detail = "Sending over Bluetooth channel…",
            timeMs = 21_000L,
        )
        assertEquals("Watch Demo", repo.currentStatus().lastAppName)
        assertEquals("Sending over Bluetooth channel…", repo.currentStatus().lastMessage)

        // Plugin reports completion
        repo.recordPluginResult(
            stage = WatchApkPushStage.SENT,
            success = true,
            transport = WatchApkTransport.BLUETOOTH,
            appName = "Watch Demo",
            packageName = "com.example.watchdemo",
            fileName = "watch_demo.apk",
            detail = "Pushed to watch. Tap \"Install\" on the watch screen.",
            timeMs = 25_000L,
        )
        val done = repo.currentStatus()
        assertEquals(WatchApkPushStage.SENT, done.stage)
        assertEquals(true, done.lastSuccess)
        assertEquals(25_000L, done.lastAtMs)
        assertEquals("Pushed to watch. Tap \"Install\" on the watch screen.", done.lastMessage)
    }

    @Test
    fun coldRestartResetsInFlightSendingStageToIdleAndPreservesMode() {
        val prefs = FakePrefs()
        val primaryPlugin = PackageNames.PLUGIN_PACKAGES.first()
        val repo1 = WatchApkRepository(
            prefsOverride = prefs,
            installedPluginFinder = { listOf(primaryPlugin) },
            broadcastSender = { _, _, _ -> true },
            nowMs = { 30_000L },
        )
        repo1.setTransferMode(WatchApkTransferMode.BLUETOOTH_ONLY)
        repo1.pushStagedApk(sampleApk, WatchApkTransferMode.BLUETOOTH_ONLY)
        assertEquals(WatchApkPushStage.SENDING, repo1.currentStatus().stage)

        // Simulate process restart with same SharedPreferences.
        val repo2 = WatchApkRepository(
            prefsOverride = prefs,
            installedPluginFinder = { listOf(primaryPlugin) },
            broadcastSender = { _, _, _ -> true },
            nowMs = { 40_000L },
        )
        assertEquals(WatchApkPushStage.IDLE, repo2.currentStatus().stage)
        assertEquals(WatchApkTransferMode.BLUETOOTH_ONLY, repo2.currentTransferMode())
        assertEquals("Watch Demo", repo2.currentStatus().lastAppName)
    }

    @Test
    fun multiPluginDeferredFailureDoesNotClobberConnectedPluginTransfer() {
        val prefs = FakePrefs()
        val unitePlugin = PackageNames.PLUGIN
        val waterPlugin = PackageNames.WATER_PLUGIN
        val repo = WatchApkRepository(
            prefsOverride = prefs,
            installedPluginFinder = { listOf(unitePlugin, waterPlugin) },
            broadcastSender = { _, _, _ -> true },
            nowMs = { 50_000L },
        )

        val result = repo.pushStagedApk(sampleApk, WatchApkTransferMode.AUTO)
        assertTrue(result.ok)
        val pushId = repo.currentPushId()
        assertFalse(repo.hasActivePluginClaim(pushId))

        // Disconnected waterplugin replies FAILED first — must be deferred, not fail the push.
        val waterApplied = repo.recordPluginResult(
            stage = WatchApkPushStage.FAILED,
            success = false,
            transport = WatchApkTransport.UNKNOWN,
            appName = sampleApk.displayName,
            packageName = sampleApk.packageName,
            fileName = sampleApk.stagedFileName,
            detail = "No connected watch detected. Make sure your watch is connected in Galaxy Wearable.",
            timeMs = 50_100L,
            sourcePlugin = waterPlugin,
            pushId = pushId,
        )
        assertFalse(waterApplied)
        assertEquals(WatchApkPushStage.SENDING, repo.currentStatus().stage)
        assertNull(repo.currentStatus().lastSuccess)
        assertFalse(repo.hasActivePluginClaim(pushId))

        // Connected watchuniteplugin claims SENDING and completes SENT.
        val uniteSending = repo.recordPluginResult(
            stage = WatchApkPushStage.SENDING,
            success = null,
            transport = WatchApkTransport.WIFI_DIRECT,
            appName = sampleApk.displayName,
            packageName = sampleApk.packageName,
            fileName = sampleApk.stagedFileName,
            detail = "Pushing \"Watch Demo\"…",
            timeMs = 50_200L,
            sourcePlugin = unitePlugin,
            pushId = pushId,
        )
        assertTrue(uniteSending)
        assertTrue(repo.hasActivePluginClaim(pushId))

        val uniteSent = repo.recordPluginResult(
            stage = WatchApkPushStage.SENT,
            success = true,
            transport = WatchApkTransport.WIFI_DIRECT,
            appName = sampleApk.displayName,
            packageName = sampleApk.packageName,
            fileName = sampleApk.stagedFileName,
            detail = "\"Watch Demo\" pushed to watch",
            timeMs = 55_000L,
            sourcePlugin = unitePlugin,
            pushId = pushId,
        )
        assertTrue(uniteSent)
        assertEquals(WatchApkPushStage.SENT, repo.currentStatus().stage)
        assertEquals(true, repo.currentStatus().lastSuccess)
    }

    @Test
    fun multiPluginLateFailureFromIdleSiblingIgnoredAfterClaim() {
        val prefs = FakePrefs()
        val unitePlugin = PackageNames.PLUGIN
        val waterPlugin = PackageNames.WATER_PLUGIN
        val repo = WatchApkRepository(
            prefsOverride = prefs,
            installedPluginFinder = { listOf(unitePlugin, waterPlugin) },
            broadcastSender = { _, _, _ -> true },
            nowMs = { 60_000L },
        )

        repo.pushStagedApk(sampleApk, WatchApkTransferMode.AUTO)
        val pushId = repo.currentPushId()

        assertTrue(
            repo.recordPluginResult(
                stage = WatchApkPushStage.SENDING,
                success = null,
                transport = WatchApkTransport.BLUETOOTH,
                appName = sampleApk.displayName,
                packageName = sampleApk.packageName,
                fileName = sampleApk.stagedFileName,
                detail = "Transferring over Bluetooth channel…",
                timeMs = 60_100L,
                sourcePlugin = unitePlugin,
                pushId = pushId,
            ),
        )
        assertTrue(repo.hasActivePluginClaim(pushId))

        // Late FAILED from waterplugin must be ignored.
        assertFalse(
            repo.recordPluginResult(
                stage = WatchApkPushStage.FAILED,
                success = false,
                transport = WatchApkTransport.UNKNOWN,
                appName = sampleApk.displayName,
                packageName = sampleApk.packageName,
                fileName = sampleApk.stagedFileName,
                detail = "No connected watch detected. Make sure your watch is connected in Galaxy Wearable.",
                timeMs = 60_200L,
                sourcePlugin = waterPlugin,
                pushId = pushId,
            ),
        )
        assertEquals(WatchApkPushStage.SENDING, repo.currentStatus().stage)

        // Real failure from the claiming plugin itself must fail immediately.
        assertTrue(
            repo.recordPluginResult(
                stage = WatchApkPushStage.FAILED,
                success = false,
                transport = WatchApkTransport.BLUETOOTH,
                appName = sampleApk.displayName,
                packageName = sampleApk.packageName,
                fileName = sampleApk.stagedFileName,
                detail = "Bluetooth push for \"Watch Demo\" failed: connection timed out",
                timeMs = 65_000L,
                sourcePlugin = unitePlugin,
                pushId = pushId,
            ),
        )
        assertEquals(WatchApkPushStage.FAILED, repo.currentStatus().stage)
        assertEquals(false, repo.currentStatus().lastSuccess)
        assertEquals("Bluetooth push for \"Watch Demo\" failed: connection timed out", repo.currentStatus().lastMessage)
    }

    @Test
    fun multiPluginFailsImmediatelyOnceAllDispatchedPluginsFailAndPrefersSpecificError() {
        val prefs = FakePrefs()
        val unitePlugin = PackageNames.PLUGIN
        val waterPlugin = PackageNames.WATER_PLUGIN
        val repo = WatchApkRepository(
            prefsOverride = prefs,
            installedPluginFinder = { listOf(unitePlugin, waterPlugin) },
            broadcastSender = { _, _, _ -> true },
            nowMs = { 70_000L },
        )

        repo.pushStagedApk(sampleApk, WatchApkTransferMode.AUTO)
        val pushId = repo.currentPushId()

        assertFalse(
            repo.recordPluginResult(
                stage = WatchApkPushStage.FAILED,
                success = false,
                transport = WatchApkTransport.UNKNOWN,
                appName = sampleApk.displayName,
                packageName = sampleApk.packageName,
                fileName = sampleApk.stagedFileName,
                detail = "No connected watch detected. Make sure your watch is connected in Galaxy Wearable.",
                timeMs = 70_100L,
                sourcePlugin = waterPlugin,
                pushId = pushId,
            ),
        )
        assertEquals(WatchApkPushStage.SENDING, repo.currentStatus().stage)

        assertTrue(
            repo.recordPluginResult(
                stage = WatchApkPushStage.FAILED,
                success = false,
                transport = WatchApkTransport.UNKNOWN,
                appName = sampleApk.displayName,
                packageName = sampleApk.packageName,
                fileName = sampleApk.stagedFileName,
                detail = "Watch plugin companion service is not initialized yet. Open Galaxy Wearable once and try again.",
                timeMs = 70_200L,
                sourcePlugin = unitePlugin,
                pushId = pushId,
            ),
        )
        assertEquals(WatchApkPushStage.FAILED, repo.currentStatus().stage)
        assertEquals(false, repo.currentStatus().lastSuccess)
        assertEquals(
            "Watch plugin companion service is not initialized yet. Open Galaxy Wearable once and try again.",
            repo.currentStatus().lastMessage,
        )
    }

    @Test
    fun ackTimeoutMessageIdentifiesUnresponsivePluginAndStalePushIdIgnored() {
        val prefs = FakePrefs()
        val unitePlugin = PackageNames.PLUGIN
        val waterPlugin = PackageNames.WATER_PLUGIN
        val repo = WatchApkRepository(
            prefsOverride = prefs,
            installedPluginFinder = { listOf(unitePlugin, waterPlugin) },
            broadcastSender = { _, _, _ -> true },
            nowMs = { 80_000L },
        )

        repo.pushStagedApk(sampleApk, WatchApkTransferMode.AUTO)
        val firstPushId = repo.currentPushId()

        // Only waterplugin replies; watchuniteplugin is silent (e.g., not restarted after module update).
        assertFalse(
            repo.recordPluginResult(
                stage = WatchApkPushStage.FAILED,
                success = false,
                transport = WatchApkTransport.UNKNOWN,
                appName = sampleApk.displayName,
                packageName = sampleApk.packageName,
                fileName = sampleApk.stagedFileName,
                detail = "No connected watch detected. Make sure your watch is connected in Galaxy Wearable.",
                timeMs = 80_100L,
                sourcePlugin = waterPlugin,
                pushId = firstPushId,
            ),
        )

        val ackMsg = repo.buildAckTimeoutMessage(firstPushId)
        assertTrue(ackMsg.contains("watchuniteplugin"))
        assertTrue(ackMsg.contains("waterplugin"))

        // Start a second push; callbacks tagged with the first pushId must be ignored.
        repo.pushStagedApk(sampleApk, WatchApkTransferMode.AUTO)
        val secondPushId = repo.currentPushId()
        assertFalse(firstPushId == secondPushId)
        assertFalse(
            repo.recordPluginResult(
                stage = WatchApkPushStage.FAILED,
                success = false,
                transport = WatchApkTransport.UNKNOWN,
                appName = sampleApk.displayName,
                packageName = sampleApk.packageName,
                fileName = sampleApk.stagedFileName,
                detail = "Stale callback",
                timeMs = 81_000L,
                sourcePlugin = unitePlugin,
                pushId = firstPushId,
            ),
        )
        assertEquals(WatchApkPushStage.SENDING, repo.currentStatus().stage)
    }

    @Test
    fun ackTimeoutLeadsWithSpecificConnectedPluginFailureOverUnresponsiveSibling() {
        val prefs = FakePrefs()
        val watch7Plugin = PackageNames.PLUGIN_WATCH7
        val waterPlugin = PackageNames.WATER_PLUGIN
        val repo = WatchApkRepository(
            prefsOverride = prefs,
            installedPluginFinder = { listOf(watch7Plugin, waterPlugin) },
            broadcastSender = { _, _, _ -> true },
            nowMs = { 90_000L },
        )

        repo.pushStagedApk(sampleApk, WatchApkTransferMode.AUTO)
        val pushId = repo.currentPushId()

        assertFalse(
            repo.recordPluginResult(
                stage = WatchApkPushStage.FAILED,
                success = false,
                transport = WatchApkTransport.UNKNOWN,
                appName = sampleApk.displayName,
                packageName = sampleApk.packageName,
                fileName = sampleApk.stagedFileName,
                detail = "Watch plugin could not read or stage the APK. Please select the APK file again.",
                timeMs = 90_100L,
                sourcePlugin = watch7Plugin,
                pushId = pushId,
            ),
        )

        val ackMsg = repo.buildAckTimeoutMessage(pushId)
        assertTrue(
            "Expected concrete watch7plugin error first, got: $ackMsg",
            ackMsg.startsWith("watch7plugin: Watch plugin could not read or stage the APK"),
        )
        assertTrue(ackMsg.contains("waterplugin"))
    }

    @Test
    fun ackTimeoutFollowsTargetPluginPriorityWhenMultiplePluginsReportSpecificFailures() {
        val prefs = FakePrefs()
        val unitePlugin = PackageNames.PLUGIN
        val watch7Plugin = PackageNames.PLUGIN_WATCH7
        val waterPlugin = PackageNames.WATER_PLUGIN
        val repo = WatchApkRepository(
            prefsOverride = prefs,
            installedPluginFinder = { listOf(unitePlugin, watch7Plugin, waterPlugin) },
            broadcastSender = { _, _, _ -> true },
            nowMs = { 95_000L },
        )

        repo.pushStagedApk(sampleApk, WatchApkTransferMode.AUTO)
        val pushId = repo.currentPushId()

        // Lower-priority plugin replies first with a specific error, then higher-priority plugin replies.
        assertFalse(
            repo.recordPluginResult(
                stage = WatchApkPushStage.FAILED,
                success = false,
                transport = WatchApkTransport.UNKNOWN,
                appName = sampleApk.displayName,
                packageName = sampleApk.packageName,
                fileName = sampleApk.stagedFileName,
                detail = "Current watch plugin does not support the native APK push interface",
                timeMs = 95_100L,
                sourcePlugin = watch7Plugin,
                pushId = pushId,
            ),
        )
        assertFalse(
            repo.recordPluginResult(
                stage = WatchApkPushStage.FAILED,
                success = false,
                transport = WatchApkTransport.UNKNOWN,
                appName = sampleApk.displayName,
                packageName = sampleApk.packageName,
                fileName = sampleApk.stagedFileName,
                detail = "Watch plugin could not read or stage the APK. Please select the APK file again.",
                timeMs = 95_200L,
                sourcePlugin = unitePlugin,
                pushId = pushId,
            ),
        )

        val ackMsg = repo.buildAckTimeoutMessage(pushId)
        assertTrue(
            "Expected higher-priority watchuniteplugin error first, got: $ackMsg",
            ackMsg.startsWith("watchuniteplugin: Watch plugin could not read or stage the APK"),
        )
        assertTrue(ackMsg.contains("waterplugin"))
    }

    private class FakePrefs : SharedPreferences {
        private val map = mutableMapOf<String, Any?>()
        override fun getAll(): Map<String, *> = map.toMap()
        override fun getString(key: String, defValue: String?) = map[key] as? String ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String, defValues: Set<String>?) = map[key] as? Set<String> ?: defValues
        override fun getInt(key: String, defValue: Int) = map[key] as? Int ?: defValue
        override fun getLong(key: String, defValue: Long) = map[key] as? Long ?: defValue
        override fun getFloat(key: String, defValue: Float) = map[key] as? Float ?: defValue
        override fun getBoolean(key: String, defValue: Boolean) = map[key] as? Boolean ?: defValue
        override fun contains(key: String) = key in map
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = mutableMapOf<String, Any?>()
            private var clear = false
            override fun putString(key: String, value: String?) = apply { pending[key] = value }
            override fun putStringSet(key: String, values: Set<String>?) = apply { pending[key] = values }
            override fun putInt(key: String, value: Int) = apply { pending[key] = value }
            override fun putLong(key: String, value: Long) = apply { pending[key] = value }
            override fun putFloat(key: String, value: Float) = apply { pending[key] = value }
            override fun putBoolean(key: String, value: Boolean) = apply { pending[key] = value }
            override fun remove(key: String) = apply { pending[key] = null }
            override fun clear() = apply { clear = true }
            override fun commit(): Boolean {
                apply()
                return true
            }
            override fun apply() {
                if (clear) map.clear()
                pending.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v }
                pending.clear()
            }
        }
    }
}
