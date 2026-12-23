package com.mangatranslator.app.web

import android.net.Uri

/**
 * سیستم حذف تبلیغات (همیشه روشن) — سازگار با Cloudflare/کپچا:
 *  1) شبکه: درخواست دامنه‌های تبلیغاتی/ردیاب ارسال نمی‌شود (فهرست قابل‌گسترش).
 *  2) الگوی آدرس: درخواست‌های شخص‌ثالث با مسیر شبیه تبلیغ.
 *  3) صفحه: CSS + جاوااسکریپت پاکسازی بنر/لایه‌های مزاحم؛ در صفحه‌ی تأیید Cloudflare/کپچا هیچ دخالتی نمی‌کند.
 *  4) پاپ‌آپ و ریدایرکت تبلیغاتی: [isAdHost] و [looksLikeAdNavigation].
 */
object AdBlocker {

    /** دامنه‌هایی که هرگز مسدود نمی‌شوند (تأیید Cloudflare، کپچا، کتابخانه‌های لازم). */
    private val allow = listOf(
        "cloudflare.com", "cloudflare.net", "cloudflarestream.com",
        "hcaptcha.com", "recaptcha.net", "gstatic.com", "turnstile.com",
        "jsdelivr.net", "unpkg.com", "bootstrapcdn.com", "jquery.com", "fontawesome.com"
    )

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
        // افزوده‌شده
        "adsco.re", "adtng.com", "ad-delivery.net", "adnium.com", "afcdn.net", "bongacams.com",
        "clickaine.com", "clickadilla.com", "datatechdrift.com", "doubleverify.com", "disqusads.com",
        "ero-advertising.com", "eroadvertising.com", "etargetnet.com", "fpjscdn.net", "gadsme.com",
        "go.oclasrv.com", "oclasrv.com", "onetag-sys.com", "popunderjs.com", "pubfuture-ad.com",
        "servedby-buysellads.com", "syndication.exoclick.com", "tapad.com", "tpmn.io", "trafficstars.com",
        "tsyndicate.com", "vidazoo.com", "yllix.com", "zedo.com", "ziffdavis.com", "2mdn.net",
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

    /** آیا آدرس (مثلاً مقصد یک پاپ‌آپ یا ریدایرکت) متعلق به شبکه‌ی تبلیغاتی است؟ */
    fun isAdHost(url: String): Boolean {
        val host = try { Uri.parse(url).host?.lowercase() } catch (e: Exception) { null } ?: return false
        return !hostIn(host, allow) && hostIn(host, domains)
    }

    /** آیا آدرس به Cloudflare/کپچا مربوط است (نباید هیچ دخالتی شود)؟ */
    fun isChallengeHost(url: String): Boolean {
        val u = try { Uri.parse(url) } catch (e: Exception) { return false }
        val host = u.host?.lowercase() ?: return false
        return hostIn(host, allow) || (u.path ?: "").startsWith("/cdn-cgi/")
    }

    /** آیا این ناوبری بدون لمس کاربر به دامنه‌ی بی‌ربط می‌رود (ریدایرکت تبلیغاتی)؟ */
    fun looksLikeAdNavigation(target: Uri, pageHost: String?, hasGesture: Boolean): Boolean {
        if (hasGesture || pageHost == null) return false
        val host = target.host?.lowercase() ?: return false
        if (hostIn(host, allow)) return false
        if (hostIn(host, domains)) return true
        return baseDomain(host) != baseDomain(pageHost)
    }

    private fun baseDomain(host: String): String {
        val parts = host.split('.')
        return if (parts.size <= 2) host else parts.takeLast(2).joinToString(".")
    }

    /** آیا این درخواست زیرمنبع باید مسدود شود؟ (ناوبری اصلی صفحه هرگز مسدود نمی‌شود) */
    fun shouldBlock(url: Uri, pageHost: String?): Boolean {
        val host = url.host?.lowercase() ?: return false
        if (hostIn(host, allow)) return false
        if ((url.path ?: "").startsWith("/cdn-cgi/")) return false
        if (hostIn(host, domains)) return true
        val thirdParty = pageHost != null && baseDomain(host) != baseDomain(pageHost)
        if (thirdParty) {
            val full = (url.path ?: "") + (url.query?.let { "?$it" } ?: "")
            if (pathPatterns.any { it.containsMatchIn(full) }) return true
        }
        return false
    }

