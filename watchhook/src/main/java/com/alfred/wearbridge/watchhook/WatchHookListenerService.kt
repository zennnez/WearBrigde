package com.alfred.wearbridge.watchhook

import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.ChannelClient
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import org.json.JSONObject
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

/**
 * Receives HMAC-SHA256 signed commands (`/wearbridge/watchhook/cmd`) and ChannelClient APK /
 * Magisk module uploads (`/wearbridge/watchhook/ch/...`) from the phone's WearBridge app.
 */
class WatchHookListenerService : WearableListenerService() {

    override fun onMessageReceived(messageEvent: MessageEvent) {
        if (messageEvent.path != WatchHookConfig.PATH_CMD) return
        val raw = messageEvent.data.toString(StandardCharsets.UTF_8)
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return

        val id = obj.optString("id", "")
        val cmd = obj.optString("cmd", "")
        val args = obj.optString("args", "")
        val ts = obj.optLong("ts", 0L)
        val sig = obj.optString("sig", "")

        val verified = WatchHookConfig.verifyMessage(id, cmd, args, ts, sig)
        val result = if (!verified) {
            WatchHookActionExecutor.ActionResult(
                ok = false,
                summary = "WatchHook auth signature rejected",
                payload = "",
            )
        } else {
            WatchHookActionExecutor.execute(
                context = applicationContext,
                cmd = cmd,
                argsJson = args,
                sourceNodeId = messageEvent.sourceNodeId,
            )
        }

        sendAck(
            nodeId = messageEvent.sourceNodeId,
            id = id,
            cmd = cmd,
            ok = result.ok,
            summary = result.summary,
            payload = result.payload,
        )
    }

    override fun onChannelOpened(channel: ChannelClient.Channel) {
        val path = channel.path
        if (!path.startsWith(WatchHookConfig.PATH_CH_APK) && !path.startsWith(WatchHookConfig.PATH_CH_MODULE)) {
            return
        }
        val isModule = path.startsWith(WatchHookConfig.PATH_CH_MODULE)
        val metaRaw = path.removePrefix(
            if (isModule) WatchHookConfig.PATH_CH_MODULE else WatchHookConfig.PATH_CH_APK,
        )
        val transferId = metaRaw.substringBefore('|').ifBlank { "upload" }
        val channelClient = Wearable.getChannelClient(applicationContext)
        val destFile = File(
            applicationContext.cacheDir,
            if (isModule) "wh_mod_$transferId.zip" else "wh_apk_$transferId.apk",
        )
        try {
            val stream = Tasks.await(channelClient.getInputStream(channel), 20L, TimeUnit.SECONDS)
            stream.use { input ->
                destFile.outputStream().use { output -> input.copyTo(output) }
            }
            val result = if (isModule) {
                WatchHookActionExecutor.installLocalMagiskModule(applicationContext, destFile.absolutePath)
            } else {
                WatchHookActionExecutor.installLocalApk(destFile.absolutePath)
            }
            sendAck(
                nodeId = channel.nodeId,
                id = transferId,
                cmd = if (isModule) "CHANNEL_INSTALL_MODULE" else "CHANNEL_INSTALL_APK",
                ok = result.ok,
                summary = result.summary,
                payload = result.payload,
            )
        } catch (t: Throwable) {
            sendAck(
                nodeId = channel.nodeId,
                id = transferId,
                cmd = if (isModule) "CHANNEL_INSTALL_MODULE" else "CHANNEL_INSTALL_APK",
                ok = false,
                summary = "WatchHook BT receive failed: ${t.message ?: t.javaClass.simpleName}",
                payload = "",
            )
        } finally {
            destFile.delete()
            runCatching { Tasks.await(channelClient.close(channel), 3L, TimeUnit.SECONDS) }
        }
    }

    private fun sendAck(
        nodeId: String,
        id: String,
        cmd: String,
        ok: Boolean,
        summary: String,
        payload: String,
    ) {
        val ackJson = JSONObject().apply {
            put("id", id)
            put("cmd", cmd)
            put("ok", ok)
            put("summary", summary)
            put("payload", payload)
            put("ts", System.currentTimeMillis())
        }.toString()

        Wearable.getMessageClient(applicationContext)
            .sendMessage(
                nodeId,
                WatchHookConfig.PATH_ACK,
                ackJson.toByteArray(StandardCharsets.UTF_8),
            )
    }
}
