package com.alfred.wearbridge.data.watchlink

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import com.alfred.wearbridge.BuildConfig
import com.alfred.wearbridge.core.health.PureJson
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.ChannelClient
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Snapshot of WatchHook module settings, NFC payment state, and watch root capabilities. */
data class WatchHookBridgeState(
    val unlockCameraController: Boolean = true,
    val spoofLockedBootloader: Boolean = true,
    val unlockWatchShm: Boolean = true,
    val spoofManufacturerSamsung: Boolean = true,
    val adbWifiEnabled: Boolean = true,
    val adbWifiEndpoint: String = "",
    val mirrorPhoneNotifications: Boolean = true,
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
        PureJson.appendKey(this, "adbWifiEnabled")
        append(adbWifiEnabled)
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

    var onAdbWifiDiscovered: ((endpoint: String, enabled: Boolean) -> Unit)? = null
    var onWebUiStagedOverBt: ((moduleId: String, localDir: String) -> Unit)? = null
    var onIconsImported: ((labels: Map<String, String>, iconsDir: String) -> Unit)? = null
    var onToolkitCommandResult: ((commandWire: String, ok: Boolean, summary: String, output: String) -> Unit)? = null
    private val pendingShellWaiters = ConcurrentHashMap<String, CompletableDeferred<Pair<Boolean, String>>>()

    private fun loadInitialState(): WatchHookBridgeState {
        val p = prefs ?: return WatchHookBridgeState()
        return WatchHookBridgeState(
            unlockCameraController = p.getBoolean(KEY_UNLOCK_CAMERA, true),
            spoofLockedBootloader = p.getBoolean(KEY_SPOOF_BOOTLOADER, true),
            unlockWatchShm = p.getBoolean(KEY_UNLOCK_SHM, true),
            spoofManufacturerSamsung = p.getBoolean(KEY_SPOOF_SAMSUNG, true),
            adbWifiEnabled = p.getBoolean(KEY_ADB_WIFI, true),
            mirrorPhoneNotifications = p.getBoolean(KEY_MIRROR_NOTIFS, true),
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
            ?.putBoolean(KEY_ADB_WIFI, next.adbWifiEnabled)
            ?.putBoolean(KEY_MIRROR_NOTIFS, next.mirrorPhoneNotifications)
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
        val id = obj.optString("id", "")
        val cmd = obj.optString("cmd", "")
        val ok = obj.optBoolean("ok", false)
        val summary = obj.optString("summary", "")
        val payload = obj.optString("payload", "")

        if (id.isNotEmpty()) {
            pendingShellWaiters.remove(id)?.complete(ok to payload)
        }

        if (cmd == "GET_STATUS" || cmd == "PING" || cmd == "ENABLE_ADB_WIFI") {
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
                val adbWifiOn = pObj.optBoolean("adbWifiEnabled", _state.value.adbWifiEnabled)
                val adbEndpoint = pObj.optString("adbWifiEndpoint", "").trim()
                _state.update { cur ->
                    cur.copy(
                        busy = false,
                        moduleInstalled = true,
                        moduleActive = pObj.optBoolean("moduleActive", cur.moduleActive),
                        rootActive = pObj.optBoolean("rootActive", cur.rootActive),
                        adbWifiEnabled = cfgObj?.optBoolean("adbWifiEnabled", adbWifiOn) ?: adbWifiOn,
                        adbWifiEndpoint = adbEndpoint.ifBlank { cur.adbWifiEndpoint },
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
                onAdbWifiDiscovered?.invoke(adbEndpoint, adbWifiOn)
                return
            }
        }

        if (cmd == "TOOLKIT_CMD") {
            onToolkitCommandResult?.invoke("", ok, summary, payload)
        }

        if (cmd == "RUN_SHELL" && ok && payload.isNotBlank()) {
            val lines = payload.lines()
            val wlanIp = lines.firstOrNull { it.startsWith("WLAN_IP=") }?.substringAfter('=')?.trim().orEmpty()
            val portsRaw = lines.firstOrNull { it.startsWith("ADB_PORTS=") }?.substringAfter('=')?.trim().orEmpty()
            val adbPort = portsRaw.split(Regex("\\s+"))
                .mapNotNull { it.substringAfterLast(':', "").toIntOrNull() }
                .firstOrNull { it in 1024..65535 }
            if (wlanIp.isNotBlank() && adbPort != null) {
                val ep = "$wlanIp:$adbPort"
                _state.update { it.copy(adbWifiEndpoint = ep) }
                onAdbWifiDiscovered?.invoke(ep, true)
            }
            val webLine = lines.firstOrNull { it.startsWith("BT_WEBUI_GZ|") }
            val ctx = appContext
            if (webLine != null && ctx != null) {
                val parts = webLine.split('|', limit = 3)
                val modId = parts.getOrNull(1)?.trim().orEmpty()
                val b64 = parts.getOrNull(2)?.trim().orEmpty()
                if (modId.matches(Regex("[A-Za-z0-9._-]+")) && b64.isNotEmpty()) {
                    runCatching {
                        val gzBytes = Base64.decode(b64, Base64.DEFAULT)
                        val destDir = File(ctx.cacheDir, "magisk_webui/$modId")
                        GZIPInputStream(ByteArrayInputStream(gzBytes)).use { gzis ->
                            extractTarToDir(gzis, destDir)
                        }
                        if (File(destDir, "index.html").isFile || File(destDir, "index.htm").isFile) {
                            onWebUiStagedOverBt?.invoke(modId, destDir.absolutePath)
                        }
                    }
                }
            }
        }

        if (cmd == "STAGE_WEBUI" && ok) {
            val pObj = runCatching { JSONObject(payload) }.getOrNull()
            if (pObj?.optBoolean("builtIn", false) == true) {
                val modId = pObj.optString("moduleId", "").trim()
                if (modId.isNotEmpty()) {
                    onWebUiStagedOverBt?.invoke(modId, "__BUILTIN__")
                }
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

    /** Sends a signed `RUN_SHELL` command over BT Data Layer and awaits its output (used by WebUI). */
    suspend fun execShellAndWait(command: String): Pair<Boolean, String> {
        val waiter = CompletableDeferred<Pair<Boolean, String>>()
        val (sent, msg, reqId) = sendCommandWithId("RUN_SHELL", JSONObject().put("command", command).toString(), waiter)
        if (!sent || reqId.isEmpty()) {
            if (reqId.isNotEmpty()) pendingShellWaiters.remove(reqId)
            return false to msg
        }
        return try {
            withTimeoutOrNull(20_000L) { waiter.await() } ?: (false to "WatchHook BT shell timed out")
        } finally {
            pendingShellWaiters.remove(reqId)
        }
    }

    /** Sends a signed command to `cn.com.nameidi.wearbridge.watchhook` over Wear OS Data Layer. */
    fun sendCommandOverDataLayer(cmd: String, argsJson: String = ""): Pair<Boolean, String> {
        val (ok, msg, _) = sendCommandWithId(cmd, argsJson, null)
        return ok to msg
    }

    private fun sendCommandWithId(
        cmd: String,
        argsJson: String,
        waiter: CompletableDeferred<Pair<Boolean, String>>?,
    ): Triple<Boolean, String, String> {
        val ctx = appContext ?: return Triple(false, "Application context unavailable", "")
        val keyHex = BuildConfig.WATCHLINK_AUTH_KEY
        if (keyHex.isBlank()) return Triple(false, "Signing key not configured", "")
        val keyBytes = hexToBytes(keyHex) ?: return Triple(false, "Invalid signing key", "")

        _state.update { it.copy(busy = true, statusText = "Sending $cmd to WatchHook via Bluetooth…") }
        val id = UUID.randomUUID().toString()
        if (waiter != null) pendingShellWaiters[id] = waiter
        return try {
            val nodes = Tasks.await(
                Wearable.getNodeClient(ctx).connectedNodes,
                6L,
                TimeUnit.SECONDS,
            )
            val targetNode = nodes.firstOrNull { it.isNearby } ?: nodes.firstOrNull()
                ?: run {
                    pendingShellWaiters.remove(id)
                    _state.update { it.copy(busy = false, statusText = "No connected Wear OS node found") }
                    return Triple(false, "No connected Wear OS node found", "")
                }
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
            Triple(true, msg, id)
        } catch (t: Throwable) {
            pendingShellWaiters.remove(id)
            val msg = "WatchHook Data Layer send failed: ${t.message ?: t.javaClass.simpleName}"
            _state.update { it.copy(busy = false, statusText = msg) }
            Triple(false, msg, "")
        }
    }

    /** Handles incoming `ChannelClient` streams from WatchHook (`webui|<moduleId>` and `icons`). */
    fun onChannelOpened(channel: ChannelClient.Channel) {
        val ctx = appContext ?: return
        val path = channel.path
        val client = Wearable.getChannelClient(ctx)
        if (path.startsWith(PATH_CH_WEBUI)) {
            val moduleId = path.removePrefix(PATH_CH_WEBUI).trim()
            if (!moduleId.matches(Regex("[A-Za-z0-9._-]+"))) return
            val destDir = File(ctx.cacheDir, "magisk_webui/$moduleId")
            runCatching {
                val input = Tasks.await(client.getInputStream(channel), 20L, TimeUnit.SECONDS)
                extractTarToDir(input, destDir)
                onWebUiStagedOverBt?.invoke(moduleId, destDir.absolutePath)
            }
            runCatching { Tasks.await(client.close(channel), 3L, TimeUnit.SECONDS) }
            return
        }
        if (path == PATH_CH_ICONS) {
            val iconsDir = File(ctx.cacheDir, "watch_app_icons")
            runCatching {
                val input = Tasks.await(client.getInputStream(channel), 20L, TimeUnit.SECONDS)
                extractTarToDir(input, iconsDir, clearFirst = false)
                val labels = parseLabelsFile(File(iconsDir, "labels.json"))
                onIconsImported?.invoke(labels, iconsDir.absolutePath)
            }
            runCatching { Tasks.await(client.close(channel), 3L, TimeUnit.SECONDS) }
        }
    }

    /** Streams a local APK or Magisk module ZIP file directly to WatchHook over BT `ChannelClient`. */
    fun streamFileOverChannel(
        channelPath: String,
        openInputStream: () -> InputStream,
        totalBytes: Long = -1L,
        onProgress: (Float?, String) -> Unit = { _, _ -> },
    ): Pair<Boolean, String> {
        val ctx = appContext ?: return false to "Application context unavailable"
        _state.update { it.copy(busy = true, statusText = "Opening Bluetooth channel to WatchHook…") }
        onProgress(0.08f, "Opening Bluetooth channel to WatchHook…")
        return try {
            val nodes = Tasks.await(Wearable.getNodeClient(ctx).connectedNodes, 6L, TimeUnit.SECONDS)
            val node = nodes.firstOrNull { it.isNearby } ?: nodes.firstOrNull()
                ?: run {
                    _state.update { it.copy(busy = false, statusText = "No connected Wear OS node found") }
                    onProgress(null, "")
                    return false to "No connected Wear OS node found"
                }
            val channelClient = Wearable.getChannelClient(ctx)
            val channel = Tasks.await(channelClient.openChannel(node.id, channelPath), 10L, TimeUnit.SECONDS)
            val outStream = Tasks.await(channelClient.getOutputStream(channel), 10L, TimeUnit.SECONDS)
            onProgress(0.15f, "Streaming over Bluetooth to ${node.displayName}…")
            openInputStream().use { input ->
                outStream.use { output ->
                    val buf = ByteArray(8192)
                    var sent = 0L
                    var lastEmit = 0L
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        output.write(buf, 0, read)
                        sent += read
                        val now = System.currentTimeMillis()
                        if (now - lastEmit > 120L) {
                            lastEmit = now
                            val frac = if (totalBytes > 0L) (sent.toFloat() / totalBytes).coerceIn(0f, 1f) else 0.45f
                            val pct = if (totalBytes > 0L) " (${(frac * 100).toInt()}%)" else " (${sent / 1024} KB)"
                            onProgress(0.15f + frac * 0.65f, "Streaming to ${node.displayName}$pct…")
                        }
                    }
                    output.flush()
                }
            }
            onProgress(0.88f, "Installing on watch via WatchHook su…")
            runCatching { Tasks.await(channelClient.close(channel), 3L, TimeUnit.SECONDS) }
            val msg = "Streamed file to ${node.displayName} over WatchHook BT; installing on watch…"
            _state.update { it.copy(busy = false, statusText = msg) }
            onProgress(null, "")
            true to msg
        } catch (t: Throwable) {
            val msg = "WatchHook BT stream failed: ${t.message ?: t.javaClass.simpleName}"
            _state.update { it.copy(busy = false, statusText = msg) }
            onProgress(null, "")
            false to msg
        }
    }

    private fun extractTarToDir(rawStream: InputStream, destDir: File, clearFirst: Boolean = true) {
        if (clearFirst) destDir.deleteRecursively()
        destDir.mkdirs()
        val destCanonical = destDir.canonicalFile
        BufferedInputStream(rawStream).use { input ->
            val hdr = ByteArray(512)
            while (readFully(input, hdr)) {
                if (hdr.all { it == 0.toByte() }) break
                val name = extractTarString(hdr, 0, 100).trimStart('.', '/').trim()
                val sizeStr = extractTarString(hdr, 124, 12).trim()
                val size = sizeStr.toLongOrNull(8) ?: 0L
                val typeFlag = hdr[156].toInt().toChar()
                if (name.isNotEmpty() && typeFlag != '5' && typeFlag != 'x' && typeFlag != 'g') {
                    val outFile = File(destCanonical, name).canonicalFile
                    if (outFile.path.startsWith(destCanonical.path)) {
                        outFile.parentFile?.mkdirs()
                        outFile.outputStream().use { fos ->
                            copyExactBytes(input, fos, size)
                        }
                    } else {
                        skipExactBytes(input, size)
                    }
                } else if (size > 0L) {
                    skipExactBytes(input, size)
                }
                val rem = (size % 512L).toInt()
                if (rem > 0) skipExactBytes(input, (512 - rem).toLong())
            }
        }
    }

    private fun readFully(input: InputStream, buf: ByteArray): Boolean {
        var off = 0
        while (off < buf.size) {
            val n = input.read(buf, off, buf.size - off)
            if (n <= 0) return false
            off += n
        }
        return true
    }

    private fun copyExactBytes(input: InputStream, out: java.io.OutputStream, total: Long) {
        val buf = ByteArray(8192)
        var left = total
        while (left > 0L) {
            val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
            if (n <= 0) break
            out.write(buf, 0, n)
            left -= n
        }
    }

    private fun skipExactBytes(input: InputStream, total: Long) {
        var left = total
        val buf = ByteArray(2048)
        while (left > 0L) {
            val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
            if (n <= 0) break
            left -= n
        }
    }

    private fun extractTarString(buf: ByteArray, offset: Int, len: Int): String {
        var end = offset
        val limit = minOf(buf.size, offset + len)
        while (end < limit && buf[end] != 0.toByte()) end++
        return String(buf, offset, end - offset, StandardCharsets.UTF_8)
    }

    private fun parseLabelsFile(file: File): Map<String, String> {
        if (!file.isFile) return emptyMap()
        return runCatching {
            val obj = JSONObject(file.readText(StandardCharsets.UTF_8))
            buildMap {
                obj.keys().forEach { k -> put(k, obj.optString(k, "")) }
            }
        }.getOrDefault(emptyMap())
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
        private const val KEY_ADB_WIFI = "adb_wifi_enabled"
        private const val KEY_MIRROR_NOTIFS = "mirror_phone_notifications"
        private const val KEY_CSC_CODE = "csc_spoof_code"
        private const val KEY_REMAP_PAY_PKG = "remap_pay_button_pkg"
        private const val KEY_DEFAULT_PAY_COMP = "default_payment_component"
        const val PATH_CMD = "/wearbridge/watchhook/cmd"
        const val PATH_ACK = "/wearbridge/watchhook/ack"
        const val PATH_NOTIF_ACTION = "/wearbridge/watchhook/notif_action"
        const val PATH_CH_PREFIX = "/wearbridge/watchhook/ch/"
        const val PATH_CH_WEBUI = "${PATH_CH_PREFIX}webui|"
        const val PATH_CH_ICONS = "${PATH_CH_PREFIX}icons"
        const val PATH_CH_APK = "${PATH_CH_PREFIX}apk|"
        const val PATH_CH_MODULE = "${PATH_CH_PREFIX}module|"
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
