package com.mangatranslator.app.web

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import com.mangatranslator.app.ocr.OcrProcessor
import com.mangatranslator.app.ocr.RecognizedBlock
import com.mangatranslator.app.ocr.OcrScript
import com.mangatranslator.app.ocr.ocrScriptForLangCode
import com.mangatranslator.app.translation.Lang
import com.mangatranslator.app.translation.TranslationManager
import com.mangatranslator.app.util.AppLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

sealed class ChapterImageResult {
    data class Done(val file: File) : ChapterImageResult()
    object NoText : ChapterImageResult()
    object Failed : ChapterImageResult()
}

/**
 * یک تصویر چپتر را کامل پردازش می‌کند:
 * دانلود -> دیکد -> OCR تکه‌تکه (برای تصاویر بلند وبتون) -> ترجمه موازی ->
 * کشیدن ترجمه روی تصویر -> ذخیره JPEG در کش.
 * نتیجه روی دیسک کش می‌شود؛ بار بعد همان چپتر فوری باز می‌شود.
 */
class ChapterTranslator(private val context: Context) {

    private val ocr = OcrProcessor()
    /** سقف تصاویری که همزمان دانلود/دیکد/OCR می‌شوند (حافظه). */
    private val ocrGate = Semaphore(2)
    private val translator = TranslationManager(context)
    val dir: File = File(context.cacheDir, "webreader").apply { mkdirs() }

    @Volatile private var colloquial = true

    fun setConfig(email: String, colloquial: Boolean) {
        this.colloquial = colloquial
        translator.updateConfig(email, colloquial)
    }

    /** فایل کش (JSON مختصات و متن ترجمه‌ها). کلید شامل سبک (محاوره‌ای یا نه) است تا با تغییر تنظیمات دوباره ترجمه شود. */
    fun fileFor(url: String, srcLang: String): File {
        val md = MessageDigest.getInstance("MD5")
            .digest("$url|$srcLang|v4|c${if (colloquial) 1 else 0}".toByteArray())
        return File(dir, md.joinToString("") { "%02x".format(it) } + ".json")
    }

    /**
     * خروجی Done یک فایل JSON است: {"w":..,"h":..,"b":[{"x","y","w","h","t"}]}.
     * ترجمه به‌صورت متن HTML روی تصویر قرار می‌گیرد (نه پخته‌شده در تصویر)، پس همیشه شفاف و تیز است.
     */
    suspend fun process(
        url: String,
        referer: String,
        userAgent: String,
        cookie: String?,
        srcLang: String,
        @Suppress("UNUSED_PARAMETER") overlayOpacity: Float,
        /** دریافت تصویر از داخل خود صفحه (با کوکی، نشست و پشته‌ی شبکه‌ی خود مرورگر). */
        pageFetch: (suspend (String) -> ByteArray?)? = null
    ): ChapterImageResult = withContext(Dispatchers.Default) {
        val out = fileFor(url, srcLang)
        if (out.exists() && out.length() > 0) return@withContext ChapterImageResult.Done(out)

        try {
            // مرحله‌ی سنگین (حافظه/CPU): دانلود + دیکد + OCR؛ فقط ۲ تصویر همزمان
            val ocrRes = ocrStage(url, referer, userAgent, cookie, srcLang, pageFetch)
                ?: return@withContext ChapterImageResult.Failed
            val blocks = ocrRes.blocks
            if (blocks.isEmpty()) return@withContext ChapterImageResult.NoText

            // مرحله‌ی شبکه: ترجمه؛ بدون نگه‌داشتن تصویر در حافظه، پس تصاویر بیشتری همزمان پیش می‌روند
            val translations = arrayOfNulls<String>(blocks.size)
            translator.translateAll(blocks.map { it.text }, srcLang, Lang.PERSIAN)
                .collect { (i, tr) -> translations[i] = tr }

            val w = ocrRes.w
            val h = ocrRes.h
            val arr = JSONArray()
            for (i in blocks.indices) {
                val tr = translations[i] ?: continue
                val b = blocks[i].boundingBox
                // کادر OCR دور متن تنگ است؛ کمی بزرگ‌ترش می‌کنیم تا لبه‌های متن اصلی بیرون نزند
                val pad = maxOf(6, (minOf(b.width(), b.height()) * 0.10f).toInt())
                val x0 = (b.left - pad).coerceIn(0, w)
                val y0 = (b.top - pad).coerceIn(0, h)
                val x1 = (b.right + pad).coerceIn(0, w)
                val y1 = (b.bottom + pad).coerceIn(0, h)
                if (x1 - x0 <= 0 || y1 - y0 <= 0) continue
                arr.put(JSONObject().put("x", x0).put("y", y0).put("w", x1 - x0).put("h", y1 - y0).put("t", tr).put("o", blocks[i].text))
            }
            if (arr.length() == 0) return@withContext ChapterImageResult.Failed

            val json = JSONObject().put("w", w).put("h", h).put("b", arr).toString()
            val tmp = File(dir, out.name + ".tmp")
            tmp.writeText(json)
            if (!tmp.renameTo(out)) return@withContext ChapterImageResult.Failed
            ChapterImageResult.Done(out)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            AppLogger.error(context, TAG, "process failed: $url", e)
            ChapterImageResult.Failed
        }
    }

