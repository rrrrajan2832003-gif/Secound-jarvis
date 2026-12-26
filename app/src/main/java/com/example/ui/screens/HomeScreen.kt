package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.AcUnit
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.BlurCircular
import androidx.compose.material.icons.rounded.Bookmarks
import androidx.compose.material.icons.rounded.BrightnessMedium
import androidx.compose.material.icons.rounded.BubbleChart
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ClosedCaption
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Face
import androidx.compose.material.icons.rounded.FlashlightOn
import androidx.compose.material.icons.rounded.Hearing
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pets
import androidx.compose.material.icons.rounded.PhoneInTalk
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.RocketLaunch
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.WaterDrop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.R
import com.example.ai.ApiKeySource
import com.example.memory.SavedMemory
import com.example.model.AssistantVoice
import com.example.model.AvatarStyle
import com.example.model.CapabilityStatus
import com.example.model.JarvisPresets
import com.example.model.QuickCommandSample
import com.example.model.ToolActionLog
import com.example.model.VoiceSessionState
import com.example.runtime.JarvisUiState
import com.example.ui.components.ArcReactorEmblem
import com.example.ui.components.HudLiveSubtitlesPanel
import com.example.ui.components.HudSystemStatusBar
import com.example.ui.components.JarvisCircularHudRing
import com.example.ui.theme.HudAmber
import com.example.ui.theme.HudCyan
import com.example.ui.theme.HudDeepNavy
import com.example.ui.theme.HudElectricBlue
import com.example.ui.theme.HudError
import com.example.ui.theme.HudMintTeal
import com.example.ui.theme.HudPanelNavy
import com.example.ui.theme.HudVoidBlack

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    uiState: JarvisUiState,
    openSettingsSignal: Int = 0,
    onSelectVoice: (AssistantVoice) -> Unit,
    onSelectAvatarStyle: (AvatarStyle) -> Unit,
    onToggleHindiCaptions: () -> Unit,
    onStartVoice: (micGranted: Boolean, openConsole: Boolean, initialPrompt: String?) -> Unit,
    onToggleMute: () -> Unit,
    onSendTypedCommand: (String) -> Unit,
    onTriggerBriefing: (micGranted: Boolean) -> Unit,
    onStandby: () -> Unit,
    onOpenConsole: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onOpenWriteSettings: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onRefreshCapabilities: () -> Unit,
    onOpenApiKeyDialog: () -> Unit,
    onDismissApiKeyDialog: () -> Unit,
    onSaveApiKey: (String) -> Unit,
    onClearApiKey: () -> Unit,
    onSaveMemory: (String) -> Unit = {},
    onDeleteMemory: (String) -> Unit = {},
    onClearMemories: () -> Unit = {}
) {
    val context = LocalContext.current
    var pendingPrompt by remember { mutableStateOf<String?>(null) }
    var pendingOpenConsole by remember { mutableStateOf(false) }
    var pendingBriefing by remember { mutableStateOf(false) }
    var showTypeComposer by remember { mutableStateOf(false) }
    var typedDraft by remember { mutableStateOf("") }
    var showSystemSheet by remember { mutableStateOf(false) }
    var showMemoriesDialog by remember { mutableStateOf(false) }

    LaunchedEffect(openSettingsSignal) {
        if (openSettingsSignal > 0) {
            showSystemSheet = true
        }
    }

    val micLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        onRefreshCapabilities()
        if (pendingBriefing) {
            pendingBriefing = false
            onTriggerBriefing(granted)
        } else {
            onStartVoice(granted, pendingOpenConsole, pendingPrompt)
            pendingPrompt = null
            pendingOpenConsole = false
        }
    }

    val micOnlyLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        onRefreshCapabilities()
    }

    val phonePermsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        onRefreshCapabilities()
    }

    fun hasMicPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun launchSpeak(initialPrompt: String? = null, openConsole: Boolean = false) {
        if (!uiState.hasConfiguredApiKey && initialPrompt == null) {
            onStartVoice(false, openConsole, null)
            return
        }
        if (uiState.isVoiceSessionActive && initialPrompt == null) {
            onToggleMute()
            return
        }
        if (initialPrompt != null && uiState.isVoiceSessionActive) {
            onSendTypedCommand(initialPrompt)
            return
        }
        if (hasMicPermission()) {
            onStartVoice(true, openConsole, initialPrompt)
        } else {
            pendingPrompt = initialPrompt
            pendingOpenConsole = openConsole
            pendingBriefing = false
            micLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    fun launchBriefing() {
        if (hasMicPermission()) {
            onTriggerBriefing(true)
        } else {
            pendingBriefing = true
            micLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    fun requestMicAndNotificationPermissions() {
        val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        micOnlyLauncher.launch(perms.toTypedArray())
    }

    fun requestPhonePermissions() {
        val perms = mutableListOf(
            Manifest.permission.CALL_PHONE,
            Manifest.permission.SEND_SMS,
            Manifest.permission.READ_CONTACTS
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            perms.add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        phonePermsLauncher.launch(perms.toTypedArray())
    }

    Scaffold(
        containerColor = HudVoidBlack,
        contentWindowInsets = WindowInsets.safeDrawing,
        bottomBar = {
            HudSystemStatusBar(
                uiState = uiState,
                onOpenConsole = onOpenConsole
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            HudVoidBlack,
                            Color(0xFF061121),
                            HudVoidBlack
                        )
                    )
                )
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 640.dp),
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                item {
                    JarvisHudHeader(
                        uiState = uiState,
                        onOpenApiKeyDialog = onOpenApiKeyDialog,
                        onOpenSystemMenu = { showSystemSheet = true }
                    )
                }

                if (!uiState.hasConfiguredApiKey) {
                    item {
                        ApiKeyMissingBanner(onOpenApiKeyDialog = onOpenApiKeyDialog)
                    }
                }

                if (uiState.sessionState is VoiceSessionState.Error) {
                    item {
                        HudErrorBanner(
                            message = uiState.sessionState.message,
                            onRetry = { launchSpeak() }
                        )
                    }
                }

                item {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        JarvisCircularHudRing(
                            uiState = uiState,
                            onRingClick = { launchSpeak() },
                            modifier = Modifier.testTag("start_live_practice_button")
                        )

                        HudLiveSubtitlesPanel(
                            userSubtitle = uiState.liveUserSubtitle,
                            assistantSubtitle = uiState.liveAssistantSubtitle,
                            lastActionSummary = uiState.lastActionSummary,
                            isVoiceActive = uiState.isVoiceSessionActive,
                            hindiCaptionEnabled = uiState.hindiCaptionEnabled,
                            autoHideRemaining = uiState.autoHideCountdownSeconds,
                            micTimeoutRemaining = uiState.micTimeoutRemainingSeconds,
                            onToggleHindiCaption = onToggleHindiCaptions
                        )
                    }
                }

                item {
                    QuickActionOrbitRow(
                        isVoiceActive = uiState.isVoiceSessionActive,
                        isMuted = uiState.isMuted,
                        isTypeOpen = showTypeComposer,
                        onSpeak = { launchSpeak() },
                        onToggleType = { showTypeComposer = !showTypeComposer },
                        onBriefing = { launchBriefing() },
                        onStandby = onStandby
                    )
                }

                item {
                    AnimatedVisibility(visible = showTypeComposer) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = typedDraft,
                                onValueChange = { typedDraft = it },
                                placeholder = { Text("Command J.A.R.V.I.S. (English / Hinglish / Offline)…") },
                                singleLine = true,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("hud_type_input")
                            )
                            IconButton(
                                onClick = {
                                    if (typedDraft.isNotBlank()) {
                                        onSendTypedCommand(typedDraft)
                                        typedDraft = ""
                                    }
                                },
                                enabled = typedDraft.isNotBlank(),
                                modifier = Modifier.testTag("hud_type_send_button")
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.Send,
                                    contentDescription = stringResource(R.string.cd_send_text),
                                    tint = if (typedDraft.isNotBlank()) HudCyan else MaterialTheme.colorScheme.outline
                                )
                            }
                        }
                    }
                }

                item {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        HudSectionTitle(title = stringResource(R.string.section_voice_commands))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            JarvisPresets.quickCommands.forEachIndexed { index, sample ->
                                VoiceCommandHudCard(
                                    sample = sample,
                                    icon = commandIconFor(index),
                                    onClick = { launchSpeak(initialPrompt = sample.prompt) },
                                    modifier = Modifier.testTag("quick_cmd_$index")
                                )
                            }
                        }
                    }
                }

                item {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        HudSectionTitle(title = stringResource(R.string.section_system_controls))
                        CoreModulesStrip(
                            avatarStyle = uiState.avatarStyle,
                            hasOverlayPermission = uiState.capabilities.hasOverlay,
                            hasAccessibility = uiState.capabilities.hasAccessibility,
                            onOpenOverlayOrAvatar = {
                                if (!uiState.capabilities.hasOverlay) {
                                    onOpenOverlaySettings()
                                } else {
                                    showSystemSheet = true
                                }
                            },
                            onOpenAccessibility = onOpenAccessibilitySettings
                        )
                    }
                }

                if (uiState.actionLogs.isNotEmpty()) {
                    item {
                        HudSectionTitle(title = stringResource(R.string.section_recent_actions))
                    }
                    items(uiState.actionLogs.take(5), key = { it.id }) { log ->
                        ToolActionCard(log = log)
                    }
                }
            }
        }
    }

    if (showSystemSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showSystemSheet = false },
            sheetState = sheetState,
            containerColor = HudDeepNavy
        ) {
            SystemModulesSheetContent(
                uiState = uiState,
                onSelectVoice = onSelectVoice,
                onSelectAvatarStyle = onSelectAvatarStyle,
                onToggleHindiCaptions = onToggleHindiCaptions,
                onGrantMic = ::requestMicAndNotificationPermissions,
                onOpenOverlay = {
                    showSystemSheet = false
                    onOpenOverlaySettings()
                },
                onOpenAccessibility = {
                    showSystemSheet = false
                    onOpenAccessibilitySettings()
                },
                onGrantPhone = ::requestPhonePermissions,
                onOpenBrightness = {
                    showSystemSheet = false
                    onOpenWriteSettings()
                },
                onOpenApiKey = {
                    showSystemSheet = false
                    onOpenApiKeyDialog()
                },
                onOpenMemories = {
                    showSystemSheet = false
                    showMemoriesDialog = true
                }
            )
        }
    }

    if (showMemoriesDialog) {
        SavedMemoriesDialog(
            memories = uiState.savedMemories,
            onDismiss = { showMemoriesDialog = false },
            onSaveMemory = onSaveMemory,
            onDeleteMemory = onDeleteMemory,
            onClearAll = onClearMemories
        )
    }

    if (uiState.showApiKeyDialog) {
        ApiKeySettingsDialog(
            savedKey = uiState.savedApiKey,
            keySource = uiState.apiKeySource,
            promptReason = uiState.apiKeyPromptReason,
            onDismiss = onDismissApiKeyDialog,
            onSave = onSaveApiKey,
            onClear = onClearApiKey
        )
    }
}

