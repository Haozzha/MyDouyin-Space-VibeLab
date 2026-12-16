package dev.margbug.mydouyin.space.content

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.design.PicoTheme
import dev.margbug.mydouyin.tv.core.CoreClient
import dev.margbug.mydouyin.tv.core.MediaCard
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response

private object CoverCache : LruCache<String, Bitmap>(16 * 1024 * 1024) {
    val downloads = Semaphore(4)
    override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
}

@Composable
fun CoverImage(card: MediaCard, client: CoreClient?, modifier: Modifier = Modifier) {
    val image by produceState<Bitmap?>(null, card.cover, card.source, client) {
        value = null
        if (card.cover.isBlank() || client == null) return@produceState
        val url = client.imageUrl(card.cover, card.source)
        value = CoverCache.get(url)
        if (value == null) {
            try {
                value = CoverCache.downloads.withPermit {
                    val bytes = client.imageBytes(url)
                    withContext(Dispatchers.Default) {
                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                        val options = BitmapFactory.Options().apply { inSampleSize = 1 }
                        while (bounds.outWidth / options.inSampleSize > 720 || bounds.outHeight / options.inSampleSize > 720) {
                            options.inSampleSize *= 2
                        }
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.also { CoverCache.put(url, it) }
                    }
                }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
            }
        }
    }
    Box(modifier.background(PicoTheme.colorScheme.fillSecondary), contentAlignment = Alignment.Center) {
        val bitmap = image
        if (bitmap != null) {
            Image(bitmap.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else {
            Text(
                card.source.fallbackLabel, color = PicoTheme.colorScheme.labelSecondary,
                style = PicoTheme.typography.bodyMedium,
            )
        }
    }
}

private suspend fun CoreClient.imageBytes(url: String): ByteArray = suspendCancellableCoroutine { continuation ->
    val call = http.newCall(Request.Builder().url(url).build())
    continuation.invokeOnCancellation { call.cancel() }
    call.enqueue(object : Callback {
        override fun onFailure(call: Call, error: IOException) {
            if (continuation.isActive) continuation.resumeWithException(error)
        }
        override fun onResponse(call: Call, response: Response) {
            try {
                response.use {
                    if (!it.isSuccessful) throw IOException("Image HTTP ${it.code}")
                    val source = it.body?.source() ?: throw IOException("Image is empty")
                    if (source.request(8L * 1024 * 1024 + 1)) throw IOException("Image exceeds size limit")
                    val bytes = source.readByteArray()
                    if (continuation.isActive) continuation.resume(bytes)
                }
            } catch (error: Exception) {
                if (continuation.isActive) continuation.resumeWithException(error)
            }
        }
    })
}

@Composable
fun QrCode(value: String, size: Dp = 260.dp) {
    val image by produceState<Bitmap?>(null, value) {
        this.value = withContext(Dispatchers.Default) {
            runCatching {
                if (value.startsWith("data:image")) {
                    val bytes = Base64.decode(value.substringAfter(','), Base64.DEFAULT)
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                } else {
                    val matrix = QRCodeWriter().encode(
                        value, BarcodeFormat.QR_CODE, 512, 512,
                        mapOf(
                            EncodeHintType.MARGIN to 4,
                            EncodeHintType.CHARACTER_SET to "UTF-8",
                            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
                        ),
                    )
                    val pixels = IntArray(matrix.width * matrix.height) { index ->
                        if (matrix[index % matrix.width, index / matrix.width]) 0xFF000000.toInt()
                        else 0xFFFFFFFF.toInt()
                    }
                    Bitmap.createBitmap(pixels, matrix.width, matrix.height, Bitmap.Config.ARGB_8888)
                }
            }.getOrNull()
        }
    }
    Box(Modifier.size(size).background(Color.White).padding(6.dp), contentAlignment = Alignment.Center) {
        image?.let {
            Image(it.asImageBitmap(), "登录二维码", Modifier.fillMaxSize(), filterQuality = FilterQuality.None)
        }
    }
}
