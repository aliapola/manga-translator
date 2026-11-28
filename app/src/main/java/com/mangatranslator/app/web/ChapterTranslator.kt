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
            .digest("$url|$srcLang|v3|c${if (colloquial) 1 else 0}".toByteArray())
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
        @Suppress("UNUSED_PARAMETER") overlayOpacity: Float
    ): ChapterImageResult = withContext(Dispatchers.Default) {
        val out = fileFor(url, srcLang)
        if (out.exists() && out.length() > 0) return@withContext ChapterImageResult.Done(out)

        val bytes = ImageDownloader.download(url, referer, userAgent, cookie)
        if (bytes == null) {
            AppLogger.error(context, TAG, "download failed: $url")
            return@withContext ChapterImageResult.Failed
        }
        val bmp = decodeMutable(bytes)
        if (bmp == null) {
            AppLogger.error(context, TAG, "decode failed: $url")
            return@withContext ChapterImageResult.Failed
        }

        try {
            val w = bmp.width
            val h = bmp.height
            val blocks = ocrTiles(bmp, ocrScriptForLangCode(srcLang))
            bmp.recycle()
            if (blocks.isEmpty()) return@withContext ChapterImageResult.NoText

            val translations = arrayOfNulls<String>(blocks.size)
            translator.translateAll(blocks.map { it.text }, srcLang, Lang.PERSIAN)
                .collect { (i, tr) -> translations[i] = tr }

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
        } finally {
            if (!bmp.isRecycled) bmp.recycle()
        }
    }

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
     * OCR تکه‌تکه برای تصاویر بلند: هر تکه ۱۶۰۰ پیکسل ارتفاع با ۱۶۰ پیکسل هم‌پوشانی.
     * هر بلاک فقط در تکه‌ای نگه داشته می‌شود که مرکزش در «ناحیه مالکیت» آن تکه است،
     * پس متن‌های ناحیه هم‌پوشانی دوبار ترجمه نمی‌شوند.
     */
    private suspend fun ocrTiles(bmp: Bitmap, script: OcrScript): List<RecognizedBlock> {
        val w = bmp.width
        val h = bmp.height
        val result = mutableListOf<RecognizedBlock>()
        var y = 0
        while (y < h) {
            val bottom = minOf(y + TILE_H, h)
            val isLast = bottom >= h
            val blocks = ocr.recognize(bmp, script, Rect(0, y, w, bottom))
            val ownTop = if (y == 0) 0 else y + OVERLAP / 2
            val ownBottom = if (isLast) h else bottom - OVERLAP / 2
            blocks.filterTo(result) {
                val c = (it.boundingBox.top + it.boundingBox.bottom) / 2
                c >= ownTop && c < ownBottom
            }
            if (isLast) break
            y += TILE_H - OVERLAP
        }
        return result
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
