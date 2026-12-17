package dev.margbug.mydouyin.space

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.margbug.mydouyin.tv.core.AuthStatus
import dev.margbug.mydouyin.tv.core.ChannelTab
import dev.margbug.mydouyin.tv.core.Comment
import dev.margbug.mydouyin.tv.core.CoreClient
import dev.margbug.mydouyin.tv.core.CoreEvent
import dev.margbug.mydouyin.tv.core.CoreException
import dev.margbug.mydouyin.tv.core.CoreRuntime
import dev.margbug.mydouyin.tv.core.CoreStart
import dev.margbug.mydouyin.tv.core.Detail
import dev.margbug.mydouyin.tv.core.FeedPage
import dev.margbug.mydouyin.tv.core.FilterGroup
import dev.margbug.mydouyin.tv.core.InteractAction
import dev.margbug.mydouyin.tv.core.InteractRequest
import dev.margbug.mydouyin.tv.core.MediaCard
import dev.margbug.mydouyin.tv.core.Mode
import dev.margbug.mydouyin.tv.core.ModeInfo
import dev.margbug.mydouyin.tv.core.NativeReverseBridge
import dev.margbug.mydouyin.tv.core.PlayRequest
import dev.margbug.mydouyin.tv.core.QrStart
import dev.margbug.mydouyin.tv.core.TvSettings
import dev.margbug.mydouyin.tv.core.episodeIndex
import dev.margbug.mydouyin.tv.player.PlaybackController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive

sealed interface Load<out T> {
    data object Loading : Load<Nothing>
    data class Ready<T>(val value: T) : Load<T>
    data class Failed(val message: String) : Load<Nothing>
}

enum class LibraryPage { FEED, SEARCH, HISTORY }
enum class ContentPage { LIBRARY, PLAYER }
enum class SidePanel { DETAILS, COMMENTS, ACCOUNT, SETTINGS, PHONE }
enum class PlaybackDestination { EMBEDDED, PICO_WINDOW }

data class Catalog(
    val cards: List<MediaCard> = emptyList(),
    val cursor: String = "",
    val hasMore: Boolean = false,
    val filters: List<FilterGroup> = emptyList(),
    val notice: String = "",
)

data class Comments(
    val items: List<Comment>,
    val cursor: String,
    val hasMore: Boolean,
)

data class Login(
    val mode: Mode,
    val code: Load<QrStart> = Load.Loading,
    val message: String = "",
    val expired: Boolean = false,
)

