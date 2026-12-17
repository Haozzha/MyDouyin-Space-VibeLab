package dev.margbug.mydouyin.space.content

import android.view.Window
import android.view.WindowManager
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.CircularProgressIndicator
import com.pico.spatial.ui.design.Icon
import com.pico.spatial.ui.design.IconButton
import com.pico.spatial.ui.design.IconButtonDefaults
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.design.SearchField
import com.pico.spatial.ui.design.SegmentControl
import com.pico.spatial.ui.design.SegmentItem
import com.pico.spatial.ui.design.Slider
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.design.ToggleButton
import com.pico.spatial.ui.design.menu.Menu
import com.pico.spatial.ui.design.menu.MenuItem
import com.pico.spatial.ui.design.windows.CoachmarkBox
import com.pico.spatial.ui.design.windows.CoachmarkDirection
import com.pico.spatial.ui.design.windows.Sheet
import com.pico.spatial.ui.design.windows.SimpleCoachmark
import com.pico.spatial.ui.design.windows.TabBar
import com.pico.spatial.ui.foundation.layout.offset
import com.pico.spatial.ui.platform.resize.SpatialContainerUtils
import dev.margbug.mydouyin.space.ContentPage
import dev.margbug.mydouyin.space.LibraryPage
import dev.margbug.mydouyin.space.Load
import dev.margbug.mydouyin.space.PlaybackDestination
import dev.margbug.mydouyin.space.SidePanel
import dev.margbug.mydouyin.space.SpaceStore
import dev.margbug.mydouyin.space.platform.SpatialApplication
import dev.margbug.mydouyin.tv.R
import dev.margbug.mydouyin.tv.core.InteractAction
import dev.margbug.mydouyin.tv.core.MediaCard
import dev.margbug.mydouyin.tv.core.Mode
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.abs

internal val Foreground: Color
    @Composable get() = PicoTheme.colorScheme.labelPrimary
internal val Muted: Color
    @Composable get() = PicoTheme.colorScheme.labelSecondary
internal val Accent: Color
    @Composable get() = PicoTheme.colorScheme.interaction

private sealed interface VideoWindowFit {
    data object Waiting : VideoWindowFit
    data class Resizing(val size: DpSize) : VideoWindowFit
    data object Complete : VideoWindowFit
    data object Manual : VideoWindowFit
}

private data class DetailWindow(
    val librarySize: DpSize,
    val sessionId: String?,
    val aspectRatio: Float,
    val fit: VideoWindowFit = VideoWindowFit.Waiting,
    val maximumSize: DpSize = WindowLayout.maximum,
)

private data class VideoViewport(val window: DpSize, val size: DpSize) {
    val chrome: DpSize get() = DpSize(window.width - size.width, window.height - size.height)
}

private fun DpSize.closeTo(other: DpSize): Boolean =
    abs(width.value - other.width.value) <= 1f && abs(height.value - other.height.value) <= 1f

