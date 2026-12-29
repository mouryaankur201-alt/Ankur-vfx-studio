package com.antigem.vfxstudio.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.antigem.vfxstudio.core.AgentLoop
import com.antigem.vfxstudio.core.BrowserBridge
import com.antigem.vfxstudio.core.StudioEngineBus
import com.antigem.vfxstudio.core.StudioForegroundService
import com.antigem.vfxstudio.core.TermuxBridge
import com.antigem.vfxstudio.core.TermuxClient
import com.antigem.vfxstudio.core.TermuxEnvironmentStatus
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
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.UUID

class StudioViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val settingsStore = SettingsStore(application)
    val termuxClient = TermuxClient()
    val browserBridge = BrowserBridge(application)
    private val agentLoop = AgentLoop(termuxClient, browserBridge)

    val settings: StateFlow<ModelSettings> = settingsStore.settingsFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = ModelSettings()
    )

    val serviceRunning: StateFlow<Boolean> = StudioEngineBus.serviceRunning

    private val _selectedTab = MutableStateFlow(StudioTab.DIRECTOR)
    val selectedTab: StateFlow<StudioTab> = _selectedTab.asStateFlow()

    private val _messages = MutableStateFlow(
        listOf(
            ChatMessage(
                id = UUID.randomUUID().toString(),
                role = MessageRole.ASSISTANT,
                content = "AntiGem VFX Director ready. MCP & Termux tab se 1-tap Setup & Start karo, apna Model Preset / API Key set karo, aur direct 9:16 edit command do!"
            )
        )
    )
    val messages: StateFlow<List<ChatMessage>> = _messages.asStateFlow()

    private val _isAgentRunning = MutableStateFlow(false)
    val isAgentRunning: StateFlow<Boolean> = _isAgentRunning.asStateFlow()

    private val _health = MutableStateFlow(TermuxHealth())
    val health: StateFlow<TermuxHealth> = _health.asStateFlow()

    private val _envStatus = MutableStateFlow(TermuxBridge.inspectEnvironment(appContext))
    val envStatus: StateFlow<TermuxEnvironmentStatus> = _envStatus.asStateFlow()

    private val _engineLogs = MutableStateFlow<List<String>>(emptyList())
    val engineLogs: StateFlow<List<String>> = _engineLogs.asStateFlow()

    private val _termuxTools = MutableStateFlow<List<McpToolSpec>>(emptyList())
    val termuxTools: StateFlow<List<McpToolSpec>> = _termuxTools.asStateFlow()

    private val _projects = MutableStateFlow<List<ProjectSummary>>(emptyList())
    val projects: StateFlow<List<ProjectSummary>> = _projects.asStateFlow()

    private val _statusToast = MutableStateFlow<String?>(null)
    val statusToast: StateFlow<String?> = _statusToast.asStateFlow()

    private var activeAgentJob: Job? = null

    init {
        // Mirror live health updates pushed by StudioForegroundService
        viewModelScope.launch {
            StudioEngineBus.health.collectLatest { h ->
                val wasOnline = _health.value.online
                _health.value = h
                if (h.online && (!wasOnline || _termuxTools.value.isEmpty())) {
                    syncEngineCatalog(settings.value.termuxBaseUrl)
                }
            }
        }
        refreshTermuxStatus()
        refreshLogs()
    }

    fun selectTab(tab: StudioTab) {
        _selectedTab.value = tab
        if (tab == StudioTab.TERMUX) {
            refreshEnvironment()
            refreshLogs()
        }
    }

    fun clearStatusToast() {
        _statusToast.value = null
    }

    fun refreshEnvironment() {
        _envStatus.value = TermuxBridge.inspectEnvironment(appContext)
    }

    fun saveSettings(updated: ModelSettings) {
        viewModelScope.launch {
            settingsStore.saveModelSettings(updated)
            _statusToast.value = "Settings saved (${updated.modelName})"
            if (updated.watchdogEnabled) {
                StudioForegroundService.start(appContext, updated.termuxBaseUrl)
            }
            refreshTermuxStatus(updated.termuxBaseUrl)
        }
    }

    fun setActiveProject(projectId: String) {
        viewModelScope.launch {
            settingsStore.setActiveProject(projectId)
        }
    }

    fun toggleMcpServer(server: String, enabled: Boolean) {
        viewModelScope.launch {
            settingsStore.setMcpServerEnabled(server, enabled)
            _statusToast.value = "${server.uppercase()} MCP ${if (enabled) "enabled" else "paused"}"
        }
    }

    fun toggleForegroundService(enabled: Boolean) {
        viewModelScope.launch {
            settingsStore.setWatchdogEnabled(enabled)
            if (enabled) {
                runCatching { StudioForegroundService.start(appContext, settings.value.termuxBaseUrl) }
                    .onSuccess { _statusToast.value = "Background service started" }
                    .onFailure { _statusToast.value = "Service start failed: ${it.message}" }
            } else {
                StudioForegroundService.stop(appContext)
                _statusToast.value = "Background service stopped"
            }
        }
    }

    fun oneTapSetupAndStart() {
        refreshEnvironment()
        val result = TermuxBridge.runInTermux(
            context = appContext,
            script = TermuxBridge.ONE_TAP_SETUP_SCRIPT,
            background = false,
            label = "AntiGem Setup & Start"
        )
        result.onSuccess { msg ->
            _statusToast.value = "$msg (auto-connecting...)"
            if (settings.value.watchdogEnabled) {
                runCatching { StudioForegroundService.start(appContext, settings.value.termuxBaseUrl) }
            }
        }.onFailure { err ->
            _statusToast.value = err.message
        }
    }

    fun oneTapStartEngine() {
        refreshEnvironment()
        val result = TermuxBridge.runInTermux(
            context = appContext,
            script = TermuxBridge.ONE_TAP_START_SCRIPT,
            background = true,
            label = "Start AntiGem Engine"
        )
        result.onSuccess {
            _statusToast.value = "Starting Termux engine in background..."
            if (settings.value.watchdogEnabled) {
                runCatching { StudioForegroundService.start(appContext, settings.value.termuxBaseUrl) }
            }
        }.onFailure { err ->
            _statusToast.value = err.message
        }
    }

    fun oneTapStopEngine() {
        viewModelScope.launch {
            val graceful = termuxClient.shutdownEngine(settings.value.termuxBaseUrl)
            if (!graceful) {
                TermuxBridge.runInTermux(
                    context = appContext,
                    script = TermuxBridge.ONE_TAP_STOP_SCRIPT,
                    background = true,
                    label = "Stop AntiGem Engine"
                )
            }
            _statusToast.value = "Stop signal sent to engine"
            refreshTermuxStatus()
            refreshLogs()
        }
    }

    fun refreshLogs() {
        viewModelScope.launch {
            val local = TermuxBridge.readLocalEngineLog(100)
            val lines = if (local.isNotEmpty()) {
                local
            } else if (_health.value.online) {
                termuxClient.fetchLogs(settings.value.termuxBaseUrl, 100)
            } else {
                emptyList()
            }
            _engineLogs.value = lines
        }
    }

    fun clearLogs() {
        TermuxBridge.clearLocalEngineLog()
        _engineLogs.value = emptyList()
    }

    fun allAvailableTools(): List<McpToolSpec> =
        _termuxTools.value + browserBridge.getBrowserToolSpecs()

    fun activeToolsForAgent(): List<McpToolSpec> {
        val enabled = settings.value.enabledMcpServers
        return allAvailableTools().filter { enabled.contains(it.server) }
    }

    private suspend fun syncEngineCatalog(baseUrl: String) {
        runCatching { termuxClient.listMcpTools(baseUrl) }
            .onSuccess { _termuxTools.value = it }
        runCatching { termuxClient.listProjects(baseUrl) }
            .onSuccess { _projects.value = it }
    }

    fun refreshTermuxStatus(overrideUrl: String? = null) {
        val baseUrl = (overrideUrl ?: settings.value.termuxBaseUrl).trimEnd('/')
        refreshEnvironment()
        viewModelScope.launch {
            val h = termuxClient.checkHealth(baseUrl)
            StudioEngineBus.updateHealth(h)
            _health.value = h
            if (h.online) {
                syncEngineCatalog(baseUrl)
            } else {
                _termuxTools.value = emptyList()
                _projects.value = emptyList()
            }
            refreshLogs()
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
                if (_termuxTools.value.isEmpty() && _health.value.online) {
                    syncEngineCatalog(settings.value.termuxBaseUrl)
                }
                agentLoop.runTurn(
                    settings = settings.value,
                    userMessage = trimmed,
                    tools = activeToolsForAgent(),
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
