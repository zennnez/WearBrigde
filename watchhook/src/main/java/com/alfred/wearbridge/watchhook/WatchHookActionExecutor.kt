package com.alfred.wearbridge.watchhook

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.Wearable
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

/**
 * Executes privileged root (`su`) and local configuration actions on the watch.
 * Invoked by both [WatchHookListenerService] (Wear OS Data Layer) and [WatchHookCommandReceiver].
 */
object WatchHookActionExecutor {

    data class ActionResult(
        val ok: Boolean,
        val summary: String,
        val payload: String,
    )

    fun execute(
        context: Context,
        cmd: String,
        argsJson: String,
        sourceNodeId: String? = null,
    ): ActionResult {
        val args = runCatching {
            if (argsJson.isBlank()) JSONObject() else JSONObject(argsJson)
        }.getOrElse { JSONObject() }

        return when (cmd) {
            "PING", "GET_STATUS" -> handleGetStatus(context, args)
            "SYNC_CONFIG" -> handleSyncConfig(context, args)
            "ENABLE_ADB_WIFI" -> handleEnableAdbWifi(context, args)
            "NOTIF_POST" -> {
                WatchHookNotifManager.handleNotifPost(context, args, sourceNodeId)
                ActionResult(true, "Mirrored notification", "")
            }
            "NOTIF_DISMISS" -> {
                WatchHookNotifManager.handleNotifDismiss(context, args)
                ActionResult(true, "Dismissed notification", "")
            }
            "SET_PAYMENT_APP" -> handleSetPaymentApp(context, args)
            "PREP_CAMERA" -> handlePrepCamera()
            "TOGGLE_FOTA" -> handleToggleFota(args)
            "SET_MODE" -> handleSetMode(args)
            "SET_TWEAKS" -> handleSetTweaks(args)
            "RUN_SHELL" -> handleRunShell(args)
            "OPTIMIZE_WATCH" -> handleOptimizeWatch()
            "TOOLKIT_CMD" -> handleToolkitCmd(context, args)
            "STAGE_WEBUI" -> handleStageWebUi(context, args, sourceNodeId)
            "EXPORT_APP_ICONS" -> handleExportAppIcons(context, args, sourceNodeId)
            "MAGISK_STATUS" -> handleMagiskStatus(context)
            "MAGISK_MODULE_STATE" -> handleMagiskModuleState(context, args)
            "MAGISK_SET_SETTING" -> handleMagiskSetSetting(context, args)
            "MAGISK_SU_POLICY" -> handleMagiskSuPolicy(context, args)
            "REBOOT" -> handleReboot()
            "INSPECT_HOME" -> handleInspectHome()
            "SET_HOME" -> handleSetHome(args)
            "DUMP_PACKAGES" -> handleDumpPackages()
            "INSTALL_MAGISK_MODULE_URL" -> handleInstallMagiskModuleUrl(context, args)
            "LSP_STATUS" -> handleLspStatus()
            "LSP_SET_MODULE" -> handleLspSetModule(args)
            "LSP_SET_SCOPE" -> handleLspSetScope(args)
            else -> ActionResult(false, "Unknown command: $cmd", JSONObject().put("error", "Unknown command: $cmd").toString())
        }
    }

    private fun handleGetStatus(context: Context, args: JSONObject = JSONObject()): ActionResult {
        val cfg = WatchHookConfig.loadLocal(context)
        val ensureAdb = args.optBoolean("ensureAdbWifi", cfg.adbWifiEnabled)
        val adbSetup = if (ensureAdb) {
            "cmd wifi set-wifi-enabled enabled 2>/dev/null || svc wifi enable 2>/dev/null || true; " +
                "settings put global development_settings_enabled 1 2>/dev/null || true; " +
                "settings put global adb_enabled 1 2>/dev/null || true; " +
                "settings put global adb_allowed_connection_time 0 2>/dev/null || true; " +
                "settings put global adb_wifi_enabled 1 2>/dev/null || true; "
        } else {
            ""
        }
        val out = execSu(
            adbSetup +
                "echo ROOT=\$(id -u); " +
                "echo MAGISK=\$(magisk -v 2>/dev/null || echo none); " +
                "echo DEF_PAY=\$(settings get secure nfc_payment_default_component 2>/dev/null); " +
                "echo WALLET_ROLE=\$(cmd role get-role-holders android.app.role.WALLET 2>/dev/null | tr '\n' ' '); " +
                "echo NFC=\$(settings get global nfc_on 2>/dev/null); " +
                "echo ADB_WIFI=\$(settings get global adb_wifi_enabled 2>/dev/null); " +
                "echo WLAN_IP=\$(ip -o -4 addr show wlan0 2>/dev/null | awk '{print \$4}' | cut -d/ -f1 | head -n 1); " +
                "echo ADB_PORTS=\$( (ss -tlnp 2>/dev/null || netstat -tlnp 2>/dev/null) | awk '/adbd/{print \$4}' | tr '\n' ' '); " +
                "echo HCE_LIST=; pm query-services --brief -a android.nfc.cardemulation.action.HOST_APDU_SERVICE 2>/dev/null | grep '/' || true; " +
                "echo FOTA=\$(pm list packages -d com.wssyncmldm 2>/dev/null | wc -l)",
        )
        val lines = out.output.lines()
        val isRoot = lines.firstOrNull { it.startsWith("ROOT=") }?.substringAfter('=')?.trim() == "0"
        val magisk = lines.firstOrNull { it.startsWith("MAGISK=") }?.substringAfter('=')?.trim().orEmpty()
        val defPay = lines.firstOrNull { it.startsWith("DEF_PAY=") }?.substringAfter('=')?.trim().orEmpty()
        val walletRole = lines.firstOrNull { it.startsWith("WALLET_ROLE=") }?.substringAfter('=')?.trim().orEmpty()
        val nfcOn = lines.firstOrNull { it.startsWith("NFC=") }?.substringAfter('=')?.trim() == "1"
        val adbWifi = lines.firstOrNull { it.startsWith("ADB_WIFI=") }?.substringAfter('=')?.trim() == "1"
        val wlanIp = lines.firstOrNull { it.startsWith("WLAN_IP=") }?.substringAfter('=')?.trim().orEmpty()
        val adbPortsRaw = lines.firstOrNull { it.startsWith("ADB_PORTS=") }?.substringAfter('=')?.trim().orEmpty()
        val adbPort = adbPortsRaw
            .split(Regex("\\s+"))
            .mapNotNull { it.substringAfterLast(':', "").toIntOrNull() }
            .firstOrNull { it in 1024..65535 }
        val adbWifiEndpoint = if (wlanIp.isNotBlank() && adbPort != null) "$wlanIp:$adbPort" else ""
        val fotaDisabled = lines.firstOrNull { it.startsWith("FOTA=") }?.substringAfter('=')?.trim() == "1"
        val hceList = lines.map { it.trim() }.filter { it.contains('/') && !it.startsWith("DEF_PAY=") && !it.startsWith("ADB_PORTS=") }

        val payload = JSONObject().apply {
            put("moduleActive", WatchHookActivity.isModuleActive())
            put("rootActive", isRoot)
            put("magiskVersion", magisk)
            put("defaultPaymentComponent", defPay)
            put("walletRoleHolders", walletRole)
            put("nfcOn", nfcOn)
            put("adbWifiEnabled", adbWifi)
            put("adbWifiEndpoint", adbWifiEndpoint)
            put("fotaBlocked", fotaDisabled)
            put("hceServices", JSONArray(hceList))
            put("config", JSONObject(cfg.toJsonString()))
        }.toString()
        val adbHint = if (adbWifiEndpoint.isNotBlank()) " · ADB=$adbWifiEndpoint" else ""
        val summary = "WatchHook ${if (WatchHookActivity.isModuleActive()) "Active" else "Installed"} · Root=${if (isRoot) "ON" else "OFF"}$adbHint"
        return ActionResult(true, summary, payload)
    }

    private fun handleEnableAdbWifi(context: Context, args: JSONObject): ActionResult {
        val enabled = args.optBoolean("enabled", true)
        val persist = args.optBoolean("persist", true)
        val v = if (enabled) 1 else 0
        if (persist) {
            handleSyncConfig(context, JSONObject().put("adbWifiEnabled", enabled))
        }
        execSu(
            "cmd wifi set-wifi-enabled enabled 2>/dev/null || svc wifi enable 2>/dev/null || true; " +
                "settings put global development_settings_enabled 1 2>/dev/null || true; " +
                "settings put global adb_enabled 1 2>/dev/null || true; " +
                "settings put global adb_allowed_connection_time 0 2>/dev/null || true; " +
                "settings put global adb_wifi_enabled $v; sleep 0.5",
        )
        return handleGetStatus(context, JSONObject().put("ensureAdbWifi", false))
    }

