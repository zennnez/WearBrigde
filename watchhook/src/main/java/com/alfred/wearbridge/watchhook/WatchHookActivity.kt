package com.alfred.wearbridge.watchhook

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject

/** Wear OS companion activity displaying LSPosed/Root status and mirrored Phone Notifications (view & quick-reply). */
class WatchHookActivity : Activity() {

    private lateinit var statusView: TextView
    private lateinit var notifContainer: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = ScrollView(this).apply {
            setBackgroundColor(Color.BLACK)
            setPadding(24, 32, 24, 36)
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val title = TextView(this).apply {
            text = "WearBridge WatchHook"
            textSize = 15f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }
        statusView = TextView(this).apply {
            text = "Checking watch status..."
            textSize = 12f
            setTextColor(Color.LTGRAY)
            setPadding(0, 10, 0, 10)
        }
        val syncBtn = Button(this).apply {
            text = "Sync Root & ADB Wi-Fi"
            setOnClickListener { refreshStatus() }
        }
        val camBtn = Button(this).apply {
            text = "Prep Camera Controller"
            setOnClickListener {
                Thread {
                    val r = WatchHookActionExecutor.execute(applicationContext, "PREP_CAMERA", "")
                    runOnUiThread { statusView.text = r.summary }
                }.start()
            }
        }
        val notifHeader = TextView(this).apply {
            text = "Phone Notifications"
            textSize = 13f
            setTextColor(Color.WHITE)
            setPadding(0, 14, 0, 6)
        }
        notifContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        col.addView(title)
        col.addView(statusView)
        col.addView(syncBtn)
        col.addView(camBtn)
        col.addView(notifHeader)
        col.addView(notifContainer)
        root.addView(col)
        setContentView(root)
        refreshStatus()
        renderNotifications()
    }

    override fun onResume() {
        super.onResume()
        renderNotifications()
    }

    private fun refreshStatus() {
        Thread {
            WatchHookActionExecutor.execute(applicationContext, "SYNC_CONFIG", JSONObject().toString())
            val res = WatchHookActionExecutor.execute(applicationContext, "GET_STATUS", "")
            val pretty = runCatching {
                val obj = JSONObject(res.payload)
                buildString {
                    appendLine("LSPosed: ${if (obj.optBoolean("moduleActive")) "ACTIVE" else "Inactive"}")
                    appendLine("Root: ${if (obj.optBoolean("rootActive")) "GRANTED" else "Denied"} (${obj.optString("magiskVersion")})")
                    appendLine("ADB Wi-Fi: ${obj.optString("adbWifiEndpoint").ifBlank { if (obj.optBoolean("adbWifiEnabled")) "ON" else "OFF" }}")
                    appendLine("NFC: ${if (obj.optBoolean("nfcOn")) "ON" else "OFF"} · FOTA Blocked: ${obj.optBoolean("fotaBlocked")}")
                }
            }.getOrElse { res.summary }
            runOnUiThread {
                statusView.text = pretty
                renderNotifications()
            }
        }.start()
    }

    private fun renderNotifications() {
        notifContainer.removeAllViews()
        val items = WatchHookNotifManager.recentNotifications()
        if (items.isEmpty()) {
            notifContainer.addView(
                TextView(this).apply {
                    text = "No mirrored phone notifications yet"
                    textSize = 11f
                    setTextColor(Color.GRAY)
                },
            )
            return
        }
        for (item in items) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(Color.parseColor("#1A1F28"))
                setPadding(12, 10, 12, 10)
            }
            card.addView(
                TextView(this).apply {
                    text = "${item.appName}: ${item.title}"
                    textSize = 12f
                    setTextColor(Color.WHITE)
                },
            )
            if (item.text.isNotBlank()) {
                card.addView(
                    TextView(this).apply {
                        text = item.text
                        textSize = 11f
                        setTextColor(Color.LTGRAY)
                    },
                )
            }
            val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val replyAction = item.actions.firstOrNull { it.isReply }
            if (replyAction != null) {
                val quickText = replyAction.choices.firstOrNull() ?: "Ok"
                btnRow.addView(
                    Button(this).apply {
                        text = "Reply: $quickText"
                        textSize = 10f
                        setOnClickListener {
                            WatchHookNotifManager.sendNotifActionToPhone(
                                applicationContext,
                                "reply",
                                item.id,
                                replyAction.index,
                                quickText,
                            )
                            renderNotifications()
                        }
                    },
                )
            }
            btnRow.addView(
                Button(this).apply {
                    text = "Dismiss"
                    textSize = 10f
                    setOnClickListener {
                        WatchHookNotifManager.sendNotifActionToPhone(applicationContext, "dismiss", item.id)
                        renderNotifications()
                    }
                },
            )
            card.addView(btnRow)
            notifContainer.addView(card)
        }
    }

    companion object {
        @JvmStatic
        fun isModuleActive(): Boolean = false
    }
}
