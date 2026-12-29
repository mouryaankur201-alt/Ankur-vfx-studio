package com.antigem.vfxstudio.core

import com.antigem.vfxstudio.data.AssetCounts
import com.antigem.vfxstudio.data.CliAgentStatus
import com.antigem.vfxstudio.data.McpToolSpec
import com.antigem.vfxstudio.data.ModelSettings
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

    suspend fun getAssetCounts(baseUrl: String): AssetCounts = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url("${baseUrl.trimEnd('/')}/api/assets")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext AssetCounts()
                val obj = JSONObject(resp.body?.string().orEmpty())
                AssetCounts(
                    luts = obj.optJSONArray("luts")?.length() ?: 0,
                    sfx = obj.optJSONArray("sfx")?.length() ?: 0,
                    fonts = obj.optJSONArray("fonts")?.length() ?: 0
                )
            }
        }.getOrDefault(AssetCounts())
    }

    suspend fun generateAssetPack(baseUrl: String, overwrite: Boolean = false): JSONObject =
        withContext(Dispatchers.IO) {
            val req = Request.Builder()
                .url("${baseUrl.trimEnd('/')}/api/assets/generate_pack?overwrite=$overwrite")
                .post("{}".toRequestBody(jsonMedia))
                .build()
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IllegalStateException("Asset pack failed (${resp.code}): $body")
                }
                JSONObject(body)
            }
        }

    suspend fun uploadRawMedia(
        baseUrl: String,
        projectId: String,
        filename: String,
        bytes: ByteArray
    ): JSONObject = withContext(Dispatchers.IO) {
        val binaryMedia = "application/octet-stream".toMediaType()
        val req = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/api/projects/$projectId/upload/$filename")
            .post(bytes.toRequestBody(binaryMedia))
            .build()
        client.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IllegalStateException("Upload failed (${resp.code}): $body")
            }
            JSONObject(body)
        }
    }

    suspend fun getCliAgentStatus(baseUrl: String): List<CliAgentStatus> =
        withContext(Dispatchers.IO) {
            runCatching {
                val req = Request.Builder()
                    .url("${baseUrl.trimEnd('/')}/api/agent/cli/status")
                    .get()
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@withContext emptyList()
                    val arr = JSONObject(resp.body?.string().orEmpty()).optJSONArray("agents")
                        ?: return@withContext emptyList()
                    buildList {
                        for (i in 0 until arr.length()) {
                            val o = arr.getJSONObject(i)
                            add(
                                CliAgentStatus(
                                    id = o.optString("id"),
                                    label = o.optString("label"),
                                    installed = o.optBoolean("installed", false),
                                    binary = o.optString("binary").takeIf { it.isNotBlank() && it != "null" }
                                )
                            )
                        }
                    }
                }
            }.getOrDefault(emptyList())
        }

    suspend fun runCliAgent(
        baseUrl: String,
        agentId: String,
        prompt: String,
        settings: ModelSettings
    ): JSONObject = withContext(Dispatchers.IO) {
        val payload = JSONObject().apply {
            put("agent_id", agentId)
            put("prompt", prompt)
            put("project_id", settings.activeProjectId)
            if (settings.baseUrl.isNotBlank()) put("base_url", settings.baseUrl)
            if (settings.apiKey.isNotBlank()) put("api_key", settings.apiKey)
            if (settings.modelName.isNotBlank()) put("model_name", settings.modelName)
        }
        val req = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/api/agent/cli")
            .post(payload.toString().toRequestBody(jsonMedia))
            .build()
        client.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IllegalStateException("CLI agent failed (${resp.code}): $body")
            }
            JSONObject(body)
        }
    }

    suspend fun runParallelSwarm(
        baseUrl: String,
        projectId: String,
        goal: String,
        headlineText: String = "ANTIGEM VFX",
        vfxPreset: String = "dark_moody_glow",
        voiceoverText: String = "",
        plannerSettings: ModelSettings? = null
    ): JSONObject = withContext(Dispatchers.IO) {
        val payload = JSONObject().apply {
            put("project_id", projectId)
            put("goal", goal)
            put("headline_text", headlineText)
            put("vfx_preset", vfxPreset)
            put("voiceover_text", voiceoverText)
            put("auto_generate_assets", true)
            if (plannerSettings != null && plannerSettings.apiKey.isNotBlank()) {
                put("base_url", plannerSettings.baseUrl)
                put("api_key", plannerSettings.apiKey)
                put("model_name", plannerSettings.modelName)
            }
        }
        val req = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/api/agents/swarm")
            .post(payload.toString().toRequestBody(jsonMedia))
            .build()
        client.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IllegalStateException("Parallel swarm failed (${resp.code}): $body")
            }
            JSONObject(body)
        }
    }

    suspend fun undoTimeline(baseUrl: String, projectId: String): JSONObject =
        withContext(Dispatchers.IO) {
            val req = Request.Builder()
                .url("${baseUrl.trimEnd('/')}/api/projects/$projectId/undo")
                .post("{}".toRequestBody(jsonMedia))
                .build()
            client.newCall(req).execute().use { resp ->
                JSONObject(resp.body?.string().orEmpty().ifBlank { "{}" })
            }
        }

    suspend fun redoTimeline(baseUrl: String, projectId: String): JSONObject =
        withContext(Dispatchers.IO) {
            val req = Request.Builder()
                .url("${baseUrl.trimEnd('/')}/api/projects/$projectId/redo")
                .post("{}".toRequestBody(jsonMedia))
                .build()
            client.newCall(req).execute().use { resp ->
                JSONObject(resp.body?.string().orEmpty().ifBlank { "{}" })
            }
        }

    suspend fun downloadExportBytes(
        baseUrl: String,
        projectId: String,
        filename: String = "final.mp4"
    ): ByteArray = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/api/projects/$projectId/exports/$filename")
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("Export '$filename' not ready yet (HTTP ${resp.code}). Render first!")
            }
            resp.body?.bytes() ?: throw IllegalStateException("Empty export file")
        }
    }
}