@Composable
fun HomePage() {
    val context = LocalContext.current
    val density = LocalDensity.current
    val application = context.applicationContext as SpatialApplication
    val store = application.store
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val hasVideo = store.selected != null || store.playback.session != null
    var detailSheet by remember { mutableStateOf(false) }
    var detailWindow by remember { mutableStateOf<DetailWindow?>(null) }
    var videoViewport by remember { mutableStateOf<VideoViewport?>(null) }
    var beforeFullscreen by remember { mutableStateOf<DpSize?>(null) }
    fun resize(size: DpSize): Boolean =
        SpatialContainerUtils.resizeCurrentWindowContainer(
            context, with(density) { size.width.roundToPx() }, with(density) { size.height.roundToPx() },
        ).also { accepted ->
            if (!accepted) store.message = "暂时无法调整窗口尺寸"
        }
    val libraryState = key(store.mode, store.page, store.channel, store.filters) {
        rememberLazyGridState()
    }
    val closeVideo = {
        store.closeVideo()
        detailSheet = false
    }
    LaunchedEffect(hasVideo, store.contentPage) {
        if (!hasVideo || store.contentPage == ContentPage.LIBRARY) {
            detailSheet = false
        }
    }
    DisposableEffect(lifecycle, store) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> store.resumeWindow()
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> store.suspendWindow()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) store.resumeWindow()
        onDispose {
            lifecycle.removeObserver(observer)
            store.suspendWindow()
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val windowSize = DpSize(maxWidth, maxHeight)
        val sessionId = store.playback.session?.sessionId
        val videoAspect = store.playback.videoAspect
        LaunchedEffect(store.windowFullscreen, videoAspect) {
            if (store.windowFullscreen) {
                if (beforeFullscreen == null) beforeFullscreen = windowSize
                detailSheet = false
                WindowLayout.fitVideo(videoAspect, DpSize.Zero)?.let { target ->
                    if (!windowSize.closeTo(target)) resize(target)
                }
            } else {
                beforeFullscreen?.let { previousSize ->
                    if (store.contentPage == ContentPage.PLAYER) {
                        detailWindow = detailWindow?.let { detail ->
                            if (detail.fit == VideoWindowFit.Manual) detail
                            else detail.copy(fit = VideoWindowFit.Complete)
                        }
                        resize(previousSize)
                    }
                }
                beforeFullscreen = null
            }
        }
        LaunchedEffect(store.contentPage, sessionId, videoAspect) {
            val previous = detailWindow
            if (store.contentPage == ContentPage.LIBRARY) {
                if (previous != null) resize(previous.librarySize)
                detailWindow = null
                videoViewport = null
            } else if (previous == null || previous.sessionId != sessionId) {
                detailWindow = DetailWindow(previous?.librarySize ?: windowSize, sessionId, videoAspect)
            } else if (previous.aspectRatio != videoAspect && previous.fit != VideoWindowFit.Manual) {
                detailWindow = previous.copy(aspectRatio = videoAspect, fit = VideoWindowFit.Waiting)
            }
        }
        LaunchedEffect(detailWindow, videoViewport, windowSize, store.windowFullscreen, store.playbackDestination, store.resolving) {
            val detail = detailWindow ?: return@LaunchedEffect
            val viewport = videoViewport ?: return@LaunchedEffect
            if (detail.sessionId == null || store.resolving || store.windowFullscreen ||
                store.playbackDestination != PlaybackDestination.EMBEDDED ||
                detail.fit == VideoWindowFit.Manual || detail.fit == VideoWindowFit.Complete
            ) return@LaunchedEffect
            val pending = (detail.fit as? VideoWindowFit.Resizing)?.size
            if (pending != null && !windowSize.closeTo(pending)) {
                delay(500)
                val maximum = WindowLayout.maximumAfterResize(pending, windowSize, detail.maximumSize)
                detailWindow = if (maximum == detail.maximumSize) detail.copy(fit = VideoWindowFit.Complete)
                else detail.copy(maximumSize = maximum, fit = VideoWindowFit.Waiting)
                return@LaunchedEffect
            }
            if (!viewport.window.closeTo(windowSize)) return@LaunchedEffect
            val target = WindowLayout.fitVideo(detail.aspectRatio, viewport.chrome, detail.maximumSize)
            if (target == null) {
                detailWindow = detail.copy(fit = VideoWindowFit.Complete)
                return@LaunchedEffect
            }
            if (viewport.window.closeTo(target)) {
                detailWindow = detail.copy(fit = VideoWindowFit.Complete)
            } else {
                detailWindow = detail.copy(fit = VideoWindowFit.Resizing(target))
                if (!resize(target)) detailWindow = detail.copy(fit = VideoWindowFit.Complete)
            }
        }
        val measureVideo: (DpSize) -> Unit = { size -> videoViewport = VideoViewport(windowSize, size) }
        if (!store.windowFullscreen && store.core is Load.Ready) {
            NavigationCapsule(
                store = store,
                page = store.contentPage,
                onNavigate = {
                    detailSheet = false
                    store.panel = SidePanel.DETAILS
                    store.contentPage = it
                },
                onPanel = {
                    detailSheet = false
                    store.panel = it
                },
            )
        }
        if (store.windowFullscreen) {
            FullscreenViewer(store)
        } else {
            Column(Modifier.fillMaxSize().padding(24.dp)) {
                Header(
                    store, windowSize = windowSize,
                    onResize = { size ->
                        if (resize(size)) {
                            detailWindow = detailWindow?.copy(librarySize = size, fit = VideoWindowFit.Manual)
                        }
                    },
                    onBrowse = {
                        store.contentPage = ContentPage.LIBRARY
                        detailSheet = false
                    },
                )
                Spacer(Modifier.height(16.dp))
                when (val core = store.core) {
                    Load.Loading -> Status("正在连接内容服务", busy = true, modifier = Modifier.weight(1f).fillMaxWidth())
                    is Load.Failed -> Status(core.message, modifier = Modifier.weight(1f).fillMaxWidth(), retry = store::start)
                    is Load.Ready -> when {
                        store.contentPage == ContentPage.LIBRARY -> Library(
                            store, Modifier.weight(1f).fillMaxWidth(), libraryState, WindowLayout.galleryColumns(windowSize),
                        ) { card ->
                            store.open(card)
                            if (store.selected == card) {
                                detailSheet = false
                                store.contentPage = ContentPage.PLAYER
                            }
                        }
                        else -> Viewer(
                            store, Modifier.weight(1f).fillMaxWidth(), onClose = closeVideo, onVideoSize = measureVideo,
                        ) {
                            detailSheet = true
                        }
                    }
                }
                store.message?.let { text ->
                    Row(
                        Modifier.fillMaxWidth().padding(top = 12.dp)
                            .background(PicoTheme.colorScheme.fillSecondary).padding(start = 18.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Label(text, Modifier.weight(1f), size = 20)
                        ToolButton(R.drawable.space_ic_x, "关闭提示", onClick = { store.message = null })
                    }
                }
            }
        }
    }
    if (store.windowFullscreen) return
    if (store.panel == SidePanel.ACCOUNT || store.panel == SidePanel.SETTINGS || store.panel == SidePanel.PHONE) {
        Sheet(
            modifier = Modifier.width(672.dp),
            onDismissRequest = { store.panel = SidePanel.DETAILS },
            title = {
                Text(
                    when (store.panel) {
                        SidePanel.ACCOUNT -> "账号"
                        SidePanel.SETTINGS -> "设置"
                        else -> "手机助手"
                    },
                )
            },
        ) {
            SidePanelContent(store, Modifier.fillMaxWidth().heightIn(max = 624.dp))
        }
    } else if (detailSheet) {
        Sheet(
            modifier = Modifier.width(672.dp),
            onDismissRequest = { detailSheet = false },
            title = { Text(if (store.panel == SidePanel.COMMENTS) "评论" else "详情") },
        ) {
            SidePanelContent(store, Modifier.fillMaxWidth().heightIn(max = 624.dp))
        }
    }
}

