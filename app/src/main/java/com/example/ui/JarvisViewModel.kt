package com.example.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.lifecycle.AndroidViewModel
import com.example.model.AssistantVoice
import com.example.model.AvatarStyle
import com.example.runtime.JarvisRuntime
import com.example.runtime.JarvisUiState
import com.example.service.FloatingMicService
import kotlinx.coroutines.flow.StateFlow

class JarvisViewModel(application: Application) : AndroidViewModel(application) {

    private val runtime = JarvisRuntime.getInstance(application)
    val uiState: StateFlow<JarvisUiState> = runtime.uiState

    fun refreshCapabilities() {
        runtime.refreshCapabilities()
    }

    fun setAppInForeground(inForeground: Boolean) {
        runtime.setAppInForeground(inForeground)
    }

    fun selectVoice(voice: AssistantVoice) {
        runtime.selectVoice(voice)
    }

    fun selectAvatarStyle(style: AvatarStyle) {
        runtime.selectAvatarStyle(style)
    }

    fun toggleHindiCaptions() {
        runtime.toggleHindiCaptions()
    }

    fun openApiKeyDialog(reason: String? = null) {
        runtime.openApiKeyDialog(reason)
    }

    fun dismissApiKeyDialog() {
        runtime.dismissApiKeyDialog()
    }

    fun saveApiKey(key: String) {
        runtime.saveApiKey(key)
    }

    fun clearApiKey() {
        runtime.clearApiKey()
    }

    fun startVoiceSession(
        micGranted: Boolean,
        openConsole: Boolean = false,
        initialPrompt: String? = null
    ) {
        runtime.startVoiceSession(
            micGranted = micGranted,
            openConsole = openConsole,
            initialPrompt = initialPrompt,
            backgroundTriggered = false
        )
    }

    fun triggerBriefing(micGranted: Boolean) {
        runtime.triggerBriefing(micGranted)
    }

    fun openFullConsole() {
        runtime.openConsole()
    }

    fun enableMicrophoneMidSession() {
        runtime.enableMicrophoneMidSession()
    }

    fun toggleMute() {
        runtime.toggleMute()
    }

    fun sendTypedCommand(text: String) {
        runtime.sendTypedCommand(text)
    }

    fun endVoiceSession(closeConsole: Boolean = true) {
        runtime.endVoiceSession(closeConsole = closeConsole)
    }

    fun setWakeWordEnabled(enabled: Boolean) {
        runtime.setWakeWordEnabled(enabled)
        syncBackgroundService()
    }

    fun setFloatingOrbEnabled(enabled: Boolean) {
        runtime.setFloatingOrbEnabled(enabled)
        syncBackgroundService()
    }

    fun syncBackgroundServiceIfNeeded() {
        val state = uiState.value
        if (state.isWakeWordEnabled || state.isFloatingOrbEnabled) {
            val ctx = getApplication<Application>()
            if (state.capabilities.hasMic) {
                FloatingMicService.start(ctx)
            }
        }
    }

    private fun syncBackgroundService() {
        val ctx = getApplication<Application>()
        val state = uiState.value
        val shouldRun = state.isWakeWordEnabled || state.isFloatingOrbEnabled
        FloatingMicService.syncService(ctx, shouldRun)
    }

    fun openOverlaySettings() {
        val ctx = getApplication<Application>()
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${ctx.packageName}")
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        ctx.startActivity(intent)
    }

    fun openWriteSettings() {
        val ctx = getApplication<Application>()
        val intent = Intent(
            Settings.ACTION_MANAGE_WRITE_SETTINGS,
            Uri.parse("package:${ctx.packageName}")
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        ctx.startActivity(intent)
    }

    fun openAccessibilitySettings() {
        val ctx = getApplication<Application>()
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        ctx.startActivity(intent)
    }
}
