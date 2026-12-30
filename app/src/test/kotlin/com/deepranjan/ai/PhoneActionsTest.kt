package com.deepranjan.ai

import android.app.Notification
import android.app.PendingIntent
import android.app.Person
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Process
import android.service.notification.StatusBarNotification
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.deepranjan.ai.agent.ContactsSource
import com.deepranjan.ai.agent.IncomingMessage
import com.deepranjan.ai.agent.MailComposer
import com.deepranjan.ai.agent.MessageInbox
import com.deepranjan.ai.agent.MessageSource
import com.deepranjan.ai.agent.PhoneDialer
import com.deepranjan.ai.core.agent.ContactEntry
import com.deepranjan.ai.data.peopleMap
import com.deepranjan.ai.voice.VoiceTurn
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** The phone, replaced by recorders: what would have been dialled, sent or opened. */
private class FakePhone : ContactsSource, PhoneDialer, MessageSource, MailComposer {
    var contactsAllowed = true; var callsAllowed = true; var messagesAllowed = true
    val people = mutableListOf(
        ContactEntry("Papa", listOf("+911111111111")), ContactEntry("Sharma Ji", listOf("+913333333333")),
        ContactEntry("Verma Traders", listOf("+915555555555"), listOf("accounts@vermatraders.example")),
        ContactEntry("Amit Kumar", listOf("+917777777777")), ContactEntry("Amit Singh", listOf("+918888888888"), listOf("amit.singh@example.com"))
    )
    val dialled = ArrayList<String>()
    val sent = ArrayList<Pair<String, String>>()
    val mails = ArrayList<Triple<String, String, String>>()
    val inbox = ArrayList<IncomingMessage>()
    override fun all() = people
    override fun call(number: String): Boolean { dialled += number; return true }
    override fun recent() = inbox.sortedByDescending { it.time }
    override fun reply(message: IncomingMessage, text: String): Boolean { sent += message.sender to text; return true }
    val written = ArrayList<Triple<String, String, Boolean>>()
    override fun message(number: String, text: String, sms: Boolean): String { written += Triple(number, text, sms); return if (sms) "your SMS app" else "WhatsApp" }
    override fun compose(to: String, subject: String, body: String): Boolean { mails += Triple(to, subject, body); return true }
    // The three "allowed" questions share one name in the interfaces.
    override fun allowed(): Boolean = error("asked through a typed view")
    val asContacts = object : ContactsSource { override fun allowed() = contactsAllowed; override fun all() = people }
    val asDialer = object : PhoneDialer { override fun allowed() = callsAllowed; override fun call(number: String) = this@FakePhone.call(number) }
    val asMessages = object : MessageSource {
        override fun allowed() = messagesAllowed; override fun recent() = this@FakePhone.recent()
        override fun reply(message: IncomingMessage, text: String) = this@FakePhone.reply(message, text)
    }
}

@RunWith(AndroidJUnit4::class)
class PhoneActionsTest {
    private val graph get() = testApp().graph
    private lateinit var phone: FakePhone

    private fun message(sender: String, text: String, minutesAgo: Int = 1, canReply: Boolean = true) = IncomingMessage(
        "k-$sender-$minutesAgo", "com.whatsapp", "WhatsApp", sender, text, System.currentTimeMillis() - minutesAgo * 60_000L, listOf("$sender: $text"), null, canReply)

    @Before fun reset() = runBlocking {
        graph.repo.wipe(); graph.settings.clear()
        phone = FakePhone()
        graph.deviceAgent.apply { contacts = phone.asContacts; dialer = phone.asDialer; messages = phone.asMessages; mail = phone; cancelPending() }
        graph.settings.update { it.copy(phoneActions = true) }
    }

    private fun say(text: String) = runBlocking { graph.assistant.handle(text, viaVoice = true, now = NOW) }

