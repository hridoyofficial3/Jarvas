package com.jarvis.assistant.util

import android.content.pm.PackageManager

/**
 * AI থেকে আসা অ্যাপের নাম (যেমন "Messenger") কে আসল package name-এ বদলায়।
 */
object AppResolver {

    private val known = mapOf(
        "messenger" to "com.facebook.orca",
        "facebook" to "com.facebook.katana",
        "whatsapp" to "com.whatsapp",
        "instagram" to "com.instagram.android",
        "youtube" to "com.google.android.youtube",
        "chrome" to "com.android.chrome",
        "gmail" to "com.google.android.gm",
        "telegram" to "org.telegram.messenger",
        "maps" to "com.google.android.apps.maps",
        "camera" to "com.android.camera",
        "settings" to "com.android.settings"
    )

    fun resolve(pm: PackageManager, query: String): String? {
        val q = query.trim()
        if (q.isEmpty()) return null
        if (q.contains('.')) return q // ইতিমধ্যে package name

        val lower = q.lowercase()
        known[lower]?.let { return it }

        val apps = pm.getInstalledApplications(0)
        fun label(info: android.content.pm.ApplicationInfo) =
            pm.getApplicationLabel(info).toString().lowercase()

        apps.firstOrNull { label(it) == lower }?.let { return it.packageName }
        apps.firstOrNull { label(it).contains(lower) }?.let { return it.packageName }
        return null
    }
}
