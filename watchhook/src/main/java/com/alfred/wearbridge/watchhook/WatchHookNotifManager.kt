package com.alfred.wearbridge.watchhook

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Build
import com.google.android.gms.wearable.Wearable
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Mirrors incoming phone notifications on the watch (`NotificationManager`) with native Wear OS
 * inline [RemoteInput] reply + action buttons + dismiss synchronization back to the phone.
 */
object WatchHookNotifManager {

    data class NotifAction(
        val index: Int,
        val label: String,
        val isReply: Boolean,
        val choices: List<String>,
    )

    data class MirroredNotif(
        val id: String,
        val pkg: String,
        val appName: String,
        val title: String,
        val text: String,
        val category: String,
        val dismissible: Boolean,
        val ts: Long,
        val actions: List<NotifAction>,
    )

    const val ACTION_NOTIF_REPLY = "cn.com.nameidi.wearbridge.watchhook.ACTION_NOTIF_REPLY"
    const val ACTION_NOTIF_DISMISS = "cn.com.nameidi.wearbridge.watchhook.ACTION_NOTIF_DISMISS"
    const val ACTION_NOTIF_BTN = "cn.com.nameidi.wearbridge.watchhook.ACTION_NOTIF_BTN"
    const val EXTRA_NOTIF_ID = "notif_id"
    const val EXTRA_ACTION_IDX = "action_idx"
    const val EXTRA_NOTIFY_INT_ID = "notify_int_id"
    const val KEY_REPLY_TEXT = "wb_reply_text"

    private const val CHANNEL_MSG = "wb_phone_msg_v2"
    private const val CHANNEL_DEFAULT = "wb_phone_default_v2"
    private const val NOTIF_TAG = "wb_phone"
    private val recentInbox = CopyOnWriteArrayList<MirroredNotif>()
    @Volatile
    var lastPhoneNodeId: String = ""

    fun recentNotifications(): List<MirroredNotif> = recentInbox.toList()

    fun handleNotifPost(context: Context, obj: JSONObject, sourceNodeId: String?) {
        if (!sourceNodeId.isNullOrBlank()) lastPhoneNodeId = sourceNodeId
        val id = obj.optString("id", "").trim()
        if (id.isEmpty()) return
        val pkg = obj.optString("pkg", "")
        val appName = obj.optString("app", pkg.substringAfterLast('.'))
        val title = obj.optString("title", appName)
        val text = obj.optString("text", "")
        val cat = obj.optString("cat", "def")
        val dismissible = obj.optBoolean("dismissible", true)
        val ts = obj.optLong("ts", System.currentTimeMillis())

        val actionsArr = obj.optJSONArray("actions")
        val actions = buildList {
            if (actionsArr != null) {
                for (i in 0 until actionsArr.length()) {
                    val a = actionsArr.optJSONObject(i) ?: continue
                    val choicesArr = a.optJSONArray("choices")
                    val choices = buildList {
                        if (choicesArr != null) {
                            for (j in 0 until choicesArr.length()) {
                                val c = choicesArr.optString(j).trim()
                                if (c.isNotEmpty()) add(c)
                            }
                        }
                    }
                    add(
                        NotifAction(
                            index = a.optInt("i", i),
                            label = a.optString("label", "Reply").ifBlank { "Reply" },
                            isReply = a.optBoolean("reply", false),
                            choices = choices,
                        ),
                    )
                }
            }
        }

        val item = MirroredNotif(
            id = id,
            pkg = pkg,
            appName = appName,
            title = title,
            text = text,
            category = cat,
            dismissible = dismissible,
            ts = ts,
            actions = actions,
        )
        recentInbox.removeAll { it.id == id }
        recentInbox.add(0, item)
        while (recentInbox.size > 20) {
            recentInbox.removeAt(recentInbox.lastIndex)
        }
        postWearNotification(context, item)
    }

    fun handleNotifDismiss(context: Context, obj: JSONObject) {
        val id = obj.optString("id", "").trim()
        if (id.isEmpty()) return
        recentInbox.removeAll { it.id == id }
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        nm.cancel(NOTIF_TAG, id.hashCode())
        nm.cancel(id.hashCode())
    }

