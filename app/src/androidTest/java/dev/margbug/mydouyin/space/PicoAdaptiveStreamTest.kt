package dev.margbug.mydouyin.space

import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.margbug.mydouyin.space.platform.SpatialApplication
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PicoAdaptiveStreamTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as SpatialApplication
    private val prefix = "pico-adaptive-${SystemClock.uptimeMillis()}"

    @Test
    fun nativePlayerLoadsHlsSegmentsThroughQueueRedirect() {
        val queuePath = "stream"
        val assets = checkNotNull(instrumentation.context.assets.list("hls")).associateWith { name ->
            instrumentation.context.assets.open("hls/$name").use { it.readBytes() }
        }
        val requests = ConcurrentLinkedQueue<String>()
        val server = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.requestUrl?.encodedPath.orEmpty()
                    requests.add("${request.method} $path Range=${request.getHeader("Range")}")
                    if (request.method !in setOf("GET", "HEAD")) {
                        return MockResponse().setResponseCode(405)
                    }
                    if (path == "/$prefix/queue/$queuePath") {
                        return MockResponse().setResponseCode(307)
                            .setHeader("Location", url("/$prefix/queue-media/master.m3u8"))
                    }
                    val name = path.substringAfterLast('/')
                    val bytes = assets[name] ?: return MockResponse().setResponseCode(404)
                    return assetResponse(request, name, bytes)
                }
            }
            start()
        }
        try {
            instrumentation.runOnMainSync { app.store.closeVideo() }
            verifyPlayback(
                server,
                requests,
                "direct",
                "/$prefix/direct-media/master.m3u8",
                "/$prefix/direct-media/",
            )
            verifyPlayback(
                server,
                requests,
                "queue",
                "/$prefix/queue/$queuePath",
                "/$prefix/queue-media/",
            )
        } finally {
            writeEvidence("http.txt", requests.joinToString("\n"))
            writeEvidence("route.txt", "adaptiveQueuePath=$queuePath\n")
            server.shutdown()
        }
    }

    private fun verifyPlayback(
        server: MockWebServer,
        requests: ConcurrentLinkedQueue<String>,
        label: String,
        path: String,
        mediaDirectory: String,
    ) {
        val item = PicoPlaylistItem(
            id = "$prefix-$label",
            title = "PICO HLS $label",
            streamUrl = server.url(path).toString(),
            durationMs = 20_000,
            width = 640,
            height = 360,
        )
        val intent = PicoPlaylistHandoff.createIntent(app, listOf(item), 0)
        val snapshot = Uri.parse(checkNotNull(intent.getStringExtra("files_list_uri")))
        shell("am force-stop ${PicoPlaylistHandoff.PLAYER_PACKAGE}")
        await("PICO native player did not stop before $label") {
            shell("pidof ${PicoPlaylistHandoff.PLAYER_PACKAGE}").isBlank()
        }
        val startMillis = System.currentTimeMillis()
        val since = "${startMillis / 1_000}.${(startMillis % 1_000).toString().padStart(3, '0')}"
        var launched = false
        var pid: String? = null
        var playerLog = ""
        try {
            app.startActivity(intent)
            launched = true
            await("PICO native player did not start for $label") {
                pid = shell("pidof ${PicoPlaylistHandoff.PLAYER_PACKAGE}")
                    .trim().split(' ').firstOrNull()?.takeIf { it.all(Char::isDigit) && it.isNotEmpty() }
                pid != null
            }
            await("PICO did not load and prepare the HLS $label route $path") {
                playerLog = nativePlayerLog(checkNotNull(pid), since)
                val ready = playerLog.lineSequence().any { "state [" in it && ", READY]" in it }
                val manifest = requests.any { it.startsWith("GET ${mediaDirectory}master.m3u8 ") }
                val initialization = requests.any { it.startsWith("GET ${mediaDirectory}init.mp4 ") }
                val segment = requests.any {
                    it.startsWith("GET ${mediaDirectory}segment-") && ".m4s " in it
                }
                ready && manifest && initialization && segment
            }
            assertTrue("$label had no decoded video format", playerLog.contains("videoInputFormat ["))
            writeEvidence("$label-result.txt", "nativePid=$pid\nHLS manifest, initialization, media segment and READY observed.\n")
        } finally {
            if (pid != null) {
                playerLog = nativePlayerLog(checkNotNull(pid), since)
            }
            writeEvidence("$label-log-scope.txt", "nativePid=$pid\nsinceEpoch=$since\nsourcePath=$path\n")
            writeEvidence("$label-player.log", playerLog)
            writeEvidence("$label-http.txt", requests.joinToString("\n"))
            if (launched) shell("am force-stop ${PicoPlaylistHandoff.PLAYER_PACKAGE}")
            app.revokeUriPermission(
                PicoPlaylistHandoff.PLAYER_PACKAGE,
                snapshot,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
            File(app.filesDir, "pico-playlists/${snapshot.lastPathSegment}.json").delete()
        }
    }

    private fun nativePlayerLog(pid: String, since: String): String =
        // UiAutomation executes argv directly, so the timestamp must be one unquoted token.
        shell("logcat -d --pid=$pid -T $since -v threadtime,epoch -s EventLogger:I")

    private fun assetResponse(request: RecordedRequest, name: String, bytes: ByteArray): MockResponse {
        val range = request.getHeader("Range")
        val positions = range?.removePrefix("bytes=")?.split("-", limit = 2)
        val suffix = positions?.takeIf { it.firstOrNull().isNullOrEmpty() }
            ?.getOrNull(1)?.toIntOrNull()
        val start = if (suffix != null) (bytes.size - suffix).coerceAtLeast(0)
            else positions?.firstOrNull()?.toIntOrNull() ?: 0
        val end = if (suffix != null) bytes.lastIndex
            else positions?.getOrNull(1)?.toIntOrNull()?.coerceAtMost(bytes.lastIndex) ?: bytes.lastIndex
        if (start !in bytes.indices || end < start) {
            return MockResponse().setResponseCode(416)
                .setHeader("Content-Range", "bytes */${bytes.size}")
        }
        val count = end - start + 1
        return MockResponse()
            .setHeader("Content-Type", if (name.endsWith(".m3u8")) "application/vnd.apple.mpegurl" else "video/mp4")
            .setHeader("Accept-Ranges", "bytes")
            .apply {
                if (range != null) {
                    setResponseCode(206)
                    setHeader("Content-Range", "bytes $start-$end/${bytes.size}")
                }
                if (request.method == "HEAD") setHeader("Content-Length", count)
                else setBody(Buffer().write(bytes, start, count))
            }
    }

    private fun await(message: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 30_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            SystemClock.sleep(500)
        }
        throw AssertionError(message)
    }

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
            .bufferedReader().use { it.readText() }

    private fun writeEvidence(name: String, text: String) {
        File(app.getExternalFilesDir(null), "$prefix-$name").writeText(text)
    }
}
