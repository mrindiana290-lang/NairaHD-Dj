package com.nairahd.dj

import android.app.*
import android.content.Context
import android.content.Intent
import android.media.*
import android.net.Uri
import android.os.IBinder
import java.nio.ByteOrder
import kotlin.concurrent.thread

/** Permanent per-song record: tempo and grid only, so thousands of songs stay small. */
object Analysis {
    private fun prefs(c: Context, n: String) = c.getSharedPreferences(n, Context.MODE_PRIVATE)
    /** bpm, first beat, downbeat, start (seconds) */
    fun get(c: Context, uri: String) = prefs(c, "grid").getString(uri, null)?.split(",")?.map { it.toDouble() }
    fun put(c: Context, uri: String, bpm: Double, first: Double, down: Double, start: Double) {
        prefs(c, "grid").edit().putString(uri, "$bpm,$first,$down,$start").apply()
        prefs(c, "bpm").edit().putFloat(uri, bpm.toFloat()).apply()
    }
}

object Decoder {
    /** Streams 16-bit stereo chunks as (pcm, sampleRate, durationMicros). Return false to stop. */
    fun run(context: Context, uri: Uri, chunk: (ShortArray, Int, Long) -> Boolean) {
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            ex.setDataSource(context, uri, null)
            val track = (0 until ex.trackCount).first {
                ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("audio/") }
            ex.selectTrack(track)
            val format = ex.getTrackFormat(track)
            val length = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 600_000_000L
            require(length < 900_000_000L) { "track longer than 15 minutes" }
            val c = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec = c
            c.configure(format, null, null, 0); c.start()
            var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val meta = MediaCodec.BufferInfo()
            var inputDone = false
            while (true) {
                while (!inputDone) {
                    val i = c.dequeueInputBuffer(0)
                    if (i < 0) break
                    val n = ex.readSampleData(c.getInputBuffer(i)!!, 0)
                    if (n < 0) { c.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true }
                    else { c.queueInputBuffer(i, 0, n, ex.sampleTime, 0); ex.advance() }
                }
                val o = c.dequeueOutputBuffer(meta, 1000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val f = c.outputFormat
                    rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE); channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    if (f.containsKey(MediaFormat.KEY_PCM_ENCODING))
                        require(f.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_16BIT) { "unsupported PCM format" }
                } else if (o >= 0) {
                    val buf = c.getOutputBuffer(o)!!
                    buf.position(meta.offset); buf.limit(meta.offset + meta.size)
                    val src = buf.order(ByteOrder.nativeOrder()).asShortBuffer()
                    val stereo = ShortArray(src.remaining() / channels * 2)
                    if (channels == 2) src.get(stereo) else for (k in stereo.indices) stereo[k] = src.get((k / 2) * channels + minOf(k % 2, channels - 1))
                    c.releaseOutputBuffer(o, false)
                    if (stereo.isNotEmpty() && !chunk(stereo, rate, length)) return
                    if (meta.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
            }
        } finally { codec?.release(); ex.release() }
    }
}

/** Analyses queued songs with a notification, so it carries on while mixing or minimised. */
class AnalyseService : Service() {
    companion object {
        private val queue = java.util.LinkedHashSet<String>()
        private var running = false
        fun add(c: Context, uris: List<String>) {
            synchronized(queue) { queue.addAll(uris.filter { Analysis.get(c, it) == null }) }
            c.startForegroundService(Intent(c, AnalyseService::class.java))
        }
    }
    override fun onBind(i: Intent?): IBinder? = null

    private fun note(text: String): Notification {
        val stop = PendingIntent.getService(this, 0, Intent(this, AnalyseService::class.java).setAction("stop"), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, "analyse").setSmallIcon(R.drawable.icon).setContentTitle("NairaHD DJ")
            .setContentText(text).setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build()).build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, id: Int): Int {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("analyse", "Song analysis", NotificationManager.IMPORTANCE_LOW))
        startForeground(1, note("Analysing songs…"))
        synchronized(queue) {
            if (intent?.action == "stop") queue.clear()
            if (running) return START_NOT_STICKY
            running = true
        }
        thread {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            var done = 0
            while (true) {
                var left = 0
                val uri = synchronized(queue) {
                    val next = queue.firstOrNull()
                    if (next == null) running = false else queue.remove(next)
                    left = queue.size
                    next
                } ?: break
                manager.notify(1, note("Analysed $done, ${left + 1} to go"))
                try {
                    var rate = 0
                    Native.begin(2)
                    Decoder.run(this, Uri.parse(uri)) { pcm, sr, _ -> rate = sr; Native.append(2, pcm, pcm.size); true }
                    val g = Native.measure(2, rate)
                    if (g[0] > 0) Analysis.put(this, uri, g[0], g[1], g[2], 0.0)
                } catch (e: Exception) { android.util.Log.w("NairaHD", "Skipped $uri", e) }
                done++
            }
            android.os.Handler(mainLooper).post { synchronized(queue) { if (!running) stopSelf() } }
        }
        return START_NOT_STICKY
    }
}