@Composable
private fun NavigationCapsule(
    store: SpaceStore,
    page: ContentPage,
    onNavigate: (ContentPage) -> Unit,
    onPanel: (SidePanel) -> Unit,
) {
    val panelOpen = store.panel in setOf(SidePanel.PHONE, SidePanel.ACCOUNT, SidePanel.SETTINGS)
    TabBar {
        item(
            selected = !panelOpen && page == ContentPage.LIBRARY && store.page != LibraryPage.HISTORY,
            onClick = {
                if (store.page == LibraryPage.HISTORY) store.showFeed()
                onNavigate(ContentPage.LIBRARY)
            },
            mainContent = {
                Image(painterResource(store.mode.icon), null, Modifier.size(28.dp).clip(CircleShape))
            },
            supportContent = { Text("视频列表") },
            modifier = Modifier.semantics { contentDescription = "视频列表" },
        )
        item(
            selected = !panelOpen && page == ContentPage.PLAYER,
            onClick = { onNavigate(ContentPage.PLAYER) },
            mainContent = { Icon(painterResource(R.drawable.space_ic_play), null, Modifier.size(28.dp)) },
            supportContent = { Text("正在播放") },
            modifier = Modifier.semantics { contentDescription = "正在播放" },
        )
        item(
            selected = !panelOpen && page == ContentPage.LIBRARY && store.page == LibraryPage.HISTORY,
            onClick = {
                store.history()
                onNavigate(ContentPage.LIBRARY)
            },
            mainContent = { Icon(painterResource(R.drawable.space_ic_history), null, Modifier.size(28.dp)) },
            supportContent = { Text("观看记录") },
            modifier = Modifier.semantics { contentDescription = "观看记录" },
        )
        item(
            selected = store.panel == SidePanel.PHONE,
            onClick = { onPanel(SidePanel.PHONE) },
            mainContent = { Icon(painterResource(R.drawable.space_ic_qr_code), null, Modifier.size(28.dp)) },
            supportContent = { Text("手机助手") },
            modifier = Modifier.semantics { contentDescription = "手机助手" },
        )
        item(
            selected = store.panel == SidePanel.ACCOUNT,
            onClick = { onPanel(SidePanel.ACCOUNT) },
            mainContent = { Icon(painterResource(R.drawable.space_ic_user), null, Modifier.size(28.dp)) },
            supportContent = { Text("账号") },
            modifier = Modifier.semantics { contentDescription = "账号" },
        )
        item(
            selected = store.panel == SidePanel.SETTINGS,
            onClick = { onPanel(SidePanel.SETTINGS) },
            mainContent = { Icon(painterResource(R.drawable.space_ic_settings), null, Modifier.size(28.dp)) },
            supportContent = { Text("设置") },
            modifier = Modifier.semantics { contentDescription = "设置" },
        )
    }
}

