package com.alfred.wearbridge.watchhook

import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import org.json.JSONObject
import java.nio.charset.StandardCharsets

/**
 * Receives HMAC-SHA256 signed commands from the phone's WearBridge app over Wear OS Data Layer
 * (`/wearbridge/watchhook/cmd`) and sends structured responses on `/wearbridge/watchhook/ack`.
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
            WatchHookActionExecutor.execute(applicationContext, cmd, args)
        }

        val ackJson = JSONObject().apply {
            put("id", id)
            put("cmd", cmd)
            put("ok", result.ok)
            put("summary", result.summary)
            put("payload", result.payload)
            put("ts", System.currentTimeMillis())
        }.toString()

        Wearable.getMessageClient(applicationContext)
            .sendMessage(
                messageEvent.sourceNodeId,
                WatchHookConfig.PATH_ACK,
                ackJson.toByteArray(StandardCharsets.UTF_8),
            )
    }
}
