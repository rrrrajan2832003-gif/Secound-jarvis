package com.example.model

enum class AssistantVoice(
    val apiName: String,
    val label: String,
    val vibe: String
) {
    CHARON(apiName = "Charon", label = "Jarvis", vibe = "Crisp & tactical"),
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
    val hasAccessibility: Boolean = false,
    val hasSpeechRecognizer: Boolean = true
)

data class QuickCommandSample(
    val title: String,
    val subtitle: String,
    val prompt: String
)

object JarvisPresets {
    val quickCommands = listOf(
        QuickCommandSample(
            title = "Open Apps",
            subtitle = "Launch YouTube",
            prompt = "Open YouTube"
        ),
        QuickCommandSample(
            title = "Make a Call",
            subtitle = "Dial a contact",
            prompt = "Ask me who I want to call, or help me place a call."
        ),
        QuickCommandSample(
            title = "Torch / Wi-Fi",
            subtitle = "Toggle flashlight",
            prompt = "Toggle my flashlight"
        ),
        QuickCommandSample(
            title = "Play Music",
            subtitle = "YouTube music mix",
            prompt = "Search YouTube for trending Bollywood lo-fi music"
        ),
        QuickCommandSample(
            title = "WhatsApp / SMS",
            subtitle = "Send a message",
            prompt = "Ask me who to message on WhatsApp or SMS and what to say."
        ),
        QuickCommandSample(
            title = "Scroll Screen",
            subtitle = "Hands-free scroll",
            prompt = "Scroll down on the screen"
        )
    )
}
