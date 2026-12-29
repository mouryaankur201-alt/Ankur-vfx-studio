package com.antigem.vfxstudio.core

import com.antigem.vfxstudio.data.ExternalMcpServer
import com.antigem.vfxstudio.data.McpToolSpec
import com.antigem.vfxstudio.data.MessageRole
import com.antigem.vfxstudio.data.ModelSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Multi-turn Think -> Act -> Observe agent loop supporting:
 * - Any OpenAI-compatible / OmniRoute Chat Completions API
 * - Termux Engine MCP tools (`timeline`, `vfx`, `audio`)
 * - In-app persistent-cookie AI Browser MCP tools (`browser`)
 * - Live external HTTP/SSE MCP servers with Bearer auth (`ext_<id>`)
 */
class AgentLoop(
    private val termuxClient: TermuxClient,
    private val browserBridge: BrowserBridge,
    private val externalMcpClient: ExternalMcpClient
) {
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    // Rolling multi-turn conversation memory (user + final assistant messages)
    private val conversationHistory = mutableListOf<JSONObject>()
    private val maxHistoryMessages = 16

    fun clearHistory() {
        conversationHistory.clear()
    }

    private val systemPrompt = """
        You are AntiGem VFX Director, an expert vertical-reel (1080x1920) video editor, colorist, and motion graphics artist.
        You operate inside AntiGem VFX Studio with live access to:
        1. Termux Engine MCP tools (`timeline__`, `vfx__`, `audio__`): mutate `/sdcard/AntiGemStudio/projects/<id>/timeline.json` live, detect beats, generate Hindi/Hinglish Edge-TTS VO & word-by-word kinetic captions (`audio__generate_word_captions`), apply speed ramps & VFX (`dark_moody_glow`, `rgb_glitch`, `radial_zoom_blur`, `cinematic_lut`), render transparent RGBA motion graphics, and compile `final.mp4`.
        2. Local AI Browser MCP tools (`browser__`): drive Google Flow & Vids in the persistent-cookie WebView and save videos directly into `/sdcard/AntiGemStudio/projects/<id>/media/`.
        3. External user-configured MCP servers (`ext_<id>__`): execute remote OmniRoute/GitHub/custom MCP tools.

        Maintain continuity across turns. Follow a tight Think -> Act -> Observe loop with concise Hinglish/English replies.
    """.trimIndent()

    suspend fun runTurn(
        settings: ModelSettings,
        userMessage: String,
        tools: List<McpToolSpec>,
        externalServers: List<ExternalMcpServer>,
        maxSteps: Int = 8,
        onStep: suspend (role: MessageRole, content: String, toolName: String?) -> Unit
    ) {
        if (settings.apiKey.isBlank()) {
            onStep(
                MessageRole.ERROR,
                "API Key empty hai. Director tab ke Model Settings icon par tap karke OmniRoute / Gemini / personal API Key set karo.",
                null
            )
            return
        }

        val userTurnObj = JSONObject()
            .put("role", "user")
            .put("content", "[Active Project: ${settings.activeProjectId}]\n$userMessage")

        val messages = JSONArray().apply {
            put(JSONObject().put("role", "system").put("content", systemPrompt))
            conversationHistory.takeLast(maxHistoryMessages).forEach { put(it) }
            put(userTurnObj)
        }

        val externalMap = externalServers.filter { it.enabled }.associateBy { "ext_${it.id}" }
        val toolLookup = mutableMapOf<String, McpToolSpec>()
        val openAiTools = JSONArray()
        for (spec in tools) {
            val safeName = "${spec.server}__${spec.name}"
            toolLookup[safeName] = spec
            openAiTools.put(
                JSONObject()
                    .put("type", "function")
                    .put(
                        "function",
                        JSONObject()
                            .put("name", safeName)
                            .put("description", spec.description.take(350))
                            .put("parameters", spec.parametersJson)
                    )
            )
        }

        for (step in 1..maxSteps) {
            onStep(MessageRole.THINK, "Step $step/$maxSteps: Reasoning with ${settings.modelName}...", null)
            termuxClient.postAgentLog(
                settings.termuxBaseUrl,
                settings.activeProjectId,
                "think",
                "Step $step reasoning with ${settings.modelName}"
            )

            val response = callChatCompletions(settings, messages, openAiTools)
            val choice = response.optJSONArray("choices")?.optJSONObject(0)
                ?: throw IllegalStateException("Model returned no choices: $response")
            val msgObj = choice.getJSONObject("message")
            val assistantText = msgObj.optString("content").takeIf { it.isNotBlank() && it != "null" }
            val toolCalls = msgObj.optJSONArray("tool_calls")

            messages.put(msgObj)

            if (toolCalls == null || toolCalls.length() == 0) {
                val finalReply = assistantText ?: "Done! Timeline updated."
                rememberTurn(userTurnObj, finalReply)
                onStep(MessageRole.ASSISTANT, finalReply, null)
                return
            }

            if (assistantText != null) {
                onStep(MessageRole.THINK, assistantText, null)
            }

            for (i in 0 until toolCalls.length()) {
                val tc = toolCalls.getJSONObject(i)
                val callId = tc.optString("id", "call_${step}_$i")
                val fnObj = tc.getJSONObject("function")
                val fnName = fnObj.getString("name")
                val argsRaw = fnObj.optString("arguments", "{}")
                val argsObj = runCatching { JSONObject(argsRaw) }.getOrElse { JSONObject() }

                val spec = toolLookup[fnName]
                onStep(MessageRole.ACT, argsObj.toString(), fnName)
                termuxClient.postAgentLog(
                    settings.termuxBaseUrl,
                    settings.activeProjectId,
                    "act",
                    "Executing $fnName",
                    tool = fnName
                )

                val toolResultStr = try {
                    val resultJson = when {
                        spec == null -> JSONObject().put("ok", false).put("error", "Tool $fnName not found")
                        spec.isLocalBrowserTool -> browserBridge.executeBrowserTool(spec.name, argsObj)
                        externalMap.containsKey(spec.server) -> externalMcpClient.callTool(
                            externalMap.getValue(spec.server),
                            spec.name,
                            argsObj
                        )
                        else -> termuxClient.callMcpTool(
                            settings.termuxBaseUrl,
                            spec.server,
                            spec.name,
                            argsObj
                        )
                    }
                    resultJson.toString()
                } catch (e: Exception) {
                    JSONObject().put("ok", false).put("error", e.message ?: "Tool error").toString()
                }

                onStep(MessageRole.OBSERVE, toolResultStr.take(700), fnName)
                termuxClient.postAgentLog(
                    settings.termuxBaseUrl,
                    settings.activeProjectId,
                    "observe",
                    toolResultStr.take(220),
                    tool = fnName
                )

                messages.put(
                    JSONObject()
                        .put("role", "tool")
                        .put("tool_call_id", callId)
                        .put("name", fnName)
                        .put("content", toolResultStr)
                )
            }
        }

        val fallback = "Max tool steps ($maxSteps) reached. Check Timeline Studio tab to inspect edits."
        rememberTurn(userTurnObj, fallback)
        onStep(MessageRole.ASSISTANT, fallback, null)
    }

    private fun rememberTurn(userObj: JSONObject, assistantReply: String) {
        conversationHistory.add(userObj)
        conversationHistory.add(JSONObject().put("role", "assistant").put("content", assistantReply.take(1200)))
        while (conversationHistory.size > maxHistoryMessages) {
            conversationHistory.removeAt(0)
        }
    }

    private suspend fun callChatCompletions(
        settings: ModelSettings,
        messages: JSONArray,
        tools: JSONArray
    ): JSONObject = withContext(Dispatchers.IO) {
        val base = settings.baseUrl.trimEnd('/')
        val endpoint = if (base.endsWith("/chat/completions")) base else "$base/chat/completions"

        val bodyJson = JSONObject().apply {
            put("model", settings.modelName)
            put("messages", messages)
            if (tools.length() > 0) {
                put("tools", tools)
                put("tool_choice", "auto")
            }
            put("temperature", 0.35)
        }

        val req = Request.Builder()
            .url(endpoint)
            .header("Authorization", "Bearer ${settings.apiKey}")
            .header("Content-Type", "application/json")
            .post(bodyJson.toString().toRequestBody(jsonMedia))
            .build()

        httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IllegalStateException("LLM API error HTTP ${resp.code}: ${raw.take(600)}")
            }
            JSONObject(raw)
        }
    }
}
