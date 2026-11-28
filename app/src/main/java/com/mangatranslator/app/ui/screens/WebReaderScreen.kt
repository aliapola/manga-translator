package com.mangatranslator.app.ui.screens

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.view.MotionEvent
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import com.mangatranslator.app.data.SettingsStore
import com.mangatranslator.app.util.AppLogger
import com.mangatranslator.app.web.AdBlocker
import com.mangatranslator.app.web.Bookmark
import com.mangatranslator.app.web.HistoryEntry
import com.mangatranslator.app.web.ReadingData
import com.mangatranslator.app.web.ChapterImageResult
import com.mangatranslator.app.web.ChapterTranslator
import com.mangatranslator.app.web.LinkRewriter
import com.mangatranslator.app.web.ReaderScripts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume

private const val TAG = "WebReader"
private const val DEFAULT_STATUS = "صفحه را باز کنید و سپس «ترجمه چپتر» را بزنید."
private fun esc(t: String) = android.text.Html.escapeHtml(t)

/** صفحه‌ی «تب جدید»: راهنما + ادامه خواندن + نشانک‌ها (لینک‌های مستقیم). */
private fun welcomeHtml(history: List<HistoryEntry>, bookmarks: List<Bookmark>): String {
    val sb = StringBuilder()
    sb.append("""<html dir="rtl"><head><meta name="viewport" content="width=device-width,initial-scale=1">
<style>body{font-family:sans-serif;margin:0;padding:22px;background:#fff;color:#222;line-height:1.8}
h2{margin:6px 0 10px}h3{margin:22px 0 6px;font-size:15px;color:#555}
a{display:block;padding:10px 12px;margin:6px 0;background:#f2f2f6;border-radius:10px;color:#1a1a1a;text-decoration:none}
small{color:#777;display:block;direction:ltr;text-align:right}</style></head><body>
<h2>مترجم چپتر</h2>
<p style="color:#555">آدرس چپتر را در نوار بالا وارد کنید و بعد «ترجمه چپتر» را بزنید. برای ویرایش یک ترجمه، روی حباب آن بزنید.</p>""")
    val cont = ReadingData.continueReading(history).take(6)
    if (cont.isNotEmpty()) {
        sb.append("<h3>ادامه خواندن</h3>")
        for (e in cont) {
            sb.append("<a href=\"").append(esc(e.url)).append("\">")
              .append(esc(ReadingData.seriesName(e.series))).append("<small>")
              .append(esc(e.title.ifBlank { e.url })).append(" • ").append((e.scroll * 100).toInt()).append("%</small></a>")
        }
    }
    if (bookmarks.isNotEmpty()) {
        sb.append("<h3>نشانک‌ها</h3>")
        for (b in bookmarks.take(10)) {
            sb.append("<a href=\"").append(esc(b.url)).append("\">").append(esc(b.title.ifBlank { b.url })).append("</a>")
        }
    }
    sb.append("</body></html>")
    return sb.toString()
}

/** اجرای جاوااسکریپت و برگرداندن نتیجه رشته‌ای (باید روی Main صدا زده شود). */
private suspend fun evalJs(wv: WebView, js: String): String? =
    suspendCancellableCoroutine { cont ->
        wv.evaluateJavascript(js) { raw ->
            val value = try {
                if (raw == null || raw == "null") null
                else (JSONTokener(raw).nextValue() as? String) ?: raw
            } catch (e: Exception) { raw }
            if (cont.isActive) cont.resume(value)
        }
    }


private fun isInternal(url: String?) = url == null || url.startsWith("about:") || url.startsWith("data:")

private fun WebView.loadWelcome(history: List<HistoryEntry>, bookmarks: List<Bookmark>) =
    loadDataWithBaseURL(null, welcomeHtml(history, bookmarks), "text/html", "utf-8", null)

/** پل ایمن JS → اندروید. فقط دو متد دارد و ورودی‌ها در سمت اندروید اعتبارسنجی می‌شوند. */
private class ReaderBridge(
    private val scrollCb: (Double) -> Unit,
    private val tapCb: (Int, Int) -> Unit
) {
    @JavascriptInterface fun onScroll(ratio: Double) = scrollCb(ratio)
    @JavascriptInterface fun onBubbleTap(imgId: Int, idx: Int) = tapCb(imgId, idx)
}

