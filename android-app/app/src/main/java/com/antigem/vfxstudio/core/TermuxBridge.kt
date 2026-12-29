package com.antigem.vfxstudio.core

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import java.io.File

data class TermuxEnvironmentStatus(
    val termuxInstalled: Boolean,
    val runCommandGranted: Boolean,
    val storageGranted: Boolean,
    val batteryUnrestricted: Boolean
)

/**
 * AntiGem-style one-tap bridge to Termux using the official `com.termux.RUN_COMMAND` intent.
 * Eliminates manual terminal copy-pasting for setup, starting, stopping, and log reading.
 */
object TermuxBridge {

    const val TERMUX_PACKAGE = "com.termux"
    const val PERMISSION_RUN_COMMAND = "com.termux.permission.RUN_COMMAND"
    private const val ACTION_RUN_COMMAND = "com.termux.RUN_COMMAND"
    private const val SERVICE_RUN_COMMAND = "com.termux.app.RunCommandService"
    private const val TERMUX_BASH = "/data/data/com.termux/files/usr/bin/bash"
    private const val REPO_URL = "https://github.com/mouryaankur201-alt/Ankur-vfx-studio.git"

    const val ENGINE_LOG_PATH = "/sdcard/AntiGemStudio/engine.log"

    val ONE_TAP_SETUP_SCRIPT: String = """
        mkdir -p /sdcard/AntiGemStudio
        exec > >(tee -a /sdcard/AntiGemStudio/engine.log) 2>&1
        echo "=== [AntiGem VFX Studio] One-Tap Setup Starting ==="
        if ! command -v git >/dev/null 2>&1; then
          pkg update -y && pkg install -y git
        fi
        if [ -d "${'$'}HOME/Ankur-vfx-studio/.git" ]; then
          cd "${'$'}HOME/Ankur-vfx-studio" && git pull --ff-only || true
        else
          git clone "$REPO_URL" "${'$'}HOME/Ankur-vfx-studio"
        fi
        cd "${'$'}HOME/Ankur-vfx-studio/termux-engine"
        chmod +x termux_setup.sh
        ./termux_setup.sh
        pkill -f "orchestrator.py" >/dev/null 2>&1 || true
        nohup python3 orchestrator.py >> /sdcard/AntiGemStudio/engine.log 2>&1 &
        echo "=== [AntiGem VFX Studio] Engine launched on 127.0.0.1:8765 ==="
    """.trimIndent()

    val ONE_TAP_START_SCRIPT: String = """
        mkdir -p /sdcard/AntiGemStudio
        if command -v termux-wake-lock >/dev/null 2>&1; then termux-wake-lock || true; fi
        DIR="${'$'}HOME/Ankur-vfx-studio/termux-engine"
        if [ ! -f "${'$'}DIR/orchestrator.py" ]; then
          DIR="${'$'}HOME/antigem-vfx-studio/termux-engine"
        fi
        if [ ! -f "${'$'}DIR/orchestrator.py" ]; then
          echo "Engine not installed yet — run Setup & Start!" >> /sdcard/AntiGemStudio/engine.log
          exit 1
        fi
        cd "${'$'}DIR"
        pkill -f "orchestrator.py" >/dev/null 2>&1 || true
        nohup python3 orchestrator.py >> /sdcard/AntiGemStudio/engine.log 2>&1 &
        echo "=== [AntiGem VFX Studio] Started orchestrator.py (PID ${'$'}!, wake-lock active) ===" >> /sdcard/AntiGemStudio/engine.log
    """.trimIndent()

    val ONE_TAP_STOP_SCRIPT: String = """
        pkill -f "orchestrator.py" >/dev/null 2>&1 || true
        if command -v termux-wake-unlock >/dev/null 2>&1; then termux-wake-unlock || true; fi
        echo "=== [AntiGem VFX Studio] Engine stopped ===" >> /sdcard/AntiGemStudio/engine.log
    """.trimIndent()