@Composable
private fun JarvisHudHeader(
    uiState: JarvisUiState,
    onOpenApiKeyDialog: () -> Unit,
    onOpenSystemMenu: () -> Unit
) {
    val isLive = uiState.isVoiceSessionActive
    val statusText = when {
        uiState.sessionState is VoiceSessionState.Speaking -> "SPEAKING"
        uiState.sessionState is VoiceSessionState.Listening -> "LISTENING"
        uiState.sessionState is VoiceSessionState.ExecutingTool -> "EXECUTING"
        uiState.isNetworkOnline && uiState.hasConfiguredApiKey -> "ONLINE"
        else -> "OFFLINE"
    }
    val statusColor = when {
        uiState.sessionState is VoiceSessionState.Speaking -> HudMintTeal
        uiState.sessionState is VoiceSessionState.ExecutingTool -> HudAmber
        uiState.isNetworkOnline && uiState.hasConfiguredApiKey -> HudCyan
        else -> HudError
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.weight(1f)
        ) {
            ArcReactorEmblem(isActive = isLive)
            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(
                    text = stringResource(R.string.hud_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = HudCyan,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = stringResource(R.string.hud_subtitle),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Surface(
                color = statusColor.copy(alpha = 0.14f),
                shape = RoundedCornerShape(50.dp),
                border = BorderStroke(1.dp, statusColor.copy(alpha = 0.55f))
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(statusColor)
                    )
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.labelSmall,
                        color = statusColor
                    )
                }
            }

            IconButton(
                onClick = onOpenApiKeyDialog,
                modifier = Modifier.testTag("api_key_settings_button")
            ) {
                Icon(
                    imageVector = Icons.Rounded.Settings,
                    contentDescription = stringResource(R.string.cd_api_key_settings),
                    tint = if (uiState.hasConfiguredApiKey) HudCyan else HudAmber
                )
            }

            IconButton(
                onClick = onOpenSystemMenu,
                modifier = Modifier.testTag("system_modules_menu_button")
            ) {
                Icon(
                    imageVector = Icons.Rounded.Menu,
                    contentDescription = stringResource(R.string.cd_system_menu),
                    tint = HudCyan
                )
            }
        }
    }
}

