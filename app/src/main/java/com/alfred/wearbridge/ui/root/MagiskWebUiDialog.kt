package com.alfred.wearbridge.ui.root

import android.annotation.SuppressLint
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.MimeTypeMap
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.alfred.wearbridge.ui.components.ActionChip
import com.alfred.wearbridge.ui.theme.WearBridgeTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.window.WindowDialog
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream

/**
 * In-app KernelSU/Magisk WebUI host serving `/data/adb/modules/<id>/webroot` from a local
 * directory under `https://mui.kernelsu.org/` (avoiding `file://` ES-module CORS blocks) and
 * implementing the standard KernelSU `window.ksu` JS bridge (`exec`, `spawn`, `toast`,
 * `moduleInfo`, `fullScreen`, `listPackages`, `getPackagesInfo`, `exit`).
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun MagiskWebUiDialog(
    moduleId: String,
    webRootDir: String,
    knownPackageNames: List<String> = emptyList(),
    onExecWatchShell: suspend (String) -> Pair<Boolean, String>,
    onDismiss: () -> Unit,
) {
    if (moduleId.isBlank() || webRootDir.isBlank()) return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = WearBridgeTheme.colors
    val type = WearBridgeTheme.typography
    val webRootFile = remember(webRootDir) { File(webRootDir).canonicalFile }
    val indexUrl = "https://mui.kernelsu.org/index.html"
    var webError by remember(moduleId, webRootDir) { mutableStateOf("") }
    var webViewRef: WebView? = remember(moduleId, webRootDir) { null }

    DisposableEffect(moduleId, webRootDir) {
        onDispose {
            runCatching { webViewRef?.destroy() }
        }
    }

    WindowDialog(
        show = true,
        title = "$moduleId WebUI",
        summary = "Running module WebUI with watch root bridge",
        onDismissRequest = onDismiss,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (webError.isNotBlank()) {
                Text(
                    text = webError,
                    style = type.monoMeta,
                    color = colors.danger,
                    maxLines = 3,
                )
            }
            AndroidView(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(440.dp),
                factory = { ctx ->
                    WebView(ctx).apply {
                        webViewRef = this
                        setBackgroundColor(android.graphics.Color.TRANSPARENT)
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.databaseEnabled = true
                        settings.allowFileAccess = true
                        settings.useWideViewPort = true
                        settings.loadWithOverviewMode = true
                        @Suppress("DEPRECATION")
                        settings.allowFileAccessFromFileURLs = true
                        settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE

                        webChromeClient = object : WebChromeClient() {
                            override fun onConsoleMessage(cm: ConsoleMessage?): Boolean {
                                if (cm != null && cm.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                                    webError = "JS: ${cm.message()}"
                                }
                                return super.onConsoleMessage(cm)
                            }
                        }

                        webViewClient = object : WebViewClient() {
                            override fun onReceivedError(
                                view: WebView?,
                                request: WebResourceRequest?,
                                error: WebResourceError?,
                            ) {
                                if (request?.isForMainFrame == true) {
                                    webError = "Load error: ${error?.description}"
                                }
                            }

                            override fun shouldInterceptRequest(
                                view: WebView?,
                                request: WebResourceRequest?,
                            ): WebResourceResponse? {
                                val uri = request?.url ?: return super.shouldInterceptRequest(view, request)
                                if (uri.host != "mui.kernelsu.org") {
                                    return super.shouldInterceptRequest(view, request)
                                }
                                val rawPath = (uri.path ?: "/").trimStart('/')
                                if (rawPath == "internal/insets.css") {
                                    val css = ":root { --window-inset-top: 0px; --window-inset-bottom: 0px; }\n"
                                    return WebResourceResponse(
                                        "text/css",
                                        "utf-8",
                                        200,
                                        "OK",
                                        mapOf("Access-Control-Allow-Origin" to "*"),
                                        ByteArrayInputStream(css.toByteArray()),
                                    )
                                }
                                if (rawPath == "favicon.ico") {
                                    return WebResourceResponse(
                                        "image/x-icon",
                                        null,
                                        204,
                                        "No Content",
                                        mapOf("Access-Control-Allow-Origin" to "*"),
                                        ByteArrayInputStream(ByteArray(0)),
                                    )
                                }
                                val relPath = when {
                                    rawPath.isEmpty() -> "index.html"
                                    rawPath.endsWith("/") -> "${rawPath}index.html"
                                    else -> rawPath
                                }
                                val candidate = File(webRootFile, relPath).canonicalFile
                                val target = if (candidate.isDirectory) File(candidate, "index.html").canonicalFile else candidate
                                if (!target.path.startsWith(webRootFile.path) || !target.isFile) {
                                    return super.shouldInterceptRequest(view, request)
                                }
                                val mime = when (target.extension.lowercase()) {
                                    "html", "htm" -> "text/html"
                                    "js", "mjs" -> "application/javascript"
                                    "css" -> "text/css"
                                    "json" -> "application/json"
                                    "svg" -> "image/svg+xml"
                                    "png" -> "image/png"
                                    "jpg", "jpeg" -> "image/jpeg"
                                    "webp" -> "image/webp"
                                    "woff2" -> "font/woff2"
                                    "woff" -> "font/woff"
                                    "ttf" -> "font/ttf"
                                    else -> MimeTypeMap.getSingleton()
                                        .getMimeTypeFromExtension(target.extension.lowercase())
                                        ?: "application/octet-stream"
                                }
                                return WebResourceResponse(
                                    mime,
                                    "utf-8",
                                    200,
                                    "OK",
                                    mapOf("Access-Control-Allow-Origin" to "*"),
                                    FileInputStream(target),
                                )
                            }
                        }

                        addJavascriptInterface(
                            object {
                                // Standard KernelSU signature: ksu.exec(command, optionsJson, callbackName)
                                @JavascriptInterface
                                fun exec(cmd: String, @Suppress("UNUSED_PARAMETER") options: String?, callbackName: String) {
                                    scope.launch {
                                        val (ok, output) = withContext(Dispatchers.IO) {
                                            onExecWatchShell(cmd)
                                        }
                                        val errno = if (ok) 0 else 1
                                        val outLit = JSONObject.quote(output)
                                        val errLit = if (ok) "\"\"" else JSONObject.quote(output)
                                        val cbLit = JSONObject.quote(callbackName)
                                        post {
                                            evaluateJavascript(
                                                "(function(){var fn=window[$cbLit];if(typeof fn==='function'){fn($errno,$outLit,$errLit);}})();",
                                                null,
                                            )
                                        }
                                    }
                                }

                                // Standard KernelSU signature: ksu.spawn(command, argsJson, optionsJson, callbackName)
                                @JavascriptInterface
                                fun spawn(
                                    cmd: String,
                                    argsJson: String?,
                                    @Suppress("UNUSED_PARAMETER") optionsJson: String?,
                                    callbackName: String,
                                ) {
                                    val fullCmd = buildString {
                                        append(cmd)
                                        val arr = runCatching { JSONArray(argsJson ?: "[]") }.getOrNull()
                                        if (arr != null) {
                                            for (i in 0 until arr.length()) {
                                                val a = arr.optString(i, "")
                                                append(" '").append(a.replace("'", "'\"'\"'")).append("'")
                                            }
                                        }
                                    }
                                    scope.launch {
                                        val (ok, output) = withContext(Dispatchers.IO) {
                                            onExecWatchShell(fullCmd)
                                        }
                                        val errno = if (ok) 0 else 1
                                        val outLit = JSONObject.quote(output)
                                        val errLit = if (ok) "\"\"" else JSONObject.quote(output)
                                        val cbLit = JSONObject.quote(callbackName)
                                        post {
                                            evaluateJavascript(
                                                "(function(){var c=window[$cbLit];if(c){if(c.stdout&&$outLit){c.stdout.emit('data',$outLit);}if(c.stderr&&$errLit){c.stderr.emit('data',$errLit);}if(typeof c.emit==='function'){c.emit('exit',$errno);}}})();",
                                                null,
                                            )
                                        }
                                    }
                                }

                                @JavascriptInterface
                                fun toast(msg: String) {
                                    post { Toast.makeText(context, msg, Toast.LENGTH_SHORT).show() }
                                }

                                @JavascriptInterface
                                fun moduleInfo(): String = JSONObject()
                                    .put("moduleDir", "/data/adb/modules/$moduleId")
                                    .put("id", moduleId)
                                    .toString()

                                @JavascriptInterface
                                fun fullScreen(@Suppress("UNUSED_PARAMETER") enable: Boolean) {
                                    // Dialog manages sizing cleanly.
                                }

                                @JavascriptInterface
                                fun listPackages(@Suppress("UNUSED_PARAMETER") type: String? = "all"): String =
                                    JSONArray(knownPackageNames).toString()

                                @JavascriptInterface
                                fun getPackagesInfo(pkgsJson: String?): String {
                                    val arr = runCatching { JSONArray(pkgsJson ?: "[]") }.getOrNull() ?: JSONArray()
                                    val out = JSONArray()
                                    for (i in 0 until arr.length()) {
                                        val p = arr.optString(i, "")
                                        if (p.isNotEmpty()) {
                                            out.put(JSONObject().put("packageName", p).put("appLabel", p))
                                        }
                                    }
                                    return out.toString()
                                }

                                @JavascriptInterface
                                fun exit() {
                                    post { onDismiss() }
                                }
                            },
                            "ksu",
                        )
                        loadUrl(indexUrl)
                    }
                },
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ActionChip(
                    text = "Reload",
                    accentColor = colors.primary,
                    onClick = { webViewRef?.reload() },
                )
                ActionChip(
                    text = "Close WebUI",
                    accentColor = colors.inkSecondary,
                    onClick = onDismiss,
                )
            }
        }
    }
}
