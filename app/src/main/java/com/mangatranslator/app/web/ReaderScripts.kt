package com.mangatranslator.app.web

/**
 * جاوااسکریپتی که داخل صفحه تزریق می‌شود:
 *  - MT_scan(): تصاویر چپتر را پیدا می‌کند (پشتیبانی از lazy-load) و {visible, items:[{id,url}]} برمی‌گرداند
 *  - MT_overlay(id, data): متن ترجمه را (HTML) روی تصویر می‌گذارد؛ تیز و قابل‌خواندن در هر بزرگ‌نمایی
 *  - MT_show(original): جابه‌جایی بین نسخه اصلی و ترجمه
 */
object ReaderScripts {
    const val HOST = "mt.local"

    /** ثبت درصد اسکرول (برای «ادامه خواندن») و تابع بازگرداندن آن. idempotent. */
    val SCROLL_JS = """
(function(){
  if (window.__mtScroll) return; window.__mtScroll = true;
  function maxScroll(){
    var h = Math.max(document.documentElement.scrollHeight, document.body ? document.body.scrollHeight : 0);
    return Math.max(1, h - window.innerHeight);
  }
  var timer = null;
  window.addEventListener('scroll', function(){
    if (timer) return;
    timer = setTimeout(function(){
      timer = null;
      try { if (window.MTBridge) MTBridge.onScroll(Math.min(1, Math.max(0, window.scrollY / maxScroll()))); } catch(e){}
    }, 1000);
  }, {passive: true});
  window.MT_scrollTo = function(r){ window.scrollTo(0, r * maxScroll()); };
  // آخرین لینک لمس‌شده (برای «کپی متن لینک» در منوی نگه‌داشتن)
  document.addEventListener('touchstart', function(e){
    var a = e.target && e.target.closest ? e.target.closest('a[href]') : null;
    if (!a) { window.__mtLastLink = null; return; }
    var img = a.querySelector ? a.querySelector('img') : null;
    var t = (a.innerText || a.textContent || a.title || (img ? img.alt : '') || '').replace(/\s+/g, ' ').trim();
    window.__mtLastLink = {href: a.href, text: t};
  }, {capture: true, passive: true});
})();
"""

