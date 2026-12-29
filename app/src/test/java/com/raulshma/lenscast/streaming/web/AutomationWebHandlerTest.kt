package com.raulshma.lenscast.streaming.web

import android.app.Application
import com.raulshma.lenscast.automation.AutomationTestController
import com.raulshma.lenscast.automation.schedule.AutomationFireJournal
import com.raulshma.lenscast.automation.schedule.AutomationRule
import com.raulshma.lenscast.automation.schedule.AutomationRuleJson
import com.raulshma.lenscast.automation.schedule.AutomationSchedulePolicy
import com.raulshma.lenscast.automation.schedule.MissedRunPolicy
import com.raulshma.lenscast.contracttest.stringAnyMapAdapter
import com.raulshma.lenscast.data.SettingsDataStore
import com.raulshma.lenscast.streaming.model.AutomationStateDto
import io.mockk.every
import io.mockk.mockk
import java.util.TimeZone
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Robolectric pass over the REAL [AutomationWebHandler] against the REAL
 * [SettingsDataStore] (Preferences DataStore on a per-test temp dir): the PUT
 * contract the web dashboard depends on.
 *
 * **The regression this pins:** a rule saved through the API used to persist
 * without an id — the store decode minted an ephemeral identity on every
 * read, so the fire journal keyed entries on ids that vanished at the next
 * decode, the dedupe/cooldown guarantees collapsed, and the PUT response
 * could echo the pre-write rules (the flows re-decode on a collector's beat
 * after the save lands). The handler now mints blank wire ids at the
 * boundary (the in-app save path's convention) and both routes answer from a
 * fresh disk read.
 *
 * **Covered here** (all real code paths): blank-id minting, the sanitizer's
 * clamps as the client sees them, PUT answering with exactly what a
 * subsequent GET reads (same ids — the freshness contract), explicit ids
 * surviving a re-save, the persisted JSON carrying an id per rule (the store
 * invariant, asserted through the handler here and at the codec level
 * in SettingsDataStoreAutomationPrefsTest), GET exposing the fire
 * journal as a decoded `lastFiredAt` per rule (null until a fire is
 * recorded; both journal value kinds decode through
 * AutomationSchedulePolicy.decodeOccurrenceKey); both GET and PUT carry
 * the Automation Test controller's armed rule id as `testArmedRuleId`
 * (the sentinel while armed, null while unarmed or no controller is
 * wired); GET emits a non-null id for every rule (a null id never
 * serializes on the read side); and a client-echoed `lastFiredAt` in a
 * PUT body never survives the save (the read-only transport decoration,
 * stripped by the sanitizer).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = AutomationWebHandlerTest.PlainApplication::class)
class AutomationWebHandlerTest {

    class PlainApplication : Application()

    private lateinit var handler: AutomationWebHandler

    private lateinit var store: SettingsDataStore

    // Tracked share-in scope (cancelled in tearDown): an untracked scope
    // leaks this store's eager collectors onto the singleton DataStore
    // for the whole JVM run.
    private lateinit var shareScope: CoroutineScope

    private lateinit var journal: AutomationFireJournal

    // The rule graph's adapters ride AutomationRuleJson (the vocabulary
    // enums' wire-id adapters) exactly like the handler's own adapters —
    // plain AppJson would emit enum NAMES, not the canonical wire ids.
    private val stateAdapter = AutomationRuleJson.moshi.adapter(AutomationStateDto::class.java)

    @Before
    fun setUp() {
        journal = AutomationFireJournal(RuntimeEnvironment.getApplication())
        // One store instance shared by every handler in a test: a second
        // SettingsDataStore over the same DataStore file would be a second
        // active DataStore for it.
        shareScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        store = SettingsDataStore(RuntimeEnvironment.getApplication(), shareScope)
        handler = AutomationWebHandler(store, journal)
    }

    @After
    fun tearDown() {
        shareScope.cancel()
    }

