package com.example.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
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
    private var pandaView: PandaOverlayView? = null
    private var pandaLayoutParams: WindowManager.LayoutParams? = null
    private var stateObserverJob: Job? = null
    private var wakeDetector: WakeWordDetector? = null
    private var isOverlayAttached = false
    private var lastCompactMode: Boolean? = null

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
            onWakeDetected = { inlineCommand ->
                runtime.wakeFromBackground(inlineCommand)
            },
            onListeningStateChanged = { listening ->
                runtime.setWakeWordListening(listening)
            }
        )

        runtime.setServiceRunning(true)

        stateObserverJob = serviceScope.launch {
            runtime.uiState.collect { state ->
                syncWakeWordDetector(state)
                syncPandaOverlay(state)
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

    private fun syncWakeWordDetector(state: JarvisUiState) {
        val detector = wakeDetector ?: return
        val shouldDetectWakeWord = state.isWakeWordEnabled &&
            !state.isVoiceSessionActive &&
            state.capabilities.hasMic &&
            state.hasConfiguredApiKey

        if (shouldDetectWakeWord) {
            if (!state.isWakeWordListening) {
                detector.start()
            }
        } else if (state.isVoiceSessionActive) {
            detector.pause()
        } else {
            detector.stop()
        }
    }

    private fun syncPandaOverlay(state: JarvisUiState) {
        val canDraw = Settings.canDrawOverlays(this)
        val shouldShowFullPanda = canDraw && (
            state.isBackgroundSession ||
                (state.isVoiceSessionActive && !state.isAppInForeground) ||
                (state.sessionState is VoiceSessionState.ExecutingTool && !state.isAppInForeground)
            )
        val shouldShowCompactOrb = canDraw && state.isFloatingOrbEnabled && !shouldShowFullPanda

        if (!shouldShowFullPanda && !shouldShowCompactOrb) {
            detachPandaOverlay()
            return
        }

        val compactIdle = !shouldShowFullPanda && shouldShowCompactOrb
        attachOrUpdatePandaOverlay(state, compactIdle)
    }

    private fun attachOrUpdatePandaOverlay(state: JarvisUiState, compactIdle: Boolean) {
        val wm = windowManager ?: return
        val density = resources.displayMetrics.density

        val modeChanged = !isOverlayAttached || lastCompactMode != compactIdle

        if (!isOverlayAttached) {
            val view = PandaOverlayView(this)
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
                if (compactIdle) {
                    gravity = Gravity.TOP or Gravity.END
                    x = (16 * density).toInt()
                    y = (88 * density).toInt()
                } else {
                    gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                    x = 0
                    y = (36 * density).toInt()
                }
            }

            setupDragAndTap(view, wm, params)
            runCatching {
                wm.addView(view, params)
                pandaView = view
                pandaLayoutParams = params
                isOverlayAttached = true
                lastCompactMode = compactIdle
                view.startAnimationLoop()
            }.onFailure {
                Log.w(TAG, "Failed to attach Panda overlay", it)
            }
        } else if (lastCompactMode != compactIdle) {
            val view = pandaView
            val params = pandaLayoutParams
            if (view != null && params != null) {
                if (compactIdle) {
                    params.gravity = Gravity.TOP or Gravity.END
                    params.x = (16 * density).toInt()
                    params.y = (88 * density).toInt()
                } else {
                    params.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                    params.x = 0
                    params.y = (36 * density).toInt()
                }
                lastCompactMode = compactIdle
                runCatching { wm.updateViewLayout(view, params) }
            }
        }

        val badgeLabel = when (val s = state.sessionState) {
            is VoiceSessionState.Connecting -> "WAKING UP"
            is VoiceSessionState.ExecutingTool -> s.toolLabel
            is VoiceSessionState.Speaking -> "SPEAKING"
            is VoiceSessionState.Thinking -> "THINKING"
            is VoiceSessionState.Error -> "OFFLINE"
            is VoiceSessionState.Listening -> if (state.isMuted) "MUTED" else "LISTENING"
            VoiceSessionState.Idle -> state.lastActionSummary ?: "JARVIS"
        }

        pandaView?.apply {
            visibility = View.VISIBLE
            updateState(
                state = state.sessionState,
                muted = state.isMuted,
                level = state.combinedAudioLevel,
                badgeLabel = badgeLabel,
                compactIdle = compactIdle
            )
            if (modeChanged) {
                requestLayout()
            }
        }
    }

    private fun setupDragAndTap(
        view: PandaOverlayView,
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

        view.setOnTouchListener { _, event ->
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
                    val horizontalSign = if ((params.gravity and Gravity.END) == Gravity.END) -1 else 1
                    params.x = initialX + dx * horizontalSign
                    params.y = initialY + dy
                    runCatching { wm.updateViewLayout(view, params) }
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

    private fun detachPandaOverlay() {
        if (!isOverlayAttached) return
        pandaView?.let { view ->
            view.stopAnimationLoop()
            runCatching { windowManager?.removeView(view) }
        }
        pandaView = null
        pandaLayoutParams = null
        isOverlayAttached = false
        lastCompactMode = null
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
            isActive && isMuted -> "J.A.R.V.I.S. active (mic muted). Tap Panda to resume."
            isActive -> "J.A.R.V.I.S. is listening & ready for commands."
            isWakeWordListening -> "Standby — say \"Jarvis\" or \"Hey Jarvis\" anytime."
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
        wakeDetector?.stop()
        wakeDetector = null
        stateObserverJob?.cancel()
        serviceScope.cancel()
        detachPandaOverlay()
        runtime.setWakeWordListening(false)
        runtime.setServiceRunning(false)
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP_SERVICE = "com.example.service.STOP_FLOATING_MIC"
        const val ACTION_TOGGLE_MUTE = "com.example.service.TOGGLE_FLOATING_MIC"
        const val ACTION_END_VOICE = "com.example.service.END_VOICE"
        const val ACTION_REFRESH = "com.example.service.REFRESH_SERVICE"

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
