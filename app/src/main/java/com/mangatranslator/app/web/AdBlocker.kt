package com.mangatranslator.app.web

import android.net.Uri
import org.json.JSONArray

/**
 * سیستم حذف تبلیغات (همیشه روشن):
 *  1) شبکه: درخواست دامنه‌های تبلیغاتی/ردیاب ارسال نمی‌شود (فهرست قابل‌گسترش).
 *  2) الگوی آدرس: درخواست‌های شخص‌ثالث با مسیر شبیه تبلیغ.
 *  3) صفحه: CSS + حذف لایه‌های کلیک‌دزد که به دامنه‌های تبلیغاتی وصل‌اند.
 *  4) پاپ‌آپ و ریدایرکت تبلیغاتی: [isAdHost] و [looksLikeAdNavigation].
 * فقط خود تبلیغ‌ها هدف‌اند؛ هیچ دامنه یا صفحه‌ی غیرتبلیغاتی دست‌کاری نمی‌شود.
 */
object AdBlocker {

    private val domains = listOf(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com", "adservice.google.com",
        "google-analytics.com", "googletagmanager.com", "googletagservices.com", "pagead2.googlesyndication.com",
        "amazon-adsystem.com", "adnxs.com", "adsrvr.org", "casalemedia.com", "openx.net", "pubmatic.com",
        "rubiconproject.com", "criteo.com", "criteo.net", "smartadserver.com", "bidswitch.net", "yieldmo.com",
        "taboola.com", "outbrain.com", "mgid.com", "revcontent.com", "scorecardresearch.com", "quantserve.com",
        "adsterra.com", "highperformanceformat.com", "effectivegatecpm.com", "profitablecpmrate.com",
        "profitablegatecpm.com", "creativecdn.com", "exoclick.com", "exosrv.com", "exdynsrv.com", "realsrv.com",
        "juicyads.com", "trafficjunky.com", "clickadu.com", "hilltopads.net", "adcash.com", "popads.net",
        "popcash.net", "propellerads.com", "propellerclick.com", "onclickads.net", "a-ads.com", "ad-maven.com",
        "admaven.com", "monetag.com", "richpartners.com", "tsyndicate.com", "acscdn.com", "histats.com",
        "statcounter.com", "yadro.ru", "mc.yandex.ru", "ads.yahoo.com", "adform.net", "adskeeper.com",
        "adspyglass.com", "cdn4ads.com", "clksite.com", "dtscout.com", "pushance.com", "pushwhy.com",
        "notix.io", "evadav.com", "zeropark.com", "trk.hilltopads.net",
        "adsco.re", "adtng.com", "ad-delivery.net", "adnium.com", "afcdn.net", "bongacams.com",
        "clickaine.com", "clickadilla.com", "datatechdrift.com", "doubleverify.com", "disqusads.com",
        "ero-advertising.com", "eroadvertising.com", "etargetnet.com", "fpjscdn.net", "gadsme.com",
        "go.oclasrv.com", "oclasrv.com", "onetag-sys.com", "popunderjs.com", "pubfuture-ad.com",
        "servedby-buysellads.com", "syndication.exoclick.com", "tapad.com", "tpmn.io", "trafficstars.com",
        "vidazoo.com", "yllix.com", "zedo.com", "ziffdavis.com", "2mdn.net",
        "moatads.com", "adsafeprotected.com", "serving-sys.com", "contextweb.com", "lijit.com",
        "sharethrough.com", "sovrn.com", "33across.com", "indexww.com", "teads.tv", "inmobi.com",
        "adroll.com", "hotjar.com", "mixpanel.com", "segment.io", "optimizely.com", "newrelic.com",
        "kadam.net", "kadam.io", "mellowads.com", "playgroundads.com", "bidvertiser.com", "ad.gt"
    )

    // مسیرهای مشکوک؛ فقط برای درخواست‌های شخص‌ثالث اعمال می‌شود
    private val pathPatterns = listOf(
        Regex("/pagead/|/adserver|/adframe|/ads/|/ad/banner|/popunder|/popads|/banner_ads|[?&]ad_?(unit|slot|zone)="),
        Regex("(^|/)(ads?|adv|banner)\\.(js|php|html)(\\?|$)"),
        Regex("/(prebid|adsbygoogle|show_ads|adsense|adblock-detect|fuckadblock)[^/]*\\.js")
    )

    private fun hostIn(host: String, list: List<String>): Boolean =
        list.any { host == it || host.endsWith(".$it") }

    private fun baseDomain(host: String): String {
        val parts = host.split('.')
        return if (parts.size <= 2) host else parts.takeLast(2).joinToString(".")
    }

    /** آیا آدرس (مثلاً مقصد یک پاپ‌آپ) متعلق به شبکه‌ی تبلیغاتی است؟ */
    fun isAdHost(url: String): Boolean {
        val host = try { Uri.parse(url).host?.lowercase() } catch (e: Exception) { null } ?: return false
        return hostIn(host, domains)
    }

    /** آیا این آدرس به سایتی غیر از سایت صفحه‌ی باز‌کننده می‌رود؟ (برای تشخیص پاپ‌آپ تبلیغاتی) */
    fun isCrossSite(url: String, pageHost: String?): Boolean {
        if (pageHost == null) return false
        val host = try { Uri.parse(url).host?.lowercase() } catch (e: Exception) { null } ?: return false
        return baseDomain(host) != baseDomain(pageHost)
    }

