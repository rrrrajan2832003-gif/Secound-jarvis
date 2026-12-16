package com.example.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.lifecycle.AndroidViewModel
import com.example.model.AssistantVoice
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

    fun selectVoice(voice: AssistantVoice) {
        runtime.selectVoice(voice)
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

    fun startVoiceSession(micGranted: Boolean, initialPrompt: String? = null) {
        runtime.startVoiceSession(
            micGranted = micGranted,
            openConsole = true,
            initialPrompt = initialPrompt
        )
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

    fun endVoiceSession() {
        runtime.endVoiceSession(closeConsole = true)
    }

    fun startFloatingOverlay() {
        val ctx = getApplication<Application>()
        if (Settings.canDrawOverlays(ctx)) {
            FloatingMicService.start(ctx)
        }
    }

    fun stopFloatingOverlay() {
        val ctx = getApplication<Application>()
        FloatingMicService.stop(ctx)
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
