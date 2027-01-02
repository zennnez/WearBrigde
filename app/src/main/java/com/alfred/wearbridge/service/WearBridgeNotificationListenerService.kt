package com.alfred.wearbridge.service

import android.app.Notification
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.alfred.wearbridge.WearBridgeApp
import com.alfred.wearbridge.core.contract.PackageNames
import org.json.JSONArray
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Mirrors phone notifications (with actions & [RemoteInput] inline reply metadata) to WatchHook
 * over Wear OS Data Layer (`NOTIF_POST` / `NOTIF_DISMISS`), and invokes cached reply/action/dismiss
 * intents when WatchHook sends user responses back from the watch.
 */
class WearBridgeNotificationListenerService : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        instanceRef = WeakReference(this)
    }

    override fun onListenerDisconnected() {
        if (instanceRef?.get() === this) {
            instanceRef = null
        }
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val notif = sbn?.notification ?: return
        val pkg = sbn.packageName ?: return
        if (pkg == PackageNames.MODULE || pkg == applicationContext.packageName) return
        if ((notif.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return

        val app = runCatching { WearBridgeApp.from(applicationContext) }.getOrNull() ?: return
        if (!app.watchHookBridgeRepository.state.value.mirrorPhoneNotifications) return

        val category = notif.category.orEmpty()
        val isCall = category == Notification.CATEGORY_CALL
        val isAlarm = category == Notification.CATEGORY_ALARM
        val isMsg = category == Notification.CATEGORY_MESSAGE ||
            notif.extras.containsKey(Notification.EXTRA_MESSAGES)
        if (sbn.isOngoing && !isCall && !isAlarm && !isMsg) return

        val extras = notif.extras ?: Bundle.EMPTY
        val pm = applicationContext.packageManager
        val appName = runCatching {
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString().trim()
        }.getOrDefault("").ifBlank { pkg.substringAfterLast('.') }

        val title = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()
            ?: extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
            ?: appName

        val text = extractNotificationText(extras, notif)
        if (title.isBlank() && text.isBlank()) return

        val actionsJson = JSONArray()
        val cachedActions = notif.actions?.toList().orEmpty()
        cachedActions.forEachIndexed { idx, action ->
            val label = action.title?.toString()?.trim().orEmpty()
            if (label.isEmpty()) return@forEachIndexed
            val ri = action.remoteInputs?.firstOrNull()
            val choicesArr = JSONArray()
            ri?.choices?.take(5)?.forEach { c ->
                val s = c?.toString()?.trim().orEmpty()
                if (s.isNotEmpty()) choicesArr.put(s)
            }
            actionsJson.put(
                JSONObject()
                    .put("i", idx)
                    .put("label", label.take(28))
                    .put("reply", ri != null)
                    .put("choices", choicesArr),
            )
        }

        val key = sbn.key
        cachedNotifs[key] = CachedNotif(
            key = key,
            pkg = pkg,
            actions = cachedActions,
            dismissible = sbn.isClearable,
        )
        if (cachedNotifs.size > 80) {
            val firstKey = cachedNotifs.keys.firstOrNull()
            if (firstKey != null && firstKey != key) cachedNotifs.remove(firstKey)
        }

        val catTag = when {
            isCall -> "call"
            isAlarm -> "alarm"
            isMsg -> "msg"
            else -> "def"
        }
        val payload = JSONObject()
            .put("id", key)
            .put("pkg", pkg)
            .put("app", appName.take(40))
            .put("title", title.take(120))
            .put("text", text.take(500))
            .put("cat", catTag)
            .put("dismissible", sbn.isClearable)
            .put("ts", sbn.postTime)
            .put("actions", actionsJson)
            .toString()

        relayExecutor.execute {
            app.watchHookBridgeRepository.sendCommandOverDataLayer("NOTIF_POST", payload)
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        val key = sbn?.key ?: return
        cachedNotifs.remove(key)
        val app = runCatching { WearBridgeApp.from(applicationContext) }.getOrNull() ?: return
        if (!app.watchHookBridgeRepository.state.value.mirrorPhoneNotifications) return
        val payload = JSONObject().put("id", key).toString()
        relayExecutor.execute {
            app.watchHookBridgeRepository.sendCommandOverDataLayer("NOTIF_DISMISS", payload)
        }
    }

    private fun extractNotificationText(extras: Bundle, notif: Notification): String {
        val messages = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N) {
            @Suppress("DEPRECATION")
            extras.getParcelableArray(Notification.EXTRA_MESSAGES)
        } else {
            null
        }
        if (messages != null && messages.isNotEmpty()) {
            val lines = messages.takeLast(3).mapNotNull { item ->
                val b = item as? Bundle ?: return@mapNotNull null
                val sender = b.getCharSequence("sender")?.toString()?.trim().orEmpty()
                val body = b.getCharSequence("text")?.toString()?.trim().orEmpty()
                when {
                    body.isEmpty() -> null
                    sender.isNotEmpty() -> "$sender: $body"
                    else -> body
                }
            }
            if (lines.isNotEmpty()) return lines.joinToString("\n")
        }
        return extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim()
            ?: extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim()
            ?: extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim()
            ?: notif.tickerText?.toString()?.trim()
            ?: ""
    }

    private data class CachedNotif(
        val key: String,
        val pkg: String,
        val actions: List<Notification.Action>,
        val dismissible: Boolean,
    )

    companion object {
        private val relayExecutor = Executors.newSingleThreadExecutor()
        private val cachedNotifs = ConcurrentHashMap<String, CachedNotif>()
        @Volatile
        private var instanceRef: WeakReference<WearBridgeNotificationListenerService>? = null

        fun isPermissionGranted(context: Context): Boolean {
            val flat = Settings.Secure.getString(
                context.contentResolver,
                "enabled_notification_listeners",
            ).orEmpty()
            val expected = ComponentName(context, WearBridgeNotificationListenerService::class.java)
            return flat.split(':').any { ComponentName.unflattenFromString(it) == expected }
        }

        fun componentName(context: Context): String =
            ComponentName(context, WearBridgeNotificationListenerService::class.java).flattenToString()

        fun handleWatchNotifAction(context: Context, rawJson: String) {
            val obj = runCatching { JSONObject(rawJson) }.getOrNull() ?: return
            val op = obj.optString("op", "")
            val key = obj.optString("id", "")
            if (key.isBlank()) return

            when (op) {
                "dismiss" -> {
                    runCatching { instanceRef?.get()?.cancelNotification(key) }
                    cachedNotifs.remove(key)
                }

                "reply", "action" -> {
                    val cached = cachedNotifs[key] ?: return
                    val idx = obj.optInt("actionIndex", 0)
                    val action = cached.actions.getOrNull(idx) ?: return
                    val pi = action.actionIntent ?: return
                    runCatching {
                        val fillIn = Intent()
                        if (op == "reply") {
                            val replyText = obj.optString("replyText", "")
                            val inputs = action.remoteInputs
                            if (!inputs.isNullOrEmpty() && replyText.isNotEmpty()) {
                                val results = Bundle().apply {
                                    for (ri in inputs) {
                                        putCharSequence(ri.resultKey, replyText)
                                    }
                                }
                                RemoteInput.addResultsToIntent(inputs, fillIn, results)
                            }
                        }
                        pi.send(context.applicationContext, 0, fillIn)
                    }
                }
            }
        }
    }
}
