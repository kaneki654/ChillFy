/* ChillFy lofi behaviour + ad killer — injected by diskpatch.py inside the SpotDev fence.
   Must load as a plain <script> in <head>, before xpui-snapshot.js (the ad killer
   hooks the rspack loader at boot). */
(function(){
  if (window.__CHILLFY__) { return; }
  window.__CHILLFY__ = 1;

  var root = document.documentElement;
  var cfg = (window.__SPOTDEV__ && window.__SPOTDEV__.config) || {};
  var brandName = cfg.brand || 'ChillFy';
  root.classList.add('chillfy');

  /* ---- vibe modes: full -> calm (no rain) -> lite (no fx) ---- */
  var KEY = 'chillfy.fx';
  var fx = 'full';
  try { fx = localStorage.getItem(KEY) || 'full'; } catch (e) {}
  function applyFx(){
    root.classList.toggle('chill-norain', fx !== 'full');
    root.classList.toggle('chill-lite', fx === 'lite');
  }
  applyFx();

  /* ---- toast ---- */
  var toastTimer = 0;
  function toast(msg){
    var t = document.getElementById('chillfy-toast');
    if (!t) { t = document.createElement('div'); t.id = 'chillfy-toast'; document.body.appendChild(t); }
    t.textContent = msg;
    t.classList.add('show');
    clearTimeout(toastTimer);
    toastTimer = setTimeout(function(){ t.classList.remove('show'); }, 1600);
  }

  document.addEventListener('keydown', function(e){
    if (!e.ctrlKey || !e.altKey || e.code !== 'KeyL') { return; }
    fx = fx === 'full' ? 'calm' : (fx === 'calm' ? 'lite' : 'full');
    try { localStorage.setItem(KEY, fx); } catch (x) {}
    applyFx();
    toast('vibe: ' + fx);
  });

  /* ---- debug: Ctrl+Alt+D copies the now-playing + any ad markup to clipboard ---- */
  document.addEventListener('keydown', function(e){
    if (!e.ctrlKey || !e.altKey || e.code !== 'KeyD') { return; }
    var parts = [];
    var pp = document.querySelector('[data-testid="control-button-playpause"]');
    parts.push('playpause aria-label: ' + (pp ? pp.getAttribute('aria-label') : 'none'));
    parts.push('ad blocker: ' + JSON.stringify(window.__CHILLFY_ADS__ || null));
    var bar = document.querySelector('[data-testid="now-playing-bar"]')
           || document.querySelector('.Root__now-playing-bar');
    parts.push('--- now-playing-bar ---\n' + (bar ? bar.outerHTML : 'none'));
    var hits = document.querySelectorAll(
      '[data-testid*="ad" i],[aria-label*="advert" i],[aria-label*="sponsor" i],' +
      '[class*="dvertis" i],[class*="Upsell" i],[href*="premium" i]');
    parts.push('--- ad-ish matches: ' + hits.length + ' ---');
    for (var i = 0; i < hits.length && i < 12; i++) {
      parts.push('[' + i + '] ' + hits[i].outerHTML.slice(0, 600));
    }
    var dump = parts.join('\n\n');
    var done = function(){ toast('DOM copied — paste it to Claude'); };
    try {
      navigator.clipboard.writeText(dump).then(done, function(){
        var ta = document.createElement('textarea');
        ta.value = dump; document.body.appendChild(ta); ta.select();
        try { document.execCommand('copy'); done(); } catch (z) { toast('copy failed'); }
        ta.remove();
      });
    } catch (z) { toast('copy failed'); }
  });

  /* ================= AD KILLER =================
   * Spotify Free's audio ads never touch the page: the native core
   * pre-downloads them into ad "slots" ("stream" = between songs) and plays
   * one whenever its stream-time timer runs out. Hiding DOM or muting can't
   * stop that, so we talk to the core through the client's own esperanto RPC
   * bridge (the one xpui itself uses for ads) and, for every slot:
   *   - disable it          -> core refuses: "slot_is_disabled"
   *   - drop its inventory  -> ads it already downloaded are discarded
   *   - point its ad server at a dead address, push the ad-break timer out
   * then keep it that way: re-apply on slot events and every 20s, and stop
   * xpui from re-enabling slots. An ad that still reaches the player gets
   * skipped; muting is only the last resort if the core refuses the skip.
   * Display ads (the home page "Shop now" takeover, leaderboard, embedded
   * Now Playing / playlist cards) skip the slot switch: xpui asks the core
   * with getAd(), which hands one over even from a disabled slot, so the
   * connector answers those with "no ad" and nothing is downloaded or shown.
   */
  var AD_SEL = [
    '[data-testid="ad-banner"]','[data-testid="ad-billboard"]',
    '[data-testid="ad-entity-container"]','[data-testid="ad-container"]',
    '[data-testid="leaderboard-ad"]','[data-testid="animated-ads"]',
    '[data-testid="sponsored-label"]','[data-testid="hpto-container"]',
    '[data-testid="premium-banner"]','[data-testid="upgrade-button"]',
    '[data-testid="upgrade-to-premium"]','[data-testid="premium-promo"]',
    '[aria-label*="Advertisement" i]','[aria-label*="Sponsored" i]',
    '[class*="AdvertisingBanner"]','[class*="advertising"]',
    '[class*="UpsellBanner"]','[class*="Upsell"]','[class*="upgradeButton"]',
    'a[href*="/premium" i]','div[data-ad-slot]',
    '[data-testid="home-ads-container"]','[data-testid="home-ad-card"]'
  ].join(',');

  function hideAds(){
    try {
      document.querySelectorAll(AD_SEL).forEach(function(e){
        /* never the player bar: React reuses those nodes, they'd stay hidden after an ad */
        if (e.closest('[data-testid="now-playing-bar"]')) { return; }
        e.style.setProperty('display','none','important');
      });
    } catch (e) {}
  }

  /* deterministic ad signals from this client's markup (the player bar carries
     data-testadtype="ad-type-ad" while an ad plays). No free-text matching:
     an ad on air now gets skipped, and a song titled "Sponsored" must not. */
  var AD_ON = '[data-testadtype="ad-type-ad"],[data-testid="ad-controls"],'
            + '[data-context-item-type="ad"],[data-testid="context-ad-logo"],'
            + '[data-testid="now-playing-widget-v2"][aria-label="Advertisement"]';
  function adOnAir(){ return !!document.querySelector(AD_ON); }

  var DEAD_AD_SERVER = 'http://127.0.0.1:9/chillfy-no-ads';
  var NO_AD_BREAKS = 31536000n;             /* seconds to the next ad break: a year */
  var ADS = window.__CHILLFY_ADS__ = {
    state: 'waiting for Spotify', slots: [], dropped: 0, refused: 0, skipped: 0, muted: 0, errors: []
  };
  var ak = { req: null, cid: null, src: '', conn: null, settings: null, slots: null,
             subs: {}, last: {}, busy: 0, told: false };

  function adErr(where, e){
    var msg = where + ': ' + ((e && (e.message || e.name)) || e);
    if (ADS.errors.length < 25) { ADS.errors.push(msg); }
    try { console.warn('[ChillFy ads] ' + msg); } catch (x) {}
  }

  /* xpui-snapshot.js is a rspack runtime: it hands its require() to anything
     queued on self.rspackChunk. This file runs before it, so we get it at boot,
     find the module exporting adsCoreConnector, and arm the moment xpui loads it. */
  function onRequire(r){
    if (ak.req || typeof r !== 'function' || !r.m) { return; }
    ak.req = r;
    var ids = Object.keys(r.m);
    for (var i = 0; i < ids.length && !ak.cid; i++) {
      var s;
      try { s = Function.prototype.toString.call(r.m[ids[i]]); } catch (e) { continue; }
      if (s.indexOf('adsCoreConnector:') !== -1 && s.indexOf('.clearAllAds(') !== -1
          && s.indexOf('.updateSlotEnabled(') !== -1) { ak.cid = ids[i]; ak.src = s; }
    }
    if (!ak.cid) { ADS.state = 'ad connector not found in this Spotify build'; return; }
    var f = r.m[ak.cid];
    try {
      r.m[ak.cid] = function(m){
        var out = f.apply(this, arguments);
        try { arm(m.exports.adsCoreConnector); } catch (e) { adErr('arm', e); }
        return out;
      };
    } catch (e) { /* module table locked: lateArm() picks it up once the UI is up */ }
  }
  function queueHook(q){
    q.push([[Symbol('chillfy')], {}, function(r){ onRequire(r); return r; }]);
  }
  try { queueHook(self.rspackChunk = self.rspackChunk || []); } catch (e) { adErr('loader', e); }

  /* the connector's own imports give us the esperanto transport and the
     ads Settings / Slots service clients, whatever this build minified them to */
  function services(){
    var r = ak.req, s = ak.src;
    var sig = s.match(/^[^(]*\(\s*[\w$]+\s*,\s*[\w$]+\s*,\s*([\w$]+)\s*\)/);
    var rq = (sig ? sig[1] : 'i').replace(/[$]/g, '\\$&');
    var deps = {}, m, re = new RegExp('([\\w$]+)=' + rq + '\\((\\d+)\\)', 'g');
    while ((m = re.exec(s))) { deps[m[1]] = m[2]; }
    var t = s.match(/new ([\w$]+)\.[\w$]+\(([\w$]+)\.([\w$]+)\)/);
    var transport = t && deps[t[2]] && r(deps[t[2]])[t[3]];
    if (!transport || typeof transport.callSingle !== 'function') {
      throw new Error('esperanto transport not found');
    }
    function service(id){
      for (var v in deps) {
        var ex;
        try { ex = r(deps[v]); } catch (e) { continue; }
        for (var k in ex) {
          var c;
          try { c = ex[k]; } catch (e) { continue; }
          if (typeof c === 'function' && c.SERVICE_ID === id) { return c; }
        }
      }
      throw new Error(id + ' not found');
    }
    ak.settings = new (service('spotify.ads.esperanto.proto.Settings'))(transport);
    ak.slots = new (service('spotify.ads.esperanto.proto.Slots'))(transport);
  }

  function arm(conn){
    if (!conn || ak.conn) { return; }
    ak.conn = conn;
    try { services(); } catch (e) { adErr('services', e); ADS.state = 'ad services not found'; return; }
    /* xpui re-enables banner slots and creates new ones as views mount: keep them dead */
    conn.enableSlot = function(){ return Promise.resolve({ status: 0 }); };
    /* display ads: getAd() is the only way xpui pulls one (home "hpto" takeover, leaderboard,
       embedded NPV / playlist), and it ignores the slot switch. undefined is what getAd itself
       returns for an empty slot, and every caller already treats it as "no ad" */
    conn.getAd = function(slotId){
      ADS.refused++;
      ADS.lastRefused = slotId;
      return Promise.resolve(undefined);
    };
    var create = conn.createSlot;
    conn.createSlot = function(id){
      var p = create.apply(conn, arguments);
      Promise.resolve(p).then(function(){ killSlot(id, true); }, function(){});
      return p;
    };
    ADS.state = 'armed';
    [250, 1500, 4000, 10000].forEach(function(ms){ setTimeout(enforce, ms); });
    setInterval(enforce, 20000);
  }

  function killSlot(id, force){
    if (!ak.settings || !id) { return Promise.resolve(); }
    var now = Date.now();
    if (!force && now - (ak.last[id] || 0) < 1500) { return Promise.resolve(); }  /* event echo */
    ak.last[id] = now;
    /* enabled:false is the proto default, so the encoder leaves the field out;
       the core reads that as "off" (fetch/trigger then fail with slot_is_disabled) */
    return Promise.all([
      ak.settings.updateSlotEnabled({ slotId: id, enabled: false }),
      ak.slots.clearAllAds({ slotId: id })
    ]).catch(function(e){ adErr('slot ' + id, e); });
  }

  function watchSlot(id){
    if (ak.subs[id] || !ak.conn) { return; }
    ak.subs[id] = 1;
    try { ak.subs[id] = ak.conn.subscribeToSlot(id, function(){ killSlot(id); }) || 1; }
    catch (e) { adErr('watch ' + id, e); }
  }

  async function enforce(){
    if (!ak.slots || (ak.busy && Date.now() - ak.busy < 15000)) { return; }
    ak.busy = Date.now();
    try {
      var list = (await ak.slots.getSlots({})).adSlots || [];
      var ids = list.map(function(x){ return x.slotId; }).filter(Boolean);
      var queued = list.reduce(function(n, x){ return n + ((x.availableAds && x.availableAds.length) || 0); }, 0);
      if (ids.length) {
        await ak.settings.updateAdServerEndpoint({ slotIds: ids, url: DEAD_AD_SERVER })
          .catch(function(e){ adErr('endpoint', e); });
        await Promise.all(ids.map(function(id){ return killSlot(id, true); }));
        if (ids.indexOf('stream') !== -1) {
          await ak.settings.updateStreamTimeInterval({ slotId: 'stream', timeInterval: NO_AD_BREAKS })
            .catch(function(e){ adErr('interval', e); });
        }
        ids.forEach(watchSlot);
      }
      if (queued) {
        ADS.dropped += queued;
        if (window.__SPOTDEV__) { window.__SPOTDEV__.ads += queued; }
      }
      ADS.slots = ids;
      ADS.state = ids.length ? 'blocking ' + ids.length + ' ad slots' : 'armed, no ad slots yet';
      ADS.checked = new Date().toLocaleTimeString();
      if (!ak.told && ids.indexOf('stream') !== -1) {
        ak.told = true;
        setTimeout(function(){ toast('ads blocked · ' + ids.length + ' ad slots off'); }, 4500);
      }
    } catch (e) { adErr('enforce', e); }
    ak.busy = 0;
  }

  /* fallbacks if the boot hook missed: other chunk-array names, already-loaded module */
  function lateArm(){
    if (ak.conn) { return; }
    if (!ak.req) {
      Object.getOwnPropertyNames(self).forEach(function(k){
        if (ak.req || !/^(rspack|webpack)Chunk/.test(k)) { return; }
        var q = self[k];
        if (q && q.push !== Array.prototype.push) { try { queueHook(q); } catch (e) {} }
      });
    }
    if (ak.req && ak.cid && document.querySelector('[data-testid="now-playing-bar"]')) {
      try { arm(ak.req(ak.cid).adsCoreConnector); } catch (e) { adErr('late arm', e); }
    }
  }

  function muteButton(){
    return document.querySelector('[data-testid="volume-bar-toggle-mute-button"]')
        || document.querySelector('button[aria-label*="Mute" i]')
        || document.querySelector('button[aria-label*="ute volume" i]');
  }
  function isMutedNow(b){
    var l = (b && b.getAttribute('aria-label') || '').toLowerCase();
    return /unmute/.test(l);           /* label says "Unmute" => currently muted */
  }

  /* last line of defence: an ad already on air (e.g. it started before we armed) */
  var adSeen = 0, adMuted = false;
  function guardPlayer(){
    hideAds();
    lateArm();
    var on = adOnAir(), now = Date.now(), b = muteButton();
    root.classList.toggle('chill-ad', on);
    if (on) {
      if (!adSeen) {
        adSeen = now;
        enforce();                                   /* drop whatever else is queued */
        try { if (ak.conn) { ak.conn.skipToNext(); } } catch (e) { adErr('skip', e); }
        var sk = document.querySelector('[data-testid="control-button-skip-forward"]');
        if (sk && sk.getAttribute('aria-disabled') !== 'true' && !sk.disabled) { sk.click(); }
      } else if (!adMuted && now - adSeen > 2000) {
        /* the core refused the skip: silence it until it ends */
        if (b && !isMutedNow(b)) { b.click(); }
        adMuted = true;
        ADS.muted++;
        toast('ad could not be skipped · muted');
      }
    } else if (adSeen) {
      if (adMuted) {
        if (b && isMutedNow(b)) { b.click(); }       /* restore when music returns */
      } else {
        ADS.skipped++;
        toast('ad skipped');
      }
      if (window.__SPOTDEV__) { window.__SPOTDEV__.ads++; }
      adSeen = 0;
      adMuted = false;
    }
  }
  /* ============================================= */

  function mood(h){
    if (h < 5)  { return 'late night'; }
    if (h < 11) { return 'morning'; }
    if (h < 17) { return 'afternoon'; }
    if (h < 21) { return 'evening'; }
    return 'night';
  }

  function clock(){
    if (!document.body) { return; }
    var c = document.getElementById('chillfy-clock');
    if (!c) { c = document.createElement('div'); c.id = 'chillfy-clock'; document.body.appendChild(c); }
    var d = new Date(), h = d.getHours(), m = ('0' + d.getMinutes()).slice(-2), md = mood(h);
    var hr12 = ((h + 11) % 12) + 1;
    c.textContent = hr12 + ':' + m + (h < 12 ? ' am' : ' pm') + '  ·  ' + md + ' lofi';
    var key = md.replace(' ', '-');
    if (root.dataset.chillHour !== key) { root.dataset.chillHour = key; }
  }

  function playing(){
    var b = document.querySelector('[data-testid="control-button-playpause"]');
    var label = b ? (b.getAttribute('aria-label') || '') : '';
    var on = /pause|pausar|ihinto|anhalten/i.test(label);
    root.classList.toggle('chill-playing', on);
    if (adMuted) { return; }
    if (on) {
      var t = document.querySelector('[data-testid^="now-playing-widget"] [data-testid="context-item-link"], [data-testid="context-item-info-title"]');
      var title = t ? (t.textContent || '').trim() : '';
      var want = title ? (title + ' · ' + brandName) : brandName;
      if (document.title !== want) { document.title = want; }
    } else if (document.title !== brandName) {
      document.title = brandName;
    }
  }

  function tick(){ guardPlayer(); playing(); clock(); }

  function start(){
    tick();
    setInterval(tick, 1000);
    setTimeout(function(){
      /* the greeting belongs to the Lofi look only */
      if (root.getAttribute('data-cf-theme') !== 'lofi') { return; }
      toast(brandName + ' · ' + mood(new Date().getHours()) + ' vibes  (ctrl+alt+L)');
    }, 2500);
  }
  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', start, { once: true });
  } else { start(); }
})();
/* ================= DOWNLOADS =================
 * Spotify already ships the whole download UI: the action-bar Download button with its
 * progress ring, "Remove download" + confirmation, and Your Library's Downloaded filter.
 * Free accounts just never get to use it. We reach xpui's service registry through React
 * and make those native pieces work against the local ChillFy server (yt-dlp):
 *   - OfflineAPI reports playlists, albums and Liked Songs as downloadable
 *   - its add/removeDownload for those go to the server instead of the core
 *   - server progress comes back as the native availability/progress events
 *   - LibraryAPI.getContents offers the Downloaded filter and fills it with what we have
 */