    private fun handleSyncConfig(context: Context, args: JSONObject): ActionResult {
        val current = WatchHookConfig.loadLocal(context)
        val updated = WatchHookConfig(
            unlockCameraController = args.optBoolean("unlockCameraController", current.unlockCameraController),
            spoofLockedBootloader = args.optBoolean("spoofLockedBootloader", current.spoofLockedBootloader),
            unlockWatchShm = args.optBoolean("unlockWatchShm", current.unlockWatchShm),
            spoofManufacturerSamsung = args.optBoolean("spoofManufacturerSamsung", current.spoofManufacturerSamsung),
            adbWifiEnabled = args.optBoolean("adbWifiEnabled", current.adbWifiEnabled),
            cscSpoofCode = if (args.has("cscSpoofCode")) args.optString("cscSpoofCode", "").trim().uppercase() else current.cscSpoofCode,
            remapPayButtonPkg = if (args.has("remapPayButtonPkg")) args.optString("remapPayButtonPkg", "").trim() else current.remapPayButtonPkg,
            defaultPaymentComponent = if (args.has("defaultPaymentComponent")) args.optString("defaultPaymentComponent", "").trim() else current.defaultPaymentComponent,
        )
        WatchHookConfig.saveLocal(context, updated)
        val json = updated.toJsonString()
        val quoted = shellQuote(json)
        val restart = args.optBoolean("restartTargets", false)
        val restartCmd = if (restart) {
            "am force-stop com.samsung.android.watch.cameracontroller 2>/dev/null || true; " +
                "am force-stop com.samsung.android.shealthmonitor 2>/dev/null || true; " +
                "am force-stop com.samsung.android.wear.shealth 2>/dev/null || true; "
        } else {
            ""
        }
        val res = execSu(
            "printf '%s' $quoted > ${WatchHookConfig.SYSTEM_CONFIG_PATH} && " +
                "chmod 0644 ${WatchHookConfig.SYSTEM_CONFIG_PATH} && " +
                "cp -f ${WatchHookConfig.SYSTEM_CONFIG_PATH} ${WatchHookConfig.TMP_CONFIG_PATH} && " +
                "chmod 0644 ${WatchHookConfig.TMP_CONFIG_PATH}; " +
                restartCmd +
                "echo SAVED=1",
        )
        val ok = res.ok && res.output.contains("SAVED=1")
        return ActionResult(
            ok = ok,
            summary = if (ok) "WatchHook config synced to watch" else "Failed syncing config (grant su to WatchHook)",
            payload = res.output.ifBlank { json },
        )
    }

    private fun handleSetPaymentApp(context: Context, args: JSONObject): ActionResult {
        val component = args.optString("component", "").trim()
        val pkg = args.optString("packageName", component.substringBefore('/')).trim()
        val remapButton = args.optBoolean("remapPayButton", true)
        if (pkg.isBlank() || !pkg.matches(Regex("^[a-zA-Z0-9._]+$"))) {
            return ActionResult(false, "Invalid payment package", "")
        }
        val safeComp = if (component.contains('/') && component.matches(Regex("^[a-zA-Z0-9._/$]+$"))) {
            component
        } else {
            ""
        }
        val cmd = buildString {
            append("svc nfc enable 2>/dev/null || true; ")
            append("settings put global nfc_on 1 2>/dev/null || true; ")
            if (safeComp.isNotBlank()) {
                append("settings put secure nfc_payment_default_component ${shellQuote(safeComp)}; ")
            }
            append("cmd role add-role-holder android.app.role.WALLET ${shellQuote(pkg)} 2>/dev/null || true; ")
            append("pm grant ${shellQuote(pkg)} android.permission.NFC 2>/dev/null || true; ")
            append("echo DEF_PAY=\$(settings get secure nfc_payment_default_component 2>/dev/null); ")
            append("echo WALLET_ROLE=\$(cmd role get-role-holders android.app.role.WALLET 2>/dev/null)")
        }
        val res = execSu(cmd)
        if (remapButton) {
            handleSyncConfig(
                context,
                JSONObject()
                    .put("remapPayButtonPkg", if (pkg == "com.samsung.android.samsungpay.gear") "" else pkg)
                    .put("defaultPaymentComponent", safeComp),
            )
        }
        return ActionResult(
            ok = res.ok,
            summary = if (res.ok) "Default payment app set to $pkg" else "Failed setting payment app: ${res.output}",
            payload = res.output,
        )
    }

    private fun handlePrepCamera(): ActionResult {
        val res = execSu(
            "pm enable com.samsung.android.watch.cameracontroller 2>/dev/null || true; " +
                "pm grant com.samsung.android.watch.cameracontroller android.permission.BLUETOOTH_CONNECT 2>/dev/null || true; " +
                "pm grant com.samsung.android.watch.cameracontroller android.permission.BLUETOOTH_SCAN 2>/dev/null || true; " +
                "pm grant com.samsung.android.watch.cameracontroller android.permission.POST_NOTIFICATIONS 2>/dev/null || true; " +
                "dumpsys deviceidle whitelist +com.samsung.android.watch.cameracontroller 2>/dev/null || true; " +
                "dumpsys deviceidle whitelist +cn.com.nameidi.wearbridge 2>/dev/null || true; " +
                "am set-standby-bucket com.samsung.android.watch.cameracontroller active 2>/dev/null || true; " +
                "echo CAM_READY=1",
        )
        return ActionResult(
            ok = res.ok && res.output.contains("CAM_READY=1"),
            summary = if (res.ok) "Watch Camera Controller permissions & Doze whitelist applied" else "Watch Camera prep failed",
            payload = res.output,
        )
    }

    private fun handleToggleFota(args: JSONObject): ActionResult {
        val block = args.optBoolean("block", true)
        val op = if (block) "pm disable-user --user 0" else "pm enable"
        val res = execSu(
            "for p in com.wssyncmldm com.sec.android.soagent com.samsung.android.wearable.setupwizard.fota; do " +
                "$op \"\$p\" 2>&1 || true; done",
        )
        return ActionResult(
            ok = res.ok,
            summary = if (block) "Watch OTA updates blocked" else "Watch OTA updates restored",
            payload = res.output,
        )
    }

    private fun handleSetMode(args: JSONObject): ActionResult {
        val mode = args.optString("mode", "")
        val enabled = args.optBoolean("enabled", true)
        val v = if (enabled) 1 else 0
        val cmd = when (mode) {
            "dnd" -> "cmd notification set_dnd ${if (enabled) "priority" else "off"}"
            "theater" -> "settings put global theater_mode_on $v"
            "power_save" -> "settings put global low_power $v"
            "wifi_adb" -> "settings put global adb_wifi_enabled $v; settings put global adb_allowed_connection_time 0"
            "nfc" -> "svc nfc ${if (enabled) "enable" else "disable"}; settings put global nfc_on $v"
            else -> return ActionResult(false, "Unsupported mode: $mode", "")
        }
        val res = execSu(cmd)
        return ActionResult(res.ok, "Watch mode $mode=${if (enabled) "ON" else "OFF"}", res.output)
    }

    private fun handleSetTweaks(args: JSONObject): ActionResult {
        val cmds = buildList {
            if (args.has("animScale")) {
                val s = args.optDouble("animScale", 0.5).coerceIn(0.0, 2.0)
                add("settings put global window_animation_scale $s")
                add("settings put global transition_animation_scale $s")
                add("settings put global animator_duration_scale $s")
            }
            if (args.has("screenTimeoutMs")) {
                val ms = args.optLong("screenTimeoutMs", 15_000L).coerceIn(5_000L, 600_000L)
                add("settings put system screen_off_timeout $ms")
            }
            if (args.has("density")) {
                val d = args.optInt("density", 0)
                add(if (d in 160..480) "wm density $d" else "wm density reset")
            }
        }
        if (cmds.isEmpty()) return ActionResult(false, "No tweak parameters provided", "")
        val res = execSu(cmds.joinToString("; "))
        return ActionResult(res.ok, if (res.ok) "Watch tweaks applied" else "Failed applying tweaks", res.output)
    }

    private fun handleRunShell(args: JSONObject): ActionResult {
        val command = args.optString("command", "").trim()
        if (command.isBlank()) return ActionResult(false, "Blank command", "")
        val res = execSu(command)
        return ActionResult(res.ok, if (res.ok) "Shell command completed" else "Shell command failed", res.output)
    }

