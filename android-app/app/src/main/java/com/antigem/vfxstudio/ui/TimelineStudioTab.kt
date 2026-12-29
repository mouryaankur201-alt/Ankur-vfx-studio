package com.antigem.vfxstudio.ui

import android.annotation.SuppressLint
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.json.JSONObject

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun TimelineStudioTab(viewModel: StudioViewModel) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()

    fun buildConfigureJs(): String {
        val hostPort = settings.termuxBaseUrl
            .removePrefix("http://")
            .removePrefix("https://")
            .trimEnd('/')
        val wsUrl = JSONObject.quote("ws://$hostPort/ws/timeline")
        val httpBase = JSONObject.quote(settings.termuxBaseUrl)
        val pid = JSONObject.quote(settings.activeProjectId)
        return "window.AntiGemTimeline && window.AntiGemTimeline.configure($wsUrl, $httpBase, $pid);"
    }

    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { context ->
            WebView(context).apply {
                setBackgroundColor(android.graphics.Color.parseColor("#080A10"))
                webChromeClient = WebChromeClient()
                webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        view?.evaluateJavascript(buildConfigureJs(), null)
                    }
                }
                this.settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    mediaPlaybackRequiresUserGesture = false
                    allowFileAccess = true
                    mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                }
                addJavascriptInterface(
                    object {
                        @JavascriptInterface
                        fun requestRender(projectId: String) {
                            viewModel.setActiveProject(projectId)
                            viewModel.triggerFinalRender()
                        }

                        @JavascriptInterface
                        fun onProjectSelected(projectId: String) {
                            viewModel.setActiveProject(projectId)
                        }

                        @JavascriptInterface
                        fun shareExport(projectId: String) {
                            viewModel.shareProjectExport(projectId)
                        }

                        @JavascriptInterface
                        fun undoEdit(projectId: String) {
                            viewModel.undoTimeline(projectId)
                        }

                        @JavascriptInterface
                        fun redoEdit(projectId: String) {
                            viewModel.redoTimeline(projectId)
                        }
                    },
                    "AndroidTimeline"
                )
                loadUrl("file:///android_asset/studio_timeline.html")
            }
        },
        update = { webView ->
            webView.evaluateJavascript(buildConfigureJs(), null)
        }
    )
}