function __cfDownloads() {
  if (window.__CHILLFY_DOWNLOADS__) { return; }
  window.__CHILLFY_DOWNLOADS__ = true;

  var API = 'http://127.0.0.1:9798/api';
  var CAN_DOWNLOAD = 3;                      /* OfflineAPI capability enum: YES */

  /* Spotify's "downloaded" icon is an arrow in a filled circle: show a check in that circle */
  var DOWNLOADED_24 = 'M1 12C1 5.925 5.925 1 12 1s11 4.925 11 11-4.925 11-11 11S1 18.075 1 12m12-4.95';
  var DOWNLOADED_16 = 'M0 8a8 8 0 1 1 16 0A8 8 0 0 1 0 8m8-4.75';
  var CHECK_24 = 'M1 12C1 5.925 5.925 1 12 1s11 4.925 11 11-4.925 11-11 11S1 18.075 1 12m16.398-2.38a1 1 0 0 0-1.414-1.413l-6.011 6.01-1.894-1.893a1 1 0 0 0-1.414 1.414l3.308 3.308z';
  var CHECK_16 = 'M0 8a8 8 0 1 1 16 0A8 8 0 0 1 0 8m11.748-1.97a.75.75 0 0 0-1.06-1.06l-4.47 4.47-1.405-1.406a.75.75 0 1 0-1.061 1.06l2.466 2.467 5.53-5.53z';
  var style = document.createElement('style');
  style.textContent =
    'path[d^="' + DOWNLOADED_24 + '"]{d:path("' + CHECK_24 + '")}' +
    'path[d^="' + DOWNLOADED_16 + '"]{d:path("' + CHECK_16 + '")}';
  document.head.appendChild(style);

  var S = null;                  /* xpui services, once found */
  var nativeContents = null;     /* LibraryAPI.getContents before we wrapped it */
  var canDownload = null;        /* OfflineAPI capability check, ours for playlists/albums */
  var DL = '100', PLAYLISTS = '2', ALBUMS = '0';
  var dlLabel = 'Downloaded', filterNames = {};
  var likedUri = '';
  var avail = new Map();         /* uri -> 'yes' | 'downloading' | 'waiting'; beats the core's 'no' */
  var progress = new Map();      /* uri -> native context-progress object */
  var collections = {};          /* uri -> server summary {uri,type,name,total,done,failed,status} */
  var trackUris = new Set();
  var starting = {};
  var librarySig = '';

  function notify(message) {
    var el = document.getElementById('chillfy-toast');
    if (!el) { el = document.createElement('div'); el.id = 'chillfy-toast'; document.body.appendChild(el); }
    el.textContent = message;
    el.classList.add('show');
    clearTimeout(notify.timer);
    notify.timer = setTimeout(function(){ el.classList.remove('show'); }, 2600);
  }
  async function api(path, options) {
    var r;
    try { r = await fetch(API + path, options || {}); }
    catch (e) { throw new Error('the ChillFy download server is not running'); }
    var data = await r.json().catch(function(){ return {}; });
    if (!r.ok) { throw new Error(data.error || ('server error ' + r.status)); }
    return data;
  }

  /* the React root's props carry xpui's platform; its registry resolves every service by name */
  function findPlatform() {
    var main = document.getElementById('main');
    var key = main && Object.keys(main).find(function(k){ return k.indexOf('__reactContainer$') === 0; });
    if (!key) { return null; }
    var root = main[key];
    if (root && root.stateNode && root.stateNode.current) { root = root.stateNode.current; }
    var stack = [root], seen = 0;
    while (stack.length && seen++ < 80000) {
      var f = stack.pop();
      if (!f) { continue; }
      var p = f.memoizedProps;
      if (p && p.platform && typeof p.platform.getRegistry === 'function') { return p.platform; }
      if (f.sibling) { stack.push(f.sibling); }
      if (f.child) { stack.push(f.child); }
    }
    return null;
  }
  function resolveServices(platform) {
    var reg = platform.getRegistry(), byName = {};
    reg._map.forEach(function(v, sym){ byName[sym.description] = sym; });
    function get(name){ try { return byName[name] ? reg.resolve(byName[name]) : null; } catch (e) { return null; } }
    return {
      offline: get('OfflineAPI'), library: get('LibraryAPI'), playlist: get('PlaylistAPI'),
      graphql: get('GraphQLLoader'), liked: get('LibraryLikedSongsUri')
    };
  }

  function isLiked(uri) { return !!uri && (uri === likedUri || /:collection(:tracks)?$/.test(uri)); }
  function ours(uri) { return typeof uri === 'string' && (/^spotify:(playlist|album):/.test(uri) || isLiked(uri)); }
  function libraryUri(uri) { return isLiked(uri) && likedUri ? likedUri : uri; }

  function install(platform) {
    var s = resolveServices(platform);
    var O = s.offline, L = s.library;
    if (!O || !L || !s.playlist || !O._cache || typeof O.getEvents !== 'function'
        || typeof O._canDownload !== 'function' || typeof L.getContents !== 'function') { return false; }
    S = s;
    likedUri = typeof s.liked === 'string' ? s.liked : '';
    try {
      DL = L.getContentsPrimaryFilterId('downloaded') || DL;
      PLAYLISTS = L.getContentsPrimaryFilterId('playlist') || PLAYLISTS;
      ALBUMS = L.getContentsPrimaryFilterId('album') || ALBUMS;
    } catch (e) {}
    var events = O.getEvents();

    /* capability: the native button offers Download instead of the Premium upsell */
    var nativeCan = O._canDownload;
    canDownload = function(uri){ return ours(uri) ? CAN_DOWNLOAD : nativeCan.apply(this, arguments); };
    O._canDownload = canDownload;

    /* the core keeps reporting "not downloaded" for what we downloaded: our state wins */
    var nativeEmit = events.emit;
    events.emit = function(type, data){
      var args = [].slice.call(arguments);
      if (data && type === 'update_availability' && avail.has(data.uri)) {
        args[1] = { uri: data.uri, availability: avail.get(data.uri) };
      } else if (data && type === 'update_context_progress' && progress.has(data.uri)) {
        args[1] = { uri: data.uri, progress: progress.get(data.uri) };
      } else if (data && type === 'update_capabilities' && data.capabilites && data.capabilites.canDownload) {
        var can = data.capabilites.canDownload, inside = false;
        args[1] = Object.assign({}, data, { capabilites: Object.assign({}, data.capabilites, {
          canDownload: function(uri){
            if (ours(uri)) { return CAN_DOWNLOAD; }
            if (inside) { return nativeCan.apply(this, arguments); }
            inside = true;
            try { return can.apply(this, arguments); } finally { inside = false; }
          }
        }) });
      }
      return nativeEmit.apply(this, args);
    };
    var cache = O._cache, nativeSet = cache.set;
    cache.set = function(uri, value){ return nativeSet.call(this, uri, avail.has(uri) ? avail.get(uri) : value); };

    var nativeAdd = O.addDownload, nativeRemove = O.removeDownload;
    O.addDownload = function(uri){ return ours(uri) ? startDownload(uri) : nativeAdd.apply(this, arguments); };
    O.removeDownload = function(uri){ return ours(uri) ? removeDownload(uri) : nativeRemove.apply(this, arguments); };

    nativeContents = L.getContents;
    L.getContents = function(opts){ return libraryContents(opts || {}); };
    return true;
  }

  function setAvail(uri, value) {
    if (value === 'no') { avail.delete(uri); } else { avail.set(uri, value); }
    var O = S.offline;
    if (O._cache.get(uri) === value) { return; }
    O._cache.set(uri, value);
    O.getEvents().emit('update_availability', { uri: uri, availability: value });
  }
  function setProgress(uri, p) {
    if (!p) { progress.delete(uri); return; }
    progress.set(uri, p);
    S.offline.getEvents().emit('update_context_progress', { uri: uri, progress: p });
  }
  function setBoth(uri, value) {
    setAvail(uri, value);
    if (libraryUri(uri) !== uri) { setAvail(libraryUri(uri), value); }
  }

  function applyCollection(c) {
    if (starting[c.uri]) { return; }
    var before = collections[c.uri];
    collections[c.uri] = c;
    if (c.status === 'downloading') {
      setBoth(c.uri, 'downloading');
      setProgress(c.uri, {
        syncing: true,
        percentage: c.total ? Math.floor(c.done * 100 / c.total) : 0,
        totalItems: c.total,
        currentItem: Math.min(c.done + 1, c.total)
      });
      return;
    }
    setProgress(c.uri, null);
    setBoth(c.uri, c.status === 'downloaded' ? 'yes' : 'no');
    if (before && before.status === 'downloading') {
      notify(c.status === 'downloaded'
        ? 'Downloaded · ' + c.name + (c.failed ? '  (' + c.failed + ' not found)' : '')
        : "Couldn't download " + c.name);
    }
  }

  function inLibrary() {
    var out = new Set();
    Object.keys(collections).forEach(function(uri){
      var st = collections[uri].status;
      if (st === 'downloaded' || st === 'downloading') { out.add(libraryUri(uri)); }
    });
    return out;
  }
  var refreshTimer = 0;
  function refreshLibrary() {
    clearTimeout(refreshTimer);
    refreshTimer = setTimeout(function(){ try { S.library.getEvents().emit('update', {}); } catch (e) {} }, 250);
  }

  async function sync() {
    var data;
    try { data = await api('/collections'); } catch (e) { return false; }
    var seen = {};
    (data.collections || []).forEach(function(c){ seen[c.uri] = 1; applyCollection(c); });
    Object.keys(collections).forEach(function(uri){
      if (seen[uri]) { return; }
      delete collections[uri];
      setProgress(uri, null);
      setBoth(uri, 'no');
    });
    var now = new Set(data.trackUris || []);
    now.forEach(function(uri){ if (!trackUris.has(uri)) { setAvail(uri, 'yes'); } });
    trackUris.forEach(function(uri){ if (!now.has(uri)) { setAvail(uri, 'no'); } });
    trackUris = now;
    var sig = Array.from(inLibrary()).sort().join(',');
    if (sig !== librarySig) { librarySig = sig; refreshLibrary(); }
    return true;
  }
  var pollTimer = 0;
  function poll(ms) { clearTimeout(pollTimer); pollTimer = setTimeout(pollNow, ms); }
  async function pollNow() {
    var ok = await sync();
    var busy = Object.keys(collections).some(function(uri){ return collections[uri].status === 'downloading'; });
    poll(busy ? 1500 : (ok ? 15000 : 30000));
  }

  /* ---- what a playlist / album / Liked Songs contains ---- */
  function imageUrl(images) {
    if (!images || !images.length) { return null; }
    var pick = images.find(function(i){ return i.label === 'xlarge'; })
            || images.find(function(i){ return i.label === 'large'; })
            || images.slice().sort(function(a, b){ return (b.width || 0) - (a.width || 0); })[0];
    var url = (pick && pick.url) || '';
    if (url.indexOf('spotify:image:') === 0) { url = 'https://i.scdn.co/image/' + url.slice(14); }
    return /^https:/.test(url) ? url : null;
  }
  function fromListItem(it) {
    if (!it || it.type !== 'track' || it.isLocal || !it.uri) { return null; }
    var artists = (it.artists || []).map(function(a){ return a.name; }).filter(Boolean);
    var album = it.album || {};
    return {
      uri: it.uri, title: it.name, artists: artists, artist: artists.join(', '),
      album: album.name || '', albumArtist: (album.artist && album.artist.name) || artists[0] || '',
      trackNumber: it.trackNumber || null, discNumber: it.discNumber || null,
      durationMs: (it.duration && it.duration.milliseconds) || 0, artwork: imageUrl(album.images)
    };
  }
  async function pageAll(fetchPage) {
    var out = [], offset = 0;
    for (var guard = 0; guard < 300; guard++) {
      var r = await fetchPage(offset, 100);
      var items = (r && r.items) || [];
      out = out.concat(items);
      offset += items.length;
      if (!items.length || offset >= ((r && r.totalLength) || 0)) { break; }
    }
    return out;
  }
  var albumQuery = null;
  function findAlbumQuery() {
    if (albumQuery) { return albumQuery; }
    var req = null;
    try { (self.rspackChunk = self.rspackChunk || []).push([[Symbol('chillfy-dl')], {}, function(r){ req = r; }]); } catch (e) {}
    if (!req || !req.m) { return null; }
    for (var id in req.m) {
      var src;
      try { src = Function.prototype.toString.call(req.m[id]); } catch (e) { continue; }
      if (src.indexOf('"getAlbum","query"') < 0) { continue; }
      var ex = req(id);
      for (var k in ex) {
        try { if (ex[k] && ex[k].name === 'getAlbum' && ex[k].sha256Hash) { return (albumQuery = ex[k]); } } catch (e) {}
      }
    }
    return null;
  }
  async function readAlbum(uri) {
    var q = findAlbumQuery();
    if (!q || typeof S.graphql !== 'function') { throw new Error('album lookup is not available in this Spotify version'); }
    var name = '', art = null, albumArtist = '', tracks = [], offset = 0, total = 1;
    for (var guard = 0; offset < total && guard < 40; guard++) {
      var r = await S.graphql(q, { uri: uri, locale: '', offset: offset, limit: 50 });
      var a = r && r.data && r.data.albumUnion;
      if (!a || !a.tracksV2) { throw new Error('album not found'); }
      name = a.name || name;
      if (!art && a.coverArt && a.coverArt.sources && a.coverArt.sources.length) {
        art = a.coverArt.sources.slice().sort(function(x, y){ return (y.width || 0) - (x.width || 0); })[0].url;
      }
      if (!albumArtist && a.artists && a.artists.items && a.artists.items[0]) {
        albumArtist = (a.artists.items[0].profile && a.artists.items[0].profile.name) || '';
      }
      total = a.tracksV2.totalCount || 0;
      var page = a.tracksV2.items || [];
      page.forEach(function(row){
        var t = row && row.track;
        if (!t || !t.uri) { return; }
        var artists = ((t.artists && t.artists.items) || []).map(function(x){ return x.profile && x.profile.name; }).filter(Boolean);
        tracks.push({
          uri: t.uri, title: t.name, artists: artists, artist: artists.join(', '),
          album: name, albumArtist: albumArtist || artists[0] || '',
          trackNumber: t.trackNumber || null, discNumber: t.discNumber || null,
          durationMs: (t.duration && t.duration.totalMilliseconds) || 0, artwork: art
        });
      });
      if (!page.length) { break; }
      offset += page.length;
    }
    return { uri: uri, type: 'album', name: name || 'Album', tracks: tracks };
  }
  async function readCollection(uri) {
    if (isLiked(uri)) {
      var liked = await pageAll(function(o, l){ return S.library.getTracks({ offset: o, limit: l }); });
      return { uri: uri, type: 'collection', name: 'Liked Songs', tracks: liked.map(fromListItem).filter(Boolean) };
    }
    if (uri.indexOf('spotify:album:') === 0) { return readAlbum(uri); }
    var meta = await S.playlist.getMetadata(uri).catch(function(){ return null; });
    var items = await pageAll(function(o, l){ return S.playlist.getContents(uri, { offset: o, limit: l }); });
    return { uri: uri, type: 'playlist', name: (meta && meta.name) || 'Playlist', tracks: items.map(fromListItem).filter(Boolean) };
  }

  /* ---- the native button's Download / Remove download ---- */
  async function startDownload(uri) {
    var state = avail.get(uri);
    if (starting[uri] || state === 'yes' || state === 'downloading' || state === 'waiting') { return; }
    starting[uri] = true;
    setBoth(uri, 'waiting');
    setProgress(uri, { syncing: true, percentage: 0, totalItems: 0, currentItem: 0 });
    try {
      var col = await readCollection(uri);
      if (!col.tracks.length) { throw new Error('there are no songs to download here'); }
      var res = await api('/collections', {
        method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(col)
      });
      delete starting[uri];
      if (res.collection) {
        applyCollection(res.collection);
        if (res.collection.status === 'downloaded') { notify('Downloaded · ' + res.collection.name); }
      }
      poll(1000);
    } catch (e) {
      delete starting[uri];
      setProgress(uri, null);
      setBoth(uri, 'no');
      notify("Couldn't download: " + e.message);
    }
  }
  async function removeDownload(uri) {
    try { await api('/collections/' + encodeURIComponent(uri), { method: 'DELETE' }); }
    catch (e) { notify("Couldn't remove the download: " + e.message); return; }
    delete collections[uri];
    setProgress(uri, null);
    setBoth(uri, 'no');
    await sync();
  }

  /* ---- Your Library: the Downloaded filter ---- */
  function remember(list) { (list || []).forEach(function(f){ if (f && f.id && f.name) { filterNames[f.id] = f.name; } }); }
  function native(opts) { return nativeContents.call(S.library, opts); }
  function hasType(filterId) {
    return Object.keys(collections).some(function(uri){
      var c = collections[uri];
      if (c.status !== 'downloaded' && c.status !== 'downloading') { return false; }
      return filterId === ALBUMS ? c.type === 'album' : (filterId === PLAYLISTS && c.type !== 'album');
    });
  }
  async function everything(opts) {
    var base = Object.assign({}, opts, { offset: 0, limit: 50000, expandedFolders: [], folderUri: '' });
    var first = await native(base), items = [], folders = [];
    function take(list){
      (list || []).forEach(function(it){
        if (it && it.type === 'folder') { folders.push(it.uri); } else if (it) { items.push(it); }
      });
    }
    take(first.items);
    for (var guard = 0; folders.length && guard < 100; guard++) {
      try { take((await native(Object.assign({}, base, { folderUri: folders.shift() }))).items); } catch (e) {}
    }
    return { first: first, items: items };
  }
  async function libraryContents(opts) {
    var filters = Array.isArray(opts.filters) ? opts.filters : [];
    var mine = inLibrary();
    if (filters.indexOf(DL) < 0) {
      var res = await native(opts);
      if (!res || !Array.isArray(res.availableFilters)) { return res; }
      remember(res.availableFilters);
      remember(res.selectedFilters);
      var offer = mine.size && !opts.folderUri
        && !res.availableFilters.some(function(f){ return f.id === DL; })
        && (!filters.length || (filters.length === 1 && hasType(filters[0])));
      return offer ? Object.assign({}, res, { availableFilters: res.availableFilters.concat([{ id: DL, name: dlLabel }]) }) : res;
    }
    /* Downloaded is selected: the core shapes the answer (labels, sort orders), we supply the items */
    var shape = await native(opts);
    var label = (shape.selectedFilters || []).find(function(f){ return f.id === DL; });
    if (label && label.name) { dlLabel = label.name; }
    var rest = filters.filter(function(f){ return f !== DL; });
    var all = await everything(Object.assign({}, opts, { filters: rest }));
    var picked = all.items.filter(function(it){ return mine.has(it.uri); });
    var sub = [];
    if (!rest.length
        && picked.some(function(it){ return it.type === 'playlist'; })
        && picked.some(function(it){ return it.type === 'album'; })) {
      sub = [{ id: PLAYLISTS, name: filterNames[PLAYLISTS] || 'Playlists' },
             { id: ALBUMS, name: filterNames[ALBUMS] || 'Albums' }];
    }
    var offset = opts.offset || 0, limit = opts.limit || picked.length;
    return Object.assign({}, shape, {
      items: picked.slice(offset, offset + limit),
      totalLength: picked.length,
      unfilteredTotalLength: Math.max(all.first.unfilteredTotalLength || 0, picked.length),
      hasUnfilteredItems: true,
      availableFilters: sub
    });
  }

  async function afterInstall() {
    try {
      var r = await native({ offset: 0, limit: 1, filters: [DL], textFilter: '', expandedFolders: [], folderUri: '' });
      var label = (r.selectedFilters || []).find(function(f){ return f.id === DL; });
      if (label && label.name) { dlLabel = label.name; }
    } catch (e) {}
    /* buttons already on screen read the capability once: tell them it changed. OfflineAPI also
       stores the event's canDownload as its own _canDownload, so it must not route back through
       getCapabilities() (that one calls _canDownload: endless recursion) */
    try { S.offline.getEvents().emit('update_capabilities', { capabilites: { canDownload: canDownload, canRemoteDownload: true } }); } catch (e) {}
    pollNow();
  }
  (function boot(tries){
    var platform = null;
    try { platform = findPlatform(); } catch (e) {}
    if (platform && install(platform)) { afterInstall(); return; }
    if (tries < 240) { setTimeout(function(){ boot(tries + 1); }, 500); }
    else { console.warn('[ChillFy] downloads: Spotify services not found'); }
  })(0);
}
if (document.body) __cfDownloads(); else document.addEventListener('DOMContentLoaded', __cfDownloads, { once: true });

