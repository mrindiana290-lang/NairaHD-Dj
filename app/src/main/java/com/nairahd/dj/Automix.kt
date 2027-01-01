package com.nairahd.dj

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.os.SystemClock

data class Item(val uri: String, val title: String)

object Queue {
    private fun prefs(c: Context) = c.getSharedPreferences("automix", Context.MODE_PRIVATE)
    fun get(c: Context) = prefs(c).getString("q", "")!!.split("\n").filter { '\t' in it }
        .map { Item(it.substringBefore('\t'), it.substringAfter('\t')) }
    fun set(c: Context, list: List<Item>) = prefs(c).edit().putString("q", list.joinToString("\n") { "${it.uri}\t${it.title}" }).apply()
    fun add(c: Context, uri: String, title: String) = set(c, get(c).filter { it.uri != uri } + Item(uri, title.replace('\n', ' ')))
    fun bpm(c: Context, uri: String) = c.getSharedPreferences("bpm", Context.MODE_PRIVATE).getFloat(uri, 0f)
    /** Ascending from 3 BPM below the current tempo; anything slower goes last. */
    fun sorted(c: Context, list: List<Item>, from: Float): List<Item> {
        val (next, slower) = list.sortedBy { bpm(c, it.uri) }.partition { bpm(c, it.uri) >= from - 3 }
        return next + slower
    }
}

val STYLES = arrayOf("Smooth blend", "Echo out", "Filter out", "Loop out", "Scratch out")

