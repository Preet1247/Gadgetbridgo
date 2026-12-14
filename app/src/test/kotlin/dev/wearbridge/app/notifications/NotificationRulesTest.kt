package dev.wearbridge.app.notifications

import dev.wearbridge.core.model.NotificationCategory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NotificationRulesTest {
    private val own = "dev.wearbridge.app"

    private fun posted(
        pkg: String = "org.example.chat",
        category: String? = "msg",
        ongoing: Boolean = false,
        summary: Boolean = false,
        localOnly: Boolean = false,
        title: String? = "Alex",
        text: String? = "See you at 6",
        callType: Int? = null,
        fullScreen: Boolean = false,
    ) = PostedNotification("0|$pkg|1|null|10001", pkg, category, ongoing, summary, localOnly, title, text, callType, fullScreen)

    private fun decide(
        n: PostedNotification,
        forwarding: Boolean = true,
        calls: Boolean = true,
        allowed: Boolean? = true,
        allByDefault: Boolean = false,
    ) = NotificationRules.decide(n, own, forwarding, calls, allowed, allByDefault)

    @Test
    fun `forwards an allowed message`() {
        assertEquals(Decision.FORWARD, decide(posted()))
    }

    @Test
    fun `nothing is forwarded while forwarding is off`() {
        assertEquals(Decision.IGNORE, decide(posted(), forwarding = false))
    }

    @Test
    fun `apps are blocked unless allowed, or allowed by default`() {
        assertEquals(Decision.IGNORE, decide(posted(), allowed = false))
        assertEquals(Decision.IGNORE, decide(posted(), allowed = null, allByDefault = false))
        assertEquals(Decision.FORWARD, decide(posted(), allowed = null, allByDefault = true))
        assertEquals(Decision.IGNORE, decide(posted(), allowed = false, allByDefault = true))
    }

    @Test
    fun `own, ongoing, summary, local-only and empty notifications are ignored`() {
        assertEquals(Decision.IGNORE, decide(posted(pkg = own)))
        assertEquals(Decision.IGNORE, decide(posted(ongoing = true)))
        assertEquals(Decision.IGNORE, decide(posted(summary = true)))
        assertEquals(Decision.IGNORE, decide(posted(localOnly = true)))
        assertEquals(Decision.IGNORE, decide(posted(title = " ", text = null)))
    }

    @Test
    fun `incoming calls need call alerts, not message forwarding`() {
        val ringing = posted(pkg = "com.android.dialer", category = "call", callType = 1)
        assertEquals(Decision.INCOMING_CALL, decide(ringing, forwarding = false, allowed = false))
        assertEquals(Decision.IGNORE, decide(ringing, calls = false))
    }

    @Test
    fun `ongoing and outgoing calls are not treated as ringing`() {
        // EXTRA_CALL_TYPE 2 = ongoing, 3 = screening.
        assertFalse(NotificationRules.isIncomingCall(posted(category = "call", callType = 2, fullScreen = true)))
        assertEquals(Decision.IGNORE, decide(posted(category = "call", callType = 2)))
        // Before Android 12 there is no call type: a full-screen intent marks a ringing call.
        assertTrue(NotificationRules.isIncomingCall(posted(category = "call", callType = null, fullScreen = true)))
        assertFalse(NotificationRules.isIncomingCall(posted(category = "call", callType = null, fullScreen = false)))
        assertFalse(NotificationRules.isIncomingCall(posted(category = "msg", callType = 1)))
    }

    @Test
    fun `categories map to wearable categories`() {
        assertEquals(NotificationCategory.MESSAGE, NotificationRules.category(posted(category = "msg")))
        assertEquals(NotificationCategory.EMAIL, NotificationRules.category(posted(category = "email")))
        assertEquals(NotificationCategory.CALENDAR, NotificationRules.category(posted(category = "reminder")))
        assertEquals(NotificationCategory.MISSED_CALL, NotificationRules.category(posted(category = "missed_call")))
        assertEquals(NotificationCategory.GENERIC, NotificationRules.category(posted(category = null)))
    }

    @Test
    fun `wear ids are stable and non-negative`() {
        val keys = listOf("a", "0|x|1|null|1", "Ω".repeat(40), "")
        for (k in keys) {
            val id = NotificationRules.wearId(k)
            assertTrue(id >= 0)
            assertEquals(id, NotificationRules.wearId(k))
        }
    }
}
