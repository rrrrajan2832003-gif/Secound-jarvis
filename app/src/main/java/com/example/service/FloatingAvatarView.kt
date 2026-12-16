package com.example.service

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import com.example.model.AvatarStyle
import com.example.model.VoiceSessionState
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * Strictly fixed-size (68dp x 68dp) animated floating avatar view supporting 6 cute styles.
 * Never scales or zooms between active and inactive states.
 */
class FloatingAvatarView(context: Context) : View(context) {

    private var avatarStyle: AvatarStyle = AvatarStyle.PANDA
    private var sessionState: VoiceSessionState = VoiceSessionState.Idle
    private var isMuted: Boolean = false
    private var audioLevel: Float = 0f

    private var startTimeMs = SystemClock.uptimeMillis()
    private var isRunningAnim = false
    private val density = resources.displayMetrics.density

    private val auraPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val sparklePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }
    private val pathScratch = Path()
    private val rectScratch = RectF()

    fun updateState(
        style: AvatarStyle,
        state: VoiceSessionState,
        muted: Boolean,
        level: Float
    ) {
        avatarStyle = style
        sessionState = state
        isMuted = muted
        audioLevel = level.coerceIn(0f, 1f)
        if (visibility == VISIBLE) {
            invalidate()
        }
    }

    fun startAnimationLoop() {
        if (!isRunningAnim) {
            isRunningAnim = true
            startTimeMs = SystemClock.uptimeMillis()
            postInvalidateOnAnimation()
        }
    }

    fun stopAnimationLoop() {
        isRunningAnim = false
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val fixedPx = (68f * density).toInt()
        setMeasuredDimension(fixedPx, fixedPx)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val elapsedSec = (SystemClock.uptimeMillis() - startTimeMs) / 1000f
        val accent = when (sessionState) {
            is VoiceSessionState.Error -> Color.parseColor("#FF5252")
            is VoiceSessionState.ExecutingTool -> Color.parseColor("#FFB300")
            is VoiceSessionState.Speaking -> Color.parseColor("#00FFC8")
            is VoiceSessionState.Connecting,
            is VoiceSessionState.Thinking -> Color.parseColor("#2979FF")
            else -> Color.parseColor("#00E5FF")
        }

        val cx = width / 2f
        val cy = height / 2f
        val auraRadius = width * 0.49f

        // Constant-bound glowing aura (never changes view bounds)
        val auraAlpha = (120 + (audioLevel * 100).toInt()).coerceIn(100, 225)
        auraPaint.shader = RadialGradient(
            cx,
            cy,
            auraRadius,
            intArrayOf(
                Color.argb(auraAlpha, Color.red(accent), Color.green(accent), Color.blue(accent)),
                Color.argb(45, 41, 121, 255),
                Color.argb(0, 0, 229, 255)
            ),
            floatArrayOf(0.45f, 0.78f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, auraRadius, auraPaint)
        auraPaint.shader = null

        val headR = 22f * density
        val blinkCycle = elapsedSec % 2.8f
        val eyeOpen = when {
            isMuted -> 0.2f
            blinkCycle in 2.52f..2.64f -> 1f - ((blinkCycle - 2.52f) / 0.12f) * 0.9f
            blinkCycle in 2.64f..2.76f -> 0.1f + ((blinkCycle - 2.64f) / 0.12f) * 0.9f
            else -> 1f
        }.coerceIn(0.08f, 1f)

        when (avatarStyle) {
            AvatarStyle.PANDA -> drawCutePanda(canvas, cx, cy, headR, elapsedSec, eyeOpen, accent)
            AvatarStyle.ENERGY_ORB -> drawGlowingBall(canvas, cx, cy, headR, elapsedSec, accent)
            AvatarStyle.KAWAII_ROBOT -> drawKawaiiRobot(canvas, cx, cy, headR, elapsedSec, eyeOpen, accent)
            AvatarStyle.WHITE_CAT -> drawWhiteCat(canvas, cx, cy, headR, elapsedSec, eyeOpen, accent)
            AvatarStyle.CYBER_ARC -> drawCyberArcCore(canvas, cx, cy, headR, elapsedSec, accent)
            AvatarStyle.CUTE_FOX -> drawCuteFox(canvas, cx, cy, headR, elapsedSec, eyeOpen, accent)
        }

        if (isRunningAnim && visibility == VISIBLE) {
            postInvalidateOnAnimation()
        }
    }

    private fun drawCutePanda(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        r: Float,
        t: Float,
        eyeOpen: Float,
        accent: Int
    ) {
        val wiggle = if (sessionState is VoiceSessionState.Speaking || sessionState is VoiceSessionState.ExecutingTool) {
            sin(t * 9f) * 0.9f * density
        } else 0f
        val earR = r * 0.35f

        fillPaint.color = Color.parseColor("#0D1524")
        canvas.drawCircle(cx - r * 0.72f, cy - r * 0.72f + wiggle, earR, fillPaint)
        canvas.drawCircle(cx + r * 0.72f, cy - r * 0.72f + wiggle, earR, fillPaint)

        fillPaint.color = Color.parseColor("#F5FAFF")
        canvas.drawCircle(cx, cy, r, fillPaint)
        strokePaint.color = accent
        strokePaint.strokeWidth = 1.4f * density
        canvas.drawCircle(cx, cy, r, strokePaint)

        // Cheeks
        fillPaint.color = Color.argb(95, 255, 118, 168)
        canvas.drawCircle(cx - r * 0.56f, cy + r * 0.22f, r * 0.15f, fillPaint)
        canvas.drawCircle(cx + r * 0.56f, cy + r * 0.22f, r * 0.15f, fillPaint)

        // Eye patches
        fillPaint.color = Color.parseColor("#0C1626")
        val ex = r * 0.38f
        val ey = -r * 0.08f
        drawTiltedOval(canvas, cx - ex, cy + ey, r * 0.26f, r * 0.32f, -14f)
        drawTiltedOval(canvas, cx + ex, cy + ey, r * 0.26f, r * 0.32f, 14f)

        drawBlinkingEye(canvas, cx - ex, cy + ey, r * 0.13f, eyeOpen, accent)
        drawBlinkingEye(canvas, cx + ex, cy + ey, r * 0.13f, eyeOpen, accent)

        // Nose & mouth
        fillPaint.color = Color.parseColor("#0F172A")
        rectScratch.set(cx - r * 0.16f, cy + r * 0.03f, cx + r * 0.16f, cy + r * 0.21f)
        canvas.drawOval(rectScratch, fillPaint)
        drawAnimatedMouth(canvas, cx, cy + r * 0.36f, r * 0.24f, t, Color.parseColor("#0F172A"))
    }

    private fun drawGlowingBall(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        r: Float,
        t: Float,
        accent: Int
    ) {
        // Core sphere gradient
        fillPaint.shader = RadialGradient(
            cx - r * 0.25f,
            cy - r * 0.25f,
            r * 1.15f,
            intArrayOf(
                Color.WHITE,
                accent,
                Color.parseColor("#1D4ED8"),
                Color.parseColor("#050B14")
            ),
            floatArrayOf(0.05f, 0.42f, 0.78f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, r, fillPaint)
        fillPaint.shader = null

        // Swirling plasma waves inside orb
        val waveSpeed = if (sessionState is VoiceSessionState.Speaking) 6.5f else 2.6f
        val waveAmp = r * (0.18f + max(audioLevel, 0.15f) * 0.25f)
        strokePaint.color = Color.argb(215, 224, 247, 250)
        strokePaint.strokeWidth = 1.8f * density

        for (layer in 0..1) {
            pathScratch.reset()
            val phase = t * waveSpeed + layer * 2.1f
            val steps = 20
            for (i in 0..steps) {
                val frac = (i.toFloat() / steps) * 2f - 1f
                val px = cx + frac * r * 0.78f
                val envelope = 1f - frac * frac
                val py = cy + sin(frac * 4.5f + phase) * waveAmp * envelope
                if (i == 0) pathScratch.moveTo(px, py) else pathScratch.lineTo(px, py)
            }
            canvas.drawPath(pathScratch, strokePaint)
        }

        strokePaint.color = accent
        strokePaint.strokeWidth = 1.5f * density
        canvas.drawCircle(cx, cy, r, strokePaint)
    }

    private fun drawKawaiiRobot(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        r: Float,
        t: Float,
        eyeOpen: Float,
        accent: Int
    ) {
        // Bobbing antenna
        val bob = sin(t * 5f) * 1.4f * density
        strokePaint.color = accent
        strokePaint.strokeWidth = 1.8f * density
        canvas.drawLine(cx, cy - r * 0.92f, cx, cy - r * 1.24f + bob, strokePaint)
        fillPaint.color = accent
        canvas.drawCircle(cx, cy - r * 1.26f + bob, 2.8f * density, fillPaint)

        // Metallic head shell
        rectScratch.set(cx - r, cy - r * 0.9f, cx + r, cy + r * 0.9f)
        fillPaint.color = Color.parseColor("#13253F")
        canvas.drawRoundRect(rectScratch, r * 0.52f, r * 0.52f, fillPaint)
        strokePaint.color = accent
        strokePaint.strokeWidth = 1.5f * density
        canvas.drawRoundRect(rectScratch, r * 0.52f, r * 0.52f, strokePaint)

        // Visor faceplate
        rectScratch.set(cx - r * 0.76f, cy - r * 0.45f, cx + r * 0.76f, cy + r * 0.42f)
        fillPaint.color = Color.parseColor("#050B14")
        canvas.drawRoundRect(rectScratch, r * 0.28f, r * 0.28f, fillPaint)

        // LED eyes
        val ex = r * 0.34f
        val ey = -r * 0.08f
        fillPaint.color = accent
        val eh = (r * 0.16f * eyeOpen).coerceAtLeast(1.2f * density)
        rectScratch.set(cx - ex - r * 0.14f, cy + ey - eh, cx - ex + r * 0.14f, cy + ey + eh)
        canvas.drawRoundRect(rectScratch, 3f * density, 3f * density, fillPaint)
        rectScratch.set(cx + ex - r * 0.14f, cy + ey - eh, cx + ex + r * 0.14f, cy + ey + eh)
        canvas.drawRoundRect(rectScratch, 3f * density, 3f * density, fillPaint)

        // Digital LED mouth bars
        val bars = 5
        val barSpacing = r * 0.16f
        val startX = cx - barSpacing * 2f
        val talking = sessionState is VoiceSessionState.Speaking || sessionState is VoiceSessionState.ExecutingTool
        for (i in 0 until bars) {
            val h = if (talking) {
                r * (0.06f + 0.14f * abs(sin(t * 13f + i * 0.9f)) * max(audioLevel, 0.5f))
            } else {
                r * 0.05f
            }
            val bx = startX + i * barSpacing
            canvas.drawLine(bx, cy + r * 0.25f - h, bx, cy + r * 0.25f + h, strokePaint)
        }
    }

    private fun drawWhiteCat(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        r: Float,
        t: Float,
        eyeOpen: Float,
        accent: Int
    ) {
        val twitch = sin(t * 6.5f) * 1.1f * density
        // Pointed cat ears
        drawTriangleEar(canvas, cx - r * 0.65f, cy - r * 0.55f, cx - r * 0.85f + twitch, cy - r * 1.18f, cx - r * 0.22f, cy - r * 0.88f, Color.parseColor("#F8FAFC"), Color.parseColor("#FF80AB"))
        drawTriangleEar(canvas, cx + r * 0.65f, cy - r * 0.55f, cx + r * 0.85f - twitch, cy - r * 1.18f, cx + r * 0.22f, cy - r * 0.88f, Color.parseColor("#F8FAFC"), Color.parseColor("#FF80AB"))

        // Round kitty head
        fillPaint.color = Color.parseColor("#F8FAFC")
        canvas.drawCircle(cx, cy, r, fillPaint)
        strokePaint.color = accent
        strokePaint.strokeWidth = 1.4f * density
        canvas.drawCircle(cx, cy, r, strokePaint)

        // Eyes
        drawBlinkingEye(canvas, cx - r * 0.36f, cy - r * 0.06f, r * 0.14f, eyeOpen, accent)
        drawBlinkingEye(canvas, cx + r * 0.36f, cy - r * 0.06f, r * 0.14f, eyeOpen, accent)

        // Whiskers
        strokePaint.color = Color.parseColor("#64748B")
        strokePaint.strokeWidth = 1.1f * density
        canvas.drawLine(cx - r * 0.55f, cy + r * 0.12f, cx - r * 0.98f, cy + r * 0.04f, strokePaint)
        canvas.drawLine(cx - r * 0.55f, cy + r * 0.24f, cx - r * 0.98f, cy + r * 0.28f, strokePaint)
        canvas.drawLine(cx + r * 0.55f, cy + r * 0.12f, cx + r * 0.98f, cy + r * 0.04f, strokePaint)
        canvas.drawLine(cx + r * 0.55f, cy + r * 0.24f, cx + r * 0.98f, cy + r * 0.28f, strokePaint)

        // Pink nose & mouth
        fillPaint.color = Color.parseColor("#FF6B9D")
        canvas.drawCircle(cx, cy + r * 0.13f, r * 0.09f, fillPaint)
        drawAnimatedMouth(canvas, cx, cy + r * 0.36f, r * 0.22f, t, Color.parseColor("#1E293B"))
    }

    private fun drawCyberArcCore(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        r: Float,
        t: Float,
        accent: Int
    ) {
        fillPaint.color = Color.parseColor("#071424")
        canvas.drawCircle(cx, cy, r, fillPaint)

        val deg = (t * 85f) % 360f
        strokePaint.color = accent
        strokePaint.strokeWidth = 2.4f * density
        rectScratch.set(cx - r * 0.88f, cy - r * 0.88f, cx + r * 0.88f, cy + r * 0.88f)
        for (i in 0 until 4) {
            canvas.drawArc(rectScratch, deg + i * 90f, 58f, false, strokePaint)
        }

        strokePaint.color = Color.parseColor("#2979FF")
        strokePaint.strokeWidth = 1.8f * density
        rectScratch.set(cx - r * 0.58f, cy - r * 0.58f, cx + r * 0.58f, cy + r * 0.58f)
        for (i in 0 until 3) {
            canvas.drawArc(rectScratch, -deg * 1.3f + i * 120f, 75f, false, strokePaint)
        }

        val corePulse = r * (0.28f + 0.1f * max(audioLevel, abs(sin(t * 5f)) * 0.4f))
        fillPaint.color = accent
        canvas.drawCircle(cx, cy, corePulse, fillPaint)
        fillPaint.color = Color.WHITE
        canvas.drawCircle(cx, cy, corePulse * 0.55f, fillPaint)
    }

    private fun drawCuteFox(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        r: Float,
        t: Float,
        eyeOpen: Float,
        accent: Int
    ) {
        val wiggle = sin(t * 7f) * 1.2f * density
        val foxOrange = Color.parseColor("#FB923C")
        val earDark = Color.parseColor("#431407")

        drawTriangleEar(canvas, cx - r * 0.68f, cy - r * 0.5f, cx - r * 0.92f + wiggle, cy - r * 1.2f, cx - r * 0.2f, cy - r * 0.85f, foxOrange, earDark)
        drawTriangleEar(canvas, cx + r * 0.68f, cy - r * 0.5f, cx + r * 0.92f - wiggle, cy - r * 1.2f, cx + r * 0.2f, cy - r * 0.85f, foxOrange, earDark)

        // Orange fox head
        fillPaint.color = foxOrange
        canvas.drawCircle(cx, cy, r, fillPaint)

        // White cheek muzzle patch
        fillPaint.color = Color.parseColor("#FFF7ED")
        rectScratch.set(cx - r * 0.82f, cy + r * 0.04f, cx + r * 0.82f, cy + r * 0.96f)
        canvas.drawOval(rectScratch, fillPaint)

        strokePaint.color = accent
        strokePaint.strokeWidth = 1.4f * density
        canvas.drawCircle(cx, cy, r, strokePaint)

        drawBlinkingEye(canvas, cx - r * 0.36f, cy - r * 0.08f, r * 0.13f, eyeOpen, accent)
        drawBlinkingEye(canvas, cx + r * 0.36f, cy - r * 0.08f, r * 0.13f, eyeOpen, accent)

        fillPaint.color = Color.parseColor("#1C1917")
        canvas.drawCircle(cx, cy + r * 0.14f, r * 0.1f, fillPaint)
        drawAnimatedMouth(canvas, cx, cy + r * 0.38f, r * 0.22f, t, Color.parseColor("#1C1917"))
    }

    private fun drawTriangleEar(
        canvas: Canvas,
        x1: Float,
        y1: Float,
        tipX: Float,
        tipY: Float,
        x2: Float,
        y2: Float,
        outerColor: Int,
        innerColor: Int
    ) {
        pathScratch.reset()
        pathScratch.moveTo(x1, y1)
        pathScratch.lineTo(tipX, tipY)
        pathScratch.lineTo(x2, y2)
        pathScratch.close()
        fillPaint.color = outerColor
        canvas.drawPath(pathScratch, fillPaint)

        pathScratch.reset()
        val cx = (x1 + tipX + x2) / 3f
        val cy = (y1 + tipY + y2) / 3f
        pathScratch.moveTo((x1 + cx) / 2f, (y1 + cy) / 2f)
        pathScratch.lineTo((tipX + cx) / 2f, (tipY + cy) / 2f)
        pathScratch.lineTo((x2 + cx) / 2f, (y2 + cy) / 2f)
        pathScratch.close()
        fillPaint.color = innerColor
        canvas.drawPath(pathScratch, fillPaint)
    }

    private fun drawTiltedOval(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        rx: Float,
        ry: Float,
        angleDeg: Float
    ) {
        canvas.save()
        canvas.rotate(angleDeg, cx, cy)
        rectScratch.set(cx - rx, cy - ry, cx + rx, cy + ry)
        canvas.drawOval(rectScratch, fillPaint)
        canvas.restore()
    }

    private fun drawBlinkingEye(
        canvas: Canvas,
        ex: Float,
        ey: Float,
        r: Float,
        eyeOpen: Float,
        accent: Int
    ) {
        val h = r * eyeOpen
        fillPaint.color = accent
        rectScratch.set(ex - r, ey - h, ex + r, ey + h)
        canvas.drawOval(rectScratch, fillPaint)

        if (eyeOpen > 0.3f) {
            fillPaint.color = Color.parseColor("#050B14")
            val pr = r * 0.65f
            rectScratch.set(ex - pr, ey - pr * eyeOpen, ex + pr, ey + pr * eyeOpen)
            canvas.drawOval(rectScratch, fillPaint)
            canvas.drawCircle(ex - r * 0.24f, ey - h * 0.25f, r * 0.27f, sparklePaint)
        }
    }

    private fun drawAnimatedMouth(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        halfW: Float,
        t: Float,
        strokeColor: Int
    ) {
        when (sessionState) {
            is VoiceSessionState.Speaking -> {
                val talk = (0.35f + 0.65f * abs(sin(t * 14f)) * max(audioLevel, 0.45f)).coerceIn(0.25f, 1f)
                val openH = halfW * 0.9f * talk
                fillPaint.color = Color.parseColor("#141E30")
                rectScratch.set(cx - halfW * 0.9f, cy - openH * 0.2f, cx + halfW * 0.9f, cy + openH)
                canvas.drawArc(rectScratch, 0f, 180f, true, fillPaint)
                fillPaint.color = Color.parseColor("#FF6B9D")
                rectScratch.set(cx - halfW * 0.45f, cy + openH * 0.35f, cx + halfW * 0.45f, cy + openH * 0.9f)
                canvas.drawOval(rectScratch, fillPaint)
            }
            is VoiceSessionState.ExecutingTool,
            is VoiceSessionState.Thinking -> {
                val openH = halfW * 0.75f
                fillPaint.color = Color.parseColor("#141E30")
                rectScratch.set(cx - halfW, cy - openH * 0.15f, cx + halfW, cy + openH)
                canvas.drawArc(rectScratch, 0f, 180f, true, fillPaint)
            }
            else -> {
                strokePaint.color = strokeColor
                strokePaint.strokeWidth = 1.5f * density
                pathScratch.reset()
                pathScratch.moveTo(cx - halfW, cy)
                pathScratch.quadTo(cx - halfW * 0.45f, cy + halfW * 0.52f, cx, cy + halfW * 0.08f)
                pathScratch.quadTo(cx + halfW * 0.45f, cy + halfW * 0.52f, cx + halfW, cy)
                canvas.drawPath(pathScratch, strokePaint)
            }
        }
    }
}
