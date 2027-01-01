package com.nairahd.dj

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.media.*
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.Gravity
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
    external fun measure(slot: Int, sampleRate: Int): DoubleArray
    external fun open(d: Int, sampleRate: Int, frames: Int, bpm: Double, first: Double, down: Double, start: Double): Int
    external fun write(d: Int, gen: Int, offset: Int, pcm: ShortArray, n: Int)
    external fun setGrid(d: Int, bpm: Double, first: Double, down: Double, start: Double)
    external fun set(d: Int, p: Int, v: Float)
    external fun playing(d: Int): Boolean
    external fun rate(d: Int): Float
    external fun position(d: Int): Double
    external fun peaks(d: Int, n: Int): FloatArray
    external fun length(d: Int): Double
    external fun seconds(d: Int): Double
    external fun unload(d: Int)
    external fun sections(d: Int): DoubleArray
    external fun loopRange(d: Int): DoubleArray
    external fun grabPad(i: Int, d: Int): Boolean
    external fun hitPad(i: Int)
    external fun tunePad(i: Int, semi: Int)
    external fun copyPad(from: Int, to: Int, semi: Int)
    external fun clearPad(i: Int)
    external fun savePad(i: Int, path: String)
    external fun restorePad(i: Int, path: String): Int
    external fun copy(from: Int, to: Int)
    external fun grid(d: Int): DoubleArray
}

