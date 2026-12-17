package dev.margbug.mydouyin.space

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.margbug.mydouyin.space.content.WindowLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WindowLayoutTest {
    @Test
    fun galleryUsesFourColumnsInLandscapeAndTwoInPortrait() {
        assertEquals(4, WindowLayout.galleryColumns(WindowLayout.landscape))
        assertEquals(4, WindowLayout.galleryColumns(DpSize(800.dp, 720.dp)))
        assertEquals(2, WindowLayout.galleryColumns(WindowLayout.portrait))
        assertEquals(2, WindowLayout.galleryColumns(DpSize(1000.dp, 1000.dp)))
    }

    @Test
    fun fullscreenFillsTheWindowForPortraitLandscapeAndCinemaRatios() {
        for ((ratio, expected) in listOf(
            16f / 9f to DpSize(1600.dp, 900.dp),
            9f / 16f to DpSize(760.dp, 1351.dp),
            3f / 4f to DpSize(900.dp, 1200.dp),
            1f to DpSize(1000.dp, 1000.dp),
            2.4f to DpSize(1728.dp, 720.dp),
        )) {
            val actual = checkNotNull(WindowLayout.fitVideo(ratio, DpSize.Zero))
            assertEquals(expected, actual)
            assertEquals(ratio, actual.width / actual.height, 0.002f)
        }
    }

    @Test
    fun videoWindowReservesMeasuredControlsWithoutChangingThePictureRatio() {
        val chrome = DpSize(48.dp, 424.dp)
        for ((ratio, expected, withTallerControls) in listOf(
            Triple(16f / 9f, DpSize(1600.dp, 1297.dp), DpSize(1600.dp, 1353.dp)),
            Triple(9f / 16f, DpSize(822.dp, 1800.dp), DpSize(791.dp, 1800.dp)),
            Triple(1f, DpSize(1424.dp, 1800.dp), DpSize(1368.dp, 1800.dp)),
        )) {
            val actual = checkNotNull(WindowLayout.fitVideo(ratio, chrome))
            assertEquals(expected, actual)
            assertEquals(ratio, (actual.width - chrome.width) / (actual.height - chrome.height), 0.002f)
            val tallerControls = checkNotNull(WindowLayout.fitVideo(ratio, chrome.copy(height = 480.dp)))
            assertEquals(withTallerControls, tallerControls)
            assertEquals(ratio, (tallerControls.width - chrome.width) / (tallerControls.height - 480.dp), 0.002f)
        }
    }

    @Test
    fun reportedSystemLimitRefitsBothDimensionsWithoutWaitingForTheUnreachableSize() {
        val requested = DpSize(900.dp, 1939.dp)
        val actual = DpSize(900.dp, 1800.dp)
        val maximum = WindowLayout.maximumAfterResize(requested, actual, DpSize(1920.dp, 2160.dp))
        assertEquals(DpSize(1920.dp, 1800.dp), maximum)
        assertEquals(DpSize(822.dp, 1800.dp), WindowLayout.fitVideo(9f / 16f, DpSize(48.dp, 424.dp), maximum))
        assertEquals(maximum, WindowLayout.maximumAfterResize(actual, actual, maximum))
        assertEquals(maximum, WindowLayout.maximumAfterResize(DpSize(760.dp, 720.dp), actual, maximum))
    }

    @Test
    fun extremeOrMissingMetadataCannotRequestAnInvalidWindow() {
        val chrome = DpSize(48.dp, 424.dp)
        assertNull(WindowLayout.fitVideo(Float.NaN, chrome))
        assertNull(WindowLayout.fitVideo(Float.POSITIVE_INFINITY, chrome))
        assertNull(WindowLayout.fitVideo(0f, chrome))
        assertNull(WindowLayout.fitVideo(1f, DpSize(48.dp, 1800.dp)))
        for (ratio in listOf(0.1f, 10f)) {
            val actual = checkNotNull(WindowLayout.fitVideo(ratio, chrome))
            assertTrue(actual.width in WindowLayout.minimum.width..WindowLayout.maximum.width)
            assertTrue(actual.height in WindowLayout.minimum.height..WindowLayout.maximum.height)
        }
    }
}
