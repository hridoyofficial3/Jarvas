package com.jarvis.assistant.security

import android.app.Activity
import android.app.AlertDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

class PermissionGateManager(private val prefs: SecurePrefsManager) {

    enum class TargetType { APP, FILE }

    /**
     * Checks explicit user directive and asks confirmation only on first-time access.
     * Previously authorized targets bypass the prompt automatically.
     */
    suspend fun requestAccess(
        activity: Activity,
        hasExplicitUserDirective: Boolean,
        type: TargetType,
        targetIdentifier: String
    ): Boolean {
        if (prefs.isKillSwitchEnabled()) return false
        if (!hasExplicitUserDirective) return false

        val normalizedKey = "${type.name}:$targetIdentifier"
        if (prefs.isTargetAuthorized(normalizedKey)) {
            return true
        }

        return withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { continuation ->
                val label = if (type == TargetType.APP) "অ্যাপ" else "ফাইল"
                val dialog = AlertDialog.Builder(activity)
                    .setTitle("অনুমতি প্রয়োজন (Access Gate)")
                    .setMessage("Jarvis এই $label-টিতে প্রথমবার প্রবেশ করতে চাইছে:\n\n$targetIdentifier\n\nআপনি কি অনুমতি দেবেন?")
                    .setCancelable(false)
                    .setPositiveButton("সবসময় অনুমতি দিন") { _, _ ->
                        prefs.authorizeTargetPermanently(normalizedKey)
                        if (continuation.isActive) continuation.resume(true)
                    }
                    .setNeutralButton("শুধু একবার") { _, _ ->
                        if (continuation.isActive) continuation.resume(true)
                    }
                    .setNegativeButton("বাতিল করুন") { _, _ ->
                        if (continuation.isActive) continuation.resume(false)
                    }
                    .create()

                continuation.invokeOnCancellation { dialog.dismiss() }
                dialog.show()
            }
        }
    }
}
