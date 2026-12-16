package com.example.service

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import com.example.model.VoiceSessionState
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

class PandaOverlayView(context: Context) : View(context) {

    private var sessionState: VoiceSessionState = VoiceSessionState.Idle
    private var isMuted: Boolean = false
    private var audioLevel: Float = 0f
    private var statusText: String = "LISTENING"
    private var compactTriggerOnly: Boolean = false

    private var startTimeMs = SystemClock.uptimeMillis()
    private var isRunningAnim = false

    private val density = resources.displayMetrics.density

    private val auraPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val earPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#0D1524")
        style = Paint.Style.FILL
    }
    private val earInnerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#1B2D45")
        style = Paint.Style.FILL
    }
    private val headPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F5FAFF")
        style = Paint.Style.FILL
    }
    private val headBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#00E5FF")
        style = Paint.Style.STROKE
    }
    private val patchPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#0C1626")
        style = Paint.Style.FILL
    }
    private val eyeGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#00E5FF")
        style = Paint.Style.FILL
    }
    private val pupilPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#050B14")
        style = Paint.Style.FILL
    }
    private val sparklePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }
    private val cheekPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(95, 255, 118, 168)
        style = Paint.Style.FILL
    }
    private val nosePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#0F172A")
        style = Paint.Style.FILL
    }
    private val mouthStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#0F172A")
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val mouthFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#141E30")
        style = Paint.Style.FILL
    }
    private val tonguePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF6B9D")
        style = Paint.Style.FILL
    }
    private val pillBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(230, 5, 11, 20)
        style = Paint.Style.FILL
    }
    private val pillStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#00E5FF")
        style = Paint.Style.STROKE
    }
    private val pillTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E0F7FA")
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }

    private val mouthPath = Path()
    private val rectScratch = RectF()

    fun updateState(
        state: VoiceSessionState,
        muted: Boolean,
        level: Float,
        badgeLabel: String,
        compactIdle: Boolean
    ) {
        sessionState = state
        isMuted = muted
        audioLevel = level.coerceIn(0f, 1f)
        statusText = badgeLabel.take(18).uppercase()
        compactTriggerOnly = compactIdle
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
        val w = if (compactTriggerOnly) (72 * density).toInt() else (148 * density).toInt()
        val h = if (compactTriggerOnly) (72 * density).toInt() else (136 * density).toInt()
        setMeasuredDimension(w, h)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val elapsedSec = (SystemClock.uptimeMillis() - startTimeMs) / 1000f
        val auraAccent = when (sessionState) {
            is VoiceSessionState.Error -> Color.parseColor("#FF5252")
            is VoiceSessionState.ExecutingTool -> Color.parseColor("#FFB300")
            is VoiceSessionState.Speaking -> Color.parseColor("#00FFC8")
            is VoiceSessionState.Connecting,
            is VoiceSessionState.Thinking -> Color.parseColor("#2979FF")
            else -> Color.parseColor("#00E5FF")
        }

        if (compactTriggerOnly) {
            drawCompactPandaOrb(canvas, elapsedSec, auraAccent)
        } else {
            drawFullAnimatedPanda(canvas, elapsedSec, auraAccent)
        }

        if (isRunningAnim && visibility == VISIBLE) {
            postInvalidateOnAnimation()
        }
    }

    private fun drawCompactPandaOrb(canvas: Canvas, elapsedSec: Float, accent: Int) {
        val cx = width / 2f
        val cy = height / 2f
        val radius = 23f * density
        val pulse = 0.5f + 0.5f * sin(elapsedSec * 2.8f)

        auraPaint.shader = RadialGradient(
            cx,
            cy,
            radius * (1.42f + pulse * 0.14f),
            intArrayOf(
                Color.argb(145, Color.red(accent), Color.green(accent), Color.blue(accent)),
                Color.argb(0, Color.red(accent), Color.green(accent), Color.blue(accent))
            ),
            floatArrayOf(0.45f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, radius * 1.55f, auraPaint)
        auraPaint.shader = null

        drawPandaFace(
            canvas = canvas,
            cx = cx,
            cy = cy,
            headRadius = radius,
            elapsedSec = elapsedSec,
            accent = accent
        )
    }

    private fun drawFullAnimatedPanda(canvas: Canvas, elapsedSec: Float, accent: Int) {
        val cx = width / 2f
        val cy = 54f * density
        val headRadius = 32f * density
        val pulse = 0.5f + 0.5f * sin(elapsedSec * 3.4f)
        val reactiveBoost = when (sessionState) {
            is VoiceSessionState.Speaking -> max(audioLevel, 0.35f + 0.25f * abs(sin(elapsedSec * 7f)))
            is VoiceSessionState.Listening -> if (isMuted) 0.05f else max(audioLevel, 0.12f)
            is VoiceSessionState.ExecutingTool,
            is VoiceSessionState.Thinking,
            is VoiceSessionState.Connecting -> 0.45f
            else -> 0.1f
        }

        // Outer glowing cyan/blue aura
        val auraRadius = headRadius * (1.58f + reactiveBoost * 0.28f + pulse * 0.08f)
        auraPaint.shader = RadialGradient(
            cx,
            cy,
            auraRadius,
            intArrayOf(
                Color.argb(180, Color.red(accent), Color.green(accent), Color.blue(accent)),
                Color.argb(65, 41, 121, 255),
                Color.argb(0, 0, 229, 255)
            ),
            floatArrayOf(0.48f, 0.78f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, auraRadius, auraPaint)
        auraPaint.shader = null

        // Rotating HUD aura ring
        ringPaint.color = Color.argb(175, Color.red(accent), Color.green(accent), Color.blue(accent))
        ringPaint.strokeWidth = 2.2f * density
        val ringR = headRadius * (1.26f + reactiveBoost * 0.08f)
        rectScratch.set(cx - ringR, cy - ringR, cx + ringR, cy + ringR)
        val rotDeg = (elapsedSec * 90f) % 360f
        canvas.drawArc(rectScratch, rotDeg, 72f, false, ringPaint)
        canvas.drawArc(rectScratch, rotDeg + 120f, 72f, false, ringPaint)
        canvas.drawArc(rectScratch, rotDeg + 240f, 72f, false, ringPaint)

        drawPandaFace(
            canvas = canvas,
            cx = cx,
            cy = cy,
            headRadius = headRadius,
            elapsedSec = elapsedSec,
            accent = accent
        )

        // Status pill below panda
        val pillWidth = width - 12f * density
        val pillHeight = 22f * density
        val pillTop = cy + headRadius + 10f * density
        rectScratch.set(
            cx - pillWidth / 2f,
            pillTop,
            cx + pillWidth / 2f,
            pillTop + pillHeight
        )
        pillStrokePaint.color = accent
        pillStrokePaint.strokeWidth = 1.2f * density
        canvas.drawRoundRect(rectScratch, 11f * density, 11f * density, pillBgPaint)
        canvas.drawRoundRect(rectScratch, 11f * density, 11f * density, pillStrokePaint)

        pillTextPaint.textSize = 9.5f * density
        val textBaseline = pillTop + pillHeight / 2f - (pillTextPaint.descent() + pillTextPaint.ascent()) / 2f
        canvas.drawText(statusText, cx, textBaseline, pillTextPaint)
    }

    private fun drawPandaFace(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        headRadius: Float,
        elapsedSec: Float,
        accent: Int
    ) {
        val earWiggle = if (sessionState is VoiceSessionState.Speaking || sessionState is VoiceSessionState.ExecutingTool) {
            sin(elapsedSec * 9f) * (1.2f * density)
        } else 0f

        val earRadius = headRadius * 0.36f
        val leftEarX = cx - headRadius * 0.72f
        val rightEarX = cx + headRadius * 0.72f
        val earY = cy - headRadius * 0.72f + earWiggle

        // Ears
        canvas.drawCircle(leftEarX, earY, earRadius, earPaint)
        canvas.drawCircle(rightEarX, earY, earRadius, earPaint)
        canvas.drawCircle(leftEarX, earY, earRadius * 0.48f, earInnerPaint)
        canvas.drawCircle(rightEarX, earY, earRadius * 0.48f, earInnerPaint)

        // Head circle + glowing cyan rim
        canvas.drawCircle(cx, cy, headRadius, headPaint)
        headBorderPaint.color = Color.argb(190, Color.red(accent), Color.green(accent), Color.blue(accent))
        headBorderPaint.strokeWidth = 1.6f * density
        canvas.drawCircle(cx, cy, headRadius, headBorderPaint)

        // Cute cheeks
        val cheekR = headRadius * 0.16f
        canvas.drawCircle(cx - headRadius * 0.56f, cy + headRadius * 0.22f, cheekR, cheekPaint)
        canvas.drawCircle(cx + headRadius * 0.56f, cy + headRadius * 0.22f, cheekR, cheekPaint)

        // Eye patches (tilted slightly inward)
        val patchW = headRadius * 0.36f
        val patchH = headRadius * 0.44f
        val eyeOffsetX = headRadius * 0.38f
        val eyeOffsetY = -headRadius * 0.08f

        canvas.save()
        canvas.rotate(-14f, cx - eyeOffsetX, cy + eyeOffsetY)
        rectScratch.set(
            cx - eyeOffsetX - patchW * 0.72f,
            cy + eyeOffsetY - patchH * 0.75f,
            cx - eyeOffsetX + patchW * 0.72f,
            cy + eyeOffsetY + patchH * 0.75f
        )
        canvas.drawOval(rectScratch, patchPaint)
        canvas.restore()

        canvas.save()
        canvas.rotate(14f, cx + eyeOffsetX, cy + eyeOffsetY)
        rectScratch.set(
            cx + eyeOffsetX - patchW * 0.72f,
            cy + eyeOffsetY - patchH * 0.75f,
            cx + eyeOffsetX + patchW * 0.72f,
            cy + eyeOffsetY + patchH * 0.75f
        )
        canvas.drawOval(rectScratch, patchPaint)
        canvas.restore()

        // Blinking eye calculation (blinks smoothly every 2.8 seconds)
        val blinkCycle = elapsedSec % 2.8f
        val eyeOpenScale = when {
            isMuted -> 0.22f
            blinkCycle in 2.52f..2.64f -> 1f - ((blinkCycle - 2.52f) / 0.12f) * 0.9f
            blinkCycle in 2.64f..2.76f -> 0.1f + ((blinkCycle - 2.64f) / 0.12f) * 0.9f
            else -> 1f
        }.coerceIn(0.08f, 1f)

        val eyeR = headRadius * 0.135f
        drawAnimatedEye(canvas, cx - eyeOffsetX, cy + eyeOffsetY, eyeR, eyeOpenScale, accent)
        drawAnimatedEye(canvas, cx + eyeOffsetX, cy + eyeOffsetY, eyeR, eyeOpenScale, accent)

        // Cute nose
        val noseW = headRadius * 0.18f
        val noseH = headRadius * 0.11f
        rectScratch.set(
            cx - noseW,
            cy + headRadius * 0.12f - noseH,
            cx + noseW,
            cy + headRadius * 0.12f + noseH
        )
        canvas.drawOval(rectScratch, nosePaint)

        // Animated mouth (talking when speaking, happy open grin when executing/thinking, cute smile when listening)
        val mouthCy = cy + headRadius * 0.36f
        val mouthHalfW = headRadius * 0.23f
        mouthStrokePaint.strokeWidth = (headRadius * 0.065f).coerceAtLeast(1.4f * density)

        when (sessionState) {
            is VoiceSessionState.Speaking -> {
                val talkFactor = (0.35f + 0.65f * abs(sin(elapsedSec * 14f)) * max(audioLevel, 0.45f))
                    .coerceIn(0.22f, 1f)
                val openH = headRadius * 0.22f * talkFactor
                rectScratch.set(cx - mouthHalfW * 0.92f, mouthCy - openH * 0.2f, cx + mouthHalfW * 0.92f, mouthCy + openH)
                canvas.drawArc(rectScratch, 0f, 180f, true, mouthFillPaint)
                if (openH > 3f * density) {
                    rectScratch.set(cx - mouthHalfW * 0.48f, mouthCy + openH * 0.35f, cx + mouthHalfW * 0.48f, mouthCy + openH * 0.92f)
                    canvas.drawOval(rectScratch, tonguePaint)
                }
            }
            is VoiceSessionState.ExecutingTool,
            is VoiceSessionState.Thinking -> {
                val bounce = 0.8f + 0.2f * sin(elapsedSec * 8f)
                val openH = headRadius * 0.18f * bounce
                rectScratch.set(cx - mouthHalfW, mouthCy - openH * 0.15f, cx + mouthHalfW, mouthCy + openH)
                canvas.drawArc(rectScratch, 0f, 180f, true, mouthFillPaint)
                rectScratch.set(cx - mouthHalfW * 0.45f, mouthCy + openH * 0.35f, cx + mouthHalfW * 0.45f, mouthCy + openH * 0.88f)
                canvas.drawOval(rectScratch, tonguePaint)
            }
            else -> {
                // Cute ':3' / smiling curve
                mouthPath.reset()
                mouthPath.moveTo(cx - mouthHalfW, mouthCy)
                mouthPath.quadTo(cx - mouthHalfW * 0.45f, mouthCy + headRadius * 0.13f, cx, mouthCy + headRadius * 0.02f)
                mouthPath.quadTo(cx + mouthHalfW * 0.45f, mouthCy + headRadius * 0.13f, cx + mouthHalfW, mouthCy)
                canvas.drawPath(mouthPath, mouthStrokePaint)
            }
        }
    }

    private fun drawAnimatedEye(
        canvas: Canvas,
        ex: Float,
        ey: Float,
        radius: Float,
        openScale: Float,
        accent: Int
    ) {
        val h = radius * openScale
        eyeGlowPaint.color = accent
        rectScratch.set(ex - radius, ey - h, ex + radius, ey + h)
        canvas.drawOval(rectScratch, eyeGlowPaint)

        if (openScale > 0.3f) {
            val pupilR = radius * 0.65f
            rectScratch.set(ex - pupilR, ey - pupilR * openScale, ex + pupilR, ey + pupilR * openScale)
            canvas.drawOval(rectScratch, pupilPaint)

            // Cute anime-style sparkle highlight
            val sparkleR = radius * 0.28f
            canvas.drawCircle(ex - radius * 0.26f, ey - h * 0.28f, sparkleR, sparklePaint)
        }
    }
}
