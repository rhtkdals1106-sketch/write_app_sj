package com.sj.writeapp

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {
    private lateinit var ink: InkView
    private val d by lazy { resources.displayMetrics.density }
    private val accent = Color.parseColor("#1f5fd6")
    private val sel = Color.parseColor("#e8eefc")
    private val line = Color.parseColor("#e3e6ea")

    private fun px(v: Float) = (v * d).toInt()

    private fun btn(label: String, onClick: () -> Unit) = TextView(this).apply {
        text = label; textSize = 15f; gravity = Gravity.CENTER
        setTextColor(Color.parseColor("#16181c"))
        minWidth = px(44f); minHeight = px(44f)
        setPadding(px(10f), 0, px(10f), 0)
        isClickable = true; setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, px(44f)).apply { marginEnd = px(4f) }
        mark(this, false)
    }

    private fun mark(v: View, on: Boolean) {
        v.background = GradientDrawable().apply {
            cornerRadius = 10 * d
            setColor(if (on) sel else Color.TRANSPARENT)
            setStroke(px(1f), if (on) accent else Color.TRANSPARENT)
        }
    }

    private fun sep() = View(this).apply {
        setBackgroundColor(line)
        layoutParams = LinearLayout.LayoutParams(px(1f), px(28f)).apply { marginStart = px(4f); marginEnd = px(8f) }
    }

    private fun swatch(c: Int, w: Float, h: Float) = GradientDrawable().apply {
        if (w == h) shape = GradientDrawable.OVAL else cornerRadius = 4 * d
        setColor(c); setSize(px(w), px(h))
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.statusBarColor = Color.WHITE
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR

        ink = InkView(this)
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.WHITE); setPadding(px(10f), px(6f), px(10f), px(6f))
        }

        val pen = btn("펜") { ink.eraserTool = false }
        val eraser = btn("지우개") { ink.eraserTool = true }
        ink.onToolChanged = { e -> mark(pen, !e); mark(eraser, e) }
        mark(pen, true)
        bar.addView(pen); bar.addView(eraser); bar.addView(sep())

        val colors = listOf("#16181c", "#1f5fd6", "#d62828").map { Color.parseColor(it) }
        val colorBtns = ArrayList<TextView>()
        colors.forEachIndexed { i, c ->
            val v = btn("") {}
            v.setCompoundDrawablesRelativeWithIntrinsicBounds(swatch(c, 20f, 20f), null, null, null)
            v.setOnClickListener { ink.color = c; colorBtns.forEach { mark(it, it === v) }; ink.eraserTool = false }
            colorBtns.add(v); bar.addView(v); mark(v, i == 0)
        }
        bar.addView(sep())

        val sizes = listOf(2f, 3.5f, 6f)
        val sizeBtns = ArrayList<TextView>()
        sizes.forEachIndexed { i, s ->
            val v = btn("") {}
            v.setCompoundDrawablesRelativeWithIntrinsicBounds(swatch(Color.parseColor("#16181c"), 22f, s * 1.3f + 0.01f), null, null, null)
            v.setOnClickListener { ink.size = s; sizeBtns.forEach { mark(it, it === v) }; ink.eraserTool = false }
            sizeBtns.add(v); bar.addView(v); mark(v, i == 1)
        }
        bar.addView(sep())

        val undo = btn("↶") { ink.undo() }
        val redo = btn("↷") { ink.redo() }
        val clear = btn("전체 지우기") { ink.clearAll() }
        undo.textSize = 22f; redo.textSize = 22f
        bar.addView(undo); bar.addView(redo); bar.addView(clear); bar.addView(sep())

        lateinit var finger: TextView
        finger = btn("손가락으로 쓰기") { ink.fingerDraw = !ink.fingerDraw; mark(finger, ink.fingerDraw) }
        bar.addView(finger)

        val info = TextView(this).apply {
            textSize = 12f; setTextColor(Color.parseColor("#80000000"))
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        }
        bar.addView(info)
        ink.onDiag = { info.text = it }

        fun upd() {
            undo.isEnabled = ink.canUndo; undo.alpha = if (ink.canUndo) 1f else .35f
            redo.isEnabled = ink.canRedo; redo.alpha = if (ink.canRedo) 1f else .35f
            clear.isEnabled = ink.hasInk; clear.alpha = if (ink.hasInk) 1f else .35f
        }
        ink.onStateChanged = { upd() }
        upd()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            setBackgroundColor(Color.WHITE)
            addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(View(this@MainActivity).apply { setBackgroundColor(line) }, LinearLayout.LayoutParams(MATCH_PARENT, px(1f)))
            addView(FrameLayout(this@MainActivity).apply { addView(ink, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)) },
                LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        }
        setContentView(root)
    }
}