    /**
     * A handler wired with a fake Automation Test controller whose
     * `armedRuleId` flow holds [armedRuleId] — the harness pattern from
     * `LocalAutomationSourceTest` (a relaxed mockk whose armed flow is
     * stubbed). The handler's only read of the controller is that flow's
     * current value, on both the GET and the PUT path.
     */
    private fun handlerWithTestController(armedRuleId: StateFlow<String?>): AutomationWebHandler {
        val testController = mockk<AutomationTestController>(relaxed = true)
        every { testController.armedRuleId } returns armedRuleId
        return AutomationWebHandler(store, journal, testController)
    }

    private fun putOneRule(id: String = "", target: AutomationWebHandler = handler): AutomationStateDto = runBlocking {
        stateAdapter.fromJson(
            target.put(
                // One deliberately invalid rule: blank id, unknown trigger,
                // unknown condition/action, out-of-bounds fields — and an
                // unknown missed-run policy with an out-of-span window.
                """{"enabled":true,"rules":[{"id":"$id","name":"Probe","enabled":true,""" +
                    """"triggerType":"not_a_trigger","minuteOfDay":2500,"daysMask":0,""" +
                    """"conditions":[{"type":"nope"}],"cooldownSeconds":-5,""" +
                    """"missedRunPolicy":"fire_anyway","missedWindowMinutes":99999,"actions":[""" +
                    """{"type":"torch","params":{"enabled":"true","strength":"99"}},{"type":"nope"}]}]}""",
            ),
        )!!
    }

    @Test
    fun `put mints ids clamps fields and answers with the persisted truth`() = runBlocking {
        val response = putOneRule()
        val rule = response.rules.single()

        // The wire's blank id minted into a real UUID...
        UUID.fromString(requireNotNull(rule.id))
        // ...the clamps applied as the client sees them...
        assertEquals(1_439, rule.minuteOfDay)
        assertEquals(1, rule.daysMask)
        assertEquals(0, rule.cooldownSeconds)
        // ...the unknown missed-run policy folded to the historical default
        // and the window clamped into its span...
        assertEquals(MissedRunPolicy.CATCH_UP, rule.missedRunPolicy)
        assertEquals(1_440, rule.missedWindowMinutes)
        assertEquals(listOf("torch"), rule.actions.map { it.type })
        assertEquals("8", rule.actions.single().params["strength"])
        assertTrue(response.enabled)
        // ...and the answer IS the disk state: a fresh GET reads the same id.
        assertEquals(listOf(rule.id), stateAdapter.fromJson(handler.get())!!.rules.map { it.id })
    }

    @Test
    fun `put round-trips a valid missed-run policy through the disk`() = runBlocking {
        val body = """{"enabled":true,"rules":[{"id":"","name":"Strict","enabled":true,""" +
            """"triggerType":"time_of_day","minuteOfDay":420,"daysMask":127,""" +
            """"missedRunPolicy":"window","missedWindowMinutes":45,""" +
            """"actions":[{"type":"torch","params":{"enabled":"true"}}]}]}"""
        val response = stateAdapter.fromJson(handler.put(body))!!
        assertEquals(MissedRunPolicy.WINDOW, response.rules.single().missedRunPolicy)
        assertEquals(45, response.rules.single().missedWindowMinutes)
        // The GET agrees — the persisted shape, not just the response.
        val fresh = stateAdapter.fromJson(handler.get())!!.rules.single()
        assertEquals(MissedRunPolicy.WINDOW, fresh.missedRunPolicy)
        assertEquals(45, fresh.missedWindowMinutes)
    }

    @Test
    fun `put with a blank id keeps the identity stable across re-saves and reads`() = runBlocking {
        val first = requireNotNull(putOneRule().rules.single().id)
        // The dashboard's edit flow: echo the id the device minted back on
        // the next save. The id must survive — a new one would orphan the
        // rule's fire-journal entries.
        val second = putOneRule(id = first).rules.single().id
        assertEquals(first, second)
        assertEquals(first, stateAdapter.fromJson(handler.get())!!.rules.single().id)
    }

