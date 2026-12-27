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
    setVar('--ps', (cfg.paragraphSpacing != null ? cfg.paragraphSpacing : 0.72) + 'em');
    setVar('--indent', cfg.textIndent === false ? '0' : '2em');
    setVar('--fg', cfg.textColor || '#332d25');
    setVar('--bg', cfg.backgroundColor || '#f4ead6');
    setVar('--accent', cfg.accent || '#8a6a45');
    var fontStack = cfg.fontFamily === 'sans'
      ? 'sans-serif'
      : (cfg.fontFamily === 'custom' && customFontUrl ? '"MoYueCustom", serif' : 'serif');
    setVar('--font', fontStack);
    setVar('--imgw', (cfg.imageScale || 100) + '%');
    var scroll = cfg.readingMode === 'scroll';
    document.documentElement.classList.toggle('scroll-mode', scroll);
    document.body.classList.toggle('scroll-mode', scroll);
    document.body.classList.toggle('show-scroll-nav', scroll && cfg.scrollChapterNav !== false);
    document.body.classList.toggle('no-justify', !cfg.justify);
    document.body.classList.toggle('no-indent', cfg.textIndent === false);
    document.body.classList.toggle('no-anim', !cfg.animate);
    document.body.classList.toggle('paper-texture', !!cfg.paperTexture);
    if (grainEl) grainEl.style.display = cfg.paperTexture ? 'block' : 'none';
  }

  function isScrollMode() {
    return cfg && cfg.readingMode === 'scroll';
  }

  function measureChapter() {
    var vw = document.documentElement.clientWidth || window.innerWidth;
    var vh = window.innerHeight;
    var mh = Math.max(8, cfg.marginH || 22);
    var mv = Math.max(8, cfg.marginV || 26);
    var w = Math.max(80, vw - mh * 2);
    var h = Math.max(80, vh - mv * 2);
    bookEl.style.width = w + 'px';
    bookEl.style.margin = mv + 'px ' + mh + 'px';
    if (isScrollMode()) {
      bookEl.style.height = 'auto';
      bookEl.style.columnWidth = 'auto';
      bookEl.style.webkitColumnWidth = 'auto';
      bookEl.style.transition = 'none';
      bookEl.style.transform = 'none';
      void bookEl.offsetHeight;
      pageWidth = Math.max(1, vh);
      var totalH = Math.max(vh, document.documentElement.scrollHeight || document.body.scrollHeight || vh);
      chapterPages = Math.max(1, Math.ceil(totalH / Math.max(1, vh)));
      anchorCache.clear();
      current = clamp(current, 0, chapterPages - 1);
      return;
    }
    window.scrollTo(0, 0);
    bookEl.style.height = h + 'px';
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
    if (isScrollMode()) {
      var y = current * Math.max(1, window.innerHeight * 0.92);
      if (animate && cfg.animate) {
        window.scrollTo({ top: y, behavior: 'smooth' });
      } else {
        window.scrollTo(0, y);
      }
      if (changed) {
        var selS = window.getSelection();
        if (selS && selS.rangeCount > 0) selS.removeAllRanges();
      }
      notifyPage();
      return;
    }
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

  function pageFromRect(rect) {
    if (!rect || !(rect.width > 0 || rect.height > 0)) return -1;
    if (isScrollMode()) {
      var absTop = rect.top + (window.scrollY || 0);
      var step = Math.max(1, window.innerHeight * 0.92);
      return clamp(Math.floor(Math.max(0, absTop) / step), 0, chapterPages - 1);
    }
    var left = bookEl.getBoundingClientRect().left;
    return clamp(Math.floor((rect.left - left) / pageWidth + 0.02), 0, chapterPages - 1);
  }

  function pageForOffset(offset) {
    if (!chapterEl) return 0;
    var safeOffset = Math.max(0, offset | 0);
    var nodes = textNodesOf(chapterEl);
    var totalLen = 0;
    for (var t = 0; t < nodes.length; t++) totalLen += nodes[t].nodeValue ? nodes[t].nodeValue.length : 0;
    if (totalLen === 0) return 0;
    if (safeOffset >= totalLen) return chapterPages - 1;
    var range = rangeAtOffset(chapterEl, safeOffset);
    if (!range) return 0;
    if (!isScrollMode()) {
      bookEl.style.transition = 'none';
      bookEl.style.transform = 'translateX(0)';
    }
    var p = pageFromRect(range.getBoundingClientRect());
    if (p >= 0) return p;
    var rects = range.getClientRects ? range.getClientRects() : null;
    if (rects && rects.length > 0) {
      p = pageFromRect(rects[0]);
      if (p >= 0) return p;
    }
    var fallbackEl = range.startContainer && range.startContainer.parentElement;
    if (fallbackEl && fallbackEl !== bookEl) {
      p = pageFromRect(fallbackEl.getBoundingClientRect());
      if (p >= 0) return p;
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
    if (!isScrollMode()) {
      bookEl.style.transition = 'none';
      bookEl.style.transform = 'translateX(0)';
    }
    var probe = el;
    for (var depth = 0; depth < 6 && probe; depth++) {
      var p = pageFromRect(probe.getBoundingClientRect());
      if (p >= 0) return p;
      probe = probe.nextElementSibling || (probe.parentElement !== chapterEl ? probe.parentElement : null);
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

  function wrapOffsets(section, start, end, id, color) {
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
    var colorClass = (color === 'green' || color === 'blue' || color === 'pink') ? (' note-' + color) : '';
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
      mark.className = 'note-mark' + colorClass + (k === ranges.length - 1 ? ' note-end' : '');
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
      wrapOffsets(chapterEl, Math.max(0, n.startOffset | 0), Math.max(0, n.endOffset | 0), n.id, n.color);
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

      var nav = document.createElement('div');
      nav.className = 'scroll-chapter-nav';
      nav.innerHTML = '<div class="scroll-nav-btn" data-nav="-1">‹ 上一章</div><div class="scroll-nav-btn primary" data-nav="1">下一章 ›</div>';

      bookEl.innerHTML = '';
      bookEl.appendChild(sec);
      bookEl.appendChild(nav);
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
      if (isScrollMode()) {
        bookEl.style.transition = 'none';
        bookEl.style.transform = 'none';
        window.scrollTo(0, current * Math.max(1, window.innerHeight * 0.92));
      } else {
        bookEl.style.transition = 'none';
        bookEl.style.transform = 'translateX(' + (-current * pageWidth) + 'px)';
      }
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
      range.selectNodeContents(chapterEl || bookEl);
      var sel = window.getSelection();
      sel.removeAllRanges();
      sel.addRange(range);
    } catch (e) {}
  }

  function selectionInfo() {
    var sel = window.getSelection();
    if (!sel || sel.rangeCount === 0 || sel.isCollapsed) return null;
    var range = sel.getRangeAt(0);
    var startSection = sectionOf(range.startContainer) || chapterEl;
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

  // Scroll mode progress sync
  var scrollSyncTimer = null;
  window.addEventListener('scroll', function () {
    if (!ready || !isScrollMode()) return;
    clearTimeout(scrollSyncTimer);
    scrollSyncTimer = setTimeout(function () {
      var vh = Math.max(1, window.innerHeight * 0.92);
      var newPage = clamp(Math.floor((window.scrollY || 0) / vh + 0.15), 0, chapterPages - 1);
      if (newPage !== current) {
        current = newPage;
        anchorCache.delete(current);
        notifyPage();
      }
    }, 80);
  }, { passive: true });

  // Finger-tracking horizontal drag page turn in paged mode
  var dragActive = false;
  var dragDecided = false;
  var dragHorizontal = false;
  var dragStartX = 0;
  var dragStartY = 0;
  var dragStartAt = 0;
  var dragDeltaX = 0;
  document.addEventListener('touchstart', function (e) {
    if (!ready || isScrollMode() || cfg.swipeEnabled === false || e.touches.length !== 1) {
      dragActive = false;
      return;
    }
    var sel = window.getSelection();
    if (sel && !sel.isCollapsed) {
      dragActive = false;
      return;
    }
    dragActive = true;
    dragDecided = false;
    dragHorizontal = false;
    dragStartX = e.touches[0].clientX;
    dragStartY = e.touches[0].clientY;
    dragStartAt = Date.now();
    dragDeltaX = 0;
  }, { passive: true });
  document.addEventListener('touchmove', function (e) {
    if (!dragActive || e.touches.length !== 1) {
      dragActive = false;
      return;
    }
    var sel = window.getSelection();
    if (sel && !sel.isCollapsed) {
      dragActive = false;
      return;
    }
    var dx = e.touches[0].clientX - dragStartX;
    var dy = e.touches[0].clientY - dragStartY;
    if (!dragDecided) {
      if (Math.abs(dx) < 8 && Math.abs(dy) < 8) return;
      dragDecided = true;
      dragHorizontal = Math.abs(dx) > Math.abs(dy) * 1.25;
    }
    if (!dragHorizontal) return;
    dragDeltaX = dx;
    var damped = ((current === 0 && dx > 0) || (current === chapterPages - 1 && dx < 0))
      ? dx * 0.25
      : dx;
    bookEl.style.transition = 'none';
    bookEl.style.transform = 'translateX(' + (-current * pageWidth + damped) + 'px)';
  }, { passive: true });
  document.addEventListener('touchend', function () {
    if (!dragActive || !dragHorizontal) {
      dragActive = false;
      return;
    }
    dragActive = false;
    var elapsed = Math.max(1, Date.now() - dragStartAt);
    var velocity = Math.abs(dragDeltaX) / elapsed;
    var threshold = Math.min(84, pageWidth * 0.22);
    if (Math.abs(dragDeltaX) > threshold || (Math.abs(dragDeltaX) > 32 && velocity > 0.45)) {
      if (dragDeltaX < 0) nextPage();
      else prevPage();
    } else {
      showPage(current, true);
    }
  }, { passive: true });
  document.addEventListener('touchcancel', function () {
    if (dragActive && dragHorizontal) showPage(current, true);
    dragActive = false;
  }, { passive: true });

  document.addEventListener('click', function (e) {
    var navBtn = e.target && e.target.closest ? e.target.closest('.scroll-nav-btn') : null;
    if (navBtn) {
      e.preventDefault();
      e.stopPropagation();
      var delta = parseInt(navBtn.getAttribute('data-nav'), 10);
      if (delta === -1) bridge('onChapterBoundary', -1);
      else if (delta === 1) bridge('onChapterBoundary', 1);
      return;
    }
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
    var target = e.target;
    if (target && target.closest && (target.closest('mark.note-mark') || target.closest('a[href]') || target.closest('.scroll-nav-btn'))) {
      bridge('onInteractiveTouch');
    }
    var link = target && target.closest ? target.closest('a[href^="chapter://"]') : null;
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
    selectionInfo: selectionInfo
  };

  bridge('onShellReady');
})();
