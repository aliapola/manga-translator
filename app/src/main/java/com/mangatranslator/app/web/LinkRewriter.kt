package com.mangatranslator.app.web

import android.net.Uri
import java.net.URLDecoder

/**
 * لینک‌های کوتاه‌کننده‌ای مثل
 *   https://ouo.io/qs/XXXX?s=https://site.com/page
 * را مستقیم به مقدار پارامتر `s` (مقصد واقعی) تبدیل می‌کند.
 * هم روی ناوبری WebView (کلیک، ریدایرکت، آدرس واردشده) و هم روی لینک/دکمه‌های داخل صفحه (JS) اعمال می‌شود.
 * برای دامنه‌های دیگر با همین ساختار، آن‌ها را به [HOSTS] و به لیست HOSTS داخل [JS] اضافه کنید.
 */
object LinkRewriter {

    private val HOSTS = listOf("ouo.io", "ouo.press")
    private val PARAM = Regex("[?&]s=")
    private val ENCODED_URL = Regex("^https?%", RegexOption.IGNORE_CASE)

    /** آدرس مقصد را برمی‌گرداند، یا null اگر این لینک از این نوع نیست. */
    fun rewrite(url: String): String? {
        val host = try { Uri.parse(url).host?.lowercase() } catch (e: Exception) { null } ?: return null
        if (HOSTS.none { host == it || host.endsWith(".$it") }) return null
        val m = PARAM.find(url) ?: return null
        var target = url.substring(m.range.last + 1)
        if (ENCODED_URL.containsMatchIn(target)) {
            target = try { URLDecoder.decode(target, "UTF-8") } catch (e: Exception) { target }
        }
        return if (target.startsWith("http://") || target.startsWith("https://")) target else null
    }

    /** جاوااسکریپت تزریقی: href همه لینک‌ها/دکمه‌ها را عوض می‌کند و کلیک‌ها را هم رهگیری می‌کند. */
    val JS = """
(function(){
  if (window.__mtLinks) return; window.__mtLinks = true;
  var HOSTS = ['ouo.io', 'ouo.press'];
  function target(h){
    try {
      if (!h) return null;
      var u = new URL(h, location.href), ok = false;
      for (var i = 0; i < HOSTS.length; i++){
        if (u.hostname === HOSTS[i] || u.hostname.endsWith('.' + HOSTS[i])) ok = true;
      }
      if (!ok) return null;
      var m = String(h).match(/[?&]s=(.*)${'$'}/);
      if (!m) return null;
      var t = m[1];
      if (/^https?%/i.test(t)) { try { t = decodeURIComponent(t); } catch(e){} }
      return /^https?:\/\//i.test(t) ? t : null;
    } catch(e){ return null; }
  }
  function fix(){
    var els = document.querySelectorAll('a[href],[data-href],[data-url]');
    for (var i = 0; i < els.length; i++){
      var el = els[i], attrs = ['href', 'data-href', 'data-url'];
      for (var j = 0; j < attrs.length; j++){
        var v = el.getAttribute(attrs[j]);
        if (v){ var t = target(v); if (t) el.setAttribute(attrs[j], t); }
      }
    }
  }
  document.addEventListener('click', function(e){
    var a = e.target && e.target.closest ? e.target.closest('a[href]') : null;
    if (!a) return;
    var t = target(a.getAttribute('href'));
    if (t){ e.preventDefault(); e.stopPropagation(); location.href = t; }
  }, true);
  fix();
  new MutationObserver(fix).observe(document.documentElement, {
    childList: true, subtree: true, attributes: true, attributeFilter: ['href', 'data-href', 'data-url']
  });
})();
"""
}