    @Test
    fun `put answers with the new rules even when the flows lag the write`() = runBlocking {
        // Prime the flows with one rule, then replace the list wholesale.
        val first = putOneRule().rules.single().id
        val body = """{"enabled":true,"rules":[{"id":"","name":"Second","enabled":true,""" +
            """"actions":[{"type":"torch","params":{"enabled":"true"}}]}]}"""
        val response = stateAdapter.fromJson(handler.put(body))!!
        // The response is a disk read taken after the save: the OLD rule is
        // gone (the wholesale convention) and the new id is minted — no
        // echo of the pre-write list.
        assertEquals(listOf("Second"), response.rules.map { it.name })
        val newId = response.rules.single().id
        UUID.fromString(requireNotNull(newId))
        assertNotEquals(first, newId)
        assertEquals(listOf(newId), stateAdapter.fromJson(handler.get())!!.rules.map { it.id })
    }

    @Test
    fun `get exposes the decoded fire journal as lastFiredAt`() = runBlocking {
        // No journal record yet: the field reads null ("never fired"), which
        // Moshi keeps off the wire.
        val ruleId = requireNotNull(putOneRule().rules.single().id)
        assertNull(stateAdapter.fromJson(handler.get())!!.rules.single().lastFiredAt)

        // An event-kind journal value (epoch millis, ≥ the threshold) passes
        // through unchanged.
        val eventMs = 1_700_000_012_345L
        journal.record(ruleId, eventMs)
        assertEquals(eventMs, stateAdapter.fromJson(handler.get())!!.rules.single().lastFiredAt)

        // A time-occurrence key decodes to its local wall-clock instant —
        // the same decode the UI and the web client see.
        val key = AutomationSchedulePolicy.occurrenceKey(
            AutomationRule(id = ruleId, minuteOfDay = 8 * 60),
            epochDay = 20_000L,
        )
        journal.record(ruleId, key)
        assertEquals(
            AutomationSchedulePolicy.decodeOccurrenceKey(key, TimeZone.getDefault()),
            stateAdapter.fromJson(handler.get())!!.rules.single().lastFiredAt,
        )
    }

    @Test
    fun `get emits an id for every rule — null never serializes`() = runBlocking {
        // Two rules through the real save path (the second via a wholesale
        // replace, both ids minted by the handler), then the RAW GET body:
        // every rule object must carry an "id" key and no id may be null —
        // the disk invariant (the store mints) showing through the wire.
        val first = requireNotNull(putOneRule().rules.single().id)
        val second = requireNotNull(
            stateAdapter.fromJson(
                handler.put(
                    """{"enabled":true,"rules":[""" +
                        """{"id":"$first","name":"Probe","enabled":true,"actions":[{"type":"torch","params":{"enabled":"true"}}]},""" +
                        """{"id":"","name":"Second","enabled":true,"actions":[{"type":"stream","params":{"enabled":"true"}}]}]}""",
                ),
            )!!.rules.last().id,
        )

        val rawGet = handler.get()
        val rulesArray = stringAnyMapAdapter.fromJson(rawGet)!!["rules"] as List<*>
        assertEquals(2, rulesArray.size)
        for (rule in rulesArray) {
            val map = rule as Map<*, *>
            val id = map["id"]
            assertNotNull("a rule serialized without an id key", id)
            assertTrue("a rule serialized a blank id", (id as String).isNotBlank())
        }

        // And the typed read agrees: both ids are non-null persisted truth.
        val ids = stateAdapter.fromJson(rawGet)!!.rules.map { it.id }
        assertEquals(listOf(first, second), ids)
    }

