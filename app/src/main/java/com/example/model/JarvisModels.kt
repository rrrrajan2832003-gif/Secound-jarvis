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

enum class AvatarStyle(
    val id: String,
    val displayName: String,
    val subtitle: String
) {
    PANDA(
        id = "panda",
        displayName = "Cute Chibi Panda",
        subtitle = "Blinking eyes, cute ears & talking mouth"
    ),
    SOAP_BUBBLE_PANDA(
        id = "soap_bubble_panda",
        displayName = "Soap Bubble Panda",
        subtitle = "Mini panda floating inside rainbow bubble"
    ),
    KAWAII_WATER_BUBBLE(
        id = "kawaii_water_bubble",
        displayName = "Kawaii Water Bubble",
        subtitle = "Bouncy pastel water bubble with happy eyes"
    ),
    GLOWING_JELLY_BUBBLE(
        id = "glowing_jelly_bubble",
        displayName = "Glowing Jelly Bubble",
        subtitle = "Squishy neon cyan/pink bubble with cute face"
    ),
    BABY_PENGUIN_BUBBLE(
        id = "baby_penguin_bubble",
        displayName = "Baby Penguin Bubble",
        subtitle = "Cute round penguin inside a frosty bubble"
    ),
    ENERGY_ORB(
        id = "energy_orb",
        displayName = "Glowing Energy Orb",
        subtitle = "Swirling blue plasma wave ball"
    ),
    KAWAII_ROBOT(
        id = "kawaii_robot",
        displayName = "Mini Kawaii Robot",
        subtitle = "Round pastel robot head, LED eyes & antenna"
    ),
    WHITE_CAT(
        id = "white_cat",
        displayName = "Cute White Cat",
        subtitle = "Fluffy round cat face, twitching ears & whiskers"
    ),
    CYBER_ARC(
        id = "cyber_arc",
        displayName = "Cyber Arc Core",
        subtitle = "Glowing blue Jarvis arc reactor ring"
    ),
    CUTE_FOX(
        id = "cute_fox",
        displayName = "Cute Kawaii Fox",
        subtitle = "Blinking eyes & ear wiggle"
    );

    companion object {
        fun fromId(id: String?): AvatarStyle =
            entries.firstOrNull { it.id == id } ?: PANDA
    }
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
            subtitle = "Play / Pause / Next",
            prompt = "Play or resume music playback"
        ),
        QuickCommandSample(
            title = "Battery & Time",
            subtitle = "Instant status",
            prompt = "Check my battery percentage, charging status, and current time."
        ),
        QuickCommandSample(
            title = "Scroll Screen",
            subtitle = "Hands-free scroll",
            prompt = "Scroll down on the screen"
        )
    )
}
