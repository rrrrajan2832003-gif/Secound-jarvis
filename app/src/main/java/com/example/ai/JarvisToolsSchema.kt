package com.example.ai

import org.json.JSONArray
import org.json.JSONObject

object JarvisToolsSchema {

    fun buildToolsArray(): JSONArray {
        val declarations = JSONArray()
            .put(openAppDeclaration())
            .put(makePhoneCallDeclaration())
            .put(sendMessageDeclaration())
            .put(controlDeviceSettingDeclaration())
            .put(controlMediaDeclaration())
            .put(getDeviceStatusDeclaration())
            .put(searchWebDeclaration())
            .put(openUrlDeclaration())
            .put(getScreenElementsDeclaration())
            .put(getFullScreenTextDeclaration())
            .put(copyToClipboardDeclaration())
            .put(tapElementDeclaration())
            .put(tapCoordinatesDeclaration())
            .put(typeTextDeclaration())
            .put(scrollScreenDeclaration())
            .put(systemNavigationDeclaration())
            .put(saveMemoryDeclaration())
            .put(deleteMemoryDeclaration())
            .put(setReminderDeclaration())
            .put(beginLongTaskDeclaration())
            .put(updateTaskStatusDeclaration())
            .put(waitSecondsDeclaration())
            .put(finishLongTaskDeclaration())

        return JSONArray().put(
            JSONObject().apply {
                put("functionDeclarations", declarations)
            }
        )
    }

    private fun openAppDeclaration(): JSONObject = functionDecl(
        name = "open_app",
        description = "Launch any installed Android app on the user's phone by its visible app name.",
        properties = JSONObject().apply {
            put(
                "app_name",
                prop("STRING", "Name of the app to open, e.g., YouTube, WhatsApp, Chrome, Settings, Spotify.")
            )
        },
        required = listOf("app_name")
    )

    private fun makePhoneCallDeclaration(): JSONObject = functionDecl(
        name = "make_phone_call",
        description = "Call a contact by name or phone number immediately (works hands-free even on lock screen).",
        properties = JSONObject().apply {
            put(
                "contact_or_number",
                prop("STRING", "Contact display name (e.g. Mom) or phone number to call.")
            )
        },
        required = listOf("contact_or_number")
    )

    private fun sendMessageDeclaration(): JSONObject = functionDecl(
        name = "send_message",
        description = "Send an SMS text message or open a pre-filled WhatsApp message to a contact or phone number.",
        properties = JSONObject().apply {
            put(
                "platform",
                enumProp("Messaging platform to use: sms or whatsapp.", listOf("sms", "whatsapp"))
            )
            put(
                "recipient",
                prop("STRING", "Recipient contact name or phone number.")
            )
            put(
                "message",
                prop("STRING", "Message text body to send.")
            )
        },
        required = listOf("platform", "recipient", "message")
    )

    private fun controlDeviceSettingDeclaration(): JSONObject = functionDecl(
        name = "control_device_setting",
        description = "Control phone settings: torch/flashlight, Wi-Fi, Bluetooth, media volume, or screen brightness.",
        properties = JSONObject().apply {
            put(
                "setting",
                enumProp(
                    "Which device setting to control.",
                    listOf("torch", "wifi", "bluetooth", "volume", "brightness")
                )
            )
            put(
                "action",
                enumProp(
                    "Action to perform on the setting.",
                    listOf("on", "off", "toggle", "set", "increase", "decrease", "open_panel")
                )
            )
            put(
                "value",
                prop("INTEGER", "Optional percentage value from 0 to 100 when action is 'set' for volume or brightness.")
            )
        },
        required = listOf("setting", "action")
    )

    private fun controlMediaDeclaration(): JSONObject = functionDecl(
        name = "control_media",
        description = "Control music and media playback directly (works on lock screen): play, pause, play_pause, next track, previous track, or stop.",
        properties = JSONObject().apply {
            put(
                "action",
                enumProp(
                    "Media transport command.",
                    listOf("play", "pause", "play_pause", "next", "previous", "stop")
                )
            )
        },
        required = listOf("action")
    )

    private fun getDeviceStatusDeclaration(): JSONObject = functionDecl(
        name = "get_device_status",
        description = "Read current battery percentage, charging status, current local time, date, and network status directly from the phone.",
        properties = JSONObject(),
        required = emptyList()
    )

