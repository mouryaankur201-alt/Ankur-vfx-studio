package com.antigem.vfxstudio.core

import android.content.Context
import android.os.Environment
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import com.antigem.vfxstudio.data.BrowserLogEntry
import com.antigem.vfxstudio.data.McpToolSpec
import com.antigem.vfxstudio.data.PendingBrowserApproval
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Persistent-cookie WebView bridge exposing local Browser MCP tools to the Director agent loop:
 * - flow_generate_video(prompt, start_frame_path, end_frame_path)
 * - vids_generate_scene(prompt, asset_paths)
 * - download_to_project(project_id, url?, filename?)
 *
 * Includes a Manual Pause / Approve gate and an Emergency Stop flag.
 */
class BrowserBridge(private val context: Context) {

    private var webView: WebView? = null
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val _paused = MutableStateFlow(false)
    val paused: StateFlow<Boolean> = _paused.asStateFlow()

    private val _pendingApproval = MutableStateFlow<PendingBrowserApproval?>(null)
    val pendingApproval: StateFlow<PendingBrowserApproval?> = _pendingApproval.asStateFlow()

    private val _logs = MutableStateFlow<List<BrowserLogEntry>>(emptyList())
    val logs: StateFlow<List<BrowserLogEntry>> = _logs.asStateFlow()

    @Volatile
    private var stagedUploadFile: File? = null

