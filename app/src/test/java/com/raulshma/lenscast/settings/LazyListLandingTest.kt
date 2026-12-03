package com.raulshma.lenscast.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.raulshma.lenscast.ui.registerHarnessActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.rules.RuleChain
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * [scrollToItemKey] against a real lazy list several screens long: landing on
 * a key must leave the list exactly where `scrollToItem` puts that item —
 * for an item on the first page, in the middle and near the end — and a key
 * the list doesn't hold must leave it at the top.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LazyListLandingTest {

    private val composeRule: ComposeContentTestRule = createComposeRule()

    // The registration must run before the compose rule's activity launch
    // (see [registerHarnessActivity]).
    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(registerHarnessActivity).around(composeRule)

    private val listState = LazyListState()

    /** The composition's own scope: its frame clock is what a landing waits on. */
    private var compositionScope: CoroutineScope? = null

    /** Taller than a third of the screen, so every page holds two or three items. */
    private val itemHeight = 200.dp
    private val itemCount = 40
    private val keyed = listOf(2, 20, 38)

    private fun showList(itemCount: Int = this.itemCount) {
        composeRule.setContent {
            compositionScope = rememberCoroutineScope()
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                items((0 until itemCount).toList(), key = { if (it in keyed) "key-$it" else it }) { index ->
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(itemHeight)
                            .testTag("item-$index")
                    )
                }
            }
        }
    }

    /** Runs [block] from the composition's scope and returns once it has returned. */
    private fun onMain(block: suspend () -> Unit) {
        var running = true
        composeRule.runOnIdle { compositionScope!!.launch { block(); running = false } }
        composeRule.waitUntil(10_000) { !running }
    }

    @Test
    fun `a key on the first page, in the middle and near the end each land like scrollToItem`() {
        showList()

        keyed.forEach { index ->
            onMain { listState.scrollToItemKey("key-$index") }
            val landed = listState.firstVisibleItemIndex
            composeRule.onNodeWithTag("item-$index").assertIsDisplayed()

            onMain { listState.scrollToItem(index) }
            assertEquals("item $index", listState.firstVisibleItemIndex, landed)
        }
    }

    @Test
    fun `a key the list does not hold leaves it at the top`() {
        showList()
        onMain { listState.scrollToItem(15) }
        composeRule.runOnIdle { assertEquals(15, listState.firstVisibleItemIndex) }

        onMain { listState.scrollToItemKey("no-such-key") }

        composeRule.runOnIdle { assertEquals(0, listState.firstVisibleItemIndex) }
    }

    @Test
    fun `an empty list is no landing at all`() {
        showList(itemCount = 0)

        // Returns, rather than waiting for a layout that never reports items.
        onMain { listState.scrollToItemKey("key-2") }
    }
}