    /** جاوااسکریپت پاکسازی صفحه (idempotent). در صفحه‌ی تأیید Cloudflare/کپچا کاری نمی‌کند. */
    val COSMETIC_JS = """
(function(){
  if (window.__mtAds) return; window.__mtAds = true;
  function isChallenge(){
    try {
      var t = (document.title || '').toLowerCase();
      if (t.indexOf('just a moment') >= 0 || t.indexOf('attention required') >= 0 ||
          t.indexOf('checking your browser') >= 0 || t.indexOf('ddos-guard') >= 0 ||
          t.indexOf('verify you are human') >= 0) return true;
      if (document.querySelector('#challenge-form,#cf-challenge-running,.cf-turnstile,iframe[src*="challenges.cloudflare.com"],iframe[src*="hcaptcha"],iframe[src*="recaptcha"],#cf-wrapper')) return true;
    } catch(e){}
    return false;
  }
  var css = 'ins.adsbygoogle,.adsbygoogle,[id^="google_ads"],[id^="div-gpt-ad"],' +
    'iframe[src*="doubleclick"],iframe[src*="googlesyndication"],iframe[src*="adsterra"],iframe[src*="exoclick"],iframe[src*="propeller"],' +
    '.ad,.ads,.adsbox,.advert,.advertisement,.advertise,.ad-container,.ads-container,.ad-banner,.banner-ad,.ad-wrapper,.ad-slot,' +
    '.sticky-ads,.popup-ad,.pop-ad,[class^="ads-"],[class*=" ads-"],[id^="ads-"],[id^="ad-"],' +
    'a[href*="adsterra"],a[href*="exoclick"],a[href*="propellerads"],iframe[src*="ads."],[data-ad-slot],[data-ad-client]' +
    '{display:none!important;visibility:hidden!important;height:0!important;min-height:0!important;max-height:0!important;overflow:hidden!important;}';
  var st = document.createElement('style'); st.textContent = css;
  (document.head || document.documentElement).appendChild(st);

  // لایه‌های تمام‌صفحه/پاپ‌آپ (کلیک‌دزد) را حذف می‌کند؛ تصاویر چپتر و تأیید Cloudflare را لمس نمی‌کند
  function sweep(){
    try {
      if (isChallenge()) return;
      var vw = window.innerWidth, vh = window.innerHeight;
      var els = document.querySelectorAll('div,a,iframe,section');
      for (var i = 0; i < els.length; i++) {
        var el = els[i];
        if (el.querySelector && el.querySelector('img[data-mt-id]')) continue;
        var src = (el.getAttribute && el.getAttribute('src')) || '';
        if (src.indexOf('cloudflare') >= 0 || src.indexOf('captcha') >= 0 || src.indexOf('turnstile') >= 0) continue;
        var cs = getComputedStyle(el);
        if (cs.position !== 'fixed') continue;
        var r = el.getBoundingClientRect();
        var big = r.width >= vw * 0.8 && r.height >= vh * 0.5;
        var hasFrame = el.tagName === 'IFRAME' || (el.querySelector && el.querySelector('iframe'));
        var z = parseInt(cs.zIndex, 10) || 0;
        if ((big && z >= 100) || (hasFrame && r.width >= 200 && z >= 1000)) el.remove();
      }
      document.body && (document.body.style.overflow = document.body.style.overflow === 'hidden' ? 'auto' : document.body.style.overflow);
    } catch(e){}
  }
  var t = null;
  function later(){ if (t) return; t = setTimeout(function(){ t = null; sweep(); }, 700); }
  new MutationObserver(later).observe(document.documentElement, {childList:true, subtree:true});
  setTimeout(sweep, 1200);
})();
"""
}