    private class OcrResult(val w: Int, val h: Int, val blocks: List<RecognizedBlock>)

    /** null = دانلود/دیکد ناموفق؛ blocks خالی = متنی پیدا نشد. */
    private suspend fun ocrStage(
        url: String, referer: String, userAgent: String, cookie: String?, srcLang: String,
        pageFetch: (suspend (String) -> ByteArray?)?
    ): OcrResult? = ocrGate.withPermit {
        val bytes = fetchBytes(url, referer, userAgent, cookie, pageFetch)
        if (bytes == null) {
            AppLogger.error(context, TAG, "download failed: $url")
            return@withPermit null
        }
        val bmp = decodeMutable(bytes)
        if (bmp == null) {
            AppLogger.error(context, TAG, "decode failed: $url")
            return@withPermit null
        }
        try {
            OcrResult(bmp.width, bmp.height, mergeBlocks(ocrTiles(bmp, ocrScriptForLangCode(srcLang)), srcLang))
        } finally {
            bmp.recycle()
        }
    }

    /**
     * ترتیب دریافت: اگر تصویر هم‌دامنه‌ی صفحه است، اول از داخل خود صفحه (WebView)، چون کوکی/TLS مرورگر
     * معتبر است (دقیقاً مثل خود مرورگر)؛ در غیر این صورت اول OkHttp و بعد صفحه.
     */
    private suspend fun fetchBytes(
        url: String, referer: String, userAgent: String, cookie: String?,
        pageFetch: (suspend (String) -> ByteArray?)?
    ): ByteArray? {
        val same = sameBaseDomain(url, referer)
        if (same && pageFetch != null) pageFetch(url)?.let { return it }
        ImageDownloader.download(url, referer, userAgent, cookie)?.let { return it }
        if (!same && pageFetch != null) return pageFetch(url)
        return null
    }

    private fun sameBaseDomain(a: String, b: String): Boolean = try {
        fun base(u: String): String {
            val h = java.net.URI(u).host?.lowercase() ?: return ""
            val p = h.split('.')
            return if (p.size <= 2) h else p.takeLast(2).joinToString(".")
        }
        base(a).isNotEmpty() && base(a) == base(b)
    } catch (e: Exception) { false }

    /** دیکد با سقف حافظه (حدود ۱۶ میلیون پیکسل) تا تصاویر خیلی بلند OOM نشوند. */
    private fun decodeMutable(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while ((bounds.outWidth / sample).toLong() * (bounds.outHeight / sample) > MAX_PIXELS) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inMutable = true
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
        if (decoded.isMutable) return decoded
        return decoded.copy(Bitmap.Config.ARGB_8888, true).also { decoded.recycle() }
    }

    /**
     * خط‌های جداگانه‌ی یک حباب (که OCR گاهی جدا برمی‌گرداند) را در یک بلاک ادغام می‌کند:
     * یک ترجمه‌ی کامل و یک کادر، به‌جای چند کادر کنار هم که روی هم می‌افتند.
     */
    private fun mergeBlocks(blocks: List<RecognizedBlock>, srcLang: String): List<RecognizedBlock> {
        val n = blocks.size
        if (n < 2) return blocks
        val parent = IntArray(n) { it }
        val size = IntArray(n) { 1 }
        fun find(x: Int): Int {
            var r = x
            while (parent[r] != r) { parent[r] = parent[parent[r]]; r = parent[r] }
            return r
        }
        for (i in 0 until n) for (j in i + 1 until n) {
            if (!shouldMerge(blocks[i], blocks[j])) continue
            val a = find(i); val b = find(j)
            if (a == b || size[a] + size[b] > 8) continue      // سقف ۸ خط برای جلوگیری از ادغام بیش‌ازحد
            parent[b] = a; size[a] += size[b]
        }
        val groups = LinkedHashMap<Int, MutableList<RecognizedBlock>>()
        for (i in 0 until n) groups.getOrPut(find(i)) { mutableListOf() }.add(blocks[i])
        val sep = if (srcLang == "ja" || srcLang == "zh") "" else " "
        return groups.values.map { g ->
            if (g.size == 1) g[0] else {
                val vertical = g.any { it.isLikelyVertical }
                val ordered = if (vertical)
                    g.sortedWith(compareByDescending<RecognizedBlock> { it.boundingBox.right }.thenBy { it.boundingBox.top })
                else
                    g.sortedWith(compareBy<RecognizedBlock> { it.boundingBox.top }.thenBy { it.boundingBox.left })
                val box = Rect(ordered[0].boundingBox)
                ordered.forEach { box.union(it.boundingBox) }
                RecognizedBlock(
                    text = ordered.joinToString(sep) { it.text.trim() },
                    boundingBox = box,
                    isLikelyVertical = vertical
                )
            }
        }
    }

