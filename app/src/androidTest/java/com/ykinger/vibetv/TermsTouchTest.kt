package com.ykinger.vibetv

import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ykinger.vibetv.ui.TERMS_PREFERENCES
import com.ykinger.vibetv.ui.TERMS_VERSION
import com.ykinger.vibetv.ui.TouchCard
import com.ykinger.vibetv.ui.Button
import com.ykinger.vibetv.ui.PosterCard
import com.ykinger.vibetv.core.ContentKind
import com.ykinger.vibetv.core.ContentRepository
import com.ykinger.vibetv.core.Catalogue
import com.ykinger.vibetv.core.Category
import com.ykinger.vibetv.core.PlaybackSource
import com.ykinger.vibetv.core.Programme
import com.ykinger.vibetv.core.ProviderResult
import com.ykinger.vibetv.core.Season
import com.ykinger.vibetv.core.Title
import com.ykinger.vibetv.ui.ConnectedTvScreen
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.LocalTextStyle
import androidx.tv.material3.Text
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Injects screen taps without Espresso's unsupported API-36 InputManager reflection. */
@RunWith(AndroidJUnit4::class)
class TermsTouchTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val prefs = context.getSharedPreferences(TERMS_PREFERENCES, Context.MODE_PRIVATE)
    private var activity: MainActivity? = null

    @Before fun startOnFirstInstallTerms() {
        check(prefs.edit().remove("accepted_version").remove("accepted_at").commit())
        activity = instrumentation.startActivitySync(
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        ) as MainActivity
        waitFor("Terms of Use")
    }

    @After fun closeTestActivity() {
        activity?.let { instrumentation.runOnMainSync { it.finish() } }
    }

    @Test fun tappingAcceptPersistsConsentAndAdvances() {
        tap("Accept")
        waitUntil { findText(instrumentation.uiAutomation.rootInActiveWindow, "Terms of Use") == null }
        assertEquals(TERMS_VERSION, prefs.getInt("accepted_version", 0))
        assertTrue(prefs.getLong("accepted_at", 0) > 0)
    }

    @Test fun tappingDeclineExitsWithoutSavingConsent() {
        tap("Decline and exit")
        waitUntil { activity?.isDestroyed == true }
        assertFalse(prefs.contains("accepted_version"))
    }

    @Test fun dpadSelectStillAcceptsTerms() {
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        waitUntil { findText(instrumentation.uiAutomation.rootInActiveWindow, "Terms of Use") == null }
        assertEquals(TERMS_VERSION, prefs.getInt("accepted_version", 0))
    }

    @Test fun tappingDemoButtonAfterTermsOpensDemoIntro() {
        tap("Accept")
        waitFor("Explore demo")
        tap("Explore demo")
        waitFor("Explore the demo")
    }

    @Test fun sharedButtonsAndCardsHandleTapsAndDisabledActions() {
        val buttonClicks = AtomicInteger()
        val disabledClicks = AtomicInteger()
        val cardClicks = AtomicInteger()
        val posterClicks = AtomicInteger()
        val activeTextColor = AtomicReference<Color>()
        val disabledTextColor = AtomicReference<Color>()
        instrumentation.runOnMainSync {
            activity!!.setContent {
                MaterialTheme {
                    Column {
                        Button(onClick = { buttonClicks.incrementAndGet() }) {
                            activeTextColor.set(LocalTextStyle.current.color)
                            Text("Enabled action")
                        }
                        Button(onClick = { disabledClicks.incrementAndGet() }, enabled = false) {
                            disabledTextColor.set(LocalContentColor.current)
                            Text("Disabled action")
                        }
                        TouchCard(onClick = { cardClicks.incrementAndGet() }) { Text("Poster tile") }
                        PosterCard(Title("test", "Test movie poster", ContentKind.MOVIE, "test",
                            artworkKey = "mountain"), modifier = Modifier.width(140.dp),
                            onClick = { posterClicks.incrementAndGet() })
                    }
                }
            }
        }
        tap("Enabled action")
        tap("Disabled action")
        tap("Poster tile")
        tap("Test movie poster")
        waitUntil { buttonClicks.get() == 1 && cardClicks.get() == 1 && posterClicks.get() == 1 }
        assertEquals(0, disabledClicks.get())
        assertEquals(Color.White, activeTextColor.get())
        assertEquals(Color(0xFFA3ADB3), disabledTextColor.get())
    }

    @Test fun tappingStartDemoOpensConnectedScreen() {
        tap("Accept")
        tap("Explore demo")
        tap("Start demo")
        waitFor("TV")
    }

    @Test fun swipingLeftMenuRevealsTouchableSettings() {
        tap("Accept")
        tap("Explore demo")
        tap("Start demo")
        waitFor("TV")
        repeat(2) { instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT) }
        waitFor("Search")
        val screen = Rect().also { instrumentation.uiAutomation.rootInActiveWindow.getBoundsInScreen(it) }
        swipe(80f, screen.height() * 0.8f, 80f, screen.height() * 0.2f)
        waitUntil {
            val settings = findText(instrumentation.uiAutomation.rootInActiveWindow, "Settings")
            settings != null && settings.centerY() in 0 until screen.bottom
        }
        // A tap during the inertial scroll is intentionally treated as a stop, not a click.
        SystemClock.sleep(500)
        tap("Settings")
        waitFor("Playlists")
    }

    @Test fun dpadCanReachSettingsBelowPhoneViewport() {
        tap("Accept")
        tap("Explore demo")
        tap("Start demo")
        waitFor("TV")
        repeat(2) { instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT) }
        waitFor("Search")
        repeat(5) { instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN) }
        waitFor("Settings")
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        waitFor("Playlists")
    }

    @Test fun sharedButtonAndCardRemainDpadSelectable() {
        val buttonFocus = FocusRequester()
        val cardFocus = FocusRequester()
        val buttonClicks = AtomicInteger()
        val cardClicks = AtomicInteger()
        instrumentation.runOnMainSync {
            activity!!.setContent {
                MaterialTheme {
                    Column {
                        Button(onClick = { buttonClicks.incrementAndGet() },
                            modifier = Modifier.focusRequester(buttonFocus)) { Text("D-pad action") }
                        TouchCard(onClick = { cardClicks.incrementAndGet() },
                            modifier = Modifier.focusRequester(cardFocus)) { Text("D-pad tile") }
                    }
                }
            }
        }
        waitFor("D-pad tile")
        instrumentation.runOnMainSync { buttonFocus.requestFocus() }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        instrumentation.runOnMainSync { cardFocus.requestFocus() }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        waitUntil { buttonClicks.get() == 1 && cardClicks.get() == 1 }
    }

    @Test fun swipingFromDetailsLeftEdgeReturnsToMovieBrowse() =
        detailSwipeReturnsToBrowse(ContentKind.MOVIE, "Movies", "Movie details")

    @Test fun swipingFromDetailsLeftEdgeReturnsToShowBrowse() =
        detailSwipeReturnsToBrowse(ContentKind.SERIES, "Shows", "Show details")

    private fun detailSwipeReturnsToBrowse(kind: ContentKind, section: String, detail: String) {
        val title = Title("feature", "A Feature", kind, "comedy")
        val repository = object : ContentRepository {
            override suspend fun catalogue() = ProviderResult.Success(
                Catalogue(listOf(Category("comedy", "Comedy")), listOf(title)))
            override suspend fun details(id: String): ProviderResult<Title> = ProviderResult.Unsupported
            override suspend fun seasons(seriesId: String): ProviderResult<List<Season>> =
                ProviderResult.Unsupported
            override suspend fun programmes(channelId: String): ProviderResult<List<Programme>> =
                ProviderResult.Unsupported
            override suspend fun resolve(id: String): ProviderResult<PlaybackSource> =
                ProviderResult.Unsupported
        }
        instrumentation.runOnMainSync {
            activity!!.setContent { ConnectedTvScreen(AppContainer(repository)) {} }
        }
        tapDescription(section)
        tap("Comedy")
        waitForDescription("A Feature")
        tapDescription("A Feature")
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        val details = waitForDescription(detail)
        val startX = 40f // Physical left edge, outside the details column's padding.
        val y = details.centerY().toFloat()
        swipe(startX, y, startX + 650f, y)
        try {
            waitUntil { findDescription(instrumentation.uiAutomation.rootInActiveWindow, detail) == null }
        } catch (error: IllegalStateException) {
            throw AssertionError("Swipe did not return: details=$details startX=$startX y=$y", error)
        }
        waitFor("Comedy")
    }

    private fun tap(label: String) {
        tapBounds(waitFor(label))
    }

    private fun tapDescription(label: String) {
        tapBounds(waitForDescription(label))
    }

    private fun tapBounds(bounds: Rect) {
        val x = bounds.exactCenterX()
        val y = bounds.exactCenterY()
        val automation = instrumentation.uiAutomation
        val time = SystemClock.uptimeMillis()
        listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP).forEach { action ->
            val event = MotionEvent.obtain(time, SystemClock.uptimeMillis(), action, x, y, 0).apply {
                source = InputDevice.SOURCE_TOUCHSCREEN
            }
            try {
                assertTrue(automation.injectInputEvent(event, true))
            } finally {
                event.recycle()
            }
        }
    }

    private fun swipe(x1: Float, y1: Float, x2: Float, y2: Float) {
        val automation = instrumentation.uiAutomation
        val start = SystemClock.uptimeMillis()
        for (step in 0..12) {
            val action = when (step) {
                0 -> MotionEvent.ACTION_DOWN
                12 -> MotionEvent.ACTION_UP
                else -> MotionEvent.ACTION_MOVE
            }
            val event = MotionEvent.obtain(start, start + step * 20L, action,
                x1 + (x2 - x1) * step / 12f, y1 + (y2 - y1) * step / 12f, 0).apply {
                source = InputDevice.SOURCE_TOUCHSCREEN
            }
            try { assertTrue(automation.injectInputEvent(event, true)) } finally { event.recycle() }
        }
    }

    private fun waitFor(label: String): Rect {
        var result: Rect? = null
        waitUntil {
            result = findText(instrumentation.uiAutomation.rootInActiveWindow, label)
            result != null
        }
        return requireNotNull(result)
    }

    private fun waitForDescription(label: String): Rect {
        var result: Rect? = null
        waitUntil {
            result = findDescription(instrumentation.uiAutomation.rootInActiveWindow, label)
            result != null
        }
        return requireNotNull(result)
    }

    private fun findDescription(node: AccessibilityNodeInfo?, label: String): Rect? {
        if (node == null) return null
        if (node.contentDescription?.toString() == label)
            return Rect().also(node::getBoundsInScreen)
        for (index in 0 until node.childCount) {
            findDescription(node.getChild(index), label)?.let { return it }
        }
        return null
    }

    private fun findText(node: AccessibilityNodeInfo?, label: String): Rect? {
        if (node == null) return null
        if (node.text?.toString() == label) {
            return Rect().also(node::getBoundsInScreen)
        }
        for (index in 0 until node.childCount) {
            findText(node.getChild(index), label)?.let { return it }
        }
        return null
    }

    private fun waitUntil(condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            SystemClock.sleep(100)
        }
        error("Timed out waiting for screen transition")
    }
}
