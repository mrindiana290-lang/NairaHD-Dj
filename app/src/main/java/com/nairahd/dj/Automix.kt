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

    private fun low(d: Int, v: Float) = Native.set(d, 3, v)
    private fun take(d: Int): Boolean {
        val item = Queue.get(a).firstOrNull() ?: return false
        Queue.set(a, Queue.get(a).drop(1))
        next = item.uri
        load(d, item.uri, item.title)
        return true
    }
    private fun stop() {
        if (mixing) { low(0, 1f); low(1, 1f) }
        on = false; mixing = false; live = -1; next = null
    }

    /** Called ten times a second. */
    fun step() {
        if (!on) return
        if (live < 0) {
            val playing = (0..1).firstOrNull { Native.playing(it) }
            val uri = next
            if (playing != null) { live = playing; next = null }
            else if (uri == null) { if (!take(0)) stop() }
            else if (ready(0, uri)) { fade(0f); Native.set(0, 0, 1f); live = 0; next = null }
            return
        }
        val other = 1 - live
        if (mixing) {
            val p = ((SystemClock.elapsedRealtime() - mixStart) / mixMs).toFloat().coerceIn(0f, 1f)
            fade(if (live == 0) p else 1 - p)
            if (p >= 0.5f) { low(other, 1f); low(live, 0f) } // swap the bass halfway
            if (p >= 1f || !Native.playing(live)) {
                Native.set(live, 0, 0f); low(0, 1f); low(1, 1f)
                sync(other, false) // glide the new song back to its own tempo
                fade(if (other == 0) 0f else 1f)
                live = other; mixing = false; next = null
            }
            return
        }
        if (!Native.playing(live)) { if (Native.playing(other)) { live = other; next = null }; return }
        val g = Native.grid(live)
        val rate = Native.rate(live).toDouble()
        val remaining = (g[2] - Native.seconds(live)) / rate
        val length = if (g[0] > 0) 32 * 60 / (g[0] * rate) else 15.0
        val uri = next
        if (uri == null) {
            if (remaining < length + 20 && !Native.playing(other)) take(other)
        } else if (remaining <= length && ready(other, uri)) {
            fade(if (live == 0) 0f else 1f)
            low(other, 0f)
            sync(other, true)
            Native.set(other, 0, 1f)
            mixStart = SystemClock.elapsedRealtime(); mixMs = maxOf(3.0, minOf(length, remaining)) * 1000; mixing = true
        } else if (remaining < 3) next = null // it failed to load: try the following song
    }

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
                when (k) { 0 -> list.add(maxOf(0, i - 1), item); 1 -> list.add(minOf(list.size, i + 1), item); 2 -> list.add(0, item) }
                Queue.set(a, list)
            }
            show()
        }.show()
    }
}
