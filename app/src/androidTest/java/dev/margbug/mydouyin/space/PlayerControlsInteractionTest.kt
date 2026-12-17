package dev.margbug.mydouyin.space

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inspector.WindowInspector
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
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
class PlayerControlsInteractionTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val automation get() = instrumentation.uiAutomation
    private val app get() = instrumentation.targetContext.applicationContext as SpatialApplication
    private val outputPrefix = "player-controls-${SystemClock.uptimeMillis()}"
    private val evidence = mutableListOf<String>()

    @Test
    fun progressActionsAndPointerDragSeekTheVideoWithoutChangingPauseState() = withFixture { session ->
        click("暂停")
        awaitMain("Pause button did not stop the player") { !app.store.playback.player!!.playWhenReady }
        assertPaused()

        seekWithAccessibility(0.65f)
        assertPaused()
        captureVideo("landscape-seek")
        dragProgress(0.25f)
        assertPaused()
        onMain { assertSame(session, app.store.playback.session) }

        click("竖屏")
        awaitSize(900, 1200)
        seekWithAccessibility(0.4f)
        assertPaused()
        dragProgress(0.6f)
        assertPaused()
        captureVideo("portrait-seek")

        val fullscreenPosition = onMain { app.store.playback.positionMs() }
        val fullscreenPlayer = onMain { app.store.playback.player }
        click("窗口内全屏")
        awaitMain("Window fullscreen did not open") { app.store.windowFullscreen }
        target("退出窗口内全屏")
        val hiddenControls = listOf(
            "播放", "暂停", "播放进度", "上一个视频", "下一个视频",
            "关闭视频", "窗口内全屏", "在 PICO 视窗中播放", "详情", "评论", "横屏", "竖屏",
            "视频列表", "正在播放", "观看记录", "手机助手", "账号", "设置",
        )
        await("Window fullscreen retained normal controls") {
            hiddenControls.none { targetOrNull(it, requireEnabled = false) != null }
        }
        assertPaused()
        onMain {
            assertSame(fullscreenPlayer, app.store.playback.player)
            assertSame(session, app.store.playback.session)
            assertTrue(abs(app.store.playback.positionMs() - fullscreenPosition) < 100)
        }
        captureVideo("fullscreen-video")
        click("退出窗口内全屏")
        awaitMain("Window fullscreen did not close") { !app.store.windowFullscreen }
        awaitSize(900, 1200)
        target("播放")
        target("播放进度")
        onMain {
            assertSame(fullscreenPlayer, app.store.playback.player)
            assertTrue(abs(app.store.playback.positionMs() - fullscreenPosition) < 100)
        }
        seekWithAccessibility(0.3f)
        assertPaused()
        evidence += "fullscreen hid normal controls and restored portrait controls without changing the paused session"

        val pausedPosition = onMain { app.store.playback.positionMs() }
        click("播放")
        awaitMain("Play button did not resume the sought video") {
            app.store.playback.player?.isPlaying == true &&
                app.store.playback.positionMs() > pausedPosition + 500
        }
        onMain {
            assertSame(session, app.store.playback.session)
            assertEquals(null, app.store.playback.error)
        }
        evidence += "resume from=$pausedPosition to=${onMain { app.store.playback.positionMs() }}"
    }

    @Test
    fun sharedIconTooltipsStayVisibleAndDoNotBlockThePauseButton() = withFixture { session ->
        val originalPlayer = onMain { app.store.playback.player }
        // Official spatial TabBar hover requires native controller rays and has separate controller coverage.
        val labels = listOf("暂停", "刷新", "关闭视频", "窗口内全屏")
        for (label in labels) {
            if (label == "刷新") click("视频列表")
            else if (label == "关闭视频") click("正在播放")
            val target = target(label)
            var hoverFailure: Throwable? = null
            recordEvidence("hover begin label=$label targetWindow=${target.windowId} bounds=${target.bounds} ${windowSummary()}")
            try {
                mouse(target, MotionEvent.ACTION_HOVER_MOVE)
                await("Tooltip never became visible for $label") {
                    mouse(target, MotionEvent.ACTION_HOVER_MOVE)
                    textVisible(label).also { visible ->
                        recordEvidence("hover waiting label=$label visible=$visible ${windowSummary()}")
                    }
                }
                val samples = mutableListOf<String>()
                repeat(12) {
                    mouse(target, MotionEvent.ACTION_HOVER_MOVE)
                    val current = targetOrNull(label)
                    val visible = textVisible(label)
                    val sameWindow = current?.windowId == target.windowId
                    val clickable = current?.node?.isClickable == true
                    val pointerHits = current?.bounds?.contains(target.bounds.centerX(), target.bounds.centerY()) == true
                    samples += "$it visible=$visible sameWindow=$sameWindow clickable=$clickable pointerHits=$pointerHits"
                    recordEvidence("hover sample label=$label ${samples.last()} ${windowSummary()}")
                    assertTrue("Tooltip flickered for $label: ${samples.joinToString()}", visible)
                    assertTrue("Hovered button changed windows: $label", sameWindow)
                    assertTrue("Tooltip blocked the button: $label", clickable)
                    assertTrue("Hovered action moved away from the pointer: $label", pointerHits)
                    onMain {
                        assertSame(originalPlayer, app.store.playback.player)
                        assertSame(session, app.store.playback.session)
                    }
                    SystemClock.sleep(120)
                }
                if (label == "暂停") {
                    captureVideo("pause-tooltip")
                    val down = SystemClock.uptimeMillis()
                    mouse(target, MotionEvent.ACTION_DOWN, down)
                    mouse(target, MotionEvent.ACTION_UP, down)
                    awaitMain("Hovering tooltip intercepted the pause click") {
                        app.store.playback.player?.playWhenReady == false
                    }
                    assertPaused()
                }
            } catch (failure: Throwable) {
                hoverFailure = failure
                recordEvidence("hover failure label=$label ${failure.javaClass.simpleName}: ${failure.message}")
                throw failure
            } finally {
                try {
                    leaveHover(target)
                } catch (cleanupFailure: Throwable) {
                    recordEvidence("hover exit failure label=$label ${cleanupFailure.message}")
                    val firstFailure = hoverFailure
                    if (firstFailure == null) throw cleanupFailure
                    firstFailure.addSuppressed(cleanupFailure)
                }
            }
            await("Tooltip did not disappear after leaving $label") {
                leaveHover(target)
                !textVisible(label) && (label != "暂停" || !textVisible("播放"))
            }
        }
    }

    private fun seekWithAccessibility(fraction: Float) {
        val target = target("播放进度")
        val range = checkNotNull(target.node.rangeInfo) { "Progress bar exposes no range" }
        val progress = range.min + (range.max - range.min) * fraction
        val duration = onMain { app.store.playback.durationMs() }
        assertTrue(
            "Progress bar rejected ACTION_SET_PROGRESS",
            target.node.performAction(
                AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id,
                Bundle().apply {
                    putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, progress)
                },
            ),
        )
        awaitPosition((duration * fraction).toLong(), 900)
        evidence += "accessibility range=${range.min}..${range.max} requested=$progress " +
            "duration=$duration position=${onMain { app.store.playback.positionMs() }}"
    }

    private fun dragProgress(fraction: Float) {
        val target = target("播放进度")
        val duration = onMain { app.store.playback.durationMs() }
        val currentFraction = onMain { app.store.playback.positionMs().toFloat() / duration }
        val inset = target.bounds.height() / 2f
        val usable = target.bounds.width() - inset * 2
        val startX = target.bounds.left + inset + usable * currentFraction
        val endX = target.bounds.left + inset + usable * fraction
        val y = target.bounds.exactCenterY()
        val down = SystemClock.uptimeMillis()
        touch(target, MotionEvent.ACTION_DOWN, startX, y, down)
        try {
            repeat(16) { step ->
                val x = startX + (endX - startX) * (step + 1) / 16f
                touch(target, MotionEvent.ACTION_MOVE, x, y, down)
                SystemClock.sleep(20)
            }
        } finally {
            touch(target, MotionEvent.ACTION_UP, endX, y, down)
        }
        awaitPosition((duration * fraction).toLong(), 1_200)
        evidence += "drag display=${target.displayId} bounds=${target.bounds} " +
            "fraction=$fraction position=${onMain { app.store.playback.positionMs() }}"
    }

    private fun awaitPosition(expected: Long, tolerance: Long) =
        awaitMain("Seeking did not reach $expected ms") {
            val playback = app.store.playback
            playback.player?.playbackState == Player.STATE_READY &&
                abs(playback.positionMs() - expected) <= tolerance
        }

    private fun assertPaused() {
        awaitMain("Player did not remain paused and ready") {
            app.store.playback.player?.let { !it.playWhenReady && it.playbackState == Player.STATE_READY } == true
        }
        val position = onMain { app.store.playback.positionMs() }
        SystemClock.sleep(350)
        onMain {
            assertFalse(app.store.playback.player!!.playWhenReady)
            assertTrue(
                "Paused clock advanced from $position to ${app.store.playback.positionMs()}",
                abs(app.store.playback.positionMs() - position) < 100,
            )
        }
    }

    private fun mouse(target: Target, action: Int, downTime: Long = SystemClock.uptimeMillis()) {
        inject(target, action, target.bounds.exactCenterX(), target.bounds.exactCenterY(), downTime, true)
    }

    private fun leaveHover(target: Target) {
        val window = checkNotNull(appWindows().filter { it.displayId == target.displayId }.maxByOrNull {
            val bounds = Rect().also(it::getBoundsInScreen)
            bounds.width().toLong() * bounds.height()
        })
        val bounds = Rect().also(window::getBoundsInScreen)
        val content = Target(checkNotNull(window.root), bounds, window.id, window.displayId)
        // The detached capsule shares the main window's origin in injected pointer coordinates.
        inject(content, MotionEvent.ACTION_HOVER_MOVE, bounds.right - 16f, bounds.exactCenterY(),
            SystemClock.uptimeMillis(), true)
    }

    private fun touch(target: Target, action: Int, x: Float, y: Float, downTime: Long) {
        inject(target, action, x, y, downTime, false)
    }

    private fun inject(target: Target, action: Int, x: Float, y: Float, downTime: Long, mouse: Boolean) {
        val event = checkNotNull(
            MotionEvent.obtain(
                downTime, SystemClock.uptimeMillis(), action, 1,
                arrayOf(MotionEvent.PointerProperties().apply {
                    id = 0
                    toolType = if (mouse) MotionEvent.TOOL_TYPE_MOUSE else MotionEvent.TOOL_TYPE_FINGER
                }),
                arrayOf(MotionEvent.PointerCoords().apply {
                    this.x = x
                    this.y = y
                    pressure = if (action == MotionEvent.ACTION_UP || mouse) 0f else 1f
                    size = 1f
                }),
                0, if (mouse && action == MotionEvent.ACTION_DOWN) MotionEvent.BUTTON_PRIMARY else 0,
                1f, 1f, 0, 0,
                if (mouse) InputDevice.SOURCE_MOUSE else InputDevice.SOURCE_TOUCHSCREEN,
                target.displayId, 0, MotionEvent.CLASSIFICATION_NONE,
            ),
        )
        try {
            val started = SystemClock.uptimeMillis()
            val input = "input action=${MotionEvent.actionToString(action)} display=${target.displayId} " +
                "window=${target.windowId} mouse=$mouse x=$x y=$y"
            recordEvidence("$input begin=$started")
            val accepted = automation.injectInputEvent(event, true)
            recordEvidence("$input accepted=$accepted elapsedMs=${SystemClock.uptimeMillis() - started}")
            if (mouse) recordEvidence("input windows ${windowSummary()}")
            assertTrue(
                "Input injection rejected action=$action display=${target.displayId} x=$x y=$y",
                accepted,
            )
        } finally {
            event.recycle()
        }
    }

    private data class Target(
        val node: AccessibilityNodeInfo,
        val bounds: Rect,
        val windowId: Int,
        val displayId: Int,
    )

    private fun target(label: String): Target {
        await("Control is missing or disabled: $label") { targetOrNull(label) != null }
        return checkNotNull(targetOrNull(label))
    }

    private fun targetOrNull(label: String, requireEnabled: Boolean = true): Target? {
        fun find(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            if (node.isVisibleToUser && (!requireEnabled || node.isEnabled) &&
                (node.text?.lines()?.contains(label) == true ||
                    node.contentDescription?.lines()?.contains(label) == true)
            ) {
                var actionable: AccessibilityNodeInfo? = node
                while (actionable != null && !actionable.isClickable && actionable.rangeInfo == null) {
                    actionable = actionable.parent
                }
                if (actionable != null) return actionable
            }
            for (index in 0 until node.childCount) node.getChild(index)?.let { find(it)?.let { return it } }
            return null
        }
        for (window in appWindows()) {
            val node = window.root?.let(::find) ?: continue
            return Target(node, Rect().also(node::getBoundsInScreen), window.id, window.displayId)
        }
        return null
    }

    private fun textVisible(label: String): Boolean {
        val observation = onMain {
            fun find(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
                if (node.isVisibleToUser && node.text?.toString() == label &&
                    !node.isClickable &&
                    !Rect().also(node::getBoundsInScreen).isEmpty
                ) return node
                for (index in 0 until node.childCount) node.getChild(index)?.let { find(it)?.let { return it } }
                return null
            }
            WindowInspector.getGlobalWindowViews().firstNotNullOfOrNull { root ->
                if (!root.isAttachedToWindow || !root.isShown || root.windowVisibility != View.VISIBLE) {
                    return@firstNotNullOfOrNull null
                }
                // Visual-only tooltips are absent from UiAutomation's interactive windows.
                val node = root.createAccessibilityNodeInfo()
                node.setQueryFromAppProcessEnabled(root, true)
                find(node)?.let {
                    "root=${System.identityHashCode(root)} window=${it.windowId} " +
                        "bounds=${Rect().also(it::getBoundsInScreen)}"
                }
            }
        }
        recordEvidence("text label=$label visible=${observation != null} ${observation.orEmpty()}")
        return observation != null
    }

    private fun appWindows(): List<AccessibilityWindowInfo> {
        automation.clearCache()
        val displays = automation.windowsOnAllDisplays
        return buildList {
            for (index in 0 until displays.size()) {
                addAll(displays.valueAt(index).filter { it.root?.packageName?.toString() == app.packageName })
            }
        }
    }

    private fun windowSummary(): String = appWindows().joinToString(prefix = "windows=[", postfix = "]") {
        "id=${it.id} display=${it.displayId} title=${it.title} active=${it.isActive} " +
            "focused=${it.isFocused} bounds=${Rect().also(it::getBoundsInScreen)}"
    }

    private fun recordEvidence(message: String) {
        evidence += message
        File(app.getExternalFilesDir(null), "$outputPrefix-result.txt").appendText("$message\n")
    }

    private fun click(label: String) {
        assertTrue("Control rejected its click: $label", target(label).node.performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }

    private fun withFixture(block: (PlaySession) -> Unit) {
        val service = automation.serviceInfo
        val oldFlags = service.flags
        automation.serviceInfo = service.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        app.startActivity(Intent(app, LaunchActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        awaitMain("Spatial application did not start") { app.store.core is Load.Ready && activity() != null }
        val originalSize = onMain {
            activity()!!.resources.configuration.let { it.screenWidthDp to it.screenHeightDp }
        }
        val releaseMedia = CountDownLatch(1)
        val server = fixtureServer(releaseMedia)
        val session = PlaySession(
            sessionId = outputPrefix, source = Mode.DOUYIN, id = outputPrefix,
            title = "Player controls test $outputPrefix", streamUrl = server.url("/landscape.mp4").toString(),
            streamType = "mp4", aspectRatio = 16f / 9f, durationSec = 0,
        )
        try {
            resize(1600, 1000)
            val frames = AtomicInteger()
            onMain {
                app.store.closeVideo()
                app.store.resumeWindow()
            }
            await("Previous progress control did not leave composition") {
                targetOrNull("播放进度", requireEnabled = false) == null
            }
            onMain {
                app.store.playback.open(session, PlayRequest(Mode.DOUYIN, session.id))
                app.store.playback.player!!.addListener(object : Player.Listener {
                    override fun onRenderedFirstFrame() { frames.incrementAndGet() }
                })
            }
            click("正在播放")
            await("New viewer did not compose before media metadata arrived") {
                textVisible(session.title) && targetOrNull("播放进度", requireEnabled = false) != null
            }
            // The SDK does not publish disabled slider semantics. Observe the cold
            // viewer across its 250 ms metadata polling interval while HTTP is gated.
            repeat(3) {
                SystemClock.sleep(300)
                onMain {
                    assertSame(session, app.store.playback.session)
                    assertEquals("Metadata arrived before the cold slider was observed", 0L, app.store.playback.durationMs())
                }
                assertTrue("New viewer title disappeared", textVisible(session.title))
                val initialProgress = checkNotNull(targetOrNull("播放进度", requireEnabled = false))
                val range = checkNotNull(initialProgress.node.rangeInfo) { "Cold progress control exposes no range" }
                evidence += "initial sample=$it duration=0 range=${range.min}..${range.max} current=${range.current}"
            }
            releaseMedia.countDown()
            awaitMain("Fixture did not render and start playing") {
                frames.get() > 0 && app.store.playback.player?.isPlaying == true &&
                    app.store.playback.positionMs() > 500
            }
            block(session)
        } catch (failure: Throwable) {
            evidence += "FAILURE ${failure.message}"
            runCatching { captureVideo("failure") }
            throw failure
        } finally {
            releaseMedia.countDown()
            File(app.getExternalFilesDir(null), "$outputPrefix-result.txt").writeText(evidence.joinToString("\n"))
            onMain { app.store.closeVideo() }
            runCatching { resize(originalSize.first, originalSize.second) }
            server.shutdown()
            val client = onMain { app.store.client }
            runBlocking { runCatching { client?.deleteHistory(Mode.DOUYIN, session.id) } }
            automation.serviceInfo = service.apply { flags = oldFlags }
        }
    }

    private fun fixtureServer(releaseMedia: CountDownLatch): MockWebServer {
        val bytes = instrumentation.context.assets.open("landscape.mp4").use { it.readBytes() }
        return MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    if (request.requestUrl?.encodedPath != "/landscape.mp4") return MockResponse().setResponseCode(404)
                    if (!releaseMedia.await(20, TimeUnit.SECONDS)) return MockResponse().setResponseCode(503)
                    val range = request.getHeader("Range")?.removePrefix("bytes=")?.split("-", limit = 2)
                    val start = range?.firstOrNull()?.toIntOrNull() ?: 0
                    val end = range?.getOrNull(1)?.toIntOrNull()?.coerceAtMost(bytes.lastIndex) ?: bytes.lastIndex
                    if (start !in bytes.indices || end < start) {
                        return MockResponse().setResponseCode(416).setHeader("Content-Range", "bytes */${bytes.size}")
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
    }

    private fun activity(): LaunchActivity? =
        ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
            .filterIsInstance<LaunchActivity>().firstOrNull()

    private fun resize(width: Int, height: Int) {
        onMain {
            val activity = checkNotNull(activity())
            val density = activity.resources.displayMetrics.density
            assertTrue(SpatialContainerUtils.resizeCurrentWindowContainer(
                activity, (width * density).roundToInt(), (height * density).roundToInt(),
            ))
        }
        awaitSize(width, height)
    }

    private fun awaitSize(width: Int, height: Int) = awaitMain("Window did not resize to $width x $height") {
        activity()?.resources?.configuration?.let { it.screenWidthDp == width && it.screenHeightDp == height } == true
    }

    private fun captureVideo(name: String) {
        val output = File(app.getExternalFilesDir(null), "$outputPrefix-$name.png")
        ParcelFileDescriptor.AutoCloseInputStream(
            automation.executeShellCommand("screencap --spatial --size 1920x1080 -p ${output.absolutePath}"),
        ).use { it.readBytes() }
        val bitmap = checkNotNull(BitmapFactory.decodeFile(output.absolutePath)) { "No spatial screenshot" }
        var colored = 0
        for (y in bitmap.height / 4 until bitmap.height * 4 / 5 step 2) {
            for (x in bitmap.width / 4 until bitmap.width * 4 / 5 step 2) {
                val pixel = bitmap.getPixel(x, y)
                val red = pixel shr 16 and 255
                val green = pixel shr 8 and 255
                val blue = pixel and 255
                if (maxOf(red, green, blue) > 140 && maxOf(red, green, blue) - minOf(red, green, blue) > 100) colored++
            }
        }
        bitmap.recycle()
        assertTrue("No visible test-video pixels after $name: $colored", colored > 2_000)
        evidence += "$name spatialVideoPixels=$colored"
    }

    private fun awaitMain(message: String, condition: () -> Boolean) = await(message) { onMain(condition) }

    private fun await(message: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 15_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            SystemClock.sleep(100)
        }
        val state = onMain {
            "position=${app.store.playback.positionMs()} duration=${app.store.playback.durationMs()} " +
                "playing=${app.store.playback.player?.playWhenReady} error=${app.store.playback.error}"
        }
        throw AssertionError("$message; $state")
    }

    private fun <T> onMain(block: () -> T): T {
        val result = AtomicReference<Result<T>>()
        instrumentation.runOnMainSync { result.set(runCatching(block)) }
        return result.get().getOrThrow()
    }
}
