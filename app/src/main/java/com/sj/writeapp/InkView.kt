package com.sj.writeapp

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.os.Build
import android.view.MotionEvent
import android.view.MotionPredictor
import android.view.View
import kotlin.math.pow

class Stroke(val color: Int, val size: Float) {
    var xs = FloatArray(256); var ys = FloatArray(256); var ps = FloatArray(256)
    var n = 0
    fun add(x: Float, y: Float, p: Float) {
        if (n == xs.size) { xs = xs.copyOf(n * 2); ys = ys.copyOf(n * 2); ps = ps.copyOf(n * 2) }
        xs[n] = x; ys[n] = y; ps[n] = p; n++
    }
}

/** 실행취소 단위: 획 추가 또는 (위치, 획) 목록 삭제 */
sealed class Action {
    class Add(val s: Stroke) : Action()
    class Remove(val r: List<Pair<Int, Stroke>>) : Action()
}

class InkView(ctx: Context) : View(ctx) {
    private val d = resources.displayMetrics.density
    var color = Color.parseColor("#16181c")
    var size = 3.5f
    var eraserTool = false
        set(v) { field = v; onToolChanged?.invoke(v) }
    var fingerDraw = false
    var onToolChanged: ((Boolean) -> Unit)? = null
    var onStateChanged: (() -> Unit)? = null
    var onDiag: ((String) -> Unit)? = null

    private val strokes = ArrayList<Stroke>()
    private val undoS = ArrayList<Action>()
    private val redoS = ArrayList<Action>()

    private var bmp: Bitmap? = null
    private var bmpCanvas: Canvas? = null

    private var cur: Stroke? = null
    private var erasing: ArrayList<Pair<Int, Stroke>>? = null
    private var activeId = -1

    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val linePaint = Paint().apply { color = Color.parseColor("#dfe6f0"); strokeWidth = 1f * d }
    private val path = Path()

    private val predictor: MotionPredictor? =
        if (Build.VERSION.SDK_INT >= 34) MotionPredictor(ctx) else null
    private var predX = FloatArray(0); private var predY = FloatArray(0); private var predN = 0

    // 버튼을 누른 채 펜을 띄워 두면 그동안 지우개로 표시
    private var hoverBtn = false
    private var prevTool = false

    val canUndo get() = undoS.isNotEmpty()
    val canRedo get() = redoS.isNotEmpty()
    val hasInk get() = strokes.isNotEmpty()