    /** آیا این ناوبری بدون لمس کاربر به دامنه‌ی بی‌ربط می‌رود (ریدایرکت تبلیغاتی)؟ */
    fun looksLikeAdNavigation(target: Uri, pageHost: String?, hasGesture: Boolean): Boolean {
        if (hasGesture || pageHost == null) return false
        val host = target.host?.lowercase() ?: return false
        if (hostIn(host, domains)) return true
        return baseDomain(host) != baseDomain(pageHost)
    }

    /** آیا این درخواست زیرمنبع باید مسدود شود؟ (ناوبری اصلی صفحه هرگز مسدود نمی‌شود) */
    fun shouldBlock(url: Uri, pageHost: String?): Boolean {
        val host = url.host?.lowercase() ?: return false
        if (hostIn(host, domains)) return true
        val thirdParty = pageHost != null && baseDomain(host) != baseDomain(pageHost)
        if (thirdParty) {
            val full = (url.path ?: "") + (url.query?.let { "?$it" } ?: "")
            if (pathPatterns.any { it.containsMatchIn(full) }) return true
        }
        return false
    }

    private const val JS_TEMPLATE = """
(function(){
  if (window.__mtAds) return; window.__mtAds = true;
  var AD = __DOMAINS__;
  function hostOf(u){ try { return new URL(u, location.href).hostname.toLowerCase(); } catch(e){ return ''; } }
  function isAdHost(h){
    if (!h) return false;
    for (var i = 0; i < AD.length; i++){ if (h === AD[i] || h.endsWith('.' + AD[i])) return true; }
    return false;
  }
  var css = 'ins.adsbygoogle,.adsbygoogle,[id^="google_ads"],[id^="div-gpt-ad"],' +
    'iframe[src*="doubleclick"],iframe[src*="googlesyndication"],iframe[src*="adsterra"],iframe[src*="exoclick"],iframe[src*="propeller"],' +
    '.ad,.ads,.adsbox,.advert,.advertisement,.advertise,.ad-container,.ads-container,.ad-banner,.banner-ad,.ad-wrapper,.ad-slot,' +
    '.sticky-ads,.popup-ad,.pop-ad,[class^="ads-"],[class*=" ads-"],[id^="ads-"],[id^="ad-"],' +
    'a[href*="adsterra"],a[href*="exoclick"],a[href*="propellerads"],[data-ad-slot],[data-ad-client]' +
    '{display:none!important;visibility:hidden!important;height:0!important;min-height:0!important;max-height:0!important;overflow:hidden!important;}';
  var st = document.createElement('style'); st.textContent = css;
  (document.head || document.documentElement).appendChild(st);

  // کلیک روی لینک تبلیغاتی و window.open به دامنه‌ی تبلیغاتی بی‌اثر می‌شود
  document.addEventListener('click', function(e){
    try {
      var a = e.target && e.target.closest ? e.target.closest('a[href]') : null;
      if (a && isAdHost(hostOf(a.href))) { e.preventDefault(); e.stopPropagation(); }
    } catch(x){}
  }, true);
  try {
    var _open = window.open;
    window.open = function(u){
      if (u && isAdHost(hostOf(String(u)))) return null;
      return _open.apply(window, arguments);
    };
  } catch(x){}

  // فقط لایه‌های ثابتی حذف می‌شوند که به دامنه‌ی تبلیغاتی وصل‌اند (iframe/لینک)، یا لایه‌ی شفاف و بی‌متنِ کلیک‌دزد
  function sweep(){
    try {
      var vw = window.innerWidth, vh = window.innerHeight;
      var els = document.querySelectorAll('div,a,iframe,section,ins');
      for (var i = 0; i < els.length; i++) {
        var el = els[i];
        if (el.querySelector && el.querySelector('img[data-mt-id]')) continue;
        if (getComputedStyle(el).position !== 'fixed') continue;
        var refs = [el];
        if (el.querySelectorAll) refs = refs.concat(Array.prototype.slice.call(el.querySelectorAll('iframe,a')));
        var ad = false;
        for (var j = 0; j < refs.length; j++){
          var u = refs[j].src || refs[j].href || '';
          if (u && isAdHost(hostOf(u))) { ad = true; break; }
        }
        if (ad) { el.remove(); continue; }
        var r = el.getBoundingClientRect();
        if (el.tagName === 'A' && r.width >= vw * 0.8 && r.height >= vh * 0.5 &&
            (el.innerText || '').trim() === '') {
          var h = hostOf(el.href || '');
          if (h && h !== location.hostname) el.remove();
        }
      }
    } catch(e){}
  }
  var t = null;
  function later(){ if (t) return; t = setTimeout(function(){ t = null; sweep(); }, 700); }
  new MutationObserver(later).observe(document.documentElement, {childList:true, subtree:true});
  setTimeout(sweep, 1200);
})();
"""

    /** جاوااسکریپت پاکسازی صفحه (idempotent). */
    val COSMETIC_JS: String by lazy {
        JS_TEMPLATE.replace("__DOMAINS__", JSONArray(domains).toString())
    }
}