    val INJECT = """
(function(){
  if (window.MT_scan) return;
  var LAZY = ['data-src','data-lazy-src','data-original','data-lazy','data-cfsrc'];
  function abs(u){ try { return new URL(String(u).trim(), location.href).href; } catch(e){ return null; } }
  function hasLazy(img){ for (var i=0;i<LAZY.length;i++){ if (img.hasAttribute(LAZY[i])) return true; } return false; }
  function srcOf(img){
    for (var i=0;i<LAZY.length;i++){
      var v = img.getAttribute(LAZY[i]);
      if (v && v.trim() && v.trim().indexOf('data:') !== 0) return abs(v);
    }
    var s = img.getAttribute('src');
    if (s && s.trim() && s.trim().indexOf('data:') !== 0) return abs(s);
    return img.currentSrc ? abs(img.currentSrc) : null;
  }
  function candidate(img){
    var r = img.getBoundingClientRect();
    var nw = img.naturalWidth || 0, nh = img.naturalHeight || 0;
    if (nw >= 250 && nh >= 120) return true;
    if (nw === 0 && hasLazy(img)) return true;
    return r.width >= 250 && r.height >= 120;
  }
  // دریافت تصویر از داخل صفحه (کوکی/TLS خود مرورگر)؛ نتیجه با تکه‌های base64 به اندروید می‌رسد
  window.MT_fetchImg = function(rid, url){
    var CH = 400000;
    fetch(url, {credentials: 'include', referrer: location.href})
      .then(function(r){ if (!r.ok) throw new Error('http' + r.status); return r.blob(); })
      .then(function(b){
        var fr = new FileReader();
        fr.onload = function(){
          var s = String(fr.result), data = s.substring(s.indexOf(',') + 1);
          var parts = Math.max(1, Math.ceil(data.length / CH));
          for (var i = 0; i < parts; i++) MTBridge.onFetchChunk(rid, i, parts, data.substring(i * CH, (i + 1) * CH));
        };
        fr.onerror = function(){ try { MTBridge.onFetchError(rid, 'read'); } catch(x){} };
        fr.readAsDataURL(b);
      })
      .catch(function(e){ try { MTBridge.onFetchError(rid, String(e)); } catch(x){} });
  };
  window.MT_scan = function(){
    var sel = document.querySelectorAll('.reading-content img, .wp-manga-chapter-img, #readerarea img, .chapter-content img, .container-chapter-reader img');
    var imgs = sel.length >= 2 ? Array.prototype.slice.call(sel) : Array.prototype.slice.call(document.images);
    var seen = [], out = [], seq = window.__mtSeq || 0, sy = window.scrollY, visible = 0, found = false;
    for (var k=0;k<imgs.length;k++){
      var img = imgs[k];
      if (seen.indexOf(img) >= 0) continue; seen.push(img);
      if (img.getAttribute('data-mt-tr')) continue;
      var url = img.getAttribute('data-mt-url') || srcOf(img);
      if (!url || !candidate(img)) continue;
      var id = img.getAttribute('data-mt-id');
      if (id === null){ id = seq++; img.setAttribute('data-mt-id', id); img.setAttribute('data-mt-url', url); }
      else { id = parseInt(id, 10); }
      var r = img.getBoundingClientRect();
      if (!found && r.bottom > 0){ visible = out.length; found = true; }
      out.push({id: id, url: img.getAttribute('data-mt-url')});
    }
    window.__mtSeq = seq;
    return JSON.stringify({visible: visible, items: out});
  };
  // لایه‌ی پایین: فقط پس‌زمینه‌های سفید؛ لایه‌ی بالا: فقط متن‌ها.
  // پس هیچ پس‌زمینه‌ای هرگز روی متن کادر دیگری نمی‌افتد، حتی اگر کادرها کمی هم‌پوشانی داشته باشند.
  // اندازه فونت هر کادر طوری تنظیم می‌شود که متن جا شود؛ اگر باز هم جا نشد کادر کمی بزرگ می‌شود.
  function fit(ov){
    var bgL = ov.children[0], txL = ov.children[1];
    if (!bgL || !txL) return;
    for (var i = 0; i < txL.children.length; i++){
      var d = txL.children[i], bg = bgL.children[i], sp = d.firstChild;
      var top = d.getAttribute('data-top'), hh = d.getAttribute('data-h');
      d.style.top = top; d.style.height = hh; bg.style.top = top; bg.style.height = hh;
      var W = d.clientWidth - 6, H = d.clientHeight - 2;
      if (W <= 0 || H <= 0) continue;
      var size = Math.min(26, Math.max(10, H * 0.6));
      sp.style.fontSize = size + 'px';
      while (size > 9 && (sp.scrollHeight > H + 1 || sp.scrollWidth > W + 1)){ size -= 1; sp.style.fontSize = size + 'px'; }
      var need = sp.offsetHeight + 4, cur = d.offsetHeight;
      if (need > cur){
        var extra = Math.min(need - cur, cur * 0.8);
        var t2 = 'calc(' + top + ' - ' + (extra / 2) + 'px)', h2 = (cur + extra) + 'px';
        d.style.top = t2; d.style.height = h2; bg.style.top = t2; bg.style.height = h2;
      }
    }
  }
  // ترجمه به‌صورت متن HTML روی تصویر قرار می‌گیرد؛ در هر بزرگ‌نمایی تیز و خوانا است
  window.MT_overlay = function(id, data){
    var img = document.querySelector('img[data-mt-id="' + id + '"]');
    if (!img || !data || !data.b) return;
    var wrap = img.parentNode;
    if (!(wrap.getAttribute && wrap.getAttribute('data-mt-wrap'))){
      var pw = wrap.clientWidth || img.getBoundingClientRect().width;
      var iw = img.getBoundingClientRect().width;
      var w2 = document.createElement('div');
      w2.setAttribute('data-mt-wrap', '1');
      w2.style.cssText = 'position:relative;display:block;margin:0 auto;max-width:100%;line-height:0;' +
        'width:' + (iw >= pw * 0.96 ? '100%' : iw + 'px') + ';';
      wrap.insertBefore(w2, img); w2.appendChild(img);
      img.style.cssText += ';display:block;width:100%;height:auto;max-width:100%;margin:0;';
      wrap = w2;
    }
    var old = wrap.querySelector('.mt-ov'); if (old) old.remove();
    var layerCss = 'position:absolute;left:0;top:0;width:100%;height:100%;pointer-events:none;';
    var ov = document.createElement('div'); ov.className = 'mt-ov'; ov.style.cssText = layerCss;
    var bgL = document.createElement('div'); bgL.style.cssText = layerCss;
    var txL = document.createElement('div'); txL.style.cssText = layerCss;
    ov.appendChild(bgL); ov.appendChild(txL);
    for (var i = 0; i < data.b.length; i++){
      var b = data.b[i];
      var top = (b.y / data.h * 100) + '%', hh = (b.h / data.h * 100) + '%';
      var geo = 'left:' + (b.x / data.w * 100) + '%;top:' + top + ';width:' + (b.w / data.w * 100) + '%;height:' + hh + ';';
      var bg = document.createElement('div');
      bg.style.cssText = 'position:absolute;box-sizing:border-box;background:#fff;border-radius:6px;' + geo;
      bgL.appendChild(bg);
      var d = document.createElement('div');
      d.setAttribute('data-top', top); d.setAttribute('data-h', hh);
      d.style.cssText = 'position:absolute;box-sizing:border-box;color:#000;display:flex;' +
        'align-items:center;justify-content:center;text-align:center;direction:rtl;overflow:hidden;' +
        'padding:1px 3px;' + geo;
      var sp = document.createElement('span');
      sp.textContent = b.t;
      sp.style.cssText = 'display:block;max-width:100%;line-height:1.35;font-weight:600;' +
        'font-family:Vazirmatn,Vazir,Tahoma,sans-serif;word-break:break-word;';
      d.appendChild(sp); txL.appendChild(d);
      // لمس حباب: ویرایش ترجمه (از طریق پل ایمن اندروید)
      d.style.pointerEvents = 'auto';
      (function(idx){
        d.addEventListener('click', function(e){
          e.preventDefault(); e.stopPropagation();
          try { if (window.MTBridge) MTBridge.onBubbleTap(id, idx); } catch(err){}
        });
      })(i);
    }
    wrap.appendChild(ov);
    img.setAttribute('data-mt-tr', '1');
    fit(ov);
    var again = function(){ fit(ov); };
    if (window.ResizeObserver) new ResizeObserver(again).observe(wrap);
    img.addEventListener('load', again);
    setTimeout(again, 400);
  };
  window.MT_edit = function(id, idx, text){
    var img = document.querySelector('img[data-mt-id="' + id + '"]');
    var wrap = img && img.parentNode;
    var ov = wrap && wrap.querySelector ? wrap.querySelector('.mt-ov') : null;
    var txL = ov && ov.children[1];
    if (!txL || !txL.children[idx]) return;
    txL.children[idx].firstChild.textContent = text;
    fit(ov);
  };
  window.MT_show = function(original){
    var ovs = document.querySelectorAll('.mt-ov');
    for (var i = 0; i < ovs.length; i++) ovs[i].style.display = original ? 'none' : 'block';
  };
})();
"""
}
