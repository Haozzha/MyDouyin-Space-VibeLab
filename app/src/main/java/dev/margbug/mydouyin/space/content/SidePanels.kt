package dev.margbug.mydouyin.space.content

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.design.Switch
import com.pico.spatial.ui.design.TextField
import dev.margbug.mydouyin.space.Load
import dev.margbug.mydouyin.space.SidePanel
import dev.margbug.mydouyin.space.SpaceStore
import dev.margbug.mydouyin.tv.core.Mode

@Composable
fun SidePanelContent(store: SpaceStore, modifier: Modifier = Modifier, panel: SidePanel = store.panel) {
    key(panel) {
        Column(
            modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when (panel) {
                SidePanel.DETAILS -> DetailsPanel(store)
                SidePanel.COMMENTS -> CommentsPanel(store)
                SidePanel.ACCOUNT -> AccountPanel(store)
                SidePanel.SETTINGS -> SettingsPanel(store)
                SidePanel.PHONE -> PhonePanel(store)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DetailsPanel(store: SpaceStore) {
    val session = store.playback.session
    val selected = store.selected
    if (session == null && selected == null) {
        Label("尚未选择视频", color = Muted)
        return
    }
    val title = session?.title?.ifBlank { selected?.title.orEmpty() } ?: selected?.title.orEmpty()
    if (title.isNotBlank()) Label(title, size = 20)
    val author = session?.author?.ifBlank { selected?.author.orEmpty() } ?: selected?.author.orEmpty()
    if (author.isNotBlank()) Label(author, color = Muted, size = 16)
    when (val detail = store.detail) {
        Load.Loading -> Label("正在加载详情", color = Muted)
        is Load.Failed -> Label(detail.message, color = Muted, size = 16)
        is Load.Ready -> {
            if (detail.value.description.isNotBlank() && detail.value.description != title) {
                Label(detail.value.description, size = 16)
            }
            val metadata = listOf(detail.value.year, detail.value.area) + detail.value.tags
            if (metadata.any { it.isNotBlank() }) {
                Label(metadata.filter { it.isNotBlank() }.joinToString(" / "), color = Muted, size = 16)
            }
        }
        null -> Unit
    }
    if (store.resolving) Label("正在加载视频", color = Accent, size = 16)
    session ?: return
    if (session.qualities.isNotEmpty()) {
        Label("画质", color = Muted, size = 16)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            session.qualities.forEach { quality ->
                Choice(quality.label, quality.active) {
                    if (!store.resolving && !quality.active) store.selectQuality(quality.id)
                }
            }
        }
    }
    if (session.routes.size > 1) {
        Label("线路", color = Muted, size = 16)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            session.routes.forEach { route ->
                Choice(route.name, route.active) {
                    if (!store.resolving && !route.active) store.selectRoute(route.id)
                }
            }
        }
    }
    if (session.episodes.isNotEmpty()) {
        Label("选集", color = Muted, size = 16)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            session.episodes.forEach { episode ->
                Choice(episode.title.ifBlank { "第 ${episode.index + 1} 集" }, episode.index == session.currentEpisodeIndex) {
                    if (!store.resolving) store.selectEpisode(episode.index, episode.id)
                }
            }
        }
    }
    if (session.subtitles.isNotEmpty()) {
        Label("字幕", color = Muted, size = 16)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Choice("关闭", store.playback.subtitleId == null) { store.playback.selectSubtitle(null) }
            session.subtitles.forEach { track ->
                Choice(track.label, store.playback.subtitleId == track.id) { store.playback.selectSubtitle(track) }
            }
        }
    }
}

