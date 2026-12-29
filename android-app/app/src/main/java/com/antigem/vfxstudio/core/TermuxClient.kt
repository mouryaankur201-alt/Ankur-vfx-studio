package com.antigem.vfxstudio.core

import com.antigem.vfxstudio.data.McpToolSpec
import com.antigem.vfxstudio.data.ProjectSummary
import com.antigem.vfxstudio.data.TermuxHealth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class TermuxClient {

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    suspend fun checkHealth(baseUrl: String): TermuxHealth = withContext(Dispatchers.IO) {
        val url = "${baseUrl.trimEnd('/')}/health"
        val started = System.currentTimeMillis()
        try {
            val req = Request.Builder().url(url).get().build()
            client.newCall(req).execute().use { resp ->
                val latency = System.currentTimeMillis() - started
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext TermuxHealth(
                        online = false,
                        status = "http_${resp.code}",
                        latencyMs = latency,
                        error = body.ifBlank { "HTTP ${resp.code}" }
                    )
                }
                val json = JSONObject(body)
                val serversArr = json.optJSONArray("mcp_servers") ?: JSONArray()
                val servers = buildList {
                    for (i in 0 until serversArr.length()) add(serversArr.getString(i))
                }
                TermuxHealth(
                    online = true,
                    status = json.optString("status", "ok"),
                    studioRoot = json.optString("studio_root", "/sdcard/AntiGemStudio"),
                    projectCount = json.optInt("project_count", 0),
                    mcpServers = servers,
                    wsEndpoint = json.optString("ws_endpoint", "ws://127.0.0.1:8765/ws/timeline"),
                    latencyMs = latency
                )
            }
        } catch (e: Exception) {
            TermuxHealth(
                online = false,
                status = "unreachable",
                error = e.message ?: e::class.java.simpleName
            )
        }
    }

    suspend fun listMcpTools(baseUrl: String): List<McpToolSpec> = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/api/mcp/tools")
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IllegalStateException("Failed to fetch MCP tools (HTTP ${resp.code}): $body")
            }
            val arr = JSONObject(body).optJSONArray("tools") ?: JSONArray()
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    add(
                        McpToolSpec(
                            server = obj.optString("server", "termux"),
                            name = obj.optString("name"),
                            qualifiedName = obj.optString("qualified_name", obj.optString("name")),
                            description = obj.optString("description"),
                            parametersJson = obj.optJSONObject("parameters")
                                ?: JSONObject().put("type", "object").put("properties", JSONObject()),
                            isLocalBrowserTool = false
                        )
                    )
                }
            }
        }
    }

    suspend fun callMcpTool(
        baseUrl: String,
        server: String?,
        toolName: String,
        arguments: JSONObject
    ): JSONObject = withContext(Dispatchers.IO) {
        val payload = JSONObject().apply {
            if (!server.isNullOrBlank()) put("server", server)
            put("tool", toolName)
            put("arguments", arguments)
        }
        val req = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/api/mcp/call")
            .post(payload.toString().toRequestBody(jsonMedia))
            .build()
        client.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IllegalStateException("Tool $toolName failed (${resp.code}): $body")
            }
            JSONObject(body)
        }
    }

    suspend fun listProjects(baseUrl: String): List<ProjectSummary> = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/api/projects")
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) return@withContext emptyList()
            val arr = JSONObject(body).optJSONArray("projects") ?: JSONArray()
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val counts = o.optJSONObject("counts") ?: JSONObject()
                    add(
                        ProjectSummary(
                            projectId = o.optString("project_id"),
                            name = o.optString("name", o.optString("project_id")),
                            fps = o.optInt("fps", 30),
                            durationSec = o.optDouble("duration_sec", 0.0),
                            videoCount = counts.optInt("video", 0),
                            vfxCount = counts.optInt("vfx", 0),
                            mgCount = counts.optInt("motion_graphics", 0),
                            audioCount = counts.optInt("audio", 0),
                            beatsCount = counts.optInt("beats", 0),
                            lastExportPath = o.optString("last_export_path").takeIf { it.isNotBlank() && it != "null" }
                        )
                    )
                }
            }
        }
    }

    suspend fun triggerRender(baseUrl: String, projectId: String): JSONObject =
        withContext(Dispatchers.IO) {
            val req = Request.Builder()
                .url("${baseUrl.trimEnd('/')}/api/projects/$projectId/render")
                .post("{}".toRequestBody(jsonMedia))
                .build()
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IllegalStateException("Render trigger failed (${resp.code}): $body")
                }
                JSONObject(body)
            }
        }

    suspend fun postAgentLog(
        baseUrl: String,
        projectId: String?,
        phase: String,
        message: String,
        tool: String? = null
    ) = withContext(Dispatchers.IO) {
        runCatching {
            val payload = JSONObject().apply {
                if (!projectId.isNullOrBlank()) put("project_id", projectId)
                put("phase", phase)
                put("message", message)
                if (!tool.isNullOrBlank()) put("tool", tool)
            }
            val req = Request.Builder()
                .url("${baseUrl.trimEnd('/')}/api/agent/log")
                .post(payload.toString().toRequestBody(jsonMedia))
                .build()
            client.newCall(req).execute().close()
        }
    }

    suspend fun fetchLogs(baseUrl: String, lines: Int = 80): List<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val req = Request.Builder()
                    .url("${baseUrl.trimEnd('/')}/api/logs?lines=$lines")
                    .get()
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@withContext emptyList()
                    val arr = JSONObject(resp.body?.string().orEmpty()).optJSONArray("lines")
                        ?: return@withContext emptyList()
                    buildList {
                        for (i in 0 until arr.length()) add(arr.getString(i))
                    }
                }
            }.getOrDefault(emptyList())
        }

    suspend fun shutdownEngine(baseUrl: String): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url("${baseUrl.trimEnd('/')}/api/shutdown")
                .post("{}".toRequestBody(jsonMedia))
                .build()
            client.newCall(req).execute().use { it.isSuccessful }
        }.getOrDefault(false)
    }
}
