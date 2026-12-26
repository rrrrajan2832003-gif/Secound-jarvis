package com.example.service

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.TextUtils
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.runtime.JarvisRuntime
import com.example.runtime.JarvisUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

private const val TAG = "FloatingMicService"
private const val CHANNEL_ID = "jarvis_floating_mic_channel"
private const val NOTIFICATION_ID = 4102

/**
 * On-demand foreground overlay service triggered by JarvisTriggerActivity ("Hey Google, Open Jarvis").
 * Zero always-on wake-word mic listener: stops itself automatically once the 7s voice session
 * and 30s floating avatar auto-hide finish so the microphone and service are 100% OFF in standby.
 */
class FloatingMicService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var runtime: JarvisRuntime
    private var windowManager: WindowManager? = null

    private var rootContainer: LinearLayout? = null
    private var avatarView: FloatingAvatarView? = null
    private var taskStatusPillView: TextView? = null
    private var captionBannerView: TextView? = null
    private var miniChatContainer: LinearLayout? = null
    private var miniChatInput: EditText? = null
    private var overlayLayoutParams: WindowManager.LayoutParams? = null
    private var isMiniChatVisible = false

    private var stateObserverJob: Job? = null
    private var dismissPopupJob: Job? = null
    private var isOverlayAttached = false
    private var hasEnteredActiveWindow = false
    private var taskWakeLock: PowerManager.WakeLock? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var pendingTapRunnable: Runnable? = null
    private var longPressRunnable: Runnable? = null
    private var multiTapCount = 0
    private var firstTapTimeMs = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        runtime = JarvisRuntime.getInstance(applicationContext)
        windowManager = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        createNotificationChannel()

        val initialNotification = buildNotification(
            isActive = false,
            isMuted = false,
            autoHideRemaining = null
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                initialNotification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
        } else {
            startForeground(NOTIFICATION_ID, initialNotification)
        }

        runtime.setServiceRunning(true)

        stateObserverJob = serviceScope.launch {
            runtime.uiState.collect { state ->
                if (state.isVoiceSessionActive || state.isFloatingOverlayVisible || state.isTaskRunning) {
                    hasEnteredActiveWindow = true
                }
                syncTaskWakeLock(state.isTaskRunning)
                syncFloatingOverlay(state)
                updateNotification(state)

                if (hasEnteredActiveWindow &&
                    !state.isVoiceSessionActive &&
                    !state.isFloatingOverlayVisible &&
                    !state.isTaskRunning
                ) {
                    Log.i(TAG, "Voice session closed & 30s avatar auto-hide finished; stopping FloatingMicService.")
                    stopSelf()
                }
            }
        }
    }

    private fun syncTaskWakeLock(shouldHold: Boolean) {
        if (shouldHold) {
            if (taskWakeLock?.isHeld != true) {
                val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
                runCatching {
                    val wl = taskWakeLock ?: pm.newWakeLock(
                        PowerManager.PARTIAL_WAKE_LOCK,
                        "Jarvis:LongTaskWakeLock"
                    ).also { taskWakeLock = it }
                    if (!wl.isHeld) {
                        wl.acquire(20 * 60_000L)
                        Log.i(TAG, "Acquired PARTIAL_WAKE_LOCK for active task.")
                    }
                }.onFailure {
                    Log.w(TAG, "Failed to acquire task WakeLock", it)
                }
            }
        } else {
            runCatching {
                taskWakeLock?.let { wl ->
                    if (wl.isHeld) {
                        wl.release()
                        Log.i(TAG, "Released PARTIAL_WAKE_LOCK after task ended.")
                    }
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_WAKE_TRIGGER -> {
                hasEnteredActiveWindow = true
                wakeScreenOverLockIfNeeded()
                runtime.wakeFromBackground(inlineCommand = null)
                dismissPopupJob?.cancel()
                dismissPopupJob = serviceScope.launch {
                    delay(450L)
                    JarvisAccessibilityService.instance?.dispatchNeutralScreenDismissTap()
                }
                return START_NOT_STICKY
            }
            ACTION_STOP_SERVICE -> {
                runtime.endVoiceSession(closeConsole = false, hideOverlay = true)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_TOGGLE_MUTE -> {
                hasEnteredActiveWindow = true
                runtime.toggleFromFloatingOrb()
            }
            ACTION_END_VOICE -> {
                runtime.endVoiceSession(closeConsole = false, hideOverlay = true)
                stopSelf()
                return START_NOT_STICKY
            }
            else -> {
                val state = runtime.uiState.value
                if (!state.isVoiceSessionActive && !state.isFloatingOverlayVisible) {
                    stopSelf()
                    return START_NOT_STICKY
                }
            }
        }
        return START_NOT_STICKY
    }

    @Suppress("DEPRECATION")
    private fun wakeScreenOverLockIfNeeded() {
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
        val km = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        val isScreenOff = pm != null && !pm.isInteractive
        val isLocked = km?.isKeyguardLocked == true

        if (isScreenOff || isLocked) {
            runCatching {
                val wakeLock = pm?.newWakeLock(
                    PowerManager.SCREEN_BRIGHT_WAKE_LOCK or
                        PowerManager.ACQUIRE_CAUSES_WAKEUP or
                        PowerManager.ON_AFTER_RELEASE,
                    "Jarvis:LockScreenWake"
                )
                wakeLock?.acquire(8_000L)
            }.onFailure {
                Log.w(TAG, "Screen wake lock failed", it)
            }
        }
    }

    private fun syncFloatingOverlay(state: JarvisUiState) {
        val canDraw = Settings.canDrawOverlays(this)
        val shouldShow = canDraw && state.isFloatingOverlayVisible

        if (!shouldShow) {
            detachOverlay()
            return
        }

        attachOrUpdateOverlay(state)
    }

    private fun attachOrUpdateOverlay(state: JarvisUiState) {
        val wm = windowManager ?: return
        val density = resources.displayMetrics.density

        if (!isOverlayAttached) {
            val container = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
            }

            // Strictly fixed 68dp x 68dp avatar view (never scales/zooms)
            val fixedSizePx = (68f * density).toInt()
            val avatar = FloatingAvatarView(this)
            container.addView(avatar, LinearLayout.LayoutParams(fixedSizePx, fixedSizePx))

            // Mini live task status pill shown ONLY while isTaskRunning == true
            val taskStatusPill = TextView(this).apply {
                textSize = 11.5f
                setTextColor(Color.parseColor("#E0F7FA"))
                gravity = Gravity.CENTER
                isSingleLine = true
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.MARQUEE
                marqueeRepeatLimit = -1
                isSelected = true
                isHorizontalFadingEdgeEnabled = true
                maxWidth = (180 * density).toInt()
                setPadding(
                    (10 * density).toInt(),
                    (3.5f * density).toInt(),
                    (10 * density).toInt(),
                    (3.5f * density).toInt()
                )
                background = createPillBackground("#CC07101C", "#8800E5FF", 999f * density)
                visibility = View.GONE
            }
            val pillParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (4 * density).toInt()
            }
            container.addView(taskStatusPill, pillParams)

            // Compact floating mini-chat input card opened on long-press (>= 550ms)
            val chatCard = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(
                    (8 * density).toInt(),
                    (6 * density).toInt(),
                    (6 * density).toInt(),
                    (6 * density).toInt()
                )
                background = createPillBackground("#EA07101C", "#00E5FF", 16f * density)
                visibility = View.GONE
            }
            val chatInput = EditText(this).apply {
                hint = "Ask Jarvis…"
                setHintTextColor(Color.parseColor("#80B2C4"))
                setTextColor(Color.parseColor("#E0F7FA"))
                textSize = 13f
                isSingleLine = true
                background = null
                imeOptions = EditorInfo.IME_ACTION_SEND
                setPadding(
                    (4 * density).toInt(),
                    (6 * density).toInt(),
                    (4 * density).toInt(),
                    (6 * density).toInt()
                )
                minimumHeight = (40 * density).toInt()
            }
            val sendBtn = Button(this).apply {
                text = "Send"
                isAllCaps = false
                textSize = 11.5f
                setTextColor(Color.parseColor("#050B14"))
                background = createPillBackground("#00E5FF", "#00E5FF", 12f * density)
                minimumWidth = 0
                minWidth = 0
                minimumHeight = 0
                minHeight = 0
                setPadding(
                    (10 * density).toInt(),
                    (6 * density).toInt(),
                    (10 * density).toInt(),
                    (6 * density).toInt()
                )
            }
            val closeBtn = TextView(this).apply {
                text = "✕"
                textSize = 13f
                setTextColor(Color.parseColor("#9CC4D6"))
                gravity = Gravity.CENTER
                setPadding(
                    (8 * density).toInt(),
                    (6 * density).toInt(),
                    (6 * density).toInt(),
                    (6 * density).toInt()
                )
            }
            val sendAction = {
                val query = chatInput.text?.toString()?.trim().orEmpty()
                if (query.isNotBlank()) {
                    runtime.sendTypedCommand(query)
                }
                hideMiniChatBox()
            }
            sendBtn.setOnClickListener { sendAction() }
            closeBtn.setOnClickListener { hideMiniChatBox() }
            chatInput.setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_DONE) {
                    sendAction()
                    true
                } else {
                    false
                }
            }
            chatCard.addView(
                chatInput,
                LinearLayout.LayoutParams(
                    (172 * density).toInt(),
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
            chatCard.addView(
                sendBtn,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { leftMargin = (4 * density).toInt() }
            )
            chatCard.addView(
                closeBtn,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
            container.addView(
                chatCard,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (6 * density).toInt() }
            )

            // Clean live voice transcript box ONLY (zero buttons, hidden when Caption OFF or nobody speaking)
            val captionStrip = TextView(this).apply {
                textSize = 11.5f
                setTextColor(Color.parseColor("#E0F7FA"))
                gravity = Gravity.CENTER
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                maxWidth = (220 * density).toInt()
                setPadding((10 * density).toInt(), (5 * density).toInt(), (10 * density).toInt(), (5 * density).toInt())
                background = createPillBackground("#050B14", "#00E5FF", 12f * density)
                visibility = View.GONE
            }
            val stripParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (5 * density).toInt()
            }
            container.addView(captionStrip, stripParams)

            val layoutType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                layoutType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                x = 0
                y = (32 * density).toInt()
            }

            setupDragAndTap(avatar, container, wm, params)

            runCatching {
                wm.addView(container, params)
                rootContainer = container
                avatarView = avatar
                taskStatusPillView = taskStatusPill
                captionBannerView = captionStrip
                miniChatContainer = chatCard
                miniChatInput = chatInput
                overlayLayoutParams = params
                isOverlayAttached = true
                isMiniChatVisible = false
                avatar.startAnimationLoop()
            }.onFailure {
                Log.w(TAG, "Failed to attach floating overlay", it)
            }
        }

        avatarView?.updateState(
            style = state.avatarStyle,
            state = state.sessionState,
            muted = state.isMuted,
            level = state.combinedAudioLevel
        )

        val pillText = if (state.isTaskRunning) state.liveTaskStatusPill.trim() else ""
        taskStatusPillView?.apply {
            if (pillText.isNotBlank()) {
                if (text.toString() != pillText) {
                    text = pillText
                }
                isSelected = true
                visibility = View.VISIBLE
            } else {
                text = ""
                visibility = View.GONE
            }
        }

        captionBannerView?.apply {
            val liveVoiceText = if (state.hindiCaptionEnabled) state.floatingCaptionText.trim() else ""
            if (liveVoiceText.isNotBlank()) {
                text = liveVoiceText
                visibility = View.VISIBLE
            } else {
                text = ""
                visibility = View.GONE
            }
        }
    }

    private fun createPillBackground(fillHex: String, strokeHex: String, cornerRadiusPx: Float): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = cornerRadiusPx
            setColor(Color.parseColor(fillHex))
            setStroke((1.2f * resources.displayMetrics.density).toInt(), Color.parseColor(strokeHex))
        }
    }

    private fun showMiniChatBox() {
        val chatBox = miniChatContainer ?: return
        val input = miniChatInput ?: return
        val container = rootContainer ?: return
        val params = overlayLayoutParams ?: return
        val wm = windowManager ?: return

        isMiniChatVisible = true
        chatBox.visibility = View.VISIBLE
        params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
        runCatching { wm.updateViewLayout(container, params) }

        input.post {
            input.requestFocus()
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun hideMiniChatBox() {
        val input = miniChatInput
        if (input != null) {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(input.windowToken, 0)
            input.setText("")
            input.clearFocus()
        }
        miniChatContainer?.visibility = View.GONE
        isMiniChatVisible = false

        val container = rootContainer
        val params = overlayLayoutParams
        val wm = windowManager
        if (container != null && params != null && wm != null && isOverlayAttached) {
            params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
            runCatching { wm.updateViewLayout(container, params) }
        }
    }

    private fun setupDragAndTap(
        tapTarget: View,
        container: View,
        wm: WindowManager,
        params: WindowManager.LayoutParams
    ) {
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        val tripleTapWindowMs = 600L
        val tapDispatchDelayMs = 310L
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var moved = false
        var longPressTriggered = false

        tapTarget.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    moved = false
                    longPressTriggered = false

                    cancelLongPress()
                    val lpRunnable = Runnable {
                        longPressRunnable = null
                        if (!moved) {
                            longPressTriggered = true
                            cancelPendingTap()
                            multiTapCount = 0
                            if (isMiniChatVisible) {
                                hideMiniChatBox()
                            } else {
                                showMiniChatBox()
                            }
                        }
                    }
                    longPressRunnable = lpRunnable
                    mainHandler.postDelayed(lpRunnable, 550L)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
                        moved = true
                        cancelLongPress()
                    }
                    if (!longPressTriggered && moved) {
                        params.x = initialX + dx
                        params.y = initialY + dy
                        runCatching { wm.updateViewLayout(container, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    cancelLongPress()
                    if (!moved && !longPressTriggered) {
                        val now = System.currentTimeMillis()
                        if (multiTapCount == 0 || now - firstTapTimeMs > tripleTapWindowMs) {
                            multiTapCount = 1
                            firstTapTimeMs = now
                        } else {
                            multiTapCount++
                        }

                        cancelPendingTap()
                        if (multiTapCount >= 3) {
                            // Triple-tap (3 taps within 600ms): close session, hide overlay, and stop service
                            multiTapCount = 0
                            firstTapTimeMs = 0L
                            Log.i(TAG, "Triple-tap on floating avatar: closing Jarvis completely.")
                            hideMiniChatBox()
                            runtime.endVoiceSession(closeConsole = false, hideOverlay = true)
                            stopSelf()
                        } else {
                            val scheduledCount = multiTapCount
                            val remainingWindow = (tripleTapWindowMs - (now - firstTapTimeMs)).coerceAtLeast(180L)
                            val delayMs = minOf(tapDispatchDelayMs, remainingWindow)
                            val dispatchRunnable = Runnable {
                                pendingTapRunnable = null
                                multiTapCount = 0
                                firstTapTimeMs = 0L
                                when (scheduledCount) {
                                    2 -> {
                                        // Double-tap opens MainActivity Settings
                                        hideMiniChatBox()
                                        openMainSettings()
                                    }
                                    1 -> {
                                        // Single-tap cancels active task OR toggles mute/mic
                                        if (runtime.uiState.value.isTaskRunning) {
                                            runtime.cancelActiveLongTask()
                                        } else {
                                            val handled = runtime.toggleFromFloatingOrb()
                                            if (!handled) {
                                                openMainSettings()
                                            }
                                        }
                                    }
                                }
                            }
                            pendingTapRunnable = dispatchRunnable
                            mainHandler.postDelayed(dispatchRunnable, delayMs)
                        }
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    cancelLongPress()
                    true
                }
                else -> false
            }
        }
    }

    private fun cancelLongPress() {
        longPressRunnable?.let { mainHandler.removeCallbacks(it) }
        longPressRunnable = null
    }

    private fun cancelPendingTap() {
        pendingTapRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingTapRunnable = null
    }

    private fun detachOverlay() {
        cancelLongPress()
        cancelPendingTap()
        multiTapCount = 0
        firstTapTimeMs = 0L
        hideMiniChatBox()
        if (!isOverlayAttached) return
        avatarView?.stopAnimationLoop()
        rootContainer?.let { view ->
            runCatching { windowManager?.removeView(view) }
        }
        rootContainer = null
        avatarView = null
        taskStatusPillView = null
        captionBannerView = null
        miniChatContainer = null
        miniChatInput = null
        overlayLayoutParams = null
        isOverlayAttached = false
        isMiniChatVisible = false
    }

    private fun openMainSettings() {
        val intent = Intent(this, MainActivity::class.java).apply {
            action = MainActivity.ACTION_OPEN_SETTINGS
            putExtra(MainActivity.EXTRA_OPEN_SETTINGS, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        startActivity(intent)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.overlay_notification_channel),
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.createNotificationChannel(channel)
        }
    }

    private fun updateNotification(state: JarvisUiState) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        nm.notify(
            NOTIFICATION_ID,
            buildNotification(
                isActive = state.isVoiceSessionActive,
                isMuted = state.isMuted,
                isTaskRunning = state.isTaskRunning,
                taskDescription = state.activeTaskDescription,
                autoHideRemaining = state.autoHideCountdownSeconds
            )
        )
    }

    private fun buildNotification(
        isActive: Boolean,
        isMuted: Boolean,
        isTaskRunning: Boolean = false,
        taskDescription: String? = null,
        autoHideRemaining: Int?
    ): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                action = MainActivity.ACTION_OPEN_SETTINGS
                putExtra(MainActivity.EXTRA_OPEN_SETTINGS, true)
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val toggleIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, FloatingMicService::class.java).apply { action = ACTION_TOGGLE_MUTE },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val closeOverlayIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, FloatingMicService::class.java).apply { action = ACTION_STOP_SERVICE },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val statusLine = when {
            isTaskRunning -> "Task running (tap avatar to stop): ${taskDescription ?: "In progress"}"
            isActive && isMuted -> "J.A.R.V.I.S. active (mic muted). Tap avatar to resume."
            isActive -> "Listening (40s mic & overlay auto-off active)…"
            autoHideRemaining != null -> "Mic OFF • Floating avatar hides in ${autoHideRemaining}s"
            else -> getString(R.string.overlay_notification_body)
        }

        val toggleLabel = when {
            !isActive -> "Speak 40s"
            isMuted -> "Unmute"
            else -> "Mute"
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.overlay_notification_title))
            .setContentText(statusLine)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .addAction(0, toggleLabel, toggleIntent)
            .addAction(0, "Dismiss", closeOverlayIntent)
            .build()
    }

    override fun onDestroy() {
        dismissPopupJob?.cancel()
        stateObserverJob?.cancel()
        serviceScope.cancel()
        syncTaskWakeLock(false)
        detachOverlay()
        runtime.setServiceRunning(false)
        super.onDestroy()
    }

    companion object {
        const val ACTION_WAKE_TRIGGER = "com.example.service.ACTION_WAKE_TRIGGER"
        const val ACTION_STOP_SERVICE = "com.example.service.STOP_FLOATING_MIC"
        const val ACTION_TOGGLE_MUTE = "com.example.service.TOGGLE_FLOATING_MIC"
        const val ACTION_END_VOICE = "com.example.service.END_VOICE"

        fun triggerWake(context: Context) {
            val intent = Intent(context, FloatingMicService::class.java).apply {
                action = ACTION_WAKE_TRIGGER
            }
            ContextCompat.startForegroundService(context, intent)
        }
    }
}
