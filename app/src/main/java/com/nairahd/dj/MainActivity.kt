package com.nairahd.dj

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.media.*
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.*
import java.nio.ByteOrder
import kotlin.concurrent.thread

object Native {
    var delayMs = 0 // shifts visuals only, to match late (Bluetooth) sound
    fun shown(d: Int): Double {
        val p = position(d); val s = seconds(d)
        return if (delayMs == 0 || s <= 0 || !playing(d)) p else maxOf(0.0, p - delayMs / 1000.0 * rate(d) * (p / s))
    }
    init { System.loadLibrary("dj") }
    external fun start(): Boolean
    external fun begin(d: Int)
    external fun append(d: Int, pcm: ShortArray, n: Int)
    external fun finish(d: Int, sampleRate: Int): Double
    external fun set(d: Int, p: Int, v: Float)
    external fun playing(d: Int): Boolean
    external fun rate(d: Int): Float
    external fun position(d: Int): Double
    external fun peaks(d: Int, n: Int): FloatArray
    external fun length(d: Int): Double
    external fun seconds(d: Int): Double
}

class Wave(context: android.content.Context, private val d: Int, color: Int) : android.view.View(context) {
    var peaks = FloatArray(0)
    var length = 0.0
    private val paint = android.graphics.Paint().apply { this.color = color }
    private val head = android.graphics.Paint().apply { this.color = Color.WHITE; strokeWidth = 4f }
    override fun onDraw(c: android.graphics.Canvas) {
        val w = width.toFloat() / maxOf(1, peaks.size)
        peaks.forEachIndexed { i, v -> c.drawRect(i * w, height / 2 * (1 - v), (i + 0.8f) * w, height / 2 * (1 + v), paint) }
        if (length > 0) { val x = (Native.shown(d) / length).toFloat() * width; c.drawLine(x, 0f, x, height.toFloat(), head)
            val p = Native.position(d); val t = Native.seconds(d)
            if (p > 0 && t > 0) {
                head.textSize = 30f
                c.drawText("%s / -%s".format(clock(t), clock(length * t / p - t)), 8f, 32f, head)
            } }
        postInvalidateDelayed(33)
    }
    private fun clock(s: Double) = "%d:%02d".format(s.toInt() / 60, s.toInt() % 60)
    override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
        if (length > 0) Native.set(d, 8, (e.x / width).coerceIn(0f, 1f) * length.toFloat())
        return true
    }
}

// Platter centre scratches (vinyl mode); the outer ring, or CDJ mode, bends tempo.
class Jog(context: android.content.Context, private val d: Int, private val color: Int) : android.view.View(context) {
    var vinyl = true
    private var last = 0f
    private var scratching = false
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(c: android.graphics.Canvas) {
        val x = width / 2f; val y = height / 2f; val r = minOf(x, y) - 4
        paint.color = color; c.drawCircle(x, y, r, paint)
        paint.color = Color.rgb(34, 34, 38); c.drawCircle(x, y, r * 0.93f, paint)
        paint.color = Color.rgb(60, 60, 66); c.drawCircle(x, y, r * 0.7f, paint)
        val a = Math.toRadians((Native.seconds(d) - if (Native.playing(d)) Native.delayMs / 1000.0 else 0.0) / 1.8 * 360 - 90)
        paint.color = Color.WHITE; paint.strokeWidth = 8f
        c.drawLine(x, y, x + (r * 0.68 * Math.cos(a)).toFloat(), y + (r * 0.68 * Math.sin(a)).toFloat(), paint)
        postInvalidateDelayed(33)
    }
    override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
        val dx = e.x - width / 2f; val dy = e.y - height / 2f
        val angle = Math.toDegrees(Math.atan2(dy.toDouble(), dx.toDouble())).toFloat()
        when (e.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                parent.requestDisallowInterceptTouchEvent(true)
                scratching = vinyl && Math.hypot(dx.toDouble(), dy.toDouble()) < (minOf(width, height) / 2) * 0.7
                if (scratching) Native.set(d, 14, 1f)
            }
            android.view.MotionEvent.ACTION_MOVE -> {
                val turn = ((angle - last + 540) % 360) - 180
                if (scratching) Native.set(d, 15, turn / 360f * 1.8f)
                else Native.set(d, 13, (turn / 100f).coerceIn(-0.15f, 0.15f))
            }
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL ->
                if (scratching) Native.set(d, 14, 0f)
        }
        last = angle
        return true
    }
}

