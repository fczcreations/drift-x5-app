package ch.fczcreations.driftx5.util

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.LruCache
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL

/** Copie un fichier de la caméra vers la galerie du téléphone (Images/DriftX5 ou Films/DriftX5). */
object PhoneStorage {

    suspend fun download(
        context: Context,
        url: String,
        fileName: String,
        mimeType: String,
        onProgress: (Float) -> Unit,
    ): Uri? = withContext(Dispatchers.IO) {
        val isVideo = mimeType.startsWith("video")
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000
            readTimeout = 20000
        }
        try {
            val total = conn.contentLengthLong
            conn.inputStream.use { input ->
                val (out, uri, finish) = openOutput(context, fileName, mimeType, isVideo)
                out.use { o ->
                    val buf = ByteArray(1 shl 16)
                    var done = 0L
                    var lastReport = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        o.write(buf, 0, n)
                        done += n
                        if (total > 0 && done - lastReport > 256 * 1024) {
                            lastReport = done
                            onProgress(done.toFloat() / total)
                        }
                    }
                }
                finish()
                onProgress(1f)
                uri
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun openOutput(
        context: Context,
        fileName: String,
        mimeType: String,
        isVideo: Boolean,
    ): Triple<OutputStream, Uri?, () -> Unit> {
        if (Build.VERSION.SDK_INT >= 29) {
            val resolver = context.contentResolver
            val collection = if (isVideo) {
                MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            } else {
                MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            }
            val dir = (if (isVideo) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES) + "/DriftX5"
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, dir)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = resolver.insert(collection, values) ?: error("Impossible de créer le fichier")
            val out = resolver.openOutputStream(uri) ?: error("Impossible d'écrire le fichier")
            val finish: () -> Unit = {
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            }
            return Triple(out, uri, finish)
        } else {
            @Suppress("DEPRECATION")
            val base = Environment.getExternalStoragePublicDirectory(
                if (isVideo) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES
            )
            val dir = File(base, "DriftX5").apply { mkdirs() }
            val file = File(dir, fileName)
            val finish: () -> Unit = {
                MediaScannerConnection.scanFile(context, arrayOf(file.absolutePath), arrayOf(mimeType), null)
            }
            return Triple(FileOutputStream(file), Uri.fromFile(file), finish)
        }
    }
}

/** Miniatures des photos (et des .THM des vidéos), chargées à la demande et gardées en mémoire. */
object Thumbnails {
    private val cache = LruCache<String, Bitmap>(60)
    private val gate = Semaphore(3)

    fun cached(url: String): Bitmap? = cache.get(url)

    suspend fun load(url: String, maxSide: Int = 360): Bitmap? {
        cache.get(url)?.let { return it }
        return gate.withPermit {
            withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = fetch(url, maxBytes = 25 shl 20) ?: return@runCatching null
                    decodeSampled(bytes, maxSide)
                }.getOrNull()?.also { cache.put(url, it) }
            }
        }
    }

    suspend fun loadFull(url: String, maxSide: Int = 2560): Bitmap? = withContext(Dispatchers.IO) {
        runCatching {
            val bytes = fetch(url, maxBytes = 40 shl 20) ?: return@runCatching null
            decodeSampled(bytes, maxSide)
        }.getOrNull()
    }

    private fun fetch(url: String, maxBytes: Int): ByteArray? {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 6000
            readTimeout = 15000
        }
        return try {
            if (conn.responseCode !in 200..299) return null
            if (conn.contentLengthLong > maxBytes) return null
            conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }
    }

    private fun decodeSampled(bytes: ByteArray, maxSide: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= maxSide || bounds.outHeight / (sample * 2) >= maxSide) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }
}

object Qr {
    fun bitmap(text: String, size: Int = 640): Bitmap {
        val hints = mapOf(EncodeHintType.CHARACTER_SET to "UTF-8", EncodeHintType.MARGIN to 2)
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, hints)
        val pixels = IntArray(size * size) { i ->
            if (matrix.get(i % size, i / size)) android.graphics.Color.BLACK else android.graphics.Color.WHITE
        }
        return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
    }
}