    @Test
    fun `a client-echoed lastFiredAt never survives the save`() = runBlocking {
        // The dashboard echoes the response rule back on edit (including the
        // read-only fire stamp). The stamp is a GET decoration, not
        // configuration: the sanitizer must strip it, and the GET that
        // follows (no journal record for a minted id) answers null — the
        // claimed instant never round-trips.
        val response = stateAdapter.fromJson(
            handler.put(
                """{"enabled":true,"rules":[{"id":"","name":"Smuggler","enabled":true,""" +
                    """"lastFiredAt":1234567890123,""" +
                    """"actions":[{"type":"torch","params":{"enabled":"true"}}]}]}""",
            ),
        )!!
        val ruleId = requireNotNull(response.rules.single().id)
        UUID.fromString(ruleId)
        assertNull("the smuggled lastFiredAt survived the PUT", response.rules.single().lastFiredAt)
        assertNull(stateAdapter.fromJson(handler.get())!!.rules.single().lastFiredAt)

        // Even with a REAL journal record the response shows the decoded
        // journal value, not the client's claimed one.
        val realMs = 1_700_000_000_000L
        journal.record(ruleId, realMs)
        assertEquals(realMs, stateAdapter.fromJson(handler.get())!!.rules.single().lastFiredAt)
    }

    @Test
    fun `get publishes the editor contract — limits groups and icons on every entry`() = runBlocking {
        putOneRule()
        val state = stateAdapter.fromJson(handler.get())!!
        // Limits: present and populated from StreamDefaults.
        assertTrue(state.limits.maxRules > 0)
        assertTrue(state.limits.cooldownPresetSeconds.isNotEmpty())
        assertTrue(state.limits.missedWindowPresetMinutes.isNotEmpty())
        // Catalogs: every entry grouped and badged (the contract test in
        // DtoContractFixtureTest pins the vocabulary membership; here the
        // through-the-wire shapes).
        for (entry in state.catalog) {
            assertTrue(entry.group.isNotBlank())
            assertTrue(entry.icon.isNotBlank())
        }
        for (entry in state.triggers) {
            assertTrue(entry.group.isNotBlank())
            assertTrue(entry.icon.isNotBlank())
        }
        for (entry in state.conditions) {
            assertTrue(entry.group.isNotBlank())
            assertTrue(entry.icon.isNotBlank())
        }
    }

    @Test
    fun `get and put carry the armed test rule id from the test controller`() = runBlocking {
        val sentinel = "rule-armed-xyz"
        val armedHandler = handlerWithTestController(MutableStateFlow<String?>(sentinel))

        // GET — before any save, and on the raw wire — carries the armed id,
        // so a reloaded dashboard re-learns the pending restore.
        val rawGet = armedHandler.get()
        assertEquals(sentinel, stateAdapter.fromJson(rawGet)!!.testArmedRuleId)
        assertTrue(rawGet.contains(""""testArmedRuleId":"$sentinel""""))

        // PUT answers with a fresh disk read built the same way: the armed
        // id rides that response too (dropping the wiring on either path
        // answers null here and fails).
        val putResponse = putOneRule(target = armedHandler)
        assertEquals(sentinel, putResponse.testArmedRuleId)

        // And a subsequent GET still carries it — the save did not clear it.
        assertEquals(sentinel, stateAdapter.fromJson(armedHandler.get())!!.testArmedRuleId)
    }

    @Test
    fun `get and put carry a null testArmedRuleId when nothing is armed`() = runBlocking {
        val unarmedHandler = handlerWithTestController(MutableStateFlow<String?>(null))

        assertNull(stateAdapter.fromJson(unarmedHandler.get())!!.testArmedRuleId)
        assertNull(putOneRule(target = unarmedHandler).testArmedRuleId)
        assertNull(stateAdapter.fromJson(unarmedHandler.get())!!.testArmedRuleId)

        // The default wiring (no test controller at all) answers null too.
        assertNull(stateAdapter.fromJson(handler.get())!!.testArmedRuleId)
    }
}
