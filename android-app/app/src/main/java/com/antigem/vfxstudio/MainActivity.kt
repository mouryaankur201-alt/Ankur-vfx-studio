package com.antigem.vfxstudio

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import com.antigem.vfxstudio.ui.MainScreen
import com.antigem.vfxstudio.ui.StudioViewModel
import com.antigem.vfxstudio.ui.theme.AntiGemTheme

class MainActivity : ComponentActivity() {
    private val viewModel: StudioViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            AntiGemTheme {
                MainScreen(viewModel)
            }
        }
    }
}
