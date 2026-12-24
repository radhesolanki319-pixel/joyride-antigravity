package inc.`fun`.joyride.antigravity

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Haath-pair: Accessibility service. Screen ki jaankari
 * (text, button, jagah) model ko deta hai aur model ke
 * action (tap, swipe, type, back, home) asal me chalata
 * hai. Kaam sirf tab hota hai jab user hukum deta hai.
 */
class ControlsService : AccessibilityService() {

    override fun onServiceConnected() {
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Kuch nahi karna — jaankari hukum ke samay padhte hain.
    }

    override fun onInterrupt() {
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    fun currentPackage(): String = try {
        rootInActiveWindow?.packageName?.toString().orEmpty()
    } catch (ignored: Throwable) {
        ""
    }

    /**
     * Screen par dikhne wali cheezon ki suchi: text/description,
     * kism, dabane/likhne layak hai ya nahi, aur jagah
     * (0-1000 wale paimane me, screenshot se mel khata hai).
     */
    fun screenInfo(screenWidth: Int, screenHeight: Int): String {
        val root = try {
            rootInActiveWindow
        } catch (ignored: Throwable) {
            null
        } ?: return "(screen jaankari nahi mili — Accessibility on hai?)"
        val lines = mutableListOf<String>()
        val seen = mutableSetOf<String>()
        try {
            collect(root, 0, screenWidth, screenHeight, lines, seen)
        } catch (ignored: Throwable) {
        }
        if (lines.isEmpty()) return "(screen par text nahi mila)"
        return lines.take(120).joinToString("\n")
    }

    private fun collect(
        node: AccessibilityNodeInfo,
        depth: Int,
        screenWidth: Int,
        screenHeight: Int,
        lines: MutableList<String>,
        seen: MutableSet<String>
    ) {
        if (depth > 25 || lines.size >= 160) return
        try {
            if (node.isVisibleToUser) {
                val text = node.text?.toString()?.trim().orEmpty()
                val desc = node.contentDescription?.toString()?.trim().orEmpty()
                val label = when {
                    text.isNotBlank() -> text
                    desc.isNotBlank() -> desc
                    else -> ""
                }
                if (label.isNotBlank()) {
                    val bounds = Rect()
                    node.getBoundsInScreen(bounds)
                    if (bounds.width() > 0 && bounds.height() > 0 &&
                        screenWidth > 0 && screenHeight > 0
                    ) {
                        val cx = (bounds.centerX() * 1000 / screenWidth)
                            .coerceIn(0, 1000)
                        val cy = (bounds.centerY() * 1000 / screenHeight)
                            .coerceIn(0, 1000)
                        val kind = node.className?.toString()
                            ?.substringAfterLast('.').orEmpty()
                        val flags = buildString {
                            if (node.isClickable) append(" dabane-layak")
                            if (node.isEditable) append(" likhne-layak")
                            if (node.isScrollable) append(" scroll-layak")
                            if (node.isFocused) append(" focus-me")
                        }
                        val line = "- \"${label.take(80)}\" [$kind$flags] " +
                            "beech=($cx,$cy)"
                        if (seen.add(line)) lines.add(line)
                    }
                }
            }
            for (i in 0 until node.childCount) {
                val child = try {
                    node.getChild(i)
                } catch (ignored: Throwable) {
                    null
                } ?: continue
                try {
                    collect(child, depth + 1, screenWidth, screenHeight, lines, seen)
                } finally {
                    try {
                        @Suppress("DEPRECATION")
                        child.recycle()
                    } catch (ignored: Throwable) {
                    }
                }
            }
        } catch (ignored: Throwable) {
        }
    }

    suspend fun tap(x: Float, y: Float): Boolean =
        gesture(listOf(x to y), durationMs = 90)

    suspend fun swipe(
        fromX: Float,
        fromY: Float,
        toX: Float,
        toY: Float,
        durationMs: Long = 350
    ): Boolean = gesture(listOf(fromX to fromY, toX to toY), durationMs)

    private suspend fun gesture(
        points: List<Pair<Float, Float>>,
        durationMs: Long
    ): Boolean {
        if (points.isEmpty()) return false
        return try {
            val path = Path()
            path.moveTo(points[0].first, points[0].second)
            for (point in points.drop(1)) {
                path.lineTo(point.first, point.second)
            }
            val stroke = GestureDescription.StrokeDescription(
                path, 0, durationMs.coerceIn(50, 2000)
            )
            val description = GestureDescription.Builder()
                .addStroke(stroke).build()
            suspendCancellableCoroutine { continuation ->
                val dispatched = try {
                    dispatchGesture(
                        description,
                        object : GestureResultCallback() {
                            override fun onCompleted(
                                gestureDescription: GestureDescription?
                            ) {
                                if (continuation.isActive) {
                                    continuation.resume(true)
                                }
                            }

                            override fun onCancelled(
                                gestureDescription: GestureDescription?
                            ) {
                                if (continuation.isActive) {
                                    continuation.resume(false)
                                }
                            }
                        },
                        null
                    )
                } catch (ignored: Throwable) {
                    false
                }
                if (!dispatched && continuation.isActive) {
                    continuation.resume(false)
                }
            }
        } catch (ignored: Throwable) {
            false
        }
    }

    /** Focus wale likhne-khane me text bharo. Na mile toh
     *  clipboard se chipkao. */
    fun typeText(text: String): Boolean {
        if (text.isEmpty()) return false
        return try {
            val root = rootInActiveWindow
            val focused = root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            if (focused != null && focused.isEditable) {
                val args = Bundle()
                args.putCharSequence(
                    AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                    text
                )
                if (focused.performAction(
                        AccessibilityNodeInfo.ACTION_SET_TEXT, args
                    )
                ) {
                    return true
                }
            }
            // Chipkane wala raasta.
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE)
                as? ClipboardManager ?: return false
            clipboard.setPrimaryClip(ClipData.newPlainText("joyride", text))
            val target = focused ?: root?.let { findEditable(it, 0) }
            target?.performAction(AccessibilityNodeInfo.ACTION_PASTE) ?: false
        } catch (ignored: Throwable) {
            false
        }
    }

