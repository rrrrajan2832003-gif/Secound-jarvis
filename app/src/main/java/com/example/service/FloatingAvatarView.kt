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
 * Strictly fixed-size (68dp x 68dp) animated floating avatar view supporting 10 cute styles.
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
            AvatarStyle.SOAP_BUBBLE_PANDA -> drawSoapBubblePanda(canvas, cx, cy, headR, elapsedSec, eyeOpen, accent)
            AvatarStyle.KAWAII_WATER_BUBBLE -> drawKawaiiWaterBubble(canvas, cx, cy, headR, elapsedSec, eyeOpen, accent)
            AvatarStyle.GLOWING_JELLY_BUBBLE -> drawGlowingJellyBubble(canvas, cx, cy, headR, elapsedSec, eyeOpen, accent)
            AvatarStyle.BABY_PENGUIN_BUBBLE -> drawBabyPenguinBubble(canvas, cx, cy, headR, elapsedSec, eyeOpen, accent)
            AvatarStyle.ENERGY_ORB -> drawGlowingEnergyBubble(canvas, cx, cy, headR, elapsedSec, accent)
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

    private fun drawSoapBubblePanda(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        r: Float,
        t: Float,
        eyeOpen: Float,
        accent: Int
    ) {
        // Outer rainbow iridescent soap bubble
        val bubbleR = r * 1.12f
        fillPaint.shader = RadialGradient(
            cx - bubbleR * 0.25f,
            cy - bubbleR * 0.28f,
            bubbleR * 1.3f,
            intArrayOf(
                Color.argb(70, 255, 255, 255),
                Color.argb(95, 165, 243, 252),
                Color.argb(125, 244, 180, 255),
                Color.argb(165, 103, 232, 249)
            ),
            floatArrayOf(0.1f, 0.55f, 0.82f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, bubbleR, fillPaint)
        fillPaint.shader = null

        // Tiny panda bobbing gently inside the soap bubble
        val bobY = cy + sin(t * 3.2f) * 1.2f * density
        val miniR = r * 0.62f
        val earR = miniR * 0.36f
        fillPaint.color = Color.parseColor("#0D1524")
        canvas.drawCircle(cx - miniR * 0.7f, bobY - miniR * 0.68f, earR, fillPaint)
        canvas.drawCircle(cx + miniR * 0.7f, bobY - miniR * 0.68f, earR, fillPaint)

        fillPaint.color = Color.parseColor("#F8FAFC")
        canvas.drawCircle(cx, bobY, miniR, fillPaint)

        fillPaint.color = Color.argb(100, 255, 118, 168)
        canvas.drawCircle(cx - miniR * 0.54f, bobY + miniR * 0.22f, miniR * 0.14f, fillPaint)
        canvas.drawCircle(cx + miniR * 0.54f, bobY + miniR * 0.22f, miniR * 0.14f, fillPaint)

        fillPaint.color = Color.parseColor("#0C1626")
        val ex = miniR * 0.38f
        val ey = -miniR * 0.08f
        drawTiltedOval(canvas, cx - ex, bobY + ey, miniR * 0.25f, miniR * 0.31f, -14f)
        drawTiltedOval(canvas, cx + ex, bobY + ey, miniR * 0.25f, miniR * 0.31f, 14f)
        drawBlinkingEye(canvas, cx - ex, bobY + ey, miniR * 0.13f, eyeOpen, accent)
        drawBlinkingEye(canvas, cx + ex, bobY + ey, miniR * 0.13f, eyeOpen, accent)

        fillPaint.color = Color.parseColor("#0F172A")
        rectScratch.set(cx - miniR * 0.15f, bobY + miniR * 0.05f, cx + miniR * 0.15f, bobY + miniR * 0.22f)
        canvas.drawOval(rectScratch, fillPaint)
        drawAnimatedMouth(canvas, cx, bobY + miniR * 0.38f, miniR * 0.24f, t, Color.parseColor("#0F172A"))

        // Glossy soap bubble rim & specular shine
        fillPaint.color = Color.argb(190, 255, 255, 255)
        drawTiltedOval(canvas, cx - bubbleR * 0.42f, cy - bubbleR * 0.42f, bubbleR * 0.22f, bubbleR * 0.1f, -35f)
        canvas.drawCircle(cx + bubbleR * 0.52f, cy + bubbleR * 0.45f, bubbleR * 0.07f, fillPaint)
        strokePaint.color = accent
        strokePaint.strokeWidth = 1.4f * density
        canvas.drawCircle(cx, cy, bubbleR, strokePaint)
    }

    private fun drawKawaiiWaterBubble(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        r: Float,
        t: Float,
        eyeOpen: Float,
        accent: Int
    ) {
        val bounceY = cy + sin(t * 4f) * 0.8f * density
        fillPaint.shader = RadialGradient(
            cx - r * 0.25f,
            bounceY - r * 0.28f,
            r * 1.25f,
            intArrayOf(
                Color.argb(245, 232, 253, 255),
                Color.argb(230, 165, 243, 252),
                Color.argb(220, 56, 189, 248),
                Color.argb(235, 14, 165, 233)
            ),
            floatArrayOf(0.08f, 0.42f, 0.78f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, bounceY, r * 1.03f, fillPaint)
        fillPaint.shader = null

        // Rosy blush cheeks
        fillPaint.color = Color.argb(115, 255, 128, 171)
        canvas.drawCircle(cx - r * 0.5f, bounceY + r * 0.14f, r * 0.14f, fillPaint)
        canvas.drawCircle(cx + r * 0.5f, bounceY + r * 0.14f, r * 0.14f, fillPaint)

        // Sparkling kawaii eyes
        drawBlinkingEye(canvas, cx - r * 0.34f, bounceY - r * 0.06f, r * 0.14f, eyeOpen, Color.parseColor("#0EA5E9"))
        drawBlinkingEye(canvas, cx + r * 0.34f, bounceY - r * 0.06f, r * 0.14f, eyeOpen, Color.parseColor("#0EA5E9"))

        drawAnimatedMouth(canvas, cx, bounceY + r * 0.28f, r * 0.21f, t, Color.parseColor("#0F172A"))

        // Water gloss droplets
        fillPaint.color = Color.argb(185, 255, 255, 255)
        drawTiltedOval(canvas, cx - r * 0.38f, bounceY - r * 0.42f, r * 0.24f, r * 0.11f, -30f)
        canvas.drawCircle(cx - r * 0.16f, bounceY - r * 0.58f, r * 0.07f, fillPaint)

        strokePaint.color = accent
        strokePaint.strokeWidth = 1.5f * density
        canvas.drawCircle(cx, bounceY, r * 1.03f, strokePaint)
    }

    private fun drawGlowingJellyBubble(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        r: Float,
        t: Float,
        eyeOpen: Float,
        accent: Int
    ) {
        val squish = sin(t * 5.2f) * 0.055f + audioLevel * 0.05f
        val rx = r * (1.03f + squish)
        val ry = r * (1.01f - squish * 0.8f)

        fillPaint.shader = RadialGradient(
            cx - rx * 0.2f,
            cy - ry * 0.25f,
            r * 1.25f,
            intArrayOf(
                Color.argb(235, 224, 247, 250),
                Color.argb(215, 103, 232, 249),
                Color.argb(215, 244, 114, 182),
                Color.argb(225, 168, 85, 247)
            ),
            floatArrayOf(0.06f, 0.42f, 0.78f, 1f),
            Shader.TileMode.CLAMP
        )
        rectScratch.set(cx - rx, cy - ry, cx + rx, cy + ry)
        canvas.drawOval(rectScratch, fillPaint)
        fillPaint.shader = null

        // Blush & eyes
        fillPaint.color = Color.argb(120, 255, 105, 180)
        canvas.drawCircle(cx - rx * 0.48f, cy + ry * 0.14f, r * 0.13f, fillPaint)
        canvas.drawCircle(cx + rx * 0.48f, cy + ry * 0.14f, r * 0.13f, fillPaint)

        drawBlinkingEye(canvas, cx - rx * 0.33f, cy - ry * 0.08f, r * 0.14f, eyeOpen, Color.parseColor("#EC4899"))
        drawBlinkingEye(canvas, cx + rx * 0.33f, cy - ry * 0.08f, r * 0.14f, eyeOpen, Color.parseColor("#EC4899"))
        drawAnimatedMouth(canvas, cx, cy + ry * 0.28f, r * 0.2f, t, Color.parseColor("#1E1B4B"))

        // Jelly shine
        fillPaint.color = Color.argb(190, 255, 255, 255)
        drawTiltedOval(canvas, cx - rx * 0.35f, cy - ry * 0.38f, r * 0.24f, r * 0.1f, -26f)

        strokePaint.color = accent
        strokePaint.strokeWidth = 1.5f * density
        rectScratch.set(cx - rx, cy - ry, cx + rx, cy + ry)
        canvas.drawOval(rectScratch, strokePaint)
    }

    private fun drawBabyPenguinBubble(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        r: Float,
        t: Float,
        eyeOpen: Float,
        accent: Int
    ) {
        // Outer frosty snow bubble
        val bubbleR = r * 1.12f
        fillPaint.shader = RadialGradient(
            cx - bubbleR * 0.2f,
            cy - bubbleR * 0.2f,
            bubbleR * 1.25f,
            intArrayOf(
                Color.argb(90, 240, 249, 255),
                Color.argb(130, 186, 230, 253),
                Color.argb(175, 56, 189, 248)
            ),
            floatArrayOf(0.15f, 0.7f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, bubbleR, fillPaint)
        fillPaint.shader = null

        // Round baby penguin inside
        val penR = r * 0.7f
        val flap = sin(t * 7f) * 0.12f
        fillPaint.color = Color.parseColor("#1E293B")
        drawTiltedOval(canvas, cx - penR * 0.88f, cy + penR * 0.16f, penR * 0.22f, penR * 0.38f, 22f + flap * 35f)
        drawTiltedOval(canvas, cx + penR * 0.88f, cy + penR * 0.16f, penR * 0.22f, penR * 0.38f, -22f - flap * 35f)

        canvas.drawCircle(cx, cy, penR, fillPaint)

        // White penguin face mask & tummy
        fillPaint.color = Color.parseColor("#F8FAFC")
        canvas.drawCircle(cx - penR * 0.28f, cy - penR * 0.1f, penR * 0.36f, fillPaint)
        canvas.drawCircle(cx + penR * 0.28f, cy - penR * 0.1f, penR * 0.36f, fillPaint)
        rectScratch.set(cx - penR * 0.62f, cy - penR * 0.05f, cx + penR * 0.62f, cy + penR * 0.82f)
        canvas.drawOval(rectScratch, fillPaint)

        // Rosy cheeks
        fillPaint.color = Color.argb(105, 255, 118, 168)
        canvas.drawCircle(cx - penR * 0.45f, cy + penR * 0.14f, penR * 0.12f, fillPaint)
        canvas.drawCircle(cx + penR * 0.45f, cy + penR * 0.14f, penR * 0.12f, fillPaint)

        drawBlinkingEye(canvas, cx - penR * 0.32f, cy - penR * 0.08f, penR * 0.13f, eyeOpen, accent)
        drawBlinkingEye(canvas, cx + penR * 0.32f, cy - penR * 0.08f, penR * 0.13f, eyeOpen, accent)

        // Cute golden beak (opens slightly when speaking)
        val beakOpen = if (sessionState is VoiceSessionState.Speaking) {
            (0.08f + 0.14f * abs(sin(t * 14f)) * max(audioLevel, 0.5f)) * penR
        } else 0f
        fillPaint.color = Color.parseColor("#FBBF24")
        rectScratch.set(cx - penR * 0.18f, cy + penR * 0.05f, cx + penR * 0.18f, cy + penR * 0.24f + beakOpen)
        canvas.drawOval(rectScratch, fillPaint)

        // Frosty bubble shine & border
        fillPaint.color = Color.argb(170, 255, 255, 255)
        drawTiltedOval(canvas, cx - bubbleR * 0.4f, cy - bubbleR * 0.42f, bubbleR * 0.2f, bubbleR * 0.09f, -32f)
        strokePaint.color = accent
        strokePaint.strokeWidth = 1.4f * density
        canvas.drawCircle(cx, cy, bubbleR, strokePaint)
    }

    private fun drawGlowingEnergyBubble(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        r: Float,
        t: Float,
        accent: Int
    ) {
        // Soft glowing translucent water/plasma bubble
        fillPaint.shader = RadialGradient(
            cx - r * 0.22f,
            cy - r * 0.24f,
            r * 1.2f,
            intArrayOf(
                Color.argb(235, 224, 255, 255),
                Color.argb(200, 125, 211, 252),
                Color.argb(185, 56, 189, 248),
                Color.argb(210, 99, 102, 241)
            ),
            floatArrayOf(0.05f, 0.4f, 0.76f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, r, fillPaint)
        fillPaint.shader = null

        // Gentle plasma/water wave ribbons inside the bubble
        val waveSpeed = if (sessionState is VoiceSessionState.Speaking) 5.2f else 2.2f
        val waveAmp = r * (0.14f + max(audioLevel, 0.12f) * 0.22f)
        strokePaint.color = Color.argb(190, 224, 255, 250)
        strokePaint.strokeWidth = 1.6f * density

        for (layer in 0..1) {
            pathScratch.reset()
            val phase = t * waveSpeed + layer * 2.3f
            val steps = 20
            for (i in 0..steps) {
                val frac = (i.toFloat() / steps) * 2f - 1f
                val px = cx + frac * r * 0.76f
                val envelope = 1f - frac * frac
                val py = cy + (layer - 0.5f) * r * 0.22f + sin(frac * 4.2f + phase) * waveAmp * envelope
                if (i == 0) pathScratch.moveTo(px, py) else pathScratch.lineTo(px, py)
            }
            canvas.drawPath(pathScratch, strokePaint)
        }

        // Glossy top-left water bubble highlight
        fillPaint.color = Color.argb(175, 255, 255, 255)
        drawTiltedOval(canvas, cx - r * 0.36f, cy - r * 0.36f, r * 0.22f, r * 0.11f, -32f)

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
        // Bobbing cute antenna
        val bob = sin(t * 4.5f) * 1.2f * density
        strokePaint.color = Color.parseColor("#7DD3FC")
        strokePaint.strokeWidth = 1.8f * density
        canvas.drawLine(cx, cy - r * 0.88f, cx, cy - r * 1.2f + bob, strokePaint)
        fillPaint.color = accent
        canvas.drawCircle(cx, cy - r * 1.22f + bob, 2.7f * density, fillPaint)

        // Round pastel robot head
        rectScratch.set(cx - r, cy - r * 0.9f, cx + r, cy + r * 0.9f)
        fillPaint.color = Color.parseColor("#BAE6FD")
        canvas.drawRoundRect(rectScratch, r * 0.58f, r * 0.58f, fillPaint)
        strokePaint.color = accent
        strokePaint.strokeWidth = 1.5f * density
        canvas.drawRoundRect(rectScratch, r * 0.58f, r * 0.58f, strokePaint)

        // Dark glossy visor faceplate
        rectScratch.set(cx - r * 0.74f, cy - r * 0.44f, cx + r * 0.74f, cy + r * 0.42f)
        fillPaint.color = Color.parseColor("#0F172A")
        canvas.drawRoundRect(rectScratch, r * 0.3f, r * 0.3f, fillPaint)

        // Pastel rosy cheeks on visor
        fillPaint.color = Color.argb(110, 244, 114, 182)
        canvas.drawCircle(cx - r * 0.5f, cy + r * 0.14f, r * 0.1f, fillPaint)
        canvas.drawCircle(cx + r * 0.5f, cy + r * 0.14f, r * 0.1f, fillPaint)

        // Happy LED eyes
        val ex = r * 0.32f
        val ey = -r * 0.08f
        fillPaint.color = accent
        val eh = (r * 0.15f * eyeOpen).coerceAtLeast(1.2f * density)
        rectScratch.set(cx - ex - r * 0.12f, cy + ey - eh, cx - ex + r * 0.12f, cy + ey + eh)
        canvas.drawRoundRect(rectScratch, 3f * density, 3f * density, fillPaint)
        rectScratch.set(cx + ex - r * 0.12f, cy + ey - eh, cx + ex + r * 0.12f, cy + ey + eh)
        canvas.drawRoundRect(rectScratch, 3f * density, 3f * density, fillPaint)

        // Happy LED smile / animated voice bars
        val talking = sessionState is VoiceSessionState.Speaking || sessionState is VoiceSessionState.ExecutingTool
        strokePaint.color = accent
        strokePaint.strokeWidth = 1.6f * density
        if (talking) {
            val bars = 5
            val barSpacing = r * 0.15f
            val startX = cx - barSpacing * 2f
            for (i in 0 until bars) {
                val h = r * (0.05f + 0.13f * abs(sin(t * 13f + i * 0.9f)) * max(audioLevel, 0.5f))
                val bx = startX + i * barSpacing
                canvas.drawLine(bx, cy + r * 0.24f - h, bx, cy + r * 0.24f + h, strokePaint)
            }
        } else {
            pathScratch.reset()
            pathScratch.moveTo(cx - r * 0.18f, cy + r * 0.2f)
            pathScratch.quadTo(cx, cy + r * 0.34f, cx + r * 0.18f, cy + r * 0.2f)
            canvas.drawPath(pathScratch, strokePaint)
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
        // Pointed fluffy cat ears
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
        // Deep metallic housing
        fillPaint.color = Color.parseColor("#071324")
        canvas.drawCircle(cx, cy, r, fillPaint)

        // Outer tech ring
        strokePaint.color = Color.argb(175, Color.red(accent), Color.green(accent), Color.blue(accent))
        strokePaint.strokeWidth = 2f * density
        canvas.drawCircle(cx, cy, r * 0.96f, strokePaint)

        // Rotating 8 arc reactor coils
        val baseAngle = t * (if (sessionState is VoiceSessionState.Speaking) 90f else 35f)
        strokePaint.color = Color.parseColor("#38BDF8")
        strokePaint.strokeWidth = 2.6f * density
        rectScratch.set(cx - r * 0.72f, cy - r * 0.72f, cx + r * 0.72f, cy + r * 0.72f)
        for (i in 0 until 8) {
            val startDeg = baseAngle + i * 45f
            canvas.drawArc(rectScratch, startDeg, 24f, false, strokePaint)
        }

        // Counter-rotating inner segmented ring
        strokePaint.color = accent
        strokePaint.strokeWidth = 1.8f * density
        rectScratch.set(cx - r * 0.48f, cy - r * 0.48f, cx + r * 0.48f, cy + r * 0.48f)
        for (i in 0 until 4) {
            val startDeg = -baseAngle * 1.3f + i * 90f
            canvas.drawArc(rectScratch, startDeg, 52f, false, strokePaint)
        }

        // Glowing central reactor core
        val corePulse = r * (0.28f + audioLevel * 0.08f)
        fillPaint.shader = RadialGradient(
            cx,
            cy,
            corePulse * 1.35f,
            intArrayOf(
                Color.WHITE,
                accent,
                Color.argb(40, Color.red(accent), Color.green(accent), Color.blue(accent))
            ),
            floatArrayOf(0.25f, 0.7f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, corePulse * 1.35f, fillPaint)
        fillPaint.shader = null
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
        val earWiggle = sin(t * 5.8f) * 1.2f * density
        val foxOrange = Color.parseColor("#FF7A3D")
        val foxCream = Color.parseColor("#FFF5EB")

        // Pointed fox ears
        drawTriangleEar(
            canvas,
            cx - r * 0.74f, cy - r * 0.45f,
            cx - r * 0.92f + earWiggle, cy - r * 1.18f,
            cx - r * 0.24f, cy - r * 0.86f,
            foxOrange, foxCream
        )
        drawTriangleEar(
            canvas,
            cx + r * 0.74f, cy - r * 0.45f,
            cx + r * 0.92f - earWiggle, cy - r * 1.18f,
            cx + r * 0.24f, cy - r * 0.86f,
            foxOrange, foxCream
        )

        // Round orange head
        fillPaint.color = foxOrange
        canvas.drawCircle(cx, cy, r, fillPaint)

        // White cheek fur tufts
        fillPaint.color = foxCream
        drawTiltedOval(canvas, cx - r * 0.42f, cy + r * 0.34f, r * 0.48f, r * 0.34f, -18f)
        drawTiltedOval(canvas, cx + r * 0.42f, cy + r * 0.34f, r * 0.48f, r * 0.34f, 18f)
        canvas.drawCircle(cx, cy + r * 0.42f, r * 0.42f, fillPaint)

        // Subtle rim accent
        strokePaint.color = accent
        strokePaint.strokeWidth = 1.3f * density
        canvas.drawCircle(cx, cy, r, strokePaint)

        // Sparkling eyes & rosy cheeks
        drawBlinkingEye(canvas, cx - r * 0.36f, cy - r * 0.06f, r * 0.14f, eyeOpen, accent)
        drawBlinkingEye(canvas, cx + r * 0.36f, cy - r * 0.06f, r * 0.14f, eyeOpen, accent)

        fillPaint.color = Color.argb(90, 255, 105, 135)
        canvas.drawCircle(cx - r * 0.56f, cy + r * 0.2f, r * 0.12f, fillPaint)
        canvas.drawCircle(cx + r * 0.56f, cy + r * 0.2f, r * 0.12f, fillPaint)

        // Cute button nose & animated mouth
        fillPaint.color = Color.parseColor("#1E293B")
        canvas.drawCircle(cx, cy + r * 0.14f, r * 0.11f, fillPaint)
        drawAnimatedMouth(canvas, cx, cy + r * 0.38f, r * 0.22f, t, Color.parseColor("#1E293B"))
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
