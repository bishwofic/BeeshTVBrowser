// Runs in every page and every frame inside it, before the page's own scripts (see BrowserActivity).
// Video players embedded in frames often refuse to play ("sandboxed iframe", "disable your popup
// blocker") when the page around them adds a sandbox or when window.open doesn't return a window.
// This keeps frames unsandboxed and gives pop-ups a harmless stand-in, so the player carries on
// while nothing actually opens.
(function () {
  if (window.__beeshtv) return;
  window.__beeshtv = true;
  // XML files (feeds, sitemaps, error replies) are shown as a tree of their own elements, which
  // anything added here would appear in. Web pages, XHTML and videos opened on their own still run.
  var type = document.contentType || '';
  if (/xml/.test(type) && !/xhtml/.test(type)) return;

  // A video playing in this frame. Checks below that cost a layout or a look at every element wait
  // while one does, so they never take a frame from the video.
  var playingHere = function () {
    var vs = document.getElementsByTagName('video');
    for (var i = 0; i < vs.length; i++) if (!vs[i].paused && !vs[i].ended) return true;
    return false;
  };

  // 1. Never sandbox a frame: drop the attribute however it's set, before the frame loads.
  var setAttr = Element.prototype.setAttribute;
  Element.prototype.setAttribute = function (name, value) {
    if (this instanceof HTMLIFrameElement && String(name).toLowerCase() === 'sandbox') return;
    return setAttr.apply(this, arguments);
  };
  try {
    Object.defineProperty(HTMLIFrameElement.prototype, 'sandbox', {
      configurable: true,
      get: function () { return document.createElement('span').classList; },
      set: function () {}
    });
  } catch (e) {}
  function unsandbox(f) {
    if (!f.hasAttribute('sandbox')) return;
    f.removeAttribute('sandbox');
    // A frame keeps the sandbox it loaded with, so load it again without one.
    if (f.src) { var src = f.src; f.src = 'about:blank'; f.src = src; }
  }
  new MutationObserver(function (changes) {
    changes.forEach(function (c) {
      if (c.type === 'attributes') { if (c.target instanceof HTMLIFrameElement) unsandbox(c.target); return; }
      c.addedNodes.forEach(function (n) {
        if (n instanceof HTMLIFrameElement) unsandbox(n);
        // A live list, cheap when there are no frames inside (most added nodes).
        else if (n.getElementsByTagName) { var fs = n.getElementsByTagName('iframe'); for (var i = 0; i < fs.length; i++) unsandbox(fs[i]); }
      });
    });
  }).observe(document, { childList: true, subtree: true, attributes: true, attributeFilter: ['sandbox'] });

  // 2a. A pop-up the browser dropped looks, to the page, as if it opened: the page loses focus (as it
  //     does when a new tab comes up over it) and gets it back a moment later. Ad scripts that wait to
  //     see their window open before letting a player start see what they expect. The browser calls
  //     __beeshtvPopped in the top frame; each frame passes it on to the frames inside it.
  var popped = function () {
    try { window.dispatchEvent(new Event('blur')); document.dispatchEvent(new Event('blur')); } catch (e) {}
    setTimeout(function () { try { window.dispatchEvent(new Event('focus')); } catch (e) {} }, 300);
    for (var i = 0; i < window.frames.length; i++) {
      try { window.frames[i].postMessage({ beeshtvPopped: true }, '*'); } catch (e) {}
    }
  };
  if (window.top === window) window.__beeshtvPopped = popped;
  window.addEventListener('message', function (e) {
    if (e.data && e.data.beeshtvPopped === true && e.source === window.parent) popped();
  });

  // 2. Pop-ups: when blocking is on (BrowserActivity sets __beeshtvBlockPopups), window.open returns a
  //    stand-in window instead of opening one, so pages that check for a blocker don't stop.
  if (window.__beeshtvBlockPopups) {
    var standIn = {
      closed: false, opener: window, name: '',
      close: function () { this.closed = true; }, focus: function () {}, blur: function () {},
      postMessage: function () {}, addEventListener: function () {}, removeEventListener: function () {},
      location: { href: 'about:blank', assign: function () {}, replace: function () {}, reload: function () {} },
      document: { write: function () {}, writeln: function () {}, open: function () {}, close: function () {},
                  body: null, title: '' }
    };
    window.open = function () { return standIn; };
  }

  // 3. A text field took focus (in any frame): BeeshTV shows its own keyboard, since the TV's can't
  //    attach to the page. Leaving the field puts it away.
  function typable(el) {
    if (!el) return false;
    if (el.isContentEditable) return true;
    if (el.tagName === 'TEXTAREA') return !el.readOnly && !el.disabled;
    if (el.tagName !== 'INPUT' || el.readOnly || el.disabled) return false;
    return !/^(button|checkbox|color|file|hidden|image|radio|range|reset|submit)$/i.test(el.type || '');
  }
  if (window.BeeshTVInput) {
    document.addEventListener('focusin', function (e) { if (typable(e.target)) BeeshTVInput.focus(); }, true);
    document.addEventListener('focusout', function (e) { if (typable(e.target)) BeeshTVInput.blur(); }, true);
    // Typing on our keyboard arrives as key presses, which make the engine draw its focus ring round
    // whatever has focus. A pointer needs none, as with a mouse; a site's own focus styles still win,
    // since this rule has no weight.
    var ring = document.createElement('style');
    ring.textContent = ':where(:focus-visible){outline:none}';
    var addRing = function () { (document.head || document.documentElement).appendChild(ring); };
    if (document.documentElement) addRing(); else document.addEventListener('DOMContentLoaded', addRing);
  }

  // 3b. A video playing (in any frame) keeps the TV's screen on; see BrowserActivity.stayAwake. Each
  //     frame speaks for itself, and repeats it while it plays in case it's removed without a word.
  if (window.BeeshTVInput && BeeshTVInput.playing) {
    var frameId = Math.random().toString(36).slice(2);
    var videoPlaying = function () {
      var vs = document.getElementsByTagName('video');
      for (var i = 0; i < vs.length; i++) if (!vs[i].paused && !vs[i].ended) return true;
      return false;
    };
    var said = false;
    var tell = function () {
      var now = videoPlaying();
      if (now || said) BeeshTVInput.playing(frameId, now);
      // The frame around this one learns too, so it knows which of its frames to make full screen.
      if (now !== said && window.parent !== window) window.parent.postMessage({ __beeshtvPlaying: now }, '*');
      said = now;
    };
    ['playing', 'pause', 'ended', 'emptied'].forEach(function (ev) {
      document.addEventListener(ev, function () { setTimeout(tell, 50); }, true);
    });
    setInterval(function () { if (said) tell(); }, 15000);
    window.addEventListener('pagehide', function () { if (said) BeeshTVInput.playing(frameId, false); });

    // 3c. A real video (big, with sound, longer than a clip) starting to play: the browser offers to
    //     show it full screen. Muted previews and small autoplaying clips don't count.
    document.addEventListener('playing', function (e) {
      var v = e.target;
      if (!v || v.tagName !== 'VIDEO' || v.__beeshtvOffered || v.muted || document.fullscreenElement) return;
      var r = v.getBoundingClientRect();
      if (r.width < 320 || r.height < 180 || (isFinite(v.duration) && v.duration < 30)) return;
      v.__beeshtvOffered = true;
      if (BeeshTVInput.video) BeeshTVInput.video(frameId);
    }, true);

    // Full screen, when asked: the browser presses Ctrl+Alt+Shift+F12, which no site uses, and a key
    // press is what lets a page go full screen. The frame that gets it shows its own playing video;
    // a frame without one shows the frame inside it that has one, or asks the frame around it.
    var playingFrame = null;
    var frameOf = function (win) {
      var fs = document.querySelectorAll('iframe,frame');
      for (var i = 0; i < fs.length; i++) if (fs[i].contentWindow === win) return fs[i];
      return null;
    };
    var biggestPlaying = function () {
      var best = null, area = 0, vs = document.getElementsByTagName('video');
      for (var i = 0; i < vs.length; i++) {
        var v = vs[i], r = v.getBoundingClientRect();
        if (!v.paused && !v.ended && r.width * r.height > area) { best = v; area = r.width * r.height; }
      }
      return best;
    };
    var full = function (el) {
      try {
        var p = (el.requestFullscreen || el.webkitRequestFullscreen).call(el);
        if (p && p.catch) p.catch(function () {});
        return true;
      } catch (e) { return false; }
    };
    var goFull = function () {
      var v = biggestPlaying();
      if (v && full(v)) return;
      if (playingFrame && playingFrame.isConnected && full(playingFrame)) return;
      if (window.parent !== window) window.parent.postMessage({ __beeshtvFull: true }, '*');
    };
    window.addEventListener('keydown', function (e) {
      if (e.key !== 'F12' || !e.ctrlKey || !e.altKey || !e.shiftKey) return;
      e.preventDefault();
      e.stopImmediatePropagation();
      goFull();
    }, true);
    window.addEventListener('message', function (e) {
      var d = e.data;
      if (!d || typeof d !== 'object') return;
      if (d.__beeshtvFull === true) { goFull(); return; }
      if (typeof d.__beeshtvPlaying !== 'boolean') return;
      var f = frameOf(e.source);
      if (!f) return;
      if (d.__beeshtvPlaying) playingFrame = f; else if (playingFrame === f) playingFrame = null;
      if (window.parent !== window) window.parent.postMessage({ __beeshtvPlaying: d.__beeshtvPlaying }, '*');
    });
  }

  // 4. Blocked hosts fail the way they do with any ad blocker: the browser decides (adblock lists,
  //    DNS protection, and sites where ads are allowed). Requests the page makes from script would
  //    otherwise "succeed" with the browser's empty answer.
  if (window.BeeshTVInput && BeeshTVInput.blocks) {
    // One answer per host, so a stream's segment requests don't each wait on the browser.
    var answers = {};
    var blocked = function (url) {
      try {
        var u = new URL(url, location.href);
        if (u.hostname === location.hostname) return false;
        if (!(u.hostname in answers)) answers[u.hostname] = BeeshTVInput.blocks(u.href);
        return answers[u.hostname];
      } catch (e) { return false; }
    };
    var realFetch = window.fetch;
    if (realFetch) window.fetch = function (input, init) {
      var url = typeof input === 'string' ? input : (input && input.url) || String(input);
      if (blocked(url)) return Promise.reject(new TypeError('Failed to fetch'));
      return realFetch.apply(this, arguments);
    };
    var open = XMLHttpRequest.prototype.open, send = XMLHttpRequest.prototype.send;
    XMLHttpRequest.prototype.open = function (method, url) {
      this.__beeshtvBlocked = blocked(url);
      return open.apply(this, arguments);
    };
    XMLHttpRequest.prototype.send = function () {
      if (!this.__beeshtvBlocked) return send.apply(this, arguments);
      var x = this;
      setTimeout(function () { x.dispatchEvent(new Event('error')); x.dispatchEvent(new Event('loadend')); }, 0);
    };
    if (navigator.sendBeacon) {
      var beacon = navigator.sendBeacon.bind(navigator);
      navigator.sendBeacon = function (url, data) { return blocked(url) ? false : beacon(url, data); };
    }
  }

  // 4b. Ad-blocker tests pass. Sites test for one by asking for a well-known ad script and showing a
  //     wall if that fails, and it fails here whether the browser or the TV's own DNS blocked it. For
  //     those few ad hosts a failure is turned into an empty "loaded", so the test passes and still no
  //     ad shows. Requests that do get through are left as they are.
  var BAIT = /(^|\.)(googlesyndication\.com|doubleclick\.net|googletagservices\.com|googleadservices\.com|adservice\.google\.[a-z.]+|amazon-adsystem\.com|adnxs\.com|pubmatic\.com|carbonads\.(com|net)|buysellads\.com|popads\.net|propellerads\.com)$/i;
  var isBait = function (url) {
    try { return BAIT.test(new URL(url, location.href).hostname); } catch (e) { return false; }
  };
  var seemLoaded = function (url) {
    if (/adsbygoogle/.test(url)) {
      try { window.adsbygoogle = window.adsbygoogle || []; window.adsbygoogle.loaded = true; } catch (e) {}
    }
  };
  var probeFetch = window.fetch;
  if (probeFetch) window.fetch = function (input, init) {
    var url = typeof input === 'string' ? input : (input && input.url) || String(input);
    var p = probeFetch.apply(this, arguments);
    if (!isBait(url)) return p;
    return p.catch(function () { seemLoaded(url); return new Response('', { status: 200, statusText: 'OK' }); });
  };
  var probeOpen = XMLHttpRequest.prototype.open, probeSend = XMLHttpRequest.prototype.send;
  XMLHttpRequest.prototype.open = function (method, url) {
    this.__beeshtvBait = isBait(url) ? String(url) : null;
    return probeOpen.apply(this, arguments);
  };
  XMLHttpRequest.prototype.send = function () {
    var url = this.__beeshtvBait;
    if (!url) return probeSend.apply(this, arguments);
    var x = this, as = { readyState: 4, status: 200, statusText: 'OK', responseText: '', response: '', responseURL: url };
    Object.keys(as).forEach(function (k) {
      try { Object.defineProperty(x, k, { value: as[k], configurable: true }); } catch (e) {}
    });
    setTimeout(function () {
      ['readystatechange', 'load', 'loadend'].forEach(function (t) { x.dispatchEvent(new Event(t)); });
    }, 10);
  };
  // A <script> or picture from those hosts that failed to load reports "load" instead of "error".
  window.addEventListener('error', function (e) {
    var el = e.target;
    if (!el || el === window || !el.tagName) return;
    var src = el.src || el.href;
    if (!src || !isBait(src)) return;
    e.stopImmediatePropagation();
    seemLoaded(src);
    setTimeout(function () { el.dispatchEvent(new Event('load')); }, 0);
  }, true);

  // 5. Lighter pages (BrowserActivity sets __beeshtvLight): a TV draws every page effect itself, every
  //    frame. Backdrop blur, the costliest, is switched off; and while a video plays, the page's looping
  //    decorations (spinners, carousels, pulses) are paused and its blurred pictures drawn sharp, so
  //    every frame goes to the video. Both come back when it stops.
  if (window.__beeshtvLight) {
    // No peer-to-peer streaming: free stream players fetch video from other viewers over WebRTC as
    // well as from their servers, which on a TV costs a core and the upload, and stalls the video.
    // Without WebRTC they see no support for it and simply download from the server.
    ['RTCPeerConnection', 'webkitRTCPeerConnection', 'RTCDataChannel'].forEach(function (name) {
      try { Object.defineProperty(window, name, { value: undefined, configurable: true, writable: true }); } catch (e) {}
    });
    var css ='*,*::before,*::after{-webkit-backdrop-filter:none!important;backdrop-filter:none!important}';
    var addStyle = function () {
      var st = document.createElement('style');
      st.textContent = css;
      (document.head || document.documentElement).appendChild(st);
    };
    if (document.documentElement) addStyle(); else document.addEventListener('DOMContentLoaded', addStyle);
    var paused = [];
    var anyPlaying = playingHere;
    // Blur filters on the page (not the video's): taken out, keeping any other filter, and put back.
    var unblurred = [], lastLook = 0;
    var unblur = function () {
      var all = document.body ? document.body.getElementsByTagName('*') : [];
      for (var i = 0; i < all.length; i++) {
        var el = all[i];
        if (el.tagName === 'VIDEO' || el.__beeshtvFilter !== undefined) continue;
        var f = getComputedStyle(el).filter;
        if (!f || f.indexOf('blur(') < 0) continue;
        el.__beeshtvFilter = el.style.getPropertyValue('filter');
        el.__beeshtvPriority = el.style.getPropertyPriority('filter');
        el.style.setProperty('filter', f.replace(/blur\([^)]*\)/g, '').trim() || 'none', 'important');
        unblurred.push(el);
      }
    };
    var reblur = function () {
      unblurred.forEach(function (el) {
        el.style.setProperty('filter', el.__beeshtvFilter, el.__beeshtvPriority);
        delete el.__beeshtvFilter;
        delete el.__beeshtvPriority;
      });
      unblurred = [];
    };
    var settle = function () {
      if (anyPlaying()) {
        if (document.getAnimations) {
          document.getAnimations().forEach(function (an) {
            var t = an.effect && an.effect.getTiming && an.effect.getTiming();
            if (t && t.iterations === Infinity && an.playState === 'running') { an.pause(); paused.push(an); }
          });
        }
        // Looking at every element costs a moment, so it's done once, as the video starts.
        if (!lastLook) { lastLook = Date.now(); unblur(); }
      } else {
        paused.forEach(function (an) { try { an.play(); } catch (e) {} });
        paused = [];
        reblur();
        lastLook = 0;
      }
    };
    ['playing', 'pause', 'ended'].forEach(function (ev) {
      document.addEventListener(ev, function () { setTimeout(settle, 50); }, true);
    });
    // Decorations added later while the video plays are caught too.
    setInterval(function () { if (paused.length || unblurred.length || anyPlaying()) settle(); }, 6000);
  }

  // 6. Every site in its full desktop layout, fitted to the screen at 100%: the TV is only 960 points
  //    wide, below where sites switch to desktop, so the page's viewport is set to the width the browser
  //    asks for (1280, a laptop's) and zoomed to fill the screen exactly. The
  //    page's own viewport tag is rewritten the moment it appears, so nothing jumps.
  if (window.top === window && window.BeeshTVInput && BeeshTVInput.layoutWidth) {
    var layout = BeeshTVInput.layoutWidth(location.hostname);
    var screenW = window.__beeshtvScreen || screen.width;
    // A screen wider than that (a big or low-density TV) lays pages out at its own width, at 100%,
    // instead of blowing a laptop-sized page up to fill it.
    if (screenW > layout) layout = screenW;
    if (layout > 0) {
      var want = 'width=' + layout + ',initial-scale=' + (Math.round(screenW / layout * 1000) / 1000)
          + ',minimum-scale=0.25,maximum-scale=5,user-scalable=yes';
      var fix = function (m) { if (m.content !== want) m.content = want; };
      var ensure = function () {
        var ms = document.querySelectorAll('meta[name="viewport"]');
        if (ms.length) { for (var i = 0; i < ms.length; i++) fix(ms[i]); return; }
        var head = document.head || document.documentElement;
        if (!head) return;
        var m = document.createElement('meta');
        m.name = 'viewport';
        m.content = want;
        head.appendChild(m);
      };
      ensure();
      new MutationObserver(function (changes) {
        for (var i = 0; i < changes.length; i++) {
          var c = changes[i];
          if (c.type === 'attributes') { if (c.target.name === 'viewport') fix(c.target); continue; }
          for (var k = 0; k < c.addedNodes.length; k++) {
            var n = c.addedNodes[k];
            if (n.tagName === 'META' && n.name === 'viewport') fix(n);
          }
        }
      }).observe(document, { childList: true, subtree: true, attributes: true, attributeFilter: ['content'] });
      document.addEventListener('DOMContentLoaded', ensure);
    }
  }

  // 6b. No gaps where ads were, as uBlock Origin does it: common ad containers are hidden, so is any
  //     frame or image from a blocked ad server, and then the box around it too if nothing visible is
  //     left inside (an empty card in a row closes up instead of staying blank).
  if (window.BeeshTVInput && BeeshTVInput.adsOn && BeeshTVInput.adsOn(location.hostname)) {
    var ADS = 'ins.adsbygoogle,.adsbygoogle,[id^="google_ads_iframe"],[id^="div-gpt-ad"],[id^="gpt-ad"],' +
      '[id^="gpt_unit"],[data-google-query-id],[id^="aswift_"],[data-ad-slot],[data-ad-unit],[data-adunit],' +
      '[data-ad-unit-path],amp-ad,amp-embed[type="taboola"],.ad-slot,.ad-container,.ad-wrapper,.ad-banner,' +
      '.ad-unit,.ad-placeholder,.adsbox,.advertisement,.sponsored-ad,[id^="taboola-"],.trc_rbox_container,' +
      '.OUTBRAIN,iframe[src*="googlesyndication"],iframe[src*="doubleclick"],iframe[src*="amazon-adsystem"]';
    var adCss = document.createElement('style');
    adCss.textContent = ADS + '{display:none!important}';
    var addAdCss = function () { (document.head || document.documentElement).appendChild(adCss); };
    if (document.documentElement) addAdCss(); else document.addEventListener('DOMContentLoaded', addAdCss);

    var hostOf = function (u) { try { return new URL(u, location.href).hostname; } catch (e) { return ''; } };
    var seen = {};
    var blockedSrc = function (el) {
      var src = el.getAttribute('src') || el.getAttribute('data-src') || '';
      if (!src || src.indexOf('data:') === 0 || src.indexOf('about:') === 0) return false;
      var h = hostOf(src);
      if (!h || h === location.hostname) return false;
      if (!(h in seen)) seen[h] = BeeshTVInput.blocks('https://' + h + '/');
      return seen[h];
    };
    var MEDIA = 'img,video,canvas,svg,picture,iframe,object,embed';
    var empty = function (el) {
      if ((el.innerText || '').trim()) return false;
      var ms = el.querySelectorAll(MEDIA);
      for (var i = 0; i < ms.length; i++) {
        var m = ms[i];
        if (m.dataset.beeshtvAd) continue;
        var r = m.getBoundingClientRect();
        if (r.width > 8 && r.height > 8) return false;
      }
      return true;
    };
    var collapse = function (el) {
      if (el.dataset.beeshtvAd) return;
      el.dataset.beeshtvAd = '1';
      el.style.setProperty('display', 'none', 'important');
      // Up to four boxes around it, while they hold nothing else you can see.
      var p = el.parentElement;
      for (var i = 0; i < 4 && p && p !== document.body && p !== document.documentElement; i++) {
        if (!empty(p)) break;
        p.dataset.beeshtvAd = '1';
        p.style.setProperty('display', 'none', 'important');
        p = p.parentElement;
      }
    };
    var sweep = function () {
      if (!document.body) return;
      document.querySelectorAll(ADS).forEach(collapse);
      document.querySelectorAll('iframe,img').forEach(function (el) { if (!el.dataset.beeshtvAd && blockedSrc(el)) collapse(el); });
    };
    var pending = null;
    var later = function () {
      if (!pending) pending = setTimeout(function () { pending = null; sweep(); }, playingHere() ? 5000 : 400);
    };
    document.addEventListener('DOMContentLoaded', sweep);
    window.addEventListener('load', function () { sweep(); setTimeout(sweep, 1500); setTimeout(sweep, 4000); });
    new MutationObserver(function (changes) {
      for (var i = 0; i < changes.length; i++) {
        var added = changes[i].addedNodes;
        for (var j = 0; j < added.length; j++) if (added[j].nodeType === 1) { later(); return; }
      }
    }).observe(document, { childList: true, subtree: true });
  }

  // 6c. "Turn off your ad blocker" walls, on every site: with the shield off too, since the TV's own DNS
  //     may be what the site noticed. The usual detector scripts are answered "no ad blocker"; a wall
  //     that shows anyway (a fixed box over the page that talks about ad blockers) is taken off, with
  //     its dimmed backdrop, and the page can scroll again.
  {
    var calm = function () {
      var self = {
        onDetected: function () { return self; },
        onNotDetected: function (f) { try { f(); } catch (e) {} return self; },
        on: function (detected, f) { if (!detected) try { f(); } catch (e) {} return self; },
        check: function () { return false; }, emitEvent: function () { return self; },
        clearEvent: function () {}, setOption: function () { return self; }
      };
      return self;
    };
    ['fuckAdBlock', 'blockAdBlock', 'sniffAdBlock'].forEach(function (n) {
      var one = calm();
      try { Object.defineProperty(window, n, { get: function () { return one; }, set: function () {} }); } catch (e) {}
    });
    ['FuckAdBlock', 'BlockAdBlock', 'SniffAdBlock'].forEach(function (n) {
      try { Object.defineProperty(window, n, { get: function () { return calm; }, set: function () {} }); } catch (e) {}
    });
    try { window.canRunAds = true; window.isAdBlockActive = false; } catch (e) {}

    var WALL = /\bad[\s-]?block|\b(whitelist|allowlist) (us|this site|our site)\b|\bsupport us by (disabling|allowing)\b|\ballow ads\b/i;
    var fixedUp = function (el) {
      var top = null;
      for (var n = el; n && n !== document.body && n !== document.documentElement; n = n.parentElement) {
        var pos = getComputedStyle(n).position;
        if (pos === 'fixed' || pos === 'sticky') top = n;
      }
      return top;
    };
    var covers = function (el, part) {
      var r = el.getBoundingClientRect();
      return r.width * r.height >= innerWidth * innerHeight * part;
    };
    var unlock = function () {
      [document.documentElement, document.body].forEach(function (n) {
        if (!n) return;
        var cs = getComputedStyle(n);
        if (cs.overflow === 'hidden' || cs.overflowY === 'hidden') n.style.setProperty('overflow', 'auto', 'important');
        if (n === document.body && cs.position === 'fixed') n.style.setProperty('position', 'static', 'important');
        if (cs.filter && cs.filter.indexOf('blur(') >= 0) n.style.setProperty('filter', 'none', 'important');
      });
      // Walls often blur the page's main block instead of the body.
      var kids = document.body ? document.body.children : [];
      for (var i = 0; i < kids.length; i++) {
        var f = getComputedStyle(kids[i]).filter;
        if (f && f.indexOf('blur(') >= 0) kids[i].style.setProperty('filter', 'none', 'important');
      }
    };
    var tearDown = function () {
      if (!document.body || !document.elementsFromPoint) return;
      var gone = false;
      [[0.5, 0.5], [0.5, 0.3], [0.5, 0.7]].forEach(function (at) {
        var stack = document.elementsFromPoint(innerWidth * at[0], innerHeight * at[1]);
        for (var i = 0; i < stack.length; i++) {
          var box = fixedUp(stack[i]);
          if (!box || !box.isConnected) continue;
          var words = (box.innerText || '').trim();
          if (words.length > 0 && words.length < 2000 && WALL.test(words)) { box.remove(); gone = true; continue; }
          // The dimmed backdrop under such a wall: fixed, nearly the whole screen, no words.
          if (gone && words.length < 20 && covers(box, 0.8)) box.remove();
        }
      });
      if (gone) unlock();
    };
    // Often for the first minute (when walls appear), then now and then; not while a video plays,
    // since each look costs a layout.
    var looks = 0;
    var look = function () {
      if (!playingHere()) tearDown();
      looks++;
      setTimeout(look, looks < 40 ? 1500 : 20000);
    };
    if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', look); else look();
  }

  // 7. YouTube's own ads (the ones inside videos), as Brave and uBlock Origin do it: the player is
  //    given its data with the ad schedule taken out, so no ad is ever set up. If one still starts, it
  //    is skipped to its end, muted, and the skip button pressed. Ad slots on the page are hidden.
  //    Off when ad blocking is off, or ads are allowed on YouTube.
  if (/(^|\.)youtube(-nocookie)?\.com$/.test(location.hostname) && window.BeeshTVInput && BeeshTVInput.adsOn
      && BeeshTVInput.adsOn(location.hostname)) {
    var AD_KEYS = ['adPlacements', 'playerAds', 'adSlots', 'adBreakHeartbeatParams'];
    var prune = function (o) {
      if (!o || typeof o !== 'object') return o;
      AD_KEYS.forEach(function (k) { if (k in o) delete o[k]; });
      if (o.playerResponse) prune(o.playerResponse);
      if (Array.isArray(o)) o.forEach(prune);
      return o;
    };
    var parse = JSON.parse;
    JSON.parse = function () { return prune(parse.apply(this, arguments)); };
    var json = Response.prototype.json;
    Response.prototype.json = function () { return json.apply(this, arguments).then(prune); };
    ['ytInitialPlayerResponse', 'ytInitialData'].forEach(function (name) {
      var held;
      try {
        Object.defineProperty(window, name, {
          configurable: true,
          get: function () { return held; },
          set: function (v) { held = prune(v); }
        });
      } catch (e) {}
    });
    var hide = document.createElement('style');
    hide.textContent = '.ytp-ad-module,.ytp-ad-overlay-container,.ytp-ad-image-overlay,#player-ads,' +
      'ytd-ad-slot-renderer,ytd-display-ad-renderer,ytd-promoted-sparkles-web-renderer,ytd-in-feed-ad-layout-renderer,' +
      'ytd-banner-promo-renderer,ytd-statement-banner-renderer,ytm-promoted-sparkles-web-renderer,' +
      'ytm-companion-ad-renderer,ytm-ad-slot-renderer,ytm-promoted-video-renderer,.ytm-promoted-sparkles-text-search-renderer' +
      '{display:none!important}';
    var addHide = function () { (document.head || document.documentElement).appendChild(hide); };
    if (document.documentElement) addHide(); else document.addEventListener('DOMContentLoaded', addHide);
    setInterval(function () {
      var player = document.querySelector('.ad-showing');
      if (!player) return;
      var v = player.querySelector('video');
      if (v) { v.muted = true; if (isFinite(v.duration) && v.duration > 0) v.currentTime = v.duration; }
      var skip = document.querySelector('.ytp-ad-skip-button,.ytp-ad-skip-button-modern,.ytp-skip-ad-button');
      if (skip) skip.click();
    }, 300);
  }

  // 7b. A stream that stalls into a slide show mends itself (Lighter pages). A player left playing a
  //     long time can end up feeding the TV's decoder slower than the video runs, so most frames come
  //     out late and are dropped; a fresh start of the player plays smoothly again. When a playing
  //     video drops more than half its frames for 15 seconds, it's put back in step first (a live
  //     stream to its live edge, anything else to where it is); if that doesn't help, a player in a
  //     frame is loaded again, at most once every 3 minutes.
  if (window.__beeshtvLight) {
    var mend = function (v) {
      v.__beeshtvMends = (v.__beeshtvMends || 0) + 1;
      if (v.__beeshtvMends === 1) {
        try {
          var s = v.seekable, live = !isFinite(v.duration) || v.duration > 86400;
          if (live && s.length) v.currentTime = Math.max(s.start(s.length - 1), s.end(s.length - 1) - 4);
          else v.currentTime = v.currentTime;
        } catch (e) {}
        return;
      }
      if (window.top === window) return;
      var key = '__beeshtvMended', now = Date.now(), last = 0;
      try { last = +sessionStorage.getItem(key) || 0; } catch (e) {}
      if (now - last < 180000) return;
      try { sessionStorage.setItem(key, String(now)); } catch (e) {}
      location.reload();
    };
    setInterval(function () {
      var vs = document.getElementsByTagName('video');
      for (var i = 0; i < vs.length; i++) {
        var v = vs[i];
        if (v.paused || v.ended || v.readyState < 2 || !v.getVideoPlaybackQuality) { v.__beeshtvQ = null; continue; }
        var q = v.getVideoPlaybackQuality(), was = v.__beeshtvQ;
        v.__beeshtvQ = { total: q.totalVideoFrames, dropped: q.droppedVideoFrames, bad: was ? was.bad : 0 };
        if (!was) continue;
        var shown = q.totalVideoFrames - was.total, lost = q.droppedVideoFrames - was.dropped;
        v.__beeshtvQ.bad = shown >= 20 && lost / shown > 0.5 ? was.bad + 1 : 0;
        if (v.__beeshtvQ.bad >= 3) { v.__beeshtvQ.bad = 0; mend(v); }
        else if (v.__beeshtvQ.bad === 0 && v.__beeshtvMends && shown >= 20) v.__beeshtvMends = 0;
      }
    }, 5000);
  }

  // 8. Read as a regular browser to players that check.
  try { Object.defineProperty(navigator, 'webdriver', { get: function () { return false; } }); } catch (e) {}

  // 9. The pointer jumps from one clickable thing to the next (BrowserActivity.jump), as on a games
  //    console. Given where the pointer is and a direction (1 left, 2 right, 4 up, 8 down), finds the
  //    nearest link, button, field, video or frame that way, scrolls it into view if it's just off
  //    screen, and answers where its middle is, or null for nothing there.
  //    Video players usually sit in a frame from another site, which this page can't look into. So
  //    with the pointer on a frame, the question goes to the frame (this same script runs there, and
  //    in frames inside it), which wakes the player's controls and answers in its own coordinates; only
  //    when nothing is left that way inside does the pointer leave the player. The answer reaches the
  //    browser through the beeshtvJump channel (see BrowserActivity).
  var JUMP = 'a[href],button,input:not([type=hidden]),select,textarea,summary,video,iframe,label[for],'
      + '[role=button],[role=link],[role=tab],[role=menuitem],[role=option],[role=checkbox],[role=radio],'
      + '[role=switch],[role=slider],[onclick],[tabindex]:not([tabindex="-1"]),[contenteditable=""],[contenteditable=true],'
      // Player controls drawn as plain divs, with no role or tabindex to go by: Clappr's volume icon
      // and bar, Fluid Player's buttons and Flowplayer's volume.
      + '.drawer-icon-container[data-volume],.bar-container[data-volume],.fluid_button,.fluid_control_volume_container,'
      + '.fp-volumebtn,.fp-volumebar';
  // A player shows its controls when the mouse moves over it, and hides them again when it stops.
  var wake = function (px, py) {
    var el = document.elementFromPoint(px, py);
    if (!el) return;
    var at = { bubbles: true, cancelable: true, clientX: px, clientY: py, view: window };
    try { el.dispatchEvent(new PointerEvent('pointermove', Object.assign({ pointerType: 'mouse', isPrimary: true }, at))); } catch (e) {}
    ['mousemove', 'mouseover'].forEach(function (t) {
      try { el.dispatchEvent(new MouseEvent(t, at)); } catch (e) {}
    });
  };
  var inPlayer = function (px, py) {
    var all = document.elementsFromPoint ? document.elementsFromPoint(px, py) : [];
    for (var i = 0; i < all.length; i++) if (all[i].tagName === 'VIDEO') return true;
    return false;
  };
  // Some sites lay an empty, see-through sheet over a player's frame to catch the first tap, so
  // neither the pointer nor OK reaches the player. A sheet: a plain box with nothing in it and
  // nothing drawn, over nearly all of the frame.
  var isSheet = function (el, frame) {
    if (!el || el.tagName !== 'DIV' && el.tagName !== 'SPAN') return false;
    if (el.childElementCount || (el.textContent || '').trim() || el.shadowRoot || el.matches(JUMP)) return false;
    var r = el.getBoundingClientRect(), f = frame.getBoundingClientRect();
    if (f.width < 200 || f.height < 120) return false;
    var w = Math.min(r.right, f.right) - Math.max(r.left, f.left), h = Math.min(r.bottom, f.bottom) - Math.max(r.top, f.top);
    if (w < f.width * 0.9 || h < f.height * 0.9) return false;
    var c = getComputedStyle(el);
    return c.backgroundImage === 'none' && /^(transparent|rgba\(.*, 0\))$/.test(c.backgroundColor);
  };
  // What's at a point, with any sheets over a frame there taken out of the way of clicks.
  var sheeted = [];
  var lift = function (x, y) {
    var all = document.elementsFromPoint ? document.elementsFromPoint(x, y) : [];
    var n = 0;
    while (n < all.length && all[n].tagName !== 'IFRAME') n++;
    if (!n || n === all.length) return all[0] || null;
    for (var i = 0; i < n; i++) if (!isSheet(all[i], all[n])) return all[0];
    for (var j = 0; j < n; j++) all[j].style.setProperty('pointer-events', 'none', 'important');
    // The site puts its sheet back after a while, maybe with the pointer resting on Play: keep looking.
    if (sheeted.indexOf(all[n]) < 0) {
      if (!sheeted.length) var timer = setInterval(function () {
        sheeted = sheeted.filter(function (f) { return f.isConnected; });
        if (!sheeted.length) { clearInterval(timer); return; }
        if (document.hidden) return;
        sheeted.forEach(function (f) {
          var r = f.getBoundingClientRect();
          lift((r.left + r.right) / 2, (Math.max(0, r.top) + Math.min(window.innerHeight, r.bottom)) / 2);
        });
      }, 400);
      sheeted.push(all[n]);
    }
    return all[n];
  };
  // The best place to jump to in this frame, in its own coordinates; null for nothing that way.
  var search = function (px, py, dir) {
    var W = window.innerWidth, H = window.innerHeight;
    var horiz = dir === 1 || dir === 2, sign = dir === 2 || dir === 8 ? 1 : -1;
    var reach = H * 1.5;
    // Rows and columns are measured from the thing the pointer is on, not just its tip, so the
    // next item along a menu wins over a nearer one in the row below.
    var at = document.elementFromPoint(px, py);
    at = at && at.closest ? at.closest(JUMP) : null;
    var from = at ? at.getBoundingClientRect() : null;
    if (!from || from.width * from.height > W * H * 0.5) from = { top: py, bottom: py, left: px, right: px };
    // Leaving its row (or column) costs this much on top of the distance.
    var offLine = horiz ? W * 0.3 : H * 0.1;
    var found = [];
    var els = document.querySelectorAll(JUMP);
    for (var i = 0; i < els.length; i++) {
      var el = els[i], r = el.getBoundingClientRect();
      if (r.width < 6 || r.height < 6) continue;
      // Whole-page wrappers aren't a place to stop; a video or a player frame is.
      if (r.width * r.height > W * H * 0.5 && el.tagName !== 'VIDEO' && el.tagName !== 'IFRAME') continue;
      if (r.right < 0 || r.left > W || r.bottom < -reach || r.top > H + reach) continue;
      if (horiz && (r.bottom < 0 || r.top > H)) continue;
      // Not what the pointer is on already; but a frame scrolled under a sticky header, with the
      // pointer on a link in that header, is somewhere to go.
      if (el === at || px >= r.left && px <= r.right && py >= r.top && py <= r.bottom
          && !(at && el.tagName === 'IFRAME')) continue;
      var cx = (r.left + r.right) / 2, cy = (r.top + r.bottom) / 2;
      var along = horiz ? sign * (cx - px) : sign * (cy - py);
      var lo = horiz ? r.top : r.left, hi = horiz ? r.bottom : r.right;
      var flo = horiz ? from.top : from.left, fhi = horiz ? from.bottom : from.right;
      var across = hi < flo ? flo - hi : lo > fhi ? lo - fhi : 0;
      // Ahead of the pointer, and roughly in line with it rather than far off to the side: within
      // 45 degrees first, and only if there's nothing there, a wider angle.
      if (along < 8 || across > along * 3 + 24) continue;
      // A player is as near as its edge: its middle is far off, and something small beside it would win.
      var far = along;
      if (el.tagName === 'IFRAME' || el.tagName === 'VIDEO') {
        var edge = dir === 1 ? px - r.right : dir === 2 ? r.left - px : dir === 4 ? py - r.bottom : r.top - py;
        if (edge > 0) far = edge;
      }
      found.push({ el: el, wide: across > along + 24, score: far + (across > 0 ? across * 2 + offLine : 0) });
    }
    found.sort(function (a, b) { return a.wide !== b.wide ? (a.wide ? 1 : -1) : a.score - b.score; });
    // A player hides its controls (faded out, or visibility: hidden) while the video plays and shows
    // them when the mouse moves, which landing on one does: where there's a video, a hidden control
    // still counts.
    // Only a hidden control in a row of them, as on a control bar; a lone hidden button (a closed
    // panel's, say) stays out.
    var player = document.getElementsByTagName('video').length > 0;
    var isShown = function (el) { return !el.checkVisibility || el.checkVisibility({ opacityProperty: true, visibilityProperty: true }); };
    var hiddenRows = [];
    if (player) for (var h = 0; h < els.length; h++) {
      var hr = els[h].getBoundingClientRect();
      if (hr.width >= 6 && hr.height >= 6 && !isShown(els[h])) hiddenRows.push((hr.top + hr.bottom) / 2);
    }
    var inBar = function (el) {
      var hr = el.getBoundingClientRect(), y = (hr.top + hr.bottom) / 2, n = 0;
      for (var k = 0; k < hiddenRows.length; k++) if (Math.abs(hiddenRows[k] - y) < 20) n++;
      return n >= 3;
    };
    for (var j = 0; j < found.length && j < 40; j++) {
      var e = found[j].el;
      var shown = isShown(e);
      if (!shown && !(player && inBar(e))) continue;
      var b = e.getBoundingClientRect();
      if (b.top < 0 || b.bottom > H) {
        e.scrollIntoView({ block: 'nearest', inline: 'nearest', behavior: 'instant' });
        b = e.getBoundingClientRect();
      }
      var x = (b.left + b.right) / 2, y = (Math.max(0, b.top) + Math.min(H, b.bottom)) / 2;
      // Something drawn over it (a cookie banner, say) is what a click would hit: skip it. A hidden
      // control can't be hit until it shows, so it isn't asked.
      var top = !shown ? null : e.tagName === 'IFRAME' ? lift(x, y) : document.elementFromPoint(x, y);
      if (top && top !== e && !e.contains(top) && !top.contains(e)) continue;
      return [x, y];
    }
    return null;
  };
  // Questions sent into frames and not answered yet, by id.
  var asked = {}, askedSeq = 0;
  // Finds the next place in this frame or a frame inside it, and calls done([x, y] or null) within
  // budget milliseconds; a frame inside gets a little less, so each answer gets back in time.
  var jumpHere = function (px, py, dir, done, budget) {
    var el = lift(px, py);
    if (el && el.tagName === 'IFRAME' && el.contentWindow && budget > 200) {
      var r = el.getBoundingClientRect(), id = ++askedSeq, settled = false;
      // The frame counts in its own pixels, which aren't this page's when the page is zoomed (the
      // bar's zoom sets CSS zoom on it) or the frame is scaled: on screen the frame is r wide, to
      // itself clientWidth. Its content starts inside its border.
      var sx = el.clientWidth > 0 ? r.width / (el.clientWidth + el.clientLeft * 2) : 1;
      var sy = el.clientHeight > 0 ? r.height / (el.clientHeight + el.clientTop * 2) : 1;
      var ox = r.left + el.clientLeft * sx, oy = r.top + el.clientTop * sy;
      var answer = function (p) {
        if (settled) return;
        settled = true;
        delete asked[id];
        if (p) done([ox + p[0] * sx, oy + p[1] * sy]);
        else done(search(px, py, dir));
      };
      asked[id] = answer;
      try {
        el.contentWindow.postMessage({ beeshtvJump: { id: id, x: (px - ox) / sx, y: (py - oy) / sy, dir: dir, budget: budget - 120 } }, '*');
      } catch (e) { answer(null); return; }
      // A frame without this script (or a slow one) doesn't answer: carry on outside it.
      setTimeout(function () { answer(null); }, budget - 60);
      return;
    }
    if (!inPlayer(px, py)) { done(search(px, py, dir)); return; }
    // On a player: its controls come up a moment after the mouse arrives, so look again a few
    // times until they're there (or there's nothing that way).
    wake(px, py);
    var until = Date.now() + Math.min(500, budget - 100);
    var attempt = function () {
      var p = search(px, py, dir);
      if (p || Date.now() >= until) done(p);
      else { wake(px, py); setTimeout(attempt, 80); }
    };
    setTimeout(attempt, 60);
  };
  window.addEventListener('message', function (e) {
    var d = e.data;
    if (!d || typeof d !== 'object') return;
    if (d.beeshtvJumpReply && asked[d.beeshtvJumpReply.id]) {
      asked[d.beeshtvJumpReply.id](d.beeshtvJumpReply.p);
    } else if (d.beeshtvJump && window.top !== window && e.source === window.parent) {
      var q = d.beeshtvJump;
      jumpHere(q.x, q.y, q.dir, function (p) {
        try { e.source.postMessage({ beeshtvJumpReply: { id: q.id, p: p } }, '*'); } catch (x) {}
      }, q.budget || 400);
    }
  });
  if (window.top === window) {
    // Called by the browser with the pointer as a fraction of the window; answers on the channel.
    window.__beeshtvJump = function (fx, fy, dir, id) {
      if (typeof beeshtvJump === 'undefined') return false;
      var W = window.innerWidth, H = window.innerHeight;
      jumpHere(fx * W, fy * H, dir, function (p) {
        beeshtvJump.postMessage(JSON.stringify({ id: id, p: p ? [p[0] / W, p[1] / H] : null }));
      }, 2000);
      return true;
    };
  }
})();
