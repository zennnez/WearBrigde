package com.alfred.wearbridge.data.watchlink

import android.content.Context
import android.content.SharedPreferences
import com.alfred.wearbridge.BuildConfig
import com.alfred.wearbridge.core.health.PureJson
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Snapshot of WatchHook module settings, NFC payment state, and watch root capabilities. */
data class WatchHookBridgeState(
    val unlockCameraController: Boolean = true,
    val spoofLockedBootloader: Boolean = true,
    val unlockWatchShm: Boolean = true,
    val spoofManufacturerSamsung: Boolean = true,
    val cscSpoofCode: String = "",
    val remapPayButtonPkg: String = "",
    val defaultPaymentComponent: String = "",
    val walletRoleHolders: String = "",
    val nfcOn: Boolean = false,
    val fotaBlocked: Boolean = false,
    val hceServices: List<String> = emptyList(),
    val moduleInstalled: Boolean = false,
    val moduleActive: Boolean = false,
    val rootActive: Boolean = false,
    val busy: Boolean = false,
    val statusText: String = "Push WatchHook APK via Wireless ADB, then control over Bluetooth or ADB",
    val lastAckPayload: String = "",
) {
    fun toConfigJson(restartTargets: Boolean = false): String = buildString(256) {
        append('{')
        PureJson.appendKey(this, "unlockCameraController", first = true)
        append(unlockCameraController)
        PureJson.appendKey(this, "spoofLockedBootloader")
        append(spoofLockedBootloader)
        PureJson.appendKey(this, "unlockWatchShm")
        append(unlockWatchShm)
        PureJson.appendKey(this, "spoofManufacturerSamsung")
        append(spoofManufacturerSamsung)
        PureJson.appendKey(this, "cscSpoofCode")
        PureJson.appendString(this, cscSpoofCode.trim().uppercase())
        PureJson.appendKey(this, "remapPayButtonPkg")
        PureJson.appendString(this, remapPayButtonPkg.trim())
        PureJson.appendKey(this, "defaultPaymentComponent")
        PureJson.appendString(this, defaultPaymentComponent.trim())
        if (restartTargets) {
            PureJson.appendKey(this, "restartTargets")
            append(true)
        }
        append('}')
    }
}

/**
 * Communicates with the watch-side `WearBridge WatchHook` (`cn.com.nameidi.wearbridge.watchhook`)
 * LSPosed module over Wear OS Data Layer (`/wearbridge/watchhook/cmd` & `/ack`) so settings,
 * Tap & Pay / Pay button remap, camera prep, FOTA blocking, and root tweaks work over Bluetooth
 * even when Wireless ADB is off.
 */
