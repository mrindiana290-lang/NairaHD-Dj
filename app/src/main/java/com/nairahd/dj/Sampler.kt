package com.nairahd.dj

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.MotionEvent
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File

/** 8 sample pads. Tap to play; EDIT then tap to grab, tune or clear. */
fun samplerPanel(c: Context): LinearLayout {
    val root = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
    val semi = IntArray(8)
    val used = BooleanArray(8)
    val pads = List(8) { TextView(c).apply { gravity = Gravity.CENTER; textSize = 11f; setTextColor(Color.WHITE) } }
    var editing = false
    fun file(i: Int) = File(c.filesDir, "pad$i.pcm").path
    fun draw(i: Int) {
        pads[i].text = if (!used[i]) "${i + 1}\nempty" else "${i + 1}\n%+d".format(semi[i])
        pads[i].setBackgroundColor(if (used[i]) 0xFF5B3FA8.toInt() else 0xFF2A2A30.toInt())
    }
    fun store(i: Int) { used[i] = true; Native.savePad(i, file(i)); draw(i) }
    fun tune(i: Int, v: Int) { semi[i] = v.coerceIn(-12, 12); Native.tunePad(i, semi[i]); store(i) }
    fun edit(i: Int) {
        val items = arrayOf("Grab from deck A", "Grab from deck B", "Pitch up", "Pitch down", "Spread as notes on all pads", "Clear")
        AlertDialog.Builder(c).setTitle("Pad ${i + 1}").setItems(items) { _, k ->
            if ((k == 0 || k == 1) && Native.grabPad(i, k)) { semi[i] = 0; store(i) }
            if (k == 2 && used[i]) tune(i, semi[i] + 1)
            if (k == 3 && used[i]) tune(i, semi[i] - 1)
            if (k == 4 && used[i]) {
                val scale = intArrayOf(0, 2, 4, 5, 7, 9, 11, 12) // major scale
                for (n in 0..7) if (n != i) { Native.copyPad(i, n, scale[n]); semi[n] = scale[n]; store(n) }
                tune(i, scale[i])
            }
            if (k == 5) { Native.clearPad(i); File(file(i)).delete(); used[i] = false; semi[i] = 0; draw(i) }
        }.show()
    }
    for (i in 0..7) {
        val saved = Native.restorePad(i, file(i))
        if (saved > -100) { used[i] = true; semi[i] = saved }
        draw(i)
        pads[i].setOnTouchListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_DOWN) { if (editing || !used[i]) edit(i) else Native.hitPad(i) }
            true
        }
    }
    val margin = { LinearLayout.LayoutParams(0, -1, 1f).apply { setMargins(3, 3, 3, 3) } }
    for (r in 0..3) {
        val line = LinearLayout(c)
        line.addView(pads[r * 2], margin()); line.addView(pads[r * 2 + 1], margin())
        root.addView(line, LinearLayout.LayoutParams(-1, 0, 1f))
    }
    val toggle = TextView(c).apply { text = "EDIT: OFF"; gravity = Gravity.CENTER; textSize = 11f; setTextColor(Color.LTGRAY) }
    toggle.setOnClickListener { editing = !editing; toggle.text = if (editing) "EDIT: ON" else "EDIT: OFF" }
    root.addView(toggle, LinearLayout.LayoutParams(-1, 0, 0.6f))
    return root
}