/* ================= THEMES =================
 * Each look is its own stylesheet (theme/themes/<id>.css), inlined by diskpatch.py as
 * <style data-cf-theme="<id>" media="not all">. This switches exactly one on — at boot,
 * before the first paint, so there's no flash — remembers the pick, and adds the Themes
 * button in the top bar plus the Theme Studio gallery (also Ctrl+Alt+T).
 * Hooks a theme can use:
 *   html[data-cf-theme="<id>"]   the active theme          html.cf-light   light theme
 *   html.chill-playing           music is playing (set by the lofi tick)
 *   html.cf-calm                 "Reduce motion & effects" is on
 *   html.cf-art / html.cf-dyn    album-art backdrop / colors from the art (when the theme opts in)
 *   html.cf-newtrack             for ~1.6s after the song changes
 *   html.cf-liquid               the WebGL liquid backdrop (#cf-liquid) is showing, for themes with
 *                                liquid: true; hide your own backdrop under it
 *   --cf-art, --cf-art-sm        url() of the current cover at 640px / 300px
 *   --cf-dyn(-rgb), --cf-dyn-2(-rgb), --cf-dyn-deep(-rgb), --cf-dyn-ink   colors from the cover
 *   #cf-winctl { --cf-winctl-fg / -hover / -press }   the window buttons (every theme but
 *                                one marked nativeChrome, unless "Themed window buttons" is off)
 */
