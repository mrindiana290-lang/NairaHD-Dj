package com.nairahd.dj

import android.app.Activity
import android.app.Dialog
import android.content.ContentUris
import android.content.Context
import android.graphics.Color
import android.net.Uri
import android.provider.MediaStore
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.*
import kotlin.concurrent.thread

data class Song(val uri: String, val title: String, val artist: String, val folder: String,
                val added: Long, val millis: Long)

object Library {
    private var folder = "All songs"
    private var sort = 0
    private var ascending = true

    fun show(a: Activity, deck: Int, browse: () -> Unit, load: (Uri, String) -> Unit) {
        val prefs = a.getSharedPreferences("library", Context.MODE_PRIVATE)
        val bpms = a.getSharedPreferences("bpm", Context.MODE_PRIVATE)
        fun saved(key: String) = prefs.getString(key, "")!!.split("\n").filter { it.isNotEmpty() }
        fun save(key: String, list: List<String>) = prefs.edit().putString(key, list.joinToString("\n")).apply()
        val virtual = listOf("All songs", "Favourites", "Recent", "Playlist")
        val sorts = listOf("TITLE", "BPM", "DATE", "LENGTH")
        var all = listOf<Song>()
        var shown = listOf<Song>()
        var folders = virtual
        fun adapter() = ArrayAdapter<String>(a, android.R.layout.simple_list_item_1, mutableListOf<String>())
        val songRows = adapter()
        val folderRows = adapter()
        val songs = ListView(a).apply { adapter = songRows }
        val tree = ListView(a).apply { adapter = folderRows }
        val search = EditText(a).apply { hint = "Search"; setSingleLine(); setTextColor(Color.WHITE) }
        val buttons = sorts.map { Button(a).apply { text = it } }
        fun bpm(s: Song) = bpms.getFloat(s.uri, 0f)
        fun refresh() {
            val byUri = all.associateBy { it.uri }
            val base = when (folder) {
                "All songs" -> all
                "Favourites" -> saved("favourites").mapNotNull { byUri[it] }
                "Recent" -> saved("recent").mapNotNull { byUri[it] }
                "Playlist" -> saved("playlist").mapNotNull { byUri[it] }
                else -> all.filter { it.folder == folder }
            }
            val q = search.text.toString().trim()
            val order: Comparator<Song> = when (sort) {
                1 -> compareBy<Song> { bpm(it) }
                2 -> compareBy<Song> { it.added }
                3 -> compareBy<Song> { it.millis }
                else -> compareBy<Song> { it.title.lowercase() }
            }
            val found = base.filter { "${it.title} ${it.artist}".contains(q, true) }.sortedWith(order)
            shown = if (ascending) found else found.reversed()
            songRows.clear()
            songRows.addAll(shown.map {
                val s = it.millis / 1000
                val tempo = if (bpm(it) > 0) "%.1f".format(bpm(it)) else "—"
                val time = "%d:%02d".format(s / 60, s % 60)
                "${it.title}\n${it.artist}   ·   $tempo BPM   ·   $time"
            })
            buttons.forEachIndexed { i, b -> b.text = if (i == sort) sorts[i] + (if (ascending) " ▲" else " ▼") else sorts[i] }
        }
        buttons.forEachIndexed { i, b -> b.setOnClickListener {
            if (sort == i) ascending = !ascending else { sort = i; ascending = true }
            refresh() } }
        search.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable) = refresh()
            override fun beforeTextChanged(s: CharSequence, x: Int, y: Int, z: Int) {}
            override fun onTextChanged(s: CharSequence, x: Int, y: Int, z: Int) {}
        })
        val dialog = Dialog(a, android.R.style.Theme_Material_NoActionBar_Fullscreen)
        val top = LinearLayout(a)
        top.addView(search, LinearLayout.LayoutParams(0, -2, 2f))
        buttons.forEach { top.addView(it, LinearLayout.LayoutParams(0, -2, 1f)) }
        top.addView(Button(a).apply { text = "ANALYSE"; setOnClickListener {
            if (android.os.Build.VERSION.SDK_INT >= 33) a.requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 50)
            AnalyseService.add(a, shown.map { it.uri })
            Toast.makeText(a, "Analysing ${shown.size} listed songs. You can keep mixing.", Toast.LENGTH_LONG).show() } })
        top.addView(Button(a).apply { text = "AUTOMIX"; setOnClickListener {
            val d = (0..1).firstOrNull { Native.playing(it) }
            val from = if (d == null) 0f else (Native.grid(d)[0] * Native.rate(d)).toFloat()
            val items = shown.filter { Queue.bpm(a, it.uri) > 0 }.map { Item(it.uri, it.title.replace('\n', ' ')) }
            Queue.set(a, Queue.sorted(a, items, from))
            Toast.makeText(a, "${items.size} analysed songs queued. Tap AUTO to start.", Toast.LENGTH_LONG).show()
            dialog.dismiss() } })
        top.addView(Button(a).apply { text = "FILES"; setOnClickListener { dialog.dismiss(); browse() } })
        top.addView(Button(a).apply { text = "✕"; setOnClickListener { dialog.dismiss() } })
        val lists = LinearLayout(a)
        lists.addView(tree, LinearLayout.LayoutParams(0, -1, 1f))
        lists.addView(songs, LinearLayout.LayoutParams(0, -1, 2.6f))
        dialog.setContentView(LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(a).apply { text = "Load to deck ${"AB"[deck]}"; setTextColor(Color.LTGRAY); setPadding(24, 8, 0, 0) })
            addView(top)
            addView(lists, LinearLayout.LayoutParams(-1, 0, 1f))
        })
        tree.setOnItemClickListener { _: AdapterView<*>, _: View, i: Int, _: Long -> folder = folders[i]; refresh() }
        songs.setOnItemClickListener { _, _, i, _ ->
            val song = shown[i]
            save("recent", (listOf(song.uri) + (saved("recent") - song.uri)).take(30))
            dialog.dismiss()
            load(Uri.parse(song.uri), "${song.title} · ${song.artist}")
        }
        songs.setOnItemLongClickListener { _, _, i, _ ->
            val uri = shown[i].uri
            val keys = listOf("favourites", "playlist")
            val names = keys.map { (if (uri in saved(it)) "Remove from " else "Add to ") + it }
            android.app.AlertDialog.Builder(a).setItems((names + "Add to Automix").toTypedArray()) { _, k ->
                if (k == 2) { Queue.add(a, uri, shown[i].title); return@setItems }
                val old = saved(keys[k])
                save(keys[k], if (uri in old) old - uri else old + uri)
                refresh()
            }.show()
            true
        }
        dialog.show()
        thread {
            val found = mutableListOf<Song>()
            val base = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            val columns = arrayOf("_id", "title", "artist", "_data", "date_added", "duration")
            a.contentResolver.query(base, columns, "is_music != 0", null, null)?.use { c ->
                while (c.moveToNext()) found.add(Song(ContentUris.withAppendedId(base, c.getLong(0)).toString(),
                    c.getString(1) ?: "Unknown", c.getString(2) ?: "Unknown",
                    (c.getString(3) ?: "").substringBeforeLast('/').substringAfterLast('/'), c.getLong(4), c.getLong(5)))
            }
            a.runOnUiThread {
                all = found
                folders = virtual + found.map { it.folder }.filter { it.isNotEmpty() }.distinct().sorted()
                folderRows.clear(); folderRows.addAll(folders)
                refresh()
            }
        }
    }
}