@Composable
private fun CommentsPanel(store: SpaceStore) {
    val selected = store.selected
    if (selected == null) {
        Label("尚未选择视频", color = Muted)
        return
    }
    LaunchedEffect(selected.source, selected.id) {
        if (store.comments == null) store.loadComments()
    }
    when (val comments = store.comments) {
        null, Load.Loading -> Label("正在加载评论", color = Muted)
        is Load.Failed -> {
            Label(comments.message, color = Muted, size = 16)
            Action("重试") { store.loadComments() }
        }
        is Load.Ready -> {
            if (comments.value.items.isEmpty()) Label("暂无评论", color = Muted)
            comments.value.items.forEach { comment ->
                Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Label(comment.author.ifBlank { "用户" }, color = Foreground, size = 16)
                    Label(comment.text, size = 18)
                    val metadata = buildList {
                        if (comment.timeText.isNotBlank()) add(comment.timeText)
                        if (comment.likeCount > 0) add("${comment.likeCount} 人赞过")
                        if (comment.replyCount > 0) add("${comment.replyCount} 条回复")
                    }
                    if (metadata.isNotEmpty()) Label(metadata.joinToString(" / "), color = Muted, size = 14)
                }
            }
            if (comments.value.hasMore) {
                Action(if (store.loadingComments) "正在加载" else "更多评论", enabled = !store.loadingComments) {
                    store.loadComments(append = true)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AccountPanel(store: SpaceStore) {
    var accountMode by remember { mutableStateOf(store.login?.mode ?: store.mode) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Mode.entries.forEach { mode ->
            Choice(mode.fallbackLabel, accountMode == mode) {
                if (accountMode != mode) store.cancelLogin()
                accountMode = mode
            }
        }
    }
    val status = store.auth.modes[accountMode.id]
    val login = store.login?.takeIf { it.mode == accountMode }
    when {
        status?.signedIn == true -> {
            Label(status.account.ifBlank { "${accountMode.fallbackLabel}已登录" })
            Action("退出登录") { store.logout(accountMode) }
        }
        accountMode == Mode.TVBOX -> Label("此平台无需登录", color = Muted)
        accountMode == Mode.TIKTOK -> {
            Label("此平台需通过手机助手登录", color = Muted)
            Action("手机助手") { store.panel = SidePanel.PHONE }
        }
        login == null -> {
            Label("${accountMode.fallbackLabel}未登录", color = Muted)
            Action("扫码登录", enabled = store.client != null) { store.startLogin(accountMode) }
        }
        else -> {
            when (val code = login.code) {
                Load.Loading -> Label("正在获取二维码", color = Muted)
                is Load.Failed -> Label(code.message, color = Muted, size = 16)
                is Load.Ready -> {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                        val value = code.value.qrUrl.ifBlank { code.value.verificationUrl }
                        if (value.isNotBlank() && !login.expired) QrCode(value, 240.dp)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (code.value.userCode.isNotBlank()) Label(code.value.userCode, size = 24)
                            if (code.value.hint.isNotBlank()) Label(code.value.hint, size = 16)
                            if (login.message.isNotBlank()) Label(login.message, color = Muted, size = 16)
                            if (value.isBlank() && !login.expired) Label("正在等待登录二维码", color = Muted, size = 16)
                        }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (login.expired) Action("重新获取") { store.startLogin(accountMode) }
                Action("取消") { store.cancelLogin() }
            }
        }
    }
}

@Composable
private fun SettingsPanel(store: SpaceStore) {
    var draft by remember(store.settings) { mutableStateOf(store.settings) }
    val enabled = !store.savingSettings
    SettingsToggle("自动播放下一条", draft.autoplayNext, enabled) { draft = draft.copy(autoplayNext = it) }
    SettingsToggle("跳过直播", draft.skipLive, enabled) { draft = draft.copy(skipLive = it) }
    SettingsToggle("字幕", draft.subtitlesEnabled, enabled) { draft = draft.copy(subtitlesEnabled = it) }
    SettingsToggle("双语字幕", draft.subtitlesBilingual, enabled) { draft = draft.copy(subtitlesBilingual = it) }
    Label("海外网络代理", color = Muted, size = 16)
    TextField(
        value = draft.proxyUrl,
        onValueChange = { draft = draft.copy(proxyUrl = it) },
        modifier = Modifier.fillMaxWidth(),
        placeholder = { Label("http:// 或 socks5://", color = Muted, size = 16) },
        enabled = enabled,
        singleLine = true,
    )
    Action(if (store.savingSettings) "正在保存" else "保存设置", enabled = enabled && draft != store.settings) {
        store.saveSettings(draft.copy(proxyUrl = draft.proxyUrl.trim()))
    }
}

@Composable
private fun SettingsToggle(label: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Label(label, Modifier.weight(1f), size = 18)
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

@Composable
private fun PhonePanel(store: SpaceStore) {
    val address = store.remoteWebUrl
    if (address.isBlank()) {
        Label("手机控制暂不可用", color = Muted)
        return
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        QrCode(address, 240.dp)
        Column(
            Modifier.weight(1f).widthIn(min = 120.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Label("手机控制", size = 20)
            Label(address, color = Muted, size = 16)
        }
    }
}
