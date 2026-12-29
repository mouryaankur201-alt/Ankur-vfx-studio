package com.antigem.vfxstudio.data

import org.json.JSONObject

enum class StudioTab(val label: String) {
    DIRECTOR("Director"),
    TIMELINE("Timeline"),
    BROWSER("AI Browser"),
    TERMUX("MCP & Termux")
}

enum class MessageRole {
    USER, ASSISTANT, THINK, ACT, OBSERVE, ERROR
}

data class ChatMessage(
    val id: String,
    val role: MessageRole,
    val content: String,
    val toolName: String? = null,
    val timestampMs: Long = System.currentTimeMillis()
)

data class ModelPreset(
    val label: String,
    val baseUrl: String,
    val modelName: String
)

val DEFAULT_MCP_SERVERS: Set<String> = setOf("timeline", "vfx", "audio", "browser")

val MODEL_PRESETS: List<ModelPreset> = listOf(
    ModelPreset(
        label = "Gemini",
        baseUrl = "https://generativelanguage.googleapis.com/v1beta/openai",
        modelName = "gemini-2.5-flash"
    ),
    ModelPreset(
        label = "OpenRouter",
        baseUrl = "https://openrouter.ai/api/v1",
        modelName = "google/gemini-2.5-flash"
    ),
    ModelPreset(
        label = "Groq",
        baseUrl = "https://api.groq.com/openai/v1",
        modelName = "llama-3.3-70b-versatile"
    ),
    ModelPreset(
        label = "Ollama",
        baseUrl = "http://127.0.0.1:11434/v1",
        modelName = "qwen2.5:7b"
    )
)

data class ModelSettings(
    val baseUrl: String = "https://generativelanguage.googleapis.com/v1beta/openai",
    val modelName: String = "gemini-2.5-flash",
    val apiKey: String = "",
    val termuxBaseUrl: String = "http://127.0.0.1:8765",
    val activeProjectId: String = "demo_reel",
    val flowUrl: String = "https://labs.google/fx/tools/flow",
    val vidsUrl: String = "https://docs.google.com/videos",
    val enabledMcpServers: Set<String> = DEFAULT_MCP_SERVERS,
    val watchdogEnabled: Boolean = true
)

data class McpToolSpec(
    val server: String,
    val name: String,
    val qualifiedName: String,
    val description: String,
    val parametersJson: JSONObject,
    val isLocalBrowserTool: Boolean = false
)

data class TermuxHealth(
    val online: Boolean = false,
    val status: String = "offline",
    val studioRoot: String = "/sdcard/AntiGemStudio",
    val projectCount: Int = 0,
    val mcpServers: List<String> = emptyList(),
    val wsEndpoint: String = "ws://127.0.0.1:8765/ws/timeline",
    val latencyMs: Long = -1L,
    val error: String? = null
)

data class ProjectSummary(
    val projectId: String,
    val name: String,
    val fps: Int,
    val durationSec: Double,
    val videoCount: Int,
    val vfxCount: Int,
    val mgCount: Int,
    val audioCount: Int,
    val beatsCount: Int,
    val lastExportPath: String?
)

data class PendingBrowserApproval(
    val id: String,
    val toolName: String,
    val summary: String,
    val argsJson: String
)

data class BrowserLogEntry(
    val message: String,
    val level: String = "info",
    val timestampMs: Long = System.currentTimeMillis()
)
