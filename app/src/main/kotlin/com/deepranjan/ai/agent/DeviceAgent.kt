package com.deepranjan.ai.agent

import com.deepranjan.ai.ai.AiRuntime
import com.deepranjan.ai.ai.AssistantReply
import com.deepranjan.ai.core.agent.Confirmation
import com.deepranjan.ai.core.agent.ContactEntry
import com.deepranjan.ai.core.agent.DeviceCommand
import com.deepranjan.ai.core.agent.DeviceCommandParser
import com.deepranjan.ai.core.agent.NameMatch
import com.deepranjan.ai.core.agent.NameMatcher
import com.deepranjan.ai.core.llm.JsonTools
import com.deepranjan.ai.core.llm.JsonTools.str
import com.deepranjan.ai.core.llm.JsonTools.strList
import com.deepranjan.ai.core.llm.LlmMessage
import com.deepranjan.ai.core.llm.LlmRequest
import com.deepranjan.ai.core.llm.Prompts
import com.deepranjan.ai.data.AppSettings
import com.deepranjan.ai.data.SettingsStore
import com.deepranjan.ai.data.peopleMap
import com.deepranjan.ai.data.withPerson

/** A message that arrived in another app (WhatsApp), as its notification showed it. */
data class IncomingMessage(
    val key: String,
    val app: String,
    val appLabel: String,
    val sender: String,
    val text: String,
    val time: Long,
    /** The latest lines of that conversation, oldest first, each "Name: text". */
    val conversation: List<String>,
    val group: String?,
    /** Whether the notification still offers a reply box, which is the only way an answer can be sent. */
    val canReply: Boolean
)

interface ContactsSource { fun allowed(): Boolean; fun all(): List<ContactEntry> }
interface PhoneDialer { fun allowed(): Boolean; fun call(number: String): Boolean }
interface MessageSource {
    fun allowed(): Boolean
    /** Newest first. */
    fun recent(): List<IncomingMessage>
    fun reply(message: IncomingMessage, text: String): Boolean
}
interface MailComposer {
    /** Opens the phone's mail app with the email filled in. @return false when it could only leave a notification to tap. */
    fun compose(to: String, subject: String, body: String): Boolean

    /** Opens the chat with [number] in WhatsApp (or the SMS app), with [text] written and not sent. @return the app's name; null when no screen could be opened. */
    fun message(number: String, text: String, sms: Boolean): String? = null
}

/**
 * Acts on the phone when the user says so: places calls, answers messages, prepares email.
 *
 * The rules it follows, in code and not left to a model:
 *  - It acts only on an explicit command recognised by [DeviceCommandParser]; the language model
 *    never decides to call or send.
 *  - A message is sent only after its exact text has been shown and read back and the user has
 *    said yes. Any other answer changes the draft or cancels.
 *  - A call is placed without a question only when the name matches exactly one contact clearly;
 *    otherwise it asks. With "ask before calling" it always asks.
 *  - Email is never sent by the app: it is handed to the mail app, filled in, for the user to send.
 *  - The app itself still sends nothing over the network. WhatsApp, the phone app and the mail
 *    app do the sending, exactly as if the user had typed there.
 */
private const val PENDING_TTL_MS = 3 * 60_000L

