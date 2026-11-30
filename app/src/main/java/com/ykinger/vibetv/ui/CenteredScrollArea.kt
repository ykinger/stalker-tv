package com.ykinger.vibetv.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlin.math.max

/** Let focus travel down to the midpoint, then scroll the list behind it. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun CenteredScrollArea(
    modifier: Modifier = Modifier,
    verticalArrangement: Arrangement.Vertical = Arrangement.Top,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scroll = rememberScrollState()
    val spec = remember(scroll) {
        object : BringIntoViewSpec {
            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
                val fromCenter = offset + size / 2f - containerSize / 2f
                return if (fromCenter > 0f) fromCenter
                    else max(fromCenter, -scroll.value.toFloat())
            }
        }
    }
    BoxWithConstraints(modifier) {
        // Only the bottom needs overscroll room: the first row belongs immediately
        // below the heading, while the final row must still be able to reach center.
        val trailingSpace = maxHeight / 2 + 36.dp
        CompositionLocalProvider(LocalBringIntoViewSpec provides spec) {
            Column(
                Modifier.fillMaxSize().verticalScroll(scroll).padding(bottom = trailingSpace),
                verticalArrangement = verticalArrangement,
                content = content,
            )
        }
    }
}