@Composable
private fun QuickActionOrbitRow(
    isVoiceActive: Boolean,
    isMuted: Boolean,
    isTypeOpen: Boolean,
    onSpeak: () -> Unit,
    onToggleType: () -> Unit,
    onBriefing: () -> Unit,
    onStandby: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically
    ) {
        CircularHudAction(
            icon = if (isVoiceActive && isMuted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
            label = if (isVoiceActive) (if (isMuted) "Unmute" else "Active") else "Speak",
            active = isVoiceActive && !isMuted,
            accent = if (isVoiceActive) HudMintTeal else HudCyan,
            onClick = onSpeak,
            testTag = "hud_action_speak"
        )
        CircularHudAction(
            icon = Icons.Rounded.Keyboard,
            label = "Type",
            active = isTypeOpen,
            accent = HudCyan,
            onClick = onToggleType,
            testTag = "hud_action_type"
        )
        CircularHudAction(
            icon = Icons.Rounded.AutoAwesome,
            label = "Briefing",
            active = false,
            accent = HudElectricBlue,
            onClick = onBriefing,
            testTag = "hud_action_briefing"
        )
        CircularHudAction(
            icon = Icons.Rounded.PowerSettingsNew,
            label = "Standby",
            active = !isVoiceActive,
            accent = if (isVoiceActive) HudAmber else MaterialTheme.colorScheme.onSurfaceVariant,
            onClick = onStandby,
            testTag = "hud_action_standby"
        )
    }
}

