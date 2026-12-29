package com.antigem.vfxstudio

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import com.antigem.vfxstudio.core.StudioForegroundService
import com.antigem.vfxstudio.ui.MainScreen
import com.antigem.vfxstudio.ui.StudioViewModel
import com.antigem.vfxstudio.ui.theme.AntiGemTheme

class MainActivity : ComponentActivity() {
    private val viewModel: StudioViewModel by viewModels()

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        viewModel.refreshEnvironment()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestStudioPermissions()
        runCatching {
            if (viewModel.settings.value.watchdogEnabled) {
                StudioForegroundService.start(this, viewModel.settings.value.termuxBaseUrl)
            }
        }
        setContent {
            AntiGemTheme {
                MainScreen(viewModel)
            }
        }
    }

    private fun requestStudioPermissions() {
        val needed = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                needed.add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (ContextCompat.checkSelfPermission(this, "com.termux.permission.RUN_COMMAND")
            != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add("com.termux.permission.RUN_COMMAND")
        }
        if (needed.isNotEmpty()) {
            permissionLauncher.launch(needed.toTypedArray())
        }
    }
}
