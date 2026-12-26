package com.mangatranslator.app.web

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import android.webkit.CookieManager
import okhttp3.ConnectionPool
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * دانلود تصاویر صفحه وب با همان هویت WebView (User-Agent، Referer و کوکی)،
 * تا سایت‌هایی که hotlink را می‌بندند یا کوکی/نشست می‌خواهند هم کار کنند.
 */
object ImageDownloader {

    private const val MAX_BYTES = 30L * 1024 * 1024

    /**
     * مثل مرورگر واقعی: کوکی‌ها از همان CookieManager خود WebView خوانده و (از جمله روی ریدایرکت‌ها) فرستاده می‌شوند،
     * و Set-Cookie پاسخ‌ها هم در همان‌جا ذخیره می‌شود تا نشست بین WebView و دانلودها یکی باشد.
     */
    private val jar = object : CookieJar {
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            val cm = CookieManager.getInstance()
            cookies.forEach { cm.setCookie(url.toString(), it.toString()) }
        }

        override fun loadForRequest(url: HttpUrl): List<Cookie> {
            val raw = CookieManager.getInstance().getCookie(url.toString()) ?: return emptyList()
            return raw.split(";").mapNotNull { Cookie.parse(url, it.trim()) }
        }
    }

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .cookieJar(jar)
            .connectionPool(ConnectionPool(8, 5, TimeUnit.MINUTES))
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .callTimeout(45, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    private fun acceptLanguage(): String {
        val tag = java.util.Locale.getDefault().toLanguageTag()
        return if (tag.startsWith("en")) "$tag,en;q=0.9" else "$tag,en-US;q=0.8,en;q=0.7"
    }

    private fun sameSite(a: String, b: String): Boolean = try {
        java.net.URI(a).host == java.net.URI(b).host
    } catch (e: Exception) { false }

    @Suppress("UNUSED_PARAMETER")   // کوکی از CookieJar (CookieManager مرورگر) خوانده می‌شود
    suspend fun download(url: String, referer: String, userAgent: String, cookie: String?): ByteArray? =
        withContext(Dispatchers.IO) {
            repeat(2) {
                try {
                    val req = Request.Builder().url(url)
                        .header("User-Agent", userAgent)
                        .header("Referer", referer)
                        .header("Accept-Language", acceptLanguage())
                        .header("Sec-Fetch-Dest", "image")
                        .header("Sec-Fetch-Mode", "no-cors")
                        .header("Sec-Fetch-Site", if (sameSite(url, referer)) "same-origin" else "cross-site")
                        .header("Accept", "image/webp,image/png,image/jpeg,image/*;q=0.8,*/*;q=0.5")
                        .build()
                    client.newCall(req).execute().use { r ->
                        if (r.isSuccessful) {
                            val body = r.body ?: return@use
                            if (body.contentLength() in 1..MAX_BYTES || body.contentLength() < 0) {
                                val bytes = body.bytes()
                                if (bytes.size.toLong() <= MAX_BYTES && bytes.isNotEmpty()) return@withContext bytes
                            }
                        }
                    }
                } catch (e: Exception) {
                    // تلاش دوباره
                }
            }
            null
        }
}