private class EditTarget(val tab: WebTab, val imgId: Int, val idx: Int, val original: String, val file: File)

/** یک تب مرورگر: WebView مخصوص خودش + وضعیت ترجمه‌ی مستقل. */
private class WebTab(val id: Int, val webView: WebView) {
    var url by mutableStateOf("")
    var title by mutableStateOf("")
    var status by mutableStateOf(DEFAULT_STATUS)
    var total by mutableIntStateOf(0)
    var done by mutableIntStateOf(0)
    var failed by mutableIntStateOf(0)
    var translatedCount by mutableIntStateOf(0)
    var running by mutableStateOf(false)
    var showingOriginal by mutableStateOf(false)
    var desktop by mutableStateOf(false)
    var job: Job? = null
    /** تب بازیابی‌شده که هنوز بارگذاری نشده (با اولین انتخاب باز می‌شود). */
    var pendingUrl: String? = null
    val pageHost = arrayOfNulls<String>(1)
    /** فایل کش JSON هر تصویر ترجمه‌شده (برای ویرایش حباب‌ها). */
    val overlayFiles = HashMap<Int, File>()
    /** بازگردانی اسکرول: تا لمس کاربر یا پایان تلاش‌ها ادامه دارد. */
    var userTouched = false
    var trackScroll = false
    var restoreJob: Job? = null

    fun label(): String = when {
        title.isNotBlank() -> title
        url.isNotBlank() -> try { android.net.Uri.parse(url).host ?: url } catch (e: Exception) { url }
        else -> "تب جدید"
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WebReaderScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // برای ذخیره‌ی نهایی هنگام خروج (scope کامپوز در آن لحظه لغو شده است)
    val saveScope = remember { CoroutineScope(SupervisorJob() + Dispatchers.IO) }
    val translator = remember { ChapterTranslator(context.applicationContext) }
    val clipboard = LocalClipboardManager.current

    val tabs = remember { mutableStateListOf<WebTab>() }
    var activeIdx by remember { mutableIntStateOf(0) }
    var urlField by remember { mutableStateOf("") }
    var restored by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var adBlockOn by remember { mutableStateOf(true) }
    var history by remember { mutableStateOf<List<HistoryEntry>>(emptyList()) }
    var bookmarks by remember { mutableStateOf<List<Bookmark>>(emptyList()) }
    var libraryOpen by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<EditTarget?>(null) }
    var editText by remember { mutableStateOf("") }
    val nextId = remember { intArrayOf(0) }
    val adBlockFlag = remember { AtomicBoolean(true) }       // خوانده‌شده از thread شبکه
    val blockedCount = remember { AtomicInteger(0) }

    val active: WebTab? = tabs.getOrNull(activeIdx)

    LaunchedEffect(Unit) {
        val on = SettingsStore.adBlockFlow(context).first()
        adBlockOn = on; adBlockFlag.set(on)
    }

    // User-Agent شبیه Chrome موبایل (UA پیش‌فرض WebView بعضی سایت‌ها را به رد تصویر وامی‌دارد)
    val mobileUa = remember {
        WebSettings.getDefaultUserAgent(context)
            .replace("; wv", "")
            .replace(Regex("Version/\\d+\\.\\d+\\s?"), "")
    }
    val desktopUa = remember {
        val ver = Regex("Chrome/([\\d.]+)").find(mobileUa)?.groupValues?.get(1) ?: "124.0.0.0"
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$ver Safari/537.36"
    }

    // ── ادامه خواندن: ثبت بازدید و بازگردانی موقعیت اسکرول ──
    fun recordVisit(url: String, title: String) {
        val existing = history.firstOrNull { it.url == url }
        history = ReadingData.upsert(
            history,
            HistoryEntry(url, title.ifBlank { existing?.title ?: url }, ReadingData.seriesKey(url),
                existing?.scroll ?: 0f, System.currentTimeMillis())
        )
    }