    private fun searchWebDeclaration(): JSONObject = functionDecl(
        name = "search_web",
        description = "Search Google or YouTube for a query.",
        properties = JSONObject().apply {
            put(
                "engine",
                enumProp("Search destination: google or youtube.", listOf("google", "youtube"))
            )
            put(
                "query",
                prop("STRING", "Search query text.")
            )
        },
        required = listOf("engine", "query")
    )

    private fun openUrlDeclaration(): JSONObject = functionDecl(
        name = "open_url",
        description = "Open any website URL directly in the phone's browser.",
        properties = JSONObject().apply {
            put(
                "url",
                prop("STRING", "Full URL to open, e.g. 'https://example.com'.")
            )
        },
        required = listOf("url")
    )

    private fun getScreenElementsDeclaration(): JSONObject = functionDecl(
        name = "get_screen_elements",
        description = "Parse the active screen and return up to 65 visible text, button, link, scrollable container, and input field elements with their center (x, y) coordinates.",
        properties = JSONObject(),
        required = emptyList()
    )

    private fun getFullScreenTextDeclaration(): JSONObject = functionDecl(
        name = "get_full_screen_text",
        description = "Read ALL visible text blocks on the current screen ordered top-to-bottom WITHOUT truncation (up to 4000 characters). Use this to capture long AI replies (e.g., from Meta AI in WhatsApp or ChatGPT) completely before calling copy_to_clipboard.",
        properties = JSONObject(),
        required = emptyList()
    )

    private fun copyToClipboardDeclaration(): JSONObject = functionDecl(
        name = "copy_to_clipboard",
        description = "Copy exact text (such as a full video/image prompt read via get_full_screen_text) into the Android clipboard so it can be pasted in another app with type_text(use_clipboard=true).",
        properties = JSONObject().apply {
            put(
                "text",
                prop("STRING", "The exact full text to store in the device clipboard.")
            )
        },
        required = listOf("text")
    )

    private fun tapElementDeclaration(): JSONObject = functionDecl(
        name = "tap_element",
        description = "Tap any visible button, link, or UI element matching a label via AccessibilityService (falls back to bounds center gesture tap).",
        properties = JSONObject().apply {
            put(
                "label",
                prop("STRING", "Visible text, button label, or content description to tap.")
            )
        },
        required = listOf("label")
    )

    private fun tapCoordinatesDeclaration(): JSONObject = functionDecl(
        name = "tap_coordinates",
        description = "Dispatch a screen tap gesture at exact pixel (x, y) coordinates returned by get_screen_elements or current_screen_elements.",
        properties = JSONObject().apply {
            put(
                "x",
                prop("INTEGER", "Exact horizontal pixel coordinate.")
            )
            put(
                "y",
                prop("INTEGER", "Exact vertical pixel coordinate.")
            )
        },
        required = listOf("x", "y")
    )

    private fun typeTextDeclaration(): JSONObject = functionDecl(
        name = "type_text",
        description = "Focus an input field or web editor matching targetLabel, enter text or paste directly from the Android clipboard, and optionally submit.",
        properties = JSONObject().apply {
            put(
                "targetLabel",
                prop("STRING", "Label, hint, or placeholder of the target input box (e.g. 'Search', 'Prompt', 'Ask Meta AI').")
            )
            put(
                "text",
                prop("STRING", "Exact text or prompt to enter into the input box. Leave empty when use_clipboard is true.")
            )
            put(
                "use_clipboard",
                prop("BOOLEAN", "Optional. Set true to paste directly from Android ClipboardManager into the input field.")
            )
            put(
                "submit",
                prop("BOOLEAN", "True to trigger Enter/Search/Submit after typing or pasting.")
            )
        },
        required = listOf("targetLabel", "submit")
    )

    private fun scrollScreenDeclaration(): JSONObject = functionDecl(
        name = "scroll_screen",
        description = "Scroll the current phone screen in a direction using Accessibility Service.",
        properties = JSONObject().apply {
            put(
                "direction",
                enumProp("Scroll direction.", listOf("down", "up", "left", "right"))
            )
        },
        required = listOf("direction")
    )

