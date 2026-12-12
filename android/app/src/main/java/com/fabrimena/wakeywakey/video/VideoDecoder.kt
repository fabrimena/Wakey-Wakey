package com.fabrimena.wakeywakey.video

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.util.Log
import android.view.Surface
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Decodifica H.264 con el decodificador por hardware del teléfono y lo dibuja directo en la Surface,
 * sin pasar por la interfaz. Todo está pensado para la menor latencia posible:
 *
 * - Modo de baja latencia de Android 11 y, en Qualcomm, el modo propio del fabricante.
 * - Se dibuja apenas el decodificador entrega el fotograma, sin esperar a su marca de tiempo.
 * - Si los fotogramas se acumulan (la red entregó una ráfaga), se descartan los viejos y se espera
 *   al siguiente fotograma clave en lugar de mostrar video atrasado.
 */
class VideoDecoder(private val surface: Surface, private val width: Int, private val height: Int) {

    private class Packet(val data: ByteArray, val keyFrame: Boolean)

    private val queue = ArrayBlockingQueue<Packet>(QUEUE_CAPACITY)

    @Volatile
    private var running = true

    @Volatile
    private var waitingForKeyFrame = true

    /** Se llama cuando hay que pedirle a la PC un fotograma clave (por ejemplo, tras descartar). */
    var onKeyFrameNeeded: (() -> Unit)? = null

    /** Se llama en cada fotograma dibujado (para medir fotogramas por segundo). */
    var onFrameRendered: (() -> Unit)? = null

    private val thread = Thread(::run, "wakey-decoder").apply { priority = Thread.MAX_PRIORITY }

    fun start() = thread.start()

    /** Recibe un fotograma desde el hilo de red. Nunca bloquea. */
    fun submit(data: ByteArray, offset: Int, length: Int, keyFrame: Boolean) {
        if (!running) return
        if (keyFrame) {
            // Un fotograma clave vuelve innecesario todo lo que estaba esperando.
            queue.clear()
            waitingForKeyFrame = false
        } else if (waitingForKeyFrame) {
            return
        }
        val packet = Packet(data.copyOfRange(offset, offset + length), keyFrame)
        if (!queue.offer(packet)) {
            // La cola se llenó: el decodificador va atrasado. Se descarta y se espera un clave.
            queue.clear()
            waitingForKeyFrame = true
            onKeyFrameNeeded?.invoke()
        }
    }

    fun stop() {
        running = false
        thread.interrupt()
        thread.join(500)
    }

    private fun run() {
        val codec = try {
            createCodec()
        } catch (e: Exception) {
            Log.e(TAG, "No se pudo crear el decodificador", e)
            return
        }

        val info = MediaCodec.BufferInfo()
        try {
            while (running) {
                val packet = queue.poll(4, TimeUnit.MILLISECONDS)
                if (packet != null) {
                    val index = codec.dequeueInputBuffer(10_000)
                    if (index >= 0) {
                        val buffer = codec.getInputBuffer(index) ?: continue
                        buffer.clear()
                        buffer.put(packet.data)
                        val flags = if (packet.keyFrame) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                        codec.queueInputBuffer(index, 0, packet.data.size, System.nanoTime() / 1_000, flags)
                    } else {
                        // Sin búferes libres: se pierde este fotograma y hay que resincronizar.
                        waitingForKeyFrame = true
                        onKeyFrameNeeded?.invoke()
                    }
                }
                drain(codec, info)
            }
        } catch (e: InterruptedException) {
            // Se detuvo la sesión.
        } catch (e: IllegalStateException) {
            Log.w(TAG, "El decodificador falló", e)
        } finally {
            runCatching { codec.stop() }
            runCatching { codec.release() }
        }
    }

    /** Dibuja solo el fotograma más reciente que esté listo y descarta los anteriores. */
    private fun drain(codec: MediaCodec, info: MediaCodec.BufferInfo) {
        var pending = -1
        while (true) {
            val index = codec.dequeueOutputBuffer(info, 0)
            if (index < 0) break
            if (pending >= 0) codec.releaseOutputBuffer(pending, false)
            pending = index
        }
        if (pending >= 0) {
            codec.releaseOutputBuffer(pending, true)
            onFrameRendered?.invoke()
        }
    }

    private fun createCodec(): MediaCodec {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
            setInteger(MediaFormat.KEY_PRIORITY, 0) // tiempo real
            setInteger(MediaFormat.KEY_OPERATING_RATE, Short.MAX_VALUE.toInt())
            setInteger(MediaFormat.KEY_MAX_WIDTH, maxOf(width, 3840))
            setInteger(MediaFormat.KEY_MAX_HEIGHT, maxOf(height, 2160))
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            // Extensiones de Qualcomm (Honor, Samsung, Xiaomi...): sin reordenar y sin búfer extra.
            setInteger("vendor.qti-ext-dec-low-latency.enable", 1)
            setInteger("vendor.qti-ext-dec-picture-order.enable", 1)
        }
        val codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        try {
            codec.configure(format, surface, null, 0)
        } catch (e: Exception) {
            // Algún decodificador rechaza la tasa de operación máxima: se reintenta sin ella.
            codec.reset()
            format.removeKey(MediaFormat.KEY_OPERATING_RATE)
            codec.configure(format, surface, null, 0)
        }
        codec.start()
        return codec
    }

    companion object {
        private const val TAG = "VideoDecoder"
        private const val QUEUE_CAPACITY = 6
    }
}