    @Test fun nothingOnThePhoneIsTouchedUntilPhoneActionsAreSwitchedOn() = runBlocking<Unit> {
        graph.settings.update { it.copy(phoneActions = false) }
        phone.inbox += message("Sharma Ji", "Kal aa rahe ho?")
        assertTrue(say("call papa").text.contains("switched off"))
        assertTrue(say("reply him that yes").text.contains("switched off"))
        assertTrue(phone.dialled.isEmpty() && phone.sent.isEmpty() && phone.mails.isEmpty())
        assertFalse("off by default", com.deepranjan.ai.data.AppSettings().phoneActions)
    }

    @Test fun aClearNameIsCalledInHindiEnglishAndHinglish() {
        for (s in listOf("Hey Deep, call to my papa", "पापा को कॉल करो", "papa ko phone lagao")) {
            phone.dialled.clear()
            val r = say(s)
            assertEquals(s, listOf("+911111111111"), phone.dialled)
            assertTrue(r.text.startsWith("Calling Papa") && r.speechHi.contains("कॉल कर रहा हूँ") && !r.needsConfirmation)
        }
        say("शर्मा जी को फोन लगाओ")
        assertEquals("+913333333333", phone.dialled.last())
    }

    @Test fun aNewMessageIsWrittenInTheUsersOwnWordsForThemToSend() {
        val r = say("पापा को मैसेज करो कि मैं और मम्मी आठ बजे आएंगे")
        assertEquals(Triple("+911111111111", "मैं और मम्मी आठ बजे आएंगे", false), phone.written.single())
        assertTrue(r.endsTurn && r.text.contains("Press Send there")); assertTrue(phone.sent.isEmpty())
        // Without the text it asks; "no" drops it.
        val q = say("Sharma ji ko SMS bhejo"); assertTrue(q.needsConfirmation && q.wantsWords)
        say("rate card is ready"); assertEquals(Triple("+913333333333", "rate card is ready", true), phone.written.last())
        say("message papa"); say("नहीं"); assertEquals(2, phone.written.size)
        // An unclear name is asked about, and the text is kept.
        assertTrue(say("send a message to Amit that the meeting is at five").text.contains("Which one?"))
        say("Amit Singh"); assertEquals(Triple("+918888888888", "the meeting is at five", false), phone.written.last())
    }

    @Test fun aLockedPhoneWritesNoMessage() {
        graph.deviceAgent.locked = { true }
        try { assertTrue(say("message papa that I am late").text.startsWith("Unlock")); assertTrue(phone.written.isEmpty()) } finally { graph.deviceAgent.locked = { false } }
    }

    @Test fun severalRequestsInOneSentenceAreAllDone() = runBlocking<Unit> {
        val r = say("call papa and remind me at 4 pm to pay the electricity bill")
        assertEquals(listOf("+911111111111"), phone.dialled); assertEquals(1, graph.repo.allReminders().size)
        assertTrue(r.endsTurn && r.text.contains("Calling Papa") && r.text.contains("I will remind you"))
        val q = say("remind me at 5 pm to lock the shop and call Amit")
        assertTrue("a question is asked, not guessed", q.needsConfirmation); assertEquals(1, phone.dialled.size); assertEquals(2, graph.repo.allReminders().size)
    }

    @Test fun planningACallNeverPlacesOne() = runBlocking<Unit> {
        say("Remind me to call the bank at 4 pm today.")
        say("papa ko call karna hai")
        assertTrue(phone.dialled.isEmpty())
        assertEquals("the reminder is still created", 1, graph.repo.allReminders().size)
    }

    @Test fun anAmbiguousNameIsAskedAboutNotGuessed() {
        val q = say("call Amit")
        assertTrue(q.needsConfirmation && q.text.contains("Amit Kumar") && q.text.contains("Amit Singh"))
        assertTrue(phone.dialled.isEmpty())
        val r = say("Amit Singh")
        assertEquals(listOf("+918888888888"), phone.dialled)
        assertTrue(r.text.contains("Calling Amit Singh"))
        assertTrue("a choice between two people is not remembered as a nickname", runBlocking { graph.settings.get() }.peopleMap().isEmpty())
    }

