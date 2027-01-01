package com.deepranjan.ai.agent

import android.Manifest
import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.ContactsContract
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.telecom.TelecomManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.deepranjan.ai.App
import com.deepranjan.ai.automation.Notifications
import com.deepranjan.ai.core.agent.ContactEntry
import com.deepranjan.ai.data.DEFAULT_MESSAGE_APPS

private fun Context.granted(permission: String) = ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

/** The phone's contacts: names, numbers and email addresses. Read on demand, never stored by the app. */
class AndroidContacts(private val context: Context) : ContactsSource {
    private var cache: List<ContactEntry> = emptyList()
    private var cachedAt = 0L

    override fun allowed() = context.granted(Manifest.permission.READ_CONTACTS)

    override fun all(): List<ContactEntry> {
        if (!allowed()) return emptyList()
        if (cache.isNotEmpty() && System.currentTimeMillis() - cachedAt < 30_000) return cache
        val names = LinkedHashMap<Long, String>()
        val phones = HashMap<Long, MutableList<String>>()
        val emails = HashMap<Long, MutableList<String>>()
        runCatching {
            context.contentResolver.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(ContactsContract.CommonDataKinds.Phone.CONTACT_ID, ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER),
                null, null, ContactsContract.CommonDataKinds.Phone.IS_SUPER_PRIMARY + " DESC")?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0); val name = c.getString(1) ?: continue; val number = c.getString(2)?.replace(Regex("[\\s()-]"), "") ?: continue
                    names.getOrPut(id) { name }
                    phones.getOrPut(id) { ArrayList() }.let { if (number !in it) it += number }
                }
            }
            context.contentResolver.query(ContactsContract.CommonDataKinds.Email.CONTENT_URI,
                arrayOf(ContactsContract.CommonDataKinds.Email.CONTACT_ID, ContactsContract.CommonDataKinds.Email.DISPLAY_NAME_PRIMARY, ContactsContract.CommonDataKinds.Email.ADDRESS),
                null, null, ContactsContract.CommonDataKinds.Email.IS_SUPER_PRIMARY + " DESC")?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0); val name = c.getString(1) ?: continue; val address = c.getString(2)?.trim() ?: continue
                    names.getOrPut(id) { name }
                    emails.getOrPut(id) { ArrayList() }.let { if (address !in it) it += address }
                }
            }
        }
        cache = names.map { (id, name) -> ContactEntry(name, phones[id].orEmpty(), emails[id].orEmpty()) }
        cachedAt = System.currentTimeMillis()
        return cache
    }
}

/** Places a call through the phone's own calling app, exactly as dialling by hand would. */
class AndroidDialer(private val context: Context) : PhoneDialer {
    override fun allowed() = context.granted(Manifest.permission.CALL_PHONE)

    override fun call(number: String): Boolean {
        if (!allowed()) return false
        return runCatching {
            // TelecomManager works from the background (for "Hey Jeno" with the screen off), unlike starting the dialler's screen.
            context.getSystemService(TelecomManager::class.java).placeCall(Uri.fromParts("tel", number, null), Bundle())
            true
        }.getOrDefault(false)
    }
}

