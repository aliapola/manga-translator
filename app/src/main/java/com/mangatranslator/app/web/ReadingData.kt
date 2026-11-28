package com.mangatranslator.app.web

import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

/** یک صفحه‌ی خوانده‌شده (تاریخچه + موقعیت اسکرول برای «ادامه خواندن»). */
data class HistoryEntry(
    val url: String,
    val title: String,
    val series: String,
    /** موقعیت اسکرول به‌صورت نسبت ۰ تا ۱ از کل صفحه */
    val scroll: Float,
    val time: Long
)

data class Bookmark(val url: String, val title: String, val time: Long)

object ReadingData {

    private const val MAX_HISTORY = 300

    /** کلید سریال: دامنه + مسیر بدون بخش آخر (مثلاً site/webtoon/name از site/webtoon/name/chapter-12). */
    fun seriesKey(url: String): String {
        val u = try { Uri.parse(url) } catch (e: Exception) { return url }
        val host = u.host ?: return url
        val segs = u.pathSegments.filter { it.isNotBlank() }
        val parent = if (segs.size >= 2) segs.dropLast(1) else segs
        return host + "/" + parent.joinToString("/")
    }

    /** آیا این آدرس شبیه صفحه‌ی یک چپتر است؟ (آخرین بخش مسیر عدد دارد) */
    fun looksLikeChapter(url: String): Boolean {
        val last = try { Uri.parse(url).pathSegments.lastOrNull { it.isNotBlank() } } catch (e: Exception) { null }
        return last != null && last.any { it.isDigit() }
    }

    /** نام خوانای سریال از کلید آن. */
    fun seriesName(series: String): String =
        series.substringAfterLast('/').replace('-', ' ').replace('_', ' ').trim().ifBlank { series }

    fun upsert(list: List<HistoryEntry>, entry: HistoryEntry): List<HistoryEntry> {
        val out = ArrayList<HistoryEntry>(list.size + 1)
        out.add(entry)
        list.filterTo(out) { it.url != entry.url }
        return if (out.size > MAX_HISTORY) out.sortedByDescending { it.time }.take(MAX_HISTORY) else out
    }

    /** برای هر سریال فقط آخرین چپتر خوانده‌شده؛ جدیدترین‌ها اول. */
    fun continueReading(list: List<HistoryEntry>): List<HistoryEntry> =
        list.filter { looksLikeChapter(it.url) }
            .groupBy { it.series }
            .map { (_, v) -> v.maxByOrNull { it.time }!! }
            .sortedByDescending { it.time }

    fun historyJson(list: List<HistoryEntry>): String = JSONArray().also { arr ->
        list.forEach {
            arr.put(JSONObject().put("u", it.url).put("t", it.title).put("s", it.series)
                .put("p", it.scroll.toDouble()).put("d", it.time))
        }
    }.toString()

    fun parseHistory(json: String): List<HistoryEntry> = try {
        val arr = JSONArray(json)
        List(arr.length()) {
            val o = arr.getJSONObject(it)
            HistoryEntry(o.getString("u"), o.optString("t"), o.optString("s"),
                o.optDouble("p", 0.0).toFloat(), o.optLong("d"))
        }
    } catch (e: Exception) { emptyList() }

    fun bookmarksJson(list: List<Bookmark>): String = JSONArray().also { arr ->
        list.forEach { arr.put(JSONObject().put("u", it.url).put("t", it.title).put("d", it.time)) }
    }.toString()

    fun parseBookmarks(json: String): List<Bookmark> = try {
        val arr = JSONArray(json)
        List(arr.length()) {
            val o = arr.getJSONObject(it)
            Bookmark(o.getString("u"), o.optString("t"), o.optLong("d"))
        }
    } catch (e: Exception) { emptyList() }
}