class SpaceStore(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val preferences = context.getSharedPreferences("space", Context.MODE_PRIVATE)
    private var bridge: NativeReverseBridge? = null
    private var startJob: Job? = null
    private var catalogJob: Job? = null
    private var playJob: Job? = null
    private var handoffJob: Job? = null
    private var commentsJob: Job? = null
    private var loginJob: Job? = null
    private var eventJob: Job? = null
    private var windowActive = false
    private var playbackQueue: List<MediaCard> = emptyList()

    var core: Load<Unit> by mutableStateOf(Load.Loading)
        private set
    var client: CoreClient? by mutableStateOf(null)
        private set
    var modes by mutableStateOf<List<ModeInfo>>(emptyList())
        private set
    var mode by mutableStateOf(Mode.DOUYIN)
        private set
    var channels by mutableStateOf<List<ChannelTab>>(emptyList())
        private set
    var channel by mutableStateOf("")
        private set
    var filters by mutableStateOf<Map<String, String>>(emptyMap())
        private set
    var page by mutableStateOf(LibraryPage.FEED)
        private set
    var contentPage by mutableStateOf(ContentPage.LIBRARY)
    var catalog: Load<Catalog> by mutableStateOf(Load.Loading)
        private set
    var loadingMore by mutableStateOf(false)
        private set
    var query by mutableStateOf("")
    var panel by mutableStateOf(SidePanel.DETAILS)
    var selected by mutableStateOf<MediaCard?>(null)
        private set
    var detail: Load<Detail>? by mutableStateOf(null)
        private set
    var resolving by mutableStateOf(false)
        private set
    var playError by mutableStateOf<String?>(null)
        private set
    var playbackDestination by mutableStateOf(PlaybackDestination.EMBEDDED)
        private set
    var windowFullscreen by mutableStateOf(false)
        private set
    var preparingPicoPlaylist by mutableStateOf(false)
        private set
    var comments: Load<Comments>? by mutableStateOf(null)
        private set
    var loadingComments by mutableStateOf(false)
        private set
    var auth by mutableStateOf(AuthStatus())
        private set
    var login by mutableStateOf<Login?>(null)
        private set
    var remoteWebUrl by mutableStateOf("")
        private set
    var settings by mutableStateOf(TvSettings())
        private set
    var savingSettings by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)
    var actionPending by mutableStateOf(false)
        private set

    val playback = PlaybackController(
        context = context,
        scope = scope,
        client = { client },
        settings = { settings },
        onEnded = {
            if (playbackDestination == PlaybackDestination.EMBEDDED && settings.autoplayNext) next()
        },
    )

    init {
        start()
    }

    fun start() {
        if (startJob?.isActive == true) return
        core = Load.Loading
        startJob = scope.launch {
            try {
                when (val result = CoreRuntime.start(context, NativeReverseBridge.currentProxy(context))) {
                    is CoreStart.Failed -> core = Load.Failed(result.message)
                    is CoreStart.LibraryMissing -> core = Load.Failed(result.reason)
                    is CoreStart.Ready -> {
                        val connection = CoreClient(result.endpoint)
                        client = connection
                        remoteWebUrl = result.endpoint.remoteWebUrl
                        bridge?.stop()
                        bridge = NativeReverseBridge(context, connection, scope).also { it.start() }
                        settings = attempt { connection.settings() }.getOrDefault(TvSettings())
                        modes = connection.modes()
                        core = Load.Ready(Unit)
                        refreshAuth()
                        eventJob?.cancel()
                        eventJob = launch {
                            connection.events(onConnected = { refreshAuth() }).collect(::onEvent)
                        }
                        val remembered = Mode.fromId(preferences.getString("mode", null).orEmpty())
                        selectMode(remembered ?: Mode.DOUYIN)
                        launch {
                            attempt { connection.health() }.onSuccess {
                                if (it.remoteWebUrl.isNotBlank()) remoteWebUrl = it.remoteWebUrl
                            }
                        }
                    }
                }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                core = Load.Failed(errorMessage(error))
            }
        }
    }

    fun selectMode(next: Mode) {
        mode = next
        preferences.edit().putString("mode", next.id).apply()
        page = LibraryPage.FEED
        channel = ""
        channels = emptyList()
        filters = emptyMap()
        loadCatalog(loadChannels = true)
    }

    fun selectChannel(next: String) {
        channel = next
        filters = emptyMap()
        page = LibraryPage.FEED
        loadCatalog()
    }

    fun selectFilter(key: String, value: String) {
        filters = filters + (key to value)
        loadCatalog()
    }

    fun showFeed() {
        page = LibraryPage.FEED
        loadCatalog(loadChannels = channels.isEmpty())
    }

    fun search() {
        if (query.isBlank()) return
        query = query.trim()
        page = LibraryPage.SEARCH
        loadCatalog()
    }

    fun history() {
        page = LibraryPage.HISTORY
        loadCatalog()
    }

    fun refresh() = loadCatalog(loadChannels = page == LibraryPage.FEED && channels.isEmpty())

    private fun loadCatalog(loadChannels: Boolean = false, append: Boolean = false, advanceAfterLoad: Boolean = false) {
        val connection = client ?: return
        val previous = (catalog as? Load.Ready)?.value
        if (append && (previous == null || !previous.hasMore || loadingMore)) return
        catalogJob?.cancel()
        if (append) loadingMore = true else {
            loadingMore = false
            catalog = Load.Loading
        }
        val requestedMode = mode
        val requestedPage = page
        val requestedQuery = query.trim()
        val requestedFilters = filters
        val waitingCard = if (advanceAfterLoad) selected else null
        catalogJob = scope.launch {
            try {
                if (loadChannels) {
                    channels = connection.channels(requestedMode)
                    channel = channels.firstOrNull()?.id.orEmpty()
                }
                val result = when (requestedPage) {
                    LibraryPage.FEED -> {
                        if (channel.isEmpty()) Catalog(notice = "此平台暂时没有可用频道")
                        else connection.feed(
                            requestedMode, channel, if (append) previous!!.cursor else "",
                            requestedFilters,
                        ).asCatalog()
                    }
                    LibraryPage.HISTORY -> Catalog(connection.history())
                    LibraryPage.SEARCH -> {
                        val response = connection.search(requestedQuery, requestedMode)
                        Catalog(
                            cards = response.sections.flatMap { it.items },
                            notice = response.sections.map { it.error }.filter { it.isNotBlank() }.joinToString("\n"),
                        )
                    }
                }
                ensureActive()
                val loaded = if (append) result.copy(
                        cards = (previous!!.cards + result.cards).distinctBy { it.source to it.id },
                        filters = result.filters.ifEmpty { previous.filters },
                    ) else result
                catalog = Load.Ready(loaded)
                if (append && previous?.cards?.any { it.sameVideo(selected) } == true) {
                    playbackQueue = loaded.cards
                }
                if (waitingCard != null && waitingCard.sameVideo(selected)) {
                    adjacentVideo(playbackQueue, waitingCard, 1)?.let { open(it) }
                }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                if (append && previous != null) {
                    catalog = Load.Ready(previous)
                    message = errorMessage(error)
                } else catalog = Load.Failed(errorMessage(error))
            } finally {
                if (coroutineContext[Job]?.isActive == true) loadingMore = false
            }
        }
    }

    fun loadMore() = loadCatalog(append = true)

    fun open(card: MediaCard, positionSec: Int? = null) {
        if (card.extra["reservationOnly"] == JsonPrimitive(true)) {
            message = "这部短剧尚未上线"
            return
        }
        val visibleCards = (catalog as? Load.Ready)?.value?.cards.orEmpty()
        playbackQueue = when {
            visibleCards.any { it.sameVideo(card) } -> visibleCards
            playbackQueue.any { it.sameVideo(card) } -> playbackQueue
            else -> listOf(card)
        }
        cancelHandoff()
        playJob?.cancel()
        commentsJob?.cancel()
        playback.close()
        playbackDestination = PlaybackDestination.EMBEDDED
        selected = card
        detail = Load.Loading
        comments = null
        loadingComments = false
        panel = SidePanel.DETAILS
        resolving = true
        playError = null
        val connection = client ?: return
        playJob = scope.launch {
            try {
                coroutineScope {
                    val detailRequest = async {
                        val fetched = attempt { connection.detail(card) }
                        ensureActive()
                        detail = fetched.fold({ Load.Ready(it) }, { Load.Failed(errorMessage(it)) })
                        fetched.getOrNull()
                    }
                    val needsEpisodes = card.source in setOf(Mode.TVBOX, Mode.HONGGUO, Mode.RENREN)
                    val data = if (needsEpisodes) detailRequest.await() else null
                    val resumeRoute = data?.resumeRouteId.orEmpty()
                    val route = data?.routes?.firstOrNull { it.id == resumeRoute } ?: data?.routes?.firstOrNull()
                    val episodeIndex = data?.resumeEpisodeIndex ?: card.episodeIndex
                    val request = PlayRequest(
                        source = card.source,
                        id = card.id,
                        routeId = route?.id.orEmpty(),
                        episodeIndex = episodeIndex,
                        episodeId = route?.episodes?.firstOrNull { it.index == episodeIndex }?.id.orEmpty(),
                        extra = data?.card?.extra ?: card.extra,
                    )
                    val session = connection.play(request)
                    ensureActive()
                    playback.open(session, request, positionSec ?: data?.resumePositionSec, card)
                    if (!windowActive) playback.suspend()
                    resolving = false
                }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                playError = errorMessage(error)
            } finally {
                if (coroutineContext[Job]?.isActive == true) resolving = false
            }
        }
    }

    fun retryPlayback() {
        val request = playback.request
        if (request != null) changeStream(request) else selected?.let { open(it) }
    }

    fun playInPicoWindow(launchContext: Context = context) {
        val session = playback.session ?: return
        if (resolving || preparingPicoPlaylist) return
        val current = selected
        val connection = client
        if (current == null || connection == null) {
            launchPicoPlayer(
                launchContext,
                Intent(Intent.ACTION_VIEW)
                    .setDataAndType(Uri.parse(session.streamUrl), "video/*")
                    .setPackage(PicoPlaylistHandoff.PLAYER_PACKAGE)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            return
        }
        val visible = (catalog as? Load.Ready)?.value?.cards.orEmpty()
        val cards = picoQueueCards(current, visible.ifEmpty { playbackQueue })
        if (cards.size > 128) {
            message = "当前列表超过 128 条，请缩小搜索或选择一个频道后再打开播放列表"
            return
        }
        val selectedIndex = cards.indexOfFirst { it.sameVideo(current) }
        val requests = cards.map { card ->
            if (card.sameVideo(current) && playback.request != null) playback.request!!
            else PlayRequest(source = card.source, id = card.id, episodeIndex = card.episodeIndex, extra = card.extra)
        }
        preparingPicoPlaylist = true
        handoffJob = scope.launch {
            var queueId: String? = null
            var launched = false
            try {
                val queue = connection.createPlayQueue(requests, prepareIndex = selectedIndex)
                queueId = queue.id
                require(queue.urls.size == cards.size) { "播放列表地址数量不匹配" }
                val items = cards.mapIndexed { index, card ->
                    PicoPlaylistItem(
                        id = "${card.source.id}:${card.id}",
                        title = card.title.ifBlank { card.id },
                        streamUrl = queue.urls[index],
                        durationMs = card.durationSec.toLong() * 1000,
                    )
                }
                val intent = withContext(Dispatchers.IO) {
                    PicoPlaylistHandoff.createIntent(context, items, selectedIndex)
                }
                ensureActive()
                if (playback.session !== session) return@launch
                launched = launchPicoPlayer(launchContext, intent)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                message = "无法准备 PICO 播放列表：${errorMessage(error)}"
            } finally {
                if (!launched && queueId != null) withContext(NonCancellable) {
                    attempt { connection.deletePlayQueue(queueId) }
                }
                if (handoffJob == coroutineContext[Job]) {
                    preparingPicoPlaylist = false
                    handoffJob = null
                }
            }
        }
    }

    private fun launchPicoPlayer(launchContext: Context, intent: Intent): Boolean {
        try {
            launchContext.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            message = "未找到 PICO 系统播放器，视频仍可在此播放"
            return false
        } catch (_: SecurityException) {
            message = "PICO 系统播放器无法打开此视频，视频仍可在此播放"
            return false
        }
        playbackDestination = PlaybackDestination.PICO_WINDOW
        windowFullscreen = false
        playback.suspend()
        return true
    }

    private fun cancelHandoff() {
        handoffJob?.cancel()
        handoffJob = null
        preparingPicoPlaylist = false
    }

    fun returnToEmbeddedPlayback() {
        playbackDestination = PlaybackDestination.EMBEDDED
        if (windowActive) {
            playback.resume()
            playback.playWhenReady(true)
        }
    }

    fun toggleWindowFullscreen() {
        if (!windowFullscreen && (playback.session == null || playbackDestination != PlaybackDestination.EMBEDDED)) return
        windowFullscreen = !windowFullscreen
    }

    fun closeVideo() {
        cancelHandoff()
        playJob?.cancel()
        commentsJob?.cancel()
        playback.close()
        playbackDestination = PlaybackDestination.EMBEDDED
        windowFullscreen = false
        selected = null
        playbackQueue = emptyList()
        detail = null
        comments = null
        resolving = false
        playError = null
        contentPage = ContentPage.LIBRARY
    }

    fun previous() {
        val session = playback.session
        val episode = session?.episodes?.lastOrNull { it.index < session.currentEpisodeIndex }
        if (episode != null) selectEpisode(episode.index, episode.id) else move(-1)
    }

    fun next() {
        val session = playback.session
        val episodes = session?.episodes.orEmpty()
        val nextEpisode = episodes.firstOrNull { it.index > (session?.currentEpisodeIndex ?: 0) }
        if (nextEpisode != null) {
            selectEpisode(nextEpisode.index, nextEpisode.id)
            return
        }
        session?.nextCard?.let { open(it); return }
        move(1)
    }

    private fun move(delta: Int) {
        val current = selected ?: return
        val adjacent = adjacentVideo(playbackQueue, current, delta)
        val visible = (catalog as? Load.Ready)?.value
        if (adjacent != null) open(adjacent)
        else if (delta > 0 && visible?.hasMore == true && visible.cards.any { it.sameVideo(current) }) {
            loadCatalog(append = true, advanceAfterLoad = true)
        } else message = if (delta < 0) "已经是第一条视频" else "已经是最后一条视频"
    }

    fun selectQuality(id: String) {
        playback.request?.let { changeStream(it.copy(quality = id)) }
    }

    fun selectRoute(id: String) {
        playback.request?.let { changeStream(it.copy(routeId = id)) }
    }

    fun selectEpisode(index: Int, id: String) {
        playback.request?.let {
            changeStream(it.copy(episodeIndex = index, episodeId = id), preservePosition = false)
        }
    }

    private fun changeStream(request: PlayRequest, preservePosition: Boolean = true) {
        val connection = client ?: return
        cancelHandoff()
        playJob?.cancel()
        val position = if (preservePosition) (playback.positionMs() / 1000).toInt() else 0
        val playing = playback.isPlaying
        resolving = true
        playError = null
        playJob = scope.launch {
            try {
                val session = connection.play(request)
                ensureActive()
                playbackDestination = PlaybackDestination.EMBEDDED
                playback.open(session, request, position, selected)
                if (preservePosition) playback.playWhenReady(playing)
                if (!windowActive) playback.suspend()
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                if (playbackDestination == PlaybackDestination.PICO_WINDOW) {
                    message = errorMessage(error)
                } else {
                    playError = errorMessage(error)
                }
            } finally {
                if (coroutineContext[Job]?.isActive == true) resolving = false
            }
        }
    }

    fun showComments() {
        panel = SidePanel.COMMENTS
        if (comments == null) loadComments()
    }

    fun loadComments(append: Boolean = false) {
        val connection = client ?: return
        val card = selected ?: return
        val previous = (comments as? Load.Ready)?.value
        if (append && (previous == null || !previous.hasMore || loadingComments)) return
        commentsJob?.cancel()
        if (append) loadingComments = true else comments = Load.Loading
        commentsJob = scope.launch {
            try {
                val response = connection.comments(card.source, card.id, if (append) previous!!.cursor else "")
                ensureActive()
                comments = Load.Ready(
                    Comments(
                        items = (if (append) previous!!.items + response.items else response.items).distinctBy { it.id },
                        cursor = response.nextCursor,
                        hasMore = response.hasMore,
                    ),
                )
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                if (append) message = errorMessage(error) else comments = Load.Failed(errorMessage(error))
            } finally {
                if (coroutineContext[Job]?.isActive == true) loadingComments = false
            }
        }
    }

    fun interact(action: InteractAction) {
        val connection = client ?: return
        val card = selected ?: return
        val actions = playback.session?.actions ?: return
        if (actionPending) return
        val on = when (action) {
            InteractAction.LIKE -> !actions.liked
            InteractAction.COLLECT -> !actions.collected
            InteractAction.FOLLOW -> !actions.followed
            else -> true
        }
        actionPending = true
        scope.launch {
            try {
                val updated = connection.interact(InteractRequest(card.source, card.id, action, on, card.authorId))
                if (selected?.source == card.source && selected?.id == card.id) playback.updateActions(updated)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                message = errorMessage(error)
            } finally {
                actionPending = false
            }
        }
    }

    fun startLogin(loginMode: Mode = mode) {
        val connection = client ?: return
        cancelLogin()
        panel = SidePanel.ACCOUNT
        login = Login(loginMode)
        loginJob = scope.launch {
            try {
                var code = connection.qrStart(loginMode)
                login = Login(loginMode, Load.Ready(code), "等待扫码")
                val deadline = SystemClock.uptimeMillis() + code.expiresInSec * 1000L
                var interval = code.pollIntervalSec.coerceAtLeast(2) * 1000L
                while (SystemClock.uptimeMillis() < deadline) {
                    delay(interval)
                    val poll = attempt { connection.qrPoll(loginMode, code.sessionId) }.getOrNull() ?: continue
                    if (poll.slowDown) interval += 5000
                    if (poll.qrUrl.isNotBlank()) code = code.copy(qrUrl = poll.qrUrl)
                    login = Login(
                        loginMode, Load.Ready(code),
                        poll.message.ifBlank { if (poll.status == "scanned") "已扫码，请在手机上确认" else "等待扫码" },
                        poll.dead,
                    )
                    if (poll.done) {
                        login = null
                        refreshAuth()
                        message = "${loginMode.fallbackLabel} 登录成功"
                        if (mode == loginMode) refresh()
                        return@launch
                    }
                    if (poll.dead) return@launch
                }
                login = login?.copy(message = "二维码已过期", expired = true)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                login = Login(loginMode, Load.Failed(errorMessage(error)), expired = true)
            }
        }
    }

    fun cancelLogin() {
        loginJob?.cancel()
        login = null
    }

    fun logout(loginMode: Mode) {
        val connection = client ?: return
        scope.launch {
            attempt { connection.logout(loginMode) }
                .onSuccess { refreshAuth(); message = "已退出${loginMode.fallbackLabel}" }
                .onFailure { message = errorMessage(it) }
        }
    }

    private fun refreshAuth() {
        val connection = client ?: return
        scope.launch {
            attempt { connection.authStatus() }.onSuccess { auth = it }
            attempt { connection.modes() }.onSuccess { modes = it }
        }
    }

    fun saveSettings(updated: TvSettings) {
        val connection = client ?: return
        if (savingSettings) return
        savingSettings = true
        scope.launch {
            try {
                val previous = settings
                settings = connection.saveSettings(updated)
                if (settings.subtitlesEnabled != previous.subtitlesEnabled || settings.subtitlesBilingual != previous.subtitlesBilingual) {
                    val tracks = playback.session?.subtitles.orEmpty()
                    playback.selectSubtitle(
                        if (settings.subtitlesEnabled) {
                            tracks.firstOrNull { it.bilingual == settings.subtitlesBilingual } ?: tracks.firstOrNull()
                        } else null,
                    )
                }
                if (settings.skipLive != previous.skipLive && page == LibraryPage.FEED) refresh()
                message = "设置已保存"
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                message = errorMessage(error)
            } finally {
                savingSettings = false
            }
        }
    }

    fun resumeWindow() {
        windowActive = true
        if (playbackDestination == PlaybackDestination.EMBEDDED) playback.resume()
    }

    fun suspendWindow() {
        windowActive = false
        playback.suspend()
    }

    fun close() {
        playback.close()
        bridge?.stop()
        scope.cancel()
        CoreRuntime.stop()
    }

    private fun onEvent(event: CoreEvent) {
        when (event) {
            is CoreEvent.AuthUpdated -> {
                refreshAuth()
                if (event.mode == mode && event.signedIn && page == LibraryPage.FEED) refresh()
            }
            is CoreEvent.RemoteSearch -> {
                Mode.fromId(event.mode)?.let { mode = it; channels = emptyList(); channel = "" }
                query = event.query
                search()
                windowFullscreen = false
                panel = SidePanel.DETAILS
                contentPage = ContentPage.LIBRARY
            }
            is CoreEvent.RemoteOpen -> openFromPhone(MediaCard(event.source, event.id))
            is CoreEvent.Handoff -> openFromPhone(event.card, event.positionSec)
            is CoreEvent.RemoteKeyPressed -> when (event.key) {
                "play", "pause", "space", "ok", "enter" -> {
                    if (playbackDestination == PlaybackDestination.EMBEDDED) playback.togglePlayPause()
                }
                "left" -> if (playbackDestination == PlaybackDestination.EMBEDDED) playback.seekBy(-10)
                "right" -> if (playbackDestination == PlaybackDestination.EMBEDDED) playback.seekBy(10)
                "up" -> previous()
                "down" -> next()
                "back" -> closeVideo()
            }
            is CoreEvent.SourceAdded -> if (mode == Mode.TVBOX) refresh()
            is CoreEvent.ProxyUpdated -> settings = settings.copy(proxyUrl = event.proxyUrl)
            is CoreEvent.Toast -> message = event.message
            else -> Unit
        }
    }

    private fun openFromPhone(card: MediaCard, positionSec: Int? = null) {
        open(card, positionSec)
        if (selected == card) contentPage = ContentPage.PLAYER
    }
}

