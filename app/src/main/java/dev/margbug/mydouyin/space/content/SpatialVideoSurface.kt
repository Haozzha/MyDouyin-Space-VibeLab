package dev.margbug.mydouyin.space.content

import android.util.Log
import android.view.Surface
import androidx.annotation.OptIn
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.SortAsUIElementComponent
import com.pico.spatial.core.ecs.VideoComponent
import com.pico.spatial.core.ecs.resource.BlendingMode
import com.pico.spatial.core.ecs.resource.MaterialCullingMode
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.SurfaceRenderTexture
import com.pico.spatial.core.ecs.resource.VideoMaterial
import com.pico.spatial.core.ecs.video.VideoDimensionMode
import com.pico.spatial.core.math.Color4
import com.pico.spatial.ui.foundation.content.SpatialView
import com.pico.spatial.ui.foundation.layout.DepthAlignment
import com.pico.spatial.ui.foundation.layout.alignDepth
import com.pico.spatial.ui.foundation.layout.offset
import com.pico.spatial.ui.foundation.layout.requiredDepth
import com.pico.spatial.ui.platform.LengthUnit
import com.pico.spatial.ui.platform.LocalPhysicalLengthConverter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@OptIn(UnstableApi::class)
@Composable
fun SpatialVideoSurface(
    player: ExoPlayer?,
    aspectRatio: Float,
    modifier: Modifier = Modifier,
) {
    val ratio = aspectRatio.takeIf { it.isFinite() && it > 0f } ?: (9f / 16f)
    val converter = LocalPhysicalLengthConverter.current

    BoxWithConstraints(
        modifier = modifier.alignDepth(DepthAlignment.DepthBack),
        contentAlignment = Alignment.Center,
    ) {
        val availableWidth = maxWidth.takeIf { it.value.isFinite() } ?: 600.dp
        val availableHeight =
            maxHeight.takeIf { it.value.isFinite() } ?: (availableWidth / ratio)
        val videoWidth = minOf(availableWidth, availableHeight * ratio)
        val videoHeight = videoWidth / ratio

        if (player != null && videoWidth > 0.dp && videoHeight > 0.dp) {
            val widthMeters = converter.dpToLength(videoWidth, LengthUnit.Meters)
            val heightMeters = converter.dpToLength(videoHeight, LengthUnit.Meters)

            key(player, widthMeters, heightMeters, ratio) {
                val binding = remember { SpatialVideoBinding(player) }
                DisposableEffect(binding) {
                    onDispose { binding.close() }
                }

                SpatialView(
                    modifier = Modifier.size(videoWidth, videoHeight).requiredDepth(0.dp).offset(z = 1.dp),
                    initial = { content, _ ->
                        withContext(Dispatchers.Main.immediate) {
                            binding.create(widthMeters, heightMeters, ratio)?.let {
                                content.addEntity(it)
                            }
                        }
                    },
                )
            }
        }
    }
}

@OptIn(UnstableApi::class)
private class SpatialVideoBinding(private val player: ExoPlayer) {
    private var entity: Entity? = null
    private var mesh: MeshResource? = null
    private var material: VideoMaterial? = null
    private var texture: SurfaceRenderTexture? = null
    private var surface: Surface? = null
    private var closed = false

    fun create(width: Float, height: Float, ratio: Float): Entity? {
        if (closed) return null
        entity?.let { return it }

        try {
            val textureWidth = if (ratio >= 1f) 1920 else (1920f * ratio).roundToInt()
            val textureHeight = if (ratio >= 1f) (1920f / ratio).roundToInt() else 1920
            val videoTexture =
                SurfaceRenderTexture(
                    width = textureWidth.coerceAtLeast(1),
                    height = textureHeight.coerceAtLeast(1),
                ).also {
                    texture = it
                    it.toGlobal()
                }
            val videoMaterial =
                VideoMaterial(
                    BlendingMode.OPAQUE,
                    VideoDimensionMode.MONO,
                    MaterialCullingMode.BACK,
                    Color4.BLACK,
                ).also {
                    material = it
                    it.toGlobal()
                    it.bindSurfaceRenderTexture(videoTexture)
                }
            val videoMesh = MeshResource.createVideoPanel(width, height, 0f).also {
                mesh = it
                it.toGlobal()
            }
            val videoEntity = Entity().also {
                entity = it
                it.components.set(VideoComponent(videoMesh, videoMaterial))
                it.components.set(SortAsUIElementComponent(distanceBias = 0f))
            }
            surface = checkNotNull(videoTexture.acquireSurface()) {
                "PICO could not create a video rendering surface"
            }
            player.setVideoSurface(surface)
            return videoEntity
        } catch (error: Exception) {
            close()
            throw error
        }
    }

    fun close() {
        if (closed) return
        closed = true

        // The matching-surface overload cannot detach a newer binding on the same player.
        surface?.let { target ->
            releaseResource("player surface") {
                if (!player.isReleased) {
                    player.clearVideoSurface(target)
                }
            }
        }
        surface = null
        entity?.let { target -> releaseResource("video entity") { target.destroy() } }
        entity = null
        material?.let { target ->
            releaseResource("video material") {
                try {
                    target.unbindSurfaceRenderTexture()
                } finally {
                    target.close()
                }
            }
        }
        material = null
        mesh?.let { target -> releaseResource("video mesh") { target.close() } }
        mesh = null
        // SurfaceRenderTexture owns and releases the acquired Android Surface.
        texture?.let { target -> releaseResource("video texture") { target.close() } }
        texture = null
    }

    private inline fun releaseResource(name: String, release: () -> Unit) {
        try {
            release()
        } catch (error: Exception) {
            Log.w("SpatialVideoSurface", "Unable to release $name", error)
        }
    }
}
