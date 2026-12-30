package com.example

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.example.ui.DesyncApp
import com.example.ui.theme.DesyncVpnTheme
import com.example.vpn.FloatingOverlayService
import com.example.vpn.VpnRuntimeHub

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleEditIntent(intent)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        setContent {
            DesyncVpnTheme(darkTheme = true) {
                DesyncApp()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleEditIntent(intent)
    }

    private fun handleEditIntent(intent: Intent?) {
        val btnId = intent?.getStringExtra(FloatingOverlayService.EXTRA_EDIT_BUTTON_ID)
        if (!btnId.isNullOrBlank()) {
            VpnRuntimeHub.requestEditButton(btnId)
            intent.removeExtra(FloatingOverlayService.EXTRA_EDIT_BUTTON_ID)
        }
    }
}
