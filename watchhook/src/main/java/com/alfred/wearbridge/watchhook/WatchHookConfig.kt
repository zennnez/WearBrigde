package com.alfred.wearbridge.watchhook

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Shared configuration and signed Wear OS Data Layer helpers for WearBridge WatchHook.
 *
 * Config is persisted to [SYSTEM_CONFIG_PATH] (`chmod 0644`) so hooked watch system/app
 * processes (`sysui`, `cameracontroller`, `shealthmonitor`, etc.) can read it synchronously
 * without cross-app SharedPreferences SELinux blocks.
 */
data class WatchHookConfig(
    val unlockCameraController: Boolean = true,
    val spoofLockedBootloader: Boolean = true,
    val unlockWatchShm: Boolean = true,
    val spoofManufacturerSamsung: Boolean = true,
    val adbWifiEnabled: Boolean = true,
    val cscSpoofCode: String = "",
    val remapPayButtonPkg: String = "",
    val defaultPaymentComponent: String = "",
) {
    fun toJsonString(): String = JSONObject().apply {
        put("unlockCameraController", unlockCameraController)
        put("spoofLockedBootloader", spoofLockedBootloader)
        put("unlockWatchShm", unlockWatchShm)
        put("spoofManufacturerSamsung", spoofManufacturerSamsung)
        put("adbWifiEnabled", adbWifiEnabled)
        put("cscSpoofCode", cscSpoofCode.trim().uppercase())
        put("remapPayButtonPkg", remapPayButtonPkg.trim())
        put("defaultPaymentComponent", defaultPaymentComponent.trim())
    }.toString()

    companion object {
        const val SYSTEM_CONFIG_PATH = "/data/system/wearbridge_watchhook.json"
        const val TMP_CONFIG_PATH = "/data/local/tmp/wearbridge_watchhook.json"
        const val PREFS_NAME = "wearbridge_watchhook"
        const val PATH_CMD = "/wearbridge/watchhook/cmd"
        const val PATH_ACK = "/wearbridge/watchhook/ack"
        const val PATH_NOTIF_ACTION = "/wearbridge/watchhook/notif_action"
        const val PATH_CH_PREFIX = "/wearbridge/watchhook/ch/"
        const val PATH_CH_WEBUI = "${PATH_CH_PREFIX}webui|"
        const val PATH_CH_ICONS = "${PATH_CH_PREFIX}icons"
        const val PATH_CH_APK = "${PATH_CH_PREFIX}apk|"
        const val PATH_CH_MODULE = "${PATH_CH_PREFIX}module|"
        const val ACTION_COMMAND = "cn.com.nameidi.wearbridge.watchhook.ACTION_COMMAND"
        private const val MAX_CLOCK_SKEW_MS = 300_000L

        fun fromJson(raw: String?): WatchHookConfig {
            if (raw.isNullOrBlank()) return WatchHookConfig()
            return try {
                val obj = JSONObject(raw)
                WatchHookConfig(
                    unlockCameraController = obj.optBoolean("unlockCameraController", true),
                    spoofLockedBootloader = obj.optBoolean("spoofLockedBootloader", true),
                    unlockWatchShm = obj.optBoolean("unlockWatchShm", true),
                    spoofManufacturerSamsung = obj.optBoolean("spoofManufacturerSamsung", true),
                    adbWifiEnabled = obj.optBoolean("adbWifiEnabled", true),
                    cscSpoofCode = obj.optString("cscSpoofCode", "").trim().uppercase(),
                    remapPayButtonPkg = obj.optString("remapPayButtonPkg", "").trim(),
                    defaultPaymentComponent = obj.optString("defaultPaymentComponent", "").trim(),
                )
            } catch (_: Throwable) {
                WatchHookConfig()
            }
        }

        fun loadForHookProcess(): WatchHookConfig {
            for (path in listOf(SYSTEM_CONFIG_PATH, TMP_CONFIG_PATH)) {
                try {
                    val file = File(path)
                    if (file.isFile && file.canRead()) {
                        return fromJson(file.readText(StandardCharsets.UTF_8))
                    }
                } catch (_: Throwable) {
                }
            }
            return WatchHookConfig()
        }

        fun loadLocal(context: Context): WatchHookConfig {
            val sys = loadForHookProcess()
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val saved = prefs.getString("config_json", null)
            return if (!saved.isNullOrBlank()) fromJson(saved) else sys
        }

        fun saveLocal(context: Context, config: WatchHookConfig) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString("config_json", config.toJsonString())
                .apply()
        }

        fun signMessage(id: String, cmd: String, args: String, ts: Long): String {
            val keyHex = BuildConfig.WATCHLINK_AUTH_KEY
            if (keyHex.isBlank()) return ""
            val keyBytes = hexToBytes(keyHex) ?: return ""
            val mac = Mac.getInstance("HmacSHA256").apply {
                init(SecretKeySpec(keyBytes, "HmacSHA256"))
            }
            val data = "watchhook-v1|$id|$cmd|$ts|$args".toByteArray(StandardCharsets.UTF_8)
            return mac.doFinal(data).joinToString("") { "%02x".format(it) }
        }

        fun verifyMessage(id: String, cmd: String, args: String, ts: Long, sig: String): Boolean {
            if (BuildConfig.WATCHLINK_AUTH_KEY.isBlank()) return false
            if (sig.isBlank()) return false
            val now = System.currentTimeMillis()
            if (kotlin.math.abs(now - ts) > MAX_CLOCK_SKEW_MS) return false
            val expected = signMessage(id, cmd, args, ts)
            if (expected.isEmpty()) return false
            return MessageDigest.isEqual(
                expected.lowercase().toByteArray(StandardCharsets.US_ASCII),
                sig.lowercase().toByteArray(StandardCharsets.US_ASCII),
            )
        }

        fun cscToCountryIso(csc: String): String = when (csc.uppercase()) {
            "KOO", "SKC", "KTC", "LUC" -> "KR"
            "XAA", "ATT", "TMO", "VZW", "SPR" -> "US"
            "XAC" -> "CA"
            "BTU", "XEU", "DBT", "ATO", "PHE", "ITV", "XEF", "OXM", "SER" -> when (csc.uppercase()) {
                "BTU" -> "GB"
                "DBT" -> "DE"
                "ATO" -> "AT"
                "PHE" -> "ES"
                "ITV" -> "IT"
                "XEF" -> "FR"
                "SER" -> "RU"
                else -> "GB"
            }
            "INS", "INU" -> "IN"
            "XSA" -> "AU"
            "XSP" -> "SG"
            "BRI" -> "TW"
            "TGY" -> "HK"
            "CHC", "CHN" -> "CN"
            else -> "US"
        }

        private fun hexToBytes(hex: String): ByteArray? {
            if (hex.length % 2 != 0) return null
            return try {
                ByteArray(hex.length / 2) { idx ->
                    hex.substring(idx * 2, idx * 2 + 2).toInt(16).toByte()
                }
            } catch (_: Throwable) {
                null
            }
        }
    }
}
