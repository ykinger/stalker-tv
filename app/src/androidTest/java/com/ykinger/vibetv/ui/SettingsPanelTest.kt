package com.ykinger.vibetv.ui

import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SettingsPanelTest {
    @get:Rule val compose = createComposeRule()

    @Test fun settingsAndPlaylistLevelsUseTheSamePanelActions() {
        var selection = ""
        compose.setContent {
            SettingsPanel("Settings") {
                SettingsItem("Playlists") { selection = "playlists" }
                SettingsItem("Privacy policy") { selection = "privacy" }
            }
        }
        compose.onNodeWithText("Settings").assertExists()
        compose.onNodeWithText("Playlists").performClick()
        compose.runOnIdle { assertEquals("playlists", selection) }
        compose.onNodeWithText("Privacy policy").performClick()
        compose.runOnIdle { assertEquals("privacy", selection) }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun focusMovesToMiddleThenItemsScrollUpAndBack() {
        compose.setContent {
            val first = androidx.compose.runtime.remember { FocusRequester() }
            CenteredScrollArea(Modifier.width(380.dp).height(320.dp)) {
                repeat(12) { index ->
                    SettingsItem("Item $index", modifier = Modifier.height(56.dp)
                        .then(if (index == 0) Modifier.focusRequester(first) else Modifier)) { }
                }
            }
            LaunchedEffect(Unit) {
                withFrameNanos { }
                first.requestFocus()
            }
        }
        fun bounds(index: Int): Rect =
            compose.onNodeWithText("Item $index").getUnclippedBoundsInRoot().let {
                Rect(it.left.value, it.top.value, it.right.value, it.bottom.value)
            }
        fun down(index: Int) {
            compose.onNodeWithText("Item $index").performKeyInput {
                keyDown(Key.DirectionDown); keyUp(Key.DirectionDown)
            }
            compose.waitForIdle()
        }
        compose.waitForIdle()
        val firstTop = bounds(0).top
        assertTrue(firstTop < 60f)
        val initialStep = bounds(1).top - firstTop
        assertTrue(initialStep > 0f)
        repeat(7) { down(it) }
        val middleTop = bounds(7).top
        // Focus stays at or above the middle of the 320dp viewport.
        assertTrue(middleTop < 160f)
        down(7)
        assertTrue(bounds(8).top - middleTop < initialStep / 2f)
        compose.onNodeWithText("Item 8").performKeyInput {
            keyDown(Key.DirectionUp); keyUp(Key.DirectionUp)
        }
        compose.waitForIdle()
        assertTrue(bounds(7).top < 160f)
    }
}
