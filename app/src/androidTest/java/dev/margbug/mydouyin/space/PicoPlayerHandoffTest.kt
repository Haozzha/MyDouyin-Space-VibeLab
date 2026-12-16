package dev.margbug.mydouyin.space

import android.content.ActivityNotFoundException
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.margbug.mydouyin.space.platform.LaunchActivity
import dev.margbug.mydouyin.space.platform.SpatialApplication
import dev.margbug.mydouyin.tv.core.Mode
import dev.margbug.mydouyin.tv.core.PlayRequest
import dev.margbug.mydouyin.tv.core.PlaySession
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(UnstableApi::class)
class PicoPlayerHandoffTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as SpatialApplication
    private val outputPrefix = "pico-handoff-${SystemClock.uptimeMillis()}"

    @Test
    fun systemPlayerRendersVideoAndReturningToCatalogKeepsLocalPlaybackSuspended() {
        withPlayingFixture("system") { fixture ->
            val previousRequests = fixture.requests.get()
            val previousRanges = fixture.rangedRequests.get()
            var launched = false
            try {
                onMain {
                    app.store.playInPicoWindow()
                    launched = app.store.playbackDestination == PlaybackDestination.PICO_WINDOW
                    assertEquals(PlaybackDestination.PICO_WINDOW, app.store.playbackDestination)
                    assertEquals(null, app.store.playback.player)
                }
                await("PICO system player did not become visible") { systemPlayerVisible() }
                await("System player did not request the fixture") {
                    fixture.requests.get() > previousRequests
                }
                writeEvidence(
                    "http.txt",
                    "GET requests=${fixture.requests.get() - previousRequests}, " +
                        "Range requests=${fixture.rangedRequests.get() - previousRanges}\n" +
                        fixture.requestHeaders.joinToString("\n"),
                )
                writeEvidence("system-activities.txt", shell("dumpsys activity activities"))
                val first = awaitPattern("system-first")
                try {
                    SystemClock.sleep(900)
                    val second = awaitPattern("system-second")
                    try {
                        assertPatternMoves(first, second)
                    } finally {
                        second.bitmap.recycle()
                    }
                } finally {
                    first.bitmap.recycle()
                }

                val savedPosition = onMain { app.store.playback.positionMs() }
                launchLibrary()
                onMain {
                    app.store.resumeWindow()
                    assertEquals(PlaybackDestination.PICO_WINDOW, app.store.playbackDestination)
                    assertEquals(null, app.store.playback.player)
                    app.store.suspendWindow()
                    app.store.resumeWindow()
                    assertEquals(null, app.store.playback.player)
                }
                SystemClock.sleep(500)
                onMain {
                    assertEquals(savedPosition, app.store.playback.positionMs())
                    assertEquals(null, app.store.playback.player)
                }
                captureSpatial("catalog-with-external-owner").recycle()

                // There is no public system-player stop intent. Close only the player this test
                // launched, then verify the app can explicitly restore its own paused session.
                stopTestPlayer()
                launched = false
                val resumedFrames = AtomicInteger()
                onMain {
                    app.store.returnToEmbeddedPlayback()
                    assertEquals(PlaybackDestination.EMBEDDED, app.store.playbackDestination)
                    app.store.playback.player!!.addListener(object : Player.Listener {
                        override fun onRenderedFirstFrame() { resumedFrames.incrementAndGet() }
                    })
                }
                awaitMain("Preview did not render after returning from the system player") {
                    resumedFrames.get() > 0 &&
                        app.store.playback.player?.playbackState == Player.STATE_READY
                }
                awaitMain("Preview clock did not resume from the saved position") {
                    app.store.playback.positionMs() > savedPosition + 500
                }
                onMain {
                    assertTrue(app.store.playback.player!!.playWhenReady)
                    assertEquals(null, app.store.playback.error)
                }
                awaitPattern("preview-restored").bitmap.recycle()
            } finally {
                if (launched) stopTestPlayer()
            }
        }
    }

    @Test
    fun missingOrDeniedSystemPlayerLeavesExistingPlaybackRunning() {
        withPlayingFixture("failure") { fixture ->
            for (failure in listOf(
                ActivityNotFoundException("No system player in this test"),
                SecurityException("System player denied this test"),
            )) {
                val attempted = AtomicReference<Intent>()
                val failingContext = object : ContextWrapper(instrumentation.targetContext) {
                    override fun startActivity(intent: Intent) {
                        attempted.set(intent)
                        throw failure
                    }
                }
                val previousPlayer = onMain { app.store.playback.player }
                val previousSession = onMain { app.store.playback.session }
                val position = onMain { app.store.playback.positionMs() }
                onMain {
                    app.store.playInPicoWindow(failingContext)
                    assertEquals(PlaybackDestination.EMBEDDED, app.store.playbackDestination)
                    assertSame(previousPlayer, app.store.playback.player)
                    assertSame(previousSession, app.store.playback.session)
                    assertFalse(previousPlayer!!.isReleased)
                    assertTrue(previousPlayer.playWhenReady)
                    assertTrue(!app.store.message.isNullOrBlank())
                }
                val intent = attempted.get()
                assertNotNull("No system-player launch was attempted", intent)
                assertEquals(Intent.ACTION_VIEW, intent.action)
                assertEquals(SYSTEM_PLAYER, intent.`package`)
                assertEquals("video/*", intent.type)
                assertEquals(fixture.url, intent.dataString)
                assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
                awaitMain("Existing playback stopped after ${failure.javaClass.simpleName}") {
                    app.store.playback.player === previousPlayer &&
                        app.store.playback.positionMs() > position + 300
                }
            }
        }
    }

    private fun withPlayingFixture(name: String, block: (Fixture) -> Unit) {
        launchLibrary()
        awaitMain("Go core did not start") { app.store.core is Load.Ready }
        val bytes = instrumentation.context.assets.open("landscape.mp4").use { it.readBytes() }
        val requests = AtomicInteger()
        val rangedRequests = AtomicInteger()
        val requestHeaders = ConcurrentLinkedQueue<String>()
        val server = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    if (request.requestUrl?.pathSegments?.last() != "landscape.mp4") {
                        return MockResponse().setResponseCode(404)
                    }
                    val rangeHeader = request.getHeader("Range")
                    requestHeaders.add(
                        "${request.method} ${request.path} Range=${rangeHeader ?: "<none>"}",
                    )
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
                                requests.incrementAndGet()
                                if (rangeHeader != null) rangedRequests.incrementAndGet()
                                setBody(Buffer().write(bytes, start, count))
                            }
                        }
                }
            }
            start()
        }
        val id = "pico-handoff-$name"
        val url = server.url("/$id/landscape.mp4").toString()
        val frames = AtomicInteger()
        try {
            onMain {
                app.store.closeVideo()
                app.store.resumeWindow()
                app.store.playback.open(
                    PlaySession(
                        sessionId = id,
                        source = Mode.DOUYIN,
                        id = id,
                        title = "PICO handoff test",
                        streamUrl = url,
                        streamType = "mp4",
                        aspectRatio = 16f / 9f,
                        durationSec = 20,
                    ),
                    PlayRequest(Mode.DOUYIN, id),
                )
                app.store.playback.player!!.addListener(object : Player.Listener {
                    override fun onRenderedFirstFrame() { frames.incrementAndGet() }
                })
            }
            openCurrentVideoPage(instrumentation)
            awaitMain("Fixture did not start in the embedded player") {
                frames.get() > 0 && app.store.playback.positionMs() > 400
            }
            block(Fixture(url, requests, rangedRequests, requestHeaders))
        } finally {
            onMain { app.store.closeVideo() }
            server.shutdown()
            val client = onMain { app.store.client }
            runBlocking { runCatching { client?.deleteHistory(Mode.DOUYIN, id) } }
        }
    }

    private fun launchLibrary() {
        instrumentation.targetContext.startActivity(
            Intent(instrumentation.targetContext, LaunchActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    private fun systemPlayerVisible(): Boolean =
        shell("dumpsys activity activities")
            .split(Regex("(?m)^\\s*\\* Hist\\s+#"))
            .any {
                it.contains("packageName=$SYSTEM_PLAYER ") &&
                    it.contains("state=RESUMED") && it.contains("mVisible=true")
            }

    private fun stopTestPlayer() {
        shell("am force-stop $SYSTEM_PLAYER")
    }

    private fun captureSpatial(name: String): Bitmap {
        val output = File(app.getExternalFilesDir(null), "$outputPrefix-$name.png")
        val result = shell("screencap --spatial --size 1920x1080 -p ${output.absolutePath}")
        assertTrue("Missing spatial screenshot: ${output.absolutePath}; $result", output.length() > 1000)
        return checkNotNull(BitmapFactory.decodeFile(output.absolutePath)) {
            "Cannot decode ${output.absolutePath}"
        }
    }

    private fun awaitPattern(name: String): PatternFrame {
        val deadline = SystemClock.uptimeMillis() + 15_000
        do {
            val bitmap = captureSpatial(name)
            val bounds = findTestPattern(bitmap)
            if (bounds != null) {
                Log.i(TAG, "$name fixture bounds=$bounds")
                return PatternFrame(bitmap, bounds)
            }
            bitmap.recycle()
            SystemClock.sleep(250)
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError("No six-color testsrc2 video in $outputPrefix-$name.png")
    }

    private fun findTestPattern(bitmap: Bitmap): Rect? {
        // testsrc2 has red, green, yellow, blue, magenta, cyan bars in this order.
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

    private fun assertPatternMoves(first: PatternFrame, second: PatternFrame) {
        val bounds = Rect(first.bounds)
        assertTrue("Video regions did not overlap", bounds.intersect(second.bounds))
        var changed = 0
        var samples = 0
        for (y in bounds.top until bounds.bottom step 2) {
            for (x in bounds.left until bounds.right step 2) {
                val before = first.bitmap.getPixel(x, y)
                val after = second.bitmap.getPixel(x, y)
                val difference = abs((before shr 16 and 255) - (after shr 16 and 255)) +
                    abs((before shr 8 and 255) - (after shr 8 and 255)) +
                    abs((before and 255) - (after and 255))
                if (difference > 120 && fixtureColor(before) >= 0 && fixtureColor(after) >= 0) {
                    changed++
                }
                samples++
            }
        }
        val evidence = "Video region=$bounds changed=$changed sampled=$samples"
        Log.i(TAG, evidence)
        writeEvidence("motion.txt", evidence)
        assertTrue("System video stayed frozen: $evidence", changed > maxOf(100, samples / 500))
    }

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(
            instrumentation.uiAutomation.executeShellCommand(command),
        ).use { it.readBytes().toString(Charsets.UTF_8) }

    private fun writeEvidence(name: String, text: String) {
        File(app.getExternalFilesDir(null), "$outputPrefix-$name").writeText(text)
    }

    private fun awaitMain(message: String, condition: () -> Boolean) =
        await(message) { onMain(condition) }

    private fun await(message: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 30_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            SystemClock.sleep(100)
        }
        val state = onMain {
            val playback = app.store.playback
            "destination=${app.store.playbackDestination}, state=${playback.player?.playbackState}, " +
                "position=${playback.positionMs()}, error=${playback.error}, message=${app.store.message}"
        }
        throw AssertionError("$message: $state")
    }

    private fun <T> onMain(block: () -> T): T {
        val result = AtomicReference<Result<T>>()
        instrumentation.runOnMainSync { result.set(runCatching(block)) }
        return result.get().getOrThrow()
    }

    private data class Fixture(
        val url: String,
        val requests: AtomicInteger,
        val rangedRequests: AtomicInteger,
        val requestHeaders: ConcurrentLinkedQueue<String>,
    )
    private data class PatternFrame(val bitmap: Bitmap, val bounds: Rect)

    private companion object {
        const val SYSTEM_PLAYER = "com.picoxr.videoplayer"
        const val TAG = "PicoPlayerHandoffTest"
    }
}
