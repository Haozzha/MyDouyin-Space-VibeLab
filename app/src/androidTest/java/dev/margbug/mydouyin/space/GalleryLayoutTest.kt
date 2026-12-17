package dev.margbug.mydouyin.space

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.pico.spatial.ui.platform.resize.SpatialContainerUtils
import dev.margbug.mydouyin.space.platform.LaunchActivity
import dev.margbug.mydouyin.space.platform.SpatialApplication
import dev.margbug.mydouyin.tv.core.MediaCard
import dev.margbug.mydouyin.tv.core.Mode
import dev.margbug.mydouyin.tv.core.ProgressReport
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.ConcurrentHashMap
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
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GalleryLayoutTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val automation get() = instrumentation.uiAutomation
    private val app get() = instrumentation.targetContext.applicationContext as SpatialApplication
    private val prefix = "gallery-layout-${SystemClock.uptimeMillis()}"
    private val evidence = mutableListOf<String>()

    @Test
    fun nativeCapsuleAndResponsiveGalleryFitLandscapePortraitAndMinimumWindows() {
        val service = automation.serviceInfo
        val originalFlags = service.flags
        automation.serviceInfo = service.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        app.startActivity(Intent(app, LaunchActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        awaitMain("Application did not start") { app.store.core is Load.Ready && activity() != null }
        val originalSize = onMain {
            activity()!!.resources.configuration.let { it.screenWidthDp to it.screenHeightDp }
        }
        val originalPage = onMain { app.store.page }
        val client = onMain { checkNotNull(app.store.client) }
        val requested = ConcurrentHashMap.newKeySet<String>()
        val covers = List(8) { index -> thumbnail(index) }
        val server = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.requestUrl?.encodedPath.orEmpty()
                    val index = path.removePrefix("/$prefix/").removeSuffix(".png").toIntOrNull()
                    if (index == null || index !in covers.indices) return MockResponse().setResponseCode(404)
                    requested.add(path)
                    return MockResponse().setHeader("Content-Type", "image/png")
                        .setBody(Buffer().write(covers[index]))
                }
            }
            start()
        }
        val cards = List(8) { index ->
            MediaCard(
                source = Mode.DOUYIN,
                id = "$prefix-$index",
                title = "Gallery ${index + 1} $prefix",
                author = "Gallery author ${index + 1}",
                cover = server.url("/$prefix/$index.png").toString(),
                durationSec = 120 + index,
            )
        }
        try {
            onMain { app.store.closeVideo() }
            runBlocking {
                cards.forEach { card ->
                    client.reportProgress(
                        ProgressReport(
                            sessionId = card.id, source = card.source, id = card.id,
                            positionSec = 1, durationSec = card.durationSec, card = card,
                        ),
                    )
                }
            }
            click("观看记录")
            awaitMain("History did not contain all fixture cards") {
                val shown = (app.store.catalog as? Load.Ready)?.value?.cards.orEmpty()
                cards.all { expected -> shown.any { it.id == expected.id } }
            }
            val orderedCards = onMain {
                (app.store.catalog as Load.Ready).value.cards.take(8)
            }
            assertTrue("Fixture history entries are not the most recent cards",
                orderedCards.all { shown -> cards.any { it.id == shown.id } })
            var checkedScrollRetention = false
            for ((width, height) in listOf(1600 to 1000, 900 to 1200, 800 to 720)) {
                resize(width, height)
                click("刷新")
                awaitMain("History did not reload") { app.store.catalog is Load.Ready }
                val columns = if (width > height) 4 else 2
                val firstCards = orderedCards.take(columns)
                val lastCards = orderedCards.takeLast(columns)
                val firstRow = firstCards.map { control(it.title) }.sortedBy { it.bounds.left }
                val firstBounds = firstCards.associate { it.title to Rect(control(it.title).bounds) }
                assertRow(firstRow, "$width x $height first row")
                assertCapsule(firstRow.first().windowId)
                await("Gallery did not request the first $columns fixture thumbnails") {
                    firstCards.all { shown ->
                        val index = cards.indexOfFirst { it.id == shown.id }
                        requested.contains("/$prefix/$index.png")
                    }
                }
                capture("$width-$height-first-row")
                val expectedHeight = firstRow.first().bounds.height()
                val scrolled = !lastCards.all { fullyVisible(it.title, expectedHeight) }
                repeat(6) {
                    if (!lastCards.all { fullyVisible(it.title, expectedHeight) }) scrollOneRow(firstRow)
                }
                await("Last gallery row is not visible at $width x $height") {
                    lastCards.all { fullyVisible(it.title, expectedHeight) }
                }
                val secondRow = lastCards.map { control(it.title) }.sortedBy { it.bounds.left }
                assertRow(secondRow, "$width x $height last row")
                assertEquals("Rows are split between windows", firstRow.first().windowId, secondRow.first().windowId)
                for (index in firstRow.indices) {
                    assertTrue("Column moved between rows at $width x $height",
                        abs(firstRow[index].bounds.left - secondRow[index].bounds.left) <= 4)
                }
                await("Gallery did not request all fixture thumbnails") { requested.size == cards.size }
                capture("$width-$height-second-row")
                evidence += "$width x $height first=${firstRow.map { it.bounds }} second=${secondRow.map { it.bounds }}"
                if (scrolled) {
                    val savedBounds = lastCards.associate { it.title to Rect(control(it.title).bounds) }
                    click("正在播放")
                    control("播放")
                    click("观看记录")
                    awaitMain("History did not reload after leaving the viewer") { app.store.catalog is Load.Ready }
                    await("History lost its scroll position after leaving the viewer at $width x $height") {
                        savedBounds.all { (title, bounds) -> hasBounds(title, bounds) }
                    }
                    capture("$width-$height-restored-history")
                    checkedScrollRetention = true
                    evidence += "$width x $height retained=${savedBounds.values}"
                    repeat(6) {
                        if (!firstBounds.all { (title, bounds) -> hasBounds(title, bounds) }) {
                            scrollOneRow(secondRow, forward = false)
                        }
                    }
                    await("Gallery did not return to its first row before the next resize") {
                        firstBounds.all { (title, bounds) -> hasBounds(title, bounds) }
                    }
                }
            }
            assertTrue("No window size exercised scroll retention", checkedScrollRetention)
        } catch (failure: Throwable) {
            evidence += "FAILURE ${failure.message}"
            runCatching { capture("failure") }
            throw failure
        } finally {
            runBlocking {
                cards.forEach { card -> runCatching { client.deleteHistory(card.source, card.id) } }
            }
            onMain {
                when (originalPage) {
                    LibraryPage.HISTORY -> app.store.history()
                    LibraryPage.SEARCH -> app.store.search()
                    LibraryPage.FEED -> app.store.showFeed()
                }
            }
            runCatching { resize(originalSize.first, originalSize.second) }
            server.shutdown()
            automation.serviceInfo = service.apply { flags = originalFlags }
            File(app.getExternalFilesDir(null), "$prefix-result.txt").writeText(evidence.joinToString("\n"))
        }
    }

    private fun assertRow(row: List<Control>, label: String) {
        for ((left, right) in row.zipWithNext()) {
            assertEquals("Fixture cards are split between windows", left.windowId, right.windowId)
            assertTrue("Gallery row is not aligned at $label: ${row.map { it.bounds }}",
                abs(left.bounds.top - right.bounds.top) <= 4)
            assertTrue("Gallery columns overlap at $label", left.bounds.right <= right.bounds.left)
            assertTrue("Gallery columns differ in width at $label",
                abs(left.bounds.width() - right.bounds.width()) <= 4)
        }
        row.forEach { target ->
            assertTrue("Gallery card is outside its viewport at $label: ${target.bounds} / ${target.viewport}",
                target.viewport.contains(target.bounds))
        }
    }

    private fun fullyVisible(title: String, height: Int): Boolean {
        val target = controlOrNull(title) ?: return false
        return target.viewport.contains(target.bounds) && target.bounds.height() >= height - 4
    }

    private fun hasBounds(title: String, expected: Rect): Boolean {
        val bounds = controlOrNull(title)?.bounds ?: return false
        return abs(bounds.left - expected.left) <= 4 && abs(bounds.top - expected.top) <= 4 &&
            abs(bounds.right - expected.right) <= 4 && abs(bounds.bottom - expected.bottom) <= 4
    }

    private fun scrollOneRow(firstRow: List<Control>, forward: Boolean = true) {
        val target = firstRow.first()
        val viewport = target.viewport
        val x = (firstRow[0].bounds.right + firstRow[1].bounds.left) / 2f
        val start = if (forward) viewport.bottom - 24f else viewport.top + 24f
        val end = if (forward) {
            maxOf(viewport.top + 24f, start - target.bounds.height() * 0.85f)
        } else {
            minOf(viewport.bottom - 24f, start + target.bounds.height() + 40f)
        }
        val downTime = SystemClock.uptimeMillis()
        fun touch(action: Int, y: Float) {
            val event = checkNotNull(MotionEvent.obtain(
                downTime, SystemClock.uptimeMillis(), action, 1,
                arrayOf(MotionEvent.PointerProperties().apply {
                    id = 0
                    toolType = MotionEvent.TOOL_TYPE_FINGER
                }),
                arrayOf(MotionEvent.PointerCoords().apply {
                    this.x = x
                    this.y = y
                    pressure = if (action == MotionEvent.ACTION_UP) 0f else 1f
                    size = 1f
                }),
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN,
                target.displayId, 0, MotionEvent.CLASSIFICATION_NONE,
            ))
            try {
                assertTrue("Gallery scroll input was rejected", automation.injectInputEvent(event, true))
            } finally {
                event.recycle()
            }
        }
        touch(MotionEvent.ACTION_DOWN, start)
        try {
            repeat(16) { step ->
                touch(MotionEvent.ACTION_MOVE, start + (end - start) * (step + 1) / 16f)
                SystemClock.sleep(25)
            }
            SystemClock.sleep(150)
        } finally {
            touch(MotionEvent.ACTION_UP, end)
        }
        evidence += "scroll display=${target.displayId} viewport=$viewport x=$x start=$start end=$end"
    }

    private fun assertCapsule(contentWindow: Int) {
        val labels = listOf("视频列表", "正在播放", "观看记录", "手机助手", "账号", "设置")
        val controls = labels.map(::control)
        assertEquals("Capsule controls do not share a native window", 1, controls.map { it.windowId }.distinct().size)
        assertTrue("Capsule is inside the gallery content window", controls.first().windowId != contentWindow)
        for ((label, target) in labels.zip(controls)) {
            assertTrue("Capsule action is not enabled: $label", target.node.isEnabled)
            assertTrue("Capsule action is not clickable: $label", target.node.isClickable)
        }
        evidence += "capsuleWindow=${controls.first().windowId} contentWindow=$contentWindow " +
            labels.zip(controls).joinToString { (label, target) -> "$label=${target.bounds}" }
    }

    private data class Control(
        val node: AccessibilityNodeInfo,
        val bounds: Rect,
        val windowId: Int,
        val displayId: Int,
        val viewport: Rect,
    )

    private fun control(label: String): Control {
        await("Control missing: $label") { controlOrNull(label) != null }
        return checkNotNull(controlOrNull(label))
    }

    private fun controlOrNull(label: String): Control? {
        fun find(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            if (node.isVisibleToUser &&
                (node.text?.lines()?.contains(label) == true || node.contentDescription?.lines()?.contains(label) == true)
            ) {
                var target: AccessibilityNodeInfo? = node
                while (target != null && !target.isClickable) target = target.parent
                if (target != null) return target
            }
            for (index in 0 until node.childCount) node.getChild(index)?.let { find(it)?.let { return it } }
            return null
        }
        automation.clearCache()
        val displays = automation.windowsOnAllDisplays
        for (index in 0 until displays.size()) {
            for (window in displays.valueAt(index)) {
                val root = window.root ?: continue
                if (root.packageName?.toString() != app.packageName) continue
                val node = find(root) ?: continue
                val bounds = Rect().also(node::getBoundsInScreen)
                val windowBounds = Rect().also(window::getBoundsInScreen)
                if (bounds.isEmpty || !Rect.intersects(windowBounds, bounds)) continue
                var scrollParent = node.parent
                while (scrollParent != null && !scrollParent.isScrollable) scrollParent = scrollParent.parent
                val viewport = scrollParent?.let { Rect().also(it::getBoundsInScreen) } ?: windowBounds
                return Control(node, bounds, window.id, window.displayId, viewport)
            }
        }
        return null
    }

    private fun click(label: String) {
        assertTrue("Control rejected click: $label", control(label).node.performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }

    private fun resize(width: Int, height: Int) {
        onMain {
            val activity = checkNotNull(activity())
            val density = activity.resources.displayMetrics.density
            assertTrue(SpatialContainerUtils.resizeCurrentWindowContainer(
                activity, (width * density).roundToInt(), (height * density).roundToInt(),
            ))
        }
        awaitMain("Window did not resize to $width x $height") {
            activity()?.resources?.configuration?.let { it.screenWidthDp == width && it.screenHeightDp == height } == true
        }
    }

    private fun thumbnail(index: Int): ByteArray {
        val colors = intArrayOf(Color.rgb(235, 75, 55), Color.rgb(45, 170, 100), Color.rgb(45, 125, 230), Color.rgb(220, 65, 180))
        val bitmap = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).apply {
            drawColor(colors[index % colors.size])
            drawRect(40f, 40f, 280f, 320f, Paint().apply { color = Color.WHITE })
            drawCircle(450f, 180f, 105f, Paint().apply { color = Color.BLACK })
        }
        return ByteArrayOutputStream().use { output ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
            bitmap.recycle()
            output.toByteArray()
        }
    }

    private fun capture(name: String) {
        val output = File(app.getExternalFilesDir(null), "$prefix-$name.png")
        ParcelFileDescriptor.AutoCloseInputStream(
            automation.executeShellCommand("screencap --spatial --size 1920x1080 -p ${output.absolutePath}"),
        ).use { it.readBytes() }
        val bitmap = checkNotNull(BitmapFactory.decodeFile(output.absolutePath)) { "No gallery spatial screenshot" }
        var colored = 0
        for (y in 0 until bitmap.height step 3) {
            for (x in 0 until bitmap.width step 3) {
                val pixel = bitmap.getPixel(x, y)
                val red = Color.red(pixel)
                val green = Color.green(pixel)
                val blue = Color.blue(pixel)
                if (maxOf(red, green, blue) > 140 && maxOf(red, green, blue) - minOf(red, green, blue) > 110) colored++
            }
        }
        bitmap.recycle()
        assertFalse("Gallery screenshot has no loaded thumbnail colors", colored < 1_000)
        evidence += "$name screenshot=${output.name} coloredSamples=$colored"
    }

    private fun activity(): LaunchActivity? =
        ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
            .filterIsInstance<LaunchActivity>().firstOrNull()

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
