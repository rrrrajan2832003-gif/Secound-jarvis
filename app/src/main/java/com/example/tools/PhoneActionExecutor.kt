package com.example.tools

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.SystemClock
import android.provider.ContactsContract
import android.provider.Settings
import android.telephony.SmsManager
import android.util.Log
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import com.example.memory.JarvisMemoryStore
import com.example.service.JarvisAccessibilityService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private const val TAG = "PhoneActionExecutor"

data class ToolExecutionResult(
    val toolName: String,
    val summary: String,
    val success: Boolean,
    val responsePayload: JSONObject
)

class PhoneActionExecutor(
    private val context: Context,
    private val memoryStore: JarvisMemoryStore = JarvisMemoryStore(context)
) {

    private val appContext = context.applicationContext
    private val cameraManager by lazy {
        appContext.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
    }

    @Volatile
    private var isTorchOn: Boolean = false

    init {
        registerTorchListener()
    }

    private fun registerTorchListener() {
        runCatching {
            cameraManager?.registerTorchCallback(
                object : CameraManager.TorchCallback() {
                    override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
                        isTorchOn = enabled
                    }
                },
                null
            )
        }
    }

    suspend fun execute(
        name: String,
        args: JSONObject,
        settleAndObserve: Boolean = true
    ): ToolExecutionResult = withContext(Dispatchers.IO) {
        val rawResult = try {
            when (name) {
                "open_app" -> executeOpenApp(args.optString("app_name"))
                "make_phone_call" -> executePhoneCall(args.optString("contact_or_number"))
                "send_message" -> executeSendMessage(
                    platform = args.optString("platform", "sms"),
                    recipient = args.optString("recipient"),
                    message = args.optString("message")
                )
                "control_device_setting" -> executeDeviceSetting(
                    setting = args.optString("setting"),
                    action = args.optString("action"),
                    value = if (args.has("value") && !args.isNull("value")) args.optInt("value") else null
                )
                "control_media" -> executeControlMedia(args.optString("action", "play_pause"))
                "get_device_status" -> executeGetDeviceStatus()
                "search_web" -> executeSearchWeb(
                    engine = args.optString("engine", "google"),
                    query = args.optString("query")
                )
                "open_url" -> executeOpenUrl(args.optString("url"))
                "get_screen_elements",
                "read_screen_elements" -> executeGetScreenElements(name)
                "get_full_screen_text" -> executeGetFullScreenText()
                "copy_to_clipboard" -> executeCopyToClipboard(args.optString("text"))
                "tap_element" -> executeTapElement(args.optString("label"))
                "tap_coordinates" -> executeTapCoordinates(
                    x = args.optInt("x", -1),
                    y = args.optInt("y", -1)
                )
                "type_text" -> executeTypeText(
                    targetLabel = args.optString("targetLabel"),
                    text = args.optString("text"),
                    submit = args.optBoolean("submit", false),
                    useClipboard = args.optBoolean("use_clipboard", false) ||
                        args.optBoolean("useClipboard", false)
                )
                "tap_screen" -> executeTapScreen(
                    targetText = args.optString("target_text"),
                    xPercent = if (args.has("x_percent") && !args.isNull("x_percent")) args.optDouble("x_percent").toFloat() else null,
                    yPercent = if (args.has("y_percent") && !args.isNull("y_percent")) args.optDouble("y_percent").toFloat() else null
                )
                "scroll_screen" -> executeScrollScreen(args.optString("direction", "down"))
                "system_navigation" -> executeSystemNavigation(args.optString("action", "back"))
                "save_memory" -> executeSaveMemory(args.optString("fact"))
                "delete_memory" -> executeDeleteMemory(args.optString("keyword"))
                "set_reminder" -> executeSetReminder(
                    task = args.optString("task"),
                    delayMinutes = args.optInt("delayMinutes", 1)
                )
                "begin_long_task" -> {
                    val desc = args.optString("task_description").ifBlank { "Long-running task" }
                    ok("begin_long_task", "Started task: $desc", mapOf("task_description" to desc))
                }
                "update_task_status" -> {
                    val statusText = args.optString("statusText").trim().ifBlank { "कार्य प्रगति पर है..." }
                    ok("update_task_status", statusText, mapOf("statusText" to statusText))
                }
                "wait_seconds" -> executeWaitSeconds(
                    seconds = args.optInt("seconds", 5),
                    statusNote = args.optString("status_note")
                )
                "finish_long_task" -> {
                    val summary = args.optString("summary").ifBlank { "Task completed" }
                    ok("finish_long_task", summary, mapOf("summary" to summary))
                }
                else -> fail(name, "Unknown tool: $name")
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Log.e(TAG, "Tool '$name' execution failed", e)
            fail(name, e.localizedMessage ?: "Failed to execute $name.")
        }

        if (settleAndObserve) {
            settleAndAttachScreenObservation(name, rawResult)
        } else {
            rawResult
        }
    }

    suspend fun settleAndAttachScreenObservation(
        toolName: String,
        result: ToolExecutionResult
    ): ToolExecutionResult = withContext(Dispatchers.IO) {
        val settleMs = when (toolName) {
            "open_app",
            "open_url",
            "search_web",
            "tap_element",
            "tap_coordinates",
            "tap_screen",
            "type_text",
            "scroll_screen",
            "system_navigation" -> 2000L
            else -> 0L
        }
        if (settleMs > 0L && result.success) {
            delay(settleMs)
        }

        val service = JarvisAccessibilityService.instance
        if (service != null) {
            val elements = service.getDetailedScreenElements(maxItems = 65)
            val lines = JSONArray(elements.map { it.toFormattedLine() })
            result.responsePayload.put("current_screen_elements", lines)
        }
        result
    }

    /**
     * Fast offline shortcut matcher for lock-screen & no-internet execution.
     */
    suspend fun tryOfflineShortcut(commandText: String): ToolExecutionResult? {
        val lower = commandText.lowercase(Locale.ROOT).trim()
        if (lower.isBlank()) return null

        // 1. Battery & Time check
        if ("battery" in lower || "charging" in lower || "charge" in lower ||
            "time" in lower || "date" in lower || "samay" in lower || "kitne baje" in lower || "tareekh" in lower
        ) {
            return executeGetDeviceStatus()
        }

        // 2. Torch / Flashlight ON & OFF
        if ("torch" in lower || "flashlight" in lower || "flash" in lower || "light" in lower) {
            val action = when {
                "off" in lower || "band" in lower || "close" in lower -> "off"
                "on" in lower || "chalu" in lower || "start" in lower || "open" in lower -> "on"
                else -> "toggle"
            }
            return execute("control_device_setting", JSONObject().apply {
                put("setting", "torch")
                put("action", action)
            })
        }

        // 3. Music & Media Controls
        when {
            "next" in lower || "agla" in lower || "skip" in lower ->
                return executeControlMedia("next")
            "previous" in lower || "pichla" in lower || "prev" in lower || "back song" in lower ->
                return executeControlMedia("previous")
            "pause" in lower || "roko" in lower ->
                return executeControlMedia("pause")
            "play" in lower || "music" in lower || "gaana" in lower || "resume" in lower ->
                return executeControlMedia("play_pause")
        }

        // 4. Volume & Brightness
        if ("volume" in lower || "awaaz" in lower || "awaz" in lower || "sound" in lower) {
            val action = when {
                "mute" in lower || "off" in lower || "band" in lower -> "off"
                "up" in lower || "badhao" in lower || "increase" in lower || "high" in lower -> "increase"
                "down" in lower || "kam" in lower || "decrease" in lower || "low" in lower -> "decrease"
                else -> "increase"
            }
            return execute("control_device_setting", JSONObject().apply {
                put("setting", "volume")
                put("action", action)
            })
        }
        if ("brightness" in lower || "roshni" in lower) {
            val action = when {
                "up" in lower || "badhao" in lower || "increase" in lower || "high" in lower -> "increase"
                "down" in lower || "kam" in lower || "decrease" in lower || "low" in lower -> "decrease"
                else -> "increase"
            }
            return execute("control_device_setting", JSONObject().apply {
                put("setting", "brightness")
                put("action", action)
            })
        }

        // 5. Hands-free Call ("call <name>" or "<name> ko call lagao")
        if ("call" in lower) {
            val extracted = extractCallTarget(commandText)
            if (!extracted.isNullOrBlank()) {
                return executePhoneCall(extracted)
            }
        }

        return null
    }

    private fun extractCallTarget(raw: String): String? {
        val cleaned = raw.trim()
        val hinglishRegex = Regex("""(.+?)\s+ko\s+call(?:\s+lagao|\s+karo)?""", RegexOption.IGNORE_CASE)
        hinglishRegex.find(cleaned)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotBlank() }?.let {
            return it.removePrefix("jarvis").removePrefix("hey jarvis").trim()
        }
        val englishRegex = Regex("""(?:call|dial)\s+(.+)""", RegexOption.IGNORE_CASE)
        return englishRegex.find(cleaned)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotBlank() }
    }

    private fun executeOpenApp(appName: String): ToolExecutionResult {
        val query = appName.trim()
        if (query.isBlank()) return fail("open_app", "No app name was specified.")

        val pm = appContext.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val activities = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(mainIntent, PackageManager.ResolveInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(mainIntent, 0)
        }

        val queryLower = query.lowercase()
        val candidates = activities.map { resolveInfo ->
            val label = resolveInfo.loadLabel(pm).toString()
            val pkg = resolveInfo.activityInfo.packageName
            Triple(label, pkg, resolveInfo)
        }

        val match = candidates.firstOrNull { it.first.equals(query, ignoreCase = true) }
            ?: candidates.firstOrNull { it.first.lowercase().startsWith(queryLower) }
            ?: candidates.firstOrNull { it.first.lowercase().contains(queryLower) }
            ?: candidates.firstOrNull { it.second.lowercase().contains(queryLower.replace(" ", "")) }

        if (match == null) {
            return fail("open_app", "Could not find an installed app named '$query'.")
        }

        val launchIntent = pm.getLaunchIntentForPackage(match.second)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } ?: return fail("open_app", "Found '${match.first}' but it cannot be launched.")

        appContext.startActivity(launchIntent)
        return ok("open_app", "Opened ${match.first}", mapOf("package" to match.second, "app_name" to match.first))
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun executePhoneCall(contactOrNumber: String): ToolExecutionResult {
        val raw = contactOrNumber.trim()
        if (raw.isBlank()) return fail("make_phone_call", "No contact name or number provided.")

        val resolved = resolveContactOrNumber(raw)
            ?: return fail("make_phone_call", "Could not find a phone number for '$raw'. Check Contacts permission or provide digits.")

        val canCallDirectly = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.CALL_PHONE
        ) == PackageManager.PERMISSION_GRANTED

        // Enable speakerphone cleanly for hands-free calls
        val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        runCatching {
            if (canCallDirectly && am != null) {
                am.isSpeakerphoneOn = true
            }
        }

        val intent = if (canCallDirectly) {
            Intent(Intent.ACTION_CALL, Uri.parse("tel:${Uri.encode(resolved.number)}"))
        } else {
            Intent(Intent.ACTION_DIAL, Uri.parse("tel:${Uri.encode(resolved.number)}"))
        }.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        appContext.startActivity(intent)
        val label = resolved.displayName ?: resolved.number
        val summary = if (canCallDirectly) "Calling $label on speaker" else "Opened dialer for $label"
        return ok("make_phone_call", summary, mapOf("number" to resolved.number, "direct_call" to canCallDirectly))
    }

    private fun executeSendMessage(
        platform: String,
        recipient: String,
        message: String
    ): ToolExecutionResult {
        val target = recipient.trim()
        val body = message.trim()
        if (target.isBlank() || body.isBlank()) {
            return fail("send_message", "Both recipient and message text are required.")
        }

        val resolved = resolveContactOrNumber(target)
        val isWhatsApp = platform.equals("whatsapp", ignoreCase = true)

        if (isWhatsApp) {
            val digits = resolved?.number?.filter { it.isDigit() || it == '+' }?.trimStart('+').orEmpty()
            val intent = if (digits.isNotBlank()) {
                Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("https://wa.me/$digits?text=${Uri.encode(body)}")
                )
            } else {
                Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, body)
                    setPackage("com.whatsapp")
                }
            }.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }

            return runCatching {
                appContext.startActivity(intent)
                ok("send_message", "Opened WhatsApp message for ${resolved?.displayName ?: target}")
            }.getOrElse {
                fail("send_message", "WhatsApp is not installed or could not handle the message.")
            }
        }

        val phoneNumber = resolved?.number
        val canSendSmsDirectly = phoneNumber != null && ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.SEND_SMS
        ) == PackageManager.PERMISSION_GRANTED

        if (canSendSmsDirectly && phoneNumber != null) {
            val smsManager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                appContext.getSystemService(SmsManager::class.java)
            } else {
                @Suppress("DEPRECATION")
                SmsManager.getDefault()
            }
            if (smsManager != null) {
                val parts = smsManager.divideMessage(body)
                if (parts.size > 1) {
                    smsManager.sendMultipartTextMessage(phoneNumber, null, parts, null, null)
                } else {
                    smsManager.sendTextMessage(phoneNumber, null, body, null, null)
                }
                return ok("send_message", "Sent SMS to ${resolved.displayName ?: phoneNumber}")
            }
        }

        val smsUri = Uri.parse("smsto:${Uri.encode(phoneNumber ?: target)}")
        val smsIntent = Intent(Intent.ACTION_SENDTO, smsUri).apply {
            putExtra("sms_body", body)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        appContext.startActivity(smsIntent)
        return ok("send_message", "Opened SMS composer for ${resolved?.displayName ?: target}")
    }

    private fun executeControlMedia(action: String): ToolExecutionResult {
        val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return fail("control_media", "AudioManager unavailable.")

        val keyCode = when (action.lowercase(Locale.ROOT).trim()) {
            "play" -> KeyEvent.KEYCODE_MEDIA_PLAY
            "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
            "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
            "previous", "prev" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            "stop" -> KeyEvent.KEYCODE_MEDIA_STOP
            else -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
        }

        val eventTime = SystemClock.uptimeMillis()
        audioManager.dispatchMediaKeyEvent(KeyEvent(eventTime, eventTime, KeyEvent.ACTION_DOWN, keyCode, 0))
        audioManager.dispatchMediaKeyEvent(KeyEvent(eventTime, eventTime, KeyEvent.ACTION_UP, keyCode, 0))

        val label = when (keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY -> "Resumed media playback"
            KeyEvent.KEYCODE_MEDIA_PAUSE -> "Paused media playback"
            KeyEvent.KEYCODE_MEDIA_NEXT -> "Skipped to next track"
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> "Went to previous track"
            KeyEvent.KEYCODE_MEDIA_STOP -> "Stopped media playback"
            else -> "Toggled music play/pause"
        }
        return ok("control_media", label, mapOf("media_action" to action))
    }

    private fun executeGetDeviceStatus(): ToolExecutionResult {
        val batteryIntent = runCatching {
            appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()

        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val pct = if (level >= 0 && scale > 0) ((level * 100f) / scale).roundToInt().coerceIn(0, 100) else 100
        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL

        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val caps = cm?.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        val online = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true

        val timeStr = SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date())
        val dateStr = SimpleDateFormat("EEEE, dd MMM yyyy", Locale.getDefault()).format(Date())
        val chargeLabel = if (charging) "charging" else "not charging"
        val summary = "Battery $pct% ($chargeLabel) • $timeStr, $dateStr"

        return ok(
            "get_device_status",
            summary,
            mapOf(
                "battery_percent" to pct,
                "is_charging" to charging,
                "current_time" to timeStr,
                "current_date" to dateStr,
                "network_online" to online
            )
        )
    }

    @SuppressLint("MissingPermission")
    private fun executeDeviceSetting(setting: String, action: String, value: Int?): ToolExecutionResult {
        val cleanSetting = setting.lowercase().trim()
        val cleanAction = action.lowercase().trim()

        return when (cleanSetting) {
            "torch", "flashlight" -> handleTorch(cleanAction)
            "wifi" -> handleWifi(cleanAction)
            "bluetooth" -> handleBluetooth(cleanAction)
            "volume" -> handleVolume(cleanAction, value)
            "brightness" -> handleBrightness(cleanAction, value)
            else -> fail("control_device_setting", "Unsupported setting '$setting'.")
        }
    }

    private fun handleTorch(action: String): ToolExecutionResult {
        val manager = cameraManager ?: return fail("control_device_setting", "CameraManager unavailable.")
        val torchCameraId = manager.cameraIdList.firstOrNull { id ->
            manager.getCameraCharacteristics(id)
                .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        } ?: return fail("control_device_setting", "No flashlight hardware found on this device.")

        val desired = when (action) {
            "on" -> true
            "off" -> false
            "toggle" -> !isTorchOn
            else -> !isTorchOn
        }
        manager.setTorchMode(torchCameraId, desired)
        isTorchOn = desired
        val stateLabel = if (desired) "ON" else "OFF"
        return ok("control_device_setting", "Flashlight turned $stateLabel", mapOf("torch_on" to desired))
    }

    @Suppress("DEPRECATION")
    private fun handleWifi(action: String): ToolExecutionResult {
        val wifiManager = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q && wifiManager != null && action in listOf("on", "off", "toggle")) {
            val target = when (action) {
                "on" -> true
                "off" -> false
                else -> !wifiManager.isWifiEnabled
            }
            val changed = wifiManager.setWifiEnabled(target)
            if (changed) {
                return ok("control_device_setting", "Wi-Fi turned ${if (target) "ON" else "OFF"}")
            }
        }

        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            Intent(Settings.Panel.ACTION_WIFI)
        } else {
            Intent(Settings.ACTION_WIFI_SETTINGS)
        }.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        appContext.startActivity(intent)
        val currentEnabled = wifiManager?.isWifiEnabled
        return ok(
            "control_device_setting",
            "Opened Wi-Fi settings panel",
            mapOf("wifi_currently_enabled" to (currentEnabled ?: "unknown"), "panel_opened" to true)
        )
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun handleBluetooth(action: String): ToolExecutionResult {
        val btManager = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter: BluetoothAdapter? = btManager?.adapter

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU && adapter != null && action in listOf("on", "off", "toggle")) {
            val hasBtPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                ContextCompat.checkSelfPermission(appContext, Manifest.permission.BLUETOOTH_CONNECT) ==
                    PackageManager.PERMISSION_GRANTED
            } else {
                true
            }
            if (hasBtPermission) {
                val target = when (action) {
                    "on" -> true
                    "off" -> false
                    else -> !adapter.isEnabled
                }
                val toggled = if (target) adapter.enable() else adapter.disable()
                if (toggled) {
                    return ok("control_device_setting", "Bluetooth turned ${if (target) "ON" else "OFF"}")
                }
            }
        }

        val intent = Intent(Settings.ACTION_BLUETOOTH_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        appContext.startActivity(intent)
        return ok(
            "control_device_setting",
            "Opened Bluetooth settings",
            mapOf("panel_opened" to true)
        )
    }

    private fun handleVolume(action: String, value: Int?): ToolExecutionResult {
        val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return fail("control_device_setting", "AudioManager unavailable.")

        val stream = AudioManager.STREAM_MUSIC
        val max = audioManager.getStreamMaxVolume(stream).coerceAtLeast(1)
        val current = audioManager.getStreamVolume(stream)

        when (action) {
            "set" -> {
                val pct = (value ?: 50).coerceIn(0, 100)
                val targetVol = ((pct / 100f) * max).roundToInt().coerceIn(0, max)
                audioManager.setStreamVolume(stream, targetVol, AudioManager.FLAG_SHOW_UI)
                return ok("control_device_setting", "Set media volume to $pct%", mapOf("volume_percent" to pct))
            }
            "increase" -> {
                audioManager.adjustStreamVolume(stream, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                val updated = ((audioManager.getStreamVolume(stream).toFloat() / max) * 100).roundToInt()
                return ok("control_device_setting", "Increased media volume ($updated%)")
            }
            "decrease" -> {
                audioManager.adjustStreamVolume(stream, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                val updated = ((audioManager.getStreamVolume(stream).toFloat() / max) * 100).roundToInt()
                return ok("control_device_setting", "Decreased media volume ($updated%)")
            }
            "off" -> {
                audioManager.setStreamVolume(stream, 0, AudioManager.FLAG_SHOW_UI)
                return ok("control_device_setting", "Muted media volume")
            }
            "on" -> {
                val restored = if (current == 0) (max * 0.5f).roundToInt().coerceAtLeast(1) else current
                audioManager.setStreamVolume(stream, restored, AudioManager.FLAG_SHOW_UI)
                return ok("control_device_setting", "Media volume enabled")
            }
            else -> {
                val pct = ((current.toFloat() / max) * 100).roundToInt()
                return ok("control_device_setting", "Media volume is at $pct%", mapOf("volume_percent" to pct))
            }
        }
    }

    private fun handleBrightness(action: String, value: Int?): ToolExecutionResult {
        if (!Settings.System.canWrite(appContext)) {
            val intent = Intent(
                Settings.ACTION_MANAGE_WRITE_SETTINGS,
                Uri.parse("package:${appContext.packageName}")
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appContext.startActivity(intent)
            return fail(
                "control_device_setting",
                "Opened System Settings permission screen so you can allow Modify system settings for brightness."
            )
        }

        val resolver = appContext.contentResolver
        Settings.System.putInt(
            resolver,
            Settings.System.SCREEN_BRIGHTNESS_MODE,
            Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
        )
        val current = Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS, 128).coerceIn(10, 255)
        val next = when (action) {
            "set" -> (((value ?: 60).coerceIn(5, 100) / 100f) * 255f).roundToInt().coerceIn(10, 255)
            "increase" -> (current + 52).coerceAtMost(255)
            "decrease" -> (current - 52).coerceAtLeast(15)
            "on" -> 220
            "off" -> 25
            else -> current
        }
        Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS, next)
        val pct = ((next / 255f) * 100f).roundToInt()
        return ok("control_device_setting", "Set screen brightness to $pct%", mapOf("brightness_percent" to pct))
    }

    private fun executeSearchWeb(engine: String, query: String): ToolExecutionResult {
        val cleanQuery = query.trim()
        if (cleanQuery.isBlank()) return fail("search_web", "Search query cannot be blank.")

        val isYouTube = engine.equals("youtube", ignoreCase = true)
        val uri = if (isYouTube) {
            Uri.parse("https://www.youtube.com/results?search_query=${Uri.encode(cleanQuery)}")
        } else {
            Uri.parse("https://www.google.com/search?q=${Uri.encode(cleanQuery)}")
        }

        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        appContext.startActivity(intent)
        val engineName = if (isYouTube) "YouTube" else "Google"
        return ok("search_web", "Searched $engineName for \"$cleanQuery\"")
    }

    private fun executeOpenUrl(rawUrl: String): ToolExecutionResult {
        val trimmed = rawUrl.trim()
        if (trimmed.isBlank()) return fail("open_url", "URL cannot be blank.")
        val normalized = if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            trimmed
        } else {
            "https://$trimmed"
        }
        val uri = runCatching { Uri.parse(normalized) }.getOrNull()
        val scheme = uri?.scheme?.lowercase()
        if (uri == null || (scheme != "http" && scheme != "https")) {
            return fail("open_url", "Only http/https URLs are supported.")
        }
        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        appContext.startActivity(intent)
        return ok("open_url", "Opened $normalized", mapOf("url" to normalized))
    }

    private suspend fun executeTapElement(label: String): ToolExecutionResult {
        val service = JarvisAccessibilityService.instance
            ?: return openAccessibilitySettingsResult("tap_element")
        return service.tapNodeByText(label).fold(
            onSuccess = { msg -> ok("tap_element", msg) },
            onFailure = { err -> fail("tap_element", err.message ?: "Tap failed.") }
        )
    }

    private suspend fun executeTapCoordinates(x: Int, y: Int): ToolExecutionResult {
        if (x < 0 || y < 0) return fail("tap_coordinates", "Valid non-negative (x, y) coordinates are required.")
        val service = JarvisAccessibilityService.instance
            ?: return openAccessibilitySettingsResult("tap_coordinates")
        return service.tapCoordinates(x, y).fold(
            onSuccess = { msg -> ok("tap_coordinates", msg) },
            onFailure = { err -> fail("tap_coordinates", err.message ?: "Tap coordinates failed.") }
        )
    }

    private suspend fun executeTypeText(
        targetLabel: String,
        text: String,
        submit: Boolean,
        useClipboard: Boolean = false
    ): ToolExecutionResult {
        val service = JarvisAccessibilityService.instance
            ?: return openAccessibilitySettingsResult("type_text")
        return service.typeText(targetLabel, text, submit, useClipboard).fold(
            onSuccess = { msg -> ok("type_text", msg) },
            onFailure = { err -> fail("type_text", err.message ?: "Typing text failed.") }
        )
    }

    private fun executeCopyToClipboard(text: String): ToolExecutionResult {
        val clean = text.trim()
        if (clean.isEmpty()) {
            return fail("copy_to_clipboard", "Cannot copy empty text to clipboard.")
        }
        val clipboard = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: return fail("copy_to_clipboard", "ClipboardManager is unavailable.")
        clipboard.setPrimaryClip(ClipData.newPlainText("jarvis_clip", clean))
        val preview = clean.replace('\n', ' ').take(48)
        return ok(
            "copy_to_clipboard",
            "Copied ${clean.length} characters to clipboard: \"$preview${if (clean.length > 48) "…" else ""}\"",
            mapOf("char_count" to clean.length)
        )
    }

    private fun executeGetFullScreenText(): ToolExecutionResult {
        val service = JarvisAccessibilityService.instance
            ?: return openAccessibilitySettingsResult("get_full_screen_text")
        val fullText = service.getFullScreenText(maxChars = 4000)
        return if (fullText.isNotBlank()) {
            ok(
                "get_full_screen_text",
                "Read full screen text (${fullText.length} chars)",
                mapOf("full_text" to fullText, "char_count" to fullText.length)
            )
        } else {
            ok(
                "get_full_screen_text",
                "No visible text found on the current screen.",
                mapOf("full_text" to "", "char_count" to 0)
            )
        }
    }

    private suspend fun executeTapScreen(
        targetText: String,
        xPercent: Float?,
        yPercent: Float?
    ): ToolExecutionResult {
        val service = JarvisAccessibilityService.instance
            ?: return openAccessibilitySettingsResult("tap_screen")

        val result = when {
            targetText.isNotBlank() -> service.tapNodeByText(targetText)
            xPercent != null && yPercent != null -> service.tapPercent(xPercent, yPercent)
            else -> Result.failure(IllegalArgumentException("Provide target_text or x_percent/y_percent to tap."))
        }

        return result.fold(
            onSuccess = { msg -> ok("tap_screen", msg) },
            onFailure = { err -> fail("tap_screen", err.message ?: "Tap failed.") }
        )
    }

    private suspend fun executeScrollScreen(direction: String): ToolExecutionResult {
        val service = JarvisAccessibilityService.instance
            ?: return openAccessibilitySettingsResult("scroll_screen")

        return service.scrollScreen(direction).fold(
            onSuccess = { msg -> ok("scroll_screen", msg) },
            onFailure = { err -> fail("scroll_screen", err.message ?: "Scroll failed.") }
        )
    }

    private fun executeSystemNavigation(action: String): ToolExecutionResult {
        val service = JarvisAccessibilityService.instance
            ?: return openAccessibilitySettingsResult("system_navigation")

        return service.performSystemNavigation(action).fold(
            onSuccess = { msg -> ok("system_navigation", msg) },
            onFailure = { err -> fail("system_navigation", err.message ?: "Navigation failed.") }
        )
    }

    private fun executeGetScreenElements(toolName: String = "get_screen_elements"): ToolExecutionResult {
        val service = JarvisAccessibilityService.instance
            ?: return openAccessibilitySettingsResult(toolName)

        val detailed = service.getDetailedScreenElements(maxItems = 65)
        val formattedLines = detailed.map { it.toFormattedLine() }
        val structured = JSONArray().apply {
            detailed.forEach { el ->
                put(
                    JSONObject().apply {
                        put("type", el.type)
                        put("label", el.label)
                        put("x", el.centerX)
                        put("y", el.centerY)
                        put("clickable", el.isClickable)
                        put("editable", el.isEditable)
                        put("scrollable", el.isScrollable)
                    }
                )
            }
        }
        return ok(
            toolName,
            "Read ${detailed.size} visible elements with coordinates",
            mapOf(
                "elements" to JSONArray(formattedLines),
                "nodes" to structured
            )
        )
    }

    private fun executeSaveMemory(fact: String): ToolExecutionResult {
        val saved = memoryStore.saveMemory(fact)
            ?: return fail("save_memory", "Cannot save an empty memory.")
        return ok(
            "save_memory",
            "Remembered: ${saved.fact}",
            mapOf("memory_id" to saved.id, "fact" to saved.fact)
        )
    }

    private fun executeDeleteMemory(keyword: String): ToolExecutionResult {
        val clean = keyword.trim()
        if (clean.isBlank()) return fail("delete_memory", "Provide a keyword to delete matching memories.")
        val removed = memoryStore.deleteMemoryByKeyword(clean)
        return if (removed.isNotEmpty()) {
            ok(
                "delete_memory",
                "Deleted ${removed.size} memory item(s) matching '$clean'",
                mapOf("deleted_count" to removed.size)
            )
        } else {
            fail("delete_memory", "No saved memory matched '$clean'.")
        }
    }

    private fun executeSetReminder(task: String, delayMinutes: Int): ToolExecutionResult {
        val cleanTask = task.trim()
        if (cleanTask.isBlank()) return fail("set_reminder", "Reminder task cannot be blank.")
        val safeMinutes = delayMinutes.coerceIn(1, 7 * 24 * 60)
        val triggerAt = JarvisReminderReceiver.schedule(appContext, cleanTask, safeMinutes)
        val triggerStr = SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date(triggerAt))
        return ok(
            "set_reminder",
            "Reminder set in $safeMinutes min ($triggerStr): $cleanTask",
            mapOf("task" to cleanTask, "delay_minutes" to safeMinutes, "trigger_time" to triggerStr)
        )
    }

    private suspend fun executeWaitSeconds(seconds: Int, statusNote: String): ToolExecutionResult {
        val clamped = seconds.coerceIn(1, 300)
        delay(clamped * 1000L)
        val label = if (statusNote.isNotBlank()) "$statusNote (${clamped}s)" else "Waited ${clamped}s"
        return ok("wait_seconds", label, mapOf("waited_seconds" to clamped))
    }

    private fun openAccessibilitySettingsResult(toolName: String): ToolExecutionResult {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        appContext.startActivity(intent)
        return fail(
            toolName,
            "Jarvis Screen Control Accessibility Service is not enabled yet. Opened Accessibility Settings so the user can enable it."
        )
    }

    private data class ResolvedContact(val number: String, val displayName: String?)

    private fun resolveContactOrNumber(input: String): ResolvedContact? {
        val trimmed = input.trim()
        val digitsOnly = trimmed.filter { it.isDigit() }
        if (digitsOnly.length >= 3 && trimmed.all { it.isDigit() || it in "+-() " }) {
            return ResolvedContact(trimmed, null)
        }

        val hasContactsPerm = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasContactsPerm) return null

        val uri = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )
        val selection = "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?"
        val selectionArgs = arrayOf("%$trimmed%")

        return runCatching {
            appContext.contentResolver.query(uri, projection, selection, selectionArgs, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                    val numIdx = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.NUMBER)
                    val name = cursor.getString(nameIdx)
                    val num = cursor.getString(numIdx)
                    if (!num.isNullOrBlank()) ResolvedContact(num.trim(), name) else null
                } else {
                    null
                }
            }
        }.getOrNull()
    }

    private fun ok(
        toolName: String,
        summary: String,
        extra: Map<String, Any> = emptyMap()
    ): ToolExecutionResult {
        val payload = JSONObject().apply {
            put("status", "success")
            put("message", summary)
            extra.forEach { (k, v) -> put(k, v) }
        }
        return ToolExecutionResult(toolName, summary, true, payload)
    }

    private fun fail(toolName: String, message: String): ToolExecutionResult {
        val payload = JSONObject().apply {
            put("status", "error")
            put("message", message)
        }
        return ToolExecutionResult(toolName, message, false, payload)
    }
}