function __cfThemes() {
  var prev = window.__CHILLFY_THEMES__;
  if (prev && typeof prev.destroy === 'function') { prev.destroy(); }   /* live reload while developing */
  var root = document.documentElement;
  var KEY = 'chillfy.theme', OPT_KEY = 'chillfy.themeOpts', DEFAULT = 'lofi';
  /* the SpotDev runtime paints its accent inline on <html>; the themes own those colors now */
  var INLINE_ACCENT = ['--essential-bright-accent', '--text-bright-accent', '--spice-button', '--decorative-subdued-accent'];

  var THEMES = [
    { id: 'spotify', name: 'Spotify', tagline: 'The original look, untouched',
      tags: ['Classic layout', 'Green accent'], accent: '#1ed760', ink: '#000', nativeChrome: true,
      preview: { v: 'classic', vars: '--p-bg:#000;--p-panel:#121212;--p-panel2:#2a2a2a;--p-accent:#1ed760;--p-accent2:#0f6b30;--p-sub:#b3b3b3' } },
    { id: 'lofi', name: 'Lofi', tagline: 'Dusk sky, soft rain, spinning vinyl',
      tags: ['Time-of-day sky', 'Rain', 'Vinyl cover'], accent: '#B3A6FF', ink: '#120f1e',
      preview: { v: 'classic', fx: 'lofi', vars: '--p-bg:#120f22;--p-panel:rgba(22,18,36,.72);--p-panel2:#2c2744;--p-accent:#B3A6FF;--p-accent2:#FF8A5B;--p-sub:#A39CC8;--p-r:7px;--p-barbg:rgba(26,21,42,.8)' } },
    { id: 'glossy', name: 'Glossy', tagline: 'Liquid glass over your album art',
      tags: ['Floating dock', 'Liquid cover', 'Art colors'], accent: '#8EC5FF', ink: '#06101f', art: true, dyn: true, liquid: true,
      preview: { v: 'dock', fx: 'glossy', vars: '--p-bg:#1a1033;--p-panel:rgba(255,255,255,.14);--p-panel2:rgba(255,255,255,.3);--p-accent:#fff;--p-accent2:#ff7ae5;--p-sub:#fff;--p-r:9px;--p-glow:#fff' } },
    { id: 'apple', name: 'Apple Music', tagline: 'Inspired by Apple Music',
      tags: ['Player up top', 'Frosted sidebar', 'SF-style type'], accent: '#fa2d48', ink: '#fff', art: true,
      preview: { v: 'toolbar', fx: 'apple', vars: '--p-bg:#1c1c1e;--p-panel:#232325;--p-panel2:#3a3a3c;--p-accent:#fa2d48;--p-accent2:#ff6b81;--p-sub:#8e8e93;--p-r:6px;--p-barbg:#2a2a2c' } },
    { id: 'neon', name: 'Neon', tagline: 'Synthwave sunset, everything glows',
      tags: ['Player up top', 'Retro grid', 'Neon glow'], accent: '#ff2bd6', ink: '#14001f',
      preview: { v: 'cockpit', fx: 'neon', vars: '--p-bg:#12001c;--p-panel:rgba(20,2,36,.82);--p-panel2:#3d1460;--p-accent:#ff2bd6;--p-accent2:#00f0ff;--p-sub:#b98bd6;--p-r:4px;--p-glow:#ff2bd6;--p-barbg:rgba(20,2,36,.85)' } },
    { id: 'terminal', name: 'Terminal', tagline: 'Phosphor green, tiled panes, CRT glow',
      tags: ['Tiled panes', 'Scanlines', 'Monospace'], accent: '#4dff88', ink: '#00140a',
      preview: { v: 'tiled', fx: 'terminal', vars: '--p-bg:#020a04;--p-panel:#03120a;--p-panel2:#0d3a1c;--p-accent:#4dff88;--p-accent2:#0d3a1c;--p-sub:#4fbf73;--p-line:rgba(77,255,136,.45);--p-r:0px;--p-barbg:#03120a' } },
    { id: 'vinyl', name: 'Vinyl', tagline: 'Warm hi-fi with a spinning turntable',
      tags: ['Turntable panel', 'Wood & brass', 'Serif type'], accent: '#e8a85a', ink: '#24160a', art: true,
      preview: { v: 'turntable', fx: 'vinyl', vars: '--p-bg:#1b120c;--p-panel:rgba(42,28,18,.9);--p-panel2:#5a3d24;--p-accent:#e8a85a;--p-accent2:#8a4b1f;--p-sub:#c4ae8f;--p-r:6px;--p-barbg:#120c08' } },
    { id: 'paper', name: 'Paper', tagline: 'Light, editorial and calm',
      tags: ['Light mode', 'Centered column', 'Serif headlines'], accent: '#d9480f', ink: '#fff', light: true,
      preview: { v: 'editorial', fx: 'paper', vars: '--p-bg:#f6f3ee;--p-panel:#fffdf8;--p-panel2:#e4ded3;--p-accent:#d9480f;--p-accent2:#1d1b18;--p-sub:#6f6a61;--p-line:#e0d9cc;--p-barbg:#fffdf8' } }
  ];
  var OPTIONS = [
    { key: 'calm', name: 'Reduce motion & effects', desc: 'Stills animations, rain and blur' },
    { key: 'art', name: 'Album-art backdrop', desc: 'Paints the current cover behind the app', need: 'art' },
    { key: 'dyn', name: 'Colors from the album art', desc: 'The accent follows each song\u2019s cover', need: 'dyn' },
    { key: 'liquid', name: 'Liquid motion', desc: 'The cover swirls behind the glass, with a splash on every new song', need: 'liquid', needOpt: 'art' },
    { key: 'winctl', name: 'Themed window buttons', desc: 'Restyles minimize, maximize & close (hides Spotify\u2019s \u2022\u2022\u2022 menu)', unless: 'nativeChrome' }
  ];
  var ICON = {
    palette: '<svg viewBox="0 0 16 16" aria-hidden="true"><path fill-rule="evenodd" d="M8 1.25c-3.73 0-6.75 2.78-6.75 6.35 0 3.7 3.06 7.15 6.5 7.15.93 0 1.5-.62 1.5-1.4 0-.38-.14-.68-.36-.94-.21-.26-.36-.55-.36-.93 0-.8.66-1.37 1.47-1.37h1.6c2.03 0 3.65-1.48 3.65-3.6 0-3.03-3.01-5.26-6.75-5.26ZM4.6 8.4a1.05 1.05 0 1 0 0-2.1 1.05 1.05 0 0 0 0 2.1Zm1.8-2.9a1.05 1.05 0 1 0 0-2.1 1.05 1.05 0 0 0 0 2.1Zm3.2 0a1.05 1.05 0 1 0 0-2.1 1.05 1.05 0 0 0 0 2.1Zm2 2.6a1.05 1.05 0 1 0 0-2.1 1.05 1.05 0 0 0 0 2.1Z"/></svg>',
    x: '<svg viewBox="0 0 16 16" aria-hidden="true"><path d="M2.47 2.47a.75.75 0 0 1 1.06 0L8 6.94l4.47-4.47a.75.75 0 1 1 1.06 1.06L9.06 8l4.47 4.47a.75.75 0 1 1-1.06 1.06L8 9.06l-4.47 4.47a.75.75 0 0 1-1.06-1.06L6.94 8 2.47 3.53a.75.75 0 0 1 0-1.06"/></svg>',
    check: '<svg viewBox="0 0 16 16" aria-hidden="true"><path d="M13.985 2.383 5.127 12.754 1.388 8.375l-.658.77 4.397 5.149 9.618-11.262z"/></svg>'
  };

  var byId = {};
  THEMES.forEach(function(t){ byId[t.id] = t; });
  function load(k, fb){ try { var v = localStorage.getItem(k); return v === null ? fb : JSON.parse(v); } catch (e) { return fb; } }
  function save(k, v){ try { localStorage.setItem(k, JSON.stringify(v)); } catch (e) {} }
  var opts = { calm: false, art: true, dyn: true, liquid: true, winctl: true };
  var savedOpts = load(OPT_KEY, null);
  if (savedOpts && typeof savedOpts === 'object') { for (var k in opts) { if (k in savedOpts) { opts[k] = !!savedOpts[k]; } } }
  var current = byId[load(KEY, DEFAULT)] || byId[DEFAULT];
  var timers = [], observers = [], studio = null, btn = null;
  var artSrc = '', colorJob = 0, newTrackTimer = 0, toastTimer = 0;

  function brand(){ var c = window.__SPOTDEV__ && window.__SPOTDEV__.config; return (c && c.brand) || 'ChillFy'; }
  function esc(s){ return String(s).replace(/[&<>"]/g, function(c){ return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[c]; }); }
  function toast(msg){
    if (!document.body) { return; }
    var t = document.getElementById('chillfy-toast');
    if (!t) { t = document.createElement('div'); t.id = 'chillfy-toast'; document.body.appendChild(t); }
    t.textContent = msg;
    t.classList.add('show');
    clearTimeout(toastTimer);
    toastTimer = setTimeout(function(){ t.classList.remove('show'); }, 1600);
  }

  /* ---- light themes: Spotify hard-codes white/grey text in many components (it assumes a
   * dark UI). For a light theme we mirror every such rule into #cf-recolor with the theme's
   * text tokens instead, and keep that sheet switched off for dark themes. ---- */
  var recolorEl = null, recolorDone = new WeakSet(), recolorSeen = 0;
  var canonStyle = document.createElement('i').style;
  function canonColor(c){ canonStyle.color = ''; canonStyle.color = c; return canonStyle.color || c; }
  /* white / light grey (possibly a var() fallback) -> the theme's token; '' = leave alone */
  function recolorValue(c){
    if (!c) { return ''; }
    var m = /^var\(\s*(--[\w-]+)\s*,\s*([\s\S]+)\)$/.exec(c);
    if (m) { var f = recolorValue(m[2].trim()); return f ? 'var(' + m[1] + ',' + f + ')' : ''; }
    if (c.indexOf('var(') !== -1) { return ''; }
    c = canonColor(c);
    if (c === 'rgb(255, 255, 255)' || c === 'white') { return 'var(--text-base)'; }
    var g = /^rgb\((\d+), (\d+), (\d+)\)$/.exec(c);
    if (g && g[1] === g[2] && g[2] === g[3] && +g[1] >= 140) { return 'var(--text-subdued)'; }
    var a = /^rgba\(255, 255, 255, ([\d.]+)\)$/.exec(c);
    if (a) { return parseFloat(a[1]) >= 0.55 ? 'var(--text-subdued)' : 'var(--essential-subdued)'; }
    return '';
  }
  /* mirror the rules in place (same selectors, same @media/@layer/@container wrappers) so the
   * cascade still lets more specific rules (active/hover states) win over the mirrored ones */
  function recolorRules(rules, out){
    for (var i = 0; i < rules.length; i++) {
      var r = rules[i];
      if (r.selectorText !== undefined && r.style) {
        var v = recolorValue(r.style.color);
        if (v && r.style.getPropertyPriority('color')) { v += ' !important'; }
        var nested = [];
        if (r.cssRules && r.cssRules.length) { recolorRules(r.cssRules, nested); }
        if (v || nested.length) { out.push(r.selectorText + '{' + (v ? 'color:' + v + ';' : '') + nested.join('') + '}'); }
      } else if (r.cssRules && r.cssRules.length) {
        var sub = []; recolorRules(r.cssRules, sub);
        var css = r.cssText || '', brace = css.indexOf('{');
        if (sub.length && brace > 0) { out.push(css.slice(0, brace) + '{' + sub.join('') + '}'); }
      }
    }
  }
  function recolorScan(){
    if (!current.light) { return; }
    var sheets = document.styleSheets;
    if (sheets.length === recolorSeen && recolorEl) { return; }
    recolorSeen = sheets.length;
    var out = [];
    for (var s = 0; s < sheets.length; s++) {
      var sh = sheets[s], node = sh.ownerNode;
      if (recolorDone.has(sh) || !node || node === recolorEl || (node.hasAttribute && (node.hasAttribute('data-cf-theme') || /^(spotdev|cf-)/.test(node.id || '')))) { continue; }
      var rules = null;
      try { rules = sh.cssRules; } catch (e) { recolorSeen = -1; continue; }   /* not readable yet: retry next tick */
      recolorDone.add(sh);
      recolorRules(rules, out);
    }
    if (!out.length) { return; }
    if (!recolorEl) {
      recolorEl = document.createElement('style');
      recolorEl.id = 'cf-recolor';
    }
    recolorEl.appendChild(document.createTextNode(out.join('\n') + '\n'));
    /* stay after every sheet we mirrored (lazy chunks append to <head>), so equal-specificity
     * originals lose to their mirrors without needing !important */
    document.head.appendChild(recolorEl);
  }
  function onSheetLoad(e){
    if (current.light && e.target && e.target.tagName === 'LINK') { recolorScan(); }
  }
  function recolorSync(){
    if (recolorEl) { recolorEl.media = current.light ? 'all' : 'not all'; }
    if (current.light) { recolorScan(); }
  }

  /* ---- window buttons: Spotify's native minimize/maximize/close sit on a fixed half-black strip
   * that only blends into the stock black top bar. Other themes hide them and show #cf-winctl
   * instead, driving the same native window service the mini player uses (dragging, snapping and
   * double-clicking the title bar are untouched). Hidden native buttons still own a 135 x 64px
   * click zone (Windows hit-tests it as min/max/close), so that zone is shrunk to 1px through
   * the same call xpui uses to size it, and put back on the way out. If xpui's services can't be
   * reached, the native buttons simply stay. ---- */
  var winctl = null, winctlOn = false, winSvc = null, winTries = 0, winTicks = 0, winResizeTimer = 0;
  var WIN_NORMAL = 1, WIN_MAXIMIZED = 2, WIN_MINIMIZED = 3, BAR_H = 64;
  /* what Spotify itself last asked for: its buttons (off in the cinema view) and their zone height */
  var xpuiButtons = true, xpuiHeight = BAR_H, xpuiHeightKnown = false, winSize = '';
  var WIN_ICON = {
    min: '<svg viewBox="0 0 10 10" aria-hidden="true"><path d="M0 5.5h10" stroke="currentColor"/></svg>',
    max: '<svg class="cf-max-ico" viewBox="0 0 10 10" aria-hidden="true"><rect x=".5" y=".5" width="9" height="9" rx="1.5" fill="none" stroke="currentColor"/></svg>',
    restore: '<svg class="cf-restore-ico" viewBox="0 0 10 10" aria-hidden="true"><rect x=".5" y="2.5" width="7" height="7" rx="1.5" fill="none" stroke="currentColor"/><path d="M2.5 2.5v-.5a1.5 1.5 0 0 1 1.5-1.5h4a1.5 1.5 0 0 1 1.5 1.5v4a1.5 1.5 0 0 1-1.5 1.5h-.5" fill="none" stroke="currentColor"/></svg>',
    close: '<svg viewBox="0 0 10 10" aria-hidden="true"><path d="M.5.5l9 9m0-9l-9 9" stroke="currentColor" stroke-linecap="round"/></svg>'
  };
  function quiet(p){ if (p && typeof p.catch === 'function') { p.catch(function(){}); } return p; }
  /* xpui's platform object (its service registry), found once through the React tree under #main */
  var xpuiRef = null;
  function xpuiPlatform(){
    if (xpuiRef) { return xpuiRef; }
    var main = document.getElementById('main');
    var key = main && Object.keys(main).find(function(k){ return k.indexOf('__reactContainer$') === 0; });
    var f = key ? main[key] : null;
    if (f && f.stateNode && f.stateNode.current) { f = f.stateNode.current; }
    var stack = f ? [f] : [], seen = 0;
    while (stack.length && seen++ < 80000) {
      f = stack.pop();
      var p = f && f.memoizedProps;
      if (p && p.platform && typeof p.platform.getRegistry === 'function') { xpuiRef = p.platform; break; }
      if (f && f.sibling) { stack.push(f.sibling); }
      if (f && f.child) { stack.push(f.child); }
    }
    return xpuiRef;
  }
  function xpuiService(name){
    var platform = xpuiPlatform(), out = null;
    if (!platform) { return null; }
    var reg = platform.getRegistry();
    reg._map.forEach(function(v, sym){ if (!out && sym.description === name) { try { out = reg.resolve(sym); } catch (e) {} } });
    return out;
  }
  function winServices(){
    if (winSvc || winTries > 180) { return winSvc; }      /* ~3 min of tries, then leave the native buttons */
    winTries++;
    var platform = xpuiPlatform();
    if (!platform) { return null; }
    var reg = platform.getRegistry(), nat = null, win = null, ctl = null, zoom = null;
    reg._map.forEach(function(v, sym){
      try {
        var d = sym.description;
        if (d === 'NativeAPI') { nat = reg.resolve(sym); }
        else if (d === 'ControlMessageAPI') { ctl = reg.resolve(sym); }
        else if (d === 'ZoomAPI') { zoom = reg.resolve(sym); }
        else if (d === 'FocusMainWindowAPI') { var fm = reg.resolve(sym); win = fm && fm._windowStateClient; }
      } catch (e) {}
    });
    /* both are singletons whose methods live on the class: the prototype holds the originals */
    var setButtons = nat && Object.getPrototypeOf(nat).setWindowButtonsVisibility;
    var setHeight = ctl && Object.getPrototypeOf(ctl).setTitlebarHeight;
    if (typeof setButtons !== 'function' || typeof setHeight !== 'function' || !win ||
        typeof win.setWindowState !== 'function' || typeof win.getWindowState !== 'function' || typeof win.closeWindow !== 'function') {
      return null;
    }
    /* Spotify's own calls go through us from here on: it hides its buttons for the cinema view (whose
     * own controls take that corner) and re-sends the zone height (64px x zoom) on every zoom change */
    var buttonsHook = function(show){
      xpuiButtons = !!show;
      if (winctlOn) { if (winctl) { winctl.hidden = !xpuiButtons; } return Promise.resolve(); }
      return setButtons.call(nat, show);
    };
    var heightHook = function(h){
      xpuiHeight = h; xpuiHeightKnown = true;
      return winctlOn ? Promise.resolve() : setHeight.call(ctl, h);
    };
    nat.setWindowButtonsVisibility = buttonsHook;
    ctl.setTitlebarHeight = heightHook;
    winSvc = { native: nat, ctl: ctl, win: win, setButtons: setButtons, setHeight: setHeight, buttonsHook: buttonsHook, heightHook: heightHook };
    /* the start-up height was sent before we got here: same formula xpui uses */
    if (zoom && typeof zoom.getZoomLevel === 'function') {
      quiet(Promise.resolve().then(function(){ return zoom.getZoomLevel(); }).then(function(l){
        if (!xpuiHeightKnown && typeof l === 'number' && isFinite(l)) { xpuiHeight = BAR_H * Math.pow(1.2, Math.round(l) / 100); }
      }));
    }
    return winSvc;
  }
  function unhookWin(){
    if (!winSvc) { return; }
    if (winSvc.native.setWindowButtonsVisibility === winSvc.buttonsHook) { delete winSvc.native.setWindowButtonsVisibility; }
    if (winSvc.ctl.setTitlebarHeight === winSvc.heightHook) { delete winSvc.ctl.setTitlebarHeight; }
  }
  /* Spotify's own buttons: on = as xpui last wanted them, off = hidden and their click zone gone */
  function nativeChrome(on){
    if (!winSvc) { return; }
    try {
      if (on) {
        quiet(winSvc.setHeight.call(winSvc.ctl, xpuiHeight));
        quiet(winSvc.setButtons.call(winSvc.native, xpuiButtons && !document.fullscreenElement));
      } else {
        quiet(winSvc.setButtons.call(winSvc.native, false));
        quiet(winSvc.setHeight.call(winSvc.ctl, 1));   /* 1, not 0: proto3 leaves 0 off the wire */
      }
    } catch (e) {}
  }
  function refreshMax(){
    if (!winctl || !winSvc) { return; }
    quiet(winSvc.win.getWindowState({}).then(function(r){
      var max = !!(r && r.state === WIN_MAXIMIZED), b = winctl.querySelector('.cf-wc-max');
      winctl.setAttribute('data-max', max ? 'true' : 'false');
      if (b) { b.title = max ? 'Restore Down' : 'Maximize'; b.setAttribute('aria-label', b.title); }
    }));
  }
  function buildWinctl(){
    var el = document.createElement('div');
    el.id = 'cf-winctl';
    el.setAttribute('role', 'group');
    el.setAttribute('aria-label', 'Window');
    el.innerHTML =
      '<button type="button" class="cf-wc-min" title="Minimize" aria-label="Minimize">' + WIN_ICON.min + '</button>' +
      '<button type="button" class="cf-wc-max" title="Maximize" aria-label="Maximize">' + WIN_ICON.max + WIN_ICON.restore + '</button>' +
      '<button type="button" class="cf-wc-close" title="Close" aria-label="Close">' + WIN_ICON.close + '</button>';
    el.addEventListener('click', function(e){
      var b = e.target.closest ? e.target.closest('button') : null;
      if (!b || !winSvc) { return; }
      var w = winSvc.win;
      if (b.classList.contains('cf-wc-min')) {
        quiet(w.setWindowState({ state: WIN_MINIMIZED }));
      } else if (b.classList.contains('cf-wc-max')) {
        quiet(w.getWindowState({}).then(function(r){
          return w.setWindowState({ state: r && r.state === WIN_MAXIMIZED ? WIN_NORMAL : WIN_MAXIMIZED });
        }).then(refreshMax));
      } else if (b.classList.contains('cf-wc-close')) {
        quiet(w.closeWindow({}));
      }
    });
    return el;
  }
  /* as tall as the theme's top bar, icons centred on its content (Apple's bar is padded on top only) */
  function sizeWinctl(){
    var nav = document.getElementById('global-nav-bar'), h = 0, shift = 0;
    if (nav) {
      var cs = getComputedStyle(nav);
      h = Math.round(nav.getBoundingClientRect().bottom);
      shift = Math.round((parseFloat(cs.paddingTop) || 0) - (parseFloat(cs.paddingBottom) || 0));
    }
    var size = (h >= 28 && h <= 96 ? h : 48) + 'px|' + Math.max(0, Math.min(24, shift)) + 'px';
    if (size === winSize) { return; }
    winSize = size;
    winctl.style.setProperty('--cf-winctl-h', size.split('|')[0]);
    winctl.style.setProperty('--cf-winctl-shift', size.split('|')[1]);
  }
  function syncWinctl(){
    var want = !current.nativeChrome && opts.winctl !== false;
    if (want && (!document.body || !winServices())) { return; }   /* not ready yet: the tick retries */
    if (want) {
      if (!winctl) { winctl = buildWinctl(); }
      if (!winctl.isConnected) { document.body.appendChild(winctl); }
      if (!winctlOn) { winctlOn = true; nativeChrome(false); refreshMax(); onWinFocus(); }
      winctl.hidden = !xpuiButtons;
      sizeWinctl();
    } else if (winctlOn) {
      winctlOn = false;
      nativeChrome(true);
      if (winctl) { winctl.remove(); }
    }
  }
  function onWinResize(){
    clearTimeout(winResizeTimer);
    /* maximize/restore changes the icon; a DPI or display change may reset the native side */
    winResizeTimer = setTimeout(function(){ if (winctlOn) { nativeChrome(false); sizeWinctl(); refreshMax(); } }, 150);
  }
  function onWinFocus(){ if (winctl) { winctl.classList.toggle('cf-wc-inactive', !document.hasFocus()); } }

  /* ---- liquid backdrop (themes with liquid: true, i.e. Glossy): the current cover, swirled like ink
   * in water. WebGL at about a third of the window's size (it is all soft color, so scaling it up loses
   * nothing), 24fps while music plays (30 during a splash), a slow 12fps drift when paused, nothing
   * while hidden; it costs less than the blurred CSS backdrop it replaces. A new song
   * sends a ripple out from the player's cover and floods the new cover's colors through the liquid;
   * songs that share a cover just ripple. "Reduce motion & effects" holds a still frame that
   * cross-fades. Without WebGL the theme's CSS backdrop stays. Only the background moves. ---- */
  var LIQ_VERT = 'attribute vec2 aPos; varying vec2 vUv; void main(){ vUv = aPos * 0.5 + 0.5; gl_Position = vec4(aPos, 0.0, 1.0); }';
  var LIQ_FRAG = [
    'precision highp float;',
    'varying vec2 vUv;',
    'uniform sampler2D uA; uniform sampler2D uB;',
    'uniform vec2 uAspect; uniform vec2 uOrigin;',
    'uniform float uTime; uniform float uFront; uniform float uFade; uniform float uSince; uniform float uAmp;',
    'float hash(vec2 p){ p = fract(p * vec2(234.34, 435.345)); p += dot(p, p + 34.23); return fract(p.x * p.y); }',
    'float noise(vec2 p){ vec2 i = floor(p), f = fract(p), u = f * f * (3.0 - 2.0 * f);',
    '  return mix(mix(hash(i), hash(i + vec2(1.0, 0.0)), u.x), mix(hash(i + vec2(0.0, 1.0)), hash(i + vec2(1.0, 1.0)), u.x), u.y); }',
    'float fbm(vec2 p){ float v = 0.0, a = 0.5; mat2 m = mat2(1.6, 1.2, -1.2, 1.6);',
    '  for (int i = 0; i < 4; i++) { v += a * noise(p); p = m * p; a *= 0.5; } return v; }',
    'vec2 rot(vec2 p, float a){ float c = cos(a), s = sin(a); return mat2(c, s, -s, c) * p; }',
    'vec3 cover(sampler2D t, vec2 st){ st = 1.0 - abs(1.0 - mod(st, 2.0)); return texture2D(t, vec2(st.x, 1.0 - st.y), 1.5).rgb; }',
    'void main(){',
    '  vec2 p = (vUv - 0.5) * uAspect, o = (uOrigin - 0.5) * uAspect, dv = p - o;',
    '  float t = uTime, d = length(dv);',
    /* the splash: a ripple train racing out from the cover, and a stir around it */
    '  vec2 nd = dv / max(d, 1e-4);',
    '  float w = d - uSince * 0.7;',
    '  float env = uAmp * exp(-w * w * 40.0), wave = sin(w * 42.0) * env;',
    '  float crest = pow(max(sin(w * 42.0 + 0.6), 0.0), 4.0) * env;',
    '  vec2 ps = o + rot(dv, uAmp * 2.4 * exp(-d * 1.2)) + nd * wave * 0.05;',
    '  ps = rot(ps, 0.2 * sin(t * 0.045) * (1.0 - smoothstep(0.0, 1.4, length(ps))));',
    /* domain-warped flow: the lookup into the cover wanders like ink */
    '  vec2 q = vec2(fbm(ps * 1.3 + vec2(0.0, t * 0.055)), fbm(ps * 1.3 + vec2(5.2, 1.3) - t * 0.045));',
    '  vec2 r = vec2(fbm(ps * 1.3 + 3.4 * q + vec2(1.7, 9.2) + t * 0.032), fbm(ps * 1.3 + 3.4 * q + vec2(8.3, 2.8) - t * 0.038));',
    '  vec2 st = vUv + (r - 0.5) * 1.05 + (q - 0.5) * 0.25 + nd * wave * 0.025 / uAspect;',
    /* the new cover floods out from the splash with a curling edge */
    '  float edge = d + (fbm(p * 2.6 - t * 0.12) - 0.5) * 0.5;',
    '  float m = max(uFade, 1.0 - smoothstep(uFront - 0.22, uFront + 0.22, edge));',
    '  vec3 col = mix(cover(uA, st), cover(uB, st), m);',
    /* layered-ink depth, richer color, highlights held down so white text stays readable */
    '  col *= 0.58 + 0.62 * fbm(ps * 1.3 + 4.0 * r - t * 0.02);',
    '  float l = dot(col, vec3(0.2126, 0.7152, 0.0722));',
    '  col = max(mix(vec3(l), col, 1.5), 0.0);',
    '  col = col / (1.0 + 0.55 * col);',
    '  l = dot(col, vec3(0.2126, 0.7152, 0.0722));',
    '  col *= mix(1.0, min(1.0, 0.5 / max(l, 1e-3)), 0.85);',
    /* light and shade across the ripples, glossy sheen where the flow folds over itself, a soft vignette */
    '  col *= 1.0 + wave * 0.45;',
    '  col += pow(clamp(1.0 - abs(q.x - r.y) * 4.0, 0.0, 1.0), 8.0) * 0.07 + crest * 0.2;',
    '  col *= mix(0.5, 1.0, smoothstep(1.35, 0.2, length(p * vec2(0.8, 1.0)))) * mix(0.72, 1.0, smoothstep(0.0, 0.5, vUv.y));',
    '  gl_FragColor = vec4(clamp(col, 0.0, 1.0), 1.0);',
    '}'
  ].join('\n');
  var liq = null, liqPlayer = null;
  var reduceMq = window.matchMedia ? window.matchMedia('(prefers-reduced-motion: reduce)') : null;
  function liquidStill(){ return !!(opts.calm || (reduceMq && reduceMq.matches)); }
  function liquidWanted(){ return !!(current.liquid && opts.liquid && opts.art); }
  function liquidSync(){
    if (!document.body) { return; }
    var want = liquidWanted();
    if (want && !liq) { liquidStart(); }
    else if (!want && liq) { liquidStop(!!current.liquid); }   /* same theme, option off: fade out */
    if (liq && liq.gl && !liqPlayer) { liquidPlayer(); }
  }
  function liqShader(gl, type, src){
    var s = gl.createShader(type);
    gl.shaderSource(s, src);
    gl.compileShader(s);
    if (gl.getShaderParameter(s, gl.COMPILE_STATUS)) { return s; }
    console.warn('[chillfy] liquid shader:', gl.getShaderInfoLog(s));
    return null;
  }
  function liqTexture(gl, px){
    var t = gl.createTexture();
    gl.bindTexture(gl.TEXTURE_2D, t);
    gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, 2, 2, 0, gl.RGBA, gl.UNSIGNED_BYTE, px);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.LINEAR_MIPMAP_LINEAR);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, gl.LINEAR);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE);
    gl.generateMipmap(gl.TEXTURE_2D);
    return t;
  }
  function liquidStart(){
    var c = document.createElement('canvas'), gl = null;
    var L = liq = { el: c, gl: null };          /* stays a dud (CSS backdrop) if WebGL is missing */
    c.id = 'cf-liquid';
    c.setAttribute('aria-hidden', 'true');
    try {
      /* failIfMajorPerformanceCaveat: no software-rendered GL eating the CPU */
      gl = c.getContext('webgl', { alpha: false, antialias: false, depth: false, stencil: false,
        preserveDrawingBuffer: false, powerPreference: 'low-power', failIfMajorPerformanceCaveat: true });
    } catch (e) {}
    if (!gl) { return; }
    var hp = gl.getShaderPrecisionFormat(gl.FRAGMENT_SHADER, gl.HIGH_FLOAT);
    var vs = liqShader(gl, gl.VERTEX_SHADER, LIQ_VERT);
    var fs = liqShader(gl, gl.FRAGMENT_SHADER, hp && hp.precision > 0 ? LIQ_FRAG : LIQ_FRAG.replace('highp', 'mediump'));
    if (!vs || !fs) { return; }
    var prog = gl.createProgram();
    gl.attachShader(prog, vs);
    gl.attachShader(prog, fs);
    gl.linkProgram(prog);
    if (!gl.getProgramParameter(prog, gl.LINK_STATUS)) { return; }
    gl.useProgram(prog);
    gl.bindBuffer(gl.ARRAY_BUFFER, gl.createBuffer());
    gl.bufferData(gl.ARRAY_BUFFER, new Float32Array([-1, -1, 3, -1, -1, 3]), gl.STATIC_DRAW);   /* one big triangle */
    var pos = gl.getAttribLocation(prog, 'aPos');
    gl.enableVertexAttribArray(pos);
    gl.vertexAttribPointer(pos, 2, gl.FLOAT, false, 0, 0);
    var u = {};
    ['uA', 'uB', 'uAspect', 'uOrigin', 'uTime', 'uFront', 'uFade', 'uSince', 'uAmp'].forEach(function(n){ u[n] = gl.getUniformLocation(prog, n); });
    gl.uniform1i(u.uA, 0);
    gl.uniform1i(u.uB, 1);
    /* until the first cover arrives: Glossy's own blue, pink and ink */
    var px = new Uint8Array([142, 197, 255, 255, 255, 122, 229, 255, 30, 34, 80, 255, 12, 14, 30, 255]);
    L.gl = gl; L.u = u; L.tex = [liqTexture(gl, px), liqTexture(gl, px)]; L.cur = 0;
    L.flow = Math.random() * 60; L.speed = 0; L.prev = 0; L.drawn = 0; L.raf = 0; L.dirty = true;
    L.splashAt = 0; L.flooding = false; L.floodStill = false; L.front = -10; L.fade = 0; L.next = null; L.hurry = false; L.timer = 0;
    L.ox = 0.5; L.oy = 0.1; L.job = 0;
    L.coverUrl = ''; L.trackKey = ''; L.hasCover = false; L.shown = false; L.lost = false;
    c.addEventListener('webglcontextlost', function(e){ e.preventDefault(); L.lost = true; });
    c.addEventListener('webglcontextrestored', function(){ if (liq === L) { liquidStop(false); liquidSync(); } });
    document.body.insertBefore(c, document.body.firstChild);
    liquidResize();
    liquidKick();
    setTimeout(function(){ liquidShow(L); }, 1500);   /* no cover yet: show the placeholder colors */
  }
  function liquidShow(L){
    if (liq === L && L.gl && !L.shown) { L.shown = true; root.classList.add('cf-liquid'); }
  }
  function liquidStop(fade){
    var L = liq;
    liq = null;
    root.classList.remove('cf-liquid');
    if (liqPlayer) { try { liqPlayer.events.removeListener('update', liqPlayer.fn); } catch (e) {} liqPlayer = null; }
    if (!L) { return; }
    if (L.raf) { cancelAnimationFrame(L.raf); L.raf = 0; }
    if (L.timer) { clearTimeout(L.timer); L.timer = 0; }
    if (L.next && L.next.close) { L.next.close(); }
    L.next = null;
    var end = function(){
      if (L.gl) { var lose = L.gl.getExtension('WEBGL_lose_context'); if (lose) { lose.loseContext(); } L.gl = null; }
      L.el.remove();
    };
    if (fade && L.gl && L.shown) { setTimeout(end, 1300); } else { end(); }   /* let the CSS fade-out finish */
  }
  function liquidResize(){
    var L = liq;
    if (!L || !L.gl) { return; }
    var k = Math.min(0.42, 680 / Math.max(1, innerWidth));
    var w = Math.max(32, Math.round(innerWidth * k)), h = Math.max(32, Math.round(innerHeight * k));
    if (L.el.width !== w || L.el.height !== h) { L.el.width = w; L.el.height = h; L.dirty = true; liquidKick(); }
  }
  function liquidKick(){
    var L = liq;
    if (!L || !L.gl || L.lost || L.raf || document.hidden) { return; }
    if (L.timer) { clearTimeout(L.timer); L.timer = 0; }
    L.raf = requestAnimationFrame(liquidFrame);
  }
  function liquidFrame(now){
    var L = liq;
    if (!L || !L.gl) { return; }
    L.raf = 0;
    if (L.lost || document.hidden) { L.prev = 0; return; }   /* visibilitychange kicks it again */
    var dt = L.prev ? Math.min(0.1, (now - L.prev) / 1000) : 0;
    L.prev = now;
    var still = liquidStill(), on = root.classList.contains('chill-playing');
    var target = still ? 0 : (on ? 1 : 0.16);
    L.speed += (target - L.speed) * Math.min(1, dt * 1.2);
    if (Math.abs(L.speed - target) < 0.002) { L.speed = target; }
    var since = L.splashAt ? (now - L.splashAt) / 1000 : 99;
    var amp = still || since >= 3.2 ? 0 : Math.pow(1 - since / 3.2, 1.6);
    L.flow += dt * (L.speed + 2.4 * amp);                 /* the splash stirs the whole pool */
    if (L.flooding) {
      var rate = L.hurry ? 5 : 1;                         /* another cover is waiting: finish this one fast */
      if (L.floodStill) { L.fade = Math.min(1, L.fade + dt * rate / 0.9); } else { L.front += dt * 0.8 * rate; }
      if ((L.floodStill ? L.fade >= 1 : L.front > 2.3) || L.floodStill !== still) {   /* done, or Reduce motion flipped: land it */
        L.cur = 1 - L.cur; L.flooding = false; L.dirty = true;
        if (L.next) { var next = L.next; L.next = null; liquidUpload(L, next); }
      }
    }
    var busy = amp > 0 || L.flooding;
    if (L.speed > 0 || busy || L.dirty) {
      var fps = busy ? 30 : (on && !still ? 24 : 12);
      if (L.dirty || now - L.drawn >= 1000 / fps - 3) {
        var gl = L.gl, u = L.u;
        gl.viewport(0, 0, L.el.width, L.el.height);
        gl.activeTexture(gl.TEXTURE0); gl.bindTexture(gl.TEXTURE_2D, L.tex[L.cur]);
        gl.activeTexture(gl.TEXTURE1); gl.bindTexture(gl.TEXTURE_2D, L.tex[1 - L.cur]);
        gl.uniform2f(u.uAspect, L.el.width / L.el.height, 1);
        gl.uniform2f(u.uOrigin, L.ox, L.oy);
        gl.uniform1f(u.uTime, L.flow);
        gl.uniform1f(u.uFront, L.flooding && !L.floodStill ? L.front : -10);
        gl.uniform1f(u.uFade, L.flooding && L.floodStill ? L.fade : 0);
        gl.uniform1f(u.uSince, since);
        gl.uniform1f(u.uAmp, amp);
        gl.drawArrays(gl.TRIANGLES, 0, 3);
        L.drawn = now;
        L.dirty = false;
      }
      /* sleep until the next frame is due rather than waking on every vsync */
      var wait = L.drawn + 1000 / fps - performance.now() - 6;
      if (L.raf || L.timer) { /* a new cover already asked for the next frame */ }
      else if (wait > 4) { L.timer = setTimeout(function(){ L.timer = 0; liquidKick(); }, wait); }
      else { L.raf = requestAnimationFrame(liquidFrame); }
    } else {
      L.prev = 0;                                          /* a still frame: sleep until kicked */
    }
  }
  /* a cover into the idle texture, then the flood carries it across (before anything is showing it
   * just goes straight in) */
  function liquidUpload(L, bmp){
    var gl = L.gl, flood = L.hasCover || L.shown;
    gl.bindTexture(gl.TEXTURE_2D, L.tex[flood ? 1 - L.cur : L.cur]);
    gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, gl.RGBA, gl.UNSIGNED_BYTE, bmp);
    gl.generateMipmap(gl.TEXTURE_2D);
    if (bmp.close) { bmp.close(); }
    L.hasCover = true;
    if (flood) { L.flooding = true; L.floodStill = liquidStill(); L.front = -0.15; L.fade = 0; L.hurry = false; }
    L.dirty = true;
    liquidShow(L);
    liquidKick();
  }
  function liquidCover(url){
    var L = liq;
    if (!L || !L.gl || !url || url === L.coverUrl) { return; }
    L.coverUrl = url;
    var job = ++L.job;
    fetch(url, { mode: 'cors', credentials: 'omit' })
      .then(function(r){ if (!r.ok) { throw new Error('HTTP ' + r.status); } return r.blob(); })
      .then(function(b){ return createImageBitmap(b, { resizeWidth: 64, resizeHeight: 64, resizeQuality: 'medium' }); })
      .then(function(bmp){
        if (liq !== L || job !== L.job || !L.gl || L.lost) { if (bmp.close) { bmp.close(); } return; }
        if (L.flooding) {                                 /* skipping fast: hurry the running flood, this one goes next */
          if (L.next && L.next.close) { L.next.close(); }
          L.next = bmp; L.hurry = true;
          liquidKick();
          return;
        }
        liquidUpload(L, bmp);
      })
      .catch(function(){ if (liq === L && job === L.job) { L.coverUrl = ''; } });   /* retry next time */
  }
  function liquidTrack(key, url){
    var L = liq;
    if (!L || !L.gl) { return; }
    if (key && key !== L.trackKey) {
      var first = !L.trackKey;
      L.trackKey = key;
      if (!first) { liquidSplash(); }
    }
    liquidCover(url);
  }
  function liquidSplash(){
    var L = liq, img = document.querySelector('[data-testid^="now-playing-widget"] [data-testid="cover-art-image"]');
    var r = img && img.getBoundingClientRect();
    if (r && r.width) { L.ox = (r.left + r.width / 2) / innerWidth; L.oy = 1 - (r.top + r.height / 2) / innerHeight; }
    else { L.ox = 0.5; L.oy = 0.08; }
    if (!liquidStill()) { L.splashAt = performance.now(); }
    liquidKick();
  }
  /* song changes straight from xpui's player (instant); the 1s tick reads the DOM if that's missing */
  function liquidPlayer(){
    var pl = xpuiService('PlayerAPI');
    if (!pl || typeof pl.getEvents !== 'function' || typeof pl.getState !== 'function') { return; }
    var events = pl.getEvents(), fn = function(){ liquidState(pl.getState()); };
    try { events.addListener('update', fn); } catch (e) { return; }
    liqPlayer = { events: events, fn: fn };
    liquidState(pl.getState());
  }
  function liquidState(s){
    var item = s && s.item;
    if (!item) { return; }
    var imgs = item.images || [], img = null;
    for (var i = 0; i < imgs.length; i++) { if (imgs[i] && imgs[i].label === 'small') { img = imgs[i]; } }   /* 64px is plenty */
    img = img || imgs[0];
    var url = img && img.url ? String(img.url).replace(/^spotify:image:/, 'https://i.scdn.co/image/') : '';
    liquidTrack(item.uri || item.name || '', url.indexOf('https://') === 0 ? url : '');
  }
  function liquidDom(){
    var t = document.querySelector('[data-testid^="now-playing-widget"] [data-testid="context-item-link"]');
    liquidTrack(t ? (t.getAttribute('href') || '') + '|' + (t.textContent || '') : '', artSrc ? sized(artSrc, '4851') : '');
  }

  /* ---- switching ---- */
  function stripAccent(){
    for (var i = 0; i < INLINE_ACCENT.length; i++) {
      if (root.style.getPropertyValue(INLINE_ACCENT[i])) { root.style.removeProperty(INLINE_ACCENT[i]); }
    }
  }
  function applyOpts(){
    root.classList.toggle('cf-calm', !!opts.calm);
    root.classList.toggle('cf-art', !!(opts.art && current.art));
    root.classList.toggle('cf-dyn', !!(opts.dyn && current.dyn));
    if (document.body) { syncWinctl(); liquidSync(); }
    if (liq) { liq.dirty = true; liquidKick(); }
  }
  function apply(id){
    var t = byId[id] || byId[DEFAULT];
    var sheets = document.querySelectorAll('style[data-cf-theme]');
    for (var i = 0; i < sheets.length; i++) {
      var want = sheets[i].getAttribute('data-cf-theme') === t.id ? 'all' : 'not all';
      if (sheets[i].media !== want) { sheets[i].media = want; }
    }
    current = t;
    root.setAttribute('data-cf-theme', t.id);
    root.classList.toggle('cf-light', !!t.light);
    applyOpts();
    stripAccent();
    if (document.head) { recolorSync(); }
    syncStudio();
  }
  function switchTo(id, x, y){
    var t = byId[id];
    if (!t || t === current) { return; }
    save(KEY, t.id);
    var go = function(){ apply(t.id); };
    var still = opts.calm || (window.matchMedia && matchMedia('(prefers-reduced-motion: reduce)').matches);
    if (document.startViewTransition && !still) {
      var w = innerWidth, h = innerHeight;
      if (typeof x !== 'number') { x = w / 2; y = h / 2; }
      root.style.setProperty('--cf-vt-x', Math.round(x) + 'px');
      root.style.setProperty('--cf-vt-y', Math.round(y) + 'px');
      root.style.setProperty('--cf-vt-r', Math.ceil(Math.hypot(Math.max(x, w - x), Math.max(y, h - y))) + 'px');
      root.classList.add('cf-vt');
      try {
        document.startViewTransition(go).finished.finally(function(){ root.classList.remove('cf-vt'); });
      } catch (e) { root.classList.remove('cf-vt'); go(); }
    } else { go(); }
    toast('Theme \u00b7 ' + t.name);
  }

  /* ---- Theme Studio ---- */
  function previewHtml(t){
    var p = t.preview;
    return '<span class="cf-prev v-' + p.v + (p.fx ? ' fx-' + p.fx : '') + '" style="' + esc(p.vars) + '">'
      + '<i class="p-fx"></i><i class="p-app">'
      + '<i class="p-nav"><b></b></i>'
      + '<i class="p-side"><b></b><b></b><b></b><b></b></i>'
      + '<i class="p-main"><i class="p-hero"></i><i class="p-tiles"><b></b><b></b><b></b></i><i class="p-lines"><b></b><b></b><b></b></i></i>'
      + '<i class="p-right"><i class="p-disc"></i></i>'
      + '<i class="p-bar"><b class="p-art"></b><b class="p-btn"></b><b class="p-prog"></b></i>'
      + '</i></span>';
  }
  function cardHtml(t){
    return '<button type="button" class="cf-card" data-theme="' + t.id + '" aria-pressed="false" style="--c-accent:' + t.accent + ';--c-ink:' + t.ink + '">'
      + previewHtml(t)
      + '<span class="cf-card-meta"><span class="cf-card-name">' + esc(t.name) + '</span><span class="cf-card-tag">' + esc(t.tagline) + '</span></span>'
      + '<span class="cf-card-tags">' + t.tags.map(function(x){ return '<em>' + esc(x) + '</em>'; }).join('') + '</span>'
      + '<span class="cf-card-check">' + ICON.check + '</span>'
      + '</button>';
  }
  function optionHtml(o){
    return '<label class="cf-opt" data-opt="' + o.key + '"><span class="cf-opt-txt"><span class="cf-opt-name">' + esc(o.name)
      + '</span><span class="cf-opt-desc">' + esc(o.desc) + '</span></span><input type="checkbox"><i class="cf-switch"></i></label>';
  }
  function buildStudio(){
    var el = document.createElement('div');
    el.id = 'cf-studio';
    el.setAttribute('role', 'region');
    el.setAttribute('aria-label', 'Themes');
    el.innerHTML = '<div class="cf-st-head"><div><div class="cf-st-title">Themes</div>'
      + '<div class="cf-st-sub">Layouts, effects and colors for ' + esc(brand()) + '</div></div>'
      + '<button type="button" class="cf-st-x" aria-label="Close">' + ICON.x + '</button></div>'
      + '<div class="cf-st-scroll"><div class="cf-st-grid">' + THEMES.map(cardHtml).join('') + '</div>'
      + '<div class="cf-st-h">Options</div>' + OPTIONS.map(optionHtml).join('') + '</div>'
      + '<div class="cf-st-foot"><kbd>Ctrl</kbd><kbd>Alt</kbd><kbd>T</kbd>&nbsp; opens this from anywhere</div>';
    el.addEventListener('click', function(e){
      var card = e.target.closest('.cf-card');
      if (card) { switchTo(card.getAttribute('data-theme'), e.clientX || undefined, e.clientY || undefined); return; }
      if (e.target.closest('.cf-st-x')) { closeStudio(); }
    });
    el.addEventListener('change', function(e){
      var row = e.target.closest('.cf-opt');
      if (!row) { return; }
      opts[row.getAttribute('data-opt')] = !!e.target.checked;
      save(OPT_KEY, opts);
      applyOpts();
      syncStudio();
    });
    document.body.appendChild(el);
    return el;
  }
  function syncStudio(){
    if (!studio) { return; }
    var cards = studio.querySelectorAll('.cf-card');
    for (var i = 0; i < cards.length; i++) {
      cards[i].setAttribute('aria-pressed', cards[i].getAttribute('data-theme') === current.id ? 'true' : 'false');
    }
    OPTIONS.forEach(function(o){
      var row = studio.querySelector('.cf-opt[data-opt="' + o.key + '"]');
      if (!row) { return; }
      var input = row.querySelector('input'), usable = (!o.need || !!current[o.need]) && !(o.unless && current[o.unless]) && !(o.needOpt && !opts[o.needOpt]);
      row.classList.toggle('off', !usable);
      input.disabled = !usable;
      input.checked = !!opts[o.key];
    });
  }
  function isOpen(){ return !!(studio && studio.classList.contains('open')); }
  function openStudio(){
    if (!document.body) { return; }
    if (!studio) { studio = buildStudio(); }
    syncStudio();
    studio.classList.add('open');
    if (btn) { btn.setAttribute('aria-expanded', 'true'); }
    var on = studio.querySelector('.cf-card[aria-pressed="true"]');
    setTimeout(function(){ try { if (on) { on.focus({ preventScroll: true }); on.scrollIntoView({ block: 'nearest' }); } } catch (e) {} }, 80);
  }
  function closeStudio(){
    if (!studio) { return; }
    studio.classList.remove('open');
    if (btn) { btn.setAttribute('aria-expanded', 'false'); }
  }
  function toggleStudio(){ if (isOpen()) { closeStudio(); } else { openStudio(); } }

  /* the palette button lives beside What's New / Listening activity, wearing their classes */
  function ensureButton(){
    if (btn && btn.isConnected) { return; }
    var ref = document.querySelector('[data-testid="whats-new-feed-button"]') || document.querySelector('[data-testid="friend-activity-button"]');
    if (!ref || !ref.parentElement) { return; }
    btn = document.createElement('button');
    btn.id = 'cf-themes-btn';
    btn.type = 'button';
    btn.className = ref.className;
    btn.setAttribute('aria-label', 'Themes');
    btn.setAttribute('data-tip', 'Themes');
    btn.setAttribute('aria-expanded', isOpen() ? 'true' : 'false');
    btn.innerHTML = ICON.palette;
    btn.addEventListener('click', function(e){ e.preventDefault(); e.stopPropagation(); toggleStudio(); });
    ref.parentElement.insertBefore(btn, ref);
  }

  /* ---- album art: backdrop url + colors pulled from it ---- */
  function sized(src, code){ return src.replace(/(\/image\/ab67616d0000)[0-9a-f]{4}/, '$1' + code); }
  function hsl(r, g, b){
    r /= 255; g /= 255; b /= 255;
    var max = Math.max(r, g, b), min = Math.min(r, g, b), l = (max + min) / 2, h = 0, s = 0, d = max - min;
    if (d) {
      s = l > 0.5 ? d / (2 - max - min) : d / (max + min);
      h = max === r ? (g - b) / d + (g < b ? 6 : 0) : max === g ? (b - r) / d + 2 : (r - g) / d + 4;
      h *= 60;
    }
    return [h, s, l];
  }
  function rgb(h, s, l){
    var a = s * Math.min(l, 1 - l);
    function f(n){ var k = (n + h / 30) % 12; return Math.round(255 * (l - a * Math.max(-1, Math.min(k - 3, 9 - k, 1)))); }
    return [f(0), f(8), f(4)];
  }
  function pick(px){
    var buckets = {}, list = [], n = 0, sr = 0, sg = 0, sb = 0, key, k;
    for (var i = 0; i < px.length; i += 4) {
      if (px[i + 3] < 200) { continue; }
      var r = px[i], g = px[i + 1], b = px[i + 2];
      key = (r >> 5) * 64 + (g >> 5) * 8 + (b >> 5);
      k = buckets[key] || (buckets[key] = { n: 0, r: 0, g: 0, b: 0 });
      k.n++; k.r += r; k.g += g; k.b += b; n++; sr += r; sg += g; sb += b;
    }
    if (!n) { return null; }
    for (key in buckets) {
      k = buckets[key];
      var c = hsl(k.r / k.n, k.g / k.n, k.b / k.n);
      list.push({ c: c, score: k.n * (0.08 + c[1] * c[1]) * (c[2] > 0.12 && c[2] < 0.9 ? 1 : 0.1) });
    }
    list.sort(function(a, b){ return b.score - a.score; });
    var main = list[0].c, second = null;
    for (var j = 1; j < list.length && !second; j++) {
      var dh = Math.abs(list[j].c[0] - main[0]); dh = Math.min(dh, 360 - dh);
      if (dh > 30 && list[j].c[1] > 0.2) { second = list[j].c; }
    }
    return { main: main, second: second || [(main[0] + 40) % 360, main[1], main[2]], avg: hsl(sr / n, sg / n, sb / n) };
  }
  function setDyn(p){
    if (!p) { return; }
    var grey = p.main[1] < 0.14;
    var h = p.main[0], s = grey ? 0 : Math.max(0.5, Math.min(0.95, p.main[1] * 1.15));
    var c1 = rgb(h, s, Math.max(0.58, Math.min(0.72, p.main[2])));
    var c2 = rgb(p.second[0], grey ? 0 : Math.max(0.45, Math.min(0.95, p.second[1] * 1.15)), 0.62);
    var deep = rgb(h, grey ? 0 : Math.min(0.6, s * 0.7), 0.13);
    var lum = (0.2126 * c1[0] + 0.7152 * c1[1] + 0.0722 * c1[2]) / 255;
    var set = function(name, v){ root.style.setProperty(name, v); };
    set('--cf-dyn', 'rgb(' + c1.join(',') + ')'); set('--cf-dyn-rgb', c1.join(','));
    set('--cf-dyn-2', 'rgb(' + c2.join(',') + ')'); set('--cf-dyn-2-rgb', c2.join(','));
    set('--cf-dyn-deep', 'rgb(' + deep.join(',') + ')'); set('--cf-dyn-deep-rgb', deep.join(','));
    set('--cf-dyn-ink', lum > 0.55 ? '#0b0b10' : '#ffffff');
  }
  function extractColors(url){
    var job = ++colorJob;
    fetch(url, { mode: 'cors', credentials: 'omit' })
      .then(function(r){ if (!r.ok) { throw new Error('HTTP ' + r.status); } return r.blob(); })
      .then(function(b){ return createImageBitmap(b, { resizeWidth: 40, resizeHeight: 40, resizeQuality: 'low' }); })
      .then(function(bmp){
        if (job !== colorJob) { return; }
        var c = document.createElement('canvas');
        c.width = c.height = 40;
        var g = c.getContext('2d', { willReadFrequently: true });
        g.drawImage(bmp, 0, 0, 40, 40);
        setDyn(pick(g.getImageData(0, 0, 40, 40).data));
      })
      .catch(function(){});
  }
  function trackArt(){
    var img = document.querySelector('[data-testid^="now-playing-widget"] [data-testid="cover-art-image"]');
    var src = img ? (img.currentSrc || img.src || '') : '';
    if (!src || src === artSrc || src.indexOf('https://') !== 0) { return; }
    artSrc = src;
    root.style.setProperty('--cf-art', 'url("' + sized(src, 'b273') + '")');
    root.style.setProperty('--cf-art-sm', 'url("' + sized(src, '1e02') + '")');
    root.classList.add('cf-newtrack');
    clearTimeout(newTrackTimer);
    newTrackTimer = setTimeout(function(){ root.classList.remove('cf-newtrack'); }, 1600);
    extractColors(sized(src, '1e02'));
  }

  /* ---- wiring ---- */
  function onKey(e){
    if (e.ctrlKey && e.altKey && !e.shiftKey && e.code === 'KeyT') { e.preventDefault(); toggleStudio(); return; }
    if (e.key === 'Escape' && isOpen()) { closeStudio(); }
  }
  function onDown(e){
    if (!isOpen() || studio.contains(e.target) || (btn && btn.contains(e.target))) { return; }
    closeStudio();
  }
  function start(){
    var tick = function(){
      ensureButton(); trackArt();
      if (current.light) { recolorScan(); }
      syncWinctl();
      if (winctlOn && ++winTicks % 10 === 0) { nativeChrome(false); }   /* in case the native side reset itself */
      liquidSync();
      if (liq && liq.gl && !liqPlayer) { liquidDom(); }
    };
    tick();
    timers.push(setInterval(tick, 1000));
    var mo = new MutationObserver(stripAccent);
    mo.observe(root, { attributes: true, attributeFilter: ['style'] });
    observers.push(mo);
    document.addEventListener('keydown', onKey, true);
    document.addEventListener('pointerdown', onDown, true);
    document.addEventListener('load', onSheetLoad, true);
    window.addEventListener('resize', onWinResize);
    window.addEventListener('resize', liquidResize);
    document.addEventListener('visibilitychange', liquidKick);
    window.addEventListener('focus', onWinFocus);
    window.addEventListener('blur', onWinFocus);
  }
  function destroy(){
    timers.forEach(clearInterval);
    observers.forEach(function(o){ o.disconnect(); });
    document.removeEventListener('keydown', onKey, true);
    document.removeEventListener('pointerdown', onDown, true);
    document.removeEventListener('load', onSheetLoad, true);
    window.removeEventListener('resize', onWinResize);
    window.removeEventListener('resize', liquidResize);
    document.removeEventListener('visibilitychange', liquidKick);
    liquidStop(false);
    window.removeEventListener('focus', onWinFocus);
    window.removeEventListener('blur', onWinFocus);
    clearTimeout(winResizeTimer);
    if (winctlOn) { nativeChrome(true); }
    winctlOn = false;
    unhookWin();
    if (winctl) { winctl.remove(); }
    if (studio) { studio.remove(); }
    if (btn) { btn.remove(); }
    if (recolorEl) { recolorEl.remove(); }
  }

  window.__CHILLFY_THEMES__ = {
    list: THEMES,
    get current(){ return current.id; },
    opts: opts,
    apply: function(id){ if (byId[id]) { save(KEY, id); apply(id); } },
    switchTo: switchTo, open: openStudio, close: closeStudio, destroy: destroy
  };
  apply(current.id);
  if (document.body) { start(); } else { document.addEventListener('DOMContentLoaded', start, { once: true }); }
}
/* a theme bug must never take the client down: worst case every theme stays off (stock look) */
try { __cfThemes(); } catch (e) { console.error('[chillfy] themes failed to start', e); }
