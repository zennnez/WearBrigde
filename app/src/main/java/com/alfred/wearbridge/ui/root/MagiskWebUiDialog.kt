package com.alfred.wearbridge.ui.root

import android.annotation.SuppressLint
import android.webkit.JavascriptInterface
import android.webkit.MimeTypeMap
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import java.io.ByteArrayInputStream
import java.io.FileInputStream
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.alfred.wearbridge.ui.components.ActionChip
import com.alfred.wearbridge.ui.theme.WearBridgeTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import top.yukonga.miuix.kmp.window.WindowDialog
import java.io.File

/**
 * In-app KSU/Magisk WebUI host rendering `/data/adb/modules/<id>/webroot/index.html` staged
 * from the watch, bridging `window.ksu` JavaScript calls (`exec`, `toast`, `moduleInfo`) to
 * the watch's root shell.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun MagiskWebUiDialog(
    moduleId: String,
    webRootDir: String,
    onExecWatchShell: suspend (String) -> Pair<Boolean, String>,
    onDismiss: () -> Unit,
) {
    if (moduleId.isBlank() || webRootDir.isBlank()) return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = WearBridgeTheme.colors
    val webRootFile = remember(webRootDir) { File(webRootDir).canonicalFile }
    val indexUrl = "https://mui.kernelsu.org/index.html"
    var webViewRef: WebView? = remember { null }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { webViewRef?.destroy() }
        }
    }

    WindowDialog(
        show = true,
        title = "$moduleId WebUI",
        summary = "Running watch module WebUI with watch su bridge",
        onDismissRequest = onDismiss,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            AndroidView(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(420.dp),
                factory = { ctx ->
                    WebView(ctx).apply {
                        webViewRef = this
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.allowFileAccess = true
                        @Suppress("DEPRECATION")
                        settings.allowFileAccessFromFileURLs = true
                        settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                        webChromeClient = WebChromeClient()
                        webViewClient = object : WebViewClient() {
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
                                val relPath = rawPath.ifEmpty { "index.html" }
                                val target = File(webRootFile, relPath).canonicalFile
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
                                @JavascriptInterface
                                fun exec(callbackName: String, cmd: String, @Suppress("UNUSED_PARAMETER") options: String? = null) {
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
                                                "if (typeof window[$cbLit] === 'function') { window[$cbLit]($errno, $outLit, $errLit); }",
                                                null,
                                            )
                                        }
                                    }
                                }

                                @JavascriptInterface
                                fun toast(msg: String) {
                                    post {
                                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                    }
                                }

                                @JavascriptInterface
                                fun moduleInfo(): String = JSONObject()
                                    .put("moduleDir", "/data/adb/modules/$moduleId")
                                    .put("id", moduleId)
                                    .toString()

                                @JavascriptInterface
                                fun fullScreen(@Suppress("UNUSED_PARAMETER") enable: Boolean) {
                                    // Handled inside dialog container.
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
                horizontalArrangement = Arrangement.End,
            ) {
                ActionChip(
                    text = "Close WebUI",
                    accentColor = colors.inkSecondary,
                    onClick = onDismiss,
                )
            }
        }
    }
}
