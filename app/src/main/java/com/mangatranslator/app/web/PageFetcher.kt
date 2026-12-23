package com.mangatranslator.app.web

import android.util.Base64
import android.webkit.WebView
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

/**
 * دریافت تصویر از داخل خود صفحه (fetch در WebView): همان کوکی cf_clearance، User-Agent و
 * پشته‌ی شبکه‌ی Chrome که صفحه را باز کرده است؛ پس برای سایت‌های پشت Cloudflare بهتر از OkHttp جواب می‌دهد.
 * (برای تصاویر هم‌دامنه کار می‌کند؛ برای دامنه‌های دیگر که CORS ندارند، OkHttp جایگزین است.)
 * داده به‌صورت تکه‌های base64 از طریق پل MTBridge می‌رسد.
 */
object PageFetcher {
    private val pending = ConcurrentHashMap<Int, CompletableDeferred<ByteArray?>>()
    private val chunks = ConcurrentHashMap<Int, Array<String?>>()
    private val rnd = SecureRandom()

    /** از پل JS صدا زده می‌شود. rid ناشناخته یا نامعتبر نادیده گرفته می‌شود. */
    fun onChunk(rid: Int, part: Int, parts: Int, data: String) {
        if (!pending.containsKey(rid)) return
        if (parts <= 0 || parts > 400 || part < 0 || part >= parts) return
        val arr = chunks.getOrPut(rid) { arrayOfNulls(parts) }
        if (arr.size != parts) return
        arr[part] = data
        if (arr.all { it != null }) {
            chunks.remove(rid)
            val bytes = try { Base64.decode(arr.joinToString(""), Base64.DEFAULT) } catch (e: Exception) { null }
            pending.remove(rid)?.complete(bytes)
        }
    }

    fun onError(rid: Int) {
        chunks.remove(rid)
        pending.remove(rid)?.complete(null)
    }

    suspend fun fetch(webView: WebView, url: String, timeoutMs: Long = 30_000): ByteArray? {
        val rid = 1 + rnd.nextInt(Int.MAX_VALUE - 1)
        val d = CompletableDeferred<ByteArray?>()
        pending[rid] = d
        try {
            withContext(Dispatchers.Main) {
                webView.evaluateJavascript(
                    "window.MT_fetchImg && window.MT_fetchImg($rid, ${JSONObject.quote(url)});", null
                )
            }
            return try {
                withTimeout(timeoutMs) { d.await() }
            } catch (e: TimeoutCancellationException) {
                null
            }
        } finally {
            pending.remove(rid)
            chunks.remove(rid)
        }
    }
}
