package dev.margbug.mydouyin.space

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.margbug.mydouyin.space.platform.LaunchActivity
import dev.margbug.mydouyin.space.platform.SpatialApplication
import dev.margbug.mydouyin.tv.core.Mode
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RemoteNavigationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val automation get() = instrumentation.uiAutomation
    private val app get() = instrumentation.targetContext.applicationContext as SpatialApplication

    @Test
    fun phoneOpenSearchAndBackNavigateTheVisibleNativePages() {
        val service = automation.serviceInfo
        val originalFlags = service.flags
        automation.serviceInfo = service.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        app.startActivity(Intent(app, LaunchActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        awaitMain("Application remote did not start") {
            app.store.core is Load.Ready && app.store.remoteWebUrl.isNotBlank()
        }
        val client = onMain { checkNotNull(app.store.client) }
        val original = onMain { Triple(app.store.mode, app.store.page, app.store.query) }
        val remote = checkNotNull(onMain { app.store.remoteWebUrl }.toHttpUrlOrNull()) {
            "The remote endpoint is invalid"
        }
        val remoteKey = checkNotNull(remote.queryParameter("k")) { "The remote endpoint has no key" }
        val prefix = "remote-navigation-${SystemClock.uptimeMillis()}"
        val invalidId = "BV0" + SystemClock.uptimeMillis().toString().takeLast(9).padStart(9, '0')
        fun post(action: String, values: Map<String, String>) {
            val request = Request.Builder()
                .url(remote.newBuilder().encodedPath("/remote/api/$action").query(null).fragment(null).build())
                .header("X-Remote-Key", remoteKey)
                .post(JSONObject(values).toString().toRequestBody("application/json".toMediaType()))
                .build()
            val status = try {
                client.http.newCall(request).execute().use { it.code }
            } catch (_: IOException) {
                throw AssertionError("The remote $action request failed")
            }
            assertTrue("The remote $action request returned HTTP $status", status in 200..299)
        }
        fun assertRemotePlayerVisible() {
            awaitMain("Phone open did not select the native player page") {
                app.store.contentPage == ContentPage.PLAYER && app.store.selected?.id == invalidId
            }
            await("Phone open did not reveal the native close-video control") {
                visibleNode("关闭视频") != null
            }
        }
        try {
            onMain { app.store.closeVideo() }
            click("视频列表")
            await("The video library is not visible before phone open") { visibleNode("刷新") != null }
            onMain { assertEquals(ContentPage.LIBRARY, app.store.contentPage) }

            post("open", mapOf("text" to invalidId))
            assertRemotePlayerVisible()
            post("key", mapOf("key" to "back"))
            awaitMain("Phone back did not close the pending video and return to the library") {
                app.store.contentPage == ContentPage.LIBRARY && app.store.selected == null &&
                    app.store.playback.session == null && !app.store.resolving
            }
            await("Phone back did not reveal the video library") {
                visibleNode("刷新") != null && visibleNode("关闭视频") == null
            }

            post("open", mapOf("text" to invalidId))
            assertRemotePlayerVisible()
            post("search", mapOf("query" to prefix, "mode" to Mode.BILI.id))
            awaitMain("Phone search did not select its query and the native library page") {
                app.store.contentPage == ContentPage.LIBRARY && app.store.page == LibraryPage.SEARCH &&
                    app.store.query == prefix && app.store.mode == Mode.BILI
            }
            await("Phone search did not reveal the native query and search-results view") {
                visibleNode(prefix) != null && visibleNode("搜索结果") != null &&
                    visibleNode("刷新") != null && visibleNode("关闭视频") == null
            }
            onMain { app.store.closeVideo() }
        } finally {
            onMain {
                app.store.closeVideo()
                if (app.store.mode != original.first) app.store.selectMode(original.first)
                app.store.query = original.third
                when (original.second) {
                    LibraryPage.FEED -> app.store.showFeed()
                    LibraryPage.SEARCH -> app.store.search()
                    LibraryPage.HISTORY -> app.store.history()
                }
            }
            try {
                runBlocking { client.deleteRecent(prefix) }
            } finally {
                automation.serviceInfo = service.apply { flags = originalFlags }
            }
        }
    }

    private fun click(label: String) {
        await("Control is missing: $label") { visibleNode(label) != null }
        var target = visibleNode(label)
        while (target != null && !target.isClickable) target = target.parent
        assertTrue("Control rejected its click: $label",
            target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true)
    }

    private fun visibleNode(label: String): AccessibilityNodeInfo? {
        fun find(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            if (node.isVisibleToUser &&
                (node.text?.lines()?.contains(label) == true || node.contentDescription?.lines()?.contains(label) == true) &&
                !Rect().also(node::getBoundsInScreen).isEmpty
            ) return node
            for (index in 0 until node.childCount) node.getChild(index)?.let { find(it)?.let { return it } }
            return null
        }
        automation.clearCache()
        val displays = automation.windowsOnAllDisplays
        for (index in 0 until displays.size()) {
            for (window in displays.valueAt(index)) {
                val root = window.root ?: continue
                if (root.packageName?.toString() != app.packageName) continue
                find(root)?.let { return it }
            }
        }
        return null
    }

    private fun awaitMain(message: String, condition: () -> Boolean) = await(message) { onMain(condition) }

    private fun await(message: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 20_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            SystemClock.sleep(100)
        }
        throw AssertionError(message)
    }

    private fun <T> onMain(block: () -> T): T {
        val result = AtomicReference<Result<T>>()
        instrumentation.runOnMainSync { result.set(runCatching(block)) }
        return result.get().getOrThrow()
    }
}
