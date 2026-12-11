package com.jarvis.assistant.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class JarvisAccessibilityService : AccessibilityService() {

    companion object {
        var instance: JarvisAccessibilityService? = null
    }

    // describeScreen() যে ক্লিকযোগ্য/ইনপুট আইটেমগুলো নম্বর দিয়েছে, সেগুলো এখানে থাকে
    private val indexed = mutableListOf<AccessibilityNodeInfo>()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Passive monitoring; active reading happens only on user command
    }

    override fun onInterrupt() {
        instance = null
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    /** স্ক্রিনের লেখা ও ক্লিকযোগ্য আইটেম নম্বরসহ বর্ণনা করে। AI এই নম্বর ধরেই ট্যাপ করবে। */
    fun describeScreen(): String {
        val root = rootInActiveWindow ?: return "স্ক্রিন পড়া যাচ্ছে না।"
        indexed.clear()
        val sb = StringBuilder()
        collect(root, sb)
        if (indexed.isEmpty()) sb.append("(কোনো ক্লিকযোগ্য আইটেম নেই)\n")
        return sb.toString().take(3000)
    }

    private fun collect(node: AccessibilityNodeInfo?, sb: StringBuilder) {
        if (node == null) return
        val label = (node.text ?: node.contentDescription)?.toString()?.trim().orEmpty()
        val isInput = node.isEditable
        val isClick = node.isClickable

        if ((isClick || isInput) && node.isVisibleToUser) {
            indexed.add(node)
            val kind = if (isInput) "input" else "button"
            sb.append("[${indexed.size - 1}] $kind: ")
                .append(label.ifBlank { "(নাম নেই)" })
                .append('\n')
        } else if (label.isNotEmpty()) {
            sb.append("  text: ").append(label).append('\n')
        }

        for (i in 0 until node.childCount) {
            collect(node.getChild(i), sb)
        }
    }

    /** নম্বর দিয়ে ক্লিক। নিজে ক্লিকযোগ্য না হলে উপরের parent-এ ক্লিক করে। */
    fun clickIndex(i: Int): Boolean {
        val node = indexed.getOrNull(i) ?: return false
        if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        var p = node.parent
        while (p != null) {
            if (p.isClickable) return p.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            p = p.parent
        }
        return false
    }

    /** নম্বরের ইনপুট ফিল্ডে লেখা বসায়। নম্বর না থাকলে যেটাতে ফোকাস আছে সেখানে। */
    fun typeIntoIndex(i: Int, text: String): Boolean {
        val node = indexed.getOrNull(i) ?: return typeText(text)
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    /** স্ক্রিনের প্রথম scrollable অংশ উপরে বা নিচে সরায়। */
    fun scroll(forward: Boolean): Boolean {
        val root = rootInActiveWindow ?: return false
        val action = if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        return findScrollable(root)?.performAction(action) ?: false
    }

    private fun findScrollable(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isScrollable) return node
        for (i in 0 until node.childCount) {
            findScrollable(node.getChild(i))?.let { return it }
        }
        return null
    }

    fun readOnScreenContent(): String {
        val root = rootInActiveWindow ?: return "No active screen content."
        val sb = StringBuilder()
        traverseNodes(root, sb)
        return sb.toString().take(3000)
    }

    private fun traverseNodes(node: AccessibilityNodeInfo?, sb: StringBuilder) {
        if (node == null) return
        val text = node.text?.toString()?.trim()
        val desc = node.contentDescription?.toString()?.trim()
        if (!text.isNullOrEmpty()) sb.append(text).append(" | ")
        else if (!desc.isNullOrEmpty()) sb.append(desc).append(" | ")

        for (i in 0 until node.childCount) {
            traverseNodes(node.getChild(i), sb)
        }
    }

    fun performTap(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 80))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    fun performSwipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long = 300): Boolean {
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    fun typeText(text: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    fun openAppByPackage(packageName: String): Boolean {
        val intent = packageManager.getLaunchIntentForPackage(packageName) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(intent)
        return true
    }

    fun goBack(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)
    fun goHome(): Boolean = performGlobalAction(GLOBAL_ACTION_HOME)
}
