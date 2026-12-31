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
                "dumpsys deviceidle whitelist +cn.com.nameidi.wearbridge.watchhook 2>/dev/null || true; " +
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