    @Test fun anUnknownNameIsLearnedOnceAndUsedAfterwards() {
        val q = say("call boss")
        assertTrue(q.needsConfirmation && q.text.contains("do not know who \"boss\" is"))
        assertTrue("a name is wanted, not yes or no", q.wantsWords)
        assertTrue(phone.dialled.isEmpty())
        val r = say("Verma Traders")
        assertEquals(listOf("+915555555555"), phone.dialled)
        assertTrue(r.text.contains("remember that \"boss\" is Verma Traders"))
        assertEquals("Verma Traders", runBlocking { graph.settings.get() }.peopleMap()["boss"])
        phone.dialled.clear()
        assertTrue(say("call boss").text.startsWith("Calling Verma Traders"))
        assertEquals(listOf("+915555555555"), phone.dialled)
        // Someone who is not in the contacts at all: asked, then given up on, nothing dialled.
        phone.dialled.clear()
        say("call Rahul"); say("cancel")
        assertTrue(phone.dialled.isEmpty())
    }

    @Test fun withAskBeforeCallingEveryCallWaitsForYes() = runBlocking<Unit> {
        graph.settings.update { it.copy(askBeforeCalling = true) }
        assertTrue(say("call papa").needsConfirmation)
        assertTrue(phone.dialled.isEmpty())
        say("नहीं")
        assertTrue(phone.dialled.isEmpty())
        say("call papa"); say("हाँ")
        assertEquals(listOf("+911111111111"), phone.dialled)
    }

    @Test fun aReplyIsReadBackAndSentOnlyAfterYes() {
        phone.inbox += message("Sharma Ji", "Kal meeting kitne baje hai?")
        val q = say("Hey Deep reply him that meeting is at five")
        assertTrue(q.needsConfirmation)
        assertTrue("the exact text is shown before anything is sent", q.text.contains("\"meeting is at five\"") && q.text.contains("Sharma Ji"))
        assertTrue("and read aloud", q.speechHi.contains("meeting is at five") && q.speechHi.contains("भेजूँ"))
        assertTrue(phone.sent.isEmpty())

        // Anything that is not yes or no changes the draft; it is asked again.
        val q2 = say("meeting is at six in the evening")
        assertTrue(q2.needsConfirmation && q2.text.contains("\"meeting is at six in the evening\""))
        assertTrue(phone.sent.isEmpty())

        val done = say("ok")
        assertEquals(listOf("Sharma Ji" to "meeting is at six in the evening"), phone.sent)
        assertTrue(done.text.startsWith("Sent to Sharma Ji"))
        // "ok" a second time does not send again.
        say("ok")
        assertEquals(1, phone.sent.size)
    }

    @Test fun aYesThatComesMuchLaterSendsNothing() {
        phone.inbox += message("Sharma Ji", "Kal aa rahe ho?")
        assertTrue(say("reply him that haan aa raha hoon").needsConfirmation)
        graph.deviceAgent.agePending(4 * 60_000L)             // four minutes pass with no answer
        say("yes")
        assertTrue("an old draft is not sent by a late yes", phone.sent.isEmpty())
        say("call papa") ; phone.dialled.clear()
        runBlocking { graph.settings.update { it.copy(askBeforeCalling = true) } }
        say("call papa"); graph.deviceAgent.agePending(4 * 60_000L); say("yes")
        assertTrue("nor is an old call placed", phone.dialled.isEmpty())
    }

    @Test fun aMisheardSoundInFrontOfTheNameDoesNotHideTheContact() {
        // What the speech model wrote for "हे दीप, पापा को कॉल करो" in one measured case.
        assertTrue(say("खेती पापा को कौर करो").text.startsWith("Calling Papa"))
        assertEquals(listOf("+911111111111"), phone.dialled)
    }

