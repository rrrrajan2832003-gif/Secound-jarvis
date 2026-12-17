package com.example.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.BatteryStd
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.ClosedCaption
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Hearing
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.model.VoiceSessionState
import com.example.runtime.JarvisUiState
import com.example.ui.theme.HudAmber
import com.example.ui.theme.HudCyan
import com.example.ui.theme.HudDeepNavy
import com.example.ui.theme.HudElectricBlue
import com.example.ui.theme.HudError
import com.example.ui.theme.HudMintTeal
import com.example.ui.theme.HudPanelNavy
import com.example.ui.theme.HudVoidBlack
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun ArcReactorEmblem(
    isActive: Boolean,
    modifier: Modifier = Modifier,
    size: Dp = 42.dp
) {
    val transition = rememberInfiniteTransition(label = "emblem_spin")
    val angle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 8000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "emblem_angle"
    )
    val glowColor = if (isActive) HudMintTeal else HudCyan

    Box(modifier = modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val c = Offset(this.size.width / 2f, this.size.height / 2f)
            val r = this.size.minDimension / 2f
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(glowColor.copy(alpha = 0.35f), Color.Transparent),
                    center = c,
                    radius = r
                ),
                radius = r,
                center = c
            )
            drawCircle(
                color = glowColor.copy(alpha = 0.7f),
                radius = r * 0.78f,
                center = c,
                style = Stroke(width = 1.6.dp.toPx())
            )
            val arcRect = Size(r * 1.18f, r * 1.18f)
            val topLeft = Offset(c.x - arcRect.width / 2f, c.y - arcRect.height / 2f)
            for (i in 0 until 3) {
                drawArc(
                    color = HudElectricBlue,
                    startAngle = angle + i * 120f,
                    sweepAngle = 72f,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcRect,
                    style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round)
                )
            }
            drawCircle(
                color = glowColor,
                radius = r * 0.24f,
                center = c
            )
        }
    }
}