    private fun widthOf(s: Stroke, p: Float) = s.size * d * (0.25f + 1.5f * p.coerceIn(0f, 1f).pow(0.8f))

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        if (w <= 0 || h <= 0) return
        bmp?.recycle()
        bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { bmpCanvas = Canvas(it) }
        redrawAll()
    }

    // ---------- 그리기 ----------
    private fun seg(c: Canvas, s: Stroke, i: Int) {
        ink.color = s.color
        val x = s.xs; val y = s.ys
        if (i == 1) {
            ink.strokeWidth = widthOf(s, s.ps[0])
            c.drawLine(x[0], y[0], (x[0] + x[1]) / 2, (y[0] + y[1]) / 2, ink); return
        }
        ink.strokeWidth = widthOf(s, s.ps[i - 1])
        path.rewind()
        path.moveTo((x[i - 2] + x[i - 1]) / 2, (y[i - 2] + y[i - 1]) / 2)
        path.quadTo(x[i - 1], y[i - 1], (x[i - 1] + x[i]) / 2, (y[i - 1] + y[i]) / 2)
        c.drawPath(path, ink)
    }

    private fun tail(c: Canvas, s: Stroke) {
        val n = s.n
        if (n == 1) {
            dot.color = s.color
            c.drawCircle(s.xs[0], s.ys[0], widthOf(s, s.ps[0]) / 2, dot); return
        }
        ink.color = s.color; ink.strokeWidth = widthOf(s, s.ps[n - 1])
        c.drawLine((s.xs[n - 2] + s.xs[n - 1]) / 2, (s.ys[n - 2] + s.ys[n - 1]) / 2, s.xs[n - 1], s.ys[n - 1], ink)
    }

    private fun drawStroke(c: Canvas, s: Stroke) {
        for (i in 1 until s.n) seg(c, s, i)
        tail(c, s)
    }

    private fun redrawAll() {
        val c = bmpCanvas ?: return
        c.drawColor(Color.TRANSPARENT, android.graphics.PorterDuff.Mode.CLEAR)
        for (s in strokes) drawStroke(c, s)
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        c.drawColor(Color.WHITE)
        val gap = 36f * d
        var yy = gap
        while (yy < height) { c.drawLine(0f, yy, width.toFloat(), yy, linePaint); yy += gap }
        bmp?.let { c.drawBitmap(it, 0f, 0f, null) }
        val s = cur ?: return
        // 진행 중인 획은 비트맵이 아닌 화면에 바로 그려 지연을 줄임
        drawStroke(c, s)
        if (predN > 0 && s.n > 0) {
            ink.color = s.color; ink.strokeWidth = widthOf(s, s.ps[s.n - 1])
            path.rewind(); path.moveTo(s.xs[s.n - 1], s.ys[s.n - 1])
            for (k in 0 until predN) path.lineTo(predX[k], predY[k])
            c.drawPath(path, ink)
        }
    }

    // ---------- 실행취소 ----------
    private fun push(a: Action) { undoS.add(a); redoS.clear(); onStateChanged?.invoke() }

    private fun apply(a: Action, rev: Boolean) {
        when (a) {
            is Action.Add -> if (rev) strokes.remove(a.s) else strokes.add(a.s)
            is Action.Remove -> if (rev) {
                for (k in a.r.indices.reversed()) strokes.add(a.r[k].first, a.r[k].second)
            } else {
                for ((i, _) in a.r) strokes.removeAt(i)
            }
        }
        redrawAll()
    }

    fun undo() { val a = undoS.removeLastOrNull() ?: return; apply(a, true); redoS.add(a); onStateChanged?.invoke() }
    fun redo() { val a = redoS.removeLastOrNull() ?: return; apply(a, false); undoS.add(a); onStateChanged?.invoke() }
    fun clearAll() {
        if (strokes.isEmpty()) return
        val r = strokes.mapIndexed { i, s -> i to s }.reversed()
        val a = Action.Remove(r); apply(a, false); push(a)
    }

    // ---------- 지우개 ----------
    private fun eraseAt(x: Float, y: Float) {
        val list = erasing ?: return
        var hit = false
        for (i in strokes.indices.reversed()) {
            val s = strokes[i]
            val rr = (12f + s.size) * d
            val r2 = rr * rr
            for (k in 0 until s.n) {
                val dx = s.xs[k] - x; val dy = s.ys[k] - y
                if (dx * dx + dy * dy < r2) { list.add(i to s); strokes.removeAt(i); hit = true; break }
            }
        }
        if (hit) redrawAll()
    }

    // ---------- 입력 ----------
    private fun isPen(e: MotionEvent, i: Int): Boolean {
        val t = e.getToolType(i)
        return t == MotionEvent.TOOL_TYPE_STYLUS || t == MotionEvent.TOOL_TYPE_ERASER
    }

    /** S Pen 옆 버튼(또는 지우개 끝)이 눌렸는지 */
    private fun btn(e: MotionEvent, i: Int): Boolean {
        if (e.getToolType(i) == MotionEvent.TOOL_TYPE_ERASER) return true
        val b = e.buttonState
        if (b and (MotionEvent.BUTTON_STYLUS_PRIMARY or MotionEvent.BUTTON_STYLUS_SECONDARY or MotionEvent.BUTTON_SECONDARY) != 0) return true
        return e.actionMasked in 211..214 // 삼성 S Pen 전용 동작 코드(버튼 누른 채 터치)
    }

    private fun diag(e: MotionEvent) {
        val tt = when (e.getToolType(0)) {
            MotionEvent.TOOL_TYPE_STYLUS -> "pen"; MotionEvent.TOOL_TYPE_ERASER -> "eraser"
            MotionEvent.TOOL_TYPE_FINGER -> "finger"; else -> "etc"
        }
        onDiag?.invoke("$tt a${e.actionMasked} b${e.buttonState}  필압 %.2f".format(e.getPressure(0)))
    }

    /** 삼성 전용 코드(211~214)를 일반 동작으로 바꿈 */
    private fun act(e: MotionEvent) = when (e.actionMasked) {
        211 -> MotionEvent.ACTION_DOWN; 212 -> MotionEvent.ACTION_UP
        213 -> MotionEvent.ACTION_MOVE; 214 -> MotionEvent.ACTION_CANCEL
        else -> e.actionMasked
    }

    override fun onGenericMotionEvent(e: MotionEvent): Boolean {
        if (e.isFromSource(android.view.InputDevice.SOURCE_STYLUS) || isPen(e, 0)) {
            diag(e)
            if (activeId == -1 && (e.actionMasked == MotionEvent.ACTION_HOVER_MOVE || e.actionMasked == MotionEvent.ACTION_HOVER_ENTER)) {
                val b = btn(e, 0)
                if (b && !hoverBtn) { prevTool = eraserTool; eraserTool = true }
                else if (!b && hoverBtn) eraserTool = prevTool
                hoverBtn = b
            }
            return true
        }
        return super.onGenericMotionEvent(e)
    }

    private var tapId = -1; private var tapX = 0f; private var tapY = 0f; private var tapT = 0L; private var tapMulti = false

    private fun allowed(e: MotionEvent, i: Int): Boolean {
        val t = e.getToolType(i)
        return isPen(e, i) || t == MotionEvent.TOOL_TYPE_MOUSE || (fingerDraw && t == MotionEvent.TOOL_TYPE_FINGER)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (isPen(e, 0)) diag(e)
        val a = act(e)
        when (a) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val i = if (a == MotionEvent.ACTION_DOWN) 0 else e.actionIndex
                if (activeId == -1 && allowed(e, i)) {
                    activeId = e.getPointerId(i)
                    requestUnbufferedDispatch(e)
                    predictor?.record(e)
                    val x = e.getX(i); val y = e.getY(i); val p = pressure(e, i)
                    if (eraserTool || btn(e, i)) { erasing = ArrayList(); eraseAt(x, y) }
                    else { cur = Stroke(color, size).also { it.add(x, y, p) }; invalidate() }
                } else if (!fingerDraw && e.getToolType(i) == MotionEvent.TOOL_TYPE_FINGER) {
                    if (a == MotionEvent.ACTION_DOWN) { tapId = e.getPointerId(i); tapX = e.getX(i); tapY = e.getY(i); tapT = e.eventTime; tapMulti = false }
                    else tapMulti = true
                }
            }
            MotionEvent.ACTION_MOVE -> {
                val i = e.findPointerIndex(activeId)
                if (i < 0) return true
                predictor?.record(e)
                if (erasing == null && cur != null && btn(e, i)) {
                    // 쓰는 도중 버튼을 누르면 그 자리에서 지우개로 전환
                    val s = cur!!
                    if (s.n >= 4) { strokes.add(s); bmpCanvas?.let { drawStroke(it, s) }; push(Action.Add(s)) }
                    cur = null; erasing = ArrayList(); predN = 0; invalidate()
                }
                if (erasing != null) {
                    for (h in 0 until e.historySize) eraseAt(e.getHistoricalX(i, h), e.getHistoricalY(i, h))
                    eraseAt(e.getX(i), e.getY(i)); return true
                }
                val s = cur ?: return true
                for (h in 0 until e.historySize) addPt(s, e.getHistoricalX(i, h), e.getHistoricalY(i, h), e.getHistoricalPressure(i, h), e.getToolType(i))
                addPt(s, e.getX(i), e.getY(i), e.getPressure(i), e.getToolType(i))
                predict(i)
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> {
                val i = if (a == MotionEvent.ACTION_POINTER_UP) e.actionIndex else 0
                val id = e.getPointerId(i)
                if (id == activeId) finish()
                else if (a == MotionEvent.ACTION_UP && id == tapId && !tapMulti && activeId == -1) {
                    val dx = e.getX(i) - tapX; val dy = e.getY(i) - tapY
                    if (e.eventTime - tapT < 250 && dx * dx + dy * dy < 100 * d * d) eraserTool = !eraserTool
                }
                if (a != MotionEvent.ACTION_POINTER_UP) { tapId = -1; if (activeId != -1) finish() }
            }
        }
        return true
    }

    private fun finish() {
        activeId = -1; predN = 0
        erasing?.let { if (it.isNotEmpty()) push(Action.Remove(it)); erasing = null; onStateChanged?.invoke(); return }
        val s = cur ?: return
        cur = null
        strokes.add(s); bmpCanvas?.let { drawStroke(it, s) }
        push(Action.Add(s)); invalidate()
    }

    private fun pressure(e: MotionEvent, i: Int): Float =
        if (isPen(e, i)) e.getPressure(i).let { if (it > 0f) it else 0.05f } else 0.5f

    private fun addPt(s: Stroke, x: Float, y: Float, raw: Float, tool: Int) {
        val lx = s.xs[s.n - 1]; val ly = s.ys[s.n - 1]
        if ((x - lx) * (x - lx) + (y - ly) * (y - ly) < 0.25f) return
        val r = if (tool == MotionEvent.TOOL_TYPE_STYLUS || tool == MotionEvent.TOOL_TYPE_ERASER) (if (raw > 0f) raw else 0.05f) else 0.5f
        val last = s.ps[s.n - 1]
        s.add(x, y, last + (r - last) * 0.5f) // 가벼운 필압 보정
    }

    private fun predict(i: Int) {
        predN = 0
        val p = predictor ?: return
        if (Build.VERSION.SDK_INT < 34) return
        val pe = try { p.predict(System.nanoTime()) } catch (_: Exception) { null } ?: return
        val k = pe.findPointerIndex(activeId).let { if (it < 0) 0 else it }
        val cnt = pe.historySize + 1
        if (predX.size < cnt) { predX = FloatArray(cnt); predY = FloatArray(cnt) }
        for (h in 0 until pe.historySize) { predX[predN] = pe.getHistoricalX(k, h); predY[predN] = pe.getHistoricalY(k, h); predN++ }
        predX[predN] = pe.getX(k); predY[predN] = pe.getY(k); predN++
        pe.recycle()
    }
}
