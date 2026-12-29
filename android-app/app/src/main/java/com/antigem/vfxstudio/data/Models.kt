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

data class ModelSettings(
    val baseUrl: String = "https://generativelanguage.googleapis.com/v1beta/openai",
    val modelName: String = "gemini-2.5-flash",
    val apiKey: String = "",
    val termuxBaseUrl: String = "http://127.0.0.1:8765",
    val activeProjectId: String = "demo_reel",
    val flowUrl: String = "https://labs.google/fx/tools/flow",
    val vidsUrl: String = "https://docs.google.com/videos"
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