/** Hands a filled-in email to the phone's mail app. The user presses Send there. */
class AndroidMail(private val context: Context) : MailComposer {
    override fun compose(to: String, subject: String, body: String): Boolean {
        val uri = Uri.parse("mailto:" + Uri.encode(to) + "?subject=" + Uri.encode(subject) + "&body=" + Uri.encode(body))
        val intent = Intent(Intent.ACTION_SENDTO, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // Android lets an app open another app's screen only while it is itself on screen. From the
        // background ("Hey Jeno" with the phone locked) a notification is left to tap instead.
        if ((context.applicationContext as? App)?.inForeground == true && runCatching { context.startActivity(intent); true }.getOrDefault(false)) return true
        val tap = PendingIntent.getActivity(context, 7001, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(context, Notifications.CH_REMINDER)
            .setSmallIcon(android.R.drawable.ic_dialog_email).setContentTitle("Email ready for $to")
            .setContentText(subject.ifBlank { "Tap to open it in your mail app and send." })
            .setContentIntent(tap).setAutoCancel(true).setPriority(NotificationCompat.PRIORITY_HIGH).build()
        Notifications.post(context, Notifications.ID_EMAIL_READY, n)
        return false
    }

    override fun message(number: String, text: String, sms: Boolean): String? {
        if ((context.applicationContext as? App)?.inForeground != true) return null
        fun open(i: Intent) = runCatching { context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true }.getOrDefault(false)
        if (!sms) {
            // WhatsApp wants the number with its country code; contacts are often saved without it.
            val tm = context.getSystemService(android.telephony.TelephonyManager::class.java)
            val country = listOf(tm?.simCountryIso, tm?.networkCountryIso, java.util.Locale.getDefault().country).firstOrNull { !it.isNullOrBlank() } ?: "IN"
            val full = android.telephony.PhoneNumberUtils.formatNumberToE164(number, country.uppercase()) ?: number
            val chat = Uri.parse("https://wa.me/" + full.filter { it.isDigit() } + "?text=" + Uri.encode(text))
            // The link is opened by WhatsApp itself, on the phone; no web page is loaded.
            for ((pkg, label) in listOf("com.whatsapp" to "WhatsApp", "com.whatsapp.w4b" to "WhatsApp Business"))
                if (open(Intent(Intent.ACTION_VIEW, chat).setPackage(pkg))) return label
        }
        return if (open(Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(number))).putExtra("sms_body", text))) "your SMS app" else null
    }
}

/**
 * Messages seen through notifications. Android gives an app this view only after the user turns on
 * "notification access" for it in system settings. Everything is held in memory: nothing about
 * other apps' messages is written to disk unless the user asks the assistant about a message, in
 * which case the answer is part of the (encrypted) chat history like any other.
 */
object MessageInbox : MessageSource {
    private class Entry(val message: IncomingMessage, val action: Notification.Action?)
    private val entries = LinkedHashMap<String, Entry>()        // by notification key
    /** Notification key to the time of the message that was answered through it. */
    private val answered = HashMap<String, Long>()
    @Volatile private var appContext: Context? = null
    @Volatile var allowedApps: Set<String> = DEFAULT_MESSAGE_APPS.split(',').toSet()
    @Volatile internal var listener: MessageListener? = null

    fun init(context: Context) { appContext = context.applicationContext }

    override fun allowed(): Boolean {
        val c = appContext ?: return false
        val enabled = Settings.Secure.getString(c.contentResolver, "enabled_notification_listeners").orEmpty()
        return enabled.split(':').any { ComponentName.unflattenFromString(it)?.packageName == c.packageName }
    }

    override fun recent(): List<IncomingMessage> {
        // Notifications that were already showing before the app started are picked up here.
        listener?.let { l -> runCatching { l.activeNotifications.orEmpty().forEach { accept(it) } } }
        return synchronized(entries) { entries.values.map { it.message }.sortedByDescending { it.time } }
    }

    override fun reply(message: IncomingMessage, text: String): Boolean {
        val c = appContext ?: return false
        val action = synchronized(entries) { entries[message.key]?.action } ?: return false
        val inputs = action.remoteInputs ?: return false
        return runCatching {
            val intent = Intent()
            val results = Bundle()
            inputs.forEach { results.putCharSequence(it.resultKey, text) }
            RemoteInput.addResultsToIntent(inputs, intent, results)
            action.actionIntent.send(c, 0, intent)
            // The same message must not be answered twice, also when its notification is seen again unchanged.
            synchronized(entries) {
                answered[message.key] = message.time
                entries[message.key]?.let { entries[message.key] = Entry(it.message.copy(canReply = false), null) }
            }
            true
        }.getOrDefault(false)
    }

