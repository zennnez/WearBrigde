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

/** Minimal Wear OS activity displaying LSPosed, root, payment, and config status. */
class WatchHookActivity : Activity() {

    private lateinit var statusView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = ScrollView(this).apply {
            setBackgroundColor(Color.BLACK)
            setPadding(28, 36, 28, 36)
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
            setPadding(0, 14, 0, 14)
        }
        val syncBtn = Button(this).apply {
            text = "Sync Root & Refresh"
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
        col.addView(title)
        col.addView(statusView)
        col.addView(syncBtn)
        col.addView(camBtn)
        root.addView(col)
        setContentView(root)
        refreshStatus()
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
                    appendLine("NFC: ${if (obj.optBoolean("nfcOn")) "ON" else "OFF"}")
                    appendLine("Pay: ${obj.optString("defaultPaymentComponent").substringBefore('/')}")
                    appendLine("FOTA Blocked: ${obj.optBoolean("fotaBlocked")}")
                }
            }.getOrElse { res.summary }
            runOnUiThread { statusView.text = pretty }
        }.start()
    }

    companion object {
        @JvmStatic
        fun isModuleActive(): Boolean = false
    }
}
