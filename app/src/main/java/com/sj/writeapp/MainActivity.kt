package com.sj.writeapp

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.vision.digitalink.DigitalInkRecognition
import com.google.mlkit.vision.digitalink.DigitalInkRecognitionModel
import com.google.mlkit.vision.digitalink.DigitalInkRecognitionModelIdentifier
import com.google.mlkit.vision.digitalink.DigitalInkRecognizerOptions
import com.google.mlkit.vision.digitalink.Ink
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream

/**
 * 웹앱(https://rhtkdals1106-sketch.github.io/write-app-web/)을 그대로 띄우는 얇은 껍데기.
 * 웹에서 안 되는 것만 여기서 채운다: S Pen 옆 버튼, 손글씨 → 텍스트, 파일 저장, 구글 로그인.
 */
// 새 창으로 연 노트 창. 첫 창과 같은 화면을 쓰되 여러 개를 띄울 수 있다(분할 화면·팝업 창).
class WindowActivity : MainActivity()

open class MainActivity : Activity() {
    private val home = "https://rhtkdals1106-sketch.github.io/write-app-web/"
    private lateinit var web: WebView
    private var fileCb: ValueCallback<Array<Uri>>? = null
    private var authId = 0
    private var penBtn = false
    private val saves = HashMap<Int, Triple<String, String, ByteArrayOutputStream>>()

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val root = FrameLayout(this)
        root.setBackgroundColor(Color.parseColor("#f3f5f8"))
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        // 상태 표시줄·내비게이션 바·키보드에 가리지 않게 여백을 둔다
        root.setOnApplyWindowInsetsListener { v, i ->
            if (Build.VERSION.SDK_INT >= 30) {
                val s = i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                v.setPadding(s.left, s.top, s.right, s.bottom)
            } else {
                @Suppress("DEPRECATION")
                v.setPadding(i.systemWindowInsetLeft, i.systemWindowInsetTop, i.systemWindowInsetRight, i.systemWindowInsetBottom)
            }
            i
        }
        web = WebView(this)
        root.addView(web, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        setContentView(root)

        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            setSupportZoom(false)
            textZoom = 100
            allowFileAccess = false
            setSupportMultipleWindows(false)
        }
        web.overScrollMode = View.OVER_SCROLL_NEVER
        web.addJavascriptInterface(Bridge(), "SJNative")
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                val s = r.url.scheme
                if (s == "https" || s == "http") return false          // 앱 화면과 로그인 화면은 안에서 연다
                try { startActivity(Intent(Intent.ACTION_VIEW, r.url)) } catch (_: Exception) { }
                return true
            }
            override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse? {
                if (r.url.host != PDF_HOST) return null
                return try { pdfServe(r.url) } catch (e: Throwable) { resp(500, "text/plain", (e.message ?: "오류").toByteArray()) }
            }
            override fun onReceivedError(v: WebView, r: WebResourceRequest, e: WebResourceError) {
                if (!r.isForMainFrame) return
                v.loadDataWithBaseURL(null, OFFLINE, "text/html", "utf-8", null)
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(v: WebView, cb: ValueCallback<Array<Uri>>, p: FileChooserParams): Boolean {
                fileCb?.onReceiveValue(null)
                fileCb = cb
                return try { startActivityForResult(p.createIntent(), RC_FILE); true } catch (e: Exception) { fileCb = null; false }
            }
        }
        if (b != null) web.restoreState(b) else web.loadUrl(target(intent) ?: home)
    }

    private fun target(i: Intent?): String? = i?.data?.toString()?.takeIf { it.startsWith(home) }

    override fun onNewIntent(i: Intent) {
        super.onNewIntent(i)
        val frag = Uri.parse(target(i) ?: return).fragment ?: return
        web.evaluateJavascript("location.hash=" + JSONObject.quote("#$frag"), null)
    }

    override fun onSaveInstanceState(out: Bundle) { super.onSaveInstanceState(out); web.saveState(out) }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    // ---------- S Pen 옆 버튼 ----------
    private fun isPen(e: MotionEvent): Boolean {
        val t = e.getToolType(0)
        return t == MotionEvent.TOOL_TYPE_STYLUS || t == MotionEvent.TOOL_TYPE_ERASER
    }

    /** 옆 버튼(또는 지우개 끝)이 눌렸는지. 삼성 기기는 버튼을 누른 채 대면 동작 코드가 211~214 로 온다 */
    private fun btnOf(e: MotionEvent): Boolean {
        if (e.getToolType(0) == MotionEvent.TOOL_TYPE_ERASER) return true
        val m = MotionEvent.BUTTON_STYLUS_PRIMARY or MotionEvent.BUTTON_STYLUS_SECONDARY or MotionEvent.BUTTON_SECONDARY
        return (e.buttonState and m) != 0 || e.actionMasked in 211..214
    }

    private fun setBtn(on: Boolean) {
        if (on == penBtn) return
        penBtn = on
        web.evaluateJavascript("window.N&&(N.penBtn=$on)", null)
    }

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        if (!isPen(e)) return super.dispatchTouchEvent(e)
        val a = e.actionMasked
        val on = btnOf(e)
        val std = when (a) {
            211 -> MotionEvent.ACTION_DOWN; 212 -> MotionEvent.ACTION_UP
            213 -> MotionEvent.ACTION_MOVE; 214 -> MotionEvent.ACTION_CANCEL
            else -> a
        }
        if (std == MotionEvent.ACTION_DOWN) {
            val d = "동작 $a, 버튼 ${e.buttonState}, 종류 ${e.getToolType(0)}"
            web.evaluateJavascript("window.N&&(N.penDiag=${JSONObject.quote(d)})", null)
        }
        setBtn(on)
        // 버튼을 누른 채 쓰면 웹 화면이 그 터치를 필기로 받지 않는다.
        // 그래서 버튼 표시를 뗀 평범한 펜 터치로 바꿔 넘기고, 버튼 여부는 N.penBtn 으로 따로 알린다.
        val r = if (on || std != a) {
            val c = plain(e, if (std != a) std else e.action)
            try { super.dispatchTouchEvent(c) } finally { c.recycle() }
        } else super.dispatchTouchEvent(e)
        if (std == MotionEvent.ACTION_UP || std == MotionEvent.ACTION_CANCEL) setBtn(false)
        return r
    }

    /** 같은 위치·필압을 가진, 버튼이 안 눌린 일반 펜 이벤트를 새로 만든다(묶여 온 중간 점 포함) */
    private fun plain(e: MotionEvent, action: Int): MotionEvent {
        val n = e.pointerCount
        val props = Array(n) { i -> MotionEvent.PointerProperties().also { e.getPointerProperties(i, it); it.toolType = MotionEvent.TOOL_TYPE_STYLUS } }
        fun coords(h: Int) = Array(n) { i -> MotionEvent.PointerCoords().also { if (h < 0) e.getPointerCoords(i, it) else e.getHistoricalPointerCoords(i, h, it) } }
        val hs = e.historySize
        val out = MotionEvent.obtain(
            e.downTime, if (hs > 0) e.getHistoricalEventTime(0) else e.eventTime, action, n, props, coords(if (hs > 0) 0 else -1),
            e.metaState, 0, e.xPrecision, e.yPrecision, e.deviceId, e.edgeFlags, e.source, e.flags
        )
        for (h in 1 until hs) out.addBatch(e.getHistoricalEventTime(h), coords(h), e.metaState)
        if (hs > 0) out.addBatch(e.eventTime, coords(-1), e.metaState)
        return out
    }

    override fun dispatchGenericMotionEvent(e: MotionEvent): Boolean {
        if (e.isFromSource(InputDevice.SOURCE_STYLUS) || isPen(e)) {
            val a = e.actionMasked
            if (a == MotionEvent.ACTION_HOVER_MOVE || a == MotionEvent.ACTION_HOVER_ENTER) setBtn(btnOf(e))
        }
        return super.dispatchGenericMotionEvent(e)
    }

    // ---------- 웹 → 앱 호출 ----------
    private fun reply(id: Int, ok: Boolean, v: String) = runOnUiThread {
        web.evaluateJavascript("window.N&&N.native&&N.native._cb($id,$ok,${JSONObject.quote(v)})", null)
    }

    private fun toast(s: String) = runOnUiThread { Toast.makeText(this, s, Toast.LENGTH_LONG).show() }

    inner class Bridge {
        @JavascriptInterface fun recognize(id: Int, json: String) = runOnUiThread { doRecognize(id, json) }
        @JavascriptInterface fun googleToken(id: Int, interactive: Boolean) = runOnUiThread { doGoogle(id, interactive) }
        @JavascriptInterface fun reload() = runOnUiThread { web.loadUrl(home) }
        @JavascriptInterface fun newWindow(url: String) = runOnUiThread {
            if (!url.startsWith(home)) return@runOnUiThread
            val i = Intent(this@MainActivity, WindowActivity::class.java).setData(Uri.parse(url))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT or Intent.FLAG_ACTIVITY_MULTIPLE_TASK or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT)
            try { startActivity(i) } catch (e: Exception) { toast("새 창을 열지 못했습니다.") }
        }

        // PDF 원본을 웹 화면에서 넘겨받아 앱 안에 보관(자체 엔진이 읽을 수 있게)
        @JavascriptInterface fun pdfHas(id: String): Boolean = okId(id) && pdfFile(id).exists()
        @JavascriptInterface fun pdfBegin(id: String) {
            if (!okId(id)) return
            synchronized(pdfIn) { pdfIn.remove(id)?.close(); pdfIn[id] = FileOutputStream(File(pdfDir(), "$id.part")) }
        }
        @JavascriptInterface fun pdfChunk(id: String, b64: String) {
            val o = synchronized(pdfIn) { pdfIn[id] } ?: return
            o.write(Base64.decode(b64, Base64.DEFAULT))
        }
        @JavascriptInterface fun pdfEnd(id: String): Boolean {
            val o = synchronized(pdfIn) { pdfIn.remove(id) } ?: return false
            return try { o.close(); File(pdfDir(), "$id.part").renameTo(pdfFile(id)) } catch (e: Exception) { false }
        }

        @JavascriptInterface fun saveBegin(id: Int, name: String, mime: String) {
            synchronized(saves) { saves[id] = Triple(name, mime, ByteArrayOutputStream()) }
        }
        @JavascriptInterface fun saveChunk(id: Int, b64: String) {
            val s = synchronized(saves) { saves[id] } ?: return
            s.third.write(Base64.decode(b64, Base64.DEFAULT))
        }
        @JavascriptInterface fun saveEnd(id: Int) {
            val s = synchronized(saves) { saves.remove(id) } ?: return reply(id, false, "저장할 내용이 없습니다.")
            try {
                val cv = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, s.first)
                    put(MediaStore.MediaColumns.MIME_TYPE, s.second)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                }
                val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv) ?: throw Exception("저장 위치를 만들지 못했습니다.")
                contentResolver.openOutputStream(uri).use { o -> o!!.write(s.third.toByteArray()) }
                toast("다운로드 폴더에 저장했습니다: ${s.first}")
                reply(id, true, "")
            } catch (e: Exception) { reply(id, false, e.message ?: "저장 오류") }
        }
    }

    // ---------- PDF 를 기기 자체 엔진으로 그리기 ----------
    // 웹 화면이 https://sjnote.native/pdf/<id>/<쪽>?w=<너비> 를 요청하면 여기서 그림을 만들어 돌려준다.
    private val pdfLock = Any()
    private val pdfOpen = LinkedHashMap<String, Pair<ParcelFileDescriptor, PdfRenderer>>()
    private val pdfIn = HashMap<String, FileOutputStream>()
    private fun pdfDir() = File(filesDir, "pdf").apply { mkdirs() }
    private fun pdfFile(id: String) = File(pdfDir(), "$id.pdf")
    private fun okId(id: String) = id.isNotEmpty() && id.length < 64 && id.all { it.isLetterOrDigit() }

    private fun resp(code: Int, mime: String, body: ByteArray): WebResourceResponse {
        val phrase = if (code == 200) "OK" else if (code == 404) "Not Found" else "Error"
        return WebResourceResponse(mime, null, code, phrase, mapOf("Access-Control-Allow-Origin" to "*", "Cache-Control" to "no-store"), ByteArrayInputStream(body))
    }

    private fun renderer(id: String): PdfRenderer? {
        pdfOpen[id]?.let { return it.second }
        val f = pdfFile(id)
        if (!f.exists()) return null
        while (pdfOpen.size >= 2) {            // 열어 두는 문서는 2개까지
            val k = pdfOpen.keys.first()
            val old = pdfOpen.remove(k)!!
            try { old.second.close() } catch (_: Exception) { }
            try { old.first.close() } catch (_: Exception) { }
        }
        val fd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
        val r = PdfRenderer(fd)
        pdfOpen[id] = Pair(fd, r)
        return r
    }

    private fun pdfServe(u: Uri): WebResourceResponse = synchronized(pdfLock) { pdfServe0(u) }

    private fun pdfServe0(u: Uri): WebResourceResponse {
        val seg = u.pathSegments                      // pdf / <id> / <쪽 번호 | sizes>
        if (seg.size != 3 || seg[0] != "pdf" || !okId(seg[1])) return resp(400, "text/plain", ByteArray(0))
        val r = renderer(seg[1]) ?: return resp(404, "text/plain", ByteArray(0))
        if (seg[2] == "sizes") {
            val arr = JSONArray()
            for (i in 0 until r.pageCount) { val pg = r.openPage(i); arr.put(JSONArray().put(pg.width).put(pg.height)); pg.close() }
            return resp(200, "application/json", arr.toString().toByteArray())
        }
        val n = seg[2].toIntOrNull() ?: return resp(400, "text/plain", ByteArray(0))
        if (n < 1 || n > r.pageCount) return resp(404, "text/plain", ByteArray(0))
        val w = (u.getQueryParameter("w")?.toIntOrNull() ?: 560).coerceIn(100, 3000)
        val pg = r.openPage(n - 1)
        val out = ByteArrayOutputStream()
        try {
            val h = Math.max(1, Math.round(w.toFloat() * pg.height / pg.width))
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(Color.WHITE)
            pg.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            bmp.compress(Bitmap.CompressFormat.JPEG, if (w <= 700) 82 else 92, out)
            bmp.recycle()
        } finally { pg.close() }
        return resp(200, "image/jpeg", out.toByteArray())
    }

    // ---------- 손글씨 → 텍스트 (ML Kit, 기기 안에서 처리) ----------
    private fun doRecognize(id: Int, json: String) {
        val mid = try { DigitalInkRecognitionModelIdentifier.fromLanguageTag("ko") } catch (e: Exception) { null }
        if (mid == null) { reply(id, false, "한국어 인식을 쓸 수 없습니다."); return }
        val model = DigitalInkRecognitionModel.builder(mid).build()
        val mgr = RemoteModelManager.getInstance()
        fun run() {
            val rec = DigitalInkRecognition.getClient(DigitalInkRecognizerOptions.builder(model).build())
            val lines = JSONArray(json)
            val out = ArrayList<String>()
            fun step(i: Int) {
                if (i >= lines.length()) { rec.close(); reply(id, true, out.joinToString("\n")); return }
                val ink = Ink.builder()
                val ls = lines.getJSONArray(i)
                for (s in 0 until ls.length()) {
                    val p = ls.getJSONArray(s)
                    val sb = Ink.Stroke.builder()
                    var k = 0
                    while (k + 1 < p.length()) { sb.addPoint(Ink.Point.create(p.getDouble(k).toFloat(), p.getDouble(k + 1).toFloat())); k += 2 }
                    ink.addStroke(sb.build())
                }
                rec.recognize(ink.build())
                    .addOnSuccessListener { r ->
                        val t = r.candidates.firstOrNull()?.text
                        if (!t.isNullOrBlank()) out.add(t)
                        step(i + 1)
                    }
                    .addOnFailureListener { e -> rec.close(); reply(id, false, e.message ?: "인식 오류") }
            }
            step(0)
        }
        mgr.isModelDownloaded(model)
            .addOnSuccessListener { has ->
                if (has) run() else {
                    toast("한글 인식 자료를 받는 중입니다. 처음 한 번만 받습니다.")
                    mgr.download(model, DownloadConditions.Builder().build())
                        .addOnSuccessListener { run() }
                        .addOnFailureListener { e -> reply(id, false, "인식 자료를 받지 못했습니다: ${e.message}") }
                }
            }
            .addOnFailureListener { e -> reply(id, false, e.message ?: "인식 오류") }
    }

    // ---------- 구글 로그인 (Drive 의 이 앱 파일만 보는 권한) ----------
    private fun doGoogle(id: Int, interactive: Boolean) {
        val req = AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope("https://www.googleapis.com/auth/drive.file")))
            .build()
        Identity.getAuthorizationClient(this).authorize(req)
            .addOnSuccessListener { r ->
                val pi = r.pendingIntent
                if (r.hasResolution() && pi != null) {
                    if (!interactive) reply(id, true, "") else {
                        authId = id
                        try { startIntentSenderForResult(pi.intentSender, RC_AUTH, null, 0, 0, 0) }
                        catch (e: Exception) { reply(id, false, e.message ?: "로그인 창을 열지 못했습니다.") }
                    }
                } else reply(id, true, r.accessToken ?: "")
            }
            .addOnFailureListener { e -> reply(id, false, e.message ?: "구글 로그인 오류") }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(rc: Int, result: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(rc, result, data)
        if (rc == RC_FILE) {
            fileCb?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(result, data))
            fileCb = null
        } else if (rc == RC_AUTH) {
            try {
                val r = Identity.getAuthorizationClient(this).getAuthorizationResultFromIntent(data)
                reply(authId, true, r.accessToken ?: "")
            } catch (e: Exception) { reply(authId, true, "") }
        }
    }

    companion object {
        private const val RC_FILE = 11
        private const val RC_AUTH = 12
        private const val PDF_HOST = "sjnote.native"
        private const val OFFLINE = "<meta name=viewport content='width=device-width,initial-scale=1'>" +
            "<body style='font:17px sans-serif;display:grid;place-items:center;height:90vh;margin:0;background:#f3f5f8;color:#1a1d23;text-align:center'>" +
            "<div><p>인터넷에 연결되지 않아 앱을 처음 불러오지 못했습니다.<br>한 번 열린 뒤에는 인터넷 없이도 쓸 수 있습니다.</p>" +
            "<button onclick='SJNative.reload()' style='font:inherit;padding:10px 22px;border-radius:10px;border:1px solid #c9ced6;background:#fff'>다시 시도</button></div>"
    }
}
