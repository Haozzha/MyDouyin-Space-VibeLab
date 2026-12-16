package dev.margbug.mydouyin.space

import android.content.ContentValues
import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PicoPlaylistProviderTest {
    @Test
    fun handoffPublishesAnImmutableOrderedMenuWithTheSelectedStream() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val items = mutableListOf(
            PicoPlaylistItem("one", "First", "http://127.0.0.1:18930/one", 61_000, 720, 1280),
            PicoPlaylistItem("two", "Second", "http://127.0.0.1:18930/two", 123_000, 1920, 1080),
        )
        val intent = PicoPlaylistHandoff.createIntent(context, items, 1)
        val uri = requireNotNull(intent.clipData).getItemAt(0).uri
        try {
            assertEquals(Intent.ACTION_VIEW, intent.action)
            assertEquals(PicoPlaylistHandoff.PLAYER_PACKAGE, intent.`package`)
            assertEquals(items[1].streamUrl, intent.dataString)
            assertEquals("video/*", intent.type)
            assertEquals(uri.toString(), intent.getStringExtra("files_list_uri"))
            assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
            assertFalse(intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0)
            items.clear()
            context.contentResolver.query(
                uri, null, "mime_type LIKE ?", arrayOf("video/*"), null,
            ).use { cursor ->
                assertNotNull(cursor)
                requireNotNull(cursor)
                assertEquals(2, cursor.count)
                assertTrue(cursor.moveToFirst())
                assertEquals("one", cursor.getString(cursor.getColumnIndexOrThrow("identification")))
                assertEquals("First", cursor.getString(cursor.getColumnIndexOrThrow("name")))
                assertEquals(61_000L, cursor.getLong(cursor.getColumnIndexOrThrow("duration")))
                assertEquals(720, cursor.getInt(cursor.getColumnIndexOrThrow("width")))
                assertEquals(1280, cursor.getInt(cursor.getColumnIndexOrThrow("height")))
                assertEquals(0, cursor.getInt(cursor.getColumnIndexOrThrow("orientation")))
                assertEquals(0, cursor.getInt(cursor.getColumnIndexOrThrow("type")))
                assertEquals(1, cursor.getInt(cursor.getColumnIndexOrThrow("hasRecognized")))
                assertTrue(cursor.moveToNext())
                assertEquals(intent.dataString, cursor.getString(cursor.getColumnIndexOrThrow("path")))
                assertFalse(cursor.moveToNext())
            }
            context.contentResolver.query(uri, arrayOf("name", "path"), null, null, null).use { cursor ->
                requireNotNull(cursor)
                assertEquals(listOf("name", "path"), cursor.columnNames.toList())
                assertEquals(2, cursor.count)
            }
            assertThrows(UnsupportedOperationException::class.java) {
                context.contentResolver.insert(uri, ContentValues())
            }
            assertThrows(UnsupportedOperationException::class.java) {
                context.contentResolver.delete(uri, null, null)
            }
        } finally {
            context.revokeUriPermission(
                PicoPlaylistHandoff.PLAYER_PACKAGE, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
            java.io.File(context.filesDir, "pico-playlists/${uri.lastPathSegment}.json").delete()
        }
    }
}
