package com.ykinger.vibetv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.Text

private val panelBackground = Color(0xFF232527)
private val panelHeader = Color(0xFF323436)
private val focusBackground = Color(0xFFE0E3E4)

/** Shared settings surface: only the panel is interactive; the rest is dimmed. */
@Composable
internal fun SettingsPanel(title: String, modal: Boolean = false, onDismiss: () -> Unit = {},
    content: @Composable ColumnScope.() -> Unit) {
    if (modal) {
        Dialog(onDismissRequest = onDismiss,
            properties = DialogProperties(usePlatformDefaultWidth = false)) {
            SettingsPanelContent(title, content)
        }
    } else SettingsPanelContent(title, content)
}

@Composable
private fun SettingsPanelContent(title: String, content: @Composable ColumnScope.() -> Unit) {
    val panelFocus = remember { FocusRequester() }
    LaunchedEffect(title) {
        withFrameNanos { }
        try { panelFocus.requestFocus() } catch (_: IllegalStateException) { }
    }
    Row(Modifier.fillMaxSize().background(Color(0xE60A0D0E))) {
        Box(Modifier.weight(1f).fillMaxHeight())
        Column(Modifier.weight(0.62f).fillMaxHeight().background(panelBackground)
            .focusRequester(panelFocus)) {
            Box(Modifier.fillMaxWidth().background(panelHeader).padding(horizontal = 26.dp, vertical = 24.dp)) {
                Text(title, color = Color.White, fontSize = 27.sp, fontWeight = FontWeight.SemiBold)
            }
            CenteredScrollArea(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp), content = content)
        }
    }
}

@Composable
internal fun SettingsItem(label: String, subtitle: String? = null, modifier: Modifier = Modifier,
    enabled: Boolean = true, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Column(modifier.fillMaxWidth()
        .onFocusChanged { focused = it.isFocused }
        .background(if (focused) focusBackground else Color.Transparent, RoundedCornerShape(8.dp))
        .clickable(enabled = enabled, onClick = onClick)
        .focusable(enabled)
        .padding(horizontal = 20.dp, vertical = 16.dp)) {
        Text(label, fontSize = 19.sp,
            color = if (!enabled) Color.Gray else if (focused) Color.Black else Color.White)
        if (subtitle != null) Text(subtitle, fontSize = 14.sp,
            color = if (focused) Color.DarkGray else Color(0xFFB4B8BA))
    }
}
