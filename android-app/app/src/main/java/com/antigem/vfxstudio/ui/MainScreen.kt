package com.antigem.vfxstudio.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.MovieFilter
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.antigem.vfxstudio.data.StudioTab
import com.antigem.vfxstudio.ui.theme.StudioColors

@Composable
fun MainScreen(viewModel: StudioViewModel) {
    val selectedTab by viewModel.selectedTab.collectAsStateWithLifecycle()
    val toast by viewModel.statusToast.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(toast) {
        if (!toast.isNullOrBlank()) {
            snackbarHostState.showSnackbar(toast!!)
            viewModel.clearStatusToast()
        }
    }

    Scaffold(
        containerColor = StudioColors.Bg,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        bottomBar = {
            NavigationBar(containerColor = StudioColors.Surface) {
                StudioTab.entries.forEach { tab ->
                    val icon = when (tab) {
                        StudioTab.DIRECTOR -> Icons.Filled.AutoAwesome
                        StudioTab.TIMELINE -> Icons.Filled.MovieFilter
                        StudioTab.BROWSER -> Icons.Filled.Language
                        StudioTab.TERMUX -> Icons.Filled.Terminal
                    }
                    NavigationBarItem(
                        selected = selectedTab == tab,
                        onClick = { viewModel.selectTab(tab) },
                        icon = { Icon(icon, contentDescription = tab.label) },
                        label = { Text(tab.label, fontSize = 11.sp, maxLines = 1) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = StudioColors.Cyan,
                            selectedTextColor = StudioColors.Cyan,
                            unselectedIconColor = StudioColors.TextSecondary,
                            unselectedTextColor = StudioColors.TextSecondary,
                            indicatorColor = StudioColors.CyanDim
                        )
                    )
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            when (selectedTab) {
                StudioTab.DIRECTOR -> DirectorTab(viewModel)
                StudioTab.TIMELINE -> TimelineStudioTab(viewModel)
                StudioTab.BROWSER -> AiBrowserTab(viewModel)
                StudioTab.TERMUX -> McpTermuxTab(viewModel)
            }
        }
    }
}
