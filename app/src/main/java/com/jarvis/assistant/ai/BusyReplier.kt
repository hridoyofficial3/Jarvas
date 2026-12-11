package com.jarvis.assistant.ai

/**
 * ব্যস্ত মোডে প্রেরককে উত্তর লিখে দেয়।
 * উত্তর সব সময় স্পষ্টভাবে বলে দেয় যে এটা Jarvis AI, মালিকের পক্ষে।
 */
suspend fun LlmClient.draftBusyReply(sender: String, message: String): String {
    val system = """
        তুমি Jarvis, একটি AI অ্যাসিস্ট্যান্ট। তোমার মালিক এখন ব্যস্ত, তাই তাঁর পক্ষে তুমি উত্তর লিখছ।
        নিয়ম:
        - উত্তরের শুরুতে লেখো: [Jarvis AI — মালিকের পক্ষে]
        - নিজেকে মানুষ বলে দাবি করবে না।
        - জানাবে যে মালিক এখন ব্যস্ত আছেন এবং পরে যোগাযোগ করবেন।
        - কোনো সিদ্ধান্ত, টাকা, সময় বা প্রতিশ্রুতি দেবে না।
        - প্রশ্ন জরুরি হলে বলবে যে মালিককে জানানো হয়েছে।
        - উত্তর ১-২ বাক্যের, প্রেরকের ভাষায় (বাংলা বা ইংরেজি)।
        উত্তর শুধু এই JSON ফরম্যাটে দাও: {"action":"REPLY","reply":"..."}
    """.trimIndent()

    val d = decideAction(
        userCommand = "প্রেরক: $sender\nবার্তা: $message",
        screenContext = "",
        recentNotifications = "",
        systemPromptOverride = system,
        keepHistory = false
    )
    if (d.action.trim().uppercase() != "REPLY") return ""
    val r = d.reply.trim()
    if (r.isBlank()) return ""
    return if (r.startsWith("[Jarvis")) r else "[Jarvis AI — মালিকের পক্ষে] $r"
}