    fun startRestore(tab: WebTab, url: String, ratio: Float) {
        tab.restoreJob?.cancel()
        if (ratio < 0.01f) { tab.trackScroll = true; return }
        tab.trackScroll = false
        tab.restoreJob = scope.launch {
            var waited = 0L
            // صفحه‌ها تنبل بارگذاری می‌شوند و ارتفاع‌شان کم‌کم زیاد می‌شود؛ چند بار تلاش می‌کنیم
            for (t in longArrayOf(600, 1600, 3200, 6000)) {
                delay(t - waited); waited = t
                if (tab.userTouched || tab.url != url) break
                evalJs(tab.webView, "window.MT_scrollTo($ratio)")
            }
            tab.trackScroll = true
        }
    }

    fun onScrollReport(tab: WebTab, ratio: Double) {
        if (!tab.trackScroll || tab.url.isBlank() || ratio.isNaN()) return
        val r = ratio.toFloat().coerceIn(0f, 1f)
        val now = System.currentTimeMillis()
        history = history.map { if (it.url == tab.url) it.copy(scroll = r, time = now) else it }
    }

    // ── ویرایش ترجمه با لمس حباب ──
    fun onBubbleTap(tab: WebTab, imgId: Int, idx: Int) {
        val file = tab.overlayFiles[imgId] ?: return        // فقط تصاویری که خودمان ترجمه کرده‌ایم
        scope.launch {
            val obj = withContext(Dispatchers.IO) {
                try { JSONObject(file.readText()) } catch (e: Exception) { null }
            } ?: return@launch
            val b = obj.getJSONArray("b").optJSONObject(idx) ?: return@launch
            editText = b.optString("t", "")
            editing = EditTarget(tab, imgId, idx, b.optString("o", ""), file)
        }
    }