@Composable
private fun Header(store: SpaceStore, windowSize: DpSize, onResize: (DpSize) -> Unit, onBrowse: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            "MVideo Space", Modifier.weight(1f), color = Foreground,
            style = PicoTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        if (store.core is Load.Ready) {
            Picker(
                store.mode.fallbackLabel,
                store.modes.map { it.id }.ifEmpty { Mode.entries.toList() }
                    .map { it.id to it.fallbackLabel },
            ) { id ->
                Mode.fromId(id)?.let {
                    store.selectMode(it)
                    onBrowse()
                }
            }
        }
        SegmentControl(Modifier.width(192.dp)) {
            SegmentItem(
                selected = windowSize == WindowLayout.landscape,
                onClick = { onResize(WindowLayout.landscape) }, title = { Text("横屏") },
            )
            SegmentItem(
                selected = windowSize == WindowLayout.portrait,
                onClick = { onResize(WindowLayout.portrait) }, title = { Text("竖屏") },
            )
        }
    }
}

@Composable
private fun Library(
    store: SpaceStore,
    modifier: Modifier,
    gridState: LazyGridState,
    columns: Int,
    onOpen: (MediaCard) -> Unit,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SearchField(
                value = store.query,
                onValueChange = { store.query = it },
                onSearch = { store.search() },
                modifier = Modifier.weight(1f),
                placeholder = { Label("搜索${store.mode.fallbackLabel}", color = Muted, size = 20) },
            )
            ToolButton(R.drawable.space_ic_search, "搜索", enabled = store.query.isNotBlank(), onClick = store::search)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Label(
                when (store.page) {
                    LibraryPage.FEED -> "发现"
                    LibraryPage.SEARCH -> "搜索结果"
                    LibraryPage.HISTORY -> "观看记录"
                },
                Modifier.weight(1f), size = 25,
            )
            if (store.page != LibraryPage.FEED) Action("发现", onClick = store::showFeed)
            ToolButton(R.drawable.space_ic_refresh, "刷新", onClick = store::refresh)
        }
        if (store.page == LibraryPage.FEED && store.channels.isNotEmpty()) {
            SegmentControl(
                Modifier.horizontalScroll(rememberScrollState())
                    .width(maxOf(396.dp, (store.channels.size * 120).dp)),
            ) {
                store.channels.forEach { channel ->
                    SegmentItem(
                        selected = store.channel == channel.id,
                        onClick = { store.selectChannel(channel.id) },
                        title = { Text(channel.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    )
                }
            }
        }
        when (val catalog = store.catalog) {
            Load.Loading -> Status("正在加载", busy = true, modifier = Modifier.weight(1f).fillMaxWidth())
            is Load.Failed -> Column(Modifier.weight(1f).fillMaxWidth()) {
                Status(catalog.message, modifier = Modifier.weight(1f).fillMaxWidth(), retry = store::refresh)
                Action("账号", onClick = { store.panel = SidePanel.ACCOUNT })
            }
            is Load.Ready -> {
                catalog.value.filters.forEach { filter ->
                    Picker(
                        label = "${filter.label}：${filter.options.firstOrNull { it.value == store.filters[filter.key] }?.label ?: "全部"}",
                        values = filter.options.map { it.value to it.label },
                        onSelect = { store.selectFilter(filter.key, it) },
                    )
                }
                if (catalog.value.cards.isEmpty()) {
                    Status(
                        catalog.value.notice.ifBlank { "暂无内容" },
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        retry = store::refresh,
                    )
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(columns),
                        state = gridState,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(20.dp),
                        verticalArrangement = Arrangement.spacedBy(20.dp),
                        contentPadding = PaddingValues(bottom = 12.dp),
                    ) {
                        if (catalog.value.notice.isNotBlank()) item(span = { GridItemSpan(maxLineSpan) }) {
                            Label(catalog.value.notice, color = Muted, size = 18)
                        }
                        items(catalog.value.cards, key = { "${it.source.id}:${it.id}" }) { card ->
                            MediaTile(
                                card = card, store = store,
                                selected = store.selected?.id == card.id && store.selected?.source == card.source,
                                onClick = { onOpen(card) },
                            )
                        }
                        if (catalog.value.hasMore) item(span = { GridItemSpan(maxLineSpan) }) {
                            Action(
                                if (store.loadingMore) "加载中" else "加载更多",
                                enabled = !store.loadingMore, onClick = store::loadMore,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MediaTile(card: MediaCard, store: SpaceStore, selected: Boolean, onClick: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { this.selected = selected },
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp))
                .then(if (selected) Modifier.border(2.dp, Accent, RoundedCornerShape(8.dp)) else Modifier),
        ) {
            CoverImage(card, store.client, Modifier.fillMaxSize())
            if (card.badge.isNotBlank() || card.durationSec > 0 || card.isLive) {
                Text(
                    if (card.isLive) "直播" else card.badge.ifBlank { formatTime(card.durationSec * 1000L) },
                    Modifier.align(Alignment.BottomEnd).padding(10.dp)
                        .background(Color(0xB3000000), RoundedCornerShape(4.dp))
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    color = Color.White, style = PicoTheme.typography.bodySmall, maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Text(
            card.title.ifBlank { card.id }, Modifier.fillMaxWidth().height(64.dp),
            style = PicoTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        Text(
            card.author.ifBlank { card.subtitle }, Modifier.fillMaxWidth(), color = Muted,
            style = PicoTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun FullscreenViewer(store: SpaceStore) {
    Box(Modifier.fillMaxSize().background(Color.Black).semantics { contentDescription = "视频画面" }) {
        SpatialVideoSurface(store.playback.player, store.playback.videoAspect, Modifier.fillMaxSize())
        Box(Modifier.align(Alignment.TopEnd).padding(20.dp).offset(z = 10.dp)) {
            ToolButton(
                R.drawable.space_ic_minimize, "退出窗口内全屏",
                onClick = store::toggleWindowFullscreen,
            )
        }
    }
}

@Composable
private fun Viewer(
    store: SpaceStore,
    modifier: Modifier,
    onClose: () -> Unit,
    onVideoSize: (DpSize) -> Unit = {},
    onDetails: () -> Unit = {},
) {
    val playback = store.playback
    val density = LocalDensity.current
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    LaunchedEffect(playback.player) {
        while (isActive) {
            position = playback.positionMs()
            duration = playback.durationMs()
            delay(250)
        }
    }
    if (store.selected == null && playback.session == null) {
        val preview = (store.catalog as? Load.Ready)?.value?.cards?.firstOrNull()
        if (preview == null) {
            Status("暂无待播放视频", modifier = modifier)
        } else {
            Column(modifier, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("待播放", style = PicoTheme.typography.headlineMedium)
                PosterPreview(preview, store, Modifier.weight(1f).fillMaxWidth())
                Text(
                    preview.title.ifBlank { preview.id }, style = PicoTheme.typography.titleLarge,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                Label(preview.author.ifBlank { preview.subtitle }, color = Muted)
                Button(onClick = { store.open(preview) }) {
                    Icon(painterResource(R.drawable.space_ic_play), null, Modifier.size(24.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("播放")
                }
            }
        }
        return
    }
    val external = store.playbackDestination == PlaybackDestination.PICO_WINDOW
    Column(modifier) {
        Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                playback.session?.title?.ifBlank { null } ?: store.selected?.title?.ifBlank { null } ?: "正在观看",
                Modifier.weight(1f), color = Foreground, style = PicoTheme.typography.headlineMedium,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            ToolButton(R.drawable.space_ic_x, "关闭视频", onClick = onClose)
        }
        Row(
            Modifier.fillMaxWidth().padding(bottom = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                playback.session?.author?.ifBlank { null } ?: store.selected?.author.orEmpty(),
                Modifier.weight(1f), color = Muted, style = PicoTheme.typography.bodyLarge,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Button(
                onClick = { store.playInPicoWindow() },
                enabled = playback.session != null && !store.resolving && !store.preparingPicoPlaylist,
            ) {
                Icon(painterResource(R.drawable.space_ic_external_link), null, Modifier.size(24.dp))
                Spacer(Modifier.width(8.dp))
                Text(if (store.preparingPicoPlaylist) "正在准备播放列表" else "在 PICO 视窗中播放")
            }
            ToolButton(
                R.drawable.space_ic_maximize, "窗口内全屏",
                enabled = playback.session != null && !store.resolving && !external,
                onClick = store::toggleWindowFullscreen,
            )
        }
        Box(
            Modifier.weight(1f).fillMaxWidth()
                .onSizeChanged { size ->
                    with(density) { onVideoSize(DpSize(size.width.toDp(), size.height.toDp())) }
                }
                .semantics { contentDescription = "视频画面" }
                .then(if (external) Modifier else Modifier.background(Color.Black)),
            contentAlignment = Alignment.Center,
        ) {
            if (external) {
                Column(
                    Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    store.selected?.let { PosterPreview(it, store, Modifier.weight(1f).fillMaxWidth()) }
                    Text("正在 PICO 系统播放器中播放", style = PicoTheme.typography.titleLarge)
                    Button(onClick = store::returnToEmbeddedPlayback) {
                        Icon(painterResource(R.drawable.space_ic_play), null, Modifier.size(24.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("在此继续播放")
                    }
                }
            } else if (playback.player != null) {
                SpatialVideoSurface(playback.player, playback.videoAspect, Modifier.fillMaxSize())
            }
            if (!external) {
                Box(Modifier.offset(z = 10.dp), contentAlignment = Alignment.Center) {
                    when {
                        store.resolving -> Status("正在打开视频", busy = true)
                        store.playError != null -> Status(store.playError.orEmpty(), retry = store::retryPlayback)
                        playback.error != null -> Status(playback.error.orEmpty(), retry = store::retryPlayback)
                        playback.buffering -> CircularProgressIndicator()
                    }
                }
            }
            if (!external && store.settings.subtitlesEnabled) {
                val lines = playback.cues?.linesAt(position, store.settings.subtitlesBilingual).orEmpty()
                if (lines.isNotEmpty()) {
                    Text(
                        lines.joinToString("\n"),
                        Modifier.align(Alignment.BottomCenter).padding(18.dp).offset(z = 10.dp)
                            .background(Color(0xB3000000)).padding(12.dp),
                        color = Color.White, fontSize = 24.sp, lineHeight = 31.sp, textAlign = TextAlign.Center,
                    )
                }
            }
        }
        if (!external) PlayerControls(store, position, duration)
        Row(
            Modifier.fillMaxWidth().padding(vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            SegmentControl(Modifier.width(216.dp)) {
                SegmentItem(
                    selected = store.panel != SidePanel.COMMENTS,
                    onClick = { store.panel = SidePanel.DETAILS; onDetails() },
                    title = { Text("详情") },
                )
                SegmentItem(
                    selected = store.panel == SidePanel.COMMENTS,
                    onClick = { store.showComments(); onDetails() },
                    title = { Text("评论") },
                )
            }
            Spacer(Modifier.weight(1f))
            val actions = playback.session?.actions
            if (actions?.canLike == true) {
                ToolButton(
                    R.drawable.space_ic_heart, if (actions.liked) "取消喜欢" else "喜欢",
                    enabled = !store.actionPending, active = actions.liked,
                    onClick = { store.interact(InteractAction.LIKE) },
                )
            }
            if (actions?.canCollect == true) {
                ToolButton(
                    R.drawable.space_ic_bookmark, if (actions.collected) "取消收藏" else "收藏",
                    enabled = !store.actionPending, active = actions.collected,
                    onClick = { store.interact(InteractAction.COLLECT) },
                )
            }
        }
    }
}

@Composable
private fun PosterPreview(card: MediaCard, store: SpaceStore, modifier: Modifier) {
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val ratio = if (card.isVertical) 9f / 16f else card.aspect.ratio
        val width = minOf(maxWidth, maxHeight * ratio)
        CoverImage(card, store.client, Modifier.size(width, width / ratio).clip(RoundedCornerShape(8.dp)))
    }
}

@Composable
private fun PlayerControls(store: SpaceStore, position: Long, duration: Long) {
    val playback = store.playback
    val enabled = playback.session != null && !store.resolving
    val sessionId = playback.session?.sessionId
    var seekFraction by remember(sessionId) { mutableStateOf<Float?>(null) }
    Column(Modifier.fillMaxWidth().padding(top = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Label(if (playback.session?.isLive == true) "直播" else formatTime(position), size = 18)
            key(sessionId) {
                Slider(
                    value = seekFraction ?: (position.toFloat() / duration.coerceAtLeast(1)).coerceIn(0f, 1f),
                    onValueChange = { seekFraction = it.coerceIn(0f, 1f) },
                    onValueChangeFinished = {
                        seekFraction?.let { fraction ->
                            if (playback.session?.sessionId == sessionId) {
                                playback.seekTo((fraction * playback.durationMs()).toLong())
                            }
                        }
                        seekFraction = null
                    },
                    valueRange = 0f..1f,
                    enabled = enabled && playback.session?.isLive == false && duration > 0,
                    modifier = Modifier.weight(1f).height(36.dp).semantics { contentDescription = "播放进度" },
                )
            }
            Label(formatTime(duration), size = 18)
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val narrow = maxWidth < 780.dp
            Column {
                Row(
                    Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = store::previous, enabled = enabled,
                        modifier = Modifier.semantics { contentDescription = "上一个视频" },
                    ) {
                        Icon(painterResource(R.drawable.space_ic_skip_back), null, Modifier.size(24.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("上一个", maxLines = 1)
                    }
                    ToolButton(
                        if (playback.isPlaying) R.drawable.space_ic_pause else R.drawable.space_ic_play,
                        if (playback.isPlaying) "暂停" else "播放", enabled,
                        active = true, onClick = playback::togglePlayPause,
                    )
                    Button(
                        onClick = store::next, enabled = enabled,
                        modifier = Modifier.semantics { contentDescription = "下一个视频" },
                    ) {
                        Icon(painterResource(R.drawable.space_ic_skip_forward), null, Modifier.size(24.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("下一个", maxLines = 1)
                    }
                    Spacer(Modifier.weight(1f))
                    if (!narrow) PlaybackOptions(store, enabled)
                }
                if (narrow) Row(
                    Modifier.fillMaxWidth().padding(top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Spacer(Modifier.weight(1f))
                    PlaybackOptions(store, enabled)
                }
            }
        }
    }
}

@Composable
private fun PlaybackOptions(store: SpaceStore, enabled: Boolean) {
    val playback = store.playback
    Picker(
        "${playback.speed}x",
        listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f).map { it.toString() to "${it}x" },
        enabled = enabled, onSelect = { playback.setPlaybackSpeed(it.toFloat()) },
    )
    var volume by remember(playback.player) { mutableFloatStateOf(playback.player?.volume ?: 1f) }
    Icon(painterResource(R.drawable.space_ic_volume_2), "音量", Modifier.size(26.dp), tint = Muted)
    Slider(
        value = volume, onValueChange = { volume = it; playback.player?.volume = it },
        valueRange = 0f..1f, enabled = enabled,
        modifier = Modifier.width(120.dp).height(36.dp).semantics { contentDescription = "音量" },
    )
}

@Composable
internal fun Label(text: String, modifier: Modifier = Modifier, color: Color = Foreground, size: Int = 16) {
    val typography = PicoTheme.typography
    val style = when {
        size >= 24 -> typography.headlineLarge
        size >= 20 -> typography.titleLarge
        size >= 18 -> typography.bodyLargeMultiline
        size >= 16 -> typography.bodyMediumMultiline
        else -> typography.bodySmall
    }
    Text(text, modifier, color = color, style = style, letterSpacing = 0.sp)
}

@Composable
internal fun Action(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Button(onClick = onClick, enabled = enabled) { Text(label, maxLines = 1) }
}

@Composable
internal fun Choice(label: String, selected: Boolean, onClick: () -> Unit) {
    ToggleButton(
        checked = selected, onCheckedChange = { onClick() },
    ) { Text(label, maxLines = 1) }
}

@Composable
internal fun Picker(label: String, values: List<Pair<String, String>>, enabled: Boolean = true, onSelect: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        Action(label, enabled && values.isNotEmpty()) { expanded = true }
        if (expanded) Menu(onDismissRequest = { expanded = false }) {
            values.forEach { (id, text) ->
                MenuItem(
                    title = { Text(text) },
                    onClick = { expanded = false; onSelect(id) },
                )
            }
        }
    }
}

@Composable
private fun ToolButton(
    @DrawableRes icon: Int,
    label: String,
    enabled: Boolean = true,
    active: Boolean = false,
    onClick: () -> Unit,
) {
    val interactions = remember { MutableInteractionSource() }
    val hovered by interactions.collectIsHoveredAsState()
    var pointerInside by remember { mutableStateOf(false) }
    CoachmarkBox(
        showCoachmark = enabled && hovered && pointerInside,
        direction = CoachmarkDirection.Above,
        coachmark = {
            SimpleCoachmark(text = {
                ToolButtonTooltipWindow()
                Text(label)
            })
        },
    ) {
        IconButton(
            onClick = onClick, enabled = enabled,
            modifier = Modifier.size(56.dp)
                .pointerInput(Unit) {
                    try {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                // Controller drags can leave the shared hover interaction active after Exit.
                                pointerInside = event.type != PointerEventType.Exit &&
                                    event.changes.any { change ->
                                        val position = change.position
                                        position.x >= 0f && position.x < size.width &&
                                            position.y >= 0f && position.y < size.height
                                    }
                            }
                        }
                    } finally {
                        pointerInside = false
                    }
                }
                .semantics { contentDescription = label },
            interactionSource = interactions,
            colors = if (active) IconButtonDefaults.iconButtonColors(containerColor = Accent)
                else IconButtonDefaults.iconButtonColors(),
        ) {
            Icon(painterResource(icon), label, Modifier.size(28.dp))
        }
    }
}

@Composable
private fun ToolButtonTooltipWindow() {
    val window = (LocalView.current.parent as? DialogWindowProvider)?.window
    DisposableEffect(window) {
        val originalCallback = window?.callback
        if (window != null && originalCallback != null) {
            val tooltipFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
            // Keep visual-only tooltips out of hit testing when the SDK reapplies window flags.
            val callback = object : Window.Callback by originalCallback {
                override fun onWindowAttributesChanged(attributes: WindowManager.LayoutParams) {
                    attributes.flags = attributes.flags or tooltipFlags
                    originalCallback.onWindowAttributesChanged(attributes)
                }
            }
            window.callback = callback
            window.addFlags(tooltipFlags)
            onDispose {
                if (window.callback === callback) window.callback = originalCallback
            }
        } else {
            onDispose {}
        }
    }
}

@Composable
internal fun Status(
    text: String,
    busy: Boolean = false,
    modifier: Modifier = Modifier,
    retry: (() -> Unit)? = null,
) {
    Column(
        modifier.padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(18.dp, Alignment.CenterVertically),
    ) {
        if (busy) CircularProgressIndicator()
        Text(
            text, color = Muted, style = PicoTheme.typography.bodyLargeMultiline,
            textAlign = TextAlign.Center, maxLines = 6, overflow = TextOverflow.Ellipsis,
        )
        if (retry != null) Action("重试", onClick = retry)
    }
}

private fun formatTime(milliseconds: Long): String {
    val seconds = milliseconds.coerceAtLeast(0) / 1000
    return if (seconds >= 3600) "%d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60)
    else "%02d:%02d".format(seconds / 60, seconds % 60)
}
