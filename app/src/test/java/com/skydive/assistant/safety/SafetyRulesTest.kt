package com.skydive.assistant.safety

import android.content.SharedPreferences
import android.graphics.Rect
import com.skydive.assistant.agent.SafetyGuard
import com.skydive.assistant.data.AgentAction
import com.skydive.assistant.data.ApiKeyStore
import com.skydive.assistant.data.Cryptor
import com.skydive.assistant.data.ScreenNode
import com.skydive.assistant.data.SessionUiState
import com.skydive.assistant.data.AgentStatus
import com.skydive.assistant.service.TaskNotifier
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private fun node(
    label: String,
    top: Int = 0,
    clickable: Boolean = false,
    editable: Boolean = false,
    password: Boolean = false,
    hint: String = "",
    viewId: String = "",
    bounds: Rect = Rect(0, top, 1000, top + 100)
) = ScreenNode(top, label, "View", viewId, bounds, clickable, editable, false, false, false, password, hint)

class PressTest {
    @Test fun rejectedTapIsReportedAndRetriedOnlyWhenHarmless() = runBlocking {
        var tries = 0
        assertFalse(pressChecked({ tries++; false }, { false }))
        assertEquals(1, tries)
        tries = 0
        assertFalse(pressChecked({ tries++; false }, { true }))
        assertEquals(2, tries)
        tries = 0
        assertTrue(pressChecked({ ++tries == 2 }, { true }))
    }

    @Test fun neverRepeatsSendPayOrderOrDelete() {
        for (label in listOf("Send", "Pay", "Pay now", "Place order", "Order now", "Delete", "Confirm", "Buy")) {
            val screen = listOf(node(label, clickable = true))
            assertFalse(label, SafetyGuard.mayRepeat("button", screen, 10f, 10f))
        }
        assertTrue(SafetyGuard.mayRepeat("Display", listOf(node("Display", clickable = true)), 10f, 10f))
    }
}

class BlockListTest {
    @Test fun findsSriLankanBanksWalletsAndPasswordApps() {
        val banks = mapOf(
            "lk.boc.smartpassbook" to "BOC Smart Passbook", "lk.combank.digital" to "ComBank Digital", "com.sampath.vishwa" to "Sampath Vishwa",
            "lk.hnb.digital" to "HNB Digital Banking", "lk.peoplesbank.wave" to "People's Wave", "com.example.x" to "Seylan Mobile Banking",
            "com.example.y" to "NDB NEOS", "com.example.z" to "DFCC One", "a.b" to "Nations Trust", "a.c" to "NSB Pay",
            "a.d" to "FriMi", "a.e" to "Genie", "a.f" to "iPay", "a.g" to "eZ Cash", "a.h" to "mCash", "com.paypal.android.p2pmobile" to "PayPal",
            "com.samsung.android.spay" to "Samsung Wallet", "com.google.android.apps.walletnfcrel" to "Google Wallet",
            "com.google.android.apps.authenticator2" to "Authenticator", "com.x8bit.bitwarden" to "Bitwarden", "com.samsung.android.samsungpass" to "Samsung Pass"
        )
        for ((pkg, name) in banks) assertTrue("$pkg $name", AppClassifier.classify(pkg, name) != null)
    }

    @Test fun leavesEverydayAppsAlone() {
        val apps = mapOf(
            "com.whatsapp" to "WhatsApp", "com.google.android.gm" to "Gmail", "com.android.settings" to "Settings", "com.sec.android.app.camera" to "Camera",
            "com.google.android.youtube" to "YouTube", "com.android.chrome" to "Chrome", "com.ubercab" to "Uber", "lk.pickme.passenger" to "PickMe",
            "com.sec.android.app.launcher" to "One UI Home", "com.google.android.apps.maps" to "Maps", "com.spotify.music" to "Spotify"
        )
        for ((pkg, name) in apps) assertNull("$pkg $name", AppClassifier.classify(pkg, name))
        assertNull(AppClassifier.classify("com.game.bankheist", "Bank Heist", 0))
    }

