package com.ykinger.vibetv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Button
import androidx.tv.material3.Text

private const val PRIVACY_URL = "https://ykinger.github.io/vibetv-privacy/"

@Composable
internal fun PrivacyPolicyScreen(onBack: () -> Unit) {
    val uriHandler = LocalUriHandler.current
    var unavailable by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxSize().background(Color(0xFF101314)).padding(48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
    ) {
        Text("Privacy policy", fontSize = 30.sp, color = Color.White)
        Text(PRIVACY_URL, fontSize = 18.sp, color = Color.White)
        if (unavailable) Text("No browser is available. Open this address on another device.",
            color = Color.White)
        Button(onClick = {
            try {
                uriHandler.openUri(PRIVACY_URL)
            } catch (_: Exception) {
                unavailable = true
            }
        }) { Text("Open privacy policy") }
        Button(onClick = onBack) { Text("Back") }
    }
}