class MainActivity : Activity() {
    private val wave = arrayOfNulls<Wave>(2)
    private val hot = Array(2) { FloatArray(8) { -1f } }
    private val info = arrayOfNulls<TextView>(2)
    private val loading = BooleanArray(2)
    private val cue = FloatArray(2)

    private val panels = mutableListOf<List<LinearLayout>>()

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val root = column().apply { setBackgroundColor(Color.rgb(14, 14, 16)); setPadding(24, 8, 24, 8) }
        val decks = LinearLayout(this)
        for (d in 0..1) decks.addView(deck(d), LinearLayout.LayoutParams(0, -2, 1f))

        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        Native.delayMs = prefs.getInt("delay", 0)
        val settings = column()
        val delayText = label("Visual delay (Bluetooth): ${Native.delayMs} ms")
        settings.addView(delayText)
        slider(settings, "0 – 1000 ms", Native.delayMs) {
            Native.delayMs = it; delayText.text = "Visual delay (Bluetooth): $it ms"
            prefs.edit().putInt("delay", it).apply()
        }

        val tabs = LinearLayout(this)
        fun select(page: Int) {
            panels.forEach { deck -> deck.forEachIndexed { i, v -> v.visibility = if (i == page) View.VISIBLE else View.GONE } }
            settings.visibility = if (page == 3) View.VISIBLE else View.GONE
            for (i in 0 until tabs.childCount) tabs.getChildAt(i).alpha = if (i == page) 1f else 0.5f
        }
        listOf("PERFORM", "CUES / LOOPS", "FX", "MIXER").forEachIndexed { i, n ->
            tabs.addView(button(n) { select(i) }, LinearLayout.LayoutParams(0, -2, 1f)) }

        val body = column().apply { addView(decks); addView(settings) }
        root.addView(tabs)
        root.addView(ScrollView(this).apply { addView(body) }, LinearLayout.LayoutParams(-1, 0, 1f))
        slider(root, "A  ◀  CROSSFADER  ▶  B", 500) { Native.set(0, 9, it / 1000f) }
        select(0)
        registerReceiver(noisy, android.content.IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        setContentView(root)
        if (!Native.start()) toast("Could not open audio output")
    }

    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun label(s: String, c: Int = Color.WHITE) = TextView(this).apply { text = s; setTextColor(c) }
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
    private fun button(name: String, tap: (Button) -> Unit) = Button(this).apply { text = name; setOnClickListener { tap(this) } }
    private fun row(parent: LinearLayout, vararg items: View) {
        val line = LinearLayout(this)
        items.forEach { line.addView(it, LinearLayout.LayoutParams(0, -2, 1f)) }
        parent.addView(line)
    }

