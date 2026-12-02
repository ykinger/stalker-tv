package com.ykinger.vibetv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.LocalTextStyle

private val controlShape = RoundedCornerShape(6.dp)
private val focusSurface = Color(0xFFE0E3E4)
private val focusText = Color(0xFF101314)
private val cardSurface = Color(0xFF303639)
private val disabledText = Color(0xFFA3ADB3)

/** TV Material's action callback is not reached by touchscreen taps on the Pixel emulator. */
@Composable
internal fun Button(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    content: @Composable () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val foreground = when {
        !enabled -> disabledText
        focused -> focusText
        else -> Color.White
    }
    Row(modifier.heightIn(min = 48.dp)
        .onFocusChanged { focused = it.isFocused }
        .clip(controlShape)
        .background(if (focused) focusSurface else Color.Transparent)
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
        .focusable(enabled)
        .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = {
            // TV Text checks LocalTextStyle before LocalContentColor; supply both so labels
            // cannot inherit dark text from the surrounding screen's typography.
            CompositionLocalProvider(
                LocalContentColor provides foreground,
                LocalTextStyle provides LocalTextStyle.current.merge(TextStyle(color = foreground))
            ) { content() }
        })
}

/** A settings-style row: the whole line, not just its label, is the touch and D-pad target. */
@Composable
internal fun ActionRow(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val foreground = when {
        !enabled -> disabledText
        focused -> focusText
        else -> Color.White
    }
    Row(modifier.fillMaxWidth().heightIn(min = 56.dp)
        .onFocusChanged { focused = it.isFocused }
        .clip(controlShape)
        .background(if (focused) focusSurface else Color.Transparent)
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
        .focusable(enabled)
        .padding(horizontal = 18.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = {
            CompositionLocalProvider(
                LocalContentColor provides foreground,
                LocalTextStyle provides LocalTextStyle.current.merge(TextStyle(color = foreground))
            ) { content() }
        })
}

/** Poster and episode tiles use the same touch and D-pad click path. */
@Composable
internal fun TouchCard(onClick: () -> Unit, modifier: Modifier = Modifier,
    content: @Composable () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Box(modifier
        .onFocusChanged { focused = it.isFocused }
        .graphicsLayer {
            scaleX = if (focused) 1.04f else 1f
            scaleY = if (focused) 1.04f else 1f
        }
        .clip(controlShape)
        .background(cardSurface)
        .border(if (focused) 3.dp else 1.dp,
            if (focused) focusSurface else Color(0xFF3A3E40), controlShape)
        .clickable(role = Role.Button, onClick = onClick)
        .focusable()) {
        content()
    }
}