    fun sendNotifActionToPhone(
        context: Context,
        op: String,
        notifId: String,
        actionIndex: Int = 0,
        replyText: String = "",
    ) {
        val payload = JSONObject()
            .put("op", op)
            .put("id", notifId)
            .put("actionIndex", actionIndex)
            .put("replyText", replyText)
            .toString()
            .toByteArray(StandardCharsets.UTF_8)

        val msgClient = Wearable.getMessageClient(context.applicationContext)
        val target = lastPhoneNodeId
        if (target.isNotBlank()) {
            msgClient.sendMessage(target, WatchHookConfig.PATH_NOTIF_ACTION, payload)
        } else {
            Thread {
                runCatching {
                    val nodes = com.google.android.gms.tasks.Tasks.await(
                        Wearable.getNodeClient(context.applicationContext).connectedNodes,
                    )
                    nodes.forEach { n ->
                        msgClient.sendMessage(n.id, WatchHookConfig.PATH_NOTIF_ACTION, payload)
                    }
                }
            }.start()
        }
        if (op == "dismiss" || op == "reply") {
            recentInbox.removeAll { it.id == notifId }
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.cancel(NOTIF_TAG, notifId.hashCode())
            nm?.cancel(notifId.hashCode())
        }
    }

    private fun postWearNotification(context: Context, item: MirroredNotif) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val high = item.category == "msg" || item.category == "call" || item.category == "alarm"
        val channelId = if (high) CHANNEL_MSG else CHANNEL_DEFAULT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val vib = longArrayOf(0L, 180L, 80L, 180L)
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_MSG,
                    "Phone Messages & Calls",
                    NotificationManager.IMPORTANCE_HIGH,
                ).apply {
                    enableVibration(true)
                    vibrationPattern = vib
                    setShowBadge(true)
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                },
            )
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_DEFAULT,
                    "Phone Notifications",
                    NotificationManager.IMPORTANCE_HIGH,
                ).apply {
                    enableVibration(true)
                    vibrationPattern = vib
                    setShowBadge(true)
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                },
            )
        }

        val intId = item.id.hashCode()
        val openIntent = PendingIntent.getActivity(
            context,
            intId,
            Intent(context, WatchHookActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val dismissIntent = PendingIntent.getBroadcast(
            context,
            intId xor 0x1111,
            Intent(context, WatchHookCommandReceiver::class.java).apply {
                action = ACTION_NOTIF_DISMISS
                putExtra(EXTRA_NOTIF_ID, item.id)
                putExtra(EXTRA_NOTIFY_INT_ID, intId)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(context, channelId)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(context)
        }
        val notifCategory = when (item.category) {
            "call" -> Notification.CATEGORY_CALL
            "alarm" -> Notification.CATEGORY_ALARM
            else -> Notification.CATEGORY_MESSAGE
        }
        builder
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle("${item.appName} · ${item.title}")
            .setContentText(item.text.ifBlank { item.title })
            .setStyle(Notification.BigTextStyle().bigText(item.text.ifBlank { item.title }))
            .setSubText(item.appName)
            .setCategory(notifCategory)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setLocalOnly(true)
            .setDefaults(Notification.DEFAULT_ALL)
            .setWhen(item.ts)
            .setShowWhen(true)
            .setContentIntent(openIntent)
            .setDeleteIntent(dismissIntent)
            .setAutoCancel(true)
            .extend(Notification.WearableExtender())
        @Suppress("DEPRECATION")
        builder.setPriority(Notification.PRIORITY_HIGH)

        for (act in item.actions.take(3)) {
            val reqCode = intId xor (act.index + 0x2000)
            if (act.isReply) {
                val choices = (act.choices.ifEmpty { listOf("Ok", "Yes", "On my way", "Call you later") })
                    .map { it as CharSequence }
                    .toTypedArray()
                val remoteInput = RemoteInput.Builder(KEY_REPLY_TEXT)
                    .setLabel(act.label)
                    .setChoices(choices)
                    .setAllowFreeFormInput(true)
                    .build()
                val replyPi = PendingIntent.getBroadcast(
                    context,
                    reqCode,
                    Intent(context, WatchHookCommandReceiver::class.java).apply {
                        action = ACTION_NOTIF_REPLY
                        putExtra(EXTRA_NOTIF_ID, item.id)
                        putExtra(EXTRA_ACTION_IDX, act.index)
                        putExtra(EXTRA_NOTIFY_INT_ID, intId)
                    },
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                )
                builder.addAction(
                    Notification.Action.Builder(null, act.label, replyPi)
                        .addRemoteInput(remoteInput)
                        .setAllowGeneratedReplies(true)
                        .build(),
                )
            } else {
                val btnPi = PendingIntent.getBroadcast(
                    context,
                    reqCode,
                    Intent(context, WatchHookCommandReceiver::class.java).apply {
                        action = ACTION_NOTIF_BTN
                        putExtra(EXTRA_NOTIF_ID, item.id)
                        putExtra(EXTRA_ACTION_IDX, act.index)
                        putExtra(EXTRA_NOTIFY_INT_ID, intId)
                    },
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
                builder.addAction(Notification.Action.Builder(null, act.label, btnPi).build())
            }
        }

        runCatching { nm.notify(NOTIF_TAG, intId, builder.build()) }
    }
}