internal fun FeedPage.asCatalog() = Catalog(
    cards = (listOfNotNull(hero) + items + shelves.flatMap { it.items }).distinctBy { it.source to it.id },
    cursor = nextCursor,
    hasMore = hasMore,
    filters = filters,
)

internal fun adjacentVideo(cards: List<MediaCard>, current: MediaCard, direction: Int): MediaCard? {
    require(direction == -1 || direction == 1)
    val index = cards.indexOfFirst { it.sameVideo(current) }
    if (index < 0) return null
    val indices = if (direction > 0) (index + 1)..cards.lastIndex else (index - 1) downTo 0
    return indices.firstNotNullOfOrNull { next ->
        cards.getOrNull(next)?.takeUnless { it.extra["reservationOnly"] == JsonPrimitive(true) }
    }
}

internal fun picoQueueCards(current: MediaCard, visible: List<MediaCard>): List<MediaCard> {
    val playable = visible.filterNot { it.extra["reservationOnly"] == JsonPrimitive(true) }
        .distinctBy { it.source to it.id }
    return if (playable.any { it.sameVideo(current) }) playable else listOf(current) + playable
}

private fun MediaCard.sameVideo(other: MediaCard?): Boolean =
    other != null && source == other.source && id == other.id

internal fun errorMessage(error: Throwable): String = when (error) {
    is CoreException -> error.detail.message.ifBlank { "服务暂时不可用 (${error.status})" }
    else -> error.message?.take(240) ?: "连接失败，请重试"
}

private suspend fun <T> attempt(block: suspend () -> T): Result<T> = try {
    Result.success(block())
} catch (error: Exception) {
    if (error is CancellationException) throw error
    Result.failure(error)
}