    fun cliInstallScript(agentId: String): String = when (agentId) {
        "claude_code" -> "pkg install -y nodejs-lts && npm install -g @anthropic-ai/claude-code"
        "opencode" -> "pkg install -y nodejs-lts && npm install -g opencode-ai"
        "omniroute" -> "pkg install -y nodejs-lts && npm install -g omniroute && omniroute"
        else -> "echo 'Install Antigravity CLI per docs inside Termux'"
    }

    fun inspectEnvironment(context: Context): TermuxEnvironmentStatus {
        val termuxInstalled = isTermuxInstalled(context)
        val runCmdGranted = ContextCompat.checkSelfPermission(
            context,
            PERMISSION_RUN_COMMAND
        ) == PackageManager.PERMISSION_GRANTED
        val storageGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(
                context,
                android.Manifest.permission.WRITE_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
        }
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val batteryUnrestricted = pm?.isIgnoringBatteryOptimizations(context.packageName) ?: true

        return TermuxEnvironmentStatus(
            termuxInstalled = termuxInstalled,
            runCommandGranted = runCmdGranted,
            storageGranted = storageGranted,
            batteryUnrestricted = batteryUnrestricted
        )
    }

    fun isTermuxInstalled(context: Context): Boolean = runCatching {
        context.packageManager.getPackageInfo(TERMUX_PACKAGE, 0)
        true
    }.getOrDefault(false)

    /** Dispatch a bash script directly to Termux via RUN_COMMAND intent. */
    fun runInTermux(
        context: Context,
        script: String,
        background: Boolean,
        label: String
    ): Result<String> {
        if (!isTermuxInstalled(context)) {
            copyToClipboard(context, label, script)
            return Result.failure(
                IllegalStateException("Termux app installed nahi hai. Setup script clipboard par copy kar di hai.")
            )
        }

        val intent = Intent(ACTION_RUN_COMMAND).apply {
            component = ComponentName(TERMUX_PACKAGE, SERVICE_RUN_COMMAND)
            putExtra("com.termux.RUN_COMMAND_PATH", TERMUX_BASH)
            putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf("-lc", script))
            putExtra("com.termux.RUN_COMMAND_WORKDIR", "/data/data/com.termux/files/home")
            putExtra("com.termux.RUN_COMMAND_BACKGROUND", background)
            putExtra("com.termux.RUN_COMMAND_SESSION_ACTION", if (background) "0" else "1")
            putExtra("com.termux.RUN_COMMAND_LABEL", label)
        }

        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
            "Sent '$label' to Termux"
        }.recoverCatching { err ->
            copyToClipboard(context, label, script)
            throw IllegalStateException(
                "Termux launch blocked (${err.message}). Make sure RUN_COMMAND permission & allow-external-apps=true are enabled. Script copied to clipboard!"
            )
        }
    }

    fun openTermuxApp(context: Context): Boolean {
        val launch = context.packageManager.getLaunchIntentForPackage(TERMUX_PACKAGE) ?: return false
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(launch)
        return true
    }

    fun openStorageSettings(context: Context) {
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                data = Uri.parse("package:${context.packageName}")
            }
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:${context.packageName}")
            }
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
    }

    fun openBatteryOptimizationSettings(context: Context) {
        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:${context.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }.onFailure {
            val fallback = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { context.startActivity(fallback) }
        }
    }

    fun openAppInfoSettings(context: Context) {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.parse("package:${context.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
    }

    fun readLocalEngineLog(maxLines: Int = 80): List<String> = runCatching {
        val f = File(ENGINE_LOG_PATH)
        if (!f.isFile || !f.canRead()) return@runCatching emptyList()
        f.readLines().takeLast(maxLines)
    }.getOrDefault(emptyList())

    fun clearLocalEngineLog() {
        runCatching {
            val f = File(ENGINE_LOG_PATH)
            if (f.isFile && f.canWrite()) f.writeText("")
        }
    }

    fun copyToClipboard(context: Context, label: String, text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText(label, text))
    }
}
