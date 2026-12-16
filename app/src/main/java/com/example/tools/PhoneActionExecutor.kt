package com.example.tools

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.provider.ContactsContract
import android.provider.Settings
import android.telephony.SmsManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.service.JarvisAccessibilityService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

private const val TAG = "PhoneActionExecutor"

data class ToolExecutionResult(
    val toolName: String,
    val summary: String,
    val success: Boolean,
    val responsePayload: JSONObject
)

class PhoneActionExecutor(private val context: Context) {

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

    suspend fun execute(name: String, args: JSONObject): ToolExecutionResult = withContext(Dispatchers.IO) {
        try {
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
                "search_web" -> executeSearchWeb(
                    engine = args.optString("engine", "google"),
                    query = args.optString("query")
                )
                "tap_screen" -> executeTapScreen(
                    targetText = args.optString("target_text"),
                    xPercent = if (args.has("x_percent") && !args.isNull("x_percent")) args.optDouble("x_percent").toFloat() else null,
                    yPercent = if (args.has("y_percent") && !args.isNull("y_percent")) args.optDouble("y_percent").toFloat() else null
                )
                "scroll_screen" -> executeScrollScreen(args.optString("direction", "down"))
                "system_navigation" -> executeSystemNavigation(args.optString("action", "back"))
                "read_screen_elements" -> executeReadScreenElements()
                else -> fail(name, "Unknown tool: $name")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Tool '$name' execution failed", e)
            fail(name, e.localizedMessage ?: "Failed to execute $name.")
        }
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
    private fun executePhoneCall(contactOrNumber: String): ToolExecutionResult {
        val raw = contactOrNumber.trim()
        if (raw.isBlank()) return fail("make_phone_call", "No contact name or number provided.")

        val resolved = resolveContactOrNumber(raw)
            ?: return fail("make_phone_call", "Could not find a phone number for '$raw'. Check Contacts permission or provide digits.")

        val canCallDirectly = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.CALL_PHONE
        ) == PackageManager.PERMISSION_GRANTED

        val intent = if (canCallDirectly) {
            Intent(Intent.ACTION_CALL, Uri.parse("tel:${Uri.encode(resolved.number)}"))
        } else {
            Intent(Intent.ACTION_DIAL, Uri.parse("tel:${Uri.encode(resolved.number)}"))
        }.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        appContext.startActivity(intent)
        val label = resolved.displayName ?: resolved.number
        val summary = if (canCallDirectly) "Calling $label" else "Opened dialer for $label"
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

        // SMS path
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

    private fun executeReadScreenElements(): ToolExecutionResult {
        val service = JarvisAccessibilityService.instance
            ?: return openAccessibilitySettingsResult("read_screen_elements")

        val elements = service.readVisibleElements()
        return ok(
            "read_screen_elements",
            "Read ${elements.size} visible items on screen",
            mapOf("elements" to JSONArray(elements))
        )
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