@Composable
private fun CircularHudAction(
    icon: ImageVector,
    label: String,
    active: Boolean,
    accent: Color,
    onClick: () -> Unit,
    testTag: String
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Surface(
            color = if (active) accent.copy(alpha = 0.22f) else HudPanelNavy,
            shape = CircleShape,
            border = BorderStroke(1.5.dp, if (active) accent else accent.copy(alpha = 0.45f)),
            modifier = Modifier
                .size(56.dp)
                .clip(CircleShape)
                .clickable(onClick = onClick)
                .testTag(testTag)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = icon,
                    contentDescription = label,
                    tint = if (active) accent else HudCyan,
                    modifier = Modifier.size(24.dp)
                )
            }
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (active) accent else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun VoiceCommandHudCard(
    sample: QuickCommandSample,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        color = HudPanelNavy,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, HudCyan.copy(alpha = 0.34f)),
        modifier = modifier
            .width(148.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Surface(
                color = HudCyan.copy(alpha = 0.14f),
                shape = CircleShape,
                modifier = Modifier.size(34.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = HudCyan,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = sample.title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = sample.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun CoreModulesStrip(
    avatarStyle: AvatarStyle,
    hasOverlayPermission: Boolean,
    hasAccessibility: Boolean,
    onOpenOverlayOrAvatar: () -> Unit,
    onOpenAccessibility: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Surface(
            color = HudPanelNavy,
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(1.dp, HudCyan.copy(alpha = 0.28f)),
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .clickable(onClick = onOpenOverlayOrAvatar)
                .testTag("overlay_avatar_card")
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(
                    imageVector = avatarIconFor(avatarStyle),
                    contentDescription = null,
                    tint = if (hasOverlayPermission) HudMintTeal else HudAmber
                )
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "Floating Avatar: ${avatarStyle.displayName}",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = if (hasOverlayPermission) {
                            "Hey Google / Launcher • Double-tap avatar for Settings"
                        } else {
                            "Tap to grant Display Over Other Apps (68dp floating bubble)"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Surface(
                    color = if (hasOverlayPermission) HudMintTeal.copy(alpha = 0.16f) else HudAmber.copy(alpha = 0.16f),
                    shape = RoundedCornerShape(50.dp)
                ) {
                    Text(
                        text = if (hasOverlayPermission) "READY" else "GRANT",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (hasOverlayPermission) HudMintTeal else HudAmber,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }
        }

        Surface(
            color = HudPanelNavy,
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(1.dp, HudCyan.copy(alpha = 0.28f)),
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .clickable(onClick = onOpenAccessibility)
                .testTag("accessibility_setup_button")
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.AccessibilityNew,
                    contentDescription = null,
                    tint = if (hasAccessibility) HudMintTeal else HudAmber
                )
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "Screen Control (Accessibility)",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = if (hasAccessibility) {
                            "Enabled — Jarvis can tap & scroll screens by voice"
                        } else {
                            "Tap to enable Jarvis Screen Control"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Surface(
                    color = if (hasAccessibility) HudMintTeal.copy(alpha = 0.16f) else HudAmber.copy(alpha = 0.16f),
                    shape = RoundedCornerShape(50.dp)
                ) {
                    Text(
                        text = if (hasAccessibility) "ACTIVE" else "ENABLE",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (hasAccessibility) HudMintTeal else HudAmber,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun SystemModulesSheetContent(
    uiState: JarvisUiState,
    onSelectVoice: (AssistantVoice) -> Unit,
    onSelectAvatarStyle: (AvatarStyle) -> Unit,
    onToggleHindiCaptions: () -> Unit,
    onGrantMic: () -> Unit,
    onOpenOverlay: () -> Unit,
    onOpenAccessibility: () -> Unit,
    onGrantPhone: () -> Unit,
    onOpenBrightness: () -> Unit,
    onOpenApiKey: () -> Unit,
    onOpenMemories: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(
            text = "J.A.R.V.I.S. SETTINGS & SETUP",
            style = MaterialTheme.typography.titleMedium,
            color = HudCyan
        )

        Surface(
            color = HudPanelNavy,
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(
                1.dp,
                if (uiState.hindiCaptionEnabled) HudMintTeal.copy(alpha = 0.55f) else HudCyan.copy(alpha = 0.28f)
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.ClosedCaption,
                    contentDescription = null,
                    tint = if (uiState.hindiCaptionEnabled) HudMintTeal else HudCyan
                )
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "Hindi Devanagari Captions (CC हिंदी)",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = if (uiState.hindiCaptionEnabled) {
                            "Active: live voice transcripts appear in शुद्ध हिंदी"
                        } else {
                            "Show live Devanagari voice text while speaking"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = uiState.hindiCaptionEnabled,
                    onCheckedChange = { onToggleHindiCaptions() },
                    modifier = Modifier.testTag("settings_hindi_caption_switch")
                )
            }
        }

        Text(
            text = "AVATAR STYLE (10 CUTE FLOATING DESIGNS)",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AvatarStyle.entries.forEach { style ->
                val selected = style == uiState.avatarStyle
                Surface(
                    color = if (selected) HudCyan.copy(alpha = 0.18f) else HudPanelNavy,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(
                        width = if (selected) 1.5.dp else 1.dp,
                        color = if (selected) HudCyan else HudCyan.copy(alpha = 0.28f)
                    ),
                    modifier = Modifier
                        .width(144.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { onSelectAvatarStyle(style) }
                        .testTag("avatar_style_${style.id}")
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = avatarIconFor(style),
                                contentDescription = style.displayName,
                                tint = if (selected) HudMintTeal else HudCyan,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = style.displayName,
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Text(
                            text = style.subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        Text(
            text = stringResource(R.string.section_assistant_voice),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AssistantVoice.entries.forEach { voice ->
                val selected = voice == uiState.selectedVoice
                Surface(
                    color = if (selected) HudCyan.copy(alpha = 0.18f) else HudPanelNavy,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(
                        width = if (selected) 1.5.dp else 1.dp,
                        color = if (selected) HudCyan else HudCyan.copy(alpha = 0.28f)
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { onSelectVoice(voice) }
                        .testTag("voice_option_${voice.name.lowercase()}")
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.RecordVoiceOver,
                                contentDescription = null,
                                tint = if (selected) HudCyan else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = voice.label,
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        Text(
                            text = voice.vibe,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        Text(
            text = "PERMISSIONS & QUICK SETUP",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            ActionTileButton(
                icon = Icons.Rounded.Mic,
                title = if (uiState.capabilities.hasMic) "Mic Ready" else "Allow Mic",
                active = uiState.capabilities.hasMic,
                onClick = onGrantMic,
                modifier = Modifier
                    .weight(1f)
                    .testTag("grant_mic_button")
            )
            ActionTileButton(
                icon = avatarIconFor(uiState.avatarStyle),
                title = if (uiState.capabilities.hasOverlay) "Overlay Ready" else "Allow Overlay",
                active = uiState.capabilities.hasOverlay,
                onClick = onOpenOverlay,
                modifier = Modifier
                    .weight(1f)
                    .testTag("grant_overlay_button")
            )
        }

        PermissionsSummaryRow(
            capabilities = uiState.capabilities,
            onGrantPhone = onGrantPhone,
            onOpenBrightness = onOpenBrightness
        )

        CoreModulesStrip(
            avatarStyle = uiState.avatarStyle,
            hasOverlayPermission = uiState.capabilities.hasOverlay,
            hasAccessibility = uiState.capabilities.hasAccessibility,
            onOpenOverlayOrAvatar = onOpenOverlay,
            onOpenAccessibility = onOpenAccessibility
        )

        FilledTonalButton(
            onClick = onOpenMemories,
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("saved_memories_button")
        ) {
            Icon(imageVector = Icons.Rounded.Bookmarks, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(8.dp))
            Text("Saved Memories (${uiState.savedMemories.size})")
        }

        FilledTonalButton(
            onClick = onOpenApiKey,
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
        ) {
            Icon(imageVector = Icons.Rounded.Key, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(8.dp))
            Text("Configure Gemini API Key")
        }

        Spacer(modifier = Modifier.height(18.dp))
    }
}

@Composable
private fun PermissionsSummaryRow(
    capabilities: CapabilityStatus,
    onGrantPhone: () -> Unit,
    onOpenBrightness: () -> Unit
) {
    val phoneReady = capabilities.hasPhone && capabilities.hasSms && capabilities.hasContacts
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        ActionTileButton(
            icon = Icons.Rounded.PhoneInTalk,
            title = if (phoneReady) "Calls & SMS Ready" else "Allow Calls/SMS",
            active = phoneReady,
            onClick = onGrantPhone,
            modifier = Modifier
                .weight(1f)
                .testTag("grant_phone_permissions_button")
        )
        ActionTileButton(
            icon = Icons.Rounded.BrightnessMedium,
            title = if (capabilities.hasWriteSettings) "Brightness Ready" else "Allow Brightness",
            active = capabilities.hasWriteSettings,
            onClick = onOpenBrightness,
            modifier = Modifier
                .weight(1f)
                .testTag("write_settings_button")
        )
    }
}

@Composable
private fun ActionTileButton(
    icon: ImageVector,
    title: String,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        color = if (active) HudMintTeal.copy(alpha = 0.14f) else HudPanelNavy,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, if (active) HudMintTeal.copy(alpha = 0.5f) else HudCyan.copy(alpha = 0.28f)),
        modifier = modifier
            .height(48.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (active) HudMintTeal else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = title,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun ToolActionCard(log: ToolActionLog) {
    Surface(
        color = HudPanelNavy,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, HudCyan.copy(alpha = 0.24f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = if (log.success) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                contentDescription = null,
                tint = if (log.success) HudMintTeal else HudError
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = log.toolName.uppercase(),
                    style = MaterialTheme.typography.labelSmall,
                    color = HudCyan
                )
                Text(
                    text = log.summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            Text(
                text = log.timestampLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun ApiKeyMissingBanner(onOpenApiKeyDialog: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.tertiaryContainer,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, HudAmber.copy(alpha = 0.55f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.Key,
                contentDescription = null,
                tint = HudAmber
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(R.string.api_key_missing_title),
                    style = MaterialTheme.typography.labelSmall,
                    color = HudAmber
                )
                Text(
                    text = stringResource(R.string.api_key_missing_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onTertiaryContainer
                )
            }
            FilledTonalButton(
                onClick = onOpenApiKeyDialog,
                modifier = Modifier
                    .height(48.dp)
                    .testTag("banner_add_api_key_button")
            ) {
                Text(stringResource(R.string.api_key_add_action))
            }
        }
    }
}

@Composable
private fun HudErrorBanner(message: String, onRetry: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, HudError.copy(alpha = 0.5f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.ErrorOutline,
                contentDescription = null,
                tint = HudError
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = onRetry, modifier = Modifier.height(48.dp)) {
                Text(stringResource(R.string.action_retry))
            }
        }
    }
}

@Composable
private fun HudSectionTitle(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelSmall,
        color = HudCyan,
        fontWeight = FontWeight.Bold
    )
}

private fun commandIconFor(index: Int): ImageVector = when (index) {
    0 -> Icons.Rounded.RocketLaunch
    1 -> Icons.Rounded.Call
    2 -> Icons.Rounded.FlashlightOn
    3 -> Icons.Rounded.MusicNote
    4 -> Icons.Rounded.BatteryChargingFull
    else -> Icons.Rounded.TouchApp
}

private fun avatarIconFor(style: AvatarStyle): ImageVector = when (style) {
    AvatarStyle.PANDA -> Icons.Rounded.Pets
    AvatarStyle.SOAP_BUBBLE_PANDA -> Icons.Rounded.BubbleChart
    AvatarStyle.KAWAII_WATER_BUBBLE -> Icons.Rounded.WaterDrop
    AvatarStyle.GLOWING_JELLY_BUBBLE -> Icons.Rounded.AutoAwesome
    AvatarStyle.BABY_PENGUIN_BUBBLE -> Icons.Rounded.AcUnit
    AvatarStyle.ENERGY_ORB -> Icons.Rounded.BlurCircular
    AvatarStyle.KAWAII_ROBOT -> Icons.Rounded.SmartToy
    AvatarStyle.WHITE_CAT -> Icons.Rounded.Face
    AvatarStyle.CYBER_ARC -> Icons.Rounded.BlurCircular
    AvatarStyle.CUTE_FOX -> Icons.Rounded.Pets
}

@Composable
private fun ApiKeySettingsDialog(
    savedKey: String,
    keySource: ApiKeySource,
    promptReason: String?,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
    onClear: () -> Unit
) {
    var apiKeyDraft by remember(savedKey) { mutableStateOf(savedKey) }
    var showKey by remember { mutableStateOf(false) }

    val statusText = when (keySource) {
        ApiKeySource.APP_SETTINGS -> "Active source: Saved in App Settings"
        ApiKeySource.BUILD_CONFIG -> "Active source: BuildConfig.GEMINI_API_KEY"
        ApiKeySource.NONE -> "Status: No Gemini API key configured"
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.api_key_dialog_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (!promptReason.isNullOrBlank()) {
                    Text(
                        text = promptReason,
                        style = MaterialTheme.typography.bodySmall,
                        color = HudCyan
                    )
                }
                Surface(
                    color = HudPanelNavy,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                    )
                }
                OutlinedTextField(
                    value = apiKeyDraft,
                    onValueChange = { apiKeyDraft = it },
                    label = { Text(stringResource(R.string.api_key_input_label)) },
                    placeholder = { Text(stringResource(R.string.api_key_input_hint)) },
                    singleLine = true,
                    visualTransformation = if (showKey) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    trailingIcon = {
                        IconButton(onClick = { showKey = !showKey }) {
                            Icon(
                                imageVector = if (showKey) {
                                    Icons.Rounded.VisibilityOff
                                } else {
                                    Icons.Rounded.Visibility
                                },
                                contentDescription = if (showKey) "Hide API key" else "Show API key"
                            )
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("api_key_input")
                )
                Text(
                    text = stringResource(R.string.api_key_helper_text),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(apiKeyDraft) },
                enabled = apiKeyDraft.isNotBlank(),
                modifier = Modifier
                    .height(48.dp)
                    .testTag("save_api_key_button")
            ) {
                Text(stringResource(R.string.api_key_save))
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (savedKey.isNotBlank()) {
                    TextButton(
                        onClick = {
                            apiKeyDraft = ""
                            onClear()
                        },
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("clear_api_key_button")
                    ) {
                        Text(stringResource(R.string.api_key_clear))
                    }
                }
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.height(48.dp)
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        }
    )
}

@Composable
private fun SavedMemoriesDialog(
    memories: List<SavedMemory>,
    onDismiss: () -> Unit,
    onSaveMemory: (String) -> Unit,
    onDeleteMemory: (String) -> Unit,
    onClearAll: () -> Unit
) {
    var newFactDraft by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Saved Memories") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    OutlinedTextField(
                        value = newFactDraft,
                        onValueChange = { newFactDraft = it },
                        placeholder = { Text("Add a fact, rule, or preference…") },
                        singleLine = false,
                        minLines = 4,
                        maxLines = 8,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("memory_input")
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        Button(
                            onClick = {
                                if (newFactDraft.isNotBlank()) {
                                    onSaveMemory(newFactDraft)
                                    newFactDraft = ""
                                }
                            },
                            enabled = newFactDraft.isNotBlank(),
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("add_memory_button")
                        ) {
                            Text("Save")
                        }
                    }
                }

                if (memories.isEmpty()) {
                    Text(
                        text = "No memories saved yet. Tell Jarvis \"Remember that...\" or add one above.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(220.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        memories.forEach { memory ->
                            Surface(
                                color = HudPanelNavy,
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, HudCyan.copy(alpha = 0.24f)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(start = 12.dp, top = 4.dp, bottom = 4.dp, end = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = memory.fact,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.weight(1f)
                                    )
                                    IconButton(
                                        onClick = { onDeleteMemory(memory.id) },
                                        modifier = Modifier.testTag("delete_memory_${memory.id}")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Delete,
                                            contentDescription = "Delete memory",
                                            tint = HudError
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.height(48.dp)) {
                Text("Done")
            }
        },
        dismissButton = {
            if (memories.isNotEmpty()) {
                TextButton(
                    onClick = onClearAll,
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("clear_all_memories_button")
                ) {
                    Text("Clear All", color = HudError)
                }
            }
        }
    )
}