    internal fun accept(sbn: StatusBarNotification) {
        if (sbn.packageName !in allowedApps) return
        val c = appContext ?: return
        val label = runCatching { c.packageManager.getApplicationLabel(c.packageManager.getApplicationInfo(sbn.packageName, 0)).toString() }.getOrDefault(sbn.packageName)
        val parsed = parse(sbn.packageName, sbn.key, sbn.notification, sbn.postTime, label) ?: return
        synchronized(entries) {
            // Already answered, and nothing newer has arrived in that conversation: it stays answered.
            val done = answered[sbn.key]?.let { parsed.first.time <= it } == true
            entries[sbn.key] = if (done) Entry(parsed.first.copy(canReply = false), null) else Entry(parsed.first, parsed.second)
            while (entries.size > 40) entries.remove(entries.keys.first())
            if (answered.size > 200) answered.clear()
        }
    }

    /** The notification is gone: the message can still be read and analysed, but no longer answered. */
    internal fun removed(key: String) {
        synchronized(entries) { entries[key]?.let { entries[key] = Entry(it.message.copy(canReply = false), null) } }
    }

    fun clear() { synchronized(entries) { entries.clear(); answered.clear() } }

    /** Used by tests and by [accept]: what a chat notification says. Null for anything that is not a message. */
    fun parse(pkg: String, key: String, n: Notification, postTime: Long, label: String): Pair<IncomingMessage, Notification.Action?>? {
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return null
        val x = n.extras ?: return null
        val action = n.actions?.firstOrNull { a -> a.remoteInputs?.any { it.allowFreeFormInput } == true }
        val title = (x.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE) ?: x.getCharSequence(Notification.EXTRA_TITLE))?.toString()
            ?.replace(Regex("\\s*\\(\\d+[^)]*\\)\\s*$"), "")?.trim().orEmpty()
        val isGroup = x.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false)
        val styled = x.getParcelableArray(Notification.EXTRA_MESSAGES)?.let { Notification.MessagingStyle.Message.getMessagesFromBundleArray(it) }.orEmpty()
        // In a chat notification a message without a sender is the user's own (for example the reply just sent,
        // which the messenger adds to the same notification). Those are context, never "the last message".
        class Line(val mine: Boolean, val who: String, val text: String, val time: Long)
        var lines: List<Line> = if (styled.isNotEmpty())
            styled.mapNotNull { m -> m.text?.toString()?.takeIf { it.isNotBlank() }?.let { t ->
                val name = m.senderPerson?.name?.toString()
                Line(name == null, name ?: "Me", t, m.timestamp)
            } }
        else listOfNotNull(x.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.takeIf { it.isNotBlank() }?.let { Line(false, title, it, postTime) })
        // An app that names no sender at all: everything in it is taken as the conversation partner's.
        if (lines.isNotEmpty() && lines.all { it.mine }) lines = lines.map { Line(false, title, it.text, it.time) }
        // Not a message: no text, or a status line such as "Checking for new messages" (no chat style, nothing to answer).
        if (lines.isEmpty() || title.isBlank() || (styled.isEmpty() && action == null)) return null
        val last = lines.lastOrNull { !it.mine } ?: return null
        val time = last.time.takeIf { it > 0 } ?: postTime
        return IncomingMessage(key, pkg, label, last.who.ifBlank { title }, last.text, time,
            lines.takeLast(8).map { "${it.who}: ${it.text}" }, if (isGroup) title else null, action != null) to action
    }
}

/** Receives other apps' notifications once the user has granted notification access. Declared in the manifest. */
class MessageListener : NotificationListenerService() {
    override fun onListenerConnected() {
        MessageInbox.init(applicationContext)
        MessageInbox.listener = this
        runCatching { activeNotifications.orEmpty().forEach { MessageInbox.accept(it) } }
    }
    override fun onListenerDisconnected() { MessageInbox.listener = null }
    override fun onNotificationPosted(sbn: StatusBarNotification) = MessageInbox.accept(sbn)
    override fun onNotificationRemoved(sbn: StatusBarNotification) = MessageInbox.removed(sbn.key)
}
