package com.antigem.vfxstudio.ui

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import android.content.Intent
import androidx.core.content.FileProvider
import com.antigem.vfxstudio.core.AgentLoop
import com.antigem.vfxstudio.core.BrowserBridge
import com.antigem.vfxstudio.core.ExternalMcpClient
import com.antigem.vfxstudio.core.StudioEngineBus
import java.io.File
import com.antigem.vfxstudio.core.StudioForegroundService
import com.antigem.vfxstudio.core.TermuxBridge
import com.antigem.vfxstudio.core.TermuxClient
import com.antigem.vfxstudio.core.TermuxEnvironmentStatus
import com.antigem.vfxstudio.data.AgentEngineMode
import com.antigem.vfxstudio.data.AssetCounts
import com.antigem.vfxstudio.data.ChatMessage
import com.antigem.vfxstudio.data.CliAgentStatus
import com.antigem.vfxstudio.data.ExternalMcpServer
import com.antigem.vfxstudio.data.McpToolSpec
import com.antigem.vfxstudio.data.MessageRole
import com.antigem.vfxstudio.data.ModelSettings
import com.antigem.vfxstudio.data.ProjectSummary
import com.antigem.vfxstudio.data.SettingsStore
import com.antigem.vfxstudio.data.StudioTab
import com.antigem.vfxstudio.data.SubagentLaneState
import com.antigem.vfxstudio.data.TermuxHealth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.UUID

class StudioViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val settingsStore = SettingsStore(application)
    val termuxClient = TermuxClient()
    val browserBridge = BrowserBridge(application)
    val externalMcpClient = ExternalMcpClient()
    private val agentLoop = AgentLoop(termuxClient, browserBridge, externalMcpClient)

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
                content = "AntiGem VFX Studio ready! Agent mode choose karo (API/OmniRoute, 4x Parallel Swarm, Antigravity, Claude Code, OpenCode) aur ek prompt mein poore 4-track edit + raw materials chala do."
            )
        )
    )
    val messages: StateFlow<List<ChatMessage>> = _messages.asStateFlow()

    private val _subagentLanes = MutableStateFlow(defaultSubagentLanes())
    val subagentLanes: StateFlow<List<SubagentLaneState>> = _subagentLanes.asStateFlow()

    private val _cliAgents = MutableStateFlow<List<CliAgentStatus>>(emptyList())
    val cliAgents: StateFlow<List<CliAgentStatus>> = _cliAgents.asStateFlow()

    private val _assetCounts = MutableStateFlow(AssetCounts())
    val assetCounts: StateFlow<AssetCounts> = _assetCounts.asStateFlow()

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

    private val _externalTools = MutableStateFlow<List<McpToolSpec>>(emptyList())
    val externalTools: StateFlow<List<McpToolSpec>> = _externalTools.asStateFlow()

    private val _projects = MutableStateFlow<List<ProjectSummary>>(emptyList())
    val projects: StateFlow<List<ProjectSummary>> = _projects.asStateFlow()

    private val _statusToast = MutableStateFlow<String?>(null)
    val statusToast: StateFlow<String?> = _statusToast.asStateFlow()

    private var activeAgentJob: Job? = null

    init {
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

    private fun defaultSubagentLanes(): List<SubagentLaneState> = listOf(
        SubagentLaneState("cut_pacing", "CUT & PACE"),
        SubagentLaneState("vfx_color", "VFX & LUT"),
        SubagentLaneState("motion_gfx", "MOTION GFX"),
        SubagentLaneState("audio_vo", "AUDIO & VO")
    )

    fun selectTab(tab: StudioTab) {
        _selectedTab.value = tab
        if (tab == StudioTab.TERMUX) {
            refreshEnvironment()
            refreshLogs()
            if (_health.value.online) {
                viewModelScope.launch { syncEngineCatalog(settings.value.termuxBaseUrl) }
            }
        }
    }

    fun clearStatusToast() {
        _statusToast.value = null
    }

    fun refreshEnvironment() {
        _envStatus.value = TermuxBridge.inspectEnvironment(appContext)
    }

    fun setAgentMode(mode: AgentEngineMode) {
        viewModelScope.launch {
            settingsStore.setAgentMode(mode)
            _statusToast.value = "Agent mode: ${mode.label}"
        }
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

    fun addExternalMcpServer(name: String, url: String, apiKey: String) {
        val cleanUrl = url.trim()
        if (cleanUrl.isBlank()) return
        val newItem = ExternalMcpServer(
            id = "mcp_${UUID.randomUUID().toString().take(8)}",
            name = name.trim().ifBlank { "Custom MCP" },
            url = cleanUrl,
            apiKey = apiKey.trim(),
            enabled = true
        )
        viewModelScope.launch {
            settingsStore.saveExternalMcpServers(settings.value.externalMcpServers + newItem)
            _statusToast.value = "Added MCP: ${newItem.name}"
        }
    }

    fun toggleExternalMcpServer(id: String, enabled: Boolean) {
        viewModelScope.launch {
            val next = settings.value.externalMcpServers.map {
                if (it.id == id) it.copy(enabled = enabled) else it
            }
            settingsStore.saveExternalMcpServers(next)
        }
    }

    fun removeExternalMcpServer(id: String) {
        viewModelScope.launch {
            val next = settings.value.externalMcpServers.filterNot { it.id == id }
            settingsStore.saveExternalMcpServers(next)
            _statusToast.value = "Removed custom MCP"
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

    fun generateRawMaterialPack() {
        viewModelScope.launch {
            runCatching { termuxClient.generateAssetPack(settings.value.termuxBaseUrl, overwrite = false) }
                .onSuccess { res ->
                    val count = res.optInt("created_count", 0)
                    _assetCounts.value = termuxClient.getAssetCounts(settings.value.termuxBaseUrl)
                    _statusToast.value = if (count > 0) {
                        "Generated $count starter LUTs/SFX/loops!"
                    } else {
                        "Raw material pack already ready!"
                    }
                }
                .onFailure { _statusToast.value = "Pack error: ${it.message}" }
        }
    }

    fun importRawMediaFromUri(uri: Uri) {
        val pid = settings.value.activeProjectId
        viewModelScope.launch {
            runCatching {
                val (name, bytes) = withContext(Dispatchers.IO) {
                    var resolved = "media_${System.currentTimeMillis()}.mp4"
                    appContext.contentResolver.query(uri, null, null, null, null)?.use { c ->
                        val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0 && c.moveToFirst()) {
                            resolved = c.getString(idx) ?: resolved
                        }
                    }
                    val raw = appContext.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: throw IllegalStateException("Cannot read selected file")
                    resolved.replace(Regex("[^A-Za-z0-9._-]"), "_") to raw
                }
                termuxClient.uploadRawMedia(settings.value.termuxBaseUrl, pid, name, bytes)
            }.onSuccess { res ->
                _statusToast.value = "Imported to ${res.optString("path")}"
            }.onFailure {
                _statusToast.value = "Import failed: ${it.message}"
            }
        }
    }

    fun launchParallelSwarm(goal: String = "dark moody glow reel edit", headlineText: String = "ANTIGEM VFX") {
        if (_isAgentRunning.value) return
        val pid = settings.value.activeProjectId
        appendMessage(MessageRole.USER, "[4x Swarm] $goal")
        _isAgentRunning.value = true
        _subagentLanes.value = defaultSubagentLanes().map {
            it.copy(status = "running", message = "Working in parallel...", elapsedMs = 0L)
        }
        activeAgentJob = viewModelScope.launch {
            try {
                val res = termuxClient.runParallelSwarm(
                    baseUrl = settings.value.termuxBaseUrl,
                    projectId = pid,
                    goal = goal,
                    headlineText = headlineText,
                    plannerSettings = settings.value
                )
                val lanesArr = res.optJSONArray("lanes")
                val updated = defaultSubagentLanes().toMutableList()
                if (lanesArr != null) {
                    for (i in 0 until lanesArr.length()) {
                        val o = lanesArr.getJSONObject(i)
                        val laneKey = o.optString("lane")
                        val idx = updated.indexOfFirst { it.lane == laneKey }
                        if (idx >= 0) {
                            updated[idx] = updated[idx].copy(
                                status = if (o.optBoolean("ok")) "done" else "error",
                                message = o.optString("message").ifBlank { o.optString("error") },
                                elapsedMs = o.optLong("elapsed_ms", 0L)
                            )
                        }
                    }
                }
                _subagentLanes.value = updated
                val totalMs = res.optLong("total_elapsed_ms", 0L)
                appendMessage(
                    MessageRole.ASSISTANT,
                    "4x Parallel Swarm done in ${totalMs}ms!\n" +
                        updated.joinToString("\n") { "• ${it.label}: ${it.message} (${it.elapsedMs}ms)" }
                )
                syncEngineCatalog(settings.value.termuxBaseUrl)
            } catch (e: Exception) {
                _subagentLanes.value = _subagentLanes.value.map {
                    it.copy(status = "error", message = e.message ?: "Failed")
                }
                appendMessage(MessageRole.ERROR, "Swarm error: ${e.message}")
            } finally {
                _isAgentRunning.value = false
            }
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
        _termuxTools.value + browserBridge.getBrowserToolSpecs() + _externalTools.value

    fun activeToolsForAgent(): List<McpToolSpec> {
        val enabled = settings.value.enabledMcpServers
        val extEnabled = settings.value.externalMcpServers
            .filter { it.enabled }
            .map { "ext_${it.id}" }
            .toSet()
        return allAvailableTools().filter { enabled.contains(it.server) || extEnabled.contains(it.server) }
    }

    fun syncExternalMcpTools() {
        viewModelScope.launch {
            val discovered = mutableListOf<McpToolSpec>()
            for (srv in settings.value.externalMcpServers.filter { it.enabled }) {
                runCatching { externalMcpClient.listTools(srv) }
                    .onSuccess { discovered.addAll(it) }
                    .onFailure { _statusToast.value = "MCP '${srv.name}': ${it.message}" }
            }
            _externalTools.value = discovered
            if (discovered.isNotEmpty()) {
                _statusToast.value = "Synced ${discovered.size} external MCP tool(s)!"
            }
        }
    }

    private suspend fun syncEngineCatalog(baseUrl: String) {
        runCatching { termuxClient.listMcpTools(baseUrl) }
            .onSuccess { _termuxTools.value = it }
        runCatching { termuxClient.listProjects(baseUrl) }
            .onSuccess { _projects.value = it }
        runCatching { termuxClient.getCliAgentStatus(baseUrl) }
            .onSuccess { _cliAgents.value = it }
        runCatching { termuxClient.getAssetCounts(baseUrl) }
            .onSuccess { _assetCounts.value = it }
        if (settings.value.externalMcpServers.any { it.enabled }) {
            syncExternalMcpTools()
        }
    }

    fun installCliAgent(agentId: String) {
        val script = TermuxBridge.cliInstallScript(agentId)
        val res = TermuxBridge.runInTermux(
            context = appContext,
            script = script,
            background = false,
            label = "Install $agentId"
        )
        res.onSuccess { _statusToast.value = it }
            .onFailure { _statusToast.value = it.message }
    }

    fun undoTimeline(projectId: String = settings.value.activeProjectId) {
        viewModelScope.launch {
            runCatching { termuxClient.undoTimeline(settings.value.termuxBaseUrl, projectId) }
                .onSuccess { _statusToast.value = if (it.optBoolean("ok")) "Undid last edit" else "Nothing to undo" }
                .onFailure { _statusToast.value = "Undo error: ${it.message}" }
        }
    }

    fun redoTimeline(projectId: String = settings.value.activeProjectId) {
        viewModelScope.launch {
            runCatching { termuxClient.redoTimeline(settings.value.termuxBaseUrl, projectId) }
                .onSuccess { _statusToast.value = if (it.optBoolean("ok")) "Redid edit" else "Nothing to redo" }
                .onFailure { _statusToast.value = "Redo error: ${it.message}" }
        }
    }

    fun shareProjectExport(projectId: String = settings.value.activeProjectId) {
        viewModelScope.launch {
            runCatching {
                val bytes = termuxClient.downloadExportBytes(settings.value.termuxBaseUrl, projectId, "final.mp4")
                val cacheDir = File(appContext.cacheDir, "exports").apply { mkdirs() }
                val outFile = File(cacheDir, "${projectId}_final.mp4")
                withContext(Dispatchers.IO) { outFile.writeBytes(bytes) }
                val uri = FileProvider.getUriForFile(
                    appContext,
                    "${appContext.packageName}.fileprovider",
                    outFile
                )
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "video/mp4"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                val chooser = Intent.createChooser(shareIntent, "Share AntiGem Export").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                appContext.startActivity(chooser)
            }.onFailure {
                _statusToast.value = "Share failed: ${it.message}"
            }
        }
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
                _cliAgents.value = emptyList()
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

        val mode = settings.value.agentMode
        when (mode) {
            AgentEngineMode.SWARM -> {
                launchParallelSwarm(goal = trimmed, headlineText = trimmed.take(20).uppercase())
            }
            AgentEngineMode.ANTIGRAVITY, AgentEngineMode.CLAUDE_CODE, AgentEngineMode.OPENCODE -> {
                appendMessage(MessageRole.USER, "[${mode.label}] $trimmed")
                _isAgentRunning.value = true
                activeAgentJob = viewModelScope.launch {
                    try {
                        appendMessage(MessageRole.THINK, "Running ${mode.label} via Termux engine...")
                        val res = termuxClient.runCliAgent(
                            baseUrl = settings.value.termuxBaseUrl,
                            agentId = mode.id,
                            prompt = trimmed,
                            settings = settings.value
                        )
                        val out = res.optString("stdout").ifBlank { res.optString("stderr") }
                        appendMessage(
                            if (res.optBoolean("ok")) MessageRole.ASSISTANT else MessageRole.ERROR,
                            out.ifBlank { "${mode.label} exited with code ${res.optInt("returncode")}" },
                            toolName = mode.label
                        )
                    } catch (e: Exception) {
                        appendMessage(MessageRole.ERROR, e.message ?: "${mode.label} failed")
                    } finally {
                        _isAgentRunning.value = false
                    }
                }
            }
            AgentEngineMode.DIRECT_API -> {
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
                            externalServers = settings.value.externalMcpServers,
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
        agentLoop.clearHistory()
        _messages.value = listOf(
            ChatMessage(
                id = UUID.randomUUID().toString(),
                role = MessageRole.ASSISTANT,
                content = "Chat & memory cleared. Ready for the next VFX sequence."
            )
        )
        _subagentLanes.value = defaultSubagentLanes()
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
