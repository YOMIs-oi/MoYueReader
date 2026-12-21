(function () {
  'use strict';

  var bookEl = document.getElementById('book');
  var grainEl = document.getElementById('grain');
  var cfg = {};
  var notes = [];
  var chapterIndex = 0;
  var chapterTitle = '';
  var chapterEl = null;
  var chapterPages = 1;
  var pageWidth = 1;
  var current = 0;
  var pendingPageRestore = -1;
  var pendingPageRestoreUntil = 0;
  var keyboardOpen = false;
  var ready = false;
  var anchorCache = new Map();
  var relayoutTimer = null;
  var lastInfo = '';
  var prefetched = Object.create(null);
  var customFontUrl = '';

  function clamp(n, lo, hi) {
    return Math.max(lo, Math.min(hi, n));
  }

  function bridge(name) {
    var args = Array.prototype.slice.call(arguments, 1);
    try {
      var api = window.ReaderBridge;
      var fn = api && api[name];
      if (typeof fn === 'function') {
        try {
          fn.apply(api, args);
        } catch (applyError) {
          if (args.length === 0) fn();
          else if (args.length === 1) fn(args[0]);
          else fn(args[0], args[1]);
        }
      }
    } catch (e) {}
  }

  function setVar(name, value) {
    document.documentElement.style.setProperty(name, value);
  }

  function setBaseUrl(url) {
    if (!url) return;
    var base = document.querySelector('base');
    if (!base) {
      base = document.createElement('base');
      document.head.appendChild(base);
    }
    base.setAttribute('href', url);
  }

  function ensureCustomFont(url) {
    url = url || '';
    if (url === customFontUrl) return;
    customFontUrl = url;
    var el = document.getElementById('custom-font-style');
    if (!url) {
      if (el && el.parentNode) el.parentNode.removeChild(el);
      return;
    }
    if (!el) {
      el = document.createElement('style');
      el.id = 'custom-font-style';
      document.head.appendChild(el);
    }
    el.textContent = '@font-face { font-family: "MoYueCustom"; src: url("' + url + '"); font-display: swap; }';
  }

  function applyStyle(c) {
    cfg = c || cfg;
    ensureCustomFont(cfg.customFontUrl || '');
    setVar('--mh', (cfg.marginH || 22) + 'px');
    setVar('--mv', (cfg.marginV || 26) + 'px');
    setVar('--fs', (cfg.fontSize || 19) + 'px');
    setVar('--lh', String(cfg.lineHeight || 1.75));
    setVar('--ls', (cfg.letterSpacing || 0) + 'px');
    setVar('--fg', cfg.textColor || '#332d25');
    setVar('--bg', cfg.backgroundColor || '#f4ead6');
    setVar('--accent', cfg.accent || '#8a6a45');
    var fontStack = cfg.fontFamily === 'sans'
      ? 'sans-serif'
      : (cfg.fontFamily === 'custom' && customFontUrl ? '"MoYueCustom", serif' : 'serif');
    setVar('--font', fontStack);
    setVar('--imgw', (cfg.imageScale || 100) + '%');
    document.body.classList.toggle('no-justify', !cfg.justify);
    document.body.classList.toggle('no-anim', !cfg.animate);
    document.body.classList.toggle('paper-texture', !!cfg.paperTexture);
    if (grainEl) grainEl.style.display = cfg.paperTexture ? 'block' : 'none';
  }

  function measureChapter() {
    var vw = document.documentElement.clientWidth || window.innerWidth;
    var vh = window.innerHeight;
    var mh = Math.max(8, cfg.marginH || 22);
    var mv = Math.max(8, cfg.marginV || 26);
    var w = Math.max(80, vw - mh * 2);
    var h = Math.max(80, vh - mv * 2);
    bookEl.style.width = w + 'px';
    bookEl.style.height = h + 'px';
    bookEl.style.margin = mv + 'px ' + mh + 'px';
    bookEl.style.columnWidth = w + 'px';
    bookEl.style.webkitColumnWidth = w + 'px';
    bookEl.style.transition = 'none';
    bookEl.style.transform = 'translateX(0)';
    void bookEl.offsetWidth;
    pageWidth = Math.max(1, bookEl.clientWidth);
    var bookLeft = bookEl.getBoundingClientRect().left;
    var endMark = document.getElementById('book-end');
    var raw;
    if (endMark) {
      var endLeft = endMark.getBoundingClientRect().left - bookLeft;
      raw = Math.max(0, endLeft) / pageWidth;
      chapterPages = Math.max(1, Math.floor(Math.max(0, raw) + 0.02) + 1);
    } else {
      raw = bookEl.scrollWidth / pageWidth;
      var rounded = Math.round(raw);
      chapterPages = Math.max(1, Math.abs(raw - rounded) < 0.02 ? rounded : Math.ceil(raw));
    }
    anchorCache.clear();
    current = clamp(current, 0, chapterPages - 1);
  }

  function showPage(page, animate) {
    page = clamp(page, 0, chapterPages - 1);
    var changed = page !== current;
    current = page;
    if (animate && cfg.animate) {
      bookEl.style.transition = '';
    } else {
      bookEl.style.transition = 'none';
    }
    bookEl.style.transform = 'translateX(' + (-current * pageWidth) + 'px)';
    if (changed) {
      var sel = window.getSelection();
      if (sel && sel.rangeCount > 0) sel.removeAllRanges();
    }
    notifyPage();
  }

  function pageInfo() {
    var anchor = getAnchor();
    return {
      chapterIndex: chapterIndex,
      chapterPage: current + 1,
      chapterPages: chapterPages,
      chapterTitle: chapterTitle,
      offset: anchor.offset
    };
  }

  function notifyPage(force) {
    var info = pageInfo();
    var json = JSON.stringify(info);
    if (!force && json === lastInfo) return;
    lastInfo = json;
    bridge('onPageChanged', json);
  }

  function sectionOf(node) {
    if (!node) return null;
    var el = node.nodeType === 1 ? node : node.parentElement;
    return el ? el.closest('.chapter') : null;
  }

  function offsetWithin(section, container, offset) {
    try {
      var r = document.createRange();
      r.selectNodeContents(section);
      r.setEnd(container, offset);
      return r.toString().length;
    } catch (e) {
      return 0;
    }
  }

  function getAnchor() {
    if (anchorCache.has(current)) return anchorCache.get(current);
    var fallback = { chapterIndex: chapterIndex, offset: 0 };
    if (!chapterEl) return fallback;
    var x = (cfg.marginH || 22) + 8;
    var baseY = cfg.marginV || 26;
    var range = null;
    var section = null;
    var offsets = [4, 14, 26, 40, 58, 78];
    for (var i = 0; i < offsets.length; i++) {
      range = document.caretRangeFromPoint ? document.caretRangeFromPoint(x, baseY + offsets[i]) : null;
      if (range) {
        section = sectionOf(range.startContainer);
        if (section) break;
      }
    }
    if (range && section) {
      var off = offsetWithin(section, range.startContainer, range.startOffset);
      var result = { chapterIndex: chapterIndex, offset: off };
      anchorCache.set(current, result);
      return result;
    }
    var walker = document.createTreeWalker(chapterEl, NodeFilter.SHOW_TEXT, null);
    var node;
    while ((node = walker.nextNode())) {
      var r = document.createRange();
      r.selectNodeContents(node);
      var rects = r.getClientRects();
      for (var j = 0; j < rects.length; j++) {
        var rect = rects[j];
        if (rect.right > x && rect.left < window.innerWidth - 2 && rect.top >= baseY - 1 && rect.bottom <= window.innerHeight - baseY + 1) {
          var found = { chapterIndex: chapterIndex, offset: offsetWithin(chapterEl, node, 0) };
          anchorCache.set(current, found);
          return found;
        }
      }
    }
    anchorCache.set(current, fallback);
    return fallback;
  }

  function textNodesOf(section) {
    var walker = document.createTreeWalker(section, NodeFilter.SHOW_TEXT, null);
    var out = [];
    var node;
    while ((node = walker.nextNode())) {
      out.push(node);
    }
    return out;
  }

  function rangeAtOffset(section, offset) {
    var nodes = textNodesOf(section);
    var pos = 0;
    for (var i = 0; i < nodes.length; i++) {
      var node = nodes[i];
      var len = node.nodeValue ? node.nodeValue.length : 0;
      if (offset <= pos + len) {
        try {
          var local = clamp(offset - pos, 0, Math.max(0, len - 1));
          var r = document.createRange();
          r.setStart(node, local);
          r.setEnd(node, Math.min(len, local + 1));
          return r;
        } catch (e) {
          return null;
        }
      }
      pos += len;
    }
    return null;
  }

  function pageForOffset(offset) {
    if (!chapterEl) return 0;
    var range = rangeAtOffset(chapterEl, Math.max(0, offset | 0));
    if (!range) return 0;
    bookEl.style.transition = 'none';
    bookEl.style.transform = 'translateX(0)';
    var rect = range.getBoundingClientRect();
    if (rect && (rect.width > 0 || rect.height > 0)) {
      var left = bookEl.getBoundingClientRect().left;
      return clamp(Math.floor((rect.left - left) / pageWidth + 0.02), 0, chapterPages - 1);
    }
    return 0;
  }

  function pageForAnchor(anchor) {
    if (!chapterEl || !anchor) return 0;
    var el = null;
    try {
      el = chapterEl.querySelector('#' + CSS.escape(anchor));
    } catch (e) {
      el = null;
    }
    if (!el) {
      var all = document.getElementById(anchor);
      if (all && chapterEl.contains(all)) el = all;
    }
    if (!el) return 0;
    bookEl.style.transition = 'none';
    bookEl.style.transform = 'translateX(0)';
    var rect = el.getBoundingClientRect();
    var left = bookEl.getBoundingClientRect().left;
    if (rect && (rect.width > 0 || rect.height > 0)) {
      return clamp(Math.floor((rect.left - left) / pageWidth + 0.02), 0, chapterPages - 1);
    }
    return 0;
  }

  function anchorOffset(ci, anchor) {
    try {
      if ((ci | 0) !== chapterIndex || !chapterEl || !anchor) return -1;
      var el = chapterEl.querySelector('#' + CSS.escape(anchor));
      if (!el) el = document.getElementById(anchor);
      if (!el || !chapterEl.contains(el)) return -1;
      var range = document.createRange();
      range.selectNodeContents(chapterEl);
      range.setEndBefore(el);
      return range.toString().length;
    } catch (e) {
      return -1;
    }
  }

  function clearNotes() {
    var marks = document.querySelectorAll('mark.note-mark');
    for (var i = 0; i < marks.length; i++) {
      var mark = marks[i];
      var parent = mark.parentNode;
      if (!parent) continue;
      while (mark.firstChild) parent.insertBefore(mark.firstChild, mark);
      parent.removeChild(mark);
      parent.normalize();
    }
  }

  function wrapOffsets(section, start, end, id) {
    if (!(end > start)) return;
    var nodes = textNodesOf(section);
    var ranges = [];
    var pos = 0;
    for (var i = 0; i < nodes.length; i++) {
      var node = nodes[i];
      var len = node.nodeValue ? node.nodeValue.length : 0;
      var nStart = pos;
      var nEnd = pos + len;
      pos = nEnd;
      if (nEnd <= start || nStart >= end) continue;
      ranges.push({ node: node, nStart: nStart, nEnd: nEnd });
    }
    for (var k = 0; k < ranges.length; k++) {
      var item = ranges[k];
      var localStart = Math.max(0, start - item.nStart);
      var localEnd = Math.min(item.node.nodeValue.length, end - item.nStart);
      if (localEnd <= localStart) continue;
      var target = item.node;
      if (localStart > 0) target = target.splitText(localStart);
      var remaining = localEnd - localStart;
      if (remaining < target.nodeValue.length) target.splitText(remaining);
      var mark = document.createElement('mark');
      mark.className = 'note-mark' + (k === ranges.length - 1 ? ' note-end' : '');
      mark.dataset.note = id;
      target.parentNode.insertBefore(mark, target);
      mark.appendChild(target);
    }
  }

  function applyNotes() {
    if (!chapterEl) return;
    var list = (notes || []).filter(function (n) {
      return n && (n.chapterIndex | 0) === chapterIndex && n.startOffset != null && n.endOffset != null;
    });
    if (!list.length) return;
    list.sort(function (a, b) { return (b.startOffset | 0) - (a.startOffset | 0); });
    list.forEach(function (n) {
      wrapOffsets(chapterEl, Math.max(0, n.startOffset | 0), Math.max(0, n.endOffset | 0), n.id);
    });
  }

  function setNotes(list) {
    notes = list || [];
    prefetched = Object.create(null);
    clearNotes();
    applyNotes();
  }

  function prefetchChapter(payload) {
    if (!payload || payload.chapterIndex == null) return;
    var idx = payload.chapterIndex | 0;
    // Keep only neighbors around the current chapter to bound memory.
    var keys = Object.keys(prefetched);
    for (var i = 0; i < keys.length; i++) {
      var k = parseInt(keys[i], 10);
      if (Math.abs(k - chapterIndex) > 1 && k !== idx) delete prefetched[k];
    }
    prefetched[idx] = payload;
  }

  function loadChapter(payload) {
    try {
      pendingPageRestore = -1;
      if (payload.baseUrl) setBaseUrl(payload.baseUrl);
      chapterIndex = payload.chapterIndex | 0;
      chapterTitle = payload.title || ('第 ' + (chapterIndex + 1) + ' 章');
      if (payload.style) applyStyle(payload.style);
      if (payload.notes) notes = payload.notes;

      var sec = document.createElement('section');
      sec.className = 'chapter';
      sec.id = 'ch-' + chapterIndex;
      sec.dataset.index = String(chapterIndex);
      sec.dataset.title = chapterTitle;
      sec.innerHTML = payload.html || '';

      var endMark = document.createElement('span');
      endMark.id = 'book-end';

      bookEl.innerHTML = '';
      bookEl.appendChild(sec);
      bookEl.appendChild(endMark);
      chapterEl = sec;

      applyNotes();
      watchImages();
      measureChapter();

      var targetPage = 0;
      var target = payload.target || {};
      if (target.anchor) {
        targetPage = pageForAnchor(target.anchor);
      } else if (target.page === -1) {
        targetPage = chapterPages - 1;
      } else if (target.page != null && target.page >= 0) {
        targetPage = clamp(target.page | 0, 0, chapterPages - 1);
      } else if (target.offset != null && (target.offset | 0) > 0) {
        targetPage = pageForOffset(target.offset | 0);
      }

      lastInfo = '';
      ready = true;
      current = targetPage;
      bookEl.style.transition = 'none';
      bookEl.style.transform = 'translateX(' + (-current * pageWidth) + 'px)';
      var sel = window.getSelection();
      if (sel && sel.rangeCount > 0) sel.removeAllRanges();

      var info = pageInfo();
      lastInfo = JSON.stringify(info);
      bridge('onChapterReady', JSON.stringify({
        chapterIndex: chapterIndex,
        chapterPage: info.chapterPage,
        chapterPages: chapterPages,
        chapterTitle: chapterTitle,
        offset: info.offset
      }));
    } catch (error) {
      bridge('onError', '章节渲染失败：' + (error && error.message ? error.message : String(error)));
    }
  }

  function clear() {
    ready = false;
    chapterEl = null;
    bookEl.innerHTML = '';
    notes = [];
    anchorCache.clear();
    prefetched = Object.create(null);
    lastInfo = '';
    pendingPageRestore = -1;
    keyboardOpen = false;
  }

  function nextPage() {
    pendingPageRestore = -1;
    if (current < chapterPages - 1) {
      showPage(current + 1, true);
    } else {
      var nextPayload = prefetched[chapterIndex + 1];
      if (nextPayload) {
        delete prefetched[chapterIndex + 1];
        nextPayload.style = cfg;
        nextPayload.target = { page: 0 };
        loadChapter(nextPayload);
      } else {
        bridge('onChapterBoundary', 1);
      }
    }
  }

  function prevPage() {
    pendingPageRestore = -1;
    if (current > 0) {
      showPage(current - 1, true);
    } else {
      var prevPayload = prefetched[chapterIndex - 1];
      if (prevPayload) {
        delete prefetched[chapterIndex - 1];
        prevPayload.style = cfg;
        prevPayload.target = { page: -1 };
        loadChapter(prevPayload);
      } else {
        bridge('onChapterBoundary', -1);
      }
    }
  }

  function goToLocalPage(page) {
    pendingPageRestore = -1;
    showPage(page | 0, false);
    notifyPage(true);
  }

  function goToLocalOffset(offset) {
    pendingPageRestore = -1;
    var page = pageForOffset(offset | 0);
    showPage(page, false);
  }

  function goToLocalAnchor(anchor) {
    pendingPageRestore = -1;
    var page = pageForAnchor(anchor);
    showPage(page, false);
  }

  function pinPage(page) {
    page = clamp(page | 0, 0, chapterPages - 1);
    pendingPageRestore = page;
    pendingPageRestoreUntil = Date.now() + 8000;
    showPage(page, false);
  }

  function clearPin() {
    pendingPageRestore = -1;
  }

  function relayout() {
    if (!chapterEl) return;
    var anchor = getAnchor();
    var oldPages = chapterPages;
    measureChapter();
    var target = current;
    if (pendingPageRestore >= 0 && Date.now() < pendingPageRestoreUntil) {
      target = clamp(pendingPageRestore, 0, chapterPages - 1);
    } else {
      pendingPageRestore = -1;
      if (anchor.offset > 0 && chapterPages !== oldPages) {
        target = pageForOffset(anchor.offset);
      }
    }
    showPage(target, false);
    if (chapterPages !== oldPages) {
      notifyPage(true);
    }
  }

  function scheduleRelayout() {
    if (keyboardOpen || !ready) return;
    clearTimeout(relayoutTimer);
    relayoutTimer = setTimeout(function () {
      if (ready && !keyboardOpen) relayout();
    }, 120);
  }

  function setKeyboardOpen(open) {
    keyboardOpen = !!open;
    if (!keyboardOpen && ready) scheduleRelayout();
  }

  function setStyle(style) {
    pendingPageRestore = -1;
    var anchor = ready ? getAnchor() : { offset: 0 };
    applyStyle(style);
    if (!chapterEl) return;
    measureChapter();
    var target = anchor.offset > 0 ? pageForOffset(anchor.offset) : clamp(current, 0, chapterPages - 1);
    showPage(target, false);
    notifyPage(true);
  }

  function selectAll() {
    try {
      var range = document.createRange();
      range.selectNodeContents(bookEl);
      var sel = window.getSelection();
      sel.removeAllRanges();
      sel.addRange(range);
    } catch (e) {}
  }

  function selectionInfo() {
    var sel = window.getSelection();
    if (!sel || sel.rangeCount === 0 || sel.isCollapsed) return null;
    var range = sel.getRangeAt(0);
    var startSection = sectionOf(range.startContainer);
    if (!startSection) return null;
    var start = offsetWithin(startSection, range.startContainer, range.startOffset);
    var end = offsetWithin(startSection, range.endContainer, range.endOffset);
    if (end < start) {
      var tmp = start; start = end; end = tmp;
    }
    var text = range.toString().replace(/\s+/g, ' ').trim();
    if (!text) return null;
    return {
      chapterIndex: chapterIndex,
      start: start,
      end: end,
      text: text,
      page: current + 1,
      chapterTitle: chapterTitle
    };
  }

  function readText() {
    if (!chapterEl) return JSON.stringify({ chapterIndex: chapterIndex, offset: 0, title: chapterTitle, text: '' });
    var anchor = getAnchor();
    var all = chapterEl.textContent || '';
    var from = clamp(anchor.offset, 0, all.length);
    return JSON.stringify({
      chapterIndex: chapterIndex,
      offset: from,
      title: chapterTitle,
      text: all.slice(from)
    });
  }

  function watchImages() {
    if (!chapterEl) return;
    Array.prototype.slice.call(chapterEl.querySelectorAll('img')).forEach(function (img) {
      if (!img.complete && !img.dataset.watched) {
        img.dataset.watched = '1';
        img.addEventListener('load', scheduleRelayout, { once: true });
        img.addEventListener('error', scheduleRelayout, { once: true });
      }
    });
  }

  if (document.fonts && document.fonts.addEventListener) {
    document.fonts.addEventListener('loadingdone', scheduleRelayout);
  }

  window.addEventListener('resize', function () {
    if (keyboardOpen || !ready) return;
    scheduleRelayout();
  });

  document.addEventListener('click', function (e) {
    var link = e.target && e.target.closest ? e.target.closest('a[href^="chapter://"]') : null;
    if (link) {
      e.preventDefault();
      e.stopPropagation();
      return;
    }
    var mark = e.target && e.target.closest ? e.target.closest('mark.note-mark') : null;
    if (mark) {
      e.preventDefault();
      e.stopPropagation();
      bridge('onNoteTap', mark.dataset.note);
      return;
    }
  }, true);

  var linkPressTimer = null;
  var linkPressTarget = null;
  var linkPressX = 0;
  var linkPressY = 0;
  function clearLinkPress() {
    if (linkPressTimer) clearTimeout(linkPressTimer);
    linkPressTimer = null;
    linkPressTarget = null;
  }
  document.addEventListener('touchstart', function (e) {
    var link = e.target && e.target.closest ? e.target.closest('a[href^="chapter://"]') : null;
    if (!link) return;
    clearLinkPress();
    linkPressTarget = link;
    linkPressX = e.touches[0] ? e.touches[0].clientX : 0;
    linkPressY = e.touches[0] ? e.touches[0].clientY : 0;
    linkPressTimer = setTimeout(function () {
      var target = linkPressTarget;
      clearLinkPress();
      if (target) {
        try {
          var selection = window.getSelection();
          if (selection) selection.removeAllRanges();
        } catch (ignored) {}
        bridge('onChapterLink', target.getAttribute('href'));
      }
    }, 360);
  }, { passive: true });
  document.addEventListener('touchmove', function (e) {
    if (!linkPressTarget || !e.touches[0]) return;
    if (Math.abs(e.touches[0].clientX - linkPressX) > 10 ||
        Math.abs(e.touches[0].clientY - linkPressY) > 10) {
      clearLinkPress();
    }
  }, { passive: true });
  document.addEventListener('touchend', clearLinkPress, { passive: true });
  document.addEventListener('touchcancel', clearLinkPress, { passive: true });

  var imagePressTimer = null;
  var imagePressTarget = null;
  var imagePressX = 0;
  var imagePressY = 0;
  function clearImagePress() {
    if (imagePressTimer) clearTimeout(imagePressTimer);
    imagePressTimer = null;
    imagePressTarget = null;
  }
  document.addEventListener('touchstart', function (e) {
    if (e.target && e.target.closest && e.target.closest('a[href^="chapter://"]')) return;
    var image = e.target && e.target.closest ? e.target.closest('img') : null;
    if (!image) return;
    clearImagePress();
    imagePressTarget = image;
    imagePressX = e.touches[0] ? e.touches[0].clientX : 0;
    imagePressY = e.touches[0] ? e.touches[0].clientY : 0;
    imagePressTimer = setTimeout(function () {
      var target = imagePressTarget;
      clearImagePress();
      if (target) {
        bridge('onImageTap', target.currentSrc || target.src || '');
      }
    }, 550);
  }, { passive: true });
  document.addEventListener('touchmove', function (e) {
    if (!imagePressTarget || !e.touches[0]) return;
    if (Math.abs(e.touches[0].clientX - imagePressX) > 10 ||
        Math.abs(e.touches[0].clientY - imagePressY) > 10) {
      clearImagePress();
    }
  }, { passive: true });
  document.addEventListener('touchend', clearImagePress, { passive: true });
  document.addEventListener('touchcancel', clearImagePress, { passive: true });
  document.addEventListener('contextmenu', function (e) {
    var link = e.target && e.target.closest ? e.target.closest('a[href^="chapter://"]') : null;
    var image = e.target && e.target.closest ? e.target.closest('img') : null;
    if (link) {
      e.preventDefault();
      bridge('onChapterLink', link.getAttribute('href'));
    } else if (image) {
      e.preventDefault();
    }
  });

  window.addEventListener('error', function (e) {
    bridge('onError', String(e.message || 'reader error'));
  });

  window.addEventListener('unhandledrejection', function (e) {
    var reason = e && e.reason;
    bridge('onError', '阅读器异常：' + (reason && reason.message ? reason.message : String(reason)));
  });

  window.Reader = {
    loadChapter: loadChapter,
    prefetchChapter: prefetchChapter,
    clear: clear,
    setBaseUrl: setBaseUrl,
    nextPage: nextPage,
    prevPage: prevPage,
    goToLocalPage: goToLocalPage,
    goToLocalOffset: goToLocalOffset,
    goToLocalAnchor: goToLocalAnchor,
    pinPage: pinPage,
    clearPin: clearPin,
    setKeyboardOpen: setKeyboardOpen,
    anchorOffset: anchorOffset,
    setStyle: setStyle,
    setNotes: setNotes,
    relayout: relayout,
    selectAll: selectAll,
    selectionInfo: selectionInfo,
    readText: readText
  };

  bridge('onShellReady');
})();
