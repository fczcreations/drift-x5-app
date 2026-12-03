package ch.fczcreations.driftx5.util

import android.media.MediaCodec
import android.media.MediaFormat
import android.view.Surface
import java.io.BufferedInputStream
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.concurrent.thread

/**
 * Lecteur du flux « H.264 brut » que la caméra sert sur tcp://<ip>:8001
 * (mode par défaut sur le Wi-Fi de la caméra d'après la doc Drift, vidéo sans son).
 * Découpe le flux Annex-B en unités NAL et les décode avec le décodeur matériel du téléphone.
 */
class H264TcpPlayer(
    private val host: String,
    private val port: Int = 8001,
    /** Appelé dans le fil de lecture avant la connexion (démarrage du viseur sur le port 7878). */
    private val prepare: (() -> Unit)? = null,
    private val onState: (String?) -> Unit,
) {
    @Volatile
    private var running = false
    private var worker: Thread? = null
    @Volatile
    private var socket: Socket? = null

    fun start(surface: Surface) {
        stop()
        running = true
        worker = thread(name = "h264-tcp", isDaemon = true) { loop(surface) }
    }

    fun stop() {
        running = false
        runCatching { socket?.close() }
        worker?.let { runCatching { it.join(1500) } }
        worker = null
    }

    private fun loop(surface: Surface) {
        var codec: MediaCodec? = null
        try {
            if (prepare != null) {
                onState("Démarrage de l'aperçu…")
                prepare.invoke()
            }
            onState("Connexion à $host:$port…")
            val s = Socket()
            socket = s
            s.connect(InetSocketAddress(host, port), 5000)
            s.soTimeout = 8000
            val input = BufferedInputStream(s.getInputStream(), 1 shl 16)
            onState("Attente d'une image clé…")

            var sps: ByteArray? = null
            var pps: ByteArray? = null
            var started = false
            val info = MediaCodec.BufferInfo()
            val splitter = AnnexBSplitter()
            val chunk = ByteArray(1 shl 16)
            // Une image = plusieurs unités NAL : on les regroupe avant de les donner au décodeur,
            // sinon certains décodeurs n'affichent qu'une image figée.
            val frame = java.io.ByteArrayOutputStream(1 shl 18)
            var frameHasSlice = false
            var frameIsKey = false

            fun drain(c: MediaCodec) {
                var outIndex = c.dequeueOutputBuffer(info, 0)
                while (outIndex != MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (outIndex >= 0) c.releaseOutputBuffer(outIndex, true)
                    outIndex = c.dequeueOutputBuffer(info, 0)
                }
            }

            fun flushFrame() {
                val c = codec
                if (c == null || frame.size() == 0 || !frameHasSlice) {
                    frame.reset(); frameHasSlice = false; frameIsKey = false
                    return
                }
                if (!started && frameIsKey) {
                    started = true
                    onState(null)
                }
                if (started) {
                    val bytes = frame.toByteArray()
                    val inIndex = c.dequeueInputBuffer(50_000)
                    if (inIndex >= 0) {
                        val buf = c.getInputBuffer(inIndex)
                        if (buf != null && buf.capacity() >= bytes.size) {
                            buf.clear()
                            buf.put(bytes)
                            val flags = if (frameIsKey) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                            c.queueInputBuffer(inIndex, 0, bytes.size, System.nanoTime() / 1000, flags)
                        } else {
                            c.queueInputBuffer(inIndex, 0, 0, System.nanoTime() / 1000, 0)
                        }
                    }
                    drain(c)
                }
                frame.reset(); frameHasSlice = false; frameIsKey = false
            }

            while (running) {
                val n = input.read(chunk)
                if (n < 0) break
                splitter.feed(chunk, n) { data, off, len ->
                    val headerIndex = off + if (data[off + 2].toInt() == 1) 3 else 4
                    if (headerIndex >= off + len) return@feed
                    val type = data[headerIndex].toInt() and 0x1F
                    val isSlice = type == 1 || type == 5
                    // first_mb_in_slice == 0 (bit de poids fort à 1) : début d'une nouvelle image
                    val firstSlice = isSlice && headerIndex + 1 < off + len &&
                        (data[headerIndex + 1].toInt() and 0x80) != 0
                    val startsNewFrame = firstSlice || type == 6 || type == 7 || type == 8 || type == 9
                    if (startsNewFrame && frameHasSlice) flushFrame()

                    if (type == 7) sps = data.copyOfRange(off, off + len)
                    if (type == 8) pps = data.copyOfRange(off, off + len)

                    if (codec == null) {
                        val s0 = sps
                        val p0 = pps
                        if (s0 != null && p0 != null) {
                            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 1920, 1080)
                            format.setByteBuffer("csd-0", java.nio.ByteBuffer.wrap(s0))
                            format.setByteBuffer("csd-1", java.nio.ByteBuffer.wrap(p0))
                            codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).also {
                                it.configure(format, surface, null, 0)
                                it.start()
                            }
                        }
                    }
                    frame.write(data, off, len)
                    if (isSlice) frameHasSlice = true
                    if (type == 5) frameIsKey = true
                }
                codec?.let { drain(it) }
            }
            if (running) onState("Flux interrompu par la caméra")
        } catch (e: Exception) {
            if (running) onState("Flux TCP : ${e.message ?: e.javaClass.simpleName}")
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { socket?.close() }
        }
    }
}

/** Découpe un flux H.264 Annex-B (00 00 01 / 00 00 00 01) en unités NAL complètes. */
private class AnnexBSplitter {
    private var data = ByteArray(1 shl 20)
    private var len = 0

    fun feed(src: ByteArray, n: Int, onNal: (ByteArray, Int, Int) -> Unit) {
        if (len + n > data.size) {
            if (len + n > 16 shl 20) { // protection : flux illisible, on repart de zéro
                len = 0
            } else {
                data = data.copyOf(maxOf(data.size * 2, len + n))
            }
        }
        System.arraycopy(src, 0, data, len, n)
        len += n

        var current = findStart(0)
        if (current < 0) {
            if (len > 4) { // garde les derniers octets au cas où un code de début serait coupé
                System.arraycopy(data, len - 4, data, 0, 4)
                len = 4
            }
            return
        }
        while (true) {
            val next = findStart(current + 3)
            if (next < 0) break
            onNal(data, current, next - current)
            current = next
        }
        System.arraycopy(data, current, data, 0, len - current)
        len -= current
    }

    private fun findStart(from: Int): Int {
        var i = from
        while (i + 3 <= len) {
            if (data[i].toInt() == 0 && data[i + 1].toInt() == 0 && data[i + 2].toInt() == 1) {
                return if (i - 1 >= from && data[i - 1].toInt() == 0) i - 1 else i
            }
            i++
        }
        return -1
    }
}