class WatchHookBridgeRepository(
    context: Context? = null,
) {
    private val appContext: Context? = context?.applicationContext
    private val prefs: SharedPreferences? =
        appContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(loadInitialState())
    val state: StateFlow<WatchHookBridgeState> = _state.asStateFlow()

    var onMagiskSnapshot: ((
        magiskVersion: String,
        zygiskEnabled: Boolean,
        denylistEnabled: Boolean,
        modules: List<WatchMagiskModule>,
        suPolicies: List<WatchMagiskSuPolicy>,
        watchSuApps: List<WatchSuApp>,
    ) -> Unit)? = null

    var onLspSnapshot: ((
        lspInstalled: Boolean,
        lspVersion: String,
        modules: List<WatchLspModule>,
    ) -> Unit)? = null

    private fun loadInitialState(): WatchHookBridgeState {
        val p = prefs ?: return WatchHookBridgeState()
        return WatchHookBridgeState(
            unlockCameraController = p.getBoolean(KEY_UNLOCK_CAMERA, true),
            spoofLockedBootloader = p.getBoolean(KEY_SPOOF_BOOTLOADER, true),
            unlockWatchShm = p.getBoolean(KEY_UNLOCK_SHM, true),
            spoofManufacturerSamsung = p.getBoolean(KEY_SPOOF_SAMSUNG, true),
            cscSpoofCode = p.getString(KEY_CSC_CODE, "").orEmpty(),
            remapPayButtonPkg = p.getString(KEY_REMAP_PAY_PKG, "").orEmpty(),
            defaultPaymentComponent = p.getString(KEY_DEFAULT_PAY_COMP, "").orEmpty(),
        )
    }

    fun updateSettings(transform: (WatchHookBridgeState) -> WatchHookBridgeState): WatchHookBridgeState {
        val next = transform(_state.value)
        _state.value = next
        prefs?.edit()
            ?.putBoolean(KEY_UNLOCK_CAMERA, next.unlockCameraController)
            ?.putBoolean(KEY_SPOOF_BOOTLOADER, next.spoofLockedBootloader)
            ?.putBoolean(KEY_UNLOCK_SHM, next.unlockWatchShm)
            ?.putBoolean(KEY_SPOOF_SAMSUNG, next.spoofManufacturerSamsung)
            ?.putString(KEY_CSC_CODE, next.cscSpoofCode)
            ?.putString(KEY_REMAP_PAY_PKG, next.remapPayButtonPkg)
            ?.putString(KEY_DEFAULT_PAY_COMP, next.defaultPaymentComponent)
            ?.apply()
        return next
    }

    fun setBusy(busy: Boolean, status: String? = null) {
        _state.update { it.copy(busy = busy, statusText = status ?: it.statusText) }
    }

    fun applyAdbStatus(
        moduleInstalled: Boolean? = null,
        rootActive: Boolean? = null,
        defaultPayComp: String? = null,
        walletHolders: String? = null,
        nfcOn: Boolean? = null,
        fotaBlocked: Boolean? = null,
        hceServices: List<String>? = null,
        statusText: String? = null,
    ) {
        _state.update { cur ->
            cur.copy(
                busy = false,
                moduleInstalled = moduleInstalled ?: cur.moduleInstalled,
                rootActive = rootActive ?: cur.rootActive,
                defaultPaymentComponent = defaultPayComp ?: cur.defaultPaymentComponent,
                walletRoleHolders = walletHolders ?: cur.walletRoleHolders,
                nfcOn = nfcOn ?: cur.nfcOn,
                fotaBlocked = fotaBlocked ?: cur.fotaBlocked,
                hceServices = hceServices ?: cur.hceServices,
                statusText = statusText ?: cur.statusText,
            )
        }
    }

    fun onMessage(nodeId: String?, path: String, data: ByteArray?) {
        if (path != PATH_ACK) return
        val raw = data?.toString(StandardCharsets.UTF_8).orEmpty()
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return
        val cmd = obj.optString("cmd", "")
        val ok = obj.optBoolean("ok", false)
        val summary = obj.optString("summary", "")
        val payload = obj.optString("payload", "")

        if (cmd == "GET_STATUS" || cmd == "PING") {
            val pObj = runCatching { JSONObject(payload) }.getOrNull()
            if (pObj != null) {
                val hceArr = pObj.optJSONArray("hceServices")
                val hceList = buildList {
                    if (hceArr != null) {
                        for (i in 0 until hceArr.length()) {
                            val item = hceArr.optString(i).trim()
                            if (item.isNotEmpty()) add(item)
                        }
                    }
                }
                val cfgObj = pObj.optJSONObject("config")
                _state.update { cur ->
                    cur.copy(
                        busy = false,
                        moduleInstalled = true,
                        moduleActive = pObj.optBoolean("moduleActive", cur.moduleActive),
                        rootActive = pObj.optBoolean("rootActive", cur.rootActive),
                        defaultPaymentComponent = pObj.optString("defaultPaymentComponent", cur.defaultPaymentComponent),
                        walletRoleHolders = pObj.optString("walletRoleHolders", cur.walletRoleHolders),
                        nfcOn = pObj.optBoolean("nfcOn", cur.nfcOn),
                        fotaBlocked = pObj.optBoolean("fotaBlocked", cur.fotaBlocked),
                        hceServices = if (hceList.isNotEmpty()) hceList else cur.hceServices,
                        cscSpoofCode = cfgObj?.optString("cscSpoofCode", cur.cscSpoofCode) ?: cur.cscSpoofCode,
                        remapPayButtonPkg = cfgObj?.optString("remapPayButtonPkg", cur.remapPayButtonPkg) ?: cur.remapPayButtonPkg,
                        statusText = summary.ifBlank { cur.statusText },
                        lastAckPayload = payload,
                    )
                }
                return
            }
        }

        if (cmd in MAGISK_COMMANDS && ok) {
            val pObj = runCatching { JSONObject(payload) }.getOrNull()
            if (pObj != null) {
                val modArr = pObj.optJSONArray("modules")
                val modules = buildList {
                    if (modArr != null) {
                        for (i in 0 until modArr.length()) {
                            val m = modArr.optJSONObject(i) ?: continue
                            val id = m.optString("id", "").trim()
                            if (id.isNotEmpty()) {
                                add(
                                    WatchMagiskModule(
                                        id = id,
                                        name = m.optString("name", id).ifBlank { id },
                                        version = m.optString("version", ""),
                                        enabled = m.optBoolean("enabled", true),
                                        pendingRemove = m.optBoolean("pendingRemove", false),
                                        hasWebUi = m.optBoolean("hasWebUi", false),
                                    ),
                                )
                            }
                        }
                    }
                }
                val polArr = pObj.optJSONArray("suPolicies")
                val policies = buildList {
                    if (polArr != null) {
                        for (i in 0 until polArr.length()) {
                            val p = polArr.optJSONObject(i) ?: continue
                            val uid = p.optInt("uid", -1)
                            if (uid >= 0) {
                                add(
                                    WatchMagiskSuPolicy(
                                        uid = uid,
                                        packageName = p.optString("packageName", "uid:$uid"),
                                        policy = p.optInt("policy", 2),
                                    ),
                                )
                            }
                        }
                    }
                }
                val appsArr = pObj.optJSONArray("apps")
                val apps = buildList {
                    if (appsArr != null) {
                        for (i in 0 until appsArr.length()) {
                            val a = appsArr.optJSONObject(i) ?: continue
                            val pkg = a.optString("p", "").trim()
                            val uid = a.optInt("u", -1)
                            if (pkg.isNotEmpty() && uid >= 0) {
                                add(
                                    WatchSuApp(
                                        uid = uid,
                                        packageName = pkg,
                                        appName = a.optString("n", "").trim(),
                                        isSystem = a.optBoolean("s", false),
                                        granted = a.optBoolean("g", false),
                                    ),
                                )
                            }
                        }
                    }
                }.sortedWith(compareByDescending<WatchSuApp> { it.granted }.thenBy { it.isSystem }.thenBy { it.packageName })
                onMagiskSnapshot?.invoke(
                    pObj.optString("magiskVersion", ""),
                    pObj.optBoolean("zygiskEnabled", false),
                    pObj.optBoolean("denylistEnabled", false),
                    modules,
                    policies,
                    apps,
                )
            }
        }

        if (cmd in LSP_COMMANDS && ok) {
            val pObj = runCatching { JSONObject(payload) }.getOrNull()
            if (pObj != null) {
                val modArr = pObj.optJSONArray("modules")
                val modules = buildList {
                    if (modArr != null) {
                        for (i in 0 until modArr.length()) {
                            val m = modArr.optJSONObject(i) ?: continue
                            val pkg = m.optString("packageName", "").trim()
                            val mid = m.optInt("mid", -1)
                            if (pkg.isNotEmpty() && mid >= 0) {
                                val scpArr = m.optJSONArray("scopes")
                                val scopes = buildList {
                                    if (scpArr != null) {
                                        for (j in 0 until scpArr.length()) {
                                            val s = scpArr.optString(j).trim()
                                            if (s.isNotEmpty()) add(s)
                                        }
                                    }
                                }
                                add(
                                    WatchLspModule(
                                        mid = mid,
                                        packageName = pkg,
                                        enabled = m.optBoolean("enabled", true),
                                        scopes = scopes,
                                    ),
                                )
                            }
                        }
                    }
                }
                onLspSnapshot?.invoke(
                    pObj.optBoolean("lspInstalled", false),
                    pObj.optString("lspVersion", ""),
                    modules,
                )
            }
        }

        _state.update {
            it.copy(
                busy = false,
                moduleInstalled = true,
                statusText = summary.ifBlank { if (ok) "WatchHook command succeeded" else "WatchHook command failed" },
                lastAckPayload = payload,
            )
        }
    }

    /** Sends a signed command to `cn.com.nameidi.wearbridge.watchhook` over Wear OS Data Layer. */
    fun sendCommandOverDataLayer(cmd: String, argsJson: String = ""): Pair<Boolean, String> {
        val ctx = appContext ?: return false to "Application context unavailable"
        val keyHex = BuildConfig.WATCHLINK_AUTH_KEY
        if (keyHex.isBlank()) return false to "Signing key not configured"
        val keyBytes = hexToBytes(keyHex) ?: return false to "Invalid signing key"

        _state.update { it.copy(busy = true, statusText = "Sending $cmd to WatchHook via Bluetooth…") }
        return try {
            val nodes = Tasks.await(
                Wearable.getNodeClient(ctx).connectedNodes,
                6L,
                TimeUnit.SECONDS,
            )
            val targetNode = nodes.firstOrNull { it.isNearby } ?: nodes.firstOrNull()
                ?: run {
                    _state.update { it.copy(busy = false, statusText = "No connected Wear OS node found") }
                    return false to "No connected Wear OS node found"
                }
            val id = UUID.randomUUID().toString()
            val ts = System.currentTimeMillis()
            val sig = sign(keyBytes, id, cmd, ts, argsJson)
            val envelope = JSONObject().apply {
                put("id", id)
                put("cmd", cmd)
                put("args", argsJson)
                put("ts", ts)
                put("sig", sig)
            }.toString()
            Tasks.await(
                Wearable.getMessageClient(ctx).sendMessage(
                    targetNode.id,
                    PATH_CMD,
                    envelope.toByteArray(StandardCharsets.UTF_8),
                ),
                8L,
                TimeUnit.SECONDS,
            )
            val msg = "Sent $cmd to ${targetNode.displayName} over Data Layer"
            _state.update { it.copy(busy = false, statusText = msg) }
            true to msg
        } catch (t: Throwable) {
            val msg = "WatchHook Data Layer send failed: ${t.message ?: t.javaClass.simpleName}"
            _state.update { it.copy(busy = false, statusText = msg) }
            false to msg
        }
    }

    private fun sign(keyBytes: ByteArray, id: String, cmd: String, ts: Long, args: String): String {
        val mac = Mac.getInstance("HmacSHA256").apply {
            init(SecretKeySpec(keyBytes, "HmacSHA256"))
        }
        val data = "watchhook-v1|$id|$cmd|$ts|$args".toByteArray(StandardCharsets.UTF_8)
        return mac.doFinal(data).joinToString("") { "%02x".format(it) }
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

    companion object {
        private const val PREFS_NAME = "watch_hook_bridge"
        private const val KEY_UNLOCK_CAMERA = "unlock_camera_controller"
        private const val KEY_SPOOF_BOOTLOADER = "spoof_locked_bootloader"
        private const val KEY_UNLOCK_SHM = "unlock_watch_shm"
        private const val KEY_SPOOF_SAMSUNG = "spoof_manufacturer_samsung"
        private const val KEY_CSC_CODE = "csc_spoof_code"
        private const val KEY_REMAP_PAY_PKG = "remap_pay_button_pkg"
        private const val KEY_DEFAULT_PAY_COMP = "default_payment_component"
        const val PATH_CMD = "/wearbridge/watchhook/cmd"
        const val PATH_ACK = "/wearbridge/watchhook/ack"
        private val MAGISK_COMMANDS = setOf(
            "MAGISK_STATUS",
            "MAGISK_MODULE_STATE",
            "MAGISK_SET_SETTING",
            "MAGISK_SU_POLICY",
        )
        private val LSP_COMMANDS = setOf(
            "LSP_STATUS",
            "LSP_SET_MODULE",
            "LSP_SET_SCOPE",
        )
    }
}
