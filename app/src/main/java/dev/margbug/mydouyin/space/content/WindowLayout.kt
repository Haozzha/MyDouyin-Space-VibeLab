package dev.margbug.mydouyin.space.content

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

internal object WindowLayout {
    val minimum = DpSize(760.dp, 720.dp)
    val maximum = DpSize(1920.dp, 1800.dp)
    val landscape = DpSize(1600.dp, 1000.dp)
    val portrait = DpSize(900.dp, 1200.dp)

    fun galleryColumns(window: DpSize): Int = if (window.width > window.height) 4 else 2

    fun fitVideo(aspectRatio: Float, chrome: DpSize, maxSize: DpSize = maximum): DpSize? {
        if (!aspectRatio.isFinite() || aspectRatio <= 0f ||
            chrome.width < 0.dp || chrome.height < 0.dp ||
            chrome.width >= maxSize.width || chrome.height >= maxSize.height ||
            maxSize.width < minimum.width || maxSize.height < minimum.height
        ) return null

        val preferred = if (aspectRatio >= 1f) landscape else portrait
        val preferredVideoWidth = if (chrome == DpSize.Zero) {
            minOf(preferred.width, preferred.height * aspectRatio)
        } else {
            preferred.width - chrome.width
        }
        val videoWidth = minOf(
            maxOf(
                preferredVideoWidth,
                minimum.width - chrome.width,
                (minimum.height - chrome.height) * aspectRatio,
            ),
            maxSize.width - chrome.width,
            (maxSize.height - chrome.height) * aspectRatio,
        )
        return DpSize(
            (videoWidth + chrome.width).value.roundToInt().dp.coerceIn(minimum.width, maxSize.width),
            (videoWidth / aspectRatio + chrome.height).value.roundToInt().dp.coerceIn(minimum.height, maxSize.height),
        )
    }

    fun maximumAfterResize(requested: DpSize, actual: DpSize, current: DpSize): DpSize = DpSize(
        if (requested.width > actual.width + 1.dp) minOf(current.width, actual.width) else current.width,
        if (requested.height > actual.height + 1.dp) minOf(current.height, actual.height) else current.height,
    )
}