class Automix(private val a: Activity, private val load: (Int, String, String) -> Unit,
              private val ready: (Int, String) -> Boolean, private val fade: (Float) -> Unit,
              private val sync: (Int, Boolean) -> Unit) {
    var on = false
        private set
    private var live = -1
    private var next: String? = null
    private var mixStart = 0L
    private var mixMs = 0.0
    private var mixing = false
    private var pending = false // MIX pressed, or automix near the end: waiting for the bar line
    private var once = false
    private var style = 0
    private var turns = 0
    private var lastPhase = 1.0
    val busy get() = mixing || pending
    private var marks = DoubleArray(2)
    private var marksFor = ""
    private fun sectionsOf(d: Int): DoubleArray {
        val g = Native.grid(d)
        val key = "$d ${g[0]} ${g[1]} ${g[2]}"
        if (key != marksFor) { marksFor = key; marks = Native.sections(d) }
        return marks
    }

    private fun take(d: Int): Boolean {
        val item = Queue.get(a).firstOrNull() ?: return false
        Queue.set(a, Queue.get(a).drop(1))
        next = item.uri
        load(d, item.uri, item.title)
        return true
    }
    private fun neutral(d: Int) {
        Native.set(d, 3, 1f); Native.set(d, 6, 0f); Native.set(d, 11, 0f); Native.set(d, 28, 0f)
    }
    private fun stop() {
        if (mixing) { neutral(0); neutral(1) }
        on = false; mixing = false; pending = false; once = false; live = -1; next = null
    }

    /** Mix from the playing deck to the other one. Returns a reason if it cannot. */
    fun mixNow(chosen: Int? = null): String? {
        if (busy) return "Already mixing"
        val d = (0..1).firstOrNull { Native.playing(it) } ?: return "Play a song first"
        val other = 1 - d
        if (Native.playing(other)) return "Stop the other deck first"
        next = null
        if (!ready(other, "")) { if (!take(other)) return "Load a song on the other deck" } else next = ""
        live = d; style = chosen ?: (turns++ % STYLES.size); once = !on; pending = true; lastPhase = 1.0
        return null
    }

    /** Called ten times a second. */
    fun step() {
        if (!on && !busy) return
        if (live < 0) {
            val playing = (0..1).firstOrNull { Native.playing(it) }
            val uri = next
            if (playing != null) { live = playing; next = null }
            else if (uri == null) { if (!take(0)) stop() }
            else if (ready(0, uri)) { fade(0f); Native.set(0, 0, 1f); live = 0; next = null }
            return
        }
        val other = 1 - live
        if (mixing) { blend(other); return }
        if (!Native.playing(live)) {
            if (Native.playing(other)) { live = other; next = null }
            if (once) stop() else pending = false
            return
        }
        val g = Native.grid(live)
        val rate = Native.rate(live).toDouble()
        var remaining = (g[2] - Native.seconds(live)) / rate
        val beats = if (style == 0 || style == 2) 32 else 16
        val length = if (g[0] > 0) beats * 60 / (g[0] * rate) else 12.0
        // Automix centres the blend where the song winds down, once it is nearly fully loaded.
        if (on && !once && g[2] - Native.seconds(live) < 90) {
            val end = minOf(g[2], sectionsOf(live)[1] + length * rate / 2)
            remaining = (end - Native.seconds(live)) / rate
        }
        val uri = next
        if (uri == null) {
            if (!pending && remaining < length + 20 && !Native.playing(other)) { style = turns++ % STYLES.size; take(other) }
            return
        }
        if (!pending && remaining > length + 3) return
        pending = true
        if (!ready(other, uri)) { if (remaining < 3) { next = null; pending = false }; return }
        // Start on the first beat of a bar.
        val bar = if (g[0] > 0) 240 / g[0] else 0.0
        val x = if (bar > 0) (Native.seconds(live) - g[1]) / bar else 0.0
        val phase = x - kotlin.math.floor(x)
        val onTheOne = bar == 0.0 || phase < lastPhase && lastPhase < 1.0
        lastPhase = phase
        if (!onTheOne && remaining > length) return
        fade(if (live == 0) 0f else 1f)
        val og = Native.grid(other)
        if (og[2] > 0 && Native.seconds(other) < 0.05) { // untouched song: skip silence at the front
            val intro = Native.sections(other)[0]
            if (intro > 0.5) Native.set(other, 8, (intro * Native.length(other) / og[2]).toFloat())
        }
        Native.set(other, 3, 0f)
        sync(other, true)
        Native.set(other, 0, 1f)
        mixStart = SystemClock.elapsedRealtime(); mixMs = maxOf(3.0, minOf(length, remaining)) * 1000
        pending = false; mixing = true
    }

    private fun blend(other: Int) {
        val p = ((SystemClock.elapsedRealtime() - mixStart) / mixMs).toFloat().coerceIn(0f, 1f)
        fade(if (live == 0) p else 1 - p)
        if (p >= 0.5f) { Native.set(other, 3, 1f); Native.set(live, 3, 0f) } // swap the bass halfway
        when (style) {
            1 -> if (p >= 0.6f) Native.set(live, 11, 0.6f)                               // echo out
            2 -> Native.set(live, 6, maxOf(0f, p - 0.3f))                                 // filter out
            3 -> if (p >= 0.5f) { val size = if (p < 0.8f) 4f else 1f                     // loop out
                     if (size != looped) { Native.set(live, 10, size); looped = size } }
            4 -> Native.set(live, 28, if (p > 0.75f && p < 0.9f) 2f else 0f)              // scratch out
        }
        if (p >= 1f || !Native.playing(live)) {
            Native.set(live, 0, 0f); Native.set(live, 10, 0f); neutral(0); neutral(1); looped = 0f
            sync(other, false) // glide the new song back to its own tempo
            fade(if (other == 0) 0f else 1f)
            live = other; mixing = false; next = null
            if (once) { once = false; live = -1 }
        }
    }
    private var looped = 0f

    fun show() {
        val list = Queue.get(a)
        val rows = list.map { val t = Queue.bpm(a, it.uri); (if (t > 0) "%.1f".format(t) else "—") + "   " + it.title }
        AlertDialog.Builder(a).setTitle("Automix: ${list.size} up next")
            .setItems(rows.toTypedArray()) { _, i -> edit(i) }
            .setPositiveButton(if (on) "STOP" else "START") { _, _ -> if (on) stop() else { on = true; live = -1; next = null } }
            .setNeutralButton("SORT BY BPM") { _, _ ->
                val d = (0..1).firstOrNull { Native.playing(it) }
                val from = if (d == null) 0f else (Native.grid(d)[0] * Native.rate(d)).toFloat()
                Queue.set(a, Queue.sorted(a, Queue.get(a), from)); show() }
            .setNegativeButton("Close", null).show()
    }

    private fun edit(i: Int) {
        AlertDialog.Builder(a).setItems(arrayOf("Move up", "Move down", "Play next", "Remove")) { _, k ->
            val list = Queue.get(a).toMutableList()
            if (i < list.size) {
                val item = list.removeAt(i)
                when (k) { 0 -> list.add(maxOf(0, i - 1), item); 1 -> list.add(minOf(list.size, i + 1), item) }
                // Play next: everything after it follows on from its tempo.
                val order = if (k == 2) listOf(item) + Queue.sorted(a, list, Queue.bpm(a, item.uri)) else list
                Queue.set(a, order)
            }
            show()
        }.show()
    }
}