    private fun deck(d: Int): LinearLayout {
        val root = column().apply { setPadding(12, 0, 12, 0) }
        val accent = if (d == 0) Color.rgb(0, 200, 255) else Color.rgb(255, 150, 0)
        info[d] = label("DECK ${"AB"[d]} · no track", accent).also { root.addView(it) }
        row(root,
            button("LOAD") { openLibrary(d) },
            button("PLAY") { if (Native.playing(d)) Native.set(d, 0, 0f) else if (focus()) Native.set(d, 0, 1f) },
            // Stopped: store the cue point. Playing: return to it and stop.
            button("CUE") {
                if (Native.playing(d)) { Native.set(d, 0, 0f); Native.set(d, 8, cue[d]) }
                else cue[d] = Native.position(d).toFloat()
            },
            button("SYNC") { b ->
                Native.set(d, 7, 1f)
                b.postDelayed({ toast("Deck ${"AB"[d]} tempo %+.1f%%".format((Native.rate(d) - 1) * 100)) }, 100)
            })
        wave[d] = Wave(this, d, accent).also { root.addView(it, LinearLayout.LayoutParams(-1, 130)) }
        val (play, cues, fxPage, mixer) = List(4) { column().also { root.addView(it) } }
        panels.add(listOf(play, cues, fxPage, mixer))

        val jog = Jog(this, d, accent)
        play.addView(jog, LinearLayout.LayoutParams(-1, 400))
        var locked = false
        row(play,
            button("KEY LOCK: OFF") { b -> locked = !locked; Native.set(d, 12, if (locked) 1f else 0f); b.text = if (locked) "KEY LOCK: ON" else "KEY LOCK: OFF" },
            button("VINYL") { b -> jog.vinyl = !jog.vinyl; b.text = if (jog.vinyl) "VINYL" else "CDJ" })
        slider(play, "Pitch ±8%", 500) { Native.set(d, 1, 1f + (it - 500) / 6250f) }

        for (first in listOf(0, 4)) row(cues, *Array<View>(4) { n ->
            val i = first + n
            button("CUE ${i + 1}") { if (hot[d][i] < 0) hot[d][i] = Native.position(d).toFloat() else Native.set(d, 8, hot[d][i]) }
                .apply { setOnLongClickListener { hot[d][i] = -1f; true } }
        })
        val beats = floatArrayOf(1f, 4f, 8f, 16f, 0f)
        row(cues, *Array<View>(5) { i -> button(listOf("L1", "L4", "L8", "L16", "EXIT")[i]) { Native.set(d, 10, beats[i]) } })
        row(cues, button("IN") { Native.set(d, 20, 0f) }, button("OUT") { Native.set(d, 21, 0f) },
            button("½") { Native.set(d, 22, 0.5f) }, button("2×") { Native.set(d, 22, 2f) })

        val names = listOf("OFF", "DELAY", "REVERB", "FLANGER", "CHORUS", "PHASER", "SWEEP")
        var fx = 0
        fxPage.addView(button("FX: OFF") { b -> fx = (fx + 1) % names.size; Native.set(d, 16, fx.toFloat()); b.text = "FX: ${names[fx]}" })
        slider(fxPage, "FX amount", 500) { Native.set(d, 17, it / 1000f) }
        slider(fxPage, "Echo", 0) { Native.set(d, 11, it / 1250f) }
        fun hold(name: String, beat: Float) = button(name) {}.apply {
            setOnTouchListener { _, e ->
                if (e.actionMasked == android.view.MotionEvent.ACTION_DOWN) Native.set(d, 18, beat)
                if (e.actionMasked == android.view.MotionEvent.ACTION_UP || e.actionMasked == android.view.MotionEvent.ACTION_CANCEL) Native.set(d, 18, 0f)
                false
            }
        }
        row(fxPage, hold("ROLL ¼", 0.25f), hold("ROLL ½", 0.5f), hold("ROLL 1", 1f), button("SPIN") { Native.set(d, 19, 1f) })

        for ((name, p) in listOf("High" to 5, "Mid" to 4, "Low" to 3))
            slider(mixer, name, 500) { Native.set(d, p, it / 500f) }
        slider(mixer, "Filter: low-pass ◀ ▶ high-pass", 500) { Native.set(d, 6, (it - 500) / 500f) }
        slider(mixer, "Volume", 1000) { Native.set(d, 2, it / 1000f) }
        return root
    }