    @Test fun sayingNoSendsNothing() {
        phone.inbox += message("Papa", "घर कब आओगे?")
        assertTrue(say("इसको रिप्लाई करो कि मैं आठ बजे तक आ जाऊँगा").text.contains("मैं आठ बजे तक आ जाऊँगा"))
        val r = say("मत भेजो")
        assertTrue(phone.sent.isEmpty() && r.text.contains("nothing was sent"))
        // With no instruction and no language model it asks what to say instead of inventing a reply.
        val q = say("reply him")
        assertTrue(q.needsConfirmation && q.text.contains("What should I answer"))
        say("yes")
        assertTrue("there was nothing to send", phone.sent.isEmpty())
        say("आठ बजे तक"); say("भेज दो")
        assertEquals(listOf("Papa" to "आठ बजे तक"), phone.sent)
    }

    @Test fun theReplyGoesToThePersonNamedAndOnlyWhileItCanStillBeAnswered() {
        phone.inbox += message("Sharma Ji", "Rate card bhej do", minutesAgo = 1)
        phone.inbox += message("Papa", "Call me", minutesAgo = 9)
        assertTrue(say("reply to papa that I will call in ten minutes").text.contains("Papa wrote"))
        say("yes")
        assertEquals(listOf("Papa" to "I will call in ten minutes"), phone.sent)

        phone.inbox.clear(); phone.sent.clear()
        phone.inbox += message("Sharma Ji", "Rate card bhej do", canReply = false)
        assertTrue(say("reply him that ok").text.contains("cannot be answered from here"))
        assertTrue(say("reply to Rahul that ok").text.contains("do not see a recent message from"))
        phone.inbox.clear()
        assertTrue(say("reply him").text.contains("no recent message"))
        assertTrue(phone.sent.isEmpty())
    }

    @Test fun aReplyToAGroupSaysItGoesToTheWholeGroup() {
        phone.inbox += message("Amit Kumar", "Kal sab aa rahe ho?").copy(group = "Sales Team")
        val q = say("reply him that haan")
        assertTrue(q.text.contains("to the whole group \"Sales Team\"") && q.speechHi.contains("Sales Team ग्रुप में"))
        say("no")
        assertTrue(phone.sent.isEmpty())
    }

    @Test fun messagesAreReadAndExplainedOnlyWithNotificationAccess() {
        phone.inbox += message("Verma Traders", "Payment of 45,000 is pending since Monday. Please clear today.")
        val r = say("read my last message")
        assertTrue(r.text.contains("Verma Traders") && r.text.contains("45,000") && r.speechHi.contains("Verma Traders"))
        // No language model is installed in this test: it says so and still shows the message, inventing nothing.
        val a = say("analyse my last message")
        assertTrue(a.text.contains("needs the language model") && a.text.contains("45,000"))
        phone.messagesAllowed = false
        assertTrue(say("read my last message").text.contains("notification access"))
        assertTrue(say("reply him that ok").text.contains("notification access"))
    }

    @Test fun anEmailIsPreparedForTheUserToSendNeverSentByTheApp() {
        val r = say("mail to Verma Traders that the quotation will come on Friday")
        val (to, subject, body) = phone.mails.single()
        assertEquals("accounts@vermatraders.example", to)
        assertTrue(subject.isNotBlank() && body.contains("the quotation will come on Friday"))
        assertTrue(r.text.contains("press Send") && r.text.contains("never send email myself"))
        phone.mails.clear()
        // A contact without an address, and a missing permission, are said plainly.
        assertTrue(say("email Papa about the trip").text.contains("do not know who"))
        say("cancel")
        phone.contactsAllowed = false
        assertTrue(say("email Amit Singh about the invoice").text.contains("permission to read your contacts"))
        assertTrue(phone.mails.isEmpty())
    }

    // ------------------------------------------------------------------ a spoken exchange (assistant button, "Hey Deep")

