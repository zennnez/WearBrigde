package com.alfred.wearbridge.watchhook

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Allows ADB/root shell scripts and boot events to trigger [WatchHookActionExecutor] directly. */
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
                }
            } finally {
                pending.finish()
            }
        }, "WatchHook-Broadcast").start()
    }
}
