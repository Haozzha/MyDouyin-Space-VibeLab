package dev.margbug.mydouyin.space

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.margbug.mydouyin.space.platform.SpatialApplication
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PicoPlaylistSystemTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as SpatialApplication
    private val automation get() = instrumentation.uiAutomation
    private val outputPrefix = "pico-playlist-${SystemClock.uptimeMillis()}"
    private val controlActions = mutableListOf<String>()
    private var lastControlRevealAt = 0L

    @Test
    fun nativePlaylistReadsTheCurrentMenuAndPlaysItsSelectedVideo() {
        val originalServiceInfo = automation.serviceInfo
        val originalFlags = originalServiceInfo.flags
        automation.serviceInfo = originalServiceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        }
        val requests = ConcurrentLinkedQueue<String>()
        val landscape = Fixture("landscape.mp4", 640, 360)
        val portrait = Fixture("portrait.mp4", 360, 640)
        val fixtures = listOf(landscape, portrait)
        val server = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    requests.add("${request.method} ${request.path} Range=${request.getHeader("Range")}")
                    val queueIndex = fixtures.indices.firstOrNull {
                        request.requestUrl?.encodedPath == "/$outputPrefix/queue/$it"
                    }
                    if (queueIndex != null) {
                        val fixture = fixtures[queueIndex]
                        if (request.method == "GET") fixture.queueRequests.incrementAndGet()
                        val location = checkNotNull(request.requestUrl).newBuilder()
                            .encodedPath("/$outputPrefix/${fixture.name}")
                            .build()
                        return MockResponse().setResponseCode(307)
                            .setHeader("Location", location.toString())
                    }
                    val fixture = fixtures.firstOrNull {
                        request.requestUrl?.encodedPath == "/$outputPrefix/${it.name}"
                    } ?: return MockResponse().setResponseCode(404)
                    return fixture.response(request)
                }
            }
            start()
        }
        var launched = false
        var playlistUri: Uri? = null
        try {
            instrumentation.runOnMainSync { app.store.closeVideo() }
            val items = fixtures.mapIndexed { index, fixture ->
                PicoPlaylistItem(
                    id = "$outputPrefix-${fixture.name}",
                    title = "PICO queue ${fixture.name.removeSuffix(".mp4")}",
                    streamUrl = server.url("/$outputPrefix/queue/$index").toString(),
                    durationMs = 20_000,
                )
            }
            val intent = PicoPlaylistHandoff.createIntent(app, items, currentIndex = 0)
            playlistUri = Uri.parse(checkNotNull(intent.getStringExtra("files_list_uri")))
            app.startActivity(intent)
            launched = true
            await("PICO system player did not request the selected landscape video") {
                landscape.queueRequests.get() > 0 && landscape.getRequests.get() > 0
            }
            val landscapeFrame = awaitPattern("landscape")
            val landscapeBounds = Rect(landscapeFrame.bounds)
            landscapeFrame.bitmap.recycle()
            setPlaying(false)

            val playingStatus = playerString("videoplayer_a11y_playing_status_text")
            showControls()
            clickResource("id_play_list")
            await("The system playlist did not read both titles from the granted provider") {
                items.all { findPlaylistRow(it.title) != null }
            }
            await("The initial playlist selection did not retain the queue URL through its redirect") {
                findPlaylistRow(items[0].title)?.let { containsLabel(it, playingStatus) } == true &&
                    findPlaylistRow(items[1].title)?.let { containsLabel(it, playingStatus) } == false
            }
            writeEvidence("native-list.txt", playerUi())
            val previousPortraitQueueRequests = portrait.queueRequests.get()
            val previousPortraitRequests = portrait.getRequests.get()
            await("The portrait playlist row did not accept selection") {
                performClick(items[1].title, findPlaylistRow(items[1].title))
            }
            await("Selecting the portrait list entry did not request its URL") {
                portrait.queueRequests.get() > previousPortraitQueueRequests &&
                    portrait.getRequests.get() > previousPortraitRequests
            }
            await("The native playlist did not mark the portrait row as the current video") {
                findPlaylistRow(items[1].title)?.let { containsLabel(it, playingStatus) } == true &&
                    findPlaylistRow(items[0].title)?.let { containsLabel(it, playingStatus) } == false
            }
            writeEvidence("native-selected-list.txt", playerUi())
            showControls()
            if (findPlaylistRow(items[1].title) != null) clickResource("id_play_list")
            await("The native playlist did not close") {
                findResourceNodes("id_play_list_item").isEmpty()
            }
            setPlaying(true)
            val portraitFrame = awaitPattern("portrait-first", landscapeBounds)
            try {
                SystemClock.sleep(900)
                val nextFrame = awaitPattern("portrait-second", landscapeBounds)
                try {
                    assertMovingVideo(portraitFrame, nextFrame)
                    writeEvidence(
                        "selection.txt",
                        "Landscape pattern=$landscapeBounds\n" +
                            "Portrait pattern=${portraitFrame.bounds}\n" +
                            "Portrait queue GETs before selection=$previousPortraitQueueRequests\n" +
                            "Portrait queue GETs after selection=${portrait.queueRequests.get()}\n" +
                            "Portrait GETs before selection=$previousPortraitRequests\n" +
                            "Portrait GETs after selection=${portrait.getRequests.get()}\n",
                    )
                } finally {
                    nextFrame.bitmap.recycle()
                }
            } finally {
                portraitFrame.bitmap.recycle()
            }
            writeEvidence("native-selected.txt", playerUi())
            writeEvidence("activities.txt", shell("dumpsys activity activities"))
        } catch (failure: Throwable) {
            runCatching { writeEvidence("failure-ui.txt", playerUi()) }
            runCatching { writeEvidence("failure-activities.txt", shell("dumpsys activity activities")) }
            throw failure
        } finally {
            writeEvidence("http.txt", requests.joinToString("\n"))
            writeEvidence("controls.txt", controlActions.joinToString("\n"))
            if (launched) shell("am force-stop ${PicoPlaylistHandoff.PLAYER_PACKAGE}")
            playlistUri?.let { uri ->
                app.revokeUriPermission(
                    PicoPlaylistHandoff.PLAYER_PACKAGE,
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
                File(app.filesDir, "pico-playlists/${uri.lastPathSegment}.json").delete()
            }
            server.shutdown()
            automation.serviceInfo = originalServiceInfo.apply { flags = originalFlags }
        }
    }

    private inner class Fixture(val name: String, val width: Int, val height: Int) {
        val bytes = instrumentation.context.assets.open(name).use { it.readBytes() }
        val queueRequests = AtomicInteger()
        val getRequests = AtomicInteger()

        fun response(request: RecordedRequest): MockResponse {
            if (request.method != "GET" && request.method != "HEAD") {
                return MockResponse().setResponseCode(405)
            }
            val rangeHeader = request.getHeader("Range")
            val range = rangeHeader?.removePrefix("bytes=")?.split("-", limit = 2)
            val suffix = range?.takeIf { it.firstOrNull().isNullOrEmpty() }
                ?.getOrNull(1)?.toIntOrNull()
            val start = if (suffix != null) (bytes.size - suffix).coerceAtLeast(0)
                else range?.firstOrNull()?.toIntOrNull() ?: 0
            val end = if (suffix != null) bytes.lastIndex
                else range?.getOrNull(1)?.toIntOrNull()?.coerceAtMost(bytes.lastIndex)
                    ?: bytes.lastIndex
            if (start !in bytes.indices || end < start) {
                return MockResponse().setResponseCode(416)
                    .setHeader("Content-Range", "bytes */${bytes.size}")
            }
            val count = end - start + 1
            return MockResponse().setHeader("Content-Type", "video/mp4")
                .setHeader("Accept-Ranges", "bytes")
                .apply {
                    if (rangeHeader != null) {
                        setResponseCode(206)
                        setHeader("Content-Range", "bytes $start-$end/${bytes.size}")
                    }
                    if (request.method == "HEAD") {
                        setHeader("Content-Length", count)
                    } else {
                        getRequests.incrementAndGet()
                        setBody(Buffer().write(bytes, start, count))
                    }
                }
        }
    }

    private fun playerString(name: String): String {
        val resources = app.packageManager.getResourcesForApplication(PicoPlaylistHandoff.PLAYER_PACKAGE)
        val id = resources.getIdentifier(name, "string", PicoPlaylistHandoff.PLAYER_PACKAGE)
        check(id != 0) { "The installed PICO player has no string resource $name" }
        return resources.getString(id)
    }

    private fun showControls() {
        val playLabel = playerString("videoplayer_tooltip_play")
        val pauseLabel = playerString("videoplayer_tooltip_pause")
        await("Playback controls did not appear") {
            val visible = findNode(playLabel) != null || findNode(pauseLabel) != null
            if (!visible) revealControls()
            visible
        }
    }

    private fun setPlaying(playing: Boolean) {
        val desired = playerString(if (playing) "videoplayer_tooltip_pause" else "videoplayer_tooltip_play")
        val opposite = playerString(if (playing) "videoplayer_tooltip_play" else "videoplayer_tooltip_pause")
        var lastStateClickAt = 0L
        await("System video did not become ${if (playing) "playing" else "paused"}") {
            if (findNode(desired) != null) {
                writeEvidence("${if (playing) "playing" else "paused"}-ui.txt", playerUi())
                true
            } else {
                val now = SystemClock.uptimeMillis()
                if (findNode(opposite) == null) {
                    revealControls()
                } else if (now - lastStateClickAt >= 1_000) {
                    lastStateClickAt = now
                    tryClick(opposite)
                }
                false
            }
        }
    }

    private fun revealControls() {
        val now = SystemClock.uptimeMillis()
        if (now - lastControlRevealAt >= 750) {
            lastControlRevealAt = now
            tryClick(playerString("videoplayer_a11y_playback_control"))
        }
    }

    private fun clickResource(resourceId: String) {
        await("System-player control did not accept click: $resourceId") {
            performClick(resourceId, findResourceNodes(resourceId).firstOrNull())
        }
    }

    private fun tryClick(label: String): Boolean = performClick(label, findNode(label))

    private fun performClick(label: String, target: AccessibilityNodeInfo?): Boolean {
        var node = target
        while (node != null && !node.isClickable) node = node.parent
        val accepted = node != null && node.isEnabled &&
            node.packageName?.toString() == PicoPlaylistHandoff.PLAYER_PACKAGE &&
            node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        controlActions.add("${SystemClock.uptimeMillis()} click=$label accepted=$accepted")
        return accepted
    }

    private fun findPlaylistRow(title: String): AccessibilityNodeInfo? =
        findResourceNodes("id_play_list_item").firstOrNull { containsLabel(it, title) }

    private fun containsLabel(node: AccessibilityNodeInfo, label: String): Boolean {
        if (!node.isVisibleToUser) return false
        if (node.text?.lines()?.any { it == label } == true ||
            node.contentDescription?.lines()?.any { it == label } == true ||
            node.stateDescription?.lines()?.any { it == label } == true
        ) return true
        return (0 until node.childCount).any { index ->
            node.getChild(index)?.let { containsLabel(it, label) } == true
        }
    }

    private fun findResourceNodes(resourceId: String): List<AccessibilityNodeInfo> {
        val matches = mutableListOf<AccessibilityNodeInfo>()
        fun visit(node: AccessibilityNodeInfo) {
            if (node.packageName?.toString() == PicoPlaylistHandoff.PLAYER_PACKAGE &&
                node.isVisibleToUser &&
                node.viewIdResourceName?.substringAfterLast('/') == resourceId
            ) matches.add(node)
            for (index in 0 until node.childCount) node.getChild(index)?.let(::visit)
        }
        windowRoots().forEach(::visit)
        return matches
    }

    private fun findNode(label: String): AccessibilityNodeInfo? {
        fun find(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            if (node.packageName?.toString() == PicoPlaylistHandoff.PLAYER_PACKAGE &&
                node.isVisibleToUser &&
                (node.text?.lines()?.any { it == label } == true ||
                    node.contentDescription?.lines()?.any { it == label } == true)
            ) return node
            for (index in 0 until node.childCount) {
                node.getChild(index)?.let { child -> find(child)?.let { return it } }
            }
            return null
        }
        for (root in windowRoots()) find(root)?.let { return it }
        return null
    }

    private fun windowRoots(): List<AccessibilityNodeInfo> {
        automation.clearCache()
        val roots = mutableListOf<AccessibilityNodeInfo>()
        val displays = automation.windowsOnAllDisplays
        for (index in 0 until displays.size()) {
            roots += displays.valueAt(index).mapNotNull { it.root }
        }
        if (roots.isEmpty()) automation.rootInActiveWindow?.let(roots::add)
        return roots
    }

    private fun playerUi(): String = buildString {
        fun appendNode(node: AccessibilityNodeInfo, depth: Int) {
            if (node.packageName?.toString() == PicoPlaylistHandoff.PLAYER_PACKAGE) {
                val bounds = Rect().also(node::getBoundsInScreen)
                appendLine(
                    "${" ".repeat(depth)}class=${node.className} text=${node.text} " +
                        "resourceId=${node.viewIdResourceName} state=${node.stateDescription} " +
                        "description=${node.contentDescription} clickable=${node.isClickable} " +
                        "selected=${node.isSelected} visible=${node.isVisibleToUser} bounds=$bounds",
                )
            }
            for (index in 0 until node.childCount) {
                node.getChild(index)?.let { appendNode(it, depth + 1) }
            }
        }
        windowRoots().forEach { appendNode(it, 0) }
    }

    private fun awaitPattern(name: String, landscapeBounds: Rect? = null): PatternFrame {
        val output = File(app.getExternalFilesDir(null), "$outputPrefix-$name.png")
        val deadline = SystemClock.uptimeMillis() + 15_000
        do {
            shell("screencap --spatial --size 1920x1080 -p ${output.absolutePath}")
            val bitmap = BitmapFactory.decodeFile(output.absolutePath)
            if (bitmap != null) {
                val bounds = findPattern(bitmap)
                val portrait = bounds != null && (landscapeBounds == null ||
                    bounds.width().toFloat() / bounds.height() <
                    landscapeBounds.width().toFloat() / landscapeBounds.height() * 0.75f)
                if (bounds != null && portrait) return PatternFrame(bitmap, bounds)
                bitmap.recycle()
            }
            SystemClock.sleep(200)
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError(
            "No ${if (landscapeBounds == null) "landscape" else "portrait"} " +
                "six-color video pattern in ${output.absolutePath}",
        )
    }

    private fun findPattern(bitmap: Bitmap): Rect? {
        var top = bitmap.height
        var bottom = 0
        var left = bitmap.width
        var right = 0
        var matchingRows = 0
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
                        left = minOf(left, sequenceStart)
                        right = maxOf(right, x)
                        top = minOf(top, y)
                        bottom = maxOf(bottom, y + 1)
                        matchingRows++
                        break
                    }
                }
                previous = color
                runStart = x
            }
        }
        return if (matchingRows >= 12) Rect(left, top, right, bottom) else null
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

    private fun assertMovingVideo(first: PatternFrame, second: PatternFrame) {
        val bounds = Rect(first.bounds)
        assertTrue("Portrait video regions did not overlap", bounds.intersect(second.bounds))
        var changed = 0
        var samples = 0
        for (y in bounds.top until bounds.bottom step 2) {
            for (x in bounds.left until bounds.right step 2) {
                val before = first.bitmap.getPixel(x, y)
                val after = second.bitmap.getPixel(x, y)
                val difference = abs((before shr 16 and 255) - (after shr 16 and 255)) +
                    abs((before shr 8 and 255) - (after shr 8 and 255)) +
                    abs((before and 255) - (after and 255))
                if (difference > 120 && fixtureColor(before) >= 0 && fixtureColor(after) >= 0) changed++
                samples++
            }
        }
        val evidence = "Portrait region=$bounds changed=$changed sampled=$samples"
        writeEvidence("motion.txt", evidence)
        assertTrue("Selected system video stayed frozen: $evidence", changed > maxOf(100, samples / 500))
    }

    private fun await(message: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 20_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            SystemClock.sleep(100)
        }
        throw AssertionError("$message\n${playerUi()}")
    }

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command))
            .use { it.readBytes().toString(Charsets.UTF_8) }

    private fun writeEvidence(name: String, text: String) {
        File(app.getExternalFilesDir(null), "$outputPrefix-$name").writeText(text)
    }

    private data class PatternFrame(val bitmap: Bitmap, val bounds: Rect)
}
