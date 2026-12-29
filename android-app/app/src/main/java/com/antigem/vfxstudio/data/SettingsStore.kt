package com.antigem.vfxstudio.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.studioDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "antigem_vfx_settings"
)

class SettingsStore(private val context: Context) {

    private object Keys {
        val BASE_URL = stringPreferencesKey("base_url")
        val MODEL_NAME = stringPreferencesKey("model_name")
        val API_KEY = stringPreferencesKey("api_key")
        val TERMUX_URL = stringPreferencesKey("termux_base_url")
        val ACTIVE_PROJECT = stringPreferencesKey("active_project_id")
        val FLOW_URL = stringPreferencesKey("flow_url")
        val VIDS_URL = stringPreferencesKey("vids_url")
    }

    val settingsFlow: Flow<ModelSettings> = context.studioDataStore.data.map { prefs ->
        ModelSettings(
            baseUrl = prefs[Keys.BASE_URL] ?: "https://generativelanguage.googleapis.com/v1beta/openai",
            modelName = prefs[Keys.MODEL_NAME] ?: "gemini-2.5-flash",
            apiKey = prefs[Keys.API_KEY] ?: "",
            termuxBaseUrl = prefs[Keys.TERMUX_URL] ?: "http://127.0.0.1:8765",
            activeProjectId = prefs[Keys.ACTIVE_PROJECT] ?: "demo_reel",
            flowUrl = prefs[Keys.FLOW_URL] ?: "https://labs.google/fx/tools/flow",
            vidsUrl = prefs[Keys.VIDS_URL] ?: "https://docs.google.com/videos"
        )
    }

    suspend fun saveModelSettings(settings: ModelSettings) {
        context.studioDataStore.edit { prefs ->
            prefs[Keys.BASE_URL] = settings.baseUrl.trim().trimEnd('/')
            prefs[Keys.MODEL_NAME] = settings.modelName.trim()
            prefs[Keys.API_KEY] = settings.apiKey.trim()
            prefs[Keys.TERMUX_URL] = settings.termuxBaseUrl.trim().trimEnd('/')
            prefs[Keys.ACTIVE_PROJECT] = settings.activeProjectId.trim()
            prefs[Keys.FLOW_URL] = settings.flowUrl.trim()
            prefs[Keys.VIDS_URL] = settings.vidsUrl.trim()
        }
    }

    suspend fun setActiveProject(projectId: String) {
        context.studioDataStore.edit { prefs ->
            prefs[Keys.ACTIVE_PROJECT] = projectId.trim()
        }
    }
}