    /** Runs one exchange with scripted hearing: each entry is what the microphone "hears" next. */
    private fun converse(first: String?, vararg heard: String): Pair<VoiceTurn.State, List<String>> {
        val spoken = ArrayList<String>()
        val queue = ArrayDeque(heard.toList())
        val end = runBlocking {
            VoiceTurn(listen = { queue.removeFirstOrNull() ?: "" }, handle = { said, sentence -> graph.assistant.handle(said, viaVoice = true, now = NOW, onSentence = sentence) },
                speak = { spoken += it }, cancelPending = { graph.deviceAgent.cancelPending() }).run(first)
        }
        return end to spoken
    }

    @Test fun pressSpeakAnswerYes_theWholeExchangeByVoice() {
        phone.inbox += message("Sharma Ji", "Kal aa rahe ho?")
        // Button pressed, request spoken, draft read back, "ओके" spoken.
        val (end, spoken) = converse(null, "इसको रिप्लाई करो कि हाँ आ रहा हूँ", "ओके")
        assertEquals(listOf("Sharma Ji" to "हाँ आ रहा हूँ"), phone.sent)
        assertEquals(VoiceTurn.Phase.DONE, end.phase)
        assertTrue("the draft was read out before sending", spoken.first().contains("हाँ आ रहा हूँ") && spoken.first().contains("भेजूँ"))
        assertTrue(spoken.last().contains("भेज दिया"))
        // A call needs one sentence only.
        val (_, s2) = converse(null, "पापा को कॉल करो")
        assertEquals(listOf("+911111111111"), phone.dialled)
        assertTrue(s2.single().contains("कॉल कर रहा हूँ"))
    }

    @Test fun silenceIsNeverAYes() {
        phone.inbox += message("Sharma Ji", "Kal aa rahe ho?")
        val (end, spoken) = converse("reply him that haan", /* then nothing is heard */ "")
        assertTrue(phone.sent.isEmpty())
        assertTrue(end.answer.contains("nothing was done") && spoken.last().contains("कुछ नहीं किया"))
        assertFalse("the question does not stay open for a later, unrelated yes", graph.deviceAgent.hasPending)
        say("yes")
        assertTrue(phone.sent.isEmpty())
        // Nothing heard at all after the button: it just says so.
        assertTrue(converse(null).first.answer.contains("did not hear"))
        // Endless changes are cut off without sending.
        val (_, _) = converse("reply him that haan", "shorter", "more polite", "add thanks", "in Hindi", "again", "once more")
        assertTrue(phone.sent.isEmpty() && !graph.deviceAgent.hasPending)
    }

    // ------------------------------------------------------------------ real notifications

    private fun chat(sender: String, vararg texts: String, reply: PendingIntent?): Notification {
        val ctx: Context = testApp()
        val me = Person.Builder().setName("Me").build()
        val style = Notification.MessagingStyle(me)
        texts.forEachIndexed { i, t -> style.addMessage(t, 1_000L + i, Person.Builder().setName(sender).build()) }
        val b = Notification.Builder(ctx, "x").setSmallIcon(android.R.drawable.stat_notify_chat).setContentTitle(sender).setContentText(texts.last()).setStyle(style)
        if (reply != null) b.addAction(Notification.Action.Builder(null, "Reply", reply).addRemoteInput(RemoteInput.Builder("reply_text").setLabel("Message").build()).build())
        return b.build()
    }