    /** دو بلاک زیر هم (یا کنار هم برای متن عمودی) که فاصله‌شان از یک خط کمتر است، یک حباب‌اند. */
    private fun shouldMerge(a: RecognizedBlock, b: RecognizedBlock): Boolean {
        val ra = a.boundingBox
        val rb = b.boundingBox
        return when {
            a.isLikelyVertical && b.isLikelyVertical -> {
                val overlapY = minOf(ra.bottom, rb.bottom) - maxOf(ra.top, rb.top)
                val gapX = maxOf(rb.left - ra.right, ra.left - rb.right)
                overlapY >= 0.4f * minOf(ra.height(), rb.height()) && gapX <= 0.9f * minOf(ra.width(), rb.width())
            }
            !a.isLikelyVertical && !b.isLikelyVertical -> {
                val overlapX = minOf(ra.right, rb.right) - maxOf(ra.left, rb.left)
                val gapY = maxOf(rb.top - ra.bottom, ra.top - rb.bottom)
                overlapX >= 0.4f * minOf(ra.width(), rb.width()) && gapY <= 0.9f * minOf(ra.height(), rb.height())
            }
            else -> false
        }
    }

    private class Tile(val y: Int, val bottom: Int, val isLast: Boolean)

    /**
     * OCR تکه‌تکه برای تصاویر بلند: هر تکه ۱۶۰۰ پیکسل ارتفاع با ۱۶۰ پیکسل هم‌پوشانی؛ ۲ تکه همزمان.
     * هر بلاک فقط در تکه‌ای نگه داشته می‌شود که مرکزش در «ناحیه مالکیت» آن تکه است،
     * پس متن‌های ناحیه هم‌پوشانی دوبار ترجمه نمی‌شوند.
     */
    private suspend fun ocrTiles(bmp: Bitmap, script: OcrScript): List<RecognizedBlock> = coroutineScope {
        val w = bmp.width
        val h = bmp.height
        val tiles = ArrayList<Tile>()
        var y = 0
        while (y < h) {
            val bottom = minOf(y + TILE_H, h)
            val last = bottom >= h
            tiles.add(Tile(y, bottom, last))
            if (last) break
            y += TILE_H - OVERLAP
        }
        val gate = Semaphore(2)
        tiles.map { t ->
            async {
                val blocks = gate.withPermit { ocr.recognize(bmp, script, Rect(0, t.y, w, t.bottom)) }
                val ownTop = if (t.y == 0) 0 else t.y + OVERLAP / 2
                val ownBottom = if (t.isLast) h else t.bottom - OVERLAP / 2
                blocks.filter {
                    val c = (it.boundingBox.top + it.boundingBox.bottom) / 2
                    c >= ownTop && c < ownBottom
                }
            }
        }.awaitAll().flatten()
    }

    /** ترجمه‌ی اصلاح‌شده‌ی یک حباب را برای دفعات بعد (و چپترهای دیگر) به خاطر می‌سپارد. */
    fun saveEdit(original: String, srcLang: String, edited: String) =
        translator.saveUserEdit(original, srcLang, edited)

    /** متن یک حباب را در فایل کش چپتر عوض می‌کند تا با باز کردن دوباره هم باقی بماند. */
    suspend fun updateBlock(file: File, idx: Int, text: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val obj = JSONObject(file.readText())
            val b = obj.getJSONArray("b").optJSONObject(idx) ?: return@withContext false
            b.put("t", text)
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(obj.toString())
            tmp.renameTo(file)
        } catch (e: Exception) {
            false
        }
    }

    /** حذف فایل‌های کش قدیمی‌تر از [maxAgeMs]. */
    fun cleanup(maxAgeMs: Long) {
        val now = System.currentTimeMillis()
        dir.listFiles()?.forEach { if (now - it.lastModified() > maxAgeMs) it.delete() }
    }

    fun clearAll() {
        dir.listFiles()?.forEach { it.delete() }
    }

    fun close() {
        ocr.close()
        translator.close()
    }

    companion object {
        private const val TAG = "ChapterTranslator"
        private const val TILE_H = 1600
        private const val OVERLAP = 160
        private const val MAX_PIXELS = 16_000_000L
    }
}