    private fun slider(parent: LinearLayout, name: String, start: Int, change: (Int) -> Unit) {
        parent.addView(label(name, Color.LTGRAY))
        parent.addView(SeekBar(this).apply {
            max = 1000; progress = start
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p: Int, user: Boolean) = change(p)
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {}
            })
        }, LinearLayout.LayoutParams(-1, 72))
    }

    override fun onActivityResult(d: Int, result: Int, data: Intent?) {
        val uri = data?.data ?: return
        if (result == RESULT_OK) load(d, uri, "")
    }

    private val audioPermission = if (android.os.Build.VERSION.SDK_INT >= 33)
        "android.permission.READ_MEDIA_AUDIO" else "android.permission.READ_EXTERNAL_STORAGE"
    private fun browse(d: Int) = startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT)
        .addCategory(Intent.CATEGORY_OPENABLE).setType("audio/*"), d)
    private fun openLibrary(d: Int) {
        if (checkSelfPermission(audioPermission) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(audioPermission), d)
        else Library.show(this, d, { browse(d) }) { uri, title -> load(d, uri, title) }
    }
    override fun onRequestPermissionsResult(d: Int, p: Array<out String>, granted: IntArray) {
        if (granted.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED) openLibrary(d) else browse(d)
    }

    private fun pauseAll() { for (d in 0..1) Native.set(d, 0, 0f) }
    // Calls and other players pause both decks; so does unplugging headphones.
    private val focusRequest by lazy {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setOnAudioFocusChangeListener { if (it < 0) pauseAll() }.build()
    }
    private fun focus() = (getSystemService(AUDIO_SERVICE) as AudioManager)
        .requestAudioFocus(focusRequest) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    private val noisy = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context, i: Intent) = pauseAll()
    }
    override fun onDestroy() { unregisterReceiver(noisy); pauseAll(); super.onDestroy() }

    private fun load(d: Int, uri: Uri, title: String) {
        if (loading[d]) return
        loading[d] = true
        info[d]?.text = "Decoding and analysing…"
        thread {
            var peaks = FloatArray(0)
            val message = try { "%.1f BPM".format(decode(d, uri)).also { peaks = Native.peaks(d, 300) } } catch (e: Exception) { "Load failed: ${e.message}" }
            runOnUiThread { info[d]?.text = "DECK ${"AB"[d]} · $message  $title"; cue[d] = 0f; loading[d] = false
                if (peaks.isNotEmpty()) { hot[d].fill(-1f); wave[d]?.peaks = peaks; wave[d]?.length = Native.length(d) } }
        }
    }

    private fun decode(d: Int, uri: Uri): Double {
        val ex = MediaExtractor()
        ex.setDataSource(this, uri, null)
        val track = (0 until ex.trackCount).first {
            ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("audio/") }
        ex.selectTrack(track)
        val format = ex.getTrackFormat(track)
        val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        try {
            codec.configure(format, null, null, 0); codec.start()
            var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val meta = MediaCodec.BufferInfo()
            var inputDone = false
            var total = 0L
            Native.begin(d)
            while (true) {
                if (!inputDone) {
                    val i = codec.dequeueInputBuffer(10000)
                    if (i >= 0) {
                        val n = ex.readSampleData(codec.getInputBuffer(i)!!, 0)
                        if (n < 0) { codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true }
                        else { codec.queueInputBuffer(i, 0, n, ex.sampleTime, 0); ex.advance() }
                    }
                }
                val o = codec.dequeueOutputBuffer(meta, 10000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val f = codec.outputFormat
                    rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE); channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    if (f.containsKey(MediaFormat.KEY_PCM_ENCODING))
                        require(f.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_16BIT) { "unsupported PCM format" }
                } else if (o >= 0) {
                    val buf = codec.getOutputBuffer(o)!!
                    buf.position(meta.offset); buf.limit(meta.offset + meta.size)
                    val src = buf.order(ByteOrder.nativeOrder()).asShortBuffer()
                    val frames = src.remaining() / channels
                    val stereo = ShortArray(frames * 2) { src.get((it / 2) * channels + minOf(it % 2, channels - 1)) }
                    total += frames
                    require(total < rate * 900L) { "track longer than 15 minutes" }
                    Native.append(d, stereo, stereo.size)
                    codec.releaseOutputBuffer(o, false)
                    if (meta.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
            return Native.finish(d, rate)
        } finally { codec.release(); ex.release() }
    }
}
