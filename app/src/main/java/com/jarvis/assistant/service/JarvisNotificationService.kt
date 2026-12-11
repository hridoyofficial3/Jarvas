package com.jarvis.assistant.service

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.jarvis.assistant.security.SecurePrefsManager

class JarvisNotificationService : NotificationListenerService() {

    companion object {
        private val buffer = ArrayDeque<String>()

        // নোটিফিকেশন-নম্বর -> তার Reply বাটন
        private val replyTargets = LinkedHashMap<Int, Notification.Action>()
        private var nextId = 1

        // ব্যস্ত মোড: চালু থাকলে রিপ্লাই-যোগ্য নতুন মেসেজে Jarvis নিজে উত্তর দেয়
        @Volatile var busyMode = false

        // নতুন মেসেজ এলে জানানোর জন্য (ভয়েসে বলবে)
        var onNewNotification: ((String) -> Unit)? = null
        @Volatile var announceMode = true
        @Volatile private var instance: JarvisNotificationService? = null

        /** সব নোটিফিকেশন সরায় (ফোনের নোটিফিকেশন বার থেকেও) */
        fun clearAll(): Boolean {
            val svc = instance ?: return false
            svc.cancelAllNotifications()
            synchronized(buffer) { buffer.clear() }
            return true
        }
        var onBusyMessage: ((id: Int, sender: String, text: String) -> Unit)? = null
        private val lastBusyReplyAt = HashMap<String, Long>()

        fun getRecentNotifications(): String {
            synchronized(buffer) {
                return if (buffer.isEmpty()) "No recent notifications."
                else buffer.joinToString("\n")
            }
        }

        /**
         * নোটিফিকেশনের Reply বাটনের মাধ্যমে উত্তর পাঠায়।
         * id = নোটিফিকেশন লাইনের #নম্বর (যেমন 3 মানে "#3")।
         */
        fun replyTo(context: Context, id: Int, text: String): Boolean {
            val action = synchronized(replyTargets) { replyTargets[id] } ?: return false
            val inputs = action.remoteInputs ?: return false
            if (inputs.isEmpty()) return false

            val bundle = Bundle()
            for (input in inputs) bundle.putCharSequence(input.resultKey, text)

            val intent = Intent()
            RemoteInput.addResultsToIntent(inputs, intent, bundle)
            return try {
                action.actionIntent.send(context, 0, intent)
                true
            } catch (e: PendingIntent.CanceledException) {
                false
            }
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
    }

    override fun onListenerDisconnected() {
        instance = null
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn ?: return
        val prefs = SecurePrefsManager(applicationContext)
        if (prefs.isKillSwitchEnabled()) return
        announceMode = prefs.isAnnounceEnabled()

        val extras = sbn.notification?.extras ?: return
        val title = extras.getCharSequence("android.title")?.toString() ?: ""
        val text = extras.getCharSequence("android.text")?.toString() ?: ""
        if (title.isBlank() && text.isBlank()) return

        val replyAction = sbn.notification?.actions
            ?.firstOrNull { it.remoteInputs?.isNotEmpty() == true }

        val id = synchronized(replyTargets) {
            val newId = nextId++
            if (replyAction != null) {
                replyTargets[newId] = replyAction
                if (replyTargets.size > 20) {
                    replyTargets.remove(replyTargets.keys.first())
                }
            }
            newId
        }

        if (busyMode && replyAction != null && sbn.packageName != packageName && text.isNotBlank()) {
            val key = sbn.packageName + "|" + title
            val now = System.currentTimeMillis()
            val last = lastBusyReplyAt[key] ?: 0L
            // একই প্রেরককে ২ মিনিটে একবারের বেশি উত্তর নয়
            if (now - last > 120_000L) {
                lastBusyReplyAt[key] = now
                onBusyMessage?.invoke(id, title, text)
            }
        }

        val tag = if (replyAction != null) "#$id" else "-"
        val entry = "[$tag ${sbn.packageName}] $title: $text"

        if (announceMode && text.isNotBlank() && sbn.packageName != packageName) {
            onNewNotification?.invoke("$title থেকে মেসেজ: $text")
        }
        synchronized(buffer) {
            if (buffer.size >= 15) buffer.removeFirst()
            buffer.addLast(entry)
        }
    }
}