class DeviceAgent(
    // Replaceable so that tests can stand in for the phone.
    var contacts: ContactsSource,
    var dialer: PhoneDialer,
    var messages: MessageSource,
    var mail: MailComposer,
    private val ai: AiRuntime,
    private val settings: SettingsStore,
    /** Whether the phone is locked: other people's messages are private until it is unlocked. */
    var locked: () -> Boolean = { false }
) {
    private sealed interface Pending {
        data class SendReply(val message: IncomingMessage, val draft: String) : Pending
        /** Whom to write to is known, what to write is not. */
        data class WhatToWrite(val contact: ContactEntry, val sms: Boolean) : Pending
        data class ConfirmCall(val name: String, val number: String) : Pending
        /** The spoken name matched nobody or several people; the next sentence names the contact. */
        data class WhoIs(val spoken: String, val candidates: List<ContactEntry>, val learn: Boolean, val then: DeviceCommand) : Pending
    }
    private var pendingValue: Pending? = null
    private var pendingSince = 0L
    /** A question waits three minutes at most: a "yes" said much later must not send an old draft or place an old call. */
    private var pending: Pending?
        get() = pendingValue?.takeIf { System.currentTimeMillis() - pendingSince < PENDING_TTL_MS }.also { if (it == null) pendingValue = null }
        set(v) { pendingValue = v; pendingSince = System.currentTimeMillis() }
    val hasPending: Boolean get() = pending != null

    /** For tests: make the open question look old. */
    internal fun agePending(ms: Long) { pendingSince -= ms }

    /** @return the answer when [said] was a phone action or the reply to a question about one; null otherwise. */
    /** @param rules whether a new request may be read by the rules; false leaves it to the model, and only the answer to this agent's own question is taken */
    /** @param passOn a name no contact fits is left to the model (when there is one) instead of being asked about */
    suspend fun handle(said: String, rules: Boolean = true, passOn: Boolean = false): AssistantReply? {
        val s = settings.get()
        pending?.let { p -> resolve(p, said, s)?.let { return it } }
        if (!rules) return null
        val cmd = DeviceCommandParser.parse(said) ?: return null
        // A name picked out of the sentence by a rule that fits no contact at all: the rule most likely misread the
        // sentence ("रापीडो बुक करो प्रीमियम हाइड से मेरिल तक" was taken as a person). It goes on to the other rules and
        // the model instead of asking who that is.
        val who = when (cmd) { is DeviceCommand.Call -> cmd.who; is DeviceCommand.Message -> cmd.who; is DeviceCommand.Email -> cmd.who; else -> "" }
        if (passOn && who.isNotBlank() && s.phoneActions && contacts.allowed() && find(who, contacts.all(), s) is Found.None) return null
        return perform(cmd, s, sure = true)
    }

    /**
     * Carries out a command that was understood elsewhere: the model chose it for a request no rule knows.
     * A call it chose is never placed without asking first, whatever the setting: the model may have misread.
     */
    suspend fun run(cmd: DeviceCommand): AssistantReply = perform(cmd, settings.get(), sure = false)

    private suspend fun perform(cmd: DeviceCommand, s: AppSettings, sure: Boolean): AssistantReply {
        pending = null
        if (!s.phoneActions) return AssistantReply(
            "Phone actions are switched off. Turn them on in Settings > Phone actions to let me call, read and answer messages, and prepare email.",
            "${s.planner.userNameHi}, फ़ोन एक्शन अभी बंद हैं। सेटिंग्स में फ़ोन एक्शन चालू कीजिए।")
        // On a locked phone nothing is done in the user's name, calls included: anyone near a locked phone can say the
        // wake words, and a call is placed without asking. "Allow on the lock screen" in Settings changes this.
        if (!s.assistWhenLocked && locked()) return AssistantReply(
            "Unlock the phone first. On a locked phone I do not read or send messages, unless you allow it in Settings > Phone actions > Allow on the lock screen.",
            "${s.planner.userNameHi}, मैसेज के लिए पहले फ़ोन अनलॉक कीजिए।")
        return when (cmd) {
            // A call is placed at once, however the request was understood: the user asked for exactly that ("if I have
            // to tap, it is not right"). Only "Ask before every call" in Settings makes it ask.
            is DeviceCommand.Call -> call(cmd, s)
            is DeviceCommand.Reply -> reply(cmd, s)
            DeviceCommand.ReadLastMessage -> read(s)
            DeviceCommand.AnalyzeLastMessage -> analyse(s)
            is DeviceCommand.Email -> email(cmd, s)
            is DeviceCommand.Message -> newMessage(cmd, s)
        }
    }

    fun cancelPending() { pending = null }

    /** Something the rules understand as a request of its own (the time, a sum, a task, an app to open): never an answer to a question of mine. */
    private fun isAnotherRequest(said: String): Boolean {
        val now = java.time.LocalDateTime.now()
        return com.deepranjan.ai.core.agent.QuickCommandParser.parse(said, now) != null || com.deepranjan.ai.core.assistant.Calculator.answer(said) != null ||
            com.deepranjan.ai.core.assistant.FastPath.parse(said, now) != null || com.deepranjan.ai.core.assistant.Composer.kind(said) != null ||
            com.deepranjan.ai.core.assistant.SeveralRequests.split(said, now) != null
    }

    // ------------------------------------------------------------------ answers to my questions

    private suspend fun resolve(p: Pending, said: String, s: AppSettings): AssistantReply? {
        val hi = s.planner.userNameHi
        val answer = Confirmation.parse(said)
        when (p) {
            is Pending.SendReply -> return when (answer) {
                true -> {
                    pending = null
                    if (p.draft.isBlank()) return AssistantReply("There is nothing to send yet. Tell me what to say.", "$hi, बताइए क्या लिखना है।", true, wantsWords = true).also { pending = p }
                    if (messages.reply(p.message, p.draft)) AssistantReply("Sent to ${p.message.sender} on ${p.message.appLabel}:\n\"${p.draft}\"", "$hi, ${p.message.sender} को जवाब भेज दिया।")
                    else AssistantReply("It could not be sent: the message's notification is no longer there. Open ${p.message.appLabel} to answer.\nThe text was: \"${p.draft}\"",
                        "$hi, जवाब नहीं भेज पाया। ${p.message.appLabel} खोलकर भेजिए।")
                }
                false -> { pending = null; AssistantReply("Okay, nothing was sent.", "$hi, ठीक है, कुछ नहीं भेजा।") }
                null -> {
                    // A new request replaces the question; anything else changes the draft.
                    if (DeviceCommandParser.parse(said) != null || isAnotherRequest(said)) { pending = null; return null }
                    val draft = draft(p.message, said, p.draft, s)
                    askToSend(p.message, draft, s)
                }
            }
            is Pending.WhatToWrite -> {
                pending = null
                if (answer == false) return AssistantReply("Okay, no message.", "$hi, ठीक है, मैसेज नहीं लिखा।")
                // The time, a sum, a task: a request of its own, never the words of the message.
                if (DeviceCommandParser.parse(said) != null || isAnotherRequest(said)) return null
                return write(p.contact, said, p.sms, s)
            }
            is Pending.ConfirmCall -> return when (answer) {
                true -> { pending = null; place(p.name, p.number, s) }
                false -> { pending = null; AssistantReply("Okay, I did not call.", "$hi, ठीक है, कॉल नहीं किया।") }
                null -> { pending = null; null }
            }
            is Pending.WhoIs -> {
                if (answer == false) { pending = null; return AssistantReply("Okay, cancelled.", "$hi, ठीक है, रहने दिया।") }
                if (DeviceCommandParser.parse(said) != null) { pending = null; return null }
                // Only a name answers "who is that?". Anything the rules know as a request of its own is that request,
                // and the question is dropped: left open, it took everything said afterwards for a name.
                if (isAnotherRequest(said)) { pending = null; return null }
                val pool = p.candidates.ifEmpty { contacts.all() }
                val ranked = NameMatcher.rank(said, pool)
                if (ranked.isEmpty()) {
                    // One answer, and the question is over either way.
                    pending = null
                    val words = said.trim().split(Regex("\\s+")).count { it.isNotBlank() }
                    return if (words > 3 || said.contains('?')) null
                    else AssistantReply("I could not find \"$said\" in your contacts, so nothing was done.", "$hi, यह नाम कॉन्टैक्ट में नहीं मिला। मैंने कुछ नहीं किया।")
                }
                val one = NameMatcher.unique(ranked) ?: ranked.singleOrNull()
                    ?: return AssistantReply(
                        if (ranked.isEmpty()) "I could not find \"$said\" in your contacts either. Say the name as it is saved, or say cancel."
                        else "That still fits several contacts: ${ranked.take(4).joinToString(", ") { it.contact.name }}. Say the full name, or say cancel.",
                        "$hi, यह नाम नहीं मिला। कॉन्टैक्ट में जैसा नाम है वैसा बोलिए, या कैंसल बोलिए।", true, wantsWords = true)
                pending = null
                if (p.learn) settings.update { it.withPerson(p.spoken, one.contact.name) }
                val learned = if (p.learn) "I will remember that \"${p.spoken}\" is ${one.contact.name}. " else ""
                val next = when (val t = p.then) {
                    is DeviceCommand.Call -> callContact(one.contact, settings.get(), sure = true)
                    is DeviceCommand.Email -> emailContact(one.contact, t.about, settings.get())
                    is DeviceCommand.Message -> write(one.contact, t.text, t.sms, settings.get())
                    else -> return null
                }
                return next.copy(text = learned + next.text)
            }
        }
    }

    // ------------------------------------------------------------------ people

    private sealed interface Found {
        data class One(val contact: ContactEntry, val sure: Boolean) : Found
        data class Several(val matches: List<NameMatch>) : Found
        data object None : Found
    }

    /** The contact a spoken name means: the user's own name for them first, then the contact list by sound. */
    private fun find(spoken: String, pool: List<ContactEntry>, s: AppSettings): Found {
        val key = NameMatcher.key(spoken)
        val alias = s.peopleMap().entries.firstOrNull { NameMatcher.key(it.key) == key }?.value
        if (alias != null) pool.firstOrNull { it.name.equals(alias, ignoreCase = true) }?.let { return Found.One(it, true) }
        val ranked = NameMatcher.rankLoose(alias ?: spoken, pool)
        NameMatcher.unique(ranked)?.let { return Found.One(it.contact, true) }
        return when {
            ranked.isEmpty() -> Found.None
            ranked.size == 1 -> Found.One(ranked[0].contact, false)
            else -> Found.Several(ranked.take(4))
        }
    }

    private fun needContacts(s: AppSettings) = AssistantReply(
        "I need permission to read your contacts to find people by name. Open Settings > Phone actions and allow Contacts.",
        "${s.planner.userNameHi}, मुझे कॉन्टैक्ट देखने की अनुमति चाहिए। सेटिंग्स में फ़ोन एक्शन खोलकर अनुमति दीजिए।")

    private fun askWho(spoken: String, found: Found, then: DeviceCommand, s: AppSettings, what: String): AssistantReply {
        val hi = s.planner.userNameHi
        return when (found) {
            is Found.Several -> {
                pending = Pending.WhoIs(spoken, found.matches.map { it.contact }, learn = false, then = then)
                AssistantReply("\"$spoken\" fits several contacts: ${found.matches.joinToString(", ") { it.contact.name }}. Which one? Say the full name.",
                    "$hi, इस नाम के कई कॉन्टैक्ट हैं। पूरा नाम बताइए।", true, wantsWords = true)
            }
            else -> {
                pending = Pending.WhoIs(spoken, emptyList(), learn = true, then = then)
                AssistantReply("I do not know who \"$spoken\" is in your contacts$what. Say the name as it is saved and I will remember it, or say cancel.",
                    "$hi, मुझे नहीं पता कॉन्टैक्ट में $spoken किस नाम से है। जैसा नाम सेव है वैसा बोलिए, मैं याद रखूँगा।", true, wantsWords = true)
            }
        }
    }

    // ------------------------------------------------------------------ calls

    private suspend fun call(cmd: DeviceCommand.Call, s: AppSettings): AssistantReply {
        if (!contacts.allowed()) return needContacts(s)
        if (!dialer.allowed()) return AssistantReply("I need permission to place phone calls. Open Settings > Phone actions and allow Phone.",
            "${s.planner.userNameHi}, मुझे कॉल करने की अनुमति चाहिए। सेटिंग्स में फ़ोन एक्शन खोलकर अनुमति दीजिए।")
        val pool = contacts.all().filter { it.phones.isNotEmpty() }
        return when (val f = find(cmd.who, pool, s)) {
            is Found.One -> callContact(f.contact, s, f.sure)
            else -> askWho(cmd.who, f, cmd, s, " with a phone number")
        }
    }

    private fun callContact(c: ContactEntry, s: AppSettings, sure: Boolean): AssistantReply {
        val number = c.phones.firstOrNull() ?: return AssistantReply("${c.name} has no phone number saved.", "${s.planner.userNameHi}, ${c.name} का नंबर सेव नहीं है।")
        // The contact that fits best is called at once, and its name is said (asked for by the user: "कॉल शुभम मर" rightly
        // called "Shubham Meril"). Several that fit equally are asked about before this (askWho): a choice, not a confirmation.
        if (!s.askBeforeCalling) return place(c.name, number, s)
        pending = Pending.ConfirmCall(c.name, number)
        return AssistantReply("Call ${c.name} ($number)? Say yes or no.", "${s.planner.userNameHi}, क्या ${c.name} को कॉल करूँ?", true)
    }

    private fun place(name: String, number: String, s: AppSettings): AssistantReply =
        if (dialer.call(number)) AssistantReply("Calling $name ($number).", "$name को कॉल कर रहा हूँ।", endsTurn = true)
        else AssistantReply("The call to $name could not be started.", "${s.planner.userNameHi}, $name को कॉल नहीं लग पाया।")

    // ------------------------------------------------------------------ messages

    private fun needMessages(s: AppSettings) = AssistantReply(
        "I can only see messages after you allow notification access. Open Settings > Phone actions and allow it for Deepranjan AI.",
        "${s.planner.userNameHi}, मैसेज देखने के लिए नोटिफ़िकेशन एक्सेस चाहिए। सेटिंग्स में फ़ोन एक्शन खोलकर अनुमति दीजिए।")

    private fun latest(from: String, s: AppSettings): IncomingMessage? {
        val all = messages.recent()
        if (from.isBlank()) return all.firstOrNull()
        val key = NameMatcher.key(from)
        val alias = s.peopleMap().entries.firstOrNull { NameMatcher.key(it.key) == key }?.value
        return all.firstOrNull { m -> NameMatcher.score(from, m.sender) >= 0.72 || (alias != null && NameMatcher.score(alias, m.sender) >= 0.72) }
    }

    private fun noMessage(from: String, s: AppSettings) = AssistantReply(
        if (from.isBlank()) "There is no recent message to look at. I can only see messages whose notification is still on the phone."
        else "I do not see a recent message from \"$from\".",
        "${s.planner.userNameHi}, अभी कोई नया मैसेज नहीं दिख रहा।")

    private fun ago(time: Long): String {
        val min = ((System.currentTimeMillis() - time) / 60_000).coerceAtLeast(0)
        return when { min < 1 -> "just now"; min < 60 -> "$min min ago"; min < 1440 -> "${min / 60} h ago"; else -> "${min / 1440} d ago" }
    }

    private fun read(s: AppSettings): AssistantReply {
        if (!messages.allowed()) return needMessages(s)
        val m = latest("", s) ?: return noMessage("", s)
        val where = m.group?.let { " in \"$it\"" }.orEmpty()
        val lines = m.conversation.takeLast(3).joinToString("\n")
        return AssistantReply("Last message, ${m.appLabel}, from ${m.sender}$where, ${ago(m.time)}:\n\n$lines\n\nSay \"reply\" to answer or \"analyse\" to have it explained.",
            "${m.sender} का मैसेज है। ${m.text}")
    }

    private suspend fun reply(cmd: DeviceCommand.Reply, s: AppSettings): AssistantReply {
        if (!messages.allowed()) return needMessages(s)
        val m = latest(cmd.to, s) ?: return noMessage(cmd.to, s)
        if (!m.canReply) return AssistantReply("The message from ${m.sender} cannot be answered from here any more (its notification has no reply box). Open ${m.appLabel} to answer.",
            "${s.planner.userNameHi}, इस मैसेज का जवाब यहाँ से नहीं भेजा जा सकता। ${m.appLabel} खोलिए।")
        return askToSend(m, draft(m, cmd.instruction, "", s), s)
    }

    /** The reply text: written by the model when one is installed, otherwise exactly what the user dictated. */
    private suspend fun draft(m: IncomingMessage, instruction: String, previous: String, s: AppSettings): String {
        if (!ai.llmAvailable()) return instruction.trim()
        val out = ai.withLlm("Writing the reply") { llm ->
            llm.generate(LlmRequest(listOf(LlmMessage.system(Prompts.replySystem(s.planner.userName)),
                LlmMessage.user(Prompts.replyUser(m.sender, m.conversation.takeLast(6), instruction, previous))),
                maxTokens = 160, temperature = 0.3f, jsonSchema = Prompts.messageReplySchema)).text
        }
        return JsonTools.firstObject(out)?.str("reply").orEmpty().trim().trim('"', '\u201C', '\u201D').ifBlank { instruction.trim() }
    }

    private fun askToSend(m: IncomingMessage, draft: String, s: AppSettings): AssistantReply {
        val hi = s.planner.userNameHi
        pending = Pending.SendReply(m, draft)
        if (draft.isBlank()) return AssistantReply(
            "${m.sender} wrote: \"${m.text}\"\n\nWhat should I answer? Tell me the reply in your words (no language model is installed, so I cannot write it for you).",
            "$hi, ${m.sender} को क्या जवाब दूँ? बताइए।", true, wantsWords = true)
        // A reply to a group message goes to everyone in the group: say so before asking.
        val where = m.group?.let { " to the whole group \"$it\"" }.orEmpty()
        val whereHi = m.group?.let { "$it ग्रुप में " }.orEmpty()
        return AssistantReply("${m.sender} wrote: \"${m.text}\"\n\nMy reply on ${m.appLabel}$where:\n\n\"$draft\"\n\nSend it? Say yes to send, no to cancel, or tell me what to change.",
            "$hi, ${whereHi}${m.sender} को यह जवाब भेजूँ? $draft", true)
    }

    private suspend fun analyse(s: AppSettings): AssistantReply {
        if (!messages.allowed()) return needMessages(s)
        val m = latest("", s) ?: return noMessage("", s)
        val hi = s.planner.userNameHi
        if (!ai.llmAvailable()) return AssistantReply(
            "Analysing a message needs the language model (Settings > AI models). The message from ${m.sender} is:\n\n${m.conversation.takeLast(3).joinToString("\n")}",
            "$hi, विश्लेषण के लिए एआई मॉडल चाहिए। ${m.sender} का मैसेज है: ${m.text}")
        val out = ai.withLlm("Reading the message") { llm ->
            llm.generate(LlmRequest(listOf(LlmMessage.system(Prompts.messageAnalysisSystem(s.planner.userName, hi)),
                LlmMessage.user(Prompts.messageAnalysisUser(m.sender, m.conversation.takeLast(6)))),
                maxTokens = 420, temperature = 0.2f, jsonSchema = Prompts.messageAnalysisSchema)).text
        }
        val o = JsonTools.firstObject(out) ?: return AssistantReply("I could not analyse the message. It says:\n\n${m.text}", "$hi, मैं इस मैसेज का विश्लेषण नहीं कर पाया।")
        val checks = o.strList("points_to_check").filter { it.isNotBlank() }
        val text = buildString {
            append("Message from ${m.sender} on ${m.appLabel}, ${ago(m.time)}:\n\"${m.text}\"\n\n")
            append("What it says: ${o.str("summary_en")}\n")
            append("What they want: ${o.str("what_they_want")}\n")
            append("Tone: ${o.str("tone")}. Urgency: ${o.str("urgency")}.\n")
            if (checks.isNotEmpty()) append("Check before answering: ${checks.joinToString("; ")}\n")
            o.str("suggested_reply").takeIf { it.isNotBlank() }?.let { append("\nA possible reply (my suggestion, not sent): \"$it\"\nSay \"reply\" and tell me what to say when you are ready.") }
        }
        return AssistantReply(text, o.str("speech_hi").ifBlank { "$hi, ${m.sender} का मैसेज है: ${m.text}" })
    }

    // ------------------------------------------------------------------ new messages

    private fun newMessage(cmd: DeviceCommand.Message, s: AppSettings): AssistantReply {
        if (!contacts.allowed()) return needContacts(s)
        val pool = contacts.all().filter { it.phones.isNotEmpty() }
        return when (val f = find(cmd.who, pool, s)) {
            // Not quite sure is good enough here: the chat opens under its name and the user presses Send.
            is Found.One -> write(f.contact, cmd.text, cmd.sms, s)
            else -> askWho(cmd.who, f, cmd, s, " with a phone number")
        }
    }

    /** Exactly the user's words: no model rewrites what goes out in their name. */
    private fun write(c: ContactEntry, text: String, sms: Boolean, s: AppSettings): AssistantReply {
        val hi = s.planner.userNameHi
        if (text.isBlank()) {
            pending = Pending.WhatToWrite(c, sms)
            return AssistantReply("What should I write to ${c.name}?", "${c.name} को क्या लिखूँ?", needsConfirmation = true, wantsWords = true)
        }
        val app = mail.message(c.phones.first(), text.trim(), sms)
            ?: return AssistantReply("I could not open the chat with ${c.name}. Android allows it only while the assistant is on screen.\nThe text was: \"${text.trim()}\"", "$hi, मैसेज नहीं खुल पाया। फ़ोन अनलॉक करके दोबारा कहिए।")
        return AssistantReply("The message to ${c.name} is written in $app:\n\"${text.trim()}\"\nPress Send there.", "${c.name} का मैसेज लिख दिया है। भेजने का बटन दबा दीजिए।", endsTurn = true)
    }

    // ------------------------------------------------------------------ email

    private suspend fun email(cmd: DeviceCommand.Email, s: AppSettings): AssistantReply {
        if (cmd.who.contains('@')) return emailTo(cmd.who, cmd.who, cmd.about, s)
        if (!contacts.allowed()) return needContacts(s)
        val pool = contacts.all().filter { it.emails.isNotEmpty() }
        return when (val f = find(cmd.who, pool, s)) {
            is Found.One -> emailContact(f.contact, cmd.about, s)
            else -> askWho(cmd.who, f, cmd, s, " with an email address")
        }
    }

    private suspend fun emailContact(c: ContactEntry, about: String, s: AppSettings): AssistantReply {
        val to = c.emails.firstOrNull() ?: return AssistantReply("${c.name} has no email address saved in your contacts.", "${s.planner.userNameHi}, ${c.name} का ईमेल सेव नहीं है।")
        return emailTo(c.name, to, about, s)
    }

    private suspend fun emailTo(name: String, to: String, about: String, s: AppSettings): AssistantReply {
        var subject = ""; var body = about.trim()
        if (about.isNotBlank() && ai.llmAvailable()) {
            val out = ai.withLlm("Writing the email") { llm ->
                llm.generate(LlmRequest(listOf(LlmMessage.system(Prompts.emailSystem(s.planner.userName)), LlmMessage.user(Prompts.emailUser(name, about))),
                    maxTokens = 380, temperature = 0.3f, jsonSchema = Prompts.emailSchema)).text
            }
            JsonTools.firstObject(out)?.let { o -> subject = o.str("subject").trim(); body = o.str("body").trim().ifBlank { about.trim() } }
        } else if (about.isNotBlank()) subject = about.trim().split(Regex("\\s+")).take(7).joinToString(" ")
        val opened = mail.compose(to, subject, body)
        val shown = if (body.isBlank()) "" else "\n\nSubject: $subject\n\n$body"
        return AssistantReply(
            (if (opened) "The email to $name ($to) is open in your mail app, filled in. Read it and press Send there; I never send email myself."
            else "The email to $name ($to) is ready. Tap the notification to open it in your mail app, read it and press Send; I never send email myself.") + shown,
            "${s.planner.userNameHi}, $name के लिए ईमेल तैयार है। देखकर भेज दीजिए।")
    }
}