    private fun systemNavigationDeclaration(): JSONObject = functionDecl(
        name = "system_navigation",
        description = "Perform a global Android navigation action such as Back, Home, Recents, or Notifications.",
        properties = JSONObject().apply {
            put(
                "action",
                enumProp("Navigation action.", listOf("back", "home", "recents", "notifications"))
            )
        },
        required = listOf("action")
    )

    private fun saveMemoryDeclaration(): JSONObject = functionDecl(
        name = "save_memory",
        description = "Permanently save a user fact, preference, name, or note on the device so it is remembered across sessions.",
        properties = JSONObject().apply {
            put(
                "fact",
                prop("STRING", "Clear fact, preference, or note to remember permanently, e.g. 'User prefers tea without sugar' or 'Mom phone number is ...'.")
            )
        },
        required = listOf("fact")
    )

    private fun deleteMemoryDeclaration(): JSONObject = functionDecl(
        name = "delete_memory",
        description = "Delete any saved local memory matching a keyword.",
        properties = JSONObject().apply {
            put(
                "keyword",
                prop("STRING", "Keyword or phrase to match and delete from saved memories.")
            )
        },
        required = listOf("keyword")
    )

    private fun setReminderDeclaration(): JSONObject = functionDecl(
        name = "set_reminder",
        description = "Schedule an offline alarm reminder after the requested number of minutes with a notification and voice alert.",
        properties = JSONObject().apply {
            put(
                "task",
                prop("STRING", "What to remind the user about when the alarm triggers.")
            )
            put(
                "delayMinutes",
                prop("INTEGER", "Delay in minutes from now (minimum 1) until the reminder fires.")
            )
        },
        required = listOf("task", "delayMinutes")
    )

    private fun beginLongTaskDeclaration(): JSONObject = functionDecl(
        name = "begin_long_task",
        description = "Mark the start of a multi-step or long-running (1-15 minute) screen/background task so auto-off timers pause and WakeLock stays active.",
        properties = JSONObject().apply {
            put(
                "task_description",
                prop("STRING", "Short description of the ongoing task.")
            )
        },
        required = listOf("task_description")
    )

    private fun updateTaskStatusDeclaration(): JSONObject = functionDecl(
        name = "update_task_status",
        description = "Update the mini live status pill next to the floating avatar with a crisp 2-5 word progress label in Hindi/Hinglish (e.g. 'वेबसाइट खोल रहा हूँ...', 'प्रॉम्प्ट लिख रहा हूँ...', 'जनरेट होने का इंतज़ार...', 'फ़ाइल डाउनलोड कर रहा हूँ...'). Call before every step of a multi-step or long task.",
        properties = JSONObject().apply {
            put(
                "statusText",
                prop(
                    "STRING",
                    "Very short progress status in clean Hindi or Hinglish (2-5 words, max ~35 chars), e.g. 'वेबसाइट खोल रहा हूँ...'."
                )
            )
        },
        required = listOf("statusText")
    )

    private fun waitSecondsDeclaration(): JSONObject = functionDecl(
        name = "wait_seconds",
        description = "Wait/pause cleanly during an active long-running task before checking or performing the next step.",
        properties = JSONObject().apply {
            put(
                "seconds",
                prop("INTEGER", "Number of seconds to wait (1 to 300 per step).")
            )
            put(
                "status_note",
                prop("STRING", "Short status label describing what is waiting.")
            )
        },
        required = listOf("seconds")
    )

    private fun finishLongTaskDeclaration(): JSONObject = functionDecl(
        name = "finish_long_task",
        description = "Mark an active long-running task as complete so normal timers resume.",
        properties = JSONObject().apply {
            put(
                "summary",
                prop("STRING", "Short summary of everything completed.")
            )
        },
        required = listOf("summary")
    )

    private fun functionDecl(
        name: String,
        description: String,
        properties: JSONObject,
        required: List<String>
    ): JSONObject = JSONObject().apply {
        put("name", name)
        put("description", description)
        put(
            "parameters",
            JSONObject().apply {
                put("type", "OBJECT")
                put("properties", properties)
                if (required.isNotEmpty()) {
                    put("required", JSONArray(required))
                }
            }
        )
    }

    private fun prop(type: String, description: String): JSONObject = JSONObject().apply {
        put("type", type)
        put("description", description)
    }

    private fun enumProp(description: String, values: List<String>): JSONObject = JSONObject().apply {
        put("type", "STRING")
        put("enum", JSONArray(values))
        put("description", description)
    }
}
