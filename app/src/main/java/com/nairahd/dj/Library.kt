package com.nairahd.dj

import android.app.Activity
import android.app.AlertDialog
import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import android.text.Editable
import android.text.TextWatcher
import android.widget.*
import kotlin.concurrent.thread

data class Song(val uri: String, val title: String, val artist: String, val album: String)

object Library {
    fun show(a: Activity, deck: Int, browse: () -> Unit, load: (Uri, String) -> Unit) {
        val prefs = a.getSharedPreferences("library", Context.MODE_PRIVATE)
        fun saved(key: String) = prefs.getString(key, "")!!.split("\n").filter { it.isNotEmpty() }
        fun save(key: String, list: List<String>) = prefs.edit().putString(key, list.joinToString("\n")).apply()
        val tabs = listOf("All songs", "Favourites", "Recent", "Playlist")
        var mode = 0
        var all = listOf<Song>()
        var shown = listOf<Song>()
        val adapter = ArrayAdapter<String>(a, android.R.layout.simple_list_item_1, mutableListOf<String>())
        val search = EditText(a).apply { hint = "Search title, artist or album"; setSingleLine() }
        val tab = Button(a).apply { text = tabs[0] }
        val list = ListView(a).apply { this.adapter = adapter }
        fun refresh() {
            val byUri = all.associateBy { it.uri }
            val base = when (mode) {
                0 -> all
                1 -> saved("favourites").mapNotNull { byUri[it] }
                2 -> saved("recent").mapNotNull { byUri[it] }
                else -> saved("playlist").mapNotNull { byUri[it] }
            }
            val q = search.text.toString().trim()
            shown = base.filter { "${it.title} ${it.artist} ${it.album}".contains(q, true) }
            adapter.clear()
            adapter.addAll(shown.map { "${it.title}\n${it.artist} · ${it.album}" })
        }
        tab.setOnClickListener { mode = (mode + 1) % tabs.size; tab.text = tabs[mode]; refresh() }
        search.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable) = refresh()
            override fun beforeTextChanged(s: CharSequence, x: Int, y: Int, z: Int) {}
            override fun onTextChanged(s: CharSequence, x: Int, y: Int, z: Int) {}
        })
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; addView(search); addView(tab); addView(list) }
        val dialog = AlertDialog.Builder(a).setTitle("Load to deck ${"AB"[deck]}").setView(box)
            .setNeutralButton("Browse files") { _, _ -> browse() }.setNegativeButton("Close", null).create()
        list.setOnItemClickListener { _, _, i, _ ->
            val song = shown[i]
            save("recent", (listOf(song.uri) + (saved("recent") - song.uri)).take(30))
            load(Uri.parse(song.uri), "${song.title} · ${song.artist}")
            dialog.dismiss()
        }
        list.setOnItemLongClickListener { _, _, i, _ ->
            val uri = shown[i].uri
            val keys = listOf("favourites", "playlist")
            val names = keys.map { (if (uri in saved(it)) "Remove from " else "Add to ") + it }
            AlertDialog.Builder(a).setItems(names.toTypedArray()) { _, k ->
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
            a.contentResolver.query(base, arrayOf("_id", "title", "artist", "album"), "is_music != 0", null, "title COLLATE NOCASE")?.use { c ->
                while (c.moveToNext()) found.add(Song(ContentUris.withAppendedId(base, c.getLong(0)).toString(),
                    c.getString(1) ?: "Unknown", c.getString(2) ?: "Unknown", c.getString(3) ?: "Unknown"))
            }
            a.runOnUiThread { all = found; refresh() }
        }
    }
}
