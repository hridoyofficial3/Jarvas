package com.jarvis.assistant.ai

import android.content.pm.PackageManager
import com.jarvis.assistant.service.JarvisAccessibilityService
import com.jarvis.assistant.service.JarvisNotificationService
import com.jarvis.assistant.util.AppResolver
import kotlinx.coroutines.delay
import java.io.File

/**
 * ধাপে ধাপে কাজ করার এজেন্ট:
 * স্ক্রিন দেখো -> AI একটি ধাপ ঠিক করুক -> ধাপটি চালাও -> আবার স্ক্রিন দেখো ... DONE বা ASK_USER না আসা পর্যন্ত।
 */
class AgentLoop(
    private val pm: PackageManager,
    private val llm: LlmClient,
    private val askAccess: suspend (type: String, target: String) -> Boolean,
    private val openPackage: (String) -> Boolean,
    private val reply: (Int, String) -> Boolean,
    private val say: (String) -> Unit,
    private val log: (String) -> Unit,
    private val maxSteps: Int = MAX_STEPS,
    private val confirmBeforeSend: Boolean = true,
    private val userName: String = ""
) {
    companion object {
        const val MAX_STEPS = 10
    }

    suspend fun run(command: String, image: AttachedImage? = null) {
        val history = StringBuilder()

        for (step in 1..maxSteps) {
            val acc = JarvisAccessibilityService.instance
            val screen = acc?.describeScreen()
                ?: "Accessibility চালু নেই। শুধু অ্যাপ খোলা বা ফাইল পড়া যাবে।"
            val notifs = JarvisNotificationService.getRecentNotifications()

            val decision = llm.decideAction(
                userCommand = command,
                screenContext = screen,
                recentNotifications = notifs,
                systemPromptOverride = buildPrompt(screen, notifs, history.toString(), step),
                keepHistory = false,
                image = if (step == 1) image else null
            )

            val action = decision.action.trim().uppercase()
            if (decision.reply.isNotBlank()) log("[ধাপ $step] ${decision.reply}")

            when (action) {
                "DONE", "NONE", "" -> {
                    if (decision.reply.isNotBlank()) say(decision.reply)
                    return
                }
                "ASK_USER" -> {
                    say(decision.reply)
                    return
                }
                else -> {
                    val ok = execute(action, decision, acc)
                    history.append("$step. $action target=${decision.target} index=${decision.index} ")
                        .append("text=${decision.text} -> ${if (ok) "সফল" else "ব্যর্থ"}\n")
                    delay(if (action == "WAIT") 2000L else 1200L)
                }
            }
        }
        say("কাজটি শেষ করতে পারিনি। আরও স্পষ্ট করে বলুন।")
    }

    private suspend fun execute(
        action: String,
        d: JarvisDecision,
        acc: JarvisAccessibilityService?
    ): Boolean = when (action) {
        "OPEN_APP" -> {
            val pkg = AppResolver.resolve(pm, d.target) ?: d.target.trim()
            if (!askAccess("APP", pkg)) {
                log("[Denied] $pkg খোলার অনুমতি দেননি।")
                false
            } else {
                val ok = openPackage(pkg)
                log(if (ok) "[Action] Opened $pkg" else "[Error] অ্যাপ খোলা যাচ্ছে না: $pkg")
                ok
            }
        }
        "READ_FILE" -> {
            val path = d.target.trim()
            if (!askAccess("FILE", path)) {
                log("[Denied] ফাইল পড়ার অনুমতি দেননি।")
                false
            } else {
                val f = File(path)
                if (f.exists() && f.canRead()) {
                    val content = try {
                        f.readText().take(1500)
                    } catch (e: Exception) {
                        "পড়তে সমস্যা: ${e.message}"
                    }
                    log("[File Content]\n$content")
                    true
                } else {
                    log("[Error] ফাইল পাওয়া যায়নি: $path")
                    false
                }
            }
        }
        "TAP" -> acc?.clickIndex(d.index) ?: false
        "TYPE_TEXT" -> {
            val text = if (d.text.isNotBlank()) d.text else d.target
            acc?.typeIntoIndex(d.index, text) ?: false
        }
        "SCROLL" -> acc?.scroll(forward = d.target.trim().lowercase() != "up") ?: false
        "BACK" -> acc?.goBack() ?: false
        "HOME" -> acc?.goHome() ?: false
        "REPLY" -> {
            val ok = reply(d.index, d.text)
            log(if (ok) "[Reply] উত্তর পাঠানো হয়েছে" else "[Error] উত্তর পাঠানো যায়নি")
            ok
        }
        "BUSY_ON" -> {
            JarvisNotificationService.busyMode = true
            log("[Busy] ব্যস্ত মোড চালু")
            true
        }
        "CLEAR_NOTIFICATIONS" -> {
            val ok = JarvisNotificationService.clearAll()
            log(if (ok) "[Notification] সব নোটিফিকেশন সরানো হয়েছে" else "[Error] নোটিফিকেশন সরানো যায়নি, Notification access চালু আছে কিনা দেখুন")
            ok
        }
        "BUSY_OFF" -> {
            JarvisNotificationService.busyMode = false
            log("[Busy] ব্যস্ত মোড বন্ধ")
            true
        }
        "WAIT" -> true
        else -> false
    }

    private fun buildPrompt(screen: String, notifs: String, history: String, step: Int): String {
        val head = """
            তুমি Jarvis, বাংলায় কথা বলা একটি অ্যান্ড্রয়েড অটোমেশন এজেন্ট। লক্ষ্য: ব্যবহারকারীর কমান্ডটি ধাপে ধাপে সম্পন্ন করা।
            প্রতি ধাপে শুধু একটি অ্যাকশন দেবে। উত্তর অবশ্যই এই JSON ফরম্যাটে হবে, বাইরে কিছু লিখবে না:
            {"reply":"ব্যবহারকারীকে বলার বাংলা বাক্য","action":"OPEN_APP | TAP | TYPE_TEXT | SCROLL | BACK | HOME | WAIT | READ_FILE | REPLY | BUSY_ON | BUSY_OFF | CLEAR_NOTIFICATIONS | ASK_USER | DONE","index":-1,"target":"","text":""}

            অ্যাকশনের নিয়ম:
            - OPEN_APP: target = অ্যাপের নাম, যেমন "Messenger"।
            - TAP: index = স্ক্রিন তালিকার নম্বর। শুধু "button" হিসেবে চিহ্নিত আইটেমে ট্যাপ করো।
            - TYPE_TEXT: index = "input" আইটেমের নম্বর, text = যা লিখতে হবে।
            - SCROLL: target = "down" বা "up"।
            - BACK, HOME, WAIT: অতিরিক্ত ফিল্ড লাগবে না।
            - CLEAR_NOTIFICATIONS: ব্যবহারকারী নোটিফিকেশন সরাতে বললে।
            - REPLY যখন ব্যবহারকারী কাউকে উত্তর লিখতে বলে (যেমন "মিতাকে লেখো হাই"), তখন প্রেরকের নাম মিলিয়ে সঠিক নোটিফিকেশন নম্বর বেছে নাও। ব্যবহারকারী নিজে উত্তরের লেখা বললে সেটাই text-এ বসাও।
            - BUSY_ON: ব্যবহারকারী বললে যে তিনি ব্যস্ত এবং তাঁর হয়ে উত্তর দিতে হবে। reply-তে নিশ্চিত করো।
            - BUSY_OFF: ব্যবহারকারী ফিরে এলে বা ব্যস্ত মোড বন্ধ করতে বললে।
            - REPLY: index = নোটিফিকেশনের নম্বর (যেমন নোটিফিকেশন লাইনে "[#3 ...]" থাকলে index = 3), text = উত্তরের লেখা। শুধু যে নোটিফিকেশনে "#" নম্বর আছে তাতেই উত্তর দেওয়া যাবে।
            - READ_FILE: target = ফাইলের সম্পূর্ণ পথ।
            - ASK_USER: তথ্য দরকার হলে, অথবা মেসেজ পাঠানো, কল করা, কিছু মোছার মতো কাজের আগে নিশ্চিত হতে reply-তে প্রশ্ন করো।
            - DONE: কাজ শেষ হলে reply-তে সংক্ষেপে জানাও।

            গুরুত্বপূর্ণ নিয়ম:
            ${if (confirmBeforeSend) "- ব্যবহারকারী স্পষ্টভাবে না বললে মেসেজ পাঠানোর আগে অবশ্যই ASK_USER দিয়ে নিশ্চিত হও।" else "- ব্যবহারকারী মেসেজ পাঠাতে বললে আলাদা করে নিশ্চিত না হয়েই পাঠাতে পারো।"}
            - স্ক্রিনে যা নেই তা ধরে নিও না। প্রয়োজনে SCROLL বা WAIT ব্যবহার করো।
            - একই ধাপ বারবার করো না। আগের ধাপ ব্যর্থ হলে ভিন্ন উপায়ে চেষ্টা করো, অথবা ASK_USER দাও।
            - অ্যাকশন শেষ হওয়ার পর স্ক্রিন বদলায়, তাই পরের ধাপে নতুন স্ক্রিন দেখে সিদ্ধান্ত নাও।
        """.trimIndent()

        return buildString {
            append(head)
            if (userName.isNotBlank()) append("\n\nব্যবহারকারীর নাম: $userName। উত্তরে প্রয়োজনে এই নামে সম্বোধন করবে।")
            append("\n\nবর্তমান স্ক্রিন (নম্বরসহ):\n")
            append(screen)
            append("\n\nসাম্প্রতিক নোটিফিকেশন:\n")
            append(notifs)
            append("\n\nএই কমান্ডে আগের ধাপসমূহ:\n")
            append(if (history.isBlank()) "(এটাই প্রথম ধাপ)\n" else history)
            append("\nধাপ: $step / $maxSteps")
        }
    }
}
