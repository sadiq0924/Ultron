package com.ultron.assistant

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Gives Ultron "hands": swipes for reels, double-tap to like, back/home,
 * typing into text fields and pressing WhatsApp's Send button.
 * It only acts when a voice command asks it to.
 */
class UltronAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: UltronAccessibilityService? = null
            private set

        @Volatile
        private var whatsAppSendUntil = 0L

        fun requestWhatsAppSend() {
            whatsAppSendUntil = System.currentTimeMillis() + 15_000
            instance?.pollWhatsAppSend(0)
        }

        val isOn get() = instance != null
    }

    private val main = Handler(Looper.getMainLooper())

    override fun onServiceConnected() {
        instance = this
        // Android starts this service by itself after a reboot: use it to bring Ultron's listening back.
        val p = Prefs(this)
        val mic = checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (p.alwaysOn && mic && !UltronService.running) {
            if (!UltronService.start(this)) UltronService.notifyTapToStart(this)
        }
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    override fun onInterrupt() {}

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (whatsAppSendUntil > System.currentTimeMillis() &&
            event?.packageName?.toString()?.startsWith("com.whatsapp") == true
        ) {
            tryPressWhatsAppSend()
        }
    }

    private fun pollWhatsAppSend(attempt: Int) {
        if (whatsAppSendUntil == 0L) return
        if (whatsAppSendUntil < System.currentTimeMillis() || attempt > 25) {
            whatsAppSendUntil = 0
            main.post { UltronCore.onWhatsAppSendFailed() }
            return
        }
        main.postDelayed({
            if (!tryPressWhatsAppSend()) pollWhatsAppSend(attempt + 1)
        }, 500)
    }

    private fun tryPressWhatsAppSend(): Boolean {
        val root = rootInActiveWindow ?: return false
        if (root.packageName?.toString()?.startsWith("com.whatsapp") != true) return false
        val ids = listOf("com.whatsapp:id/send", "com.whatsapp.w4b:id/send")
        var node: AccessibilityNodeInfo? = ids.firstNotNullOfOrNull { root.findAccessibilityNodeInfosByViewId(it)?.firstOrNull() }
        if (node == null) {
            node = listOf("Send", "भेजें", "भेजें").firstNotNullOfOrNull { label ->
                root.findAccessibilityNodeInfosByText(label)?.firstOrNull {
                    it.contentDescription?.toString().equals(label, ignoreCase = true)
                }
            }
        }
        val target = clickableParent(node) ?: return false
        val ok = target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        if (ok) {
            whatsAppSendUntil = 0
            main.post { UltronCore.onWhatsAppSent() }
        }
        return ok
    }

    private fun clickableParent(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        var cur = n
        while (cur != null && !cur.isClickable) cur = cur.parent
        return cur
    }

    // ---------------- Gestures ----------------

    private fun gesture(path: Path, duration: Long, delay: Long = 0) {
        val stroke = GestureDescription.StrokeDescription(path, delay, duration)
        dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    /** Swipe up = next reel/short/video, swipe down = previous. */
    fun swipe(next: Boolean) {
        val dm = resources.displayMetrics
        val x = dm.widthPixels / 2f
        val top = dm.heightPixels * 0.25f
        val bottom = dm.heightPixels * 0.75f
        val p = Path().apply {
            if (next) { moveTo(x, bottom); lineTo(x, top) } else { moveTo(x, top); lineTo(x, bottom) }
        }
        gesture(p, 220)
    }

    fun doubleTap() {
        val dm = resources.displayMetrics
        val x = dm.widthPixels / 2f
        val y = dm.heightPixels / 2f
        val b = GestureDescription.Builder()
        b.addStroke(GestureDescription.StrokeDescription(Path().apply { moveTo(x, y) }, 0, 40))
        b.addStroke(GestureDescription.StrokeDescription(Path().apply { moveTo(x, y) }, 140, 40))
        dispatchGesture(b.build(), null, null)
    }

    fun back() = performGlobalAction(GLOBAL_ACTION_BACK)
    fun home() = performGlobalAction(GLOBAL_ACTION_HOME)
    fun recents() = performGlobalAction(GLOBAL_ACTION_RECENTS)
    fun notifications() = performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
    fun lockScreen() = performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
    fun screenshot() = performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT)

    /** Types text into the focused (or first) text box of the current app. */
    fun typeText(text: String, pressEnter: Boolean = false): Boolean {
        val root = rootInActiveWindow ?: return false
        val field = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable }
            ?: findEditable(root) ?: return false
        field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val existing = field.text?.toString()?.takeIf { !field.isShowingHintText } ?: ""
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                if (existing.isBlank()) text else "$existing $text")
        }
        val ok = field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        if (ok && pressEnter && android.os.Build.VERSION.SDK_INT >= 30) {
            field.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        }
        return ok
    }

    private fun findEditable(n: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (n.isEditable) return n
        for (i in 0 until n.childCount) {
            val c = n.getChild(i) ?: continue
            findEditable(c)?.let { return it }
        }
        return null
    }

    /** Clicks the first on-screen element whose text or description matches (e.g. "Follow", "Skip"). */
    fun clickText(label: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val want = label.trim().lowercase()
        if (want.isEmpty()) return false
        var node = root.findAccessibilityNodeInfosByText(label)?.firstOrNull()
        if (node == null) node = findNode(root) { n ->
            val t = (n.text ?: n.contentDescription)?.toString()?.lowercase() ?: return@findNode false
            t == want || t.contains(want)
        }
        val target = clickableParent(node) ?: return false
        return target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    private fun findNode(n: AccessibilityNodeInfo?, pred: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (n == null) return null
        if (pred(n)) return n
        for (i in 0 until n.childCount) findNode(n.getChild(i), pred)?.let { return it }
        return null
    }

    /** All visible text on the screen, top to bottom, so the AI brain can "see" the current app. */
    fun readScreen(max: Int = 3500): String {
        val root = rootInActiveWindow ?: return ""
        val sb = StringBuilder("App: ${root.packageName}\n")
        fun walk(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || sb.length > max || depth > 40) return
            if (n.isVisibleToUser) {
                val t = n.text?.toString()?.trim().orEmpty()
                val d = n.contentDescription?.toString()?.trim().orEmpty()
                val line = when {
                    t.isNotEmpty() && d.isNotEmpty() && d != t -> "$t ($d)"
                    t.isNotEmpty() -> t
                    d.isNotEmpty() -> d
                    else -> ""
                }
                if (line.isNotEmpty()) sb.append(if (n.isClickable) "[button] " else "").append(line).append('\n')
            }
            for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)
        }
        walk(root, 0)
        return sb.toString().take(max)
    }

    /** Swipe in any direction: "up" shows content below (next reel), "left" goes to next story/photo. */
    fun swipeDir(dir: String, long: Boolean = true) {
        val dm = resources.displayMetrics
        val w = dm.widthPixels.toFloat(); val h = dm.heightPixels.toFloat()
        val p = Path()
        val f = if (long) 0.25f else 0.38f
        when (dir) {
            "up" -> { p.moveTo(w / 2, h * (1 - f)); p.lineTo(w / 2, h * f) }
            "down" -> { p.moveTo(w / 2, h * f); p.lineTo(w / 2, h * (1 - f)) }
            "left" -> { p.moveTo(w * 0.85f, h / 2); p.lineTo(w * 0.15f, h / 2) }
            "right" -> { p.moveTo(w * 0.15f, h / 2); p.lineTo(w * 0.85f, h / 2) }
            else -> return
        }
        gesture(p, if (long) 220 else 350)
    }

    fun tapAt(xFrac: Float, yFrac: Float) {
        val dm = resources.displayMetrics
        gesture(Path().apply { moveTo(dm.widthPixels * xFrac, dm.heightPixels * yFrac) }, 50)
    }

    fun powerDialog() = performGlobalAction(GLOBAL_ACTION_POWER_DIALOG)
    fun quickSettings() = performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
    fun splitScreen() = performGlobalAction(GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN)

    /** After a settings panel opens, flip its first switch to the wanted state. */
    fun setFirstSwitchSoon(on: Boolean, attempt: Int = 0) {
        main.postDelayed({
            val root = rootInActiveWindow
            val sw = findNode(root) { n ->
                val c = n.className?.toString() ?: ""
                c.contains("Switch") || c.contains("ToggleButton") || (n.isCheckable && n.isClickable)
            }
            if (sw == null) { if (attempt < 6) setFirstSwitchSoon(on, attempt + 1); return@postDelayed }
            if (sw.isChecked != on) clickableParent(sw)?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }, 700)
    }

    /** Taps the camera shutter a few seconds after the camera opens. */
    fun pressShutterSoon() {
        main.postDelayed({
            val ok = listOf("Shutter", "Take photo", "Capture", "शटर", "फ़ोटो लें", "Photo").any { clickText(it) }
            if (!ok) tapAt(0.5f, 0.88f) // most camera apps put the shutter here
        }, 3000)
    }

    /** Taps the first label it can find, then (optionally) a confirmation label. */
    private val speakerWords = listOf("speaker", "loudspeaker", "स्पीकर", "लाउडस्पीकर")

    /**
     * Turns the call's speaker on from the call screen (phone dialer or WhatsApp), retrying while the screen opens.
     * Never taps a speaker button that is already on, so it can't switch the speaker off.
     */
    fun speakerOnSoon(maxTries: Int = 15, attempt: Int = 0) {
        main.postDelayed({
            val done = try { speakerOn() } catch (_: Exception) { false }
            if (!done && attempt + 1 < maxTries) speakerOnSoon(maxTries, attempt + 1)
        }, if (attempt == 0) 1500L else 700L)
    }

    private val endCallWords = listOf("end call", "hang up", "end", "decline", "कॉल समाप्त", "कॉल काट", "समाप्त")

    private fun label(n: AccessibilityNodeInfo) =
        listOfNotNull(n.text, n.contentDescription).joinToString(" ").trim().lowercase()

    /** True when the speaker is now on (or was already). Works only on a call screen (one with an end-call button). */
    private fun speakerOn(): Boolean {
        val roots = buildList {
            rootInActiveWindow?.let { add(it) }
            try { windows?.forEach { w -> w.root?.let { add(it) } } } catch (_: Exception) {}
        }
        for (root in roots) {
            val onCallScreen = findNode(root) { n -> label(n).let { l -> l.length <= 30 && endCallWords.any { l == it || l.startsWith(it) } } } != null
            if (!onCallScreen) continue
            val node = findNode(root) { n ->
                val l = label(n)
                n.isVisibleToUser && l.length in 1..30 && speakerWords.any { l.contains(it) }
            } ?: continue
            val target = clickableParent(node) ?: node
            val states = if (android.os.Build.VERSION.SDK_INT >= 30) listOfNotNull(node.stateDescription, target.stateDescription) else emptyList()
            val desc = (listOfNotNull(node.contentDescription, target.contentDescription) + states).joinToString(" ").lowercase()
            val alreadyOn = (target.isCheckable && target.isChecked) || (node.isCheckable && node.isChecked) ||
                node.isSelected || target.isSelected || desc.contains("speaker on") || desc.contains(" on,") || desc.endsWith(" on") ||
                desc.contains("चालू")
            if (alreadyOn) return true
            return target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
        return false
    }

    fun tapLabelsSoon(labels: List<String>, confirm: List<String> = emptyList(), attempt: Int = 0) {
        main.postDelayed({
            if (labels.any { clickText(it) }) {
                if (confirm.isNotEmpty()) main.postDelayed({ confirm.any { clickText(it) } }, 1200)
            } else if (attempt < 8) tapLabelsSoon(labels, confirm, attempt + 1)
        }, 600)
    }
}
