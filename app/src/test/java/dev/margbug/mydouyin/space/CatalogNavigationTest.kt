package dev.margbug.mydouyin.space

import dev.margbug.mydouyin.tv.core.FeedPage
import dev.margbug.mydouyin.tv.core.MediaCard
import dev.margbug.mydouyin.tv.core.Mode
import dev.margbug.mydouyin.tv.core.Shelf
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogNavigationTest {
    @Test
    fun navigationDistinguishesPlatformsAndDoesNotWrapAtTheBoundary() {
        val douyin = MediaCard(Mode.DOUYIN, "same-id")
        val bili = MediaCard(Mode.BILI, "same-id")
        val next = MediaCard(Mode.BILI, "next")
        val queue = listOf(douyin, bili, next)
        assertEquals(next, adjacentVideo(queue, bili, 1))
        assertEquals(douyin, adjacentVideo(queue, bili, -1))
        assertNull(adjacentVideo(queue, douyin, -1))
        assertNull(adjacentVideo(queue, next, 1))
        assertNull(adjacentVideo(queue, MediaCard(Mode.TIKTOK, "same-id"), 1))
    }

    @Test
    fun navigationSkipsUpcomingShowsInBothDirections() {
        val first = MediaCard(Mode.HONGGUO, "first")
        val future = MediaCard(Mode.HONGGUO, "future", extra = JsonObject(mapOf("reservationOnly" to JsonPrimitive(true))))
        val last = MediaCard(Mode.HONGGUO, "last")
        val queue = listOf(first, future, last)
        assertEquals(last, adjacentVideo(queue, first, 1))
        assertEquals(first, adjacentVideo(queue, last, -1))
        assertNull(adjacentVideo(listOf(first, future), first, 1))
    }

    @Test
    fun mixedFeedKeepsPlatformIdentityAndPagingWhenDeduplicatingHeroAndShelves() {
        val hero = MediaCard(Mode.DOUYIN, "same-id")
        val other = MediaCard(Mode.BILI, "same-id")
        val tail = MediaCard(Mode.DOUYIN, "tail")
        val catalog = FeedPage(
            hero = hero,
            items = listOf(hero, other),
            shelves = listOf(Shelf("shelf", "Recommended", items = listOf(other, tail))),
            nextCursor = "page-2",
            hasMore = true,
        ).asCatalog()
        assertEquals(listOf(hero, other, tail), catalog.cards)
        assertEquals("page-2", catalog.cursor)
        assertTrue(catalog.hasMore)
    }

    @Test
    fun picoQueueKeepsVisibleOrderAndTheCurrentVideoAcrossMenuChanges() {
        val first = MediaCard(Mode.DOUYIN, "first")
        val current = MediaCard(Mode.BILI, "current")
        val upcoming = MediaCard(
            Mode.HONGGUO, "upcoming",
            extra = JsonObject(mapOf("reservationOnly" to JsonPrimitive(true))),
        )
        assertEquals(listOf(first, current), picoQueueCards(current, listOf(first, upcoming, current, first)))
        assertEquals(listOf(current, first), picoQueueCards(current, listOf(first, upcoming)))
        assertEquals(listOf(current), picoQueueCards(current, emptyList()))
    }
}
