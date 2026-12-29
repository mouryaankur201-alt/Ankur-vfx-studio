package com.antigem.vfxstudio.ui

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.antigem.vfxstudio.ui.theme.StudioColors
import kotlinx.coroutines.launch

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun AiBrowserTab(viewModel: StudioViewModel) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val paused by viewModel.browserBridge.paused.collectAsStateWithLifecycle()
    val pendingApproval by viewModel.browserBridge.pendingApproval.collectAsStateWithLifecycle()
    val logs by viewModel.browserBridge.logs.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    var currentUrl by remember { mutableStateOf(settings.flowUrl) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            CookieManager.getInstance().flush()
            webViewRef?.let { viewModel.browserBridge.detachWebView(it) }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(StudioColors.Bg)
    ) {
        // Persistent Manual Pause / Approve & Emergency Stop control bar
        Surface(color = StudioColors.Surface, modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Button(
                        onClick = { viewModel.browserBridge.setPaused(!paused) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (paused) StudioColors.Green else StudioColors.Amber
                        ),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            if (paused) Icons.Filled.PlayArrow else Icons.Filled.Pause,
                            contentDescription = null,
                            tint = Color.Black
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            if (paused) "Approve / Resume" else "Manual Pause",
                            color = Color.Black,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                    }
                    Button(
                        onClick = { viewModel.browserBridge.triggerEmergencyStop() },
                        colors = ButtonDefaults.buttonColors(containerColor = StudioColors.Crimson),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Filled.StopCircle, contentDescription = null, tint = Color.White)
                        Spacer(Modifier.width(4.dp))
                        Text(
                            "Emergency Stop",
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    QuickNavButton("Flow") {
                        viewModel.browserBridge.resetEmergencyStop()
                        currentUrl = settings.flowUrl
                        webViewRef?.loadUrl(settings.flowUrl)
                    }
                    QuickNavButton("Vids") {
                        viewModel.browserBridge.resetEmergencyStop()
                        currentUrl = settings.vidsUrl
                        webViewRef?.loadUrl(settings.vidsUrl)
                    }
                    Text(
                        text = currentUrl,
                        color = StudioColors.TextSecondary,
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = {
                            scope.launch {
                                viewModel.browserBridge.downloadToProject(settings.activeProjectId)
                            }
                        }
                    ) {
                        Icon(
                            Icons.Filled.Download,
                            contentDescription = "Download to project",
                            tint = StudioColors.Cyan
                        )
                    }
                    IconButton(onClick = { webViewRef?.reload() }) {
                        Icon(
                            Icons.Filled.Refresh,
                            contentDescription = "Reload",
                            tint = StudioColors.TextSecondary
                        )
                    }
                }
            }
        }

        // Persistent-cookie WebView with page-agent.js bridge
        AndroidView(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            factory = { context ->
                WebView(context).apply {
                    val cookieManager = CookieManager.getInstance()
                    cookieManager.setAcceptCookie(true)
                    cookieManager.setAcceptThirdPartyCookies(this, true)

                    this.settings.apply {
                        javaScriptEnabled = true
                        domStorageEnabled = true
                        databaseEnabled = true
                        javaScriptCanOpenWindowsAutomatically = true
                        mediaPlaybackRequiresUserGesture = false
                        mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                        userAgentString = userAgentString.replace("; wv", "")
                    }

                    addJavascriptInterface(viewModel.browserBridge.jsInterface, "AntiGemNative")
                    webChromeClient = object : WebChromeClient() {
                        override fun onShowFileChooser(
                            view: WebView?,
                            filePathCallback: android.webkit.ValueCallback<Array<android.net.Uri>>?,
                            fileChooserParams: FileChooserParams?
                        ): Boolean {
                            val staged = viewModel.browserBridge.consumeStagedUploadUri()
                            if (staged != null && filePathCallback != null) {
                                filePathCallback.onReceiveValue(arrayOf(staged))
                                return true
                            }
                            return super.onShowFileChooser(view, filePathCallback, fileChooserParams)
                        }
                    }
                    webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView?, url: String?) {
                            super.onPageFinished(view, url)
                            CookieManager.getInstance().flush()
                            if (!url.isNullOrBlank()) currentUrl = url
                            viewModel.browserBridge.injectPageAgent(view)
                        }
                    }

                    webViewRef = this
                    viewModel.browserBridge.attachWebView(this)
                    loadUrl(settings.flowUrl)
                }
            }
        )

        // Compact live bridge log ticker
        if (logs.isNotEmpty()) {
            val latest = logs.last()
            Surface(color = StudioColors.SurfaceElevated, modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "Bridge [${latest.level}]: ${latest.message}",
                    color = when (latest.level) {
                        "error" -> StudioColors.Crimson
                        "warn" -> StudioColors.Amber
                        else -> StudioColors.Cyan
                    },
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                )
            }
        }
    }

    pendingApproval?.let { req ->
        AlertDialog(
            onDismissRequest = { viewModel.browserBridge.respondToApproval(false) },
            containerColor = StudioColors.Surface,
            title = { Text("Approve Browser Action", color = StudioColors.Amber) },
            text = {
                Column {
                    Text(req.summary, color = StudioColors.TextPrimary, fontSize = 13.sp)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        req.argsJson,
                        color = StudioColors.TextSecondary,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = { viewModel.browserBridge.respondToApproval(true) },
                    colors = ButtonDefaults.buttonColors(containerColor = StudioColors.Green)
                ) {
                    Text("Approve", color = Color.Black, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.browserBridge.respondToApproval(false) }) {
                    Text("Deny", color = StudioColors.Crimson)
                }
            }
        )
    }
}

@Composable
private fun QuickNavButton(label: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(8.dp),
        color = StudioColors.SurfaceElevated,
        border = BorderStroke(1.dp, StudioColors.Border)
    ) {
        Text(
            text = label,
            color = StudioColors.Cyan,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
        )
    }
}
