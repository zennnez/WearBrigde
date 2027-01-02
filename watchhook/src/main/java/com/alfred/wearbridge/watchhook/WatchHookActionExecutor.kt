package com.alfred.wearbridge.watchhook

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets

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

    fun execute(context: Context, cmd: String, argsJson: String): ActionResult {
        val args = runCatching {
            if (argsJson.isBlank()) JSONObject() else JSONObject(argsJson)
        }.getOrElse { JSONObject() }

        return when (cmd) {
            "PING", "GET_STATUS" -> handleGetStatus(context)
            "SYNC_CONFIG" -> handleSyncConfig(context, args)
            "SET_PAYMENT_APP" -> handleSetPaymentApp(context, args)
            "PREP_CAMERA" -> handlePrepCamera()
            "TOGGLE_FOTA" -> handleToggleFota(args)
            "SET_MODE" -> handleSetMode(args)
            "SET_TWEAKS" -> handleSetTweaks(args)
            "RUN_SHELL" -> handleRunShell(args)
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

    private fun handleGetStatus(context: Context): ActionResult {
        val cfg = WatchHookConfig.loadLocal(context)
        val out = execSu(
            "echo ROOT=\$(id -u); " +
                "echo MAGISK=\$(magisk -v 2>/dev/null || echo none); " +
                "echo DEF_PAY=\$(settings get secure nfc_payment_default_component 2>/dev/null); " +
                "echo WALLET_ROLE=\$(cmd role get-role-holders android.app.role.WALLET 2>/dev/null | tr '\n' ' '); " +
                "echo NFC=\$(settings get global nfc_on 2>/dev/null); " +
                "echo HCE_LIST=; pm query-services --brief -a android.nfc.cardemulation.action.HOST_APDU_SERVICE 2>/dev/null | grep '/' || true; " +
                "echo FOTA=\$(pm list packages -d com.wssyncmldm 2>/dev/null | wc -l)",
        )
        val lines = out.output.lines()
        val isRoot = lines.firstOrNull { it.startsWith("ROOT=") }?.substringAfter('=')?.trim() == "0"
        val magisk = lines.firstOrNull { it.startsWith("MAGISK=") }?.substringAfter('=')?.trim().orEmpty()
        val defPay = lines.firstOrNull { it.startsWith("DEF_PAY=") }?.substringAfter('=')?.trim().orEmpty()
        val walletRole = lines.firstOrNull { it.startsWith("WALLET_ROLE=") }?.substringAfter('=')?.trim().orEmpty()
        val nfcOn = lines.firstOrNull { it.startsWith("NFC=") }?.substringAfter('=')?.trim() == "1"
        val fotaDisabled = lines.firstOrNull { it.startsWith("FOTA=") }?.substringAfter('=')?.trim() == "1"
        val hceList = lines.map { it.trim() }.filter { it.contains('/') && !it.startsWith("DEF_PAY=") }

        val payload = JSONObject().apply {
            put("moduleActive", WatchHookActivity.isModuleActive())
            put("rootActive", isRoot)
            put("magiskVersion", magisk)
            put("defaultPaymentComponent", defPay)
            put("walletRoleHolders", walletRole)
            put("nfcOn", nfcOn)
            put("fotaBlocked", fotaDisabled)
            put("hceServices", JSONArray(hceList))
            put("config", JSONObject(cfg.toJsonString()))
        }.toString()
        val summary = "WatchHook ${if (WatchHookActivity.isModuleActive()) "Active" else "Installed"} · Root=${if (isRoot) "ON" else "OFF"} · Pay=${defPay.substringBefore('/').ifBlank { "none" }}"
        return ActionResult(true, summary, payload)
    }

    private fun handleSyncConfig(context: Context, args: JSONObject): ActionResult {
        val current = WatchHookConfig.loadLocal(context)
        val updated = WatchHookConfig(
            unlockCameraController = args.optBoolean("unlockCameraController", current.unlockCameraController),
            spoofLockedBootloader = args.optBoolean("spoofLockedBootloader", current.spoofLockedBootloader),
            unlockWatchShm = args.optBoolean("unlockWatchShm", current.unlockWatchShm),
            spoofManufacturerSamsung = args.optBoolean("spoofManufacturerSamsung", current.spoofManufacturerSamsung),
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
                modulesArr.put(
                    JSONObject()
                        .put("id", id)
                        .put("name", parts[2].trim().ifEmpty { id })
                        .put("version", parts[3].trim())
                        .put("enabled", enabled)
                        .put("pendingRemove", parts[5].trim() == "1")
                        .put("hasWebUi", parts.getOrNull(6)?.trim() == "1"),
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
