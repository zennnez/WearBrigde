package com.alfred.wearbridge.data.watchlink

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchHookBridgeStateTest {

    @Test
    fun toConfigJson_serializesAndNormalizesCscAndRestartFlag() {
        val state = WatchHookBridgeState(
            unlockCameraController = true,
            spoofLockedBootloader = false,
            unlockWatchShm = true,
            spoofManufacturerSamsung = true,
            cscSpoofCode = " koo ",
            remapPayButtonPkg = " com.google.android.apps.walletnfcrel ",
            defaultPaymentComponent = "com.google.android.apps.walletnfcrel/.Service",
        )
        val json = state.toConfigJson(restartTargets = true)
        assertTrue(json.contains("\"unlockCameraController\":true"))
        assertTrue(json.contains("\"spoofLockedBootloader\":false"))
        assertTrue(json.contains("\"cscSpoofCode\":\"KOO\""))
        assertTrue(json.contains("\"remapPayButtonPkg\":\"com.google.android.apps.walletnfcrel\""))
        assertTrue(json.contains("\"restartTargets\":true"))

        val noRestart = state.toConfigJson(restartTargets = false)
        assertFalse(noRestart.contains("\"restartTargets\""))
    }
}
