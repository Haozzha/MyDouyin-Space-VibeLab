package dev.margbug.mydouyin.space

import android.content.Intent
import android.graphics.BitmapFactory
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.Player
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.margbug.mydouyin.space.platform.LaunchActivity
import dev.margbug.mydouyin.space.platform.SpatialApplication
import dev.margbug.mydouyin.tv.core.Mode
import dev.margbug.mydouyin.tv.core.PlayRequest
import dev.margbug.mydouyin.tv.core.PlaySession
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SpatialPlaybackTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as SpatialApplication

    @Test
    fun nativeCoreAndSpatialVideoSurvivePauseResumeAndAspectChanges() {
        instrumentation.targetContext.startActivity(
            Intent(instrumentation.targetContext, LaunchActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        await("Go core did not start") { app.store.core is Load.Ready }
        val client = onMain { app.store.client }
        assertNotNull(client)
        runBlocking {
            assertTrue(client!!.health().ok)
            assertEquals(Mode.entries.toSet(), client.modes().map { it.id }.toSet())
        }

        val videoBytes = listOf("portrait.mp4", "landscape.mp4").associateWith { name ->
            instrumentation.context.assets.open(name).use { it.readBytes() }
        }
        val server = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val bytes = videoBytes[request.requestUrl?.pathSegments?.last()]
                        ?: return MockResponse().setResponseCode(404)
                    val range = request.getHeader("Range")
                        ?.removePrefix("bytes=")?.split("-", limit = 2)
                    val start = range?.firstOrNull()?.toIntOrNull() ?: 0
                    val end = range?.getOrNull(1)?.toIntOrNull()
                        ?.coerceAtMost(bytes.lastIndex) ?: bytes.lastIndex
                    if (start !in bytes.indices || end < start) {
                        return MockResponse().setResponseCode(416)
                            .setHeader("Content-Range", "bytes */${bytes.size}")
                    }
                    Log.i("SpatialPlaybackTest", "Serving ${request.path} bytes $start-$end")
                    return MockResponse()
                        .setHeader("Content-Type", "video/mp4")
                        .setHeader("Accept-Ranges", "bytes")
                        .apply {
                            if (range != null) {
                                setResponseCode(206)
                                setHeader("Content-Range", "bytes $start-$end/${bytes.size}")
                            }
                        }
                        .setBody(Buffer().write(bytes, start, end - start + 1))
                }
            }
            start()
        }

        val visibleFrames = mutableListOf<Pair<String, Int>>()
        try {
            for ((name, aspect) in listOf("portrait.mp4" to 9f / 16f, "landscape.mp4" to 16f / 9f)) {
                val rendered = AtomicInteger()
                val streamUrl = server.url("/$name").toString()
                val listener = object : Player.Listener {
                    override fun onRenderedFirstFrame() { rendered.incrementAndGet() }
                }
                onMain {
                    app.store.resumeWindow()
                    app.store.playback.open(
                        PlaySession(
                            sessionId = "spatial-test-$name",
                            source = Mode.DOUYIN,
                            id = "spatial-test-$name",
                            title = "Spatial playback test",
                            streamUrl = streamUrl,
                            streamType = "mp4",
                            aspectRatio = aspect,
                            durationSec = 20,
                        ),
                        PlayRequest(Mode.DOUYIN, "spatial-test-$name"),
                    )
                    app.store.playback.player!!.addListener(listener)
                }
                openCurrentVideoPage(instrumentation)
                await("No spatial video frame rendered for $name") { rendered.get() > 0 }
                await("Playback clock did not advance for $name") { app.store.playback.positionMs() > 750 }
                assertEquals(aspect, onMain { app.store.playback.videoAspect }, 0.01f)
                assertEquals(null, onMain { app.store.playback.error })
                Log.i("SpatialPlaybackTest", "Rendered $name at aspect $aspect")
                visibleFrames += name to captureSpatial(name.removeSuffix(".mp4"))

                val position = onMain {
                    app.store.playback.playWhenReady(false)
                    app.store.suspendWindow()
                    assertEquals(null, app.store.playback.player)
                    app.store.playback.positionMs()
                }
                val resumedFrames = AtomicInteger()
                onMain {
                    app.store.resumeWindow()
                    app.store.playback.player!!.addListener(object : Player.Listener {
                        override fun onRenderedFirstFrame() { resumedFrames.incrementAndGet() }
                    })
                }
                await("Player did not rebuild for $name") { app.store.playback.player != null }
                await("Resumed player did not become ready for $name") {
                    app.store.playback.player?.playbackState == Player.STATE_READY
                }
                await("No spatial frame after resume for $name") { resumedFrames.get() > 0 }
                assertTrue(onMain { !app.store.playback.player!!.playWhenReady })
                assertTrue(onMain { app.store.playback.positionMs() >= position - 100 })
                onMain { app.store.playback.playWhenReady(true) }
                await("Resumed playback did not advance for $name") {
                    app.store.playback.positionMs() > position + 500
                }
                onMain {
                    app.store.playback.seekTo(3_000)
                    app.store.playback.setPlaybackSpeed(1.5f)
                    assertEquals(1.5f, app.store.playback.player!!.playbackParameters.speed, 0.001f)
                }
                await("Playback did not advance after seek for $name") {
                    app.store.playback.positionMs() > 3_500
                }
                visibleFrames += "$name resumed" to captureSpatial("${name.removeSuffix(".mp4")}-resumed")
                onMain { app.store.playback.close() }
            }
            visibleFrames.forEach { (name, count) ->
                assertTrue("Spatial video pixels missing for $name: $count colored pixels", count > 2_000)
            }
        } finally {
            onMain { app.store.playback.close() }
            server.shutdown()
            runBlocking {
                videoBytes.keys.forEach { name ->
                    runCatching { client!!.deleteHistory(Mode.DOUYIN, "spatial-test-$name") }
                }
            }
        }
    }

    private fun captureSpatial(name: String): Int {
        SystemClock.sleep(1_000)
        val output = File(app.getExternalFilesDir(null), "$name.png")
        val descriptor = instrumentation.uiAutomation.executeShellCommand(
            "screencap --spatial --size 1920x1080 -p ${output.absolutePath}",
        )
        ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes() }
        assertTrue("Spatial screenshot is missing", output.length() > 1000)
        val bitmap = checkNotNull(BitmapFactory.decodeFile(output.absolutePath))
        var coloredPixels = 0
        for (y in bitmap.height / 4 until bitmap.height * 3 / 5) {
            for (x in bitmap.width * 42 / 100 until bitmap.width * 4 / 5) {
                val pixel = bitmap.getPixel(x, y)
                val red = (pixel shr 16) and 255
                val green = (pixel shr 8) and 255
                val blue = pixel and 255
                if (maxOf(red, green, blue) > 110 &&
                    maxOf(red, green, blue) - minOf(red, green, blue) > 80
                ) coloredPixels++
            }
        }
        bitmap.recycle()
        Log.i("SpatialPlaybackTest", "Captured ${output.absolutePath}: $coloredPixels colored pixels")
        return coloredPixels
    }

    private fun await(message: String, timeoutMs: Long = 40_000, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (onMain(condition)) return
            SystemClock.sleep(100)
        }
        val state = onMain {
            val playback = app.store.playback
            val player = playback.player
            "state=${player?.playbackState}, position=${playback.positionMs()}, " +
                "buffered=${player?.bufferedPosition}, playing=${player?.isPlaying}, " +
                "playWhenReady=${player?.playWhenReady}, suppression=${player?.playbackSuppressionReason}, " +
                "error=${player?.playerError}, controllerError=${playback.error}"
        }
        Log.e("SpatialPlaybackTest", "$message: $state")
        assertTrue("$message: $state", onMain(condition))
    }

    private fun <T> onMain(block: () -> T): T {
        val value = AtomicReference<T>()
        instrumentation.runOnMainSync { value.set(block()) }
        return value.get()
    }
}
