package dev.margbug.mydouyin.space

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.media3.common.Player
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.pico.spatial.ui.platform.resize.SpatialContainerUtils
import dev.margbug.mydouyin.space.platform.LaunchActivity
import dev.margbug.mydouyin.space.platform.SpatialApplication
import dev.margbug.mydouyin.tv.core.Mode
import dev.margbug.mydouyin.tv.core.PlayRequest
import dev.margbug.mydouyin.tv.core.PlaySession
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WindowLayoutTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as SpatialApplication
    private val outputPrefix = "window-layout-${SystemClock.uptimeMillis()}"

    @Test
    fun nativeWindowPreservesPlaybackAcrossOrientationAndFullscreenChanges() {
        val serviceInfo = instrumentation.uiAutomation.serviceInfo
        val originalFlags = serviceInfo.flags
        serviceInfo.flags = originalFlags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        instrumentation.uiAutomation.serviceInfo = serviceInfo
        instrumentation.targetContext.startActivity(
            Intent(instrumentation.targetContext, LaunchActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        awaitMain("Application did not start") {
            app.store.core is Load.Ready && activity() != null
        }
        val initialSize = onMain {
            val configuration = activity()!!.resources.configuration
            configuration.screenWidthDp to configuration.screenHeightDp
        }
        val bytes = instrumentation.context.assets.open("landscape.mp4").use { it.readBytes() }
        val server = fixtureServer(bytes)
        val session = PlaySession(
            sessionId = outputPrefix,
            source = Mode.DOUYIN,
            id = outputPrefix,
            title = "Window layout test",
            streamUrl = server.url("/landscape.mp4").toString(),
            streamType = "mp4",
            aspectRatio = 16f / 9f,
            durationSec = 20,
        )
        try {
            resize(1600, 1000)
            awaitSize(1600, 1000)
            val frames = AtomicInteger()
            onMain {
                app.store.closeVideo()
                app.store.resumeWindow()
                app.store.playback.open(session, PlayRequest(Mode.DOUYIN, session.id))
                app.store.playback.player!!.addListener(object : Player.Listener {
                    override fun onRenderedFirstFrame() { frames.incrementAndGet() }
                })
            }
            click("正在播放")
            awaitMain("Fixture did not render") {
                frames.get() > 0 && app.store.playback.positionMs() > 500
            }
            val position = onMain {
                app.store.playback.playWhenReady(false)
                app.store.playback.positionMs()
            }
            val mode = onMain { app.store.mode }
            val page = onMain { app.store.page }
            val query = onMain { app.store.query }

            fun assertPreserved() {
                awaitMain("Paused video was not ready after layout changed") {
                    app.store.playback.player?.playbackState == Player.STATE_READY
                }
                onMain {
                    assertSame(session, app.store.playback.session)
                    assertEquals(PlaybackDestination.EMBEDDED, app.store.playbackDestination)
                    assertEquals(mode, app.store.mode)
                    assertEquals(page, app.store.page)
                    assertEquals(query, app.store.query)
                    assertFalse(app.store.playback.player!!.playWhenReady)
                    assertTrue(
                        "Paused position changed from $position to ${app.store.playback.positionMs()}",
                        abs(app.store.playback.positionMs() - position) < 250,
                    )
                    assertEquals(null, app.store.playback.error)
                }
            }

            requireControl("竖屏")
            requireControl("在 PICO 视窗中播放")
            requireControl("上一个视频")
            requireControl("下一个视频")
            val landscape = capturePattern("landscape")
            click("窗口内全屏")
            awaitMain("Window fullscreen did not open") { app.store.windowFullscreen }
            assertPreserved()
            requireControl("退出窗口内全屏")
            val landscapeFullscreen = capturePattern(
                "landscape-fullscreen", landscape.width().toLong() * landscape.height() * 5 / 4,
            )
            assertTrue(
                "Fullscreen did not enlarge the video: $landscape -> $landscapeFullscreen",
                landscapeFullscreen.width().toLong() * landscapeFullscreen.height() >
                    landscape.width().toLong() * landscape.height() * 5 / 4,
            )
            requireControl("退出窗口内全屏")
            requireControl("上一个视频")
            requireControl("下一个视频")
            click("退出窗口内全屏")
            awaitMain("Window fullscreen did not close") { !app.store.windowFullscreen }

            click("竖屏")
            awaitSize(900, 1200)
            if (findNode("窗口内全屏")?.isVisibleToUser != true) click("正在播放")
            assertPreserved()
            capturePattern("portrait")
            requireControl("横屏")
            requireControl("在 PICO 视窗中播放")
            click("窗口内全屏")
            awaitMain("Portrait fullscreen did not open") { app.store.windowFullscreen }
            assertPreserved()
            capturePattern("portrait-fullscreen")
            requireControl("退出窗口内全屏")
            requireControl("上一个视频")
            requireControl("下一个视频")
            click("退出窗口内全屏")
            awaitMain("Portrait fullscreen did not close") { !app.store.windowFullscreen }
            resize(1100, 900)
            awaitSize(1100, 900)
            assertPreserved()
            capturePattern("custom-size")
            requireControl("窗口内全屏")
            click("横屏")
            awaitSize(1600, 1000)
            assertPreserved()
            capturePattern("landscape-restored")

            click("播放")
            awaitMain("Playback did not continue after restoring the landscape window") {
                app.store.playback.positionMs() > position + 500 &&
                    app.store.playback.player?.isPlaying == true
            }
            writeEvidence(
                "result.txt",
                "landscape=1600x1000dp portrait=900x1200dp custom=1100x900dp\n" +
                    "landscapeVideo=$landscape fullscreenVideo=$landscapeFullscreen\n" +
                    "session=${session.sessionId} pausedPositionMs=$position\n" +
                    "restoredPositionMs=${onMain { app.store.playback.positionMs() }}\n",
            )
        } finally {
            onMain { app.store.closeVideo() }
            runCatching { resize(initialSize.first, initialSize.second) }
                .onFailure { Log.w(TAG, "Could not restore initial window size", it) }
            server.shutdown()
            val client = onMain { app.store.client }
            runBlocking { runCatching { client?.deleteHistory(Mode.DOUYIN, session.id) } }
            serviceInfo.flags = originalFlags
            instrumentation.uiAutomation.serviceInfo = serviceInfo
        }
    }

    private fun fixtureServer(bytes: ByteArray) = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.requestUrl?.encodedPath != "/landscape.mp4") {
                    return MockResponse().setResponseCode(404)
                }
                val range = request.getHeader("Range")?.removePrefix("bytes=")?.split("-", limit = 2)
                val start = range?.firstOrNull()?.toIntOrNull() ?: 0
                val end = range?.getOrNull(1)?.toIntOrNull()?.coerceAtMost(bytes.lastIndex) ?: bytes.lastIndex
                if (start !in bytes.indices || end < start) {
                    return MockResponse().setResponseCode(416)
                        .setHeader("Content-Range", "bytes */${bytes.size}")
                }
                return MockResponse().setHeader("Content-Type", "video/mp4")
                    .setHeader("Accept-Ranges", "bytes").apply {
                        if (range != null) {
                            setResponseCode(206)
                            setHeader("Content-Range", "bytes $start-$end/${bytes.size}")
                        }
                        setBody(Buffer().write(bytes, start, end - start + 1))
                    }
            }
        }
        start()
    }

    private fun activity(): LaunchActivity? =
        ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
            .filterIsInstance<LaunchActivity>().firstOrNull()

    private fun resize(widthDp: Int, heightDp: Int) = onMain {
        val activity = checkNotNull(activity()) { "No resumed spatial activity" }
        val density = activity.resources.displayMetrics.density
        assertTrue(
            "Native resize request was rejected",
            SpatialContainerUtils.resizeCurrentWindowContainer(
                activity, (widthDp * density).roundToInt(), (heightDp * density).roundToInt(),
            ),
        )
    }

    private fun awaitSize(widthDp: Int, heightDp: Int) {
        awaitMain("Window did not resize to ${widthDp}x${heightDp}dp") {
            val configuration = activity()?.resources?.configuration
            configuration != null &&
                configuration.screenWidthDp == widthDp && configuration.screenHeightDp == heightDp
        }
        writeEvidence("${widthDp}x${heightDp}-windows.txt", shell("dumpsys window windows"))
    }

    private fun click(label: String) {
        requireControl(label)
        var node = findNode(label)
        while (node != null && !node.isClickable) node = node.parent
        assertTrue("Control did not accept click: $label", node?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true)
    }

    private fun requireControl(label: String) {
        await("Control missing: $label") { findNode(label)?.isVisibleToUser == true }
        val node = checkNotNull(findNode(label))
        val bounds = Rect().also(node::getBoundsInScreen)
        var root = node
        while (true) root = root.parent ?: break
        val windowBounds = Rect().also(root::getBoundsInScreen)
        assertFalse("Control has no visible bounds: $label", bounds.isEmpty)
        assertTrue("Control extends outside its window: $label $bounds in $windowBounds", windowBounds.contains(bounds))
    }

    private fun findNode(label: String): AccessibilityNodeInfo? {
        fun find(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            if (node.text?.toString() == label || node.contentDescription?.toString() == label) return node
            for (index in 0 until node.childCount) {
                node.getChild(index)?.let { child -> find(child)?.let { return it } }
            }
            return null
        }
        val roots = instrumentation.uiAutomation.windows.mapNotNull { it.root }
        for (root in roots) {
            if (root.packageName?.toString() == app.packageName) find(root)?.let { return it }
        }
        return null
    }

    private fun capturePattern(name: String, minimumArea: Long = 0): Rect {
        val output = File(app.getExternalFilesDir(null), "$outputPrefix-$name.png")
        val deadline = SystemClock.uptimeMillis() + 15_000
        SystemClock.sleep(300)
        do {
            shell("screencap --spatial --size 1920x1080 -p ${output.absolutePath}")
            val bitmap = BitmapFactory.decodeFile(output.absolutePath)
            if (bitmap != null) {
                val bounds = findPattern(bitmap)
                bitmap.recycle()
                if (bounds != null && bounds.width().toLong() * bounds.height() > minimumArea) {
                    Log.i(TAG, "$name video=$bounds screenshot=${output.absolutePath}")
                    return bounds
                }
            }
            SystemClock.sleep(250)
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError("No six-color video pattern in ${output.absolutePath}")
    }

    private fun findPattern(bitmap: Bitmap): Rect? {
        // The shared testsrc2 fixture has red, green, yellow, blue, magenta, cyan bars.
        val bounds = Rect(bitmap.width, bitmap.height, 0, 0)
        var rows = 0
        for (y in 0 until bitmap.height step 3) {
            var expected = 0
            var sequenceStart = 0
            var runStart = 0
            var previous = -1
            for (x in 0..bitmap.width step 2) {
                val color = if (x < bitmap.width) fixtureColor(bitmap.getPixel(x, y)) else -1
                if (color == previous) continue
                if (previous >= 0 && x - runStart >= 12) {
                    if (previous == expected) {
                        if (expected == 0) sequenceStart = runStart
                        expected++
                    } else {
                        expected = if (previous == 0) 1 else 0
                        if (expected == 1) sequenceStart = runStart
                    }
                    if (expected == 6) {
                        bounds.left = minOf(bounds.left, sequenceStart)
                        bounds.right = maxOf(bounds.right, x)
                        bounds.top = minOf(bounds.top, y)
                        bounds.bottom = maxOf(bounds.bottom, y + 1)
                        rows++
                        break
                    }
                }
                previous = color
                runStart = x
            }
        }
        return bounds.takeIf { rows >= 12 }
    }

    private fun fixtureColor(pixel: Int): Int {
        val red = pixel shr 16 and 255
        val green = pixel shr 8 and 255
        val blue = pixel and 255
        val high = maxOf(red, green, blue)
        val low = minOf(red, green, blue)
        if (high < 140 || high - low < 90) return -1
        val threshold = low + (high - low) * 0.65f
        val redOn = red > threshold
        val greenOn = green > threshold
        val blueOn = blue > threshold
        return when {
            redOn && !greenOn && !blueOn -> 0
            greenOn && !redOn && !blueOn -> 1
            redOn && greenOn && !blueOn -> 2
            blueOn && !redOn && !greenOn -> 3
            redOn && blueOn && !greenOn -> 4
            greenOn && blueOn && !redOn -> 5
            else -> -1
        }
    }

    private fun writeEvidence(name: String, text: String) =
        File(app.getExternalFilesDir(null), "$outputPrefix-$name").writeText(text)

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(
            instrumentation.uiAutomation.executeShellCommand(command),
        ).use { it.readBytes().toString(Charsets.UTF_8) }

    private fun awaitMain(message: String, condition: () -> Boolean) = await(message) { onMain(condition) }

    private fun await(message: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 30_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            SystemClock.sleep(100)
        }
        val state = onMain {
            val configuration = activity()?.resources?.configuration
            "size=${configuration?.screenWidthDp}x${configuration?.screenHeightDp} " +
                "fullscreen=${app.store.windowFullscreen} session=${app.store.playback.session?.sessionId} " +
                "position=${app.store.playback.positionMs()} error=${app.store.playback.error}"
        }
        throw AssertionError("$message: $state")
    }

    private fun <T> onMain(block: () -> T): T {
        val result = AtomicReference<Result<T>>()
        instrumentation.runOnMainSync { result.set(runCatching(block)) }
        return result.get().getOrThrow()
    }

    private companion object {
        const val TAG = "WindowLayoutTest"
    }
}
