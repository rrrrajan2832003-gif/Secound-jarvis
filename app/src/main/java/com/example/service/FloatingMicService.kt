package com.example.service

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
import android.os.IBinder
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.example.MainActivity
import com.example.R
import com.example.model.VoiceSessionState
import com.example.runtime.JarvisRuntime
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
    private var overlayContainer: FrameLayout? = null
    private var orbCircleView: FrameLayout? = null
    private var orbIconView: ImageView? = null
    private var stateObserverJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        runtime = JarvisRuntime.getInstance(applicationContext)
        createNotificationChannel()
        val notification = buildNotification(isActive = false, isMuted = false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        if (Settings.canDrawOverlays(this)) {
            attachFloatingOrb()
            runtime.setOverlayRunning(true)
        } else {
            Log.w(TAG, "Overlay permission missing; stopping FloatingMicService.")
            stopSelf()
            return
        }

        stateObserverJob = serviceScope.launch {
            runtime.uiState.collect { state ->
                updateOrbAppearance(state.sessionState, state.isMuted)
                val active = state.sessionState !is VoiceSessionState.Idle &&
                    state.sessionState !is VoiceSessionState.Error
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                nm?.notify(NOTIFICATION_ID, buildNotification(active, state.isMuted))
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_SERVICE -> {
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
        }
        return START_STICKY
    }

    private fun attachFloatingOrb() {
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        windowManager = wm

        val density = resources.displayMetrics.density
        val orbSizePx = (60 * density).toInt()
        val iconSizePx = (28 * density).toInt()

        val container = FrameLayout(this)
        val circle = FrameLayout(this).apply {
            background = createOrbDrawable(Color.parseColor("#0EA5E9"), Color.parseColor("#38BDF8"))
            elevation = 12 * density
        }
        val icon = ImageView(this).apply {
            setImageResource(android.R.drawable.ic_btn_speak_now)
            setColorFilter(Color.WHITE)
        }

        val iconParams = FrameLayout.LayoutParams(iconSizePx, iconSizePx, Gravity.CENTER)
        circle.addView(icon, iconParams)
        container.addView(circle, FrameLayout.LayoutParams(orbSizePx, orbSizePx))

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
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (16 * density).toInt()
            y = (220 * density).toInt()
        }

        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var downTimeMs = 0L
        var moved = false

        container.setOnTouchListener { _, event ->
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

        wm.addView(container, params)
        overlayContainer = container
        orbCircleView = circle
        orbIconView = icon
    }

    private fun updateOrbAppearance(sessionState: VoiceSessionState, isMuted: Boolean) {
        val circle = orbCircleView ?: return
        val (fillHex, strokeHex) = when {
            sessionState is VoiceSessionState.Error -> "#DC2626" to "#FCA5A5"
            sessionState is VoiceSessionState.Speaking -> "#14B8A6" to "#5EEAD4"
            sessionState is VoiceSessionState.ExecutingTool -> "#F59E0B" to "#FCD34D"
            sessionState is VoiceSessionState.Connecting ||
                sessionState is VoiceSessionState.Thinking -> "#6366F1" to "#A5B4FC"
            sessionState is VoiceSessionState.Listening && !isMuted -> "#0284C7" to "#38BDF8"
            sessionState is VoiceSessionState.Listening && isMuted -> "#475569" to "#94A3B8"
            else -> "#0F172A" to "#38BDF8"
        }
        circle.background = createOrbDrawable(Color.parseColor(fillHex), Color.parseColor(strokeHex))
    }

    private fun createOrbDrawable(fillColor: Int, strokeColor: Int): GradientDrawable {
        val density = resources.displayMetrics.density
        return GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(fillColor)
            setStroke((2.5f * density).toInt(), strokeColor)
        }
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

    private fun buildNotification(isActive: Boolean, isMuted: Boolean): Notification {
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
            !isActive -> getString(R.string.overlay_notification_body)
            isMuted -> "Jarvis connected (mic muted). Tap orb to resume."
            else -> "Jarvis is actively listening."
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
            .addAction(0, "Hide Orb", stopOverlayIntent)
            .build()
    }

    override fun onDestroy() {
        stateObserverJob?.cancel()
        serviceScope.cancel()
        overlayContainer?.let { view ->
            runCatching { windowManager?.removeView(view) }
        }
        overlayContainer = null
        runtime.setOverlayRunning(false)
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP_SERVICE = "com.example.service.STOP_FLOATING_MIC"
        const val ACTION_TOGGLE_MUTE = "com.example.service.TOGGLE_FLOATING_MIC"
        const val ACTION_END_VOICE = "com.example.service.END_VOICE"

        fun start(context: Context) {
            val intent = Intent(context, FloatingMicService::class.java)
            androidx.core.content.ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, FloatingMicService::class.java).apply {
                action = ACTION_STOP_SERVICE
            }
            context.startService(intent)
        }
    }
}