    private fun handleMagiskStatus(context: Context): ActionResult {
        val script = buildString {
            append("echo MAGISK_VER=\$(magisk -v 2>/dev/null || magisk -V 2>/dev/null || echo ''); ")
            append("echo ZYGISK=\$(magisk --sqlite \"SELECT value FROM settings WHERE key='zygisk';\" 2>/dev/null | head -n 1); ")
            append("echo ZYGISK_DAEMON=\$(pidof zygiskd >/dev/null 2>&1 || pgrep -f \"rezygisk|zygiskd\" >/dev/null 2>&1; [ \$? -eq 0 ] && echo 1 || echo 0); ")
            append("echo DENYLIST=\$(magisk --sqlite \"SELECT value FROM settings WHERE key='denylist';\" 2>/dev/null | head -n 1); ")
            append("for d in /data/adb/modules/*; do [ -d \"\$d\" ] || continue; id=\$(basename \"\$d\"); ")
            append("name=\$(grep -m1 \"^name=\" \"\$d/module.prop\" 2>/dev/null | cut -d= -f2- | tr \"|\\r\\n\" \"   \"); ")
            append("ver=\$(grep -m1 \"^version=\" \"\$d/module.prop\" 2>/dev/null | cut -d= -f2- | tr \"|\\r\\n\" \"   \"); ")
            append("en=1; [ -f \"\$d/disable\" ] && en=0; rem=0; [ -f \"\$d/remove\" ] && rem=1; ")
            append("web=0; ([ -f \"\$d/webroot/index.html\" ] || [ -f \"\$d/webroot/index.htm\" ]) && web=1; ")
            append("echo \"MOD|\$id|\${name:-\$id}|\$ver|\$en|\$rem|\$web\"; done 2>/dev/null || true; ")
            append("magisk --sqlite \"SELECT uid,policy FROM policies ORDER BY uid;\" 2>/dev/null | sed 's/^/POL|/' || true; ")
            append("pm list packages -3 2>/dev/null | sed 's/^/USR|/' || true; ")
            append("pm list packages -U 2>/dev/null | sed 's/^/PKG|/' || true")
        }
        val res = execSu(script)
        val lines = res.output.lines()
        val magiskVer = lines.firstOrNull { it.startsWith("MAGISK_VER=") }?.substringAfter('=')?.trim().orEmpty()
        val magiskZygisk = lines.firstOrNull { it.startsWith("ZYGISK=") }?.substringAfter("value=")?.trim() == "1"
        val zygiskDaemon = lines.firstOrNull { it.startsWith("ZYGISK_DAEMON=") }?.substringAfter('=')?.trim() == "1"
        val denylist = lines.firstOrNull { it.startsWith("DENYLIST=") }?.substringAfter("value=")?.trim() == "1"
        val userPkgs = lines.filter { it.startsWith("USR|") }
            .map { it.removePrefix("USR|").removePrefix("package:").trim() }
            .filter { it.isNotEmpty() }
            .toSet()
        val pkgUidPairs = lines.filter { it.startsWith("PKG|") }.mapNotNull { line ->
            val pkg = line.substringAfter("package:").substringBefore(' ').trim()
            val uid = line.substringAfter("uid:", "").substringBefore(',').trim().toIntOrNull()
            if (pkg.isNotEmpty() && uid != null) pkg to uid else null
        }
        val uidToPkg = mutableMapOf<Int, String>()
        pkgUidPairs.forEach { (pkg, uid) -> if (uid !in uidToPkg) uidToPkg[uid] = pkg }
        var zygiskFromModule = false
        val modulesArr = JSONArray()
        lines.filter { it.startsWith("MOD|") }.forEach { line ->
            val parts = line.split('|')
            if (parts.size >= 6) {
                val id = parts[1].trim()
                val enabled = parts[4].trim() == "1"
                if (enabled && (
                        id.contains("rezygisk", ignoreCase = true) ||
                            id.contains("zygisksu", ignoreCase = true) ||
                            id.contains("zygisknext", ignoreCase = true) ||
                            id.contains("neozygisk", ignoreCase = true)
                        )
                ) {
                    zygiskFromModule = true
                }
                val supportsVectorUi = id.contains("vector", ignoreCase = true) ||
                    id.contains("lsposed", ignoreCase = true)
                modulesArr.put(
                    JSONObject()
                        .put("id", id)
                        .put("name", parts[2].trim().ifEmpty { id })
                        .put("version", parts[3].trim())
                        .put("enabled", enabled)
                        .put("pendingRemove", parts[5].trim() == "1")
                        .put("hasWebUi", parts.getOrNull(6)?.trim() == "1" || supportsVectorUi),
                )
            }
        }
        val zygisk = magiskZygisk || zygiskDaemon || zygiskFromModule
        val policyByUid = mutableMapOf<Int, Int>()
        val policiesArr = JSONArray()
        lines.filter { it.startsWith("POL|") }.forEach { line ->
            val raw = line.removePrefix("POL|")
            val uid = raw.substringAfter("uid=", "").substringBefore('|').trim().toIntOrNull()
            if (uid != null) {
                val pol = raw.substringAfter("policy=", "").substringBefore('|').trim().toIntOrNull() ?: 2
                policyByUid[uid] = pol
                policiesArr.put(
                    JSONObject()
                        .put("uid", uid)
                        .put("packageName", uidToPkg[uid] ?: "uid:$uid")
                        .put("policy", pol),
                )
            }
        }
        val pm = context.packageManager
        val appsArr = JSONArray()
        pkgUidPairs.distinctBy { it.first }.forEach { (pkg, uid) ->
            val label = runCatching {
                pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
            }.getOrDefault("").trim()
            appsArr.put(
                JSONObject()
                    .put("u", uid)
                    .put("p", pkg)
                    .put("n", label)
                    .put("s", pkg !in userPkgs)
                    .put("g", policyByUid[uid] == 2),
            )
        }
        val ok = res.ok && magiskVer.isNotBlank()
        val payload = JSONObject()
            .put("magiskVersion", magiskVer)
            .put("zygiskEnabled", zygisk)
            .put("denylistEnabled", denylist)
            .put("modules", modulesArr)
            .put("suPolicies", policiesArr)
            .put("apps", appsArr)
            .toString()
        val summary = if (ok) {
            "Magisk $magiskVer: ${modulesArr.length()} modules, ${policiesArr.length()} su policies (BT)"
        } else {
            "Watch Magisk root inactive or su denied"
        }
        return ActionResult(ok, summary, payload)
    }

    private fun handleMagiskModuleState(context: Context, args: JSONObject): ActionResult {
        val moduleId = args.optString("moduleId", "").trim()
        if (!moduleId.matches(Regex("[A-Za-z0-9._-]+"))) {
            return ActionResult(false, "Invalid module id: $moduleId", "")
        }
        val dir = "/data/adb/modules/$moduleId"
        val ops = buildList {
            if (args.has("enabled")) {
                add(if (args.optBoolean("enabled")) "rm -f \"$dir/disable\"" else "touch \"$dir/disable\"")
            }
            if (args.has("remove")) {
                add(if (args.optBoolean("remove")) "touch \"$dir/remove\"" else "rm -f \"$dir/remove\"")
            }
        }.joinToString(" && ")
        if (ops.isEmpty()) return handleMagiskStatus(context)
        val res = execSu("test -d \"$dir\" && $ops")
        if (!res.ok) return ActionResult(false, "Failed updating $moduleId", res.output)
        return handleMagiskStatus(context)
    }

    private fun handleMagiskSetSetting(context: Context, args: JSONObject): ActionResult {
        val key = args.optString("key", "").trim()
        if (key != "zygisk" && key != "denylist") {
            return ActionResult(false, "Unsupported Magisk setting: $key", "")
        }
        val v = if (args.optBoolean("enabled", false)) 1 else 0
        val res = execSu("magisk --sqlite \"REPLACE INTO settings(key,value) VALUES('$key',$v);\"")
        if (!res.ok) return ActionResult(false, "Failed updating $key", res.output)
        return handleMagiskStatus(context)
    }

