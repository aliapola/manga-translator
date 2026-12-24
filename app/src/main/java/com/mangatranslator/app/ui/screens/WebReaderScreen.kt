package com.mangatranslator.app.ui.screens

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Message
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
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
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
import com.mangatranslator.app.web.HistoryEntry
import com.mangatranslator.app.web.ReadingData
import com.mangatranslator.app.web.ChapterImageResult
import com.mangatranslator.app.web.ChapterTranslator
import com.mangatranslator.app.web.LinkRewriter
import com.mangatranslator.app.web.PageFetcher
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
import kotlin.coroutines.resume

private const val TAG = "WebReader"
private const val DEFAULT_STATUS = "صفحه را باز کنید و سپس «ترجمه چپتر» را بزنید."
private fun esc(t: String) = android.text.Html.escapeHtml(t)

/** صفحه‌ی «تب جدید»: راهنما + ادامه خواندن (لینک‌های مستقیم). */
private fun welcomeHtml(history: List<HistoryEntry>): String {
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


/** آدرس کوتاه‌شده مثل مرورگرها: فقط دامنه (بدون www). */
private fun displayUrl(url: String?): String {
    if (url.isNullOrBlank()) return ""
    return try { android.net.Uri.parse(url).host?.removePrefix("www.") ?: url } catch (e: Exception) { url }
}

private fun isInternal(url: String?) = url == null || url.startsWith("about:") || url.startsWith("data:")

private fun WebView.loadWelcome(history: List<HistoryEntry>) =
    loadDataWithBaseURL(null, welcomeHtml(history), "text/html", "utf-8", null)

/** پل ایمن JS → اندروید. فقط دو متد دارد و ورودی‌ها در سمت اندروید اعتبارسنجی می‌شوند. */
private class ReaderBridge(
    private val scrollCb: (Double) -> Unit,
    private val tapCb: (Int, Int) -> Unit
) {
    @JavascriptInterface fun onScroll(ratio: Double) = scrollCb(ratio)
    @JavascriptInterface fun onBubbleTap(imgId: Int, idx: Int) = tapCb(imgId, idx)
    @JavascriptInterface fun onFetchChunk(rid: Int, part: Int, parts: Int, data: String) =
        PageFetcher.onChunk(rid, part, parts, data)
    @JavascriptInterface fun onFetchError(rid: Int, msg: String) = PageFetcher.onError(rid)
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
    var loading by mutableStateOf(false)
    var progress by mutableIntStateOf(0)
    /** درحال تأیید Cloudflare/کپچا: در این حالت هیچ مسدودسازی یا تزریقی انجام نمی‌شود. */
    @Volatile var challenge = false
    var challengeCount = 0
    var autoSwitched = false
    var findInfo by mutableStateOf("")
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

    val tabs = remember { mutableStateListOf<WebTab>() }
    var activeIdx by remember { mutableIntStateOf(0) }
    var urlTfv by remember { mutableStateOf(TextFieldValue("")) }
    var urlFocused by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    var findOpen by remember { mutableStateOf(false) }
    var findQuery by remember { mutableStateOf("") }
    var linkMenu by remember { mutableStateOf<String?>(null) }
    var linkIsImage by remember { mutableStateOf(false) }
    // مرجع توابعی که بعداً تعریف می‌شوند (برای پنجره‌های جدید/بستن پاپ‌آپ)
    val tabFactory = remember { arrayOfNulls<() -> WebTab>(1) }
    val closeRef = remember { arrayOfNulls<(WebTab) -> Unit>(1) }
    var restored by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var tabsOpen by remember { mutableStateOf(false) }
    var historyOpen by remember { mutableStateOf(false) }
    var history by remember { mutableStateOf<List<HistoryEntry>>(emptyList()) }
    var editing by remember { mutableStateOf<EditTarget?>(null) }
    var editText by remember { mutableStateOf("") }
    val nextId = remember { intArrayOf(0) }
    // تبلیغات همیشه مسدود می‌شوند (گزینه‌ی خاموش‌کردن حذف شده است)
    val adBlockFlag = remember { AtomicBoolean(true) }

    val active: WebTab? = tabs.getOrNull(activeIdx)

    // حالت‌های مرورگر (برای عبور از Cloudflare):
    //  0 = User-Agent اصلی WebView (هماهنگ‌ترین با اثر انگشت واقعی مرورگر؛ پیش‌فرض)
    //  1 = Chrome موبایل (نشانه‌های wv حذف می‌شود)   2 = دسکتاپ
    val defaultUa = remember { WebSettings.getDefaultUserAgent(context) }
    val chromeMobileUa = remember {
        defaultUa.replace("; wv", "").replace(Regex("Version/\\d+\\.\\d+\\s?"), "")
    }
    val desktopUa = remember {
        val ver = Regex("Chrome/([\\d.]+)").find(chromeMobileUa)?.groupValues?.get(1) ?: "124.0.0.0"
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$ver Safari/537.36"
    }
    var uaMode by remember { mutableIntStateOf(0) }
    fun uaFor(mode: Int) = when (mode) { 1 -> chromeMobileUa; 2 -> desktopUa; else -> defaultUa }
    fun uaModeName(mode: Int) = when (mode) { 1 -> "Chrome موبایل"; 2 -> "دسکتاپ"; else -> "پیش‌فرض WebView" }

    fun setUaMode(mode: Int, reload: Boolean) {
        uaMode = mode
        scope.launch { SettingsStore.setUaMode(context, mode) }
        tabs.forEach { it.webView.settings.userAgentString = uaFor(mode) }
        if (reload) active?.webView?.reload()
    }

    fun copyText(text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("url", text))
        android.widget.Toast.makeText(context, "کپی شد", android.widget.Toast.LENGTH_SHORT).show()
    }

    fun shareText(text: String) {
        val i = Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, text) }
        context.startActivity(Intent.createChooser(i, "اشتراک‌گذاری").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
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
        wv.settings.setSupportMultipleWindows(true)        // target=_blank → تب جدید (با پاپ‌آپ‌بند)
        wv.settings.setSupportZoom(true)                    // بزرگ‌نمایی با دو انگشت
        wv.settings.builtInZoomControls = true
        wv.settings.displayZoomControls = false
        wv.settings.databaseEnabled = true
        wv.settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        wv.settings.userAgentString = uaFor(uaMode)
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
        // نگه‌داشتن روی لینک/تصویر: منوی باز کردن در تب جدید، کپی، اشتراک‌گذاری
        wv.setOnLongClickListener {
            val r = wv.hitTestResult
            val extra = r.extra
            val isImage = r.type == WebView.HitTestResult.IMAGE_TYPE
            val isLink = r.type == WebView.HitTestResult.SRC_ANCHOR_TYPE ||
                r.type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE
            if (!extra.isNullOrBlank() && (isImage || isLink) && !extra.startsWith("data:")) {
                linkIsImage = isImage
                linkMenu = extra
                true
            } else false
        }
        wv.setFindListener { ordinal, count, _ ->
            tab.findInfo = if (count == 0) "۰" else "${ordinal + 1}/$count"
        }

        wv.webChromeClient = object : WebChromeClient() {
            override fun onReceivedTitle(view: WebView, title: String?) {
                if (!isInternal(view.url) && !title.isNullOrBlank()) tab.title = title
            }

            override fun onProgressChanged(view: WebView, newProgress: Int) {
                if (isInternal(view.url)) return
                tab.progress = newProgress
                tab.loading = newProgress < 100
            }

            // target=_blank / window.open: فقط با لمس کاربر تب جدید باز می‌شود (پاپ‌آپ‌بند)
            override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
                if (!isUserGesture) return false
                val nt = tabFactory[0]?.invoke() ?: return false
                val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
                transport.webView = nt.webView
                resultMsg.sendToTarget()
                activeIdx = tabs.lastIndex
                return true
            }

            override fun onCloseWindow(window: WebView) {
                scope.launch { closeRef[0]?.invoke(tab) }
            }
        }

        wv.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                // لینک‌های ouo.io?s=... → مستقیم به مقصد
                LinkRewriter.rewrite(request.url.toString())?.let { tab.pageHost[0] = null; view.loadUrl(it); return true }
                val scheme = request.url.scheme
                // about/data/blob/javascript: بخشی از کار صفحه‌ی تأیید Cloudflare/کپچا است؛ مسدود نمی‌شود
                if (scheme == "about" || scheme == "data" || scheme == "blob" || scheme == "javascript") return false
                if (scheme != "http" && scheme != "https") return true       // intent:// market:// و …
                // ریدایرکت تبلیغاتی با جاوااسکریپت (بدون لمس کاربر، به دامنه‌ی بی‌ربط)
                if (request.isForMainFrame && !request.isRedirect &&
                    AdBlocker.looksLikeAdNavigation(request.url, tab.pageHost[0], request.hasGesture())
                ) {
                    tab.status = "ریدایرکت تبلیغاتی مسدود شد"
                    return true
                }
                return false
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) {
                    tab.loading = false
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
                if (!tab.challenge && adBlockFlag.get() && !request.isForMainFrame && AdBlocker.shouldBlock(request.url, tab.pageHost[0])) {
                    return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                }
                return null
            }

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                LinkRewriter.rewrite(url)?.let {
                    tab.pageHost[0] = null
                    view.stopLoading(); view.loadUrl(it); return
                }
                // صفحه‌ی تبلیغاتی: در تب تازه‌ساخته‌ی پاپ‌آپ، تب بسته می‌شود؛ وگرنه فقط بارگذاری قطع می‌شود
                if (AdBlocker.isAdHost(url)) {
                    view.stopLoading()
                    if (tab.url.isBlank()) scope.launch { closeRef[0]?.invoke(tab) }
                    else tab.status = "صفحه‌ی تبلیغاتی مسدود شد"
                    return
                }
                if (isInternal(url)) return   // صفحه خوش‌آمد
                tab.loading = true
                tab.progress = 5
                // عمداً اینجا هیچ اسکریپتی تزریق نمی‌کنیم: ممکن است صفحه‌ی تأیید Cloudflare باشد؛
                // تزریق فقط بعد از اتمام صفحه و غیر‌تأیید بودن آن انجام می‌شود (onPageFinished).
                tab.restoreJob?.cancel()
                tab.userTouched = false
                tab.trackScroll = false
                tab.overlayFiles.clear()
                tab.job?.cancel()
                tab.running = false
                tab.total = 0; tab.done = 0; tab.failed = 0; tab.translatedCount = 0
                tab.showingOriginal = false
                tab.findInfo = ""
                tab.url = url                       // آخرین آدرس تب (ذخیره می‌شود)
                tab.pageHost[0] = try { android.net.Uri.parse(url).host?.lowercase() } catch (e: Exception) { null }
                tab.status = "در حال بارگذاری صفحه…"
            }

            override fun onPageFinished(view: WebView, url: String) {
                tab.loading = false
                if (isInternal(url)) return
                tab.progress = 100
                CookieManager.getInstance().flush()          // کوکی‌ها (مثل cf_clearance) ماندگار شوند
                // صفحه‌ی تأیید Cloudflare/کپچا: هیچ دخالتی نمی‌کنیم تا تأیید بدون مشکل کامل شود
                val ttl = (view.title ?: "").lowercase()
                val challenge = AdBlocker.isChallengeHost(url) || ttl.contains("just a moment") ||
                    ttl.contains("attention required") || ttl.contains("checking your browser") ||
                    ttl.contains("ddos-guard") || ttl.contains("verify you are human")
                if (challenge) {
                    tab.challenge = true
                    tab.challengeCount++
                    if (tab.challengeCount >= 3 && !tab.autoSwitched) {
                        // حلقه‌ی تأیید: یک‌بار خودکار حالت مرورگر را عوض می‌کنیم و دوباره امتحان می‌کنیم
                        tab.autoSwitched = true
                        tab.challengeCount = 0
                        val next = (uaMode + 1) % 3
                        setUaMode(next, reload = false)
                        tab.status = "حلقه‌ی تأیید Cloudflare؛ حالت مرورگر خودکار به «${uaModeName(next)}» عوض شد…"
                        view.reload()
                        return
                    }
                    tab.status = if (tab.challengeCount >= 2)
                        "هنوز در تأیید Cloudflare هستید. اگر تیک آمد آن را بزنید؛ اگر حلقه شد از منو «حالت مرورگر» را عوض کنید و VPN را ثابت نگه دارید."
                    else
                        "تأیید امنیتی (Cloudflare/کپچا): چند ثانیه صبر کنید یا اگر تیک آمد آن را بزنید؛ بعد از تأیید صفحه خودکار باز می‌شود."
                    return
                }
                tab.challenge = false
                tab.challengeCount = 0
                tab.autoSwitched = false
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
        t.pendingUrl?.let { t.pendingUrl = null; t.pageHost[0] = null; t.webView.loadUrl(it) }
    }

    fun destroyTab(t: WebTab) {
        t.job?.cancel()
        (t.webView.parent as? ViewGroup)?.removeView(t.webView)
        t.webView.stopLoading()
        t.webView.destroy()
    }

    fun newTab(url: String? = null) {
        val t = createTab()
        if (url == null) {
            t.webView.loadWelcome(history)
        } else {
            t.pageHost[0] = null
            t.webView.loadUrl(LinkRewriter.rewrite(url) ?: url)
        }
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
            t.webView.loadWelcome(history)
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

    tabFactory[0] = { createTab() }
    closeRef[0] = { t -> val i = tabs.indexOf(t); if (i >= 0) closeTab(i) }

    fun tabsJson(): String = JSONObject()
        .put("active", activeIdx)
        .put("tabs", JSONArray().also { arr ->
            tabs.forEach { arr.put(JSONObject().put("url", it.url).put("title", it.title)) }
        })
        .toString()

    // ── بازیابی تب‌ها هنگام ورود (آخرین URL و ساختار تب‌ها) ──
    LaunchedEffect(Unit) {
        translator.cleanup(3L * 24 * 60 * 60 * 1000)
        uaMode = SettingsStore.uaModeFlow(context).first()
        history = ReadingData.parseHistory(SettingsStore.historyFlow(context).first())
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
            createTab().webView.loadWelcome(history)
        } else {
            for ((url, title) in entries) {
                val t = createTab()
                t.title = title
                if (url.isBlank()) {
                    t.webView.loadWelcome(history)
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
    // فیلد آدرس همیشه آدرس تب فعال را نشان می‌دهد
    // وقتی کاربر در فیلد نمی‌نویسد، فقط دامنه نشان داده می‌شود (مثل مرورگر)
    LaunchedEffect(active?.id, active?.url, urlFocused) {
        if (!urlFocused) urlTfv = TextFieldValue(displayUrl(active?.url))
    }

    DisposableEffect(Unit) {
        onDispose {
            val json = tabsJson()
            val hist = ReadingData.historyJson(history)
            if (restored) saveScope.launch {
                SettingsStore.setWebTabs(context, json)
                SettingsStore.setHistory(context, hist)
            }
            CookieManager.getInstance().flush()
            tabs.toList().forEach { destroyTab(it) }
            translator.close()
        }
    }

    fun leave() {
        if (restored) {
            val json = tabsJson()
            val hist = ReadingData.historyJson(history)
            saveScope.launch {
                SettingsStore.setWebTabs(context, json)
                SettingsStore.setHistory(context, hist)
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
        val input = urlTfv.text.trim()
        if (input.isEmpty()) return
        val target = when {
            input.startsWith("http://") || input.startsWith("https://") -> input
            // یک کلمه/جمله بدون نقطه یا با فاصله → جستجوی گوگل (نه آدرس)
            input.contains(' ') || !input.contains('.') ->
                "https://www.google.com/search?q=" + android.net.Uri.encode(input)
            else -> "https://$input"
        }
        t.pendingUrl = null
        t.pageHost[0] = null          // ریدایرکت‌های درخواست خود کاربر مسدود نشوند
        focusManager.clearFocus()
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

                val slots = Semaphore(4)   // دانلود/ترجمه‌ی شبکه موازی؛ مرحله‌ی سنگین OCR جداگانه روی ۲ تصویر محدود است
                coroutineScope {
                    order.map { (id, url) ->
                        async {
                            slots.withPermit {
                                val cookie = CookieManager.getInstance().getCookie(url)
                                    ?: CookieManager.getInstance().getCookie(pageUrl)
                                when (val res = translator.process(
                                    url, pageUrl, ua, cookie, srcLang, opacity,
                                    pageFetch = { u -> PageFetcher.fetch(webView, u) }
                                )) {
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
            // ── نوار آدرس شبیه مرورگر: قفل | آدرس | بارگذاری/توقف ──
            val cur0 = active
            val hasUrl = !cur0?.url.isNullOrBlank()
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .weight(1f)
                    .height(38.dp)
                    .clip(RoundedCornerShape(19.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .padding(start = 12.dp, end = 4.dp)
            ) {
                if (hasUrl && !urlFocused) {
                    val secure = cur0?.url?.startsWith("https://") == true
                    Icon(
                        if (secure) Icons.Filled.Lock else Icons.Filled.Warning,
                        contentDescription = if (secure) "اتصال امن" else "اتصال ناامن",
                        tint = if (secure) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    BasicTextField(
                        value = urlTfv,
                        onValueChange = { urlTfv = it },
                        singleLine = true,
                        textStyle = TextStyle(
                            color = MaterialTheme.colorScheme.onSurface,
                            fontSize = 14.sp,
                            textDirection = TextDirection.Ltr
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(onGo = { loadUrl() }),
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { st ->
                                if (st.isFocused && !urlFocused) {
                                    // با فوکوس، آدرس کامل نشان داده و همه‌ی آن انتخاب می‌شود
                                    val full = active?.url.orEmpty()
                                    urlTfv = TextFieldValue(full, TextRange(0, full.length))
                                }
                                urlFocused = st.isFocused
                            }
                    )
                    if (urlTfv.text.isEmpty()) {
                        Text(
                            "جستجو یا آدرس را وارد کنید",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 14.sp,
                            maxLines = 1
                        )
                    }
                }
                IconButton(
                    onClick = {
                        val t = active
                        when {
                            urlFocused -> loadUrl()
                            t != null && t.loading -> { t.webView.stopLoading(); t.loading = false }
                            else -> t?.webView?.reload()
                        }
                    },
                    modifier = Modifier.size(30.dp)
                ) {
                    Icon(
                        when {
                            urlFocused -> Icons.Filled.Search
                            active?.loading == true -> Icons.Filled.Close
                            else -> Icons.Filled.Refresh
                        },
                        contentDescription = "برو / توقف / بارگذاری مجدد",
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            // دکمه‌ی تب‌ها (عدد = تعداد تب‌ها) با منوی پاپ‌آپ
            Box {
                IconButton(onClick = { tabsOpen = true }, modifier = Modifier.size(40.dp)) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(22.dp)
                            .border(2.dp, MaterialTheme.colorScheme.onSurface, RoundedCornerShape(6.dp))
                    ) {
                        Text(
                            tabs.size.coerceAtMost(99).toString(),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                DropdownMenu(
                    expanded = tabsOpen,
                    onDismissRequest = { tabsOpen = false },
                    modifier = Modifier.widthIn(min = 240.dp, max = 320.dp)
                ) {
                    tabs.forEachIndexed { i, t ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    t.label(),
                                    fontSize = 13.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    fontWeight = if (i == activeIdx) FontWeight.Bold else FontWeight.Normal
                                )
                            },
                            onClick = { tabsOpen = false; openTab(i) },
                            trailingIcon = {
                                IconButton(onClick = { closeTab(i) }, modifier = Modifier.size(28.dp)) {
                                    Icon(Icons.Filled.Close, contentDescription = "بستن تب", modifier = Modifier.size(16.dp))
                                }
                            },
                            modifier = Modifier.background(
                                if (i == activeIdx) MaterialTheme.colorScheme.secondaryContainer
                                else MaterialTheme.colorScheme.surface
                            )
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("تب جدید") },
                        leadingIcon = { Icon(Icons.Filled.Add, contentDescription = null) },
                        onClick = { tabsOpen = false; newTab() }
                    )
                }
            }
            Box {
                IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(40.dp)) {
                    Icon(Icons.Filled.MoreVert, contentDescription = "منو")
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text("عقب") },
                        enabled = active?.webView?.canGoBack() == true,
                        onClick = { menuOpen = false; active?.webView?.goBack() }
                    )
                    DropdownMenuItem(
                        text = { Text("جلو") },
                        enabled = active?.webView?.canGoForward() == true,
                        onClick = { menuOpen = false; active?.webView?.goForward() }
                    )
                    DropdownMenuItem(
                        text = { Text("تب جدید") },
                        onClick = { menuOpen = false; newTab() }
                    )
                    DropdownMenuItem(
                        text = { Text("بستن این تب") },
                        onClick = { menuOpen = false; closeTab(activeIdx) }
                    )
                    DropdownMenuItem(
                        text = { Text("جستجو در صفحه") },
                        onClick = { menuOpen = false; findOpen = true }
                    )
                    DropdownMenuItem(
                        text = { Text("کپی لینک صفحه") },
                        enabled = !active?.url.isNullOrBlank(),
                        onClick = { menuOpen = false; active?.url?.let { copyText(it) } }
                    )
                    DropdownMenuItem(
                        text = { Text("اشتراک‌گذاری") },
                        enabled = !active?.url.isNullOrBlank(),
                        onClick = { menuOpen = false; active?.url?.let { shareText(it) } }
                    )
                    DropdownMenuItem(
                        text = { Text("سابقه") },
                        onClick = { menuOpen = false; historyOpen = true }
                    )
                    DropdownMenuItem(
                        text = { Text("حالت مرورگر: ${uaModeName(uaMode)}") },
                        onClick = {
                            menuOpen = false
                            // چرخش: پیش‌فرض WebView ← Chrome موبایل ← دسکتاپ (برای رفع حلقه‌ی Cloudflare)
                            setUaMode((uaMode + 1) % 3, reload = true)
                        }
                    )
                }
            }
        }

        // ── نوار پیشرفت باریک (جای ثابت تا صفحه نپرد) ──
        Box(Modifier.fillMaxWidth().height(2.dp)) {
            val c = active
            if (c != null && c.loading) {
                LinearProgressIndicator(
                    progress = { c.progress.coerceIn(3, 100) / 100f },
                    modifier = Modifier.fillMaxSize()
                )
            }
        }

        // ── جستجو در صفحه ──
        if (findOpen) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().height(44.dp).padding(horizontal = 8.dp)
            ) {
                Box(
                    contentAlignment = Alignment.CenterStart,
                    modifier = Modifier
                        .weight(1f)
                        .height(34.dp)
                        .clip(RoundedCornerShape(17.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .padding(horizontal = 12.dp)
                ) {
                    BasicTextField(
                        value = findQuery,
                        onValueChange = {
                            findQuery = it
                            val w = active?.webView
                            if (it.isBlank()) w?.clearMatches() else w?.findAllAsync(it)
                        },
                        singleLine = true,
                        textStyle = TextStyle(color = MaterialTheme.colorScheme.onSurface, fontSize = 14.sp),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (findQuery.isEmpty()) {
                        Text("جستجو در صفحه", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp)
                    }
                }
                Text(active?.findInfo.orEmpty(), fontSize = 12.sp, modifier = Modifier.padding(horizontal = 6.dp))
                IconButton(onClick = { active?.webView?.findNext(false) }, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Filled.KeyboardArrowUp, contentDescription = "قبلی")
                }
                IconButton(onClick = { active?.webView?.findNext(true) }, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "بعدی")
                }
                IconButton(
                    onClick = { active?.webView?.clearMatches(); findOpen = false; findQuery = "" },
                    modifier = Modifier.size(36.dp)
                ) { Icon(Icons.Filled.Close, contentDescription = "بستن جستجو") }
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

    // ── سابقه ──
    if (historyOpen) {
        HistoryDialog(
            history = history,
            onOpen = { url ->
                historyOpen = false
                active?.let { t -> t.pendingUrl = null; t.pageHost[0] = null; t.webView.loadUrl(url) }
            },
            onDelete = { url -> history = history.filter { it.url != url } },
            onClear = { history = emptyList() },
            onDismiss = { historyOpen = false }
        )
    }

    // ── منوی نگه‌داشتن روی لینک/تصویر ──
    linkMenu?.let { link ->
        AlertDialog(
            onDismissRequest = { linkMenu = null },
            title = { Text(if (linkIsImage) "تصویر" else "لینک", fontSize = 16.sp) },
            text = {
                Column {
                    Text(link, fontSize = 11.sp, maxLines = 3, overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(8.dp))
                    TextButton(onClick = { linkMenu = null; newTab(link) }) { Text("باز کردن در تب جدید") }
                    TextButton(onClick = {
                        linkMenu = null
                        active?.let { t -> t.pendingUrl = null; t.pageHost[0] = null; t.webView.loadUrl(LinkRewriter.rewrite(link) ?: link) }
                    }) { Text("باز کردن در همین تب") }
                    TextButton(onClick = { linkMenu = null; copyText(link) }) { Text("کپی آدرس") }
                    TextButton(onClick = { linkMenu = null; shareText(link) }) { Text("اشتراک‌گذاری") }
                }
            },
            confirmButton = { TextButton(onClick = { linkMenu = null }) { Text("بستن") } }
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