    private fun findEditable(
        node: AccessibilityNodeInfo,
        depth: Int
    ): AccessibilityNodeInfo? {
        if (depth > 25) return null
        try {
            if (node.isEditable && node.isVisibleToUser) return node
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                val found = findEditable(child, depth + 1)
                if (found != null) return found
            }
        } catch (ignored: Throwable) {
        }
        return null
    }

    fun pressBack(): Boolean = try {
        performGlobalAction(GLOBAL_ACTION_BACK)
    } catch (ignored: Throwable) {
        false
    }

    fun pressHome(): Boolean = try {
        performGlobalAction(GLOBAL_ACTION_HOME)
    } catch (ignored: Throwable) {
        false
    }

    fun pressRecents(): Boolean = try {
        performGlobalAction(GLOBAL_ACTION_RECENTS)
    } catch (ignored: Throwable) {
        false
    }

    /** Naam ya package se app kholo. */
    fun openApp(nameOrPackage: String): Boolean {
        val query = nameOrPackage.trim()
        if (query.isBlank()) return false
        return try {
            val manager = packageManager
            var launch = manager.getLaunchIntentForPackage(query)
            if (launch == null) {
                val main = Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_LAUNCHER)
                val apps = manager.queryIntentActivities(main, 0)
                val match = apps.firstOrNull {
                    it.loadLabel(manager).toString()
                        .equals(query, ignoreCase = true)
                } ?: apps.firstOrNull {
                    it.loadLabel(manager).toString()
                        .contains(query, ignoreCase = true)
                } ?: apps.firstOrNull {
                    it.activityInfo.packageName
                        .contains(query, ignoreCase = true)
                }
                if (match != null) {
                    launch = manager.getLaunchIntentForPackage(
                        match.activityInfo.packageName
                    )
                }
            }
            val intent = launch ?: return false
            intent.addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
            )
            startActivity(intent)
            true
        } catch (ignored: Throwable) {
            false
        }
    }

    companion object {
        @Volatile
        var instance: ControlsService? = null
            private set

        val isConnected: Boolean get() = instance != null
    }
}
