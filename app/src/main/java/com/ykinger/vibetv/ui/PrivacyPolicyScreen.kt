package com.ykinger.vibetv.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.tv.material3.Text

private const val PRIVACY_URL = "https://ykinger.github.io/vibetv-privacy/"

@Composable
internal fun PrivacyPolicyScreen(modal: Boolean = false, onBack: () -> Unit) {
    val uriHandler = LocalUriHandler.current
    var unavailable by remember { mutableStateOf(false) }
    SettingsPanel("Privacy policy", modal = modal, onDismiss = onBack) {
        Text(PRIVACY_URL, color = Color.White)
        if (unavailable) Text("No browser is available. Open this address on another device.",
            color = Color.White)
        SettingsItem("Open privacy policy") {
            try {
                uriHandler.openUri(PRIVACY_URL)
            } catch (_: Exception) {
                unavailable = true
            }
        }
        SettingsItem("Back", onClick = onBack)
    }
}