    fun stageUploadFile(path: String?) {
        stagedUploadFile = path?.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.isFile }
        if (stagedUploadFile != null) {
            appendLog("Staged keyframe for upload: ${stagedUploadFile!!.name}", "info")
        }
    }

    fun consumeStagedUploadUri(): android.net.Uri? {
        val f = stagedUploadFile ?: return null
        stagedUploadFile = null
        return if (f.isFile) android.net.Uri.fromFile(f) else null
    }

    private val emergencyStopped = AtomicBoolean(false)
    private var approvalDeferred: CompletableDeferred<Boolean>? = null
    private var pendingJsResult: CompletableDeferred<JSONObject>? = null

    fun attachWebView(view: WebView) {
        webView = view
    }

    fun detachWebView(view: WebView) {
        if (webView === view) webView = null
    }

    fun resetEmergencyStop() {
        emergencyStopped.set(false)
        appendLog("Emergency stop cleared. Browser automation armed.", "info")
    }

    fun triggerEmergencyStop() {
        emergencyStopped.set(true)
        _paused.value = true
        approvalDeferred?.complete(false)
        approvalDeferred = null
        _pendingApproval.value = null
        pendingJsResult?.complete(
            JSONObject().put("ok", false).put("error", "Emergency stop triggered by user")
        )
        pendingJsResult = null
        webView?.post {
            webView?.evaluateJavascript(
                "window.__ANTIGEM_AGENT__ && window.__ANTIGEM_AGENT__.stop();",
                null
            )
            webView?.stopLoading()
        }
        appendLog("EMERGENCY STOP triggered — halted all AI browser actions.", "error")
    }

    fun setPaused(pause: Boolean) {
        _paused.value = pause
        appendLog(if (pause) "Browser agent paused manually." else "Browser agent resumed.", "info")
    }

    fun respondToApproval(approved: Boolean) {
        val current = _pendingApproval.value
        _pendingApproval.value = null
        approvalDeferred?.complete(approved)
        approvalDeferred = null
        if (current != null) {
            appendLog(
                "${if (approved) "Approved" else "Rejected"} browser action: ${current.toolName}",
                if (approved) "info" else "warn"
            )
        }
    }

    fun appendLog(message: String, level: String = "info") {
        val entry = BrowserLogEntry(message = message, level = level)
        _logs.value = (_logs.value + entry).takeLast(120)
    }

    fun loadPageAgentScript(): String {
        return context.assets.open("page-agent.js").bufferedReader().use { it.readText() }
    }

    fun injectPageAgent(view: WebView?) {
        val target = view ?: webView ?: return
        val script = runCatching { loadPageAgentScript() }.getOrElse {
            appendLog("Failed to read page-agent.js: ${it.message}", "error")
            return
        }
        target.post {
            target.evaluateJavascript(script) {
                appendLog("Injected page-agent.js bridge into ${target.url ?: "page"}", "info")
            }
        }
    }

    private suspend fun requireApprovalIfPaused(toolName: String, args: JSONObject): Boolean {
        if (emergencyStopped.get()) {
            throw IllegalStateException("Emergency stop is active")
        }
        if (!_paused.value) return true

        val deferred = CompletableDeferred<Boolean>()
        approvalDeferred = deferred
        _pendingApproval.value = PendingBrowserApproval(
            id = UUID.randomUUID().toString(),
            toolName = toolName,
            summary = "Allow $toolName with ${args.toString().take(160)}?",
            argsJson = args.toString(2)
        )
        return deferred.await()
    }

    private suspend fun invokePageAgent(jsExpr: String): JSONObject = withContext(Dispatchers.Main) {
        if (emergencyStopped.get()) {
            return@withContext JSONObject().put("ok", false).put("error", "Emergency stop active")
        }
        val view = webView
            ?: return@withContext JSONObject().put("ok", false)
                .put("error", "AI Browser WebView is not attached yet. Open the AI Browser tab first.")

        val deferred = CompletableDeferred<JSONObject>()
        pendingJsResult = deferred
        view.evaluateJavascript(jsExpr) { raw ->
            if (!deferred.isCompleted) {
                val parsed = parseEvaluateResult(raw)
                deferred.complete(parsed)
            }
        }
        deferred.await()
    }

    private fun parseEvaluateResult(raw: String?): JSONObject {
        if (raw.isNullOrBlank() || raw == "null") {
            return JSONObject().put("ok", true).put("result", "dispatched")
        }
        return runCatching {
            val unwrapped = JSONObject("{\"v\":$raw}").get("v")
            when (unwrapped) {
                is JSONObject -> unwrapped
                is String -> runCatching { JSONObject(unwrapped) }
                    .getOrElse { JSONObject().put("ok", true).put("result", unwrapped) }
                else -> JSONObject().put("ok", true).put("result", unwrapped.toString())
            }
        }.getOrElse {
            JSONObject().put("ok", true).put("raw", raw)
        }
    }

    /** Download a URL (using the WebView's persistent cookies) straight into /sdcard/AntiGemStudio/projects/<id>/media/. */
    suspend fun downloadToProject(
        projectId: String,
        url: String? = null,
        filename: String? = null
    ): JSONObject = withContext(Dispatchers.IO) {
        val targetUrl = if (!url.isNullOrBlank()) {
            url
        } else {
            val probe = invokePageAgent(
                "window.__ANTIGEM_AGENT__ ? window.__ANTIGEM_AGENT__.findLatestMediaUrl() : null"
            )
            probe.optString("url").ifBlank { probe.optString("result") }
        }
        if (targetUrl.isBlank() || targetUrl == "null" || targetUrl == "dispatched") {
            return@withContext JSONObject()
                .put("ok", false)
                .put("error", "No downloadable video URL found on the active page.")
        }

        val safeProject = projectId.filter { it.isLetterOrDigit() || it == '-' || it == '_' }
            .ifBlank { "demo_reel" }
        val mediaDir = File(
            Environment.getExternalStorageDirectory(),
            "AntiGemStudio/projects/$safeProject/media"
        )
        if (!mediaDir.exists()) mediaDir.mkdirs()

        val targetName = filename?.takeIf { it.isNotBlank() }
            ?: "clip_${System.currentTimeMillis()}.mp4"
        val outFile = File(mediaDir, targetName)

        val cookies = CookieManager.getInstance().getCookie(targetUrl).orEmpty()
        val reqBuilder = Request.Builder().url(targetUrl)
        if (cookies.isNotBlank()) reqBuilder.header("Cookie", cookies)

        httpClient.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful) {
                return@withContext JSONObject()
                    .put("ok", false)
                    .put("error", "Download failed with HTTP ${resp.code}")
            }
            val body = resp.body ?: return@withContext JSONObject()
                .put("ok", false)
                .put("error", "Empty response body")
            outFile.outputStream().use { fos ->
                body.byteStream().copyTo(fos)
            }
        }
        appendLog("Saved media to ${outFile.absolutePath}", "info")
        JSONObject()
            .put("ok", true)
            .put("project_id", safeProject)
            .put("saved_path", outFile.absolutePath)
            .put("size_bytes", outFile.length())
    }

    suspend fun executeBrowserTool(toolName: String, args: JSONObject): JSONObject {
        val approved = requireApprovalIfPaused(toolName, args)
        if (!approved) {
            return JSONObject().put("ok", false).put("error", "User rejected $toolName")
        }

        return when (toolName) {
            "flow_generate_video" -> {
                val prompt = JSONObject.quote(args.optString("prompt"))
                val startFrameRaw = args.optString("start_frame_path")
                val startFrame = JSONObject.quote(startFrameRaw)
                val endFrame = JSONObject.quote(args.optString("end_frame_path"))
                stageUploadFile(startFrameRaw)
                appendLog("Browser MCP: flow_generate_video($prompt)", "info")
                invokePageAgent(
                    "window.__ANTIGEM_AGENT__ ? window.__ANTIGEM_AGENT__.flowGenerateVideo($prompt, $startFrame, $endFrame) : JSON.stringify({ok:false,error:'page-agent not loaded'})"
                )
            }

            "vids_generate_scene" -> {
                val prompt = JSONObject.quote(args.optString("prompt"))
                val assets = (args.optJSONArray("asset_paths") ?: JSONArray()).toString()
                appendLog("Browser MCP: vids_generate_scene($prompt)", "info")
                invokePageAgent(
                    "window.__ANTIGEM_AGENT__ ? window.__ANTIGEM_AGENT__.vidsGenerateScene($prompt, $assets) : JSON.stringify({ok:false,error:'page-agent not loaded'})"
                )
            }

            "download_to_project" -> {
                val projectId = args.optString("project_id", "demo_reel")
                val url = args.optString("url").takeIf { it.isNotBlank() }
                val filename = args.optString("filename").takeIf { it.isNotBlank() }
                downloadToProject(projectId = projectId, url = url, filename = filename)
            }

            else -> JSONObject().put("ok", false).put("error", "Unknown browser tool: $toolName")
        }
    }

    fun getBrowserToolSpecs(): List<McpToolSpec> = listOf(
        McpToolSpec(
            server = "browser",
            name = "flow_generate_video",
            qualifiedName = "browser.flow_generate_video",
            description = "Automate Google Flow in the persistent-cookie WebView to generate a video clip from a prompt and optional start/end frame paths.",
            parametersJson = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put("prompt", JSONObject().put("type", "string").put("description", "Visual prompt for Flow video generation"))
                        .put("start_frame_path", JSONObject().put("type", "string").put("description", "Optional PNG start frame path"))
                        .put("end_frame_path", JSONObject().put("type", "string").put("description", "Optional PNG end frame path"))
                )
                .put("required", JSONArray().put("prompt")),
            isLocalBrowserTool = true
        ),
        McpToolSpec(
            server = "browser",
            name = "vids_generate_scene",
            qualifiedName = "browser.vids_generate_scene",
            description = "Automate Google Vids in the persistent-cookie WebView to draft or generate a scene using prompt and local asset paths.",
            parametersJson = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put("prompt", JSONObject().put("type", "string").put("description", "Scene prompt"))
                        .put(
                            "asset_paths",
                            JSONObject().put("type", "array").put("items", JSONObject().put("type", "string"))
                        )
                )
                .put("required", JSONArray().put("prompt")),
            isLocalBrowserTool = true
        ),
        McpToolSpec(
            server = "browser",
            name = "download_to_project",
            qualifiedName = "browser.download_to_project",
            description = "Download the latest generated video from the AI Browser (with persistent session cookies) into /sdcard/AntiGemStudio/projects/<project_id>/media/.",
            parametersJson = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put("project_id", JSONObject().put("type", "string"))
                        .put("url", JSONObject().put("type", "string").put("description", "Optional explicit media URL"))
                        .put("filename", JSONObject().put("type", "string").put("description", "Optional target filename"))
                )
                .put("required", JSONArray().put("project_id")),
            isLocalBrowserTool = true
        )
    )

    inner class JsBridgeInterface {
        @JavascriptInterface
        fun onAgentLog(level: String, message: String) {
            appendLog(message, level)
        }

        @JavascriptInterface
        fun onAsyncResult(jsonPayload: String) {
            val obj = runCatching { JSONObject(jsonPayload) }
                .getOrElse { JSONObject().put("ok", true).put("raw", jsonPayload) }
            pendingJsResult?.complete(obj)
            pendingJsResult = null
        }

        @JavascriptInterface
        fun onMediaDetected(url: String) {
            appendLog("Detected downloadable media: $url", "info")
        }
    }

    val jsInterface = JsBridgeInterface()
}