class MainActivity : Activity() {
    private val titles = arrayOfNulls<TextView>(2)
    private val bpms = arrayOfNulls<TextView>(2)
    private val waves = arrayOfNulls<Wave>(2)
    private val scrolls = arrayOfNulls<Scroll>(2)
    private val loaded = arrayOfNulls<Triple<String, FloatArray, FloatArray>>(2)
    private val current = arrayOfNulls<String>(2)
    private var xfader: Fader? = null
    private val automix by lazy { Automix(this,
        { d, uri, name -> load(d, Uri.parse(uri), name) },
        { d, uri -> (uri.isEmpty() || current[d] == uri) && !loading[d] && Native.length(d) > 0 },
        { x -> xfader?.v = x; Native.set(0, 9, x) },
        { d, on ->
            synced[d] = on; if (on) synced[1 - d] = false
            Native.set(d, if (on) 7 else 23, if (on) 1f else 0f) }) }
    private var autoPad: TextView? = null
    private val jobs = List(2) { java.util.concurrent.Executors.newSingleThreadExecutor() }
    private val latest = java.util.concurrent.atomic.AtomicIntegerArray(2)
    private val pitches = arrayOfNulls<Fader>(2)
    private val resets = Array(2) { mutableListOf<View>() }
    private val plays = arrayOfNulls<TextView>(2)
    private val syncs = arrayOfNulls<TextView>(2)
    private val loading = BooleanArray(2)
    private val bpm = DoubleArray(2)
    private val synced = BooleanArray(2)
    private val cue = Marks.cue
    private val watch = mutableListOf<() -> Unit>() // keeps button lights current
    private val hot = Marks.hot
    private val accent = intArrayOf(0xFF00C8FF.toInt(), 0xFFFF9600.toInt())
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())

    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun line() = LinearLayout(this)
    private fun wide(h: Int, weight: Float = 0f) = LinearLayout.LayoutParams(-1, h, weight)
    private fun tall(w: Int, weight: Float = 0f) = LinearLayout.LayoutParams(w, -1, weight)
    private fun text(s: String, size: Float, color: Int = Color.WHITE) = TextView(this).apply {
        text = s; textSize = size; setTextColor(color); gravity = Gravity.CENTER; maxLines = 2 }
    private fun shape(color: Int) = android.graphics.drawable.GradientDrawable().apply {
        setColor(color); cornerRadius = dp(5).toFloat() }
    private fun pad(s: String, tap: (TextView) -> Unit) = text(s, 11f).apply {
        background = shape(0xFF2A2A30.toInt()); setOnClickListener { tap(this) }
        setOnTouchListener { v, e -> // every button visibly presses in
            val down = e.actionMasked == android.view.MotionEvent.ACTION_DOWN
            if (down) v.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
            if (e.actionMasked != android.view.MotionEvent.ACTION_MOVE) { v.scaleX = if (down) 0.9f else 1f; v.scaleY = v.scaleX }
            false } }
    private fun row(parent: LinearLayout, items: List<View>, weight: Float = 1f) {
        val l = line()
        items.forEach { l.addView(it, tall(0, 1f).apply { setMargins(dp(2), dp(2), dp(2), dp(2)) }) }
        parent.addView(l, wide(0, weight))
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        Native.delayMs = prefs.getInt("delay", 0)
        Native.set(0, 29, 1f + prefs.getInt("boost", 0) / 100f)
        val root = line().apply { setBackgroundColor(0xFF0B0B0D.toInt()); setPadding(dp(4), dp(3), dp(4), dp(3)) }
        root.addView(deck(0), tall(0, 1f))
        root.addView(centre(), tall(0, 0.85f))
        root.addView(deck(1), tall(0, 1f))
        val screen = column().apply { setBackgroundColor(0xFF0B0B0D.toInt()) }
        for (d in 0..1) scrolls[d] = Scroll(this, d, accent[d]).also {
            it.onDrag = { if (synced[d]) { synced[d] = false; Native.set(d, 7, 0f) } }
            screen.addView(it, wide(dp(34)).apply { bottomMargin = dp(1) }) }
        screen.addView(root, wide(0, 1f))
        setContentView(screen)
        registerReceiver(noisy, android.content.IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        if (!Native.start()) toast("Could not open audio output")
        tick()
    }

    @Suppress("DEPRECATION")
    override fun onWindowFocusChanged(has: Boolean) {
        super.onWindowFocusChanged(has)
        if (has) window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    private fun tick() {
        for (d in 0..1) {
            val r = Native.rate(d)
            if (bpm[d] > 0 && !loading[d]) bpms[d]?.text = "%.1f\n%+.1f%%".format(bpm[d] * r, (r - 1) * 100)
            resets[d].forEach { it.visibility = if (Math.abs(r - 1) > 0.0005f) View.VISIBLE else View.INVISIBLE }
            if (loading[d]) synced[d] = false
            pitches[d]?.v = 0.5f + (r - 1) / 0.16f
            plays[d]?.text = if (Native.playing(d)) "❚❚" else "▶"
            syncs[d]?.background = shape(if (synced[d]) accent[d] else 0xFF2A2A30.toInt())
        }
        automix.step()
        watch.forEach { it() }
        autoPad?.background = shape(if (automix.on) 0xFF1D9E75.toInt() else 0xFF2A2A30.toInt())
        handler.postDelayed({ tick() }, 100)
    }

    private fun holdPad(s: String, d: Int, id: Int, value: Float) = pad(s) {}.apply {
        setOnTouchListener { v, e ->
            val a = e.actionMasked
            if (a == android.view.MotionEvent.ACTION_DOWN) { Native.set(d, id, value); v.alpha = 0.5f }
            if (a == android.view.MotionEvent.ACTION_UP || a == android.view.MotionEvent.ACTION_CANCEL) { Native.set(d, id, 0f); v.alpha = 1f }
            true
        }
    }

    private fun deck(d: Int): LinearLayout {
        val root = column()
        val head = line()
        head.addView(pad("LOAD") { openLibrary(d) }, tall(dp(48)))
        titles[d] = text("Deck ${"AB"[d]}: load a song", 12f, accent[d]).also {
            it.ellipsize = android.text.TextUtils.TruncateAt.END; head.addView(it, tall(0, 1f)) }
        root.addView(head, wide(dp(30)))
        val strip = line()
        waves[d] = Wave(this, d, accent[d]).also { strip.addView(it, tall(0, 1f)) }
        bpms[d] = text("---", 10f).also { strip.addView(it, tall(dp(52))) }
        root.addView(strip, wide(dp(30)))

        val middle = line()
        val jog = Jog(this, d, accent[d])
        val side = column()
        pitches[d] = Fader(this, true, 0.5f, accent[d]) { Native.set(d, 1, 1f + (it - 0.5f) * 0.16f); synced[d] = false }
        side.addView(pitches[d], wide(0, 1f))
        side.addView(pad("RESET") { synced[d] = false; Native.set(d, 24, 0f) }, wide(dp(24)))
        side.addView(pad("GLIDE") { synced[d] = false; Native.set(d, 23, 0f) }, wide(dp(24)).apply { topMargin = dp(3) })
        for (i in 1 until side.childCount) resets[d].add(side.getChildAt(i))
        val area = column()
        area.addView(jog, wide(0, 1f))
        val under = line()
        under.addView(holdPad("ROLL", d, 18, 0.5f), tall(0, 1f))
        under.addView(View(this), tall(0, 1f))
        under.addView(pad("SPIN") { Native.set(d, 19, 1f) }, tall(0, 1f))
        area.addView(under, wide(dp(26)))
        val scratches = column()
        listOf("BABY", "STAB", "CHIRP", "TRANS").forEachIndexed { i, n ->
            scratches.addView(holdPad(n, d, 28, i + 1f).apply { textSize = 9f; setTextColor(accent[d]); background = shape(0xFF151518.toInt()) },
                wide(0, 1f).apply { topMargin = dp(8) }) }
        val parts = listOf(side to tall(dp(36)), area to tall(0, 1f), scratches to tall(dp(42)))
        for ((v, size) in if (d == 0) parts else parts.reversed()) middle.addView(v, size)
        root.addView(middle, wide(0, 1f))

        val cueButton = pad("CUE") {
            if (Native.playing(d)) { Native.set(d, 0, 0f); Native.set(d, 8, cue[d]) }
            else cue[d] = Native.position(d).toFloat() }
        plays[d] = pad("▶") { if (Native.playing(d)) Native.set(d, 0, 0f) else { focus(); Native.set(d, 0, 1f) } }
        syncs[d] = pad("SYNC") {
            synced[d] = !synced[d]; if (synced[d]) synced[1 - d] = false
            Native.set(d, 7, if (synced[d]) 1f else 0f) }
        val buttons = line()
        for (b in listOf(cueButton, plays[d]!!, syncs[d]!!))
            buttons.addView(b, tall(0, 1f).apply { setMargins(dp(3), 0, dp(3), 0) })
        root.addView(buttons, wide(dp(44)))
        return root
    }

    private fun centre(): LinearLayout {
        val root = column().apply { setPadding(dp(6), 0, dp(6), 0) }
        val panels = listOf(mixer(), pages { d, p -> cues(d, p) }, pages { d, p -> loops(d, p) }, pages { d, p -> effects(d, p) }, samplerPanel(this))
        val tabs = line()
        fun select(n: Int) {
            panels.forEachIndexed { i, v -> v.visibility = if (i == n) View.VISIBLE else View.GONE }
            for (i in 0..4) tabs.getChildAt(i).alpha = if (i == n) 1f else 0.45f
        }
        listOf("MIX", "CUES", "LOOPS", "FX", "PADS").forEachIndexed { i, n ->
            tabs.addView(pad(n) { select(i) }.apply { textSize = 9f }, tall(0, 1f).apply { setMargins(dp(1), 0, dp(1), 0) }) }
        tabs.addView(pad("⚙") { delayDialog() }, tall(dp(26)))
        autoPad = pad("AUTO") { automix.show() }.also { tabs.addView(it, tall(dp(36))) }
        root.addView(tabs, wide(dp(30)))
        panels.forEach { root.addView(it, wide(0, 1f)) }
        val bottom = line().apply { gravity = Gravity.CENTER }
        val mix = pad("⇆ MIX") { automix.mixNow()?.let { toast(it) } }
        mix.setOnLongClickListener {
            android.app.AlertDialog.Builder(this).setTitle("Mix style")
                .setItems(STYLES) { _, i -> automix.mixNow(i)?.let { toast(it) } }.show()
            true }
        watch.add { mix.background = shape(if (automix.busy) 0xFF1D9E75.toInt() else 0xFF6A45C8.toInt()) }
        bottom.addView(mix, LinearLayout.LayoutParams(dp(54), dp(40)))
        bottom.addView(Fader(this, false, 0.5f, Color.WHITE) { Native.set(0, 9, it) }.also { xfader = it },
            LinearLayout.LayoutParams(dp(150), dp(44)).apply { leftMargin = dp(8) })
        root.addView(bottom, wide(dp(46)))
        select(0)
        return root
    }

    private fun pages(fill: (Int, LinearLayout) -> Unit) = line().apply {
        for (d in 0..1) { val p = column(); fill(d, p); addView(p, tall(0, 1f).apply { setMargins(dp(2), dp(3), dp(2), dp(3)) }) }
    }

    private fun mixer(): LinearLayout {
        val root = line()
        val volumes = (0..1).map { d -> Fader(this, true, 0f, accent[d]) { Native.set(d, 2, 1f - it) } }
        for (d in 0..1) {
            val knobs = column()
            for ((n, id) in listOf("HI" to 5, "MID" to 4, "LOW" to 3))
                knobs.addView(Knob(this, n, 0.5f, accent[d]) { Native.set(d, id, it * 2) }, wide(0, 1f))
            knobs.addView(Knob(this, "FILTER", 0.5f, Color.WHITE) { Native.set(d, 6, it * 2 - 1) }, wide(0, 1f))
            if (d == 0) { root.addView(knobs, tall(0, 1f)); volumes.forEach { root.addView(it, tall(0, 0.7f)) } }
            else root.addView(knobs, tall(0, 1f))
        }
        return root
    }

    private fun cues(d: Int, p: LinearLayout) {
        for (r in 0..3) row(p, listOf(r * 2, r * 2 + 1).map { i -> pad("CUE ${i + 1}") {
            if (hot[d][i] < 0) hot[d][i] = Native.position(d).toFloat() else Native.set(d, 8, hot[d][i])
        }.apply {
            setOnLongClickListener { hot[d][i] = -1f; true }
            val button = this
            watch.add { button.background = shape(if (hot[d][i] >= 0) Marks.colors[i] else 0xFF2A2A30.toInt()) } } })
    }

    private fun loops(d: Int, p: LinearLayout) {
        val set = { id: Int, v: Float -> Native.set(d, id, v) }
        for (pair in listOf(listOf(1, 4), listOf(8, 16))) row(p, pair.map { n ->
            val button = pad("$n") { set(10, n.toFloat()) }
            watch.add {
                val loop = Native.loopRange(d); val g = Native.grid(d)
                val size = if (loop[0] >= 0 && g[0] > 0 && g[2] > 0) (loop[1] - loop[0]) / (Native.length(d) / g[2] * 60 / g[0]) else 0.0
                button.background = shape(if (Math.abs(size - n) < 0.1) 0xFF1D9E75.toInt() else 0xFF2A2A30.toInt()) }
            button })
        row(p, listOf(pad("IN") { set(20, 0f) }, pad("OUT") { set(21, 0f) }))
        row(p, listOf(pad("½") { set(22, 0.5f) }, pad("2×") { set(22, 2f) }))
        row(p, listOf(pad("EXIT") { set(10, 0f) }))
        row(p, listOf(pad("◀ GRID") { set(26, -0.01f); saveGrid(d) },
            pad("SET 1") { set(25, 0f); cue[d] = Native.position(d).toFloat(); saveGrid(d) },
            pad("GRID ▶") { set(26, 0.01f); saveGrid(d) }))
    }

    private fun effects(d: Int, p: LinearLayout) {
        val names = listOf("DELAY", "REVERB", "FLANGER", "CHORUS", "PHASER", "SWEEP")
        var on = 0
        val pads = mutableListOf<TextView>()
        names.forEachIndexed { i, n -> pads.add(pad(n) {
            on = if (on == i + 1) 0 else i + 1
            Native.set(d, 16, on.toFloat())
            pads.forEachIndexed { j, v -> v.background = shape(if (on == j + 1) accent[d] else 0xFF2A2A30.toInt()) }
        }) }
        pads.forEach { it.textSize = 9f; it.maxLines = 1 }
        for (i in 0..2) row(p, listOf(pads[i * 2], pads[i * 2 + 1]))
        row(p, listOf(Knob(this, "AMOUNT", 0.5f, accent[d]) { Native.set(d, 17, it) },
            Knob(this, "ECHO", 0f, accent[d]) { Native.set(d, 11, it * 0.8f) }), 1.6f)
    }

    private fun delayDialog() {
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        val box = column().apply { setPadding(dp(20), dp(8), dp(20), 0) }
        fun setting(name: (Int) -> String, top: Int, now: Int, onSet: (Int) -> Unit) {
            val label = text(name(now), 13f)
            box.addView(label)
            box.addView(SeekBar(this).apply {
                max = top; progress = now
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar, p: Int, user: Boolean) { label.text = name(p); onSet(p) }
                    override fun onStartTrackingTouch(s: SeekBar) {}
                    override fun onStopTrackingTouch(s: SeekBar) {}
                })
            })
        }
        setting({ "Volume ${100 + it}%" }, 200, prefs.getInt("boost", 0)) {
            Native.set(0, 29, 1f + it / 100f); prefs.edit().putInt("boost", it).apply() }
        setting({ "Visual delay $it ms" }, 1000, Native.delayMs) {
            Native.delayMs = it; prefs.edit().putInt("delay", it).apply() }
        android.app.AlertDialog.Builder(this).setTitle("Settings").setView(box).setPositiveButton("Done", null).show()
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
        if (d > 1) return
        if (granted.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED) openLibrary(d) else browse(d)
    }

    private fun pauseAll() { for (d in 0..1) Native.set(d, 0, 0f) }
    // Calls and other players pause both decks; so does unplugging headphones.
    private val focusRequest by lazy {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setWillPauseWhenDucked(true).setOnAudioFocusChangeListener { }.build()
    }
    private fun focus() = (getSystemService(AUDIO_SERVICE) as AudioManager)
        .requestAudioFocus(focusRequest) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    private val noisy = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context, i: Intent) = pauseAll()
    }
    override fun onDestroy() { unregisterReceiver(noisy); pauseAll(); super.onDestroy() }

    private fun load(d: Int, uri: Uri, name: String) {
        if (Native.playing(d)) { toast("Stop deck ${"AB"[d]} before loading"); return }
        // Clear the old song at once; a newer pick cancels an unfinished one.
        val token = latest.incrementAndGet(d)
        loading[d] = true
        Native.unload(d)
        bpm[d] = 0.0; cue[d] = 0f; hot[d].fill(-1f)
        waves[d]?.peaks = FloatArray(0); waves[d]?.length = 0.0; scrolls[d]?.peaks = FloatArray(0)
        titles[d]?.text = name.ifEmpty {
            contentResolver.query(uri, arrayOf("_display_name"), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "Track" }
        loaded[d] = null; synced[d] = false; current[d] = uri.toString()
        java.io.File(filesDir, "pcm").deleteRecursively()
        val twin = loaded[1 - d]
        if (twin != null && twin.first == uri.toString() && !loading[1 - d]) {
            Native.copy(1 - d, d); cue[d] = Native.position(d).toFloat(); loading[d] = false; loaded[d] = twin; bpm[d] = bpm[1 - d]
            waves[d]?.peaks = twin.second; waves[d]?.length = Native.length(d); scrolls[d]?.peaks = twin.third
            return
        }
        bpms[d]?.text = "…"
        val key = uri.toString()
        jobs[d].execute {
            if (token != latest.get(d)) return@execute
            try {
                val known = Analysis.get(this, key)
                var rate = 0
                var gen = -1
                var at = 0
                var drawn = 0L
                if (known == null) Native.begin(d)
                Decoder.run(this, uri) { pcm, sr, micros ->
                    if (token != latest.get(d)) false else {
                        rate = sr
                        if (known == null) Native.append(d, pcm, pcm.size)
                        else {
                            if (gen < 0) gen = Native.open(d, sr, (micros * sr / 1_000_000L).toInt(), known[0], known[1], known[2], known[3])
                            Native.write(d, gen, at, pcm, pcm.size)
                            at += pcm.size / 2
                            val now = android.os.SystemClock.elapsedRealtime()
                            if (now - drawn > 1500 && at > sr) { drawn = now; show(d, token, key, false) }
                        }
                        true
                    }
                }
                check(token == latest.get(d)) { "replaced" }
                if (known == null) {
                    Native.finish(d, rate)
                    val g = Native.grid(d)
                    Analysis.put(this, key, g[0], g[3], g[1], g[4])
                }
                show(d, token, key, true)
            } catch (e: Exception) {
                runOnUiThread { if (token == latest.get(d)) { loading[d] = false; bpms[d]?.text = "---"; toast("Load failed: ${e.message}") } }
            }
        }
    }

    private fun show(d: Int, token: Int, key: String, complete: Boolean) {
        val tempo = Native.grid(d)
        val peaks = Native.peaks(d, 300)
        val detail = Native.peaks(d, maxOf(1, (tempo[2] * 100).toInt()))
        runOnUiThread {
            if (token != latest.get(d)) return@runOnUiThread
            if (loading[d]) { loading[d] = false; cue[d] = Native.position(d).toFloat() }
            bpm[d] = tempo[0]
            waves[d]?.peaks = peaks; waves[d]?.length = Native.length(d); scrolls[d]?.peaks = detail
            if (complete) loaded[d] = Triple(key, peaks, detail)
        }
    }

    private fun saveGrid(d: Int) {
        val uri = current[d] ?: return
        val g = Native.grid(d)
        if (g[0] > 0) Analysis.put(this, uri, g[0], g[3], g[1], g[4])
    }
}
