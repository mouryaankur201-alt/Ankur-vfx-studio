package com.antigem.vfxstudio.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.antigem.vfxstudio.core.AgentLoop
import com.antigem.vfxstudio.core.BrowserBridge
import com.antigem.vfxstudio.core.TermuxClient
import com.antigem.vfxstudio.data.ChatMessage
import com.antigem.vfxstudio.data.McpToolSpec
import com.antigem.vfxstudio.data.MessageRole
import com.antigem.vfxstudio.data.ModelSettings
import com.antigem.vfxstudio.data.ProjectSummary
import com.antigem.vfxstudio.data.SettingsStore
import com.antigem.vfxstudio.data.StudioTab
import com.antigem.vfxstudio.data.TermuxHealth
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.UUID

class StudioViewModel(application: Application) : AndroidViewModel(application) {

    private val settingsStore = SettingsStore(application)
    val termuxClient = TermuxClient()
    val browserBridge = BrowserBridge(application)
    private val agentLoop = AgentLoop(termuxClient, browserBridge)

    val settings: StateFlow<ModelSettings> = settingsStore.settingsFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = ModelSettings()
    )

    private val _selectedTab = MutableStateFlow(StudioTab.DIRECTOR)
    val selectedTab: StateFlow<StudioTab> = _selectedTab.asStateFlow()

    private val _messages = MutableStateFlow(
        listOf(
            ChatMessage(
                id = UUID.randomUUID().toString(),
                role = MessageRole.ASSISTANT,
                content = "AntiGem VFX Director ready. Connect Termux (`127.0.0.1:8765`), set your Model API Key, aur batao kaunsa 9:16 edit ya VFX sequence banana hai!"
            )
        )
    )
    val messages: StateFlow<List<ChatMessage>> = _messages.asStateFlow()

    private val _isAgentRunning = MutableStateFlow(false)
    val isAgentRunning: StateFlow<Boolean> = _isAgentRunning.asStateFlow()

    private val _health = MutableStateFlow(TermuxHealth())
    val health: StateFlow<TermuxHealth> = _health.asStateFlow()

    private val _termuxTools = MutableStateFlow<List<McpToolSpec>>(emptyList())
    val termuxTools: StateFlow<List<McpToolSpec>> = _termuxTools.asStateFlow()

    private val _projects = MutableStateFlow<List<ProjectSummary>>(emptyList())
    val projects: StateFlow<List<ProjectSummary>> = _projects.asStateFlow()

    private val _statusToast = MutableStateFlow<String?>(null)
    val statusToast: StateFlow<String?> = _statusToast.asStateFlow()

    private var activeAgentJob: Job? = null

    init {
        refreshTermuxStatus()
    }

    fun selectTab(tab: StudioTab) {
        _selectedTab.value = tab
    }

    fun clearStatusToast() {
        _statusToast.value = null
    }

    fun saveSettings(updated: ModelSettings) {
        viewModelScope.launch {
            settingsStore.saveModelSettings(updated)
            _statusToast.value = "Settings saved (${updated.modelName})"
            refreshTermuxStatus(updated.termuxBaseUrl)
        }
    }

    fun setActiveProject(projectId: String) {
        viewModelScope.launch {
            settingsStore.setActiveProject(projectId)
        }
    }

    fun allAvailableTools(): List<McpToolSpec> =
        _termuxTools.value + browserBridge.getBrowserToolSpecs()

    fun refreshTermuxStatus(overrideUrl: String? = null) {
        val baseUrl = (overrideUrl ?: settings.value.termuxBaseUrl).trimEnd('/')
        viewModelScope.launch {
            val h = termuxClient.checkHealth(baseUrl)
            _health.value = h
            if (h.online) {
                runCatching { termuxClient.listMcpTools(baseUrl) }
                    .onSuccess { _termuxTools.value = it }
                runCatching { termuxClient.listProjects(baseUrl) }
                    .onSuccess { _projects.value = it }
            } else {
                _termuxTools.value = emptyList()
                _projects.value = emptyList()
            }
        }
    }

    fun createQuickProject(projectId: String, name: String, fps: Int = 30) {
        viewModelScope.launch {
            runCatching {
                termuxClient.callMcpTool(
                    settings.value.termuxBaseUrl,
                    "timeline",
                    "create_project",
                    JSONObject()
                        .put("project_id", projectId)
                        .put("name", name)
                        .put("fps", fps)
                )
            }.onSuccess {
                settingsStore.setActiveProject(projectId)
                refreshTermuxStatus()
                _statusToast.value = "Project '$projectId' created"
            }.onFailure {
                _statusToast.value = "Create failed: ${it.message}"
            }
        }
    }

    fun triggerFinalRender() {
        val pid = settings.value.activeProjectId
        viewModelScope.launch {
            runCatching { termuxClient.triggerRender(settings.value.termuxBaseUrl, pid) }
                .onSuccess { _statusToast.value = "Render queued for $pid" }
                .onFailure { _statusToast.value = "Render failed: ${it.message}" }
        }
    }

    fun sendDirectorPrompt(prompt: String) {
        val trimmed = prompt.trim()
        if (trimmed.isEmpty() || _isAgentRunning.value) return

        appendMessage(MessageRole.USER, trimmed)
        _isAgentRunning.value = true
        activeAgentJob = viewModelScope.launch {
            try {
                // Ensure latest Termux tools are fetched if engine is reachable.
                if (_termuxTools.value.isEmpty()) {
                    refreshTermuxStatus()
                }
                agentLoop.runTurn(
                    settings = settings.value,
                    userMessage = trimmed,
                    tools = allAvailableTools(),
                    onStep = { role, content, toolName ->
                        appendMessage(role, content, toolName)
                    }
                )
            } catch (e: Exception) {
                appendMessage(MessageRole.ERROR, e.message ?: "Agent loop failed")
            } finally {
                _isAgentRunning.value = false
            }
        }
    }

    fun stopAgent() {
        activeAgentJob?.cancel()
        activeAgentJob = null
        _isAgentRunning.value = false
        browserBridge.triggerEmergencyStop()
        appendMessage(MessageRole.ERROR, "Agent & browser actions stopped by user.")
    }

    fun clearChat() {
        _messages.value = listOf(
            ChatMessage(
                id = UUID.randomUUID().toString(),
                role = MessageRole.ASSISTANT,
                content = "Chat cleared. Ready for the next VFX sequence."
            )
        )
    }

    private fun appendMessage(role: MessageRole, content: String, toolName: String? = null) {
        val entry = ChatMessage(
            id = UUID.randomUUID().toString(),
            role = role,
            content = content,
            toolName = toolName
        )
        _messages.value = (_messages.value + entry).takeLast(150)
    }
}
