package com.alfred.wearbridge

import com.google.android.gms.wearable.ChannelClient
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService

/** Receives Wear OS Data Layer messages and channels from the DirtyFrag watch plugin and WatchHook module. */
class WatchPluginListenerService : WearableListenerService() {
    override fun onMessageReceived(event: MessageEvent) {
        val path = event.path ?: return
        val container = runCatching { WearBridgeApp.from(applicationContext) }.getOrNull() ?: return
        if (path.startsWith("/wearbridge/watchhook")) {
            container.watchHookBridgeRepository.onMessage(
                nodeId = event.sourceNodeId,
                path = path,
                data = event.data,
            )
            return
        }
        container.watchPluginRepository.onMessage(
            nodeId = event.sourceNodeId,
            path = path,
            data = event.data,
        )
    }

    override fun onChannelOpened(channel: ChannelClient.Channel) {
        val path = channel.path
        if (!path.startsWith("/wearbridge/watchhook")) return
        val container = runCatching { WearBridgeApp.from(applicationContext) }.getOrNull() ?: return
        container.watchHookBridgeRepository.onChannelOpened(channel)
    }
}