@Composable
fun JarvisCircularHudRing(
    uiState: JarvisUiState,
    onRingClick: () -> Unit,
    modifier: Modifier = Modifier,
    ringSize: Dp = 224.dp
) {
    val transition = rememberInfiniteTransition(label = "hud_ring")
    val outerAngle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 16000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "outer_angle"
    )
    val innerAngle by transition.animateFloat(
        initialValue = 360f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 10000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "inner_angle"
    )
    val pulse by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1400, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "hud_pulse"
    )

    val smoothLevel by animateFloatAsState(
        targetValue = uiState.combinedAudioLevel,
        animationSpec = spring(stiffness = 420f),
        label = "smooth_audio_level"
    )

    val ringColor = when (uiState.sessionState) {
        is VoiceSessionState.Error -> HudError
        is VoiceSessionState.ExecutingTool -> HudAmber
        is VoiceSessionState.Speaking -> HudMintTeal
        is VoiceSessionState.Connecting,
        is VoiceSessionState.Thinking -> HudElectricBlue
        is VoiceSessionState.Listening -> if (uiState.isMuted) HudCyan.copy(alpha = 0.45f) else HudCyan
        VoiceSessionState.Idle -> if (uiState.isWakeWordListening) HudCyan else HudElectricBlue
    }

    val centerLabel = when (val s = uiState.sessionState) {
        is VoiceSessionState.Connecting -> "LINKING"
        is VoiceSessionState.ExecutingTool -> s.toolLabel.uppercase()
        is VoiceSessionState.Speaking -> "SPEAKING"
        is VoiceSessionState.Thinking -> "THINKING"
        is VoiceSessionState.Error -> "RETRY"
        is VoiceSessionState.Listening -> if (uiState.isMuted) "MUTED" else "LISTENING"
        VoiceSessionState.Idle -> if (uiState.isWakeWordListening) "SILENT WAKE" else "TAP TO SPEAK"
    }

    val centerIcon = when {
        uiState.sessionState is VoiceSessionState.ExecutingTool -> Icons.Rounded.Bolt
        uiState.sessionState is VoiceSessionState.Speaking -> Icons.Rounded.GraphicEq
        uiState.isMuted -> Icons.Rounded.MicOff
        uiState.sessionState is VoiceSessionState.Listening -> Icons.Rounded.Mic
        uiState.isWakeWordListening -> Icons.Rounded.Hearing
        else -> Icons.Rounded.Mic
    }

    val bands = uiState.activeBands

    Box(
        modifier = modifier
            .size(ringSize)
            .clip(CircleShape)
            .clickable(onClick = onRingClick),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val cx = size.width / 2f
            val cy = size.height / 2f
            val center = Offset(cx, cy)
            val maxR = size.minDimension / 2f

            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        ringColor.copy(alpha = 0.24f + smoothLevel * 0.22f),
                        HudElectricBlue.copy(alpha = 0.08f),
                        Color.Transparent
                    ),
                    center = center,
                    radius = maxR
                ),
                radius = maxR,
                center = center
            )

            val tickOuterR = maxR * 0.94f
            for (i in 0 until 48) {
                val theta = (i * 7.5f + outerAngle * 0.2f) * (PI / 180.0)
                val isMajor = i % 4 == 0
                val tickInnerR = tickOuterR - if (isMajor) 8.dp.toPx() else 4.dp.toPx()
                drawLine(
                    color = ringColor.copy(alpha = if (isMajor) 0.72f else 0.28f),
                    start = Offset(
                        cx + (tickInnerR * cos(theta)).toFloat(),
                        cy + (tickInnerR * sin(theta)).toFloat()
                    ),
                    end = Offset(
                        cx + (tickOuterR * cos(theta)).toFloat(),
                        cy + (tickOuterR * sin(theta)).toFloat()
                    ),
                    strokeWidth = if (isMajor) 1.8.dp.toPx() else 1.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }

            val outerArcR = maxR * 0.82f
            val outerArcSize = Size(outerArcR * 2f, outerArcR * 2f)
            val outerTopLeft = Offset(cx - outerArcR, cy - outerArcR)
            for (k in 0 until 4) {
                drawArc(
                    color = ringColor.copy(alpha = 0.82f),
                    startAngle = outerAngle + k * 90f,
                    sweepAngle = 56f,
                    useCenter = false,
                    topLeft = outerTopLeft,
                    size = outerArcSize,
                    style = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round)
                )
            }

            val innerArcR = maxR * 0.69f
            val innerArcSize = Size(innerArcR * 2f, innerArcR * 2f)
            val innerTopLeft = Offset(cx - innerArcR, cy - innerArcR)
            for (k in 0 until 3) {
                drawArc(
                    color = HudElectricBlue.copy(alpha = 0.75f),
                    startAngle = innerAngle + k * 120f,
                    sweepAngle = 78f,
                    useCenter = false,
                    topLeft = innerTopLeft,
                    size = innerArcSize,
                    style = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round)
                )
            }

            val waveBaseR = maxR * 0.48f
            val maxWaveSpike = maxR * 0.19f
            val bandCount = bands.size.coerceAtLeast(24)
            for (b in 0 until bandCount) {
                val bandEnergy = bands.getOrElse(b) { 0f }
                val idleWave = if (uiState.isVoiceSessionActive) {
                    (0.08f + 0.08f * sin((pulse * PI * 2 + b * 0.5).toDouble()).toFloat()).coerceAtLeast(0.05f)
                } else {
                    0.04f + 0.04f * pulse
                }
                val amplitude = maxOf(bandEnergy, idleWave) * maxWaveSpike
                val angleRad = ((b.toFloat() / bandCount) * 360f - 90f) * (PI / 180.0)
                val cosA = cos(angleRad).toFloat()
                val sinA = sin(angleRad).toFloat()

                drawLine(
                    color = ringColor.copy(alpha = (0.55f + bandEnergy * 0.45f).coerceIn(0f, 1f)),
                    start = Offset(cx + waveBaseR * cosA, cy + waveBaseR * sinA),
                    end = Offset(cx + (waveBaseR + amplitude) * cosA, cy + (waveBaseR + amplitude) * sinA),
                    strokeWidth = 3.2.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }

            val coreR = maxR * 0.41f + smoothLevel * 4.dp.toPx()
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(HudPanelNavy, HudDeepNavy),
                    center = center,
                    radius = coreR
                ),
                radius = coreR,
                center = center
            )
            drawCircle(
                color = ringColor.copy(alpha = 0.85f),
                radius = coreR,
                center = center,
                style = Stroke(width = 2.dp.toPx())
            )
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.padding(horizontal = 24.dp)
        ) {
            Icon(
                imageVector = centerIcon,
                contentDescription = null,
                tint = ringColor,
                modifier = Modifier.size(28.dp)
            )
            Text(
                text = centerLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onBackground,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
fun HudLiveSubtitlesPanel(
    userSubtitle: String,
    assistantSubtitle: String,
    lastActionSummary: String?,
    isVoiceActive: Boolean,
    hindiCaptionEnabled: Boolean,
    autoHideRemaining: Int?,
    micTimeoutRemaining: Int? = null,
    onToggleHindiCaption: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        color = HudDeepNavy.copy(alpha = 0.94f),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(
            width = 1.dp,
            color = if (hindiCaptionEnabled) HudMintTeal.copy(alpha = 0.55f) else HudCyan.copy(alpha = 0.32f)
        ),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    if (!lastActionSummary.isNullOrBlank()) {
                        Icon(
                            imageVector = Icons.Rounded.Bolt,
                            contentDescription = null,
                            tint = HudAmber,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = lastActionSummary,
                            style = MaterialTheme.typography.labelSmall,
                            color = HudAmber,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    } else if (micTimeoutRemaining != null) {
                        Text(
                            text = "MIC AUTO-OFF ${micTimeoutRemaining}s",
                            style = MaterialTheme.typography.labelSmall,
                            color = HudCyan
                        )
                    } else if (autoHideRemaining != null) {
                        Text(
                            text = "AVATAR AUTO-HIDE ${autoHideRemaining}s",
                            style = MaterialTheme.typography.labelSmall,
                            color = HudMintTeal
                        )
                    } else {
                        Text(
                            text = if (hindiCaptionEnabled) "हिंदी कैप्शन सक्रिय" else "LIVE SUBTITLES",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (hindiCaptionEnabled) HudMintTeal else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                // Dedicated Hindi Devanagari Caption (CC / हिंदी) Toggle Button in HUD
                Surface(
                    color = if (hindiCaptionEnabled) HudCyan else HudPanelNavy,
                    shape = RoundedCornerShape(50.dp),
                    border = BorderStroke(1.dp, HudCyan),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(50.dp))
                        .clickable(onClick = onToggleHindiCaption)
                        .testTag("hud_hindi_caption_toggle")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ClosedCaption,
                            contentDescription = "Toggle Hindi Devanagari Captions",
                            tint = if (hindiCaptionEnabled) HudVoidBlack else HudCyan,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = if (hindiCaptionEnabled) "हिंदी ON" else "CC हिंदी",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (hindiCaptionEnabled) HudVoidBlack else HudCyan,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            if (userSubtitle.isNotBlank()) {
                val userPrefix = if (hindiCaptionEnabled) "आप:" else "YOU:"
                Text(
                    text = "$userPrefix $userSubtitle",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            val jarvisPrefix = if (hindiCaptionEnabled) "जार्विस:" else "J.A.R.V.I.S.:"
            val jarvisLine = when {
                assistantSubtitle.isNotBlank() -> "$jarvisPrefix $assistantSubtitle"
                isVoiceActive && hindiCaptionEnabled -> "जार्विस: सुन रहा हूँ…"
                isVoiceActive -> "J.A.R.V.I.S.: Listening (7s window)…"
                hindiCaptionEnabled -> "जार्विस: तैयार है। बोलने के लिए टैप करें या \"जार्विस\" कहें।"
                else -> "J.A.R.V.I.S.: Silent standby armed. Tap Speak or say \"Jarvis\"."
            }
            Text(
                text = jarvisLine,
                style = MaterialTheme.typography.bodyMedium,
                color = HudCyan,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
fun HudSystemStatusBar(
    uiState: JarvisUiState,
    onOpenConsole: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Surface(
        color = HudDeepNavy,
        border = BorderStroke(1.dp, HudCyan.copy(alpha = 0.25f)),
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.weight(1f)
            ) {
                StatusMetric(
                    icon = if (uiState.isCharging) Icons.Rounded.BatteryChargingFull else Icons.Rounded.BatteryStd,
                    text = "BAT ${uiState.batteryPercent}%",
                    tint = if (uiState.batteryPercent > 20) HudMintTeal else HudAmber
                )
                StatusMetric(
                    icon = if (uiState.isNetworkOnline) Icons.Rounded.Wifi else Icons.Rounded.WifiOff,
                    text = if (uiState.isNetworkOnline) "ONLINE" else "OFFLINE",
                    tint = if (uiState.isNetworkOnline) HudCyan else HudError
                )
                StatusMetric(
                    icon = Icons.Rounded.Hearing,
                    text = if (uiState.isWakeWordEnabled) "SILENT WAKE" else "STANDBY",
                    tint = if (uiState.isWakeWordEnabled) HudMintTeal else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (onOpenConsole != null && uiState.transcriptTurns.isNotEmpty()) {
                Surface(
                    color = HudCyan.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(50.dp),
                    border = BorderStroke(1.dp, HudCyan.copy(alpha = 0.45f)),
                    modifier = Modifier
                        .clip(RoundedCornerShape(50.dp))
                        .clickable(onClick = onOpenConsole)
                ) {
                    Text(
                        text = "LOGS",
                        style = MaterialTheme.typography.labelSmall,
                        color = HudCyan,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }
            } else {
                Text(
                    text = uiState.avatarStyle.displayName.uppercase(),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun StatusMetric(
    icon: ImageVector,
    text: String,
    tint: Color
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(14.dp)
        )
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = tint,
            maxLines = 1
        )
    }
}
