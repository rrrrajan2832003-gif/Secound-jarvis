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
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import android.text.TextUtils
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.model.VoiceSessionState
import com.example.runtime.JarvisRuntime
import com.example.runtime.JarvisUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlin.math.abs

private const val TAG = "FloatingMicService"
private const val CHANNEL_ID = "jarvis_floating_mic_channel"
private const val NOTIFICATION_ID = 4102

class FloatingMicService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var runtime: JarvisRuntime
    private var windowManager: WindowManager? = null

    private var rootContainer: LinearLayout? = null
    private var avatarView: FloatingAvatarView? = null
    private var captionButtonView: TextView? = null
    private var captionBannerView: TextView? = null
    private var overlayLayoutParams: WindowManager.LayoutParams? = null

    private var stateObserverJob: Job? = null
    private var wakeDetector: WakeWordDetector? = null
    private var partialWakeLock: PowerManager.WakeLock? = null
    private var isOverlayAttached = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        runtime = JarvisRuntime.getInstance(applicationContext)
        windowManager = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        createNotificationChannel()

        val initialNotification = buildNotification(
            isActive = false,
            isMuted = false,
            isWakeWordListening = false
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

        wakeDetector = WakeWordDetector(
            context = this,
            onWakeDetected = {
                serviceScope.launch(Dispatchers.Main.immediate) {
                    handleWakeWordTriggered()
                }
            },
            onListeningStateChanged = { listening ->
                runtime.setWakeWordListening(listening)
            }
        )

        runtime.setServiceRunning(true)

        stateObserverJob = serviceScope.launch {
            runtime.uiState.collect { state ->
                syncWakeLock(state)
                syncWakeWordDetector(state)
                syncFloatingOverlay(state)
                updateNotification(state)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_SERVICE -> {
                runtime.setWakeWordEnabled(false)
                runtime.setFloatingOrbEnabled(false)
                runtime.endVoiceSession(closeConsole = false)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_TOGGLE_MUTE -> {
                runtime.toggleFromFloatingOrb()
            }
            ACTION_END_VOICE -> {
                runtime.endVoiceSession(closeConsole = false)
            }
            ACTION_REFRESH -> Unit
        }
        val state = runtime.uiState.value
        if (!state.isWakeWordEnabled && !state.isFloatingOrbEnabled && !state.isVoiceSessionActive) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    private fun handleWakeWordTriggered() {
        wakeScreenOverLockIfNeeded()
        runtime.wakeFromBackground(inlineCommand = null)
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

            // Launch MainActivity with showWhenLocked=true & turnScreenOn=true so Jarvis replies over lock screen
            val lockIntent = Intent(this, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_NO_USER_ACTION
                )
                putExtra(EXTRA_LOCK_SCREEN_WAKE, true)
            }
            runCatching { startActivity(lockIntent) }
        }
    }

    private fun syncWakeLock(state: JarvisUiState) {
        val needsLock = (state.isWakeWordEnabled || state.isVoiceSessionActive) && state.capabilities.hasMic
        if (needsLock) {
            if (partialWakeLock == null) {
                val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
                partialWakeLock = pm?.newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK,
                    "Jarvis:WakeWordCpuLock"
                )
            }
            if (partialWakeLock?.isHeld == false) {
                runCatching { partialWakeLock?.acquire(60 * 60 * 1000L) }
            }
        } else {
            if (partialWakeLock?.isHeld == true) {
                runCatching { partialWakeLock?.release() }
            }
        }
    }

    private fun syncWakeWordDetector(state: JarvisUiState) {
        val detector = wakeDetector ?: return
        val shouldListenForWake = state.isWakeWordEnabled &&
            !state.isVoiceSessionActive &&
            state.capabilities.hasMic

        if (shouldListenForWake) {
            detector.start()
        } else if (state.isVoiceSessionActive) {
            detector.pause()
        } else {
            detector.stop()
        }
    }

    private fun syncFloatingOverlay(state: JarvisUiState) {
        val canDraw = Settings.canDrawOverlays(this)
        val shouldShow = canDraw && (state.isFloatingOverlayVisible || state.isFloatingOrbEnabled)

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

            // Strictly fixed 68dp x 68dp avatar view
            val fixedSizePx = (68f * density).toInt()
            val avatar = FloatingAvatarView(this)
            container.addView(avatar, LinearLayout.LayoutParams(fixedSizePx, fixedSizePx))

            // Dedicated Hindi Devanagari Caption (CC / हिंदी) toggle button neatly below avatar
            val ccBtn = TextView(this).apply {
                textSize = 10.5f
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding((10 * density).toInt(), (4 * density).toInt(), (10 * density).toInt(), (4 * density).toInt())
                setOnClickListener {
                    runtime.toggleHindiCaptions()
                }
            }
            val ccParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (4 * density).toInt()
            }
            container.addView(ccBtn, ccParams)

            // Compact Devanagari / live subtitle strip neatly below toggle when active
            val captionStrip = TextView(this).apply {
                textSize = 11f
                setTextColor(Color.parseColor("#E0F7FA"))
                gravity = Gravity.CENTER
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                maxWidth = (210 * density).toInt()
                setPadding((10 * density).toInt(), (5 * density).toInt(), (10 * density).toInt(), (5 * density).toInt())
                background = createPillBackground("#050B14", "#00E5FF", 12f * density)
                visibility = View.GONE
            }
            val stripParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (4 * density).toInt()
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
                y = (28 * density).toInt()
            }

            setupDragAndTap(avatar, container, wm, params)

            runCatching {
                wm.addView(container, params)
                rootContainer = container
                avatarView = avatar
                captionButtonView = ccBtn
                captionBannerView = captionStrip
                overlayLayoutParams = params
                isOverlayAttached = true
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

        captionButtonView?.apply {
            val on = state.hindiCaptionEnabled
            text = if (on) "CC हिंदी • ON" else "CC हिंदी"
            setTextColor(if (on) Color.parseColor("#050B14") else Color.parseColor("#00E5FF"))
            background = createPillBackground(
                fillHex = if (on) "#00E5FF" else "#0A1424",
                strokeHex = "#00E5FF",
                cornerRadiusPx = 14f * density
            )
        }

        captionBannerView?.apply {
            val captionText = when {
                state.hindiCaptionEnabled && state.liveAssistantSubtitle.isNotBlank() ->
                    state.liveAssistantSubtitle
                state.hindiCaptionEnabled && state.liveUserSubtitle.isNotBlank() ->
                    state.liveUserSubtitle
                !state.lastActionSummary.isNullOrBlank() && state.isVoiceSessionActive ->
                    state.lastActionSummary
                else -> ""
            }
            if (captionText.isNotBlank()) {
                text = captionText
                visibility = View.VISIBLE
            } else {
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

    private fun setupDragAndTap(
        tapTarget: View,
        container: View,
        wm: WindowManager,
        params: WindowManager.LayoutParams
    ) {
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var downTimeMs = 0L
        var moved = false

        tapTarget.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    downTimeMs = System.currentTimeMillis()
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
                        moved = true
                    }
                    params.x = initialX + dx
                    params.y = initialY + dy
                    runCatching { wm.updateViewLayout(container, params) }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val elapsed = System.currentTimeMillis() - downTimeMs
                    if (!moved) {
                        if (elapsed >= 550L) {
                            openMainApp()
                        } else {
                            val handled = runtime.toggleFromFloatingOrb()
                            if (!handled) {
                                openMainApp()
                            }
                        }
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun detachOverlay() {
        if (!isOverlayAttached) return
        avatarView?.stopAnimationLoop()
        rootContainer?.let { view ->
            runCatching { windowManager?.removeView(view) }
        }
        rootContainer = null
        avatarView = null
        captionButtonView = null
        captionBannerView = null
        overlayLayoutParams = null
        isOverlayAttached = false
    }

    private fun openMainApp() {
        val intent = Intent(this, MainActivity::class.java).apply {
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
                isWakeWordListening = state.isWakeWordEnabled
            )
        )
    }

    private fun buildNotification(
        isActive: Boolean,
        isMuted: Boolean,
        isWakeWordListening: Boolean
    ): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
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

        val stopOverlayIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, FloatingMicService::class.java).apply { action = ACTION_STOP_SERVICE },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val statusLine = when {
            isActive && isMuted -> "J.A.R.V.I.S. active (mic muted). Tap avatar to resume."
            isActive -> "J.A.R.V.I.S. is listening & ready for commands."
            isWakeWordListening -> "Silent standby — say \"Jarvis\" anytime (even locked)."
            else -> getString(R.string.overlay_notification_body)
        }

        val toggleLabel = when {
            !isActive -> "Wake Jarvis"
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
            .addAction(0, "Stop Standby", stopOverlayIntent)
            .build()
    }

    override fun onDestroy() {
        wakeDetector?.destroy()
        wakeDetector = null
        stateObserverJob?.cancel()
        serviceScope.cancel()
        if (partialWakeLock?.isHeld == true) {
            runCatching { partialWakeLock?.release() }
        }
        partialWakeLock = null
        detachOverlay()
        runtime.setWakeWordListening(false)
        runtime.setServiceRunning(false)
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP_SERVICE = "com.example.service.STOP_FLOATING_MIC"
        const val ACTION_TOGGLE_MUTE = "com.example.service.TOGGLE_FLOATING_MIC"
        const val ACTION_END_VOICE = "com.example.service.END_VOICE"
        const val ACTION_REFRESH = "com.example.service.REFRESH_SERVICE"
        const val EXTRA_LOCK_SCREEN_WAKE = "extra_lock_screen_wake"

        fun syncService(context: Context, shouldRun: Boolean) {
            if (shouldRun) {
                start(context)
            } else {
                stop(context)
            }
        }

        fun start(context: Context) {
            val intent = Intent(context, FloatingMicService::class.java).apply {
                action = ACTION_REFRESH
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, FloatingMicService::class.java)
            runCatching { context.stopService(intent) }
        }
    }
}
