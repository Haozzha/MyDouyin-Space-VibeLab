package dev.margbug.mydouyin.space

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Instrumentation
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo

internal fun openCurrentVideoPage(instrumentation: Instrumentation) {
    val automation = instrumentation.uiAutomation
    val service = automation.serviceInfo
    val originalFlags = service.flags
    automation.serviceInfo = service.apply {
        flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
    }
    fun find(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isVisibleToUser && node.isEnabled &&
            (node.contentDescription?.lines()?.contains("正在播放") == true ||
                node.text?.lines()?.contains("正在播放") == true)
        ) {
            var action: AccessibilityNodeInfo? = node
            while (action != null && !action.isClickable) action = action.parent
            if (action != null) return action
        }
        for (index in 0 until node.childCount) node.getChild(index)?.let { find(it)?.let { return it } }
        return null
    }
    try {
        val deadline = SystemClock.uptimeMillis() + 20_000
        while (SystemClock.uptimeMillis() < deadline) {
            automation.clearCache()
            val displays = automation.windowsOnAllDisplays
            for (index in 0 until displays.size()) {
                for (window in displays.valueAt(index)) {
                    val root = window.root ?: continue
                    if (root.packageName?.toString() != instrumentation.targetContext.packageName) continue
                    if (find(root)?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) return
                }
            }
            SystemClock.sleep(100)
        }
        throw AssertionError("The native capsule did not open the current video page")
    } finally {
        automation.serviceInfo = service.apply { flags = originalFlags }
    }
}
