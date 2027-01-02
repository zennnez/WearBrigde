package com.alfred.wearbridge.watchhook

import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Handles ADB/root broadcasts, boot events, and Wear OS mirrored notification replies/actions. */
class WatchHookCommandReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val pending = goAsync()
        Thread({
            try {
                val appCtx = context.applicationContext
                when (action) {
                    Intent.ACTION_BOOT_COMPLETED,
                    Intent.ACTION_MY_PACKAGE_REPLACED,
                    -> {
                        val cfg = WatchHookConfig.loadLocal(appCtx)
                        if (cfg.adbWifiEnabled) {
                            WatchHookActionExecutor.execute(appCtx, "ENABLE_ADB_WIFI", "{\"enabled\":true}")
                        }
                        WatchHookActionExecutor.execute(appCtx, "SYNC_CONFIG", "{}")
                    }

                    WatchHookConfig.ACTION_COMMAND -> {
                        val cmd = intent.getStringExtra("cmd") ?: return@Thread
                        val args = intent.getStringExtra("args").orEmpty()
                        WatchHookActionExecutor.execute(appCtx, cmd, args)
                    }

                    WatchHookNotifManager.ACTION_NOTIF_REPLY -> {
                        val id = intent.getStringExtra(WatchHookNotifManager.EXTRA_NOTIF_ID).orEmpty()
                        val idx = intent.getIntExtra(WatchHookNotifManager.EXTRA_ACTION_IDX, 0)
                        val reply = RemoteInput.getResultsFromIntent(intent)
                            ?.getCharSequence(WatchHookNotifManager.KEY_REPLY_TEXT)
                            ?.toString()
                            .orEmpty()
                        if (id.isNotBlank() && reply.isNotEmpty()) {
                            WatchHookNotifManager.sendNotifActionToPhone(appCtx, "reply", id, idx, reply)
                        }
                    }

                    WatchHookNotifManager.ACTION_NOTIF_BTN -> {
                        val id = intent.getStringExtra(WatchHookNotifManager.EXTRA_NOTIF_ID).orEmpty()
                        val idx = intent.getIntExtra(WatchHookNotifManager.EXTRA_ACTION_IDX, 0)
                        if (id.isNotBlank()) {
                            WatchHookNotifManager.sendNotifActionToPhone(appCtx, "action", id, idx)
                        }
                    }

                    WatchHookNotifManager.ACTION_NOTIF_DISMISS -> {
                        val id = intent.getStringExtra(WatchHookNotifManager.EXTRA_NOTIF_ID).orEmpty()
                        if (id.isNotBlank()) {
                            WatchHookNotifManager.sendNotifActionToPhone(appCtx, "dismiss", id)
                        }
                    }
                }
            } finally {
                pending.finish()
            }
        }, "WatchHook-Broadcast").start()
    }
}