    fun configure(tab: WebTab) {
        val wv = tab.webView
        wv.settings.javaScriptEnabled = true
        wv.settings.domStorageEnabled = true
        wv.settings.useWideViewPort = true
        wv.settings.loadWithOverviewMode = true
        wv.settings.loadsImagesAutomatically = true
        wv.settings.blockNetworkImage = false
        wv.settings.javaScriptCanOpenWindowsAutomatically = false
        wv.settings.setSupportMultipleWindows(false)
        wv.settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        wv.settings.userAgentString = mobileUa
        if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
            WebSettingsCompat.setRequestedWithHeaderOriginAllowList(wv.settings, emptySet())
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true)
        wv.layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        )

        wv.addJavascriptInterface(
            ReaderBridge(
                scrollCb = { r -> scope.launch { onScrollReport(tab, r) } },
                tapCb = { id, i -> scope.launch { onBubbleTap(tab, id, i) } }
            ),
            "MTBridge"
        )
        wv.setOnTouchListener { _, ev ->
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) tab.userTouched = true
            false
        }

        wv.webChromeClient = object : WebChromeClient() {
            override fun onReceivedTitle(view: WebView, title: String?) {
                if (!isInternal(view.url) && !title.isNullOrBlank()) tab.title = title
            }
        }

        wv.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                // لینک‌های ouo.io?s=... → مستقیم به مقصد
                LinkRewriter.rewrite(request.url.toString())?.let { view.loadUrl(it); return true }
                val scheme = request.url.scheme
                return scheme != "http" && scheme != "https"
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) {
                    tab.status = "خطا در بارگذاری صفحه: ${error.description}"
                } else {
                    AppLogger.error(context, TAG, "resource error ${error.errorCode} ${error.description}: ${request.url}")
                }
            }

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse) {
                val code = errorResponse.statusCode
                if (request.isForMainFrame) {
                    tab.status = "سایت خطای HTTP $code برگرداند. گزینه «دسکتاپ» را امتحان کنید."
                } else {
                    AppLogger.error(context, TAG, "HTTP $code for ${request.url}")
                }
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                // مسدودسازی تبلیغات (فقط زیرمنابع؛ ناوبری اصلی هرگز)
                if (adBlockFlag.get() && !request.isForMainFrame && AdBlocker.shouldBlock(request.url, tab.pageHost[0])) {
                    blockedCount.incrementAndGet()
                    return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                }
                return null
            }

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                LinkRewriter.rewrite(url)?.let { view.stopLoading(); view.loadUrl(it); return }
                if (isInternal(url)) return   // صفحه خوش‌آمد
                view.evaluateJavascript(LinkRewriter.JS, null)
                view.evaluateJavascript(ReaderScripts.SCROLL_JS, null)
                tab.restoreJob?.cancel()
                tab.userTouched = false
                tab.trackScroll = false
                tab.overlayFiles.clear()
                tab.job?.cancel()
                tab.running = false
                tab.total = 0; tab.done = 0; tab.failed = 0; tab.translatedCount = 0
                tab.showingOriginal = false
                tab.url = url                       // آخرین آدرس تب (ذخیره می‌شود)
                tab.pageHost[0] = try { android.net.Uri.parse(url).host?.lowercase() } catch (e: Exception) { null }
                if (adBlockFlag.get()) view.evaluateJavascript(AdBlocker.COSMETIC_JS, null)
                tab.status = "در حال بارگذاری صفحه…"
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (isInternal(url)) return
                view.evaluateJavascript(LinkRewriter.JS, null)
                view.evaluateJavascript(ReaderScripts.SCROLL_JS, null)
                if (adBlockFlag.get()) view.evaluateJavascript(AdBlocker.COSMETIC_JS, null)
                tab.status = "صفحه آماده است. برای ترجمه همه تصاویر چپتر، دکمه پایین را بزنید."
                // تاریخچه + بازگردانی جایی که خوانده بودید
                val saved = history.firstOrNull { it.url == url }?.scroll ?: 0f
                recordVisit(url, view.title ?: tab.title)
                startRestore(tab, url, saved)
            }
        }
    }

    fun createTab(): WebTab {
        val tab = WebTab(nextId[0]++, WebView(context))
        configure(tab)
        tabs.add(tab)
        return tab
    }

    /** تب را فعال می‌کند؛ اگر بازیابی‌شده و هنوز بارگذاری نشده، همین‌جا باز می‌شود. */
    fun openTab(idx: Int) {
        if (idx !in tabs.indices) return
        activeIdx = idx
        val t = tabs[idx]
        t.pendingUrl?.let { t.pendingUrl = null; t.webView.loadUrl(it) }
    }

    fun destroyTab(t: WebTab) {
        t.job?.cancel()
        (t.webView.parent as? ViewGroup)?.removeView(t.webView)
        t.webView.stopLoading()
        t.webView.destroy()
    }

    fun newTab() {
        val t = createTab()
        t.webView.loadWelcome(history, bookmarks)
        activeIdx = tabs.lastIndex
    }

    fun closeTab(idx: Int) {
        if (idx !in tabs.indices) return
        val closing = tabs[idx]
        val oldActive = activeIdx
        tabs.removeAt(idx)
        destroyTab(closing)
        if (tabs.isEmpty()) {
            val t = createTab()
            t.webView.loadWelcome(history, bookmarks)
            activeIdx = 0
        } else {
            val newActive = when {
                idx < oldActive -> oldActive - 1
                idx == oldActive -> minOf(idx, tabs.lastIndex)
                else -> oldActive
            }
            openTab(newActive)
        }
    }

    fun tabsJson(): String = JSONObject()
        .put("active", activeIdx)
        .put("tabs", JSONArray().also { arr ->
            tabs.forEach { arr.put(JSONObject().put("url", it.url).put("title", it.title)) }
        })
        .toString()

    // ── بازیابی تب‌ها هنگام ورود (آخرین URL و ساختار تب‌ها) ──
    LaunchedEffect(Unit) {
        translator.cleanup(3L * 24 * 60 * 60 * 1000)
        history = ReadingData.parseHistory(SettingsStore.historyFlow(context).first())
        bookmarks = ReadingData.parseBookmarks(SettingsStore.bookmarksFlow(context).first())
        val saved = SettingsStore.webTabsFlow(context).first()
        val entries = ArrayList<Pair<String, String>>()
        var savedActive = 0
        try {
            val o = JSONObject(saved)
            val arr = o.getJSONArray("tabs")
            for (i in 0 until arr.length()) {
                val t = arr.getJSONObject(i)
                entries.add(t.optString("url") to t.optString("title"))
            }
            savedActive = o.optInt("active", 0)
        } catch (e: Exception) {
            entries.clear()
        }
        if (entries.isEmpty()) {
            createTab().webView.loadWelcome(history, bookmarks)
        } else {
            for ((url, title) in entries) {
                val t = createTab()
                t.title = title
                if (url.isBlank()) {
                    t.webView.loadWelcome(history, bookmarks)
                } else {
                    t.url = url
                    t.pendingUrl = url      // تنبل: فقط تب فعال همین الان بارگذاری می‌شود
                }
            }
        }
        openTab(savedActive.coerceIn(0, tabs.lastIndex))
        restored = true
    }

    // ── ذخیره‌ی خودکار با تأخیر کوتاه، هر بار که آدرس/عنوان/تب‌ها عوض شود ──
    if (restored) {
        val snapshot = tabs.map { it.url to it.title }
        LaunchedEffect(snapshot, activeIdx) {
            delay(400)
            SettingsStore.setWebTabs(context, tabsJson())
        }
    }

    LaunchedEffect(restored) {
        if (!restored) return@LaunchedEffect
        snapshotFlow { history }.collectLatest {
            delay(1000)
            SettingsStore.setHistory(context, ReadingData.historyJson(it))
        }
    }
    LaunchedEffect(restored) {
        if (!restored) return@LaunchedEffect
        snapshotFlow { bookmarks }.collectLatest {
            delay(300)
            SettingsStore.setBookmarks(context, ReadingData.bookmarksJson(it))
        }
    }

    // فیلد آدرس همیشه آدرس تب فعال را نشان می‌دهد
    LaunchedEffect(active?.id, active?.url) { urlField = active?.url ?: "" }

    DisposableEffect(Unit) {
        onDispose {
            val json = tabsJson()
            val hist = ReadingData.historyJson(history)
            val marks = ReadingData.bookmarksJson(bookmarks)
            if (restored) saveScope.launch {
                SettingsStore.setWebTabs(context, json)
                SettingsStore.setHistory(context, hist)
                SettingsStore.setBookmarks(context, marks)
            }
            tabs.toList().forEach { destroyTab(it) }
            translator.close()
        }
    }

    fun leave() {
        if (restored) {
            val json = tabsJson()
            val hist = ReadingData.historyJson(history)
            val marks = ReadingData.bookmarksJson(bookmarks)
            saveScope.launch {
                SettingsStore.setWebTabs(context, json)
                SettingsStore.setHistory(context, hist)
                SettingsStore.setBookmarks(context, marks)
            }
        }
        onBack()
    }

    BackHandler {
        val t = active
        when {
            t != null && t.webView.canGoBack() -> t.webView.goBack()
            tabs.size > 1 -> closeTab(activeIdx)
            else -> leave()
        }
    }

    fun loadUrl() {
        val t = active ?: return
        val input = urlField.trim()
        if (input.isEmpty()) return
        val target = when {
            input.startsWith("http://") || input.startsWith("https://") -> input
            // یک کلمه/جمله بدون نقطه یا با فاصله → جستجوی گوگل (نه آدرس)
            input.contains(' ') || !input.contains('.') ->
                "https://www.google.com/search?q=" + android.net.Uri.encode(input)
            else -> "https://$input"
        }
        t.pendingUrl = null
        t.webView.loadUrl(LinkRewriter.rewrite(target) ?: target)
    }

    fun startTranslate(tab: WebTab) {
        if (tab.running) return
        val webView = tab.webView
        tab.job = scope.launch {
            tab.running = true
            tab.showingOriginal = false
            tab.failed = 0; tab.done = 0; tab.total = 0
            try {
                tab.status = "در حال یافتن تصاویر چپتر…"
                evalJs(webView, ReaderScripts.INJECT)
                val raw = evalJs(webView, "(function(){try{return window.MT_scan();}catch(e){return '{\"visible\":0,\"items\":[]}';}})()")
                if (raw == null) { tab.status = "خواندن صفحه ممکن نشد."; return@launch }

                val parsed = JSONObject(raw)
                val arr = parsed.getJSONArray("items")
                val visible = parsed.optInt("visible", 0).coerceIn(0, maxOf(0, arr.length() - 1))
                val items = (0 until arr.length()).map {
                    val o = arr.getJSONObject(it); o.getInt("id") to o.getString("url")
                }
                if (items.isEmpty()) {
                    tab.status = "تصویری برای ترجمه پیدا نشد. صفحه را کمی اسکرول کنید تا تصاویر بارگذاری شوند و دوباره بزنید."
                    return@launch
                }
                tab.total = items.size

                // اول از تصویری که الان دیده می‌شود شروع می‌کنیم، بعد بقیه
                val order = items.drop(visible) + items.take(visible)
                val ua = webView.settings.userAgentString
                val pageUrl = tab.url
                val srcLang = SettingsStore.sourceLangFlow(context).first()
                val opacity = SettingsStore.overlayOpacityFlow(context).first()
                translator.setConfig(
                    SettingsStore.myMemoryEmailFlow(context).first(),
                    SettingsStore.colloquialFlow(context).first()
                )

                val slots = Semaphore(2)   // حداکثر ۲ تصویر همزمان (حافظه)
                coroutineScope {
                    order.map { (id, url) ->
                        async {
                            slots.withPermit {
                                val cookie = CookieManager.getInstance().getCookie(url)
                                    ?: CookieManager.getInstance().getCookie(pageUrl)
                                when (val res = translator.process(url, pageUrl, ua, cookie, srcLang, opacity)) {
                                    is ChapterImageResult.Done -> {
                                        tab.overlayFiles[id] = res.file
                                        val data = res.file.readText()
                                        evalJs(webView, "window.MT_overlay($id, JSON.parse(${JSONObject.quote(data)}));")
                                        tab.translatedCount++
                                    }
                                    ChapterImageResult.NoText -> {}
                                    ChapterImageResult.Failed -> tab.failed++
                                }
                                tab.done++
                                tab.status = "ترجمه چپتر: ${tab.done} از ${tab.total}"
                            }
                        }
                    }.awaitAll()
                }
                tab.status = buildString {
                    append("تمام شد: ${tab.translatedCount} تصویر ترجمه شد")
                    if (tab.failed > 0) append("، ${tab.failed} تصویر ناموفق (اینترنت/سهمیه MyMemory/بلاک سایت)")
                }
            } catch (e: CancellationException) {
                tab.status = "متوقف شد (${tab.done} از ${tab.total})"
                throw e
            } catch (e: Exception) {
                AppLogger.error(context, TAG, "chapter translate failed", e)
                tab.status = "خطا: ${e.message}"
            } finally {
                tab.running = false
            }
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        // ── هدر فشرده: برگشت | فیلد آدرس | چسباندن | برو | منو ──
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .zIndex(1f)
                .background(MaterialTheme.colorScheme.surface)
                .height(46.dp)
                .padding(horizontal = 2.dp)
        ) {
            IconButton(onClick = { leave() }, modifier = Modifier.size(40.dp)) {
                Icon(Icons.Filled.ArrowBack, contentDescription = "بازگشت")
            }
            Box(
                contentAlignment = Alignment.CenterStart,
                modifier = Modifier
                    .weight(1f)
                    .height(38.dp)
                    .clip(RoundedCornerShape(19.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .padding(horizontal = 14.dp)
            ) {
                BasicTextField(
                    value = urlField,
                    onValueChange = { urlField = it },
                    singleLine = true,
                    textStyle = TextStyle(
                        color = MaterialTheme.colorScheme.onSurface,
                        fontSize = 14.sp,
                        textDirection = TextDirection.Ltr
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { loadUrl() }),
                    modifier = Modifier.fillMaxWidth()
                )
                if (urlField.isEmpty()) {
                    Text(
                        "آدرس چپتر را وارد یا paste کنید",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 14.sp,
                        maxLines = 1
                    )
                }
            }
            IconButton(
                onClick = { clipboard.getText()?.text?.let { urlField = it.trim() } },
                modifier = Modifier.size(40.dp)
            ) { Icon(Icons.Filled.ContentPaste, contentDescription = "چسباندن") }
            IconButton(onClick = { loadUrl() }, modifier = Modifier.size(40.dp)) {
                Icon(Icons.Filled.Search, contentDescription = "برو")
            }
            Box {
                IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(40.dp)) {
                    Icon(Icons.Filled.MoreVert, contentDescription = "منو")
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text("تب جدید") },
                        onClick = { menuOpen = false; newTab() }
                    )
                    DropdownMenuItem(
                        text = { Text("بستن این تب") },
                        onClick = { menuOpen = false; closeTab(activeIdx) }
                    )
                    DropdownMenuItem(
                        text = {
                            val url = active?.url.orEmpty()
                            Text(if (bookmarks.any { it.url == url }) "حذف نشانک" else "افزودن نشانک")
                        },
                        onClick = {
                            menuOpen = false
                            val t = active
                            if (t != null && t.url.isNotBlank()) {
                                bookmarks = if (bookmarks.any { it.url == t.url }) bookmarks.filter { it.url != t.url }
                                else listOf(Bookmark(t.url, t.label(), System.currentTimeMillis())) + bookmarks
                            }
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("کتابخانه (ادامه خواندن، نشانک‌ها، تاریخچه)") },
                        onClick = { menuOpen = false; libraryOpen = true }
                    )
                    DropdownMenuItem(
                        text = { Text("بارگذاری مجدد") },
                        onClick = { menuOpen = false; active?.webView?.reload() }
                    )
                    DropdownMenuItem(
                        text = { Text(if (active?.desktop == true) "نسخه موبایل" else "نسخه دسکتاپ") },
                        onClick = {
                            menuOpen = false
                            active?.let { t ->
                                t.desktop = !t.desktop
                                t.webView.settings.userAgentString = if (t.desktop) desktopUa else mobileUa
                                t.webView.reload()
                            }
                        }
                    )
                    DropdownMenuItem(
                        text = { Text(if (adBlockOn) "حذف تبلیغات: روشن (${blockedCount.get()} مسدود)" else "حذف تبلیغات: خاموش") },
                        onClick = {
                            menuOpen = false
                            adBlockOn = !adBlockOn
                            adBlockFlag.set(adBlockOn)
                            scope.launch { SettingsStore.setAdBlock(context, adBlockOn) }
                            active?.webView?.reload()
                        }
                    )
                }
            }
        }

        // ── نوار تب‌ها (مثل مرورگر) ──
        LazyRow(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .zIndex(1f)
                .background(MaterialTheme.colorScheme.surface)
                .height(36.dp)
                .padding(horizontal = 4.dp)
        ) {
            itemsIndexed(tabs, key = { _, t -> t.id }) { i, t ->
                val isActive = i == activeIdx
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .padding(end = 4.dp)
                        .widthIn(max = 160.dp)
                        .height(30.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            if (isActive) MaterialTheme.colorScheme.secondaryContainer
                            else MaterialTheme.colorScheme.surfaceVariant
                        )
                        .clickable { openTab(i) }
                        .padding(start = 10.dp, end = 2.dp)
                ) {
                    Text(
                        t.label(),
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    IconButton(onClick = { closeTab(i) }, modifier = Modifier.size(24.dp)) {
                        Icon(Icons.Filled.Close, contentDescription = "بستن تب", modifier = Modifier.size(14.dp))
                    }
                }
            }
            item {
                IconButton(onClick = { newTab() }, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Filled.Add, contentDescription = "تب جدید")
                }
            }
        }

        // ── صفحه وب تب فعال ──
        Box(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
            AndroidView(
                factory = { FrameLayout(it) },
                update = { frame ->
                    val wv = tabs.getOrNull(activeIdx)?.webView
                    if (wv != null && frame.getChildAt(0) !== wv) {
                        frame.removeAllViews()
                        (wv.parent as? ViewGroup)?.removeView(wv)
                        frame.addView(
                            wv,
                            FrameLayout.LayoutParams(
                                FrameLayout.LayoutParams.MATCH_PARENT,
                                FrameLayout.LayoutParams.MATCH_PARENT
                            )
                        )
                    }
                    // تب‌های پس‌زمینه متوقف می‌شوند، مگر وسط ترجمه باشند
                    tabs.forEachIndexed { i, t ->
                        if (i == activeIdx || t.running) t.webView.onResume() else t.webView.onPause()
                    }
                },
                modifier = Modifier.fillMaxSize()
            )
        }

        // ── نوار پایین فشرده (وضعیت و دکمه‌های تب فعال) ──
        val cur = active
        if (cur != null) {
            Surface(tonalElevation = 3.dp) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)) {
                    if (cur.running && cur.total > 0) {
                        LinearProgressIndicator(
                            progress = { cur.done.toFloat() / cur.total },
                            modifier = Modifier.fillMaxWidth().height(3.dp)
                        )
                        Spacer(Modifier.height(4.dp))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            cur.status,
                            fontSize = 11.sp,
                            lineHeight = 14.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(8.dp))
                        OutlinedButton(
                            enabled = !cur.running && cur.translatedCount > 0,
                            onClick = {
                                cur.showingOriginal = !cur.showingOriginal
                                scope.launch { evalJs(cur.webView, "window.MT_show(${cur.showingOriginal});") }
                            },
                            contentPadding = PaddingValues(horizontal = 10.dp),
                            modifier = Modifier.height(36.dp)
                        ) { Text(if (cur.showingOriginal) "ترجمه" else "اصل", fontSize = 12.sp) }
                        Spacer(Modifier.width(6.dp))
                        if (cur.running) {
                            Button(
                                onClick = { cur.job?.cancel() },
                                contentPadding = PaddingValues(horizontal = 12.dp),
                                modifier = Modifier.height(36.dp)
                            ) { Text("توقف", fontSize = 12.sp) }
                        } else {
                            Button(
                                onClick = { startTranslate(cur) },
                                contentPadding = PaddingValues(horizontal = 12.dp),
                                modifier = Modifier.height(36.dp)
                            ) { Text("ترجمه چپتر", fontSize = 12.sp) }
                        }
                    }
                }
            }
        }
    }

    // ── کتابخانه ──
    if (libraryOpen) {
        LibraryDialog(
            history = history,
            bookmarks = bookmarks,
            onOpen = { url ->
                libraryOpen = false
                active?.let { t -> t.pendingUrl = null; t.webView.loadUrl(url) }
            },
            onDeleteHistory = { url -> history = history.filter { it.url != url } },
            onDeleteBookmark = { url -> bookmarks = bookmarks.filter { it.url != url } },
            onClearHistory = { history = emptyList() },
            onDismiss = { libraryOpen = false }
        )
    }

    // ── ویرایش ترجمه‌ی یک حباب ──
    editing?.let { et ->
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text("ویرایش ترجمه") },
            text = {
                Column {
                    if (et.original.isNotBlank()) {
                        Text("متن اصلی", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(et.original, fontSize = 14.sp)
                        Spacer(Modifier.height(12.dp))
                    }
                    OutlinedTextField(
                        value = editText,
                        onValueChange = { editText = it },
                        label = { Text("ترجمه") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "این اصلاح برای همین متن در چپترهای دیگر هم اعمال می‌شود.",
                        fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val newText = editText.trim()
                    val target = et
                    editing = null
                    if (newText.isNotEmpty()) {
                        scope.launch {
                            val srcLang = SettingsStore.sourceLangFlow(context).first()
                            translator.updateBlock(target.file, target.idx, newText)
                            if (target.original.isNotBlank()) translator.saveEdit(target.original, srcLang, newText)
                            evalJs(target.tab.webView, "window.MT_edit(${target.imgId}, ${target.idx}, ${JSONObject.quote(newText)});")
                        }
                    }
                }) { Text("ذخیره") }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("انصراف") } }
        )
    }
}
