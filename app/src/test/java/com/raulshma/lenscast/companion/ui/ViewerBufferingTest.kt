package com.raulshma.lenscast.companion.ui

import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.media3.common.Player
import com.raulshma.lenscast.companion.playback.ViewerPlayback
import com.raulshma.lenscast.companion.playback.ViewerStatus
import com.raulshma.lenscast.ui.registerHarnessActivity
import io.mockk.mockk
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ViewerBufferingTest {
    private val compose = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(registerHarnessActivity).around(compose)

    @Test
    fun briefRebufferKeepsFullscreenButNewPlayerAndErrorsDoNot() {
        val state = mutableStateOf(ViewerPlayback(mockk<Player>()))
        var controls = false
        compose.mainClock.autoAdvance = false
        compose.setContent {
            val show = showPlaybackControls(state.value)
            SideEffect { controls = show }
        }
        fun advance(status: ViewerStatus, ms: Long = 64) {
            state.value = state.value.copy(status = status)
            Snapshot.sendApplyNotifications()
            compose.mainClock.advanceTimeBy(ms)
        }
        advance(ViewerStatus.CONNECTING)
        assertFalse(controls)
        advance(ViewerStatus.PLAYING)
        assertTrue(controls)
        advance(ViewerStatus.CONNECTING, 562)
        assertTrue(controls)
        advance(ViewerStatus.PLAYING, 600)
        assertTrue(controls)
        advance(ViewerStatus.CONNECTING, 800)
        assertFalse(controls)
        advance(ViewerStatus.PLAYING)
        advance(ViewerStatus.CONNECTING)
        advance(ViewerStatus.AUTH)
        assertFalse(controls)
        advance(ViewerStatus.PLAYING)
        state.value = ViewerPlayback(mockk<Player>())
        advance(ViewerStatus.CONNECTING)
        assertFalse(controls)
    }
}