    private fun handleMagiskSuPolicy(context: Context, args: JSONObject): ActionResult {
        val pkg = args.optString("packageName", "").trim()
        var uid = args.optInt("uid", -1)
        if (uid <= 0 && pkg.matches(Regex("[A-Za-z0-9._]+"))) {
            val uidOut = execSu("pm list packages -U ${shellQuote(pkg)} | head -n 1")
            uid = uidOut.output.substringAfter("uid:", "").substringBefore(',').trim().toIntOrNull() ?: -1
        }
        if (uid <= 0) return ActionResult(false, "Invalid package or UID", "")
        val policy = args.optInt("policy", 2)
        val sql = when (policy) {
            1, 2 -> "REPLACE INTO policies(uid,policy,until,logging,notification) VALUES($uid,$policy,0,1,1);"
            else -> "DELETE FROM policies WHERE uid=$uid;"
        }
        val res = execSu("magisk --sqlite \"$sql\"")
        if (!res.ok) return ActionResult(false, "Failed updating su policy", res.output)
        return handleMagiskStatus(context)
    }

    private fun handleReboot(): ActionResult {
        val res = execSu("svc power reboot 2>/dev/null || reboot")
        return ActionResult(res.ok, if (res.ok) "Watch rebooting…" else "Reboot failed", res.output)
    }

    private fun handleInspectHome(): ActionResult {
        val res = execSu(
            "echo CURRENT_HOME=\$(cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME 2>/dev/null | tail -n 1); " +
                "echo '=== HOME PACKAGES ==='; " +
                "pm query-activities --brief -a android.intent.action.MAIN -c android.intent.category.HOME 2>/dev/null || true; " +
                "echo '=== MEMORY ==='; free -m 2>/dev/null || head -n 5 /proc/meminfo",
        )
        return ActionResult(res.ok, "Watch home & memory inspected (BT)", res.output)
    }

    private fun handleSetHome(args: JSONObject): ActionResult {
        val target = args.optString("target", "").trim()
        if (!target.matches(Regex("^[a-zA-Z0-9._/$]+$"))) {
            return ActionResult(false, "Invalid launcher target", "")
        }
        val cmd = if (target == "stock") {
            "pm enable com.samsung.android.wearable.watchface 2>/dev/null || true; " +
                "cmd package set-home-activity com.samsung.android.wearable.watchface/.HomeActivity 2>/dev/null || true"
        } else {
            "cmd package set-home-activity ${shellQuote(target)} 2>/dev/null || true"
        }
        val res = execSu(cmd)
        return ActionResult(res.ok, "Watch home set to $target (BT)", res.output)
    }

    private fun handleDumpPackages(): ActionResult {
        val res = execSu(
            "echo '=== 3RD PARTY ==='; pm list packages -3 2>/dev/null | sort; " +
                "echo '=== DISABLED ==='; pm list packages -d 2>/dev/null | sort",
        )
        return ActionResult(res.ok, "Dumped watch packages (BT)", res.output)
    }