    @Test fun aChatNotificationIsUnderstoodAndAnsweredThroughItsOwnReplyBox() {
        val ctx: Context = testApp()
        var received: String? = null
        ctx.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) { received = RemoteInput.getResultsFromIntent(i)?.getCharSequence("reply_text")?.toString() }
        }, IntentFilter("test.REPLY"), Context.RECEIVER_NOT_EXPORTED)
        val pi = PendingIntent.getBroadcast(ctx, 1, Intent("test.REPLY").setPackage(ctx.packageName), PendingIntent.FLAG_MUTABLE)

        val n = chat("Sharma Ji", "Namaste", "Kal meeting kitne baje hai?", reply = pi)
        val parsed = MessageInbox.parse("com.whatsapp", "key1", n, 5_000L, "WhatsApp")
        assertNotNull(parsed)
        val m = parsed!!.first
        assertEquals("Sharma Ji", m.sender); assertEquals("Kal meeting kitne baje hai?", m.text)
        assertEquals(listOf("Sharma Ji: Namaste", "Sharma Ji: Kal meeting kitne baje hai?"), m.conversation)
        assertTrue(m.canReply && m.group == null)

        // Things that are not messages are ignored.
        val summary = Notification.Builder(ctx, "x").setSmallIcon(android.R.drawable.stat_notify_chat).setContentTitle("WhatsApp").setContentText("2 new messages")
            .setGroup("g").setGroupSummary(true).build()
        assertNull(MessageInbox.parse("com.whatsapp", "s", summary, 1L, "WhatsApp"))
        val status = Notification.Builder(ctx, "x").setSmallIcon(android.R.drawable.stat_notify_chat).setContentTitle("WhatsApp").setContentText("Checking for new messages").build()
        assertNull(MessageInbox.parse("com.whatsapp", "c", status, 1L, "WhatsApp"))
        assertFalse(MessageInbox.parse("com.whatsapp", "n", chat("Papa", "Hi", reply = null), 1L, "WhatsApp")!!.first.canReply)

        // Through the inbox itself: only apps the user allowed are kept, and the reply travels in the notification's own reply box.
        MessageInbox.init(ctx); MessageInbox.clear()
        fun sbn(pkg: String, key: Int, note: Notification) = StatusBarNotification(pkg, pkg, key, null, Process.myUid(), 0, 0, note, Process.myUserHandle(), 9_000L)
        MessageInbox.allowedApps = setOf("com.whatsapp")
        MessageInbox.accept(sbn("com.some.game", 1, n))
        assertTrue(MessageInbox.recent().isEmpty())
        MessageInbox.accept(sbn("com.whatsapp", 2, n))
        val inInbox = MessageInbox.recent().single()
        assertTrue(MessageInbox.reply(inInbox, "Paanch baje"))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals("Paanch baje", received)
        assertFalse("one notification is answered once", MessageInbox.reply(MessageInbox.recent().single(), "again"))
        // The system shows the same, unchanged notification again (a re-scan): the message stays answered.
        received = null
        MessageInbox.accept(sbn("com.whatsapp", 2, n))
        assertFalse(MessageInbox.recent().single().canReply)
        assertFalse(MessageInbox.reply(MessageInbox.recent().single(), "twice"))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertNull(received)
        // The messenger adds the reply that was just sent to the notification, as the user's own message.
        // That is not a new incoming message: the last message is still theirs, and it stays answered.
        val withMine = Notification.MessagingStyle(Person.Builder().setName("Me").build())
            .addMessage("Kal meeting kitne baje hai?", 1_001L, Person.Builder().setName("Sharma Ji").build())
            .addMessage("Paanch baje", 2_000L, null as Person?)
        val updated = Notification.Builder(ctx, "x").setSmallIcon(android.R.drawable.stat_notify_chat).setContentTitle("Sharma Ji").setStyle(withMine)
            .addAction(Notification.Action.Builder(null, "Reply", pi).addRemoteInput(RemoteInput.Builder("reply_text").build()).build()).build()
        MessageInbox.accept(sbn("com.whatsapp", 2, updated))
        MessageInbox.recent().single().let {
            assertEquals("Kal meeting kitne baje hai?", it.text); assertEquals("Sharma Ji", it.sender)
            assertEquals(listOf("Sharma Ji: Kal meeting kitne baje hai?", "Me: Paanch baje"), it.conversation)
            assertFalse("already answered", it.canReply)
        }
        // A newer message in the same conversation can be answered again.
        val newer = chat("Sharma Ji", "Namaste", "Kal meeting kitne baje hai?", "Aur venue?", reply = pi)
        MessageInbox.accept(sbn("com.whatsapp", 2, newer))
        assertTrue(MessageInbox.recent().single().let { it.canReply && it.text == "Aur venue?" })
        MessageInbox.clear()
    }
}
