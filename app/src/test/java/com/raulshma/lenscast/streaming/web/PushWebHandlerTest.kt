package com.raulshma.lenscast.streaming.web

import com.raulshma.lenscast.core.AppJson
import com.raulshma.lenscast.core.push.PushEncryption
import com.raulshma.lenscast.core.push.PushSubscriptionStore
import com.raulshma.lenscast.core.push.PushTargetKind
import com.raulshma.lenscast.core.push.VapidKeys
import com.raulshma.lenscast.streaming.model.PushSubscriptionsResponseDto
import com.raulshma.lenscast.streaming.model.SuccessResponse
import com.raulshma.lenscast.streaming.model.VapidPublicKeyDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The browser push routes' never-executed half: [PushWebHandler.subscribe]
 * and [PushWebHandler.vapidPublicKey] (UnifiedPushWebHandlerTest covered
 * only list/unsubscribe). Real store and real generated VAPID keys, distinct
 * sentinel values per field so an endpoint/p256dh/auth argument swap cannot
 * pass. The key material is shape-valid fake, not arbitrary strings: the
 * store validates admission (a 65-byte 0x04-prefixed point and a 16-byte
 * auth secret — [com.raulshma.lenscast.core.push.PushSubscriptionPolicy]).
 */
class PushWebHandlerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var vapidKeys: VapidKeys

    private val endpoint = "https://push.example/abc"
    private val p256dh = PushEncryption.base64Url(
        byteArrayOf(0x04) + ByteArray(64) { index -> (0x11 + index).toByte() },
    )
    private val auth = PushEncryption.base64Url(
        ByteArray(16) { index -> (0xA1 + index).toByte() },
    )
    private val labels = listOf("distinct-browser-label-a", "distinct-browser-label-b")
    private val nowMs = 1_788_825_600_424L

    private val successAdapter = AppJson.moshi.adapter(SuccessResponse::class.java)
    private val listAdapter = AppJson.moshi.adapter(PushSubscriptionsResponseDto::class.java)
    private val vapidAdapter = AppJson.moshi.adapter(VapidPublicKeyDto::class.java)

    @Before
    fun setUp() {
        vapidKeys = VapidKeys.loadOrCreate(File(tmp.root, "vapid.key"))
    }

    private fun store() = PushSubscriptionStore(File(tmp.root, "push.json"))

    private fun handler(store: PushSubscriptionStore) = PushWebHandler(
        subscriptions = store,
        vapidKeys = vapidKeys,
        nowMs = { nowMs },
    )

    private fun subscribeRequest(): String =
        AppJson.moshi.adapter(PushWebHandler.SubscribeRequest::class.java).toJson(
            PushWebHandler.SubscribeRequest(
                endpoint = endpoint,
                p256dh = p256dh,
                auth = auth,
                labels = labels,
            ),
        )

    @Test
    fun `subscribe stores endpoint keys labels and timestamp exactly`() {
        val subscriptions = store()
        val handler = handler(subscriptions)

        val response = successAdapter.fromJson(handler.subscribe(subscribeRequest()))!!
        assertTrue(response.success)

        val stored = subscriptions.all().single()
        assertEquals(1, subscriptions.count())
        assertEquals(PushTargetKind.BROWSER, stored.targetKind)
        assertEquals(endpoint, stored.endpoint)
        assertEquals(p256dh, stored.p256dh)
        assertEquals(auth, stored.auth)
        assertEquals(labels, stored.labels)
        assertEquals(nowMs, stored.createdAtMs)

        val json = handler.list()
        val list = listAdapter.fromJson(json)!!
        assertEquals(1, list.count)
        val listed = list.subscriptions.single()
        assertEquals(endpoint, listed.endpoint)
        assertEquals(nowMs, listed.createdAtMs)
        assertFalse("the list redacted endpoint leaked the p256dh", json.contains(p256dh))
        assertFalse("the list redacted endpoint leaked the auth secret", json.contains(auth))
    }

    @Test
    fun `vapidPublicKey returns the provider key exactly`() {
        val handler = handler(store())

        val dto = vapidAdapter.fromJson(handler.vapidPublicKey())!!

        assertEquals(vapidKeys.publicKeyBase64Url(), dto.publicKey)
    }
}