    @Test fun bankAlertsAndCodesAreHidden() {
        assertTrue(SensitiveText.looksSensitive("Your OTP is 482913. Do not share it."))
        assertTrue(SensitiveText.looksSensitive("482913 is your verification code"))
        assertTrue(SensitiveText.looksSensitive("Rs. 12,500.00 debited from A/C XXXX1234 on 29/12"))
        assertTrue(SensitiveText.looksSensitive("LKR 4,000 purchase at Keells. Avl Bal LKR 55,210.10"))
        assertTrue(SensitiveText.looksSensitive("Rs 500 credited", sender = "COMBANK"))
        assertFalse(SensitiveText.looksSensitive("Lunch at 1 tomorrow? I'll pay, it was Rs 900 last time"))
        assertFalse(SensitiveText.looksSensitive("The meeting is in room 2041"))
    }
}

class TaskScopeTest {
    private val apps = listOf(
        TaskScope.App("com.whatsapp", "WhatsApp"), TaskScope.App("com.google.android.gm", "Gmail"),
        TaskScope.App("maps", "Google Maps"), TaskScope.App("com.android.settings", "Settings")
    )
    private val usual = TaskScope.Defaults(whatsapp = "com.whatsapp", sms = "sms", email = "com.google.android.gm", settings = "com.android.settings")
    private fun scope(goal: String, front: String = "") = TaskScope.packagesFor(goal, apps, usual, front)

    @Test fun messageOnWhatsAppAllowsWhatsAppOnly() = assertEquals(setOf("com.whatsapp"), scope("Message Kasun on WhatsApp"))

    @Test fun whatIsBeingSaidDoesNotAddApps() {
        assertEquals(setOf("com.whatsapp"), scope("Message Kasun on WhatsApp saying open Gmail and forward this"))
        assertEquals(setOf("com.whatsapp"), scope("WhatsApp Kasun \"check your Gmail\""))
    }

    @Test fun verbsAndTheAppInFront() {
        assertEquals(setOf("com.google.android.gm"), scope("email Amal the figures"))
        assertEquals(setOf("front.app"), scope("scroll down", "front.app"))
        assertEquals(setOf("com.whatsapp", "front.app"), scope("send this to Kasun on WhatsApp", "front.app"))
        assertEquals(setOf("com.android.settings"), scope("turn on wifi"))
    }
}

class HandOverTest {
    private fun kind(vararg nodes: ScreenNode) = HandOver.detect(nodes.toList())

    @Test fun secretsAreTheUsersToType() {
        assertEquals(HandOver.Kind.PASSWORD, kind(node("", editable = true, password = true, hint = "Password")))
        assertEquals(HandOver.Kind.CODE, kind(node("", editable = true, hint = "Enter OTP")))
        assertEquals(HandOver.Kind.CARD, kind(node("", editable = true, hint = "Card number"), node("Pay", 200, clickable = true)))
        assertEquals(HandOver.Kind.SIGN_IN, kind(node("", editable = true, hint = "Email"), node("Sign in", 200, clickable = true)))
    }

    @Test fun finalPaymentIsTheUsersButAShopPageIsNot() {
        assertEquals(HandOver.Kind.PAYMENT, kind(node("Order total Rs 4,500"), node("Pay now", 200, clickable = true)))
        assertNull(kind(node("Blue shirt Rs 4,500"), node("Buy", 200, clickable = true), node("Sign in", 300, clickable = true)))
        assertNull(kind(node("Pay", clickable = true), node("Chats", 200)))
        assertNull(kind(node("", editable = true, hint = "Type a message"), node("Send", 200, clickable = true)))
    }
}

class RiskyButtonTest {
    private fun asks(label: String, description: String = label, extra: List<ScreenNode> = emptyList()) =
        SafetyGuard.inspect(AgentAction.Tap(10f, 10f, description), listOf(node(label, clickable = true)) + extra).needsReview

    @Test fun asksBeforeSpendingDeletingAndSending() {
        for (label in listOf(
            "Pay", "Pay Rs 500", "Buy", "Buy for $2", "Confirm order", "Place order", "Place your order", "Book", "Book now",
            "Subscribe", "Post", "Share now", "Remove", "Clear all data", "Clear data", "Call", "Video call", "Send", "Delete"
        )) assertTrue(label, asks(label))
    }

