package com.alfred.wearbridge.watchhook

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Allows ADB/root shell scripts to trigger [WatchHookActionExecutor] directly. */
class WatchHookCommandReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != WatchHookConfig.ACTION_COMMAND) return
        val cmd = intent.getStringExtra("cmd") ?: return
        val args = intent.getStringExtra("args").orEmpty()
        val pending = goAsync()
        Thread({
            try {
                WatchHookActionExecutor.execute(context.applicationContext, cmd, args)
            } finally {
                pending.finish()
            }
        }, "WatchHook-Broadcast").start()
    }
}
