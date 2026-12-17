package dev.margbug.mydouyin.space

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.margbug.mydouyin.space.platform.SpatialApplication
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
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
class PicoAdaptiveStreamTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as SpatialApplication
    private val automation get() = instrumentation.uiAutomation
    private val prefix = "pico-adaptive-${SystemClock.uptimeMillis()}"
    private val controlActions = mutableListOf<String>()
    private var lastControlRevealAt = 0L

    @Test
    fun nativePlayerLoadsHlsSegmentsThroughQueueRedirect() = verifyHlsRoutes(checkSeeking = false)

    @Test
    fun nativePlayerSeeksForwardBackwardAndResumesThroughQueueRedirect() =
        verifyHlsRoutes(checkSeeking = true)

    private fun verifyHlsRoutes(checkSeeking: Boolean) {
        val queuePath = "stream.m3u8"
        val originalServiceInfo = automation.serviceInfo
        val originalFlags = originalServiceInfo.flags
        automation.serviceInfo = originalServiceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        }
        val assets = checkNotNull(instrumentation.context.assets.list("hls")).associateWith { name ->
            instrumentation.context.assets.open("hls/$name").use { it.readBytes() }
        }
        val requests = ConcurrentLinkedQueue<String>()
        val mediaGates = mapOf(
            "/$prefix/direct-media/" to CountDownLatch(1),
            "/$prefix/queue-media/" to CountDownLatch(1),
        )
        val server = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.requestUrl?.encodedPath.orEmpty()
                    requests.add(
                        "${request.method} $path Range=${request.getHeader("Range")} " +
                            "User-Agent=${request.getHeader("User-Agent")}",
                    )
                    if (request.method !in setOf("GET", "HEAD")) {
                        return MockResponse().setResponseCode(405)
                    }
                    if (path == "/$prefix/queue/$queuePath") {
                        return MockResponse().setResponseCode(307)
                            .setHeader("Location", url("/$prefix/queue-media/master.m3u8"))
                    }
                    val name = path.substringAfterLast('/')
                    val bytes = assets[name] ?: return MockResponse().setResponseCode(404)
                    val mediaGate = mediaGates[path.substringBeforeLast('/') + "/"]
                    if (!name.endsWith(".m3u8") &&
                        mediaGate?.await(40, TimeUnit.SECONDS) == false
                    ) {
                        return MockResponse().setResponseCode(503)
                    }
                    return assetResponse(request, name, bytes)
                }
            }
            start()
        }
        try {
            instrumentation.runOnMainSync { app.store.closeVideo() }
            if (!checkSeeking) {
                verifyPlayback(
                    server,
                    requests,
                    "direct",
                    "/$prefix/direct-media/master.m3u8",
                    "/$prefix/direct-media/",
                    mediaGates.getValue("/$prefix/direct-media/"),
                )
            }
            verifyPlayback(
                server,
                requests,
                "queue",
                "/$prefix/queue/$queuePath",
                "/$prefix/queue-media/",
                mediaGates.getValue("/$prefix/queue-media/"),
                checkSeeking,
            )
        } finally {
            mediaGates.values.forEach(CountDownLatch::countDown)
            writeEvidence("http.txt", requests.joinToString("\n"))
            writeEvidence("route.txt", "adaptiveQueuePath=$queuePath\n")
            writeEvidence("controls.txt", controlActions.joinToString("\n"))
            server.shutdown()
            automation.serviceInfo = originalServiceInfo.apply { flags = originalFlags }
        }
    }

    private fun verifyPlayback(
        server: MockWebServer,
        requests: ConcurrentLinkedQueue<String>,
        label: String,
        path: String,
        mediaDirectory: String,
        mediaGate: CountDownLatch,
        checkSeeking: Boolean = false,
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
            verifyManifestTimelineBeforeMedia(checkNotNull(pid), since, label, mediaGate)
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
            verifyNativeHlsSource(checkNotNull(pid), since, label)
            if (checkSeeking) verifyNativeSeeking(checkNotNull(pid), since)
            writeEvidence(
                "$label-result.txt",
                "nativePid=$pid\nManifest-only HLS timeline, initialization, media segment and READY observed.\n",
            )
        } catch (failure: Throwable) {
            writeEvidence("$label-failure-ui.txt", playerUi())
            throw failure
        } finally {
            mediaGate.countDown()
            if (pid != null) {
                playerLog = nativePlayerLog(checkNotNull(pid), since)
            }
            writeEvidence("$label-log-scope.txt", "nativePid=$pid\nsinceEpoch=$since\nsourcePath=$path\n")
            writeEvidence("$label-player.log", playerLog)
            if (pid != null) {
                writeEvidence("$label-source.log", nativePlayerSourceLog(checkNotNull(pid), since))
                writeEvidence("$label-source-threads.txt", shell("ps -T -p $pid -o TID,CMD"))
            }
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

    private fun verifyManifestTimelineBeforeMedia(
        pid: String,
        since: String,
        label: String,
        mediaGate: CountDownLatch,
    ) {
        // HlsMediaSource publishes the playlist timeline before reading any media bytes.
        // ProgressiveMediaSource must extract its seek map from those blocked media responses.
        assertTrue("$label media was released before HLS source verification", mediaGate.count == 1L)
        await("$label did not publish the HLS VOD timeline before receiving media bytes") {
            nativePlayerLog(pid, since).contains("window [20.00, seekable=true, dynamic=false]")
        }
        val manifestLog = nativePlayerLog(pid, since)
        assertTrue("$label received media before source verification", !manifestLog.contains("videoInputFormat ["))
        writeEvidence(
            "$label-source-timeline.log",
            "Initialization and segment response bodies are still blocked.\n" + manifestLog,
        )
        mediaGate.countDown()
    }

    private fun verifyNativeHlsSource(pid: String, since: String, label: String) {
        val sourceLog = nativePlayerSourceLog(pid, since)
        assertTrue(
            "$label selected the progressive FFmpeg extractor for an HLS queue URL",
            !sourceLog.contains("FfmpegExtractor") && !sourceLog.contains("FFmpegExtractor_JNI"),
        )
    }

    private fun verifyNativeSeeking(pid: String, since: String) {
        await("The native HLS timeline was not a seekable 20-second VOD") {
            nativePlayerLog(pid, since).contains("window [20.00, seekable=true, dynamic=false]")
        }
        setPlaying(false)
        val results = listOf(0.65f, 0.20f, 0.90f).map { fraction ->
            val settled = seekAndCheck(pid, since, fraction)
            "requested=$fraction; ${verifyPlaybackAfterSeek(pid, since, settled)}"
        }
        writeEvidence(
            "seek-result.txt",
            "Forward 65%, backward 20%, near-end 90% became READY and resumed.\n" +
                results.joinToString("\n"),
        )
    }

    private fun verifyPlaybackAfterSeek(pid: String, since: String, resumedFrom: Float): String {
        val beforeResume = nativePlayerEvents(pid, since).size
        setPlaying(true)
        await("Native playback did not start after seeking to fraction=$resumedFrom") {
            nativePlayerEvents(pid, since).drop(beforeResume).any {
                "isPlaying [" in it && ", true]" in it
            }
        }
        val samples = mutableListOf<Float>()
        val until = SystemClock.uptimeMillis() + 3_000
        var ended = false
        while (SystemClock.uptimeMillis() < until) {
            val events = nativePlayerEvents(pid, since).drop(beforeResume)
            ended = events.any {
                ("state [" in it && ", ENDED]" in it) ||
                    ("reason=AUTO_TRANSITION," in it &&
                        oldPositionMs(it)?.let { position -> position >= 19_500 } == true)
            }
            if (ended) break
            progressFraction()?.let { fraction ->
                val previous = samples.lastOrNull() ?: resumedFrom
                assertTrue(
                    "Native HLS progress jumped backward after resume: $previous -> $fraction",
                    fraction >= previous - 0.025f,
                )
                samples.add(fraction)
            }
            SystemClock.sleep(250)
        }
        if (!ended) {
            awaitNativeReady(pid, since, "while playing after fraction=$resumedFrom")
            setPlaying(false)
            var pausedPosition: Long? = null
            await("The native engine did not report its position after pause") {
                pausedPosition = nativePlayerEvents(pid, since).drop(beforeResume).lastOrNull {
                    "playWhenReady [" in it && ", false, USER_REQUEST]" in it
                }?.let(::mediaPositionMs)
                pausedPosition != null
            }
            assertTrue(
                "Native playback did not advance after resume: from=$resumedFrom, " +
                    "pausedPositionMs=$pausedPosition, samples=$samples",
                checkNotNull(pausedPosition) >= resumedFrom * 20_000 + 750 &&
                    samples.any { it >= resumedFrom + 0.0375f },
            )
        }
        return "resumedFrom=$resumedFrom; ended=$ended; progressSamples=$samples"
    }

    private fun seekAndCheck(pid: String, since: String, fraction: Float): Float {
        showControls()
        val slider = checkNotNull(findResource("id_play_progress"))
        val range = checkNotNull(slider.rangeInfo) { "Native seek control has no range information" }
        val target = range.min + (range.max - range.min) * fraction
        val beforeSeek = nativePlayerEvents(pid, since).size
        val accepted = slider.performAction(
            AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id,
            Bundle().apply { putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, target) },
        )
        controlActions.add("seek fraction=$fraction range=${range.min}..${range.max} accepted=$accepted")
        assertTrue("Native seek control rejected fraction=$fraction", accepted)
        val targetMs = fraction * 20_000
        await("No native SEEK event reached $targetMs ms") {
            nativePlayerEvents(pid, since).drop(beforeSeek).any { line ->
                "positionDiscontinuity [" in line && "reason=SEEK," in line &&
                    seekPositionMs(line)?.let { abs(it - targetMs) <= 300 } == true
            }
        }
        awaitNativeReady(pid, since, "after seeking to $targetMs ms")
        // This fixture has keyframes at 0 and 10.416667 seconds; PICO uses PREVIOUS_SYNC.
        val previousSync = if (fraction >= 10.416667f / 20) 10.416667f / 20 else 0f
        var settled = -1f
        await("Native seek did not settle near $targetMs ms or its previous keyframe") {
            progressFraction()?.also { settled = it }
                ?.let { it in (previousSync - 0.015f)..(fraction + 0.025f) } == true
        }
        repeat(4) {
            SystemClock.sleep(300)
            val current = checkNotNull(progressFraction()) { "Native paused seek control disappeared" }
            assertTrue(
                "Paused native seek jumped: fraction=$fraction settled=$settled current=$current",
                abs(current - settled) <= 0.025f,
            )
        }
        assertTrue("Seeking unexpectedly resumed native playback", findNode(playerString("videoplayer_tooltip_play")) != null)
        controlActions.add("seek fraction=$fraction settled=$settled")
        return settled
    }

    private fun awaitNativeReady(pid: String, since: String, context: String) {
        await("Native playback remained unready $context") {
            nativePlayerEvents(pid, since).lastOrNull { "state [" in it }?.contains(", READY]") == true
        }
    }

    private fun mediaPositionMs(line: String): Long? =
        Regex("""mediaPos=([0-9]+(?:\.[0-9]+)?)""").find(line)
            ?.groupValues?.get(1)?.toDoubleOrNull()?.times(1_000)?.toLong()

    private fun seekPositionMs(line: String): Long? =
        Regex("""PositionInfo:new \[[^\]]*\bpos=([0-9]+)""").find(line)
            ?.groupValues?.get(1)?.toLongOrNull()

    private fun oldPositionMs(line: String): Long? =
        Regex("""PositionInfo:old \[[^\]]*\bpos=([0-9]+)""").find(line)
            ?.groupValues?.get(1)?.toLongOrNull()

    private fun progressFraction(): Float? {
        val range = findResource("id_play_progress")?.rangeInfo
        if (range == null) {
            revealControls()
            return null
        }
        if (range.max <= range.min) return null
        return (range.current - range.min) / (range.max - range.min)
    }

    private fun setPlaying(playing: Boolean) {
        val desired = playerString(if (playing) "videoplayer_tooltip_pause" else "videoplayer_tooltip_play")
        val opposite = playerString(if (playing) "videoplayer_tooltip_play" else "videoplayer_tooltip_pause")
        var lastClickAt = 0L
        await("Native player did not become ${if (playing) "playing" else "paused"}") {
            if (findNode(desired) != null) true
            else {
                val now = SystemClock.uptimeMillis()
                val node = findNode(opposite)
                if (node == null) revealControls()
                else if (now - lastClickAt >= 1_000) {
                    lastClickAt = now
                    performClick(opposite, node)
                }
                false
            }
        }
    }

    private fun showControls() {
        await("Native seek control did not appear") {
            if (findResource("id_play_progress") != null) true
            else {
                revealControls()
                false
            }
        }
    }

    private fun revealControls() {
        val now = SystemClock.uptimeMillis()
        if (now - lastControlRevealAt >= 750) {
            lastControlRevealAt = now
            val label = playerString("videoplayer_a11y_playback_control")
            performClick(label, findNode(label))
        }
    }

    private fun playerString(name: String): String {
        val resources = app.packageManager.getResourcesForApplication(PicoPlaylistHandoff.PLAYER_PACKAGE)
        val id = resources.getIdentifier(name, "string", PicoPlaylistHandoff.PLAYER_PACKAGE)
        check(id != 0) { "The installed PICO player has no string resource $name" }
        return resources.getString(id)
    }

    private fun performClick(label: String, target: AccessibilityNodeInfo?): Boolean {
        var node = target
        while (node != null && !node.isClickable) node = node.parent
        val accepted = node != null && node.isEnabled &&
            node.packageName?.toString() == PicoPlaylistHandoff.PLAYER_PACKAGE &&
            node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        controlActions.add("click=$label accepted=$accepted")
        return accepted
    }

    private fun findResource(id: String): AccessibilityNodeInfo? =
        findPlayerNode { it.viewIdResourceName?.substringAfterLast('/') == id }

    private fun findNode(label: String): AccessibilityNodeInfo? = findPlayerNode {
        it.text?.lines()?.any { line -> line == label } == true ||
            it.contentDescription?.lines()?.any { line -> line == label } == true
    }

    private fun findPlayerNode(predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        fun visit(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            if (node.packageName?.toString() == PicoPlaylistHandoff.PLAYER_PACKAGE &&
                node.isVisibleToUser && predicate(node)
            ) return node
            for (index in 0 until node.childCount) {
                node.getChild(index)?.let { child -> visit(child)?.let { return it } }
            }
            return null
        }
        for (root in windowRoots()) visit(root)?.let { return it }
        return null
    }

    private fun windowRoots(): List<AccessibilityNodeInfo> {
        automation.clearCache()
        val roots = mutableListOf<AccessibilityNodeInfo>()
        val displays = automation.windowsOnAllDisplays
        for (index in 0 until displays.size()) roots += displays.valueAt(index).mapNotNull { it.root }
        if (roots.isEmpty()) automation.rootInActiveWindow?.let(roots::add)
        return roots
    }

    private fun playerUi(): String = buildString {
        fun appendNode(node: AccessibilityNodeInfo, depth: Int) {
            if (node.packageName?.toString() == PicoPlaylistHandoff.PLAYER_PACKAGE) {
                val bounds = Rect().also(node::getBoundsInScreen)
                val range = node.rangeInfo
                appendLine(
                    "${" ".repeat(depth)}class=${node.className} text=${node.text} " +
                        "resourceId=${node.viewIdResourceName} state=${node.stateDescription} " +
                        "description=${node.contentDescription} visible=${node.isVisibleToUser} " +
                        "range=${range?.min}..${range?.max}:${range?.current} bounds=$bounds",
                )
            }
            for (index in 0 until node.childCount) node.getChild(index)?.let { appendNode(it, depth + 1) }
        }
        windowRoots().forEach { appendNode(it, 0) }
    }

    private fun nativePlayerLog(pid: String, since: String): String =
        // UiAutomation executes argv directly, so the timestamp must be one unquoted token.
        shell("logcat -d --pid=$pid -T $since -v threadtime,epoch -s EventLogger:I")

    private fun nativePlayerEvents(pid: String, since: String): List<String> =
        nativePlayerLog(pid, since).lineSequence().filter(String::isNotBlank).toList()

    private fun nativePlayerSourceLog(pid: String, since: String): String =
        shell(
            "logcat -d --pid=$pid -T $since -v threadtime,epoch " +
                "-s BundledExtractorsAdapter:V FFmpegExtractor_JNI:V",
        )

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
