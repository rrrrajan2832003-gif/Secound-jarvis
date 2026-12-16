package com.example.model

enum class RoleCategory(val label: String) {
    ENGINEERING("Engineering"),
    PRODUCT("Product & Design"),
    DATA("Data & Strategy"),
    LEADERSHIP("Leadership & GTM"),
    CUSTOM("Custom")
}

data class InterviewRole(
    val id: String,
    val title: String,
    val tagline: String,
    val focusAreas: String,
    val category: RoleCategory,
    val isCustom: Boolean = false
)

enum class PracticeStyle(
    val label: String,
    val description: String,
    val coachDirective: String
) {
    WARM_UP(
        label = "Friendly Warm-up",
        description = "Encouraging tone & approachable questions",
        coachDirective = "Keep a supportive, relaxed, and encouraging warm-up pace with conversational follow-ups."
    ),
    BEHAVIORAL(
        label = "Behavioral (STAR)",
        description = "Stories, ownership, and impact structure",
        coachDirective = "Focus on behavioral STAR stories (Situation, Task, Action, Result) and gently nudge for clear outcomes."
    ),
    DEEP_DIVE(
        label = "Role Deep-Dive",
        description = "Craft, trade-offs, and problem-solving",
        coachDirective = "Ask practical role-specific craft and trade-off questions, checking how clearly they explain decisions."
    ),
    EXECUTIVE(
        label = "Crisp & Concise",
        description = "Headline-first answers under 90 seconds",
        coachDirective = "Coach for headline-first, executive clarity—encouraging tight structure and zero rambling."
    )
}

enum class CoachVoice(
    val apiName: String,
    val label: String,
    val vibe: String
) {
    SULAFAT(apiName = "Sulafat", label = "Maya", vibe = "Warm & calm"),
    ACHIRD(apiName = "Achird", label = "Sam", vibe = "Friendly & steady"),
    AOEDE(apiName = "Aoede", label = "Elena", vibe = "Bright & upbeat")
}

sealed interface VoiceSessionState {
    data object Idle : VoiceSessionState
    data object Connecting : VoiceSessionState
    data object Listening : VoiceSessionState
    data object CoachSpeaking : VoiceSessionState
    data object Thinking : VoiceSessionState
    data class Error(val message: String) : VoiceSessionState
}

enum class Speaker {
    COACH,
    USER
}

data class TranscriptTurn(
    val id: String,
    val speaker: Speaker,
    val text: String,
    val isStreaming: Boolean = false
)

data class PacingMetrics(
    val speakingSeconds: Int,
    val wordCount: Int,
    val estimatedWpm: Int,
    val paceBand: String
)

data class PacingClarityNotes(
    val questionAsked: String,
    val pacingRating: String,
    val clarityScore: Int,
    val concisenessScore: Int,
    val pacingNote: String,
    val clarityNote: String,
    val standoutStrength: String,
    val trimTip: String
)

data class PracticeNoteEntry(
    val id: String,
    val roleTitle: String,
    val styleLabel: String,
    val answerExcerpt: String,
    val metrics: PacingMetrics,
    val notes: PacingClarityNotes
)

sealed interface NotesUiState {
    data object Idle : NotesUiState
    data object Loading : NotesUiState
    data class Success(
        val notes: PacingClarityNotes,
        val metrics: PacingMetrics
    ) : NotesUiState
    data class Error(val message: String) : NotesUiState
}

object PresetRoles {
    val defaults: List<InterviewRole> = listOf(
        InterviewRole(
            id = "pm",
            title = "Product Manager",
            tagline = "Strategy, prioritization & stakeholder clarity",
            focusAreas = "Product sense, trade-offs, cross-functional alignment, metrics",
            category = RoleCategory.PRODUCT
        ),
        InterviewRole(
            id = "swe",
            title = "Software Engineer",
            tagline = "System design, debugging & teamwork",
            focusAreas = "Architecture decisions, reliability, code quality, collaboration",
            category = RoleCategory.ENGINEERING
        ),
        InterviewRole(
            id = "ux",
            title = "Product Designer",
            tagline = "User insights, craft & design rationale",
            focusAreas = "Research synthesis, iteration, accessibility, design systems",
            category = RoleCategory.PRODUCT
        ),
        InterviewRole(
            id = "data",
            title = "Data Analyst",
            tagline = "Storytelling with numbers & business impact",
            focusAreas = "Metric framing, experimentation, translating analysis for leaders",
            category = RoleCategory.DATA
        ),
        InterviewRole(
            id = "em",
            title = "Engineering Manager",
            tagline = "Coaching, delivery & org alignment",
            focusAreas = "People growth, conflict resolution, roadmap execution",
            category = RoleCategory.LEADERSHIP
        ),
        InterviewRole(
            id = "gtm",
            title = "Marketing Lead",
            tagline = "Positioning, launches & measurable growth",
            focusAreas = "Messaging clarity, campaign trade-offs, customer voice",
            category = RoleCategory.LEADERSHIP
        )
    )
}
