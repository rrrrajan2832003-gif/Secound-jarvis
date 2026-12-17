package com.example

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.example.ai.ApiKeyManager
import com.example.service.FloatingMicService

/**
 * Lightweight invisible launcher activity triggered by "Hey Google, Jarvis" or external app launchers.
 * Starts the floating avatar + 7-second Gemini Live mic session (or opens MainActivity Settings on first
 * install if permissions/API key are missing) and calls finish() immediately without opening full-screen UI.
 */
class JarvisTriggerActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleTriggerAndFinish()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        handleTriggerAndFinish()
    }

    private fun handleTriggerAndFinish() {
        val prefs = getSharedPreferences("jarvis_runtime_prefs", Context.MODE_PRIVATE)
        val firstSetupShown = prefs.getBoolean(KEY_FIRST_SETUP_SHOWN, false)

        val hasMic = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        val hasOverlay = Settings.canDrawOverlays(this)
        val hasApiKey = ApiKeyManager(applicationContext).getActiveKey().isNotBlank()

        val firstInstallNeedsSetup = !firstSetupShown && (!hasMic || !hasOverlay || !hasApiKey)
        if (!firstSetupShown) {
            prefs.edit().putBoolean(KEY_FIRST_SETUP_SHOWN, true).apply()
        }

        // Open MainActivity automatically on first install if setup missing, or if OS denies Mic FGS
        if (firstInstallNeedsSetup || !hasMic) {
            val settingsIntent = Intent(this, MainActivity::class.java).apply {
                action = MainActivity.ACTION_OPEN_SETTINGS
                putExtra(MainActivity.EXTRA_OPEN_SETTINGS, true)
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP
                )
            }
            startActivity(settingsIntent)
        } else {
            FloatingMicService.triggerWake(applicationContext)
        }

        finish()
        disableTransitionAnimation()
    }

    @Suppress("DEPRECATION")
    private fun disableTransitionAnimation() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            overridePendingTransition(0, 0)
        }
    }

    companion object {
        private const val KEY_FIRST_SETUP_SHOWN = "first_setup_shown"
    }
}
