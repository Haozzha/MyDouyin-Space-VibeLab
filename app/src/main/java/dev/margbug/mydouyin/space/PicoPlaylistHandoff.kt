package dev.margbug.mydouyin.space

import android.content.ClipData
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.util.AtomicFile
import java.io.File
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class PicoPlaylistItem(
    val id: String,
    val title: String,
    val streamUrl: String,
    val durationMs: Long = 0,
    val width: Int = 0,
    val height: Int = 0,
)

object PicoPlaylistHandoff {
    const val PLAYER_PACKAGE = "com.picoxr.videoplayer"
    private const val DIRECTORY = "pico-playlists"
    private const val RETAINED_SNAPSHOTS = 8
    private val tokenPattern = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")

    fun createIntent(context: Context, items: List<PicoPlaylistItem>, currentIndex: Int): Intent {
        require(currentIndex in items.indices) { "The selected video must be in the playlist" }
        require(items.all { it.id.isNotBlank() && it.streamUrl.isNotBlank() })
        val directory = File(context.filesDir, DIRECTORY).apply { mkdirs() }
        val token = UUID.randomUUID().toString()
        val uri = playlistUri(context, token)
        val snapshot = AtomicFile(File(directory, "$token.json"))
        val output = snapshot.startWrite()
        try {
            output.write(Json.encodeToString(items.toList()).toByteArray(Charsets.UTF_8))
            snapshot.finishWrite(output)
        } catch (error: Exception) {
            snapshot.failWrite(output)
            throw error
        }
        context.grantUriPermission(PLAYER_PACKAGE, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        pruneSnapshots(context, directory, token)
        return Intent(Intent.ACTION_VIEW)
            .setDataAndType(Uri.parse(items[currentIndex].streamUrl), "video/*")
            .setPackage(PLAYER_PACKAGE)
            .putExtra("files_list_uri", uri.toString())
            .apply { clipData = ClipData.newRawUri("Video playlist", uri) }
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    internal fun read(context: Context, uri: Uri): List<PicoPlaylistItem> {
        require(uri.authority == "${context.packageName}.pico.playlist")
        val segments = uri.pathSegments
        require(segments.size == 2 && segments[0] == "queue" && tokenPattern.matches(segments[1]))
        val snapshot = AtomicFile(File(File(context.filesDir, DIRECTORY), "${segments[1]}.json"))
        return snapshot.openRead().bufferedReader().use { Json.decodeFromString(it.readText()) }
    }

    private fun playlistUri(context: Context, token: String): Uri =
        Uri.Builder()
            .scheme("content")
            .authority("${context.packageName}.pico.playlist")
            .appendPath("queue")
            .appendPath(token)
            .build()

    private fun pruneSnapshots(context: Context, directory: File, currentToken: String) {
        directory.listFiles()
            ?.filter { it.extension == "json" && tokenPattern.matches(it.nameWithoutExtension) }
            ?.sortedByDescending { it.lastModified() }
            ?.filter { it.nameWithoutExtension != currentToken }
            ?.drop(RETAINED_SNAPSHOTS - 1)
            ?.forEach { file ->
                context.revokeUriPermission(
                    PLAYER_PACKAGE,
                    playlistUri(context, file.nameWithoutExtension),
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
                AtomicFile(file).delete()
            }
    }
}

class PicoPlaylistProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun getType(uri: Uri): String = "vnd.android.cursor.dir/video"

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        require(selection == null || selection == "mime_type LIKE ?")
        require(
            selection == null && selectionArgs.isNullOrEmpty() ||
                selection == "mime_type LIKE ?" && selectionArgs?.toList() == listOf("video/*"),
        )
        require(sortOrder.isNullOrBlank())
        val columns = projection?.toList() ?: COLUMNS
        require(columns.all { it in COLUMNS })
        val items = PicoPlaylistHandoff.read(requireNotNull(context), uri)
        return MatrixCursor(columns.toTypedArray(), items.size).apply {
            items.forEachIndexed { index, item ->
                val row = mapOf(
                    "_id" to index,
                    "identification" to item.id,
                    "name" to item.title,
                    "path" to item.streamUrl,
                    "mime_type" to "video/*",
                    "duration" to item.durationMs.coerceAtLeast(0),
                    "width" to item.width.coerceAtLeast(0),
                    "height" to item.height.coerceAtLeast(0),
                    "orientation" to 0,
                    "type" to 0,
                    "hasRecognized" to 1,
                )
                addRow(columns.map(row::get))
            }
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri =
        throw UnsupportedOperationException("Playlists are read-only")

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = throw UnsupportedOperationException("Playlists are read-only")

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException("Playlists are read-only")

    private companion object {
        val COLUMNS = listOf(
            "_id", "identification", "name", "path", "mime_type", "duration",
            "width", "height", "orientation", "type", "hasRecognized",
        )
    }
}