    private fun handleInstallMagiskModuleUrl(context: Context, args: JSONObject): ActionResult {
        val url = args.optString("url", "").trim()
        if (!url.startsWith("https://")) {
            return ActionResult(false, "Invalid module URL", "")
        }
        val tmpZip = java.io.File("/data/local/tmp/watch_bt_module.zip")
        return try {
            val conn = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 60_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "WearBridge-WatchHook")
            }
            conn.inputStream.use { input ->
                tmpZip.outputStream().use { output -> input.copyTo(output) }
            }
            val res = execSu("magisk --install-module ${tmpZip.absolutePath}")
            tmpZip.delete()
            if (!res.ok) {
                ActionResult(false, "Module install failed: ${res.output}", res.output)
            } else {
                handleMagiskStatus(context)
            }
        } catch (t: Throwable) {
            tmpZip.delete()
            ActionResult(false, "Watch download failed (connect Wireless ADB or enable Watch Wi-Fi): ${t.message}", "")
        }
    }

    private fun handleLspStatus(): ActionResult {
        val script = buildString {
            append("LSP_DIR=\$(ls -d /data/adb/modules/*lsposed* /data/adb/modules/*vector* 2>/dev/null | head -n 1); ")
            append("LSP_VER=''; if [ -n \"\$LSP_DIR\" ] && [ ! -f \"\$LSP_DIR/disable\" ]; then ")
            append("LSP_VER=\$(grep -m1 '^version=' \"\$LSP_DIR/module.prop\" 2>/dev/null | cut -d= -f2-); ")
            append("echo \"LSP_INSTALLED=1\"; echo \"LSP_VER=\${LSP_VER:-active}\"; else echo \"LSP_INSTALLED=0\"; fi; ")
            append("if [ -x /data/adb/lspd/cli ]; then ")
            append("echo 'CLI_STATUS='; /data/adb/lspd/cli --json status 2>/dev/null || true; ")
            append("echo 'CLI_MODS='; MODS_JSON=\$(/data/adb/lspd/cli --json modules ls 2>/dev/null || true); echo \"\$MODS_JSON\"; ")
            append("for mp in \$(echo \"\$MODS_JSON\" | grep -oE '\"PACKAGE\":\"[^\"]+\"' | cut -d'\"' -f4); do ")
            append("echo \"CLI_SCOPE|\$mp|\$(/data/adb/lspd/cli --json scope ls \$mp 2>/dev/null | tr -d '\\n')\"; ")
            append("done; ")
            append("elif [ -f /data/adb/lspd/config/modules_config.db ] && command -v sqlite3 >/dev/null 2>&1; then ")
            append("sqlite3 /data/adb/lspd/config/modules_config.db \"SELECT 'MOD|' || mid || '|' || module_pkg_name || '|' || enabled FROM modules ORDER BY mid;\" 2>/dev/null || true; ")
            append("sqlite3 /data/adb/lspd/config/modules_config.db \"SELECT 'SCP|' || mid || '|' || app_pkg_name FROM scope WHERE user_id=0 ORDER BY mid,app_pkg_name;\" 2>/dev/null || true; ")
            append("fi")
        }
        val res = execSu(script)
        val rawText = res.output
        val lines = rawText.lines()
        var installed = lines.firstOrNull { it.startsWith("LSP_INSTALLED=") }?.substringAfter('=')?.trim() == "1"
        var ver = lines.firstOrNull { it.startsWith("LSP_VER=") }?.substringAfter('=')?.trim().orEmpty()
        val scopesByPkg = mutableMapOf<String, List<String>>()
        lines.filter { it.startsWith("CLI_SCOPE|") }.forEach { line ->
            val parts = line.split('|', limit = 3)
            if (parts.size == 3) {
                val mp = parts[1].trim()
                val arr = runCatching { JSONObject(parts[2]).optJSONArray("data") }.getOrNull()
                if (arr != null) {
                    scopesByPkg[mp] = buildList {
                        for (i in 0 until arr.length()) {
                            val item = arr.opt(i)
                            val pkgName = when (item) {
                                is String -> item.substringBefore('/').trim()
                                is JSONObject -> item.optString(
                                    "APP_PACKAGE",
                                    item.optString("PACKAGE", item.optString("packageName", "")),
                                ).substringBefore('/').trim()
                                else -> ""
                            }
                            if (pkgName.isNotEmpty()) add(pkgName)
                        }
                    }
                }
            }
        }
        val cliStatusBlock = rawText.substringAfter("CLI_STATUS=", "").substringBefore("CLI_MODS=", "").trim()
        if (cliStatusBlock.startsWith("{")) {
            val statusData = runCatching { JSONObject(cliStatusBlock).optJSONObject("data") }.getOrNull()
            if (statusData != null) {
                installed = true
                val fv = statusData.optString("Framework Version", "")
                if (fv.isNotBlank()) ver = fv
            }
        }
        val modsArr = JSONArray()
        val cliModsBlock = rawText.substringAfter("CLI_MODS=", "").substringBefore("CLI_SCOPE|", "").trim()
        if (cliModsBlock.startsWith("{")) {
            val arr = runCatching { JSONObject(cliModsBlock).optJSONArray("data") }.getOrNull()
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val m = arr.optJSONObject(i) ?: continue
                    val pkg = m.optString("PACKAGE", m.optString("APP_PACKAGE", "")).trim()
                    val uid = m.optInt("UID", i)
                    val enabled = m.optString("STATUS", "").equals("enabled", ignoreCase = true)
                    if (pkg.isNotEmpty()) {
                        modsArr.put(
                            JSONObject()
                                .put("mid", uid)
                                .put("packageName", pkg)
                                .put("enabled", enabled)
                                .put("scopes", JSONArray(scopesByPkg[pkg].orEmpty())),
                        )
                    }
                }
            }
        } else {
            val scopesByMid = mutableMapOf<Int, MutableList<String>>()
            lines.filter { it.startsWith("SCP|") }.forEach { line ->
                val parts = line.split('|')
                if (parts.size >= 3) {
                    val mid = parts[1].trim().toIntOrNull() ?: return@forEach
                    val pkg = parts[2].trim()
                    if (pkg.isNotEmpty()) scopesByMid.getOrPut(mid) { mutableListOf() }.add(pkg)
                }
            }
            lines.filter { it.startsWith("MOD|") }.forEach { line ->
                val parts = line.split('|')
                if (parts.size >= 4) {
                    val mid = parts[1].trim().toIntOrNull() ?: return@forEach
                    val pkg = parts[2].trim()
                    val enabled = parts[3].trim() == "1"
                    if (pkg.isNotEmpty()) {
                        modsArr.put(
                            JSONObject()
                                .put("mid", mid)
                                .put("packageName", pkg)
                                .put("enabled", enabled)
                                .put("scopes", JSONArray(scopesByMid[mid].orEmpty())),
                        )
                    }
                }
            }
        }
        val payload = JSONObject()
            .put("lspInstalled", installed)
            .put("lspVersion", ver)
            .put("modules", modsArr)
            .toString()
        val summary = if (installed) {
            "LSPosed $ver: ${modsArr.length()} modules (BT)"
        } else {
            "LSPosed / Vector not installed on watch"
        }
        return ActionResult(res.ok, summary, payload)
    }

    private fun handleLspSetModule(args: JSONObject): ActionResult {
        val pkg = args.optString("packageName", "").trim()
        if (!pkg.matches(Regex("[A-Za-z0-9._]+"))) return ActionResult(false, "Invalid module package", "")
        val en = if (args.optBoolean("enabled", true)) 1 else 0
        val verb = if (en == 1) "enable" else "disable"
        val res = execSu(
            "if [ -x /data/adb/lspd/cli ]; then /data/adb/lspd/cli modules $verb $pkg; " +
                "elif [ -f /data/adb/lspd/config/modules_config.db ] && command -v sqlite3 >/dev/null 2>&1; then " +
                "sqlite3 /data/adb/lspd/config/modules_config.db \"UPDATE modules SET enabled=$en WHERE module_pkg_name='$pkg';\"; " +
                "else echo 'NO_LSPD_DB_OR_CLI'; exit 1; fi",
        )
        if (!res.ok) return ActionResult(false, "Failed updating LSPosed module: ${res.output}", res.output)
        return handleLspStatus()
    }

    private fun handleLspSetScope(args: JSONObject): ActionResult {
        val modPkg = args.optString("modulePackage", "").trim()
        val targetPkg = args.optString("targetPackage", "").trim()
        val add = args.optBoolean("add", true)
        if (!modPkg.matches(Regex("[A-Za-z0-9._]+")) || !targetPkg.matches(Regex("[A-Za-z0-9._]+"))) {
            return ActionResult(false, "Invalid package name", "")
        }
        val cliVerb = if (add) "add" else "rm"
        val sql = if (add) {
            "INSERT OR IGNORE INTO scope(mid,app_pkg_name,user_id) SELECT mid,'$targetPkg',0 FROM modules WHERE module_pkg_name='$modPkg';"
        } else {
            "DELETE FROM scope WHERE app_pkg_name='$targetPkg' AND user_id=0 AND mid IN (SELECT mid FROM modules WHERE module_pkg_name='$modPkg');"
        }
        val res = execSu(
            "if [ -x /data/adb/lspd/cli ]; then /data/adb/lspd/cli scope $cliVerb $modPkg $targetPkg/0; " +
                "elif command -v sqlite3 >/dev/null 2>&1; then sqlite3 /data/adb/lspd/config/modules_config.db \"$sql\"; " +
                "else echo 'NO_LSPD_CLI_OR_SQLITE'; exit 1; fi",
        )
        if (!res.ok) return ActionResult(false, "Failed updating LSPosed scope: ${res.output}", res.output)
        return handleLspStatus()
    }

    fun installLocalApk(apkPath: String): ActionResult {
        val res = execSu("pm install -r -d -g ${shellQuote(apkPath)} 2>&1")
        return ActionResult(
            ok = res.ok && res.output.contains("Success", ignoreCase = true),
            summary = if (res.ok && res.output.contains("Success", ignoreCase = true)) {
                "Watch APK installed silently via WatchHook BT"
            } else {
                "Watch APK install failed: ${res.output}"
            },
            payload = res.output,
        )
    }

    fun installLocalMagiskModule(context: Context, zipPath: String): ActionResult {
        val res = execSu(
            "PATH=/debug_ramdisk:/sbin:/system_ext/bin:\$PATH; " +
                "chmod 0644 ${shellQuote(zipPath)} 2>/dev/null || true; " +
                "magisk --install-module ${shellQuote(zipPath)} 2>&1",
        )
        return if (!res.ok) {
            val reason = res.output.lines().lastOrNull { it.isNotBlank() }.orEmpty().ifBlank { "exit error" }
            ActionResult(false, "Module install failed: $reason", res.output)
        } else {
            handleMagiskStatus(context)
        }
    }

    private fun handleStageWebUi(
        context: Context,
        args: JSONObject,
        sourceNodeId: String?,
    ): ActionResult {
        val moduleId = args.optString("moduleId", "").trim()
        if (!moduleId.matches(Regex("[A-Za-z0-9._-]+"))) {
            return ActionResult(false, "Invalid module id", "")
        }
        val node = sourceNodeId?.takeIf { it.isNotBlank() }
            ?: return ActionResult(false, "Missing source node for WebUI channel", "")
        val tmpTar = File(context.cacheDir, "wb_webui_$moduleId.tar")
        val checkRes = execSu(
            "if [ -d \"/data/adb/modules/$moduleId/webroot\" ]; then " +
                "tar -C \"/data/adb/modules/$moduleId/webroot\" -cf ${shellQuote(tmpTar.absolutePath)} . 2>/dev/null && " +
                "chmod 0644 ${shellQuote(tmpTar.absolutePath)} && echo WEBUI_TAR_OK=1; " +
                "else echo WEBUI_TAR_NONE=1; fi",
        )
        if (checkRes.output.contains("WEBUI_TAR_NONE=1")) {
            tmpTar.delete()
            return ActionResult(true, "NO_CUSTOM_WEBROOT", JSONObject().put("moduleId", moduleId).put("builtIn", true).toString())
        }
        if (!tmpTar.isFile || tmpTar.length() == 0L) {
            tmpTar.delete()
            return ActionResult(false, "Failed archiving module webroot", checkRes.output)
        }
        return try {
            val channel = Tasks.await(
                Wearable.getChannelClient(context).openChannel(node, WatchHookConfig.PATH_CH_WEBUI + moduleId),
                10L,
                TimeUnit.SECONDS,
            )
            val outStream = Tasks.await(Wearable.getChannelClient(context).getOutputStream(channel), 10L, TimeUnit.SECONDS)
            FileInputStream(tmpTar).use { input -> outStream.use { output -> input.copyTo(output) } }
            runCatching { Tasks.await(Wearable.getChannelClient(context).close(channel), 3L, TimeUnit.SECONDS) }
            ActionResult(true, "Streamed WebUI for $moduleId over BT", JSONObject().put("moduleId", moduleId).toString())
        } catch (t: Throwable) {
            ActionResult(false, "WebUI BT stream failed: ${t.message ?: t.javaClass.simpleName}", "")
        } finally {
            tmpTar.delete()
        }
    }

    private fun handleExportAppIcons(
        context: Context,
        args: JSONObject,
        sourceNodeId: String?,
    ): ActionResult {
        val pm = context.packageManager
        val iconsDir = File(context.cacheDir, "wb_export_icons")
        iconsDir.mkdirs()
        val labelsObj = JSONObject()
        val installed = runCatching { pm.getInstalledApplications(0) }.getOrDefault(emptyList())
        for (ai in installed) {
            val pkg = ai.packageName ?: continue
            if (!pkg.matches(Regex("[A-Za-z0-9._-]+"))) continue
            val label = runCatching { pm.getApplicationLabel(ai).toString().trim() }.getOrDefault("")
            if (label.isNotEmpty()) labelsObj.put(pkg, label)
            val pngFile = File(iconsDir, "$pkg.png")
            if (!pngFile.isFile || args.optBoolean("force", false)) {
                runCatching {
                    val d = pm.getApplicationIcon(ai)
                    val bmp = drawableToScaledBitmap(d, 40)
                    FileOutputStream(pngFile).use { fos ->
                        bmp.compress(Bitmap.CompressFormat.PNG, 85, fos)
                    }
                    bmp.recycle()
                }
            }
        }
        File(iconsDir, "labels.json").writeText(labelsObj.toString(), StandardCharsets.UTF_8)
        val tmpTar = File(context.cacheDir, "wb_icons_pack.tar")
        val tarRes = execSu(
            "tar -C ${shellQuote(iconsDir.absolutePath)} -cf ${shellQuote(tmpTar.absolutePath)} . 2>/dev/null && " +
                "chmod 0644 ${shellQuote(tmpTar.absolutePath)} && cp -f ${shellQuote(tmpTar.absolutePath)} /data/local/tmp/wearbridge_icons.tar && " +
                "chmod 0644 /data/local/tmp/wearbridge_icons.tar && echo ICONS_TAR_OK=1",
        )
        val streamOverBt = args.optBoolean("stream", !sourceNodeId.isNullOrBlank())
        if (streamOverBt && !sourceNodeId.isNullOrBlank() && tmpTar.isFile && tmpTar.length() > 0L) {
            runCatching {
                val ch = Tasks.await(
                    Wearable.getChannelClient(context).openChannel(sourceNodeId, WatchHookConfig.PATH_CH_ICONS),
                    10L,
                    TimeUnit.SECONDS,
                )
                val out = Tasks.await(Wearable.getChannelClient(context).getOutputStream(ch), 10L, TimeUnit.SECONDS)
                FileInputStream(tmpTar).use { inp -> out.use { o -> inp.copyTo(o) } }
                runCatching { Tasks.await(Wearable.getChannelClient(context).close(ch), 3L, TimeUnit.SECONDS) }
            }
        }
        return ActionResult(
            ok = tarRes.ok && tarRes.output.contains("ICONS_TAR_OK=1"),
            summary = "Exported ${installed.size} watch app names & icons",
            payload = JSONObject().put("count", installed.size).toString(),
        )
    }

    private fun drawableToScaledBitmap(drawable: Drawable, sizePx: Int): Bitmap {
        if (drawable is BitmapDrawable && drawable.bitmap != null) {
            val src = drawable.bitmap
            return if (src.width == sizePx && src.height == sizePx) {
                src.copy(Bitmap.Config.ARGB_8888, false)
            } else {
                Bitmap.createScaledBitmap(src, sizePx, sizePx, true)
            }
        }
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        drawable.setBounds(0, 0, sizePx, sizePx)
        drawable.draw(canvas)
        return bmp
    }

    private fun handleToolkitCmd(context: Context, args: JSONObject): ActionResult {
        val wire = args.optString("command", "").trim()
        val payloadArgs = runCatching {
            val raw = args.optString("args", "")
            if (raw.isBlank()) JSONObject() else JSONObject(raw)
        }.getOrElse { JSONObject() }

        return when (wire) {
            "PACKAGE_MANAGE" -> handleToolkitPackageManage(payloadArgs)
            "FOTA_GUARD" -> {
                val act = payloadArgs.optString("action", "status")
                if (act == "status") {
                    val res = execSu("pm list packages -e com.wssyncmldm com.sec.android.soagent com.samsung.android.wearable.setupwizard.fota; echo ===DISABLED===; pm list packages -d com.wssyncmldm com.sec.android.soagent com.samsung.android.wearable.setupwizard.fota")
                    ActionResult(res.ok, "FOTA Guard status", res.output)
                } else {
                    handleToggleFota(JSONObject().put("block", act != "restore"))
                }
            }
            "NATIVE_APPS" -> {
                val act = payloadArgs.optString("action", "status")
                val pkg = payloadArgs.optString("pkg", "")
                val targets = listOf(
                    "com.samsung.android.watch.cameracontroller",
                    "com.samsung.android.watch.watchface.portrait",
                    "com.samsung.android.app.sreminder",
                )
                val cmd = when {
                    act == "status" -> targets.joinToString("; ") { p -> "echo \"$p=\$(pm list packages -e $p | wc -l)\"" }
                    act == "enable_all" -> targets.joinToString("; ") { p -> "pm enable $p 2>&1 || true" }
                    act == "enable" && pkg.matches(Regex("[A-Za-z0-9._]+")) -> "pm enable $pkg 2>&1"
                    else -> "echo UNKNOWN_ACTION"
                }
                val res = execSu(cmd)
                ActionResult(res.ok, "Native apps updated", res.output)
            }
            "SHM_TOOLKIT", "UNLOCK_SLEEP_APNEA" -> handleToolkitShm(wire, payloadArgs)
            "SHEALTH_LABS" -> handleToolkitSHealthLabs(payloadArgs)
            "POWER_OPTIMIZE" -> handleToolkitPowerOptimize(payloadArgs)
            "MODE_CONTROL" -> handleToolkitModeControl(payloadArgs)
            "SYSTEM_TWEAKS" -> handleToolkitSystemTweaks(context, payloadArgs)
            "DIAGNOSTICS" -> handleToolkitDiagnostics(payloadArgs)
            "CSC_SPOOF" -> handleToolkitCscSpoof(context, payloadArgs)
            else -> ActionResult(false, "Unsupported WatchHook toolkit command: $wire", "")
        }
    }

    private fun handleToolkitPackageManage(args: JSONObject): ActionResult {
        val action = args.optString("action", "list")
        val pkg = args.optString("pkg", "").trim()
        val protectedPkgs = setOf(
            "android", "com.android.systemui", "com.samsung.android.wearable.sysui",
            "com.google.android.gms", "com.google.android.wearable.app", "cn.com.nameidi.wearbridge",
        )
        val cmd = when (action) {
            "list" -> "echo ===ENABLED===; pm list packages -e --user 0 | sort; echo ===DISABLED===; pm list packages -d | sort"
            "debloat_safe" -> listOf(
                "com.sec.android.diagmonagent", "com.samsung.android.dqagent",
                "com.samsung.android.bixby.agent", "com.samsung.android.bixby.wakeup",
                "com.google.android.adservices.api",
            ).joinToString("; ") { p -> "pm path $p >/dev/null 2>&1 && pm disable-user --user 0 $p 2>&1 || true" }
            "restore_safe" -> listOf(
                "com.sec.android.diagmonagent", "com.samsung.android.dqagent",
                "com.samsung.android.bixby.agent", "com.samsung.android.bixby.wakeup",
                "com.google.android.adservices.api",
            ).joinToString("; ") { p -> "pm path $p >/dev/null 2>&1 && pm enable $p 2>&1 || true" }
            "disable", "enable", "uninstall" -> {
                if (!pkg.matches(Regex("[A-Za-z0-9._]+"))) return ActionResult(false, "Invalid package: $pkg", "")
                if (action != "enable" && pkg in protectedPkgs) {
                    return ActionResult(false, "Refused: $pkg is a core watch package", "")
                }
                when (action) {
                    "enable" -> "pm enable $pkg 2>&1"
                    "disable" -> "pm disable-user --user 0 $pkg 2>&1"
                    else -> "if ! pm path $pkg >/dev/null 2>&1; then echo 'Not installed on watch: $pkg'; exit 1; fi; " +
                        "(pm uninstall -k --user 0 $pkg 2>&1 || pm uninstall $pkg 2>&1)"
                }
            }
            else -> return ActionResult(false, "Unknown package action: $action", "")
        }
        val res = execSu(cmd)
        val failed = !res.ok || res.output.contains("Failure", ignoreCase = true) || res.output.contains("DELETE_FAILED", ignoreCase = true)
        val summary = when {
            action == "uninstall" && !failed -> "Uninstalled $pkg for user 0"
            action == "disable" && !failed -> "Froze $pkg"
            action == "enable" && !failed -> "Enabled $pkg"
            failed -> res.output.lines().firstOrNull { it.isNotBlank() } ?: "Package action failed"
            else -> "Package action '$action' completed"
        }
        return ActionResult(!failed, summary, res.output)
    }

    private fun handleToolkitShm(wire: String, args: JSONObject): ActionResult {
        val action = if (wire == "UNLOCK_SLEEP_APNEA") "unlock_apnea" else args.optString("action", "status")
        val shmPkg = "com.samsung.android.shealthmonitor"
        val cmd = when (action) {
            "status" ->
                "echo PKG=\$(pm path $shmPkg 2>/dev/null); " +
                    "echo HP_DEV_GLOBAL=\$(settings get global health_platform_developer_mode); " +
                    "echo HP_DEV_WEAR=\$(settings get global wear_health_platform_dev_mode); " +
                    "echo CSC=\$(getprop ro.csc.sales_code) BOOT_LOCKED=\$(getprop ro.boot.flash.locked); " +
                    "for f in /data/user/0/$shmPkg/shared_prefs/*.xml; do [ -f \"\$f\" ] || continue; " +
                    "echo \"--- \$(basename \"\$f\") ---\"; grep -E '<(boolean|int|long|string)' \"\$f\" 2>/dev/null | head -n 25; done"
            "unlock_all", "unlock_apnea" ->
                "dumpsys deviceidle whitelist +$shmPkg 2>/dev/null || true; " +
                    "pm grant $shmPkg android.permission.BODY_SENSORS 2>/dev/null || true; " +
                    "pm grant $shmPkg android.permission.BODY_SENSORS_BACKGROUND 2>/dev/null || true; " +
                    "settings put global health_platform_developer_mode 1 2>/dev/null || true; " +
                    "settings put secure health_platform_developer_mode 1 2>/dev/null || true; " +
                    "settings put global wear_health_platform_dev_mode 1 2>/dev/null || true; " +
                    "am force-stop $shmPkg 2>/dev/null || true; " +
                    "echo SHM_UNLOCKED=1"
            else ->
                "pm grant $shmPkg android.permission.BODY_SENSORS 2>/dev/null || true; " +
                    "am force-stop $shmPkg 2>/dev/null || true; echo SHM_ACTION=$action"
        }
        val res = execSu(cmd)
        return ActionResult(res.ok, "WatchHook SHM ($action) executed", res.output)
    }

    private fun handleToolkitSHealthLabs(args: JSONObject): ActionResult {
        val action = args.optString("action", "status")
        val pkg = "com.samsung.android.wear.shealth"
        val cmd = when (action) {
            "status" ->
                "echo SHEALTH=\$(pm path $pkg 2>/dev/null); " +
                    "echo HP_DEV_WEAR=\$(settings get global wear_health_platform_dev_mode); " +
                    "for f in /data/user/0/$pkg/shared_prefs/*.xml; do [ -f \"\$f\" ] || continue; " +
                    "case \"\$f\" in *Firebase*|*Analytics*|*firebase*) continue ;; esac; " +
                    "echo \"--- \$(basename \"\$f\") ---\"; grep -E '<(boolean|int|long|string)' \"\$f\" 2>/dev/null | head -n 30; done"
            else -> "settings put global wear_health_platform_dev_mode 1 2>/dev/null || true; " +
                "pm grant $pkg android.permission.BODY_SENSORS 2>/dev/null || true; " +
                "pm grant $pkg android.permission.ACTIVITY_RECOGNITION 2>/dev/null || true; " +
                "am force-stop $pkg 2>/dev/null || true; echo SHEALTH_LABS_APPLIED=1"
        }
        val res = execSu(cmd)
        return ActionResult(res.ok, "Samsung Health Labs ($action) applied", res.output)
    }

    private fun handleToolkitPowerOptimize(args: JSONObject): ActionResult {
        val action = args.optString("action", "audit")
        val cmd = when (action) {
            "audit" -> "dumpsys battery 2>/dev/null | head -n 25; echo ===DISABLED===; pm list packages -d | wc -l; echo ===FREEZER===; settings get global cached_apps_freezer"
            "apply_safe", "tune_doze" ->
                "settings put global wifi_scan_always_enabled 0; settings put global ble_scan_always_enabled 0; " +
                    "settings put global cached_apps_freezer enabled; echo SAFE_SAVER_APPLIED=1"
            "apply_deep" ->
                "settings put global wifi_scan_always_enabled 0; settings put global ble_scan_always_enabled 0; " +
                    "settings put global cached_apps_freezer enabled; " +
                    "settings put global device_idle_constants inactive_to=300000,light_after_inactive_to=60000,min_deep_maintenance_time=3600000; echo DEEP_SAVER_APPLIED=1"
            "restore_all" ->
                "settings delete global device_idle_constants 2>/dev/null || true; " +
                    "settings put global wifi_scan_always_enabled 1; settings put global ble_scan_always_enabled 1; echo POWER_RESTORED=1"
            else -> "echo POWER_OP=$action"
        }
        val res = execSu(cmd)
        return ActionResult(res.ok, "Power action ($action) completed", res.output)
    }

    private fun handleToolkitModeControl(args: JSONObject): ActionResult {
        val action = args.optString("action", "status")
        val value = args.optString("value", "")
        val on = value == "on" || value == "priority"
        val v = if (on) 1 else 0
        val cmd = when (action) {
            "status" -> "echo ZEN=\$(settings get global zen_mode); echo THEATER=\$(settings get global theater_mode_on); echo BEDTIME=\$(settings get global bedtime_mode_on); echo POWER_SAVE=\$(settings get global low_power)"
            "bedtime" -> "settings put global bedtime_mode_on $v; echo BEDTIME=$v"
            "theater" -> "settings put global theater_mode_on $v; echo THEATER=$v"
            "dnd" -> "cmd notification set_dnd ${if (on) "priority" else "off"}; echo DND=$on"
            "battery_saver" -> "settings put global low_power $v; echo LOW_POWER=$v"
            "water_lock" -> "settings put system clockwork_water_lock_state $v 2>/dev/null || true; echo WATER_LOCK=$v"
            "airplane" -> "cmd connectivity airplane-mode ${if (on) "enable" else "disable"} 2>/dev/null || settings put global airplane_mode_on $v"
            else -> return ActionResult(false, "Unknown mode action: $action", "")
        }
        val res = execSu(cmd)
        return ActionResult(res.ok, "Mode $action=$value applied", res.output)
    }

    private fun handleToolkitSystemTweaks(context: Context, args: JSONObject): ActionResult {
        return when (args.optString("action", "status")) {
            "status" -> {
                val res = execSu(
                    "echo ANIM=\$(settings get global animator_duration_scale); " +
                        "echo TIMEOUT=\$(settings get system screen_off_timeout); " +
                        "echo ADB_WIFI=\$(settings get global adb_wifi_enabled); " +
                        "echo ASSISTANT=\$(settings get secure assistant); " +
                        "echo VOICE_SVC=\$(settings get secure voice_interaction_service); " +
                        "echo GESTURE_ON=\$(settings get global setting_gesture_launch_on); " +
                        "echo GESTURE_APP=\$(settings get global setting_gesture_launch_app); " +
                        "echo HOME_2X=\$(settings get global setting_home_key_double_press); " +
                        "echo FONT_SCALE=\$(settings get system font_scale); " +
                        "echo TILT_WAKE=\$(settings get global ambient_tilt_to_wake); " +
                        "echo TOUCH_WAKE=\$(settings get global ambient_touch_to_wake); " +
                        "echo BEZEL_WAKE=\$(settings get global setting_wake_by_turning_bezel); " +
                        "echo TOUCH_SENS=\$(settings get system setting_touch_sensitivity_on); " +
                        "echo STAY_AWAKE=\$(settings get global stay_on_while_plugged_in); " +
                        "echo AUTO_RESUME=\$(settings get global wear_activity_auto_resume_timeout_ms); " +
                        "echo FREEZER=\$(settings get global cached_apps_freezer); " +
                        "wm density",
                )
                ActionResult(res.ok, "Watch system tweaks status", res.output)
            }
            "anim" -> handleSetTweaks(JSONObject().put("animScale", args.optString("scale", "0.5").toDoubleOrNull() ?: 0.5))
            "timeout" -> handleSetTweaks(JSONObject().put("screenTimeoutMs", args.optLong("ms", 30_000L)))
            "adb" -> handleEnableAdbWifi(context, JSONObject().put("enabled", args.optBoolean("enabled", true)))
            "density" -> handleSetTweaks(JSONObject().put("density", args.optString("dpi", "0").toIntOrNull() ?: 0))
            "assistant" -> {
                val comp = args.optString("component", "").trim()
                val res = if (comp.isBlank()) {
                    execSu("settings delete secure assistant 2>/dev/null || true; settings delete secure voice_interaction_service 2>/dev/null || true; echo ASSISTANT_CLEARED=1")
                } else {
                    execSu("settings put secure assistant ${shellQuote(comp)}; settings put secure voice_interaction_service ${shellQuote(comp)}; echo ASSISTANT=$comp")
                }
                ActionResult(res.ok, if (comp.isBlank()) "Wrist assistant cleared" else "Wrist assistant set to $comp", res.output)
            }
            "gesture" -> {
                val app = args.optString("launchApp", "").trim()
                val home2x = args.optString("homeDoublePress", "").trim()
                val res = if (home2x.isNotEmpty()) {
                    execSu("settings put global setting_home_key_double_press ${shellQuote(home2x)}; echo HOME_2X=$home2x")
                } else if (app.isBlank()) {
                    execSu("settings put global setting_gesture_launch_on 0; settings delete global setting_gesture_launch_app 2>/dev/null || true; echo GESTURE_CLEARED=1")
                } else {
                    execSu("settings put global setting_gesture_launch_on 1; settings put global setting_gesture_launch_app ${shellQuote(app)}; echo GESTURE_APP=$app")
                }
                ActionResult(res.ok, "Watch gesture binding updated", res.output)
            }
            "wrist" -> {
                val mute = args.optBoolean("muteOffBody", true)
                val res = execSu("settings put global mute_streams_affected ${if (mute) 1 else 0} 2>/dev/null || true; echo WRIST_MUTE=$mute")
                ActionResult(res.ok, "Wrist off-body mute=${if (mute) "ON" else "OFF"}", res.output)
            }
            "font" -> {
                val s = args.optString("scale", "1.0").toDoubleOrNull()?.coerceIn(0.7, 1.5) ?: 1.0
                val res = execSu("settings put system font_scale $s; settings put system device_font_scale $s; echo FONT_SCALE=$s")
                ActionResult(res.ok, "Font scale set to ${s}x", res.output)
            }
            "tilt_wake" -> {
                val v = if (args.optBoolean("enabled", true)) 1 else 0
                val res = execSu("settings put global ambient_tilt_to_wake $v; echo TILT_WAKE=$v")
                ActionResult(res.ok, "Raise wrist to wake=${if (v == 1) "ON" else "OFF"}", res.output)
            }
            "touch_wake" -> {
                val v = if (args.optBoolean("enabled", true)) 1 else 0
                val res = execSu("settings put global ambient_touch_to_wake $v; echo TOUCH_WAKE=$v")
                ActionResult(res.ok, "Touch screen to wake=${if (v == 1) "ON" else "OFF"}", res.output)
            }
            "bezel_wake" -> {
                val v = if (args.optBoolean("enabled", true)) 1 else 0
                val res = execSu("settings put global setting_wake_by_turning_bezel $v; echo BEZEL_WAKE=$v")
                ActionResult(res.ok, "Turn bezel to wake=${if (v == 1) "ON" else "OFF"}", res.output)
            }
            "touch_sensitivity" -> {
                val v = if (args.optBoolean("enabled", false)) 1 else 0
                val res = execSu("settings put system setting_touch_sensitivity_on $v; echo TOUCH_SENS=$v")
                ActionResult(res.ok, "Touch sensitivity=${if (v == 1) "ON" else "OFF"}", res.output)
            }
            "stay_awake" -> {
                val v = if (args.optBoolean("enabled", false)) 7 else 0
                val res = execSu("settings put global stay_on_while_plugged_in $v; echo STAY_AWAKE=$v")
                ActionResult(res.ok, "Stay awake while charging=${if (v > 0) "ON" else "OFF"}", res.output)
            }
            "auto_resume" -> {
                val ms = args.optLong("ms", 2147483647L)
                val res = execSu("settings put global wear_activity_auto_resume_timeout_ms $ms; settings put global wear_activity_auto_resume_timeout_set_by_user 1; echo AUTO_RESUME=$ms")
                ActionResult(res.ok, "Auto-resume timeout set to ${ms}ms", res.output)
            }
            else -> {
                val res = execSu("echo TWEAK=${args.optString("action")}")
                ActionResult(res.ok, "System tweak applied", res.output)
            }
        }
    }

    private fun handleToolkitDiagnostics(args: JSONObject): ActionResult {
        val action = args.optString("action", "snapshot")
        val cmd = when (action) {
            "snapshot" -> "echo MODEL=\$(getprop ro.product.model); echo BUILD=\$(getprop ro.build.display.id); echo CSC=\$(getprop ro.csc.sales_code); uptime; free -m"
            "logcat" -> "logcat -d -t ${args.optInt("lines", 150).coerceIn(20, 400)}"
            "prefs_list" -> {
                val pkg = args.optString("pkg", "com.samsung.android.wear.shealth").filter { it.isLetterOrDigit() || it == '.' }
                "for f in /data/user/0/$pkg/shared_prefs/*.xml; do [ -f \"\$f\" ] || continue; " +
                    "case \"\$f\" in *Firebase*|*Analytics*|*firebase*) continue ;; esac; " +
                    "echo \"=== \$(basename \"\$f\") ===\"; grep -E '<(boolean|int|long|string)' \"\$f\" 2>/dev/null | head -n 30; done"
            }
            else -> "echo DIAG=$action"
        }
        val res = execSu(cmd)
        return ActionResult(res.ok, "Diagnostics ($action) captured", res.output)
    }

    private fun handleOptimizeWatch(): ActionResult {
        val cmd = buildString {
            append("settings put global window_animation_scale 0.5; ")
            append("settings put global transition_animation_scale 0.5; ")
            append("settings put global animator_duration_scale 0.5; ")
            append("/system/bin/device_config set_sync_disabled_for_tests persistent 2>/dev/null || true; ")
            append("/system/bin/device_config put activity_manager max_phantom_processes 2147483647 2>/dev/null || true; ")
            append("settings put global settings_enable_monitor_phantom_procs false 2>/dev/null || true; ")
            append("settings put global wear_activity_auto_resume_timeout_ms 2147483647 2>/dev/null || true; ")
            append("settings put global wear_activity_auto_resume_timeout_set_by_user 1 2>/dev/null || true; ")
            append("settings put global wifi_scan_always_enabled 0 2>/dev/null || true; ")
            append("settings put global ble_scan_always_enabled 0 2>/dev/null || true; ")
            append("settings put global low_power_trigger_level 0 2>/dev/null || true; ")
            append("settings put global sys_storage_threshold_percentage 0 2>/dev/null || true; ")
            append("settings put global adb_enabled 1 2>/dev/null || true; ")
            append("settings put global adb_wifi_enabled 1 2>/dev/null || true; ")
            append("settings put global adb_allowed_connection_time 0 2>/dev/null || true; ")
            append("settings put global verifier_verify_adb_installs 0 2>/dev/null || true; ")
            append("for p in cn.com.nameidi.wearbridge com.samsung.android.watch.cameracontroller com.samsung.android.shealthmonitor com.samsung.android.wear.shealth com.gw4root.adbkeeper; do ")
            append("dumpsys deviceidle whitelist +\"\$p\" 2>/dev/null || true; ")
            append("am set-standby-bucket \"\$p\" active 2>/dev/null || true; done; ")
            append("pm grant com.gw4root.adbkeeper android.permission.WRITE_SECURE_SETTINGS 2>/dev/null || true; ")
            append("for b in com.samsung.slsi.telephony.silentlogging com.samsung.android.watch.runestone.app com.android.adservices.api com.android.federatedcompute.services com.android.ondevicepersonalization.services com.sec.android.app.personalization com.samsung.android.aircommandmanager; do ")
            append("pm path \"\$b\" >/dev/null 2>&1 && pm disable-user --user 0 \"\$b\" 2>/dev/null || true; done; ")
            append("chmod -Rf 771 /data/local/tmp 2>/dev/null || true; ")
            append("echo OPTIMIZE_OK=1")
        }
        val res = execSu(cmd)
        val ok = res.ok && res.output.contains("OPTIMIZE_OK=1")
        return ActionResult(
            ok = ok,
            summary = if (ok) "Watch optimized (0.5x anim, phantom procs off, Doze whitelist, telemetry frozen)" else "Watch optimize failed",
            payload = res.output,
        )
    }

    private fun handleToolkitCscSpoof(context: Context, args: JSONObject): ActionResult {
        val act = args.optString("action", "status")
        return when (act) {
            "status" -> {
                val res = execSu("echo SALES=\$(getprop ro.csc.sales_code); echo ISO=\$(getprop ro.csc.countryiso_code)")
                ActionResult(res.ok, "CSC status read", res.output)
            }
            "restore" -> handleSyncConfig(context, JSONObject().put("cscSpoofCode", "").put("restartTargets", true))
            else -> handleSyncConfig(
                context,
                JSONObject().put("cscSpoofCode", args.optString("salesCode", "XAA")).put("restartTargets", true),
            )
        }
    }

    private data class SuOutput(val ok: Boolean, val output: String)

    private fun execSu(command: String): SuOutput {
        return try {
            val proc = ProcessBuilder("su", "-c", command)
                .redirectErrorStream(true)
                .start()
            val text = BufferedReader(InputStreamReader(proc.inputStream, StandardCharsets.UTF_8)).use {
                it.readText()
            }.trim()
            val exit = proc.waitFor()
            SuOutput(exit == 0, text)
        } catch (t: Throwable) {
            SuOutput(false, t.message ?: t.javaClass.simpleName)
        }
    }

    private fun shellQuote(value: String): String =
        "'" + value.replace("'", "'\"'\"'") + "'"
}