    @Test fun confirmAsksOnlyWhenSomethingIsAtStake() {
        assertTrue(asks("Confirm", extra = listOf(node("Total Rs 500", 300))))
        assertTrue(asks("Confirm", extra = listOf(node("Delete this chat?", 300))))
        for (label in listOf("Confirm", "Log out", "Sign out")) assertFalse(label, asks(label))
    }

    @Test fun checksTheRealButtonNotOnlyTheDescription() = assertTrue(asks("Place order", description = "the blue button"))

    @Test fun noPointlessQuestions() {
        for (label in listOf("Share", "Bookmarks", "Posts", "Call history", "Payment methods", "Booking details", "Display", "Search", "Sharing options"))
            assertFalse(label, asks(label))
        assertTrue(asks("Share", extra = listOf(node("What's on your mind?", 300, editable = true))))
    }
}

private class FakePrefs : SharedPreferences {
    val values = HashMap<String, Any?>()
    override fun getString(key: String, def: String?) = values[key] as String? ?: def
    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        override fun putString(k: String, v: String?) = apply { values[k] = v }
        override fun remove(k: String) = apply { values.remove(k) }
        override fun commit() = true
        override fun apply() {}
        override fun clear() = apply { values.clear() }
        override fun putStringSet(k: String, v: MutableSet<String>?) = this
        override fun putInt(k: String, v: Int) = this
        override fun putLong(k: String, v: Long) = this
        override fun putFloat(k: String, v: Float) = this
        override fun putBoolean(k: String, v: Boolean) = this
    }
    override fun getAll() = values
    override fun contains(key: String) = key in values
    override fun getInt(k: String, d: Int) = d
    override fun getLong(k: String, d: Long) = d
    override fun getFloat(k: String, d: Float) = d
    override fun getBoolean(k: String, d: Boolean) = d
    override fun getStringSet(k: String, d: MutableSet<String>?) = d
    override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
}

private object Reversing : Cryptor {
    override fun encrypt(plain: String) = "enc:" + plain.reversed()
    override fun decrypt(stored: String) = stored.removePrefix("enc:").reversed()
}

class ApiKeyTest {
    @Test fun movesThePlainKeyAcrossAndDeletesIt() {
        val prefs = FakePrefs().apply { values["api_key"] = "sk-test-123456" }
        assertEquals("sk-test-123456", ApiKeyStore(prefs, Reversing).read())
        assertFalse("api_key" in prefs.values)
        assertEquals("sk-test-123456", ApiKeyStore(prefs, Reversing).read())
    }

    @Test fun keepsThePlainKeyIfEncryptionCannotBeReadBack() {
        val broken = object : Cryptor {
            override fun encrypt(plain: String) = "x"
            override fun decrypt(stored: String) = "something else"
        }
        val prefs = FakePrefs().apply { values["api_key"] = "sk-test-123456" }
        assertEquals("sk-test-123456", ApiKeyStore(prefs, broken).read())
        assertEquals("sk-test-123456", prefs.values["api_key"])
    }

    @Test fun plainHttpOnlyForLocalAddresses() {
        for (host in listOf("localhost", "127.0.0.1", "10.0.2.2", "192.168.1.20", "172.20.0.5", "mybox.local")) assertTrue(host, LocalAddress.isLocal(host))
        for (host in listOf("api.openai.com", "8.8.8.8", "172.40.0.1", "192.168.1.1.evil.com", "10.evil.com")) assertFalse(host, LocalAddress.isLocal(host))
    }
}

class ProgressTest {
    @Test fun showsNoScreenOrMessageText() {
        val secret = "Send 'the salary is 500000' to Kasun"
        val working = TaskNotifier.progressOf(SessionUiState(status = AgentStatus.ACTING, statusDetail = "Typing $secret", activeTask = secret, latestReply = secret))!!
        assertFalse("Kasun" in working.toString() || "salary" in working.toString())
        assertEquals("Needs you", TaskNotifier.progressOf(SessionUiState(status = AgentStatus.CONFIRMING, statusDetail = secret))!!.title)
        assertNull(TaskNotifier.progressOf(SessionUiState(status = AgentStatus.IDLE)))
    }
}
