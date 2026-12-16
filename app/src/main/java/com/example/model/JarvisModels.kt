package com.example.model

enum class AssistantVoice(
    val apiName: String,
    val label: String,
    val vibe: String
) {
    CHARON(apiName = "Charon", label = "Jarvis", vibe = "Crisp & confident"),
    SULAFAT(apiName = "Sulafat", label = "Maya", vibe = "Warm & calm"),
    AOEDE(apiName = "Aoede", label = "Elena", vibe = "Bright & upbeat")
}

sealed interface VoiceSessionState {
    data object Idle : VoiceSessionState
    data object Connecting : VoiceSessionState
    data object Listening : VoiceSessionState
    data object Speaking : VoiceSessionState
    data object Thinking : VoiceSessionState
    data class ExecutingTool(val toolLabel: String) : VoiceSessionState
    data class Error(val message: String) : VoiceSessionState
}

enum class Speaker {
    ASSISTANT,
    USER
}

data class TranscriptTurn(
    val id: String,
    val speaker: Speaker,
    val text: String,
    val isStreaming: Boolean = false
)

data class ToolActionLog(
    val id: String,
    val toolName: String,
    val summary: String,
    val success: Boolean,
    val timestampLabel: String
)

data class CapabilityStatus(
    val hasMic: Boolean = false,
    val hasPhone: Boolean = false,
    val hasSms: Boolean = false,
    val hasContacts: Boolean = false,
    val hasBluetooth: Boolean = false,
    val hasNotifications: Boolean = true,
    val hasOverlay: Boolean = false,
    val hasWriteSettings: Boolean = false,
    val hasAccessibility: Boolean = false
)

data class QuickCommandSample(
    val label: String,
    val prompt: String
)

object JarvisPresets {
    val quickCommands = listOf(
        QuickCommandSample("Flashlight on", "Turn on my flashlight"),
        QuickCommandSample("Open YouTube", "Open YouTube"),
        QuickCommandSample("Search Google", "Search Google for Android 16 features"),
        QuickCommandSample("Scroll down", "Scroll down on the screen"),
        QuickCommandSample("Volume 60%", "Set media volume to 60 percent")
    )
}
