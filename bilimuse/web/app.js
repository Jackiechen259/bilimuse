/* BiliMuse 前端逻辑：无框架，纯 DOM。 */
'use strict';

const $ = (id) => document.getElementById(id);

/* ------------------------------------------------------------ 动效基础
   所有 JS 驱动的动效都先过 motionAllowed()：系统的「减少动态效果」优先，
   其次是 Web Animations API 是否可用（桌面壳的 WebView2 / 浏览器都支持）。
   CSS 动效由样式表里的 prefers-reduced-motion 兜底。 */

const MOTION_EASE_OUT = 'cubic-bezier(0.22, 1, 0.36, 1)';
const MOTION_EASE_SPRING = 'cubic-bezier(0.34, 1.46, 0.64, 1)';
const MOTION_EASE_IN = 'cubic-bezier(0.4, 0, 1, 1)';
const MOTION_KEY = 'bilimuse.motion';
const motionQuery = window.matchMedia('(prefers-reduced-motion: reduce)');

/* 设置 → 外观的「始终播放动效」会在 <html> 上写 data-motion="force"，
   覆盖系统的「减少动态效果」；默认仍跟随系统。 */
function forceMotionOn() {
  return document.documentElement.getAttribute('data-motion') === 'force';
}

function applyForceMotion(on, { persist = true } = {}) {
  if (on) document.documentElement.setAttribute('data-motion', 'force');
  else document.documentElement.removeAttribute('data-motion');
  if (!persist) return;
  try {
    if (on) localStorage.setItem(MOTION_KEY, 'force');
    else localStorage.removeItem(MOTION_KEY);
  } catch (_) { /* 受限 webview 忽略 */ }
}

function reducedMotionActive() {
  return !forceMotionOn() && motionQuery.matches;
}

function motionAllowed() {
  return typeof Element.prototype.animate === 'function' && !reducedMotionActive();
}

/** 重启一个一次性的 CSS 动效类；同一元素上的定时器会互相覆盖。 */
function restartClass(el, className, ms) {
  if (!el) return;
  el.classList.remove(className);
  void el.offsetWidth;
  el.classList.add(className);
  el._motionTimers = el._motionTimers || {};
  clearTimeout(el._motionTimers[className]);
  el._motionTimers[className] = setTimeout(() => {
    el.classList.remove(className);
    delete el._motionTimers[className];
  }, ms);
}

/** 换文字时只让新文字浮入一次；内容没变就不动。 */
function swapText(el, text) {
  if (!el) return;
  const next = String(text == null ? '' : text);
  if (el.textContent === next) return;
  el.textContent = next;
  if (motionAllowed()) restartClass(el, 'is-swapping', 460);
}

// B 站收藏夹列表接口的 ps 上限：超过 40 会返回 -400「请求错误」
const FOLDER_PAGE_SIZE = 40;
// B 站图片 CDN 支持 @宽_高_裁剪 后缀；列表 38px 没必要下载整张 16:9 原图。
const COVER_THUMB_SIZE = 96;
// 当前曲目的封面由底部播放器和详情页共用，同尺寸 = 同一个请求、同一时刻出现。
const COVER_CURRENT_SIZE = 560;
// 收藏夹 ≤ 480 首时一次预取全部剩余封面；更大的收藏夹只提前 3 页，随滚动续取
const COVER_PREFETCH_ALL_TRACKS = 480;
const COVER_PREFETCH_AHEAD = 3;
const PREFS_KEY = 'bilimuse.preferences';
const DEFAULT_PREFERENCES = { volume: 0.9, autoplayNext: true };

/* 界面风格：墨（黑白深色）/ 纸（黑白浅色）/ 米（暖色）。
   真源是服务端 settings.json（桌面版端口随机，localStorage 会丢），
   这里同时缓存一份到 localStorage，让 <head> 的内联脚本首帧就能上色。 */
const THEME_KEY = 'bilimuse.theme';
const THEMES = ['ink', 'paper', 'cream'];
const THEME_COLORS = { ink: '#111114', paper: '#ffffff', cream: '#f2ebdf' };
let themePersistTimer = null;

function currentTheme() {
  const value = document.documentElement.getAttribute('data-theme');
  return THEMES.includes(value) ? value : 'ink';
}

function applyTheme(theme, { persist = true } = {}) {
  const next = THEMES.includes(theme) ? theme : 'ink';
  document.documentElement.setAttribute('data-theme', next);
  document.querySelectorAll('[data-theme-choice]').forEach((btn) => {
    btn.setAttribute('aria-pressed', String(btn.dataset.themeChoice === next));
  });
  const meta = document.getElementById('theme-color');
  if (meta) meta.setAttribute('content', THEME_COLORS[next]);
  if (persist) {
    try { localStorage.setItem(THEME_KEY, next); } catch (_) { /* 受限 webview 忽略 */ }
  }
}

/** 主题也要跨端口 / 跨会话保留，写入服务端设置（防抖合并连点）。 */
function persistTheme(theme) {
  if (!THEMES.includes(theme)) return;
  state.settings.theme = theme;
  clearTimeout(themePersistTimer);
  themePersistTimer = setTimeout(() => {
    themePersistTimer = null;
    saveSettings({ theme: state.settings.theme }, { quiet: true });
  }, 220);
}

function initTheme() {
  let theme = 'ink';
  try {
    const saved = localStorage.getItem(THEME_KEY);
    if (THEMES.includes(saved)) theme = saved;
  } catch (_) { /* 用默认主题 */ }
  const preset = document.documentElement.getAttribute('data-theme');
  applyTheme(THEMES.includes(preset) ? preset : theme, { persist: false });
}

/* 主题切换：扁平语言下只做一次短促交叉淡入，不再做圆形揭示。 */
function chooseTheme(theme) {
  if (!THEMES.includes(theme) || theme === currentTheme()) return;
  const fallback = () => {
    applyTheme(theme);
    persistTheme(theme);
  };
  if (!motionAllowed() || typeof document.startViewTransition !== 'function') {
    fallback();
    return;
  }
  try {
    document.startViewTransition(fallback);
  } catch (_) {
    fallback();
  }
}

const SETTINGS_TABS = {
  appearance: {
    title: '外观',
    subtitle: '选择界面风格与动效偏好',
  },
  playback: {
    title: '播放与音质',
    subtitle: '调整音轨选择与播放器的默认行为',
  },
  engine: {
    title: '播放引擎',
    subtitle: 'BTR 多线程、并发与分块策略',
  },
  folders: {
    title: '收藏夹',
    subtitle: '选择在列表里显示哪些收藏夹',
  },
  account: {
    title: '账号',
    subtitle: '管理本机的 B 站登录态',
  },
  about: {
    title: '关于 BiliMuse',
    subtitle: '版本、快捷键与免责声明',
  },
};

let settingsToastTimer = null;
let preferenceSaveTimer = null;
let folderSaveTimer = null;
let settingsReturnFocus = null;

function loadPreferences() {
  try {
    const raw = localStorage.getItem(PREFS_KEY);
    const saved = raw ? JSON.parse(raw) : {};
    const volume = Number(saved.volume);
    return {
      volume: Number.isFinite(volume) ? Math.min(1, Math.max(0, volume)) : DEFAULT_PREFERENCES.volume,
      autoplayNext: typeof saved.autoplayNext === 'boolean'
        ? saved.autoplayNext
        : DEFAULT_PREFERENCES.autoplayNext,
    };
  } catch (_) {
    return { ...DEFAULT_PREFERENCES };
  }
}

function persistPreferences() {
  try {
    localStorage.setItem(PREFS_KEY, JSON.stringify(state.preferences));
  } catch (_) { /* 无痕或受限 webview 下忽略即可 */ }
}

const state = {
  user: null,
  demo: false,
  desktop: false,     // 桌面壳模式：可使用账号密码 / 短信验证码登录
  folders: [],
  folderId: null,
  tracks: [],
  tracksTotal: 0,       // 收藏夹总条目（夹内搜索时接口不返回可信总数）
  tracksHasMore: false, // 是否还有下一页
  tracksPage: 0,        // 已加载到第几页
  tracksLoading: false, // 正在加载下一页
  tracksError: '',
  tracksToken: 0,       // 切换收藏夹 / 搜索词时作废旧的分页请求
  coverPrefetchGen: 0,       // 切换收藏夹 / 搜索词时作废封面预取
  coverPrefetchTimer: null,
  coverPrefetchRunning: false,
  coverPrefetchPending: false,
  coverPrefetchPages: new Set(),
  index: -1,
  current: null,      // 当前 track 元数据（含 stream id）
  nowTrack: null,     // 正在播放曲目的列表元数据：音轨解析完成前详情页也能渲染
  nowSource: '',      // 播放来源描述，例如「收藏夹「演示 · 合成器浪潮」」
  npError: '',        // 详情页音轨解析错误
  detailStats: null,  // 最近一次 /api/stats 快照（BTR 看板）
  detailSpeed: [],    // 详情页实时速度曲线采样
  statsTimer: null,
  pollTimer: null,    // 扫码轮询
  desktopTimer: null, // 桌面登录窗口状态轮询
  desktopLogin: null, // { id, mode }
  desktopMode: 'sms',
  loginMode: 'qr',    // 当前登录弹窗的 tab：qr / password / sms
  settings: {
    btr_enabled: true,
    concurrency: 8,
    chunk_size: 524288,
    prefer_lossless: true,
    volume: 0.9,
    autoplay_next: true,
    hidden_folders: [],
    lyrics_online: true,
    lyrics_bili: true,
    lyrics_netease: true,
    lyrics_qq: true,
  },
  preferences: loadPreferences(),
  version: '',
  playToken: 0,
  // 随机播放：列表按页滚动加载，随机池需要整夹（或全部搜索结果）
  keyword: '',          // 当前列表对应的搜索词，不是输入框的实时值
  shuffle: false,
  shuffleLoading: false,
  shuffleError: '',
  shuffleScope: '整个收藏夹',
  shuffleGen: 0,
  shuffleKey: '',
  shufflePromise: null,
  shuffleAbort: null,
  shuffleCache: new Map(),  // "folderId:keyword" -> { items, total }
  queue: [],            // 当前播放顺序；随机模式下是整个收藏夹的随机排列
  queuePos: -1,
  queueShuffled: false,
  queueKey: '',
  queueSource: null,    // 当前播放队列对应的 { folderId, keyword }
  playSourceKey: '',
  playRequest: 0,
  requestedBvid: '',
  // 歌词：结果按 bvid 缓存；只有歌词视图打开时才请求，token 用来丢弃迟到的回包
  lyrics: null,             // 最近一次 /api/lyrics/{bvid} 结果（附加 bvid 字段）
  lyricsOpen: false,        // 歌词视图是否替代了封面
  lyricsLoading: false,
  lyricsError: '',
  lyricsToken: 0,
  lyricsUserScrolled: false, // 用户手动滚动后暂停自动跟随
  lyricsActive: -1,          // 当前高亮行索引
  lyricsPrefs: { offset: 0, pinSource: null, pinId: null }, // 当前曲目的歌词偏好
};

/* ------------------------------------------------------------------ 工具 */

async function api(path, options = {}) {
  const resp = await fetch(path, {
    headers: { 'Content-Type': 'application/json' },
    ...options,
  });
  if (!resp.ok) {
    let detail = `HTTP ${resp.status}`;
    try {
      const body = await resp.json();
      detail = body.detail || detail;
    } catch (_) { /* ignore */ }
    const err = new Error(detail);
    err.status = resp.status;
    throw err;
  }
  return resp.json();
}

function fmtTime(sec) {
  if (!Number.isFinite(sec) || sec < 0) sec = 0;
  const m = Math.floor(sec / 60);
  const s = Math.floor(sec % 60);
  return `${m}:${String(s).padStart(2, '0')}`;
}

function fmtSize(bytes) {
  if (!bytes) return '—';
  const mb = bytes / 1024 / 1024;
  return mb >= 1 ? `${mb.toFixed(1)} MB` : `${Math.round(bytes / 1024)} KB`;
}

function fmtSpeed(bps) {
  if (!bps) return '0 KB/s';
  const mb = bps / 1024 / 1024;
  return mb >= 1 ? `${mb.toFixed(1)} MB/s` : `${Math.round(bps / 1024)} KB/s`;
}

function debounce(fn, wait) {
  let timer = null;
  return (...args) => {
    clearTimeout(timer);
    timer = setTimeout(() => fn(...args), wait);
  };
}

/* ------------------------------------------------------------------ 封面 */

/* 封面是 B 站 CDN 上的大图（常见 200–500KB），38px 的列表缩略图没必要整张下载。
   这里统一走 @宽_高_裁剪 的 WebP 变体：96px 约 3KB，560px 约 30KB。
   同一 URL + 尺寸共享一个 Promise，因此底部播放器和详情页会在同一帧出现。 */
const coverPromiseCache = new Map();

function coverSizeUrl(url, size) {
  if (!url || /^(data|blob):/i.test(url)) return url;
  let parsed;
  try {
    parsed = new URL(url, window.location.href);
  } catch (_) {
    return url;
  }
  if (!/(^|\.)(hdslb\.com|biliimg\.com)$/i.test(parsed.hostname)) return url;
  const clean = url.split('@')[0];
  const [rawPath, query] = clean.split('?');
  // 收藏夹接口有时返回 http:// 的封面；统一升级到 https，既复用 preconnect 也避免混合内容
  const path = rawPath.startsWith('//')
    ? `https:${rawPath}`
    : rawPath.replace(/^http:\/\//i, 'https://');
  return `${path}@${size}w_${size}h_1c.webp${query ? `?${query}` : ''}`;
}

function preloadCoverImage(url) {
  return new Promise((resolve) => {
    const image = new Image();
    // 页面已经声明 no-referrer；这里再显式指定一次，避免 Image 请求走默认策略
    image.referrerPolicy = 'no-referrer';
    image.onload = () => resolve(url);
    image.onerror = () => resolve('');
    image.src = url;
  });
}

function resolveCover(url, size) {
  if (!url) return Promise.resolve('');
  const key = `${size}|${url}`;
  const cached = coverPromiseCache.get(key);
  if (cached) return cached;

  const sized = coverSizeUrl(url, size);
  const promise = preloadCoverImage(sized)
    .then((ok) => {
      if (ok) return ok;
      if (sized === url) return '';
      return preloadCoverImage(url);   // 个别图片不支持变体时退回原图
    })
    .then((src) => {
      if (!src) coverPromiseCache.delete(key);
      return src;
    });
  coverPromiseCache.set(key, promise);
  if (coverPromiseCache.size > 400) {
    const oldest = coverPromiseCache.keys().next().value;
    if (oldest !== key) coverPromiseCache.delete(oldest);
  }
  return promise;
}

/** 列表 / 队列封面：先显示 ♪ 占位，加载完成后换成背景并移除占位。 */
function applyCoverElement(el, cover, size, placeholder = '♪') {
  if (!el) return;
  const key = `${size}|${cover || ''}`;
  if (cover && el._coverKey === key && el.style.backgroundImage) return;

  el._coverToken = (el._coverToken || 0) + 1;
  const token = el._coverToken;
  el._coverKey = '';
  el.style.backgroundImage = '';
  el.textContent = '';   // 清掉初始的 ♪ / 上一次的占位，只保留下面这一个 span

  let ph = el._coverPh;
  if (!ph || ph.parentNode !== el) {
    ph = document.createElement('span');
    ph.className = 'cover-ph';
    ph.setAttribute('aria-hidden', 'true');
    el.prepend(ph);
    el._coverPh = ph;
  }
  ph.textContent = placeholder;

  if (!cover) return;
  resolveCover(cover, size).then((src) => {
    if (el._coverToken !== token || !src) return;
    el.style.backgroundImage = `url(${src})`;
    el._coverKey = key;
    ph.remove();
  });
}

/* 列表按页加载，但封面可以提前取：小收藏夹一次预取完，大收藏夹提前 3 页。
   这样滚动到下一页时，96px 缩略图已经在浏览器缓存里，不会一行行慢慢出图。 */

function resetCoverPrefetch() {
  state.coverPrefetchGen += 1;
  state.coverPrefetchPages.clear();
  state.coverPrefetchPending = false;
  if (state.coverPrefetchTimer) {
    clearTimeout(state.coverPrefetchTimer);
    state.coverPrefetchTimer = null;
  }
}

function scheduleCoverPrefetch() {
  if (state.folderId === null) return;
  if (state.coverPrefetchRunning) {
    state.coverPrefetchPending = true;
    return;
  }
  const gen = state.coverPrefetchGen;
  if (state.coverPrefetchTimer) clearTimeout(state.coverPrefetchTimer);
  state.coverPrefetchTimer = setTimeout(() => {
    state.coverPrefetchTimer = null;
    prefetchCoverPages(gen);
  }, 700);
}

async function prefetchCoverPages(gen) {
  if (gen !== state.coverPrefetchGen || state.coverPrefetchRunning) return;
  if (state.folderId === null || !state.tracksHasMore || state.tracksLoading) return;
  const fid = state.folderId;
  const keyword = state.keyword || '';
  const loaded = Math.max(1, state.tracksPage);
  const totalPages = state.tracksTotal > 0
    ? Math.ceil(state.tracksTotal / FOLDER_PAGE_SIZE)
    : 0;
  // total 可信且收藏夹不大时全部预取；搜索结果 / 超大收藏夹只提前几页，随滚动续取
  const prefetchAll = totalPages > 0 && state.tracksTotal <= COVER_PREFETCH_ALL_TRACKS;
  const limit = prefetchAll ? totalPages : loaded + COVER_PREFETCH_AHEAD;
  if (limit <= loaded) return;

  const view = viewKey({ folderId: fid, keyword });
  state.coverPrefetchRunning = true;
  try {
    for (let page = loaded + 1; page <= limit; page += 1) {
      if (gen !== state.coverPrefetchGen) return;
      if (state.folderId !== fid || (state.keyword || '') !== keyword) return;
      const key = `${view}:${page}`;
      if (state.coverPrefetchPages.has(key)) continue;
      state.coverPrefetchPages.add(key);

      let data = null;
      try {
        data = await fetchTracksPage(fid, page, keyword);
      } catch (_) {
        state.coverPrefetchPages.delete(key);   // 瞬时报错，下次滚动时再试
        break;
      }
      if (gen !== state.coverPrefetchGen) return;
      if (!data) break;
      const items = data.items || [];
      if (items.length) {
        items.forEach((track) => {
          if (track && track.bvid && track.cover) resolveCover(track.cover, COVER_THUMB_SIZE);
        });
      }
      if (!data.has_more) break;
      // 页与页之间让出一点时间，别和正在播放的音频抢带宽
      await new Promise((resolve) => setTimeout(resolve, 120));
    }
  } finally {
    state.coverPrefetchRunning = false;
    if (state.coverPrefetchPending) {
      state.coverPrefetchPending = false;
      scheduleCoverPrefetch();
    }
  }
}

/* ------------------------------------------------------------------ 随机池 */

function currentView() {
  return { folderId: state.folderId, keyword: state.keyword || '' };
}

function viewKey(source) {
  return `${source.folderId}:${(source.keyword || '').toLowerCase()}`;
}

function shuffleArray(list) {
  const out = list.slice();
  for (let i = out.length - 1; i > 0; i -= 1) {
    const j = Math.floor(Math.random() * (i + 1));
    [out[i], out[j]] = [out[j], out[i]];
  }
  return out;
}

/** 当前曲目放队首，其余随机；没有当前曲目时整队随机。 */
function buildShuffleQueue(items, currentBvid) {
  const rest = items.filter((t) => t.bvid !== currentBvid);
  const shuffled = shuffleArray(rest);
  if (!currentBvid) return shuffled;
  const current = items.find((t) => t.bvid === currentBvid);
  return current ? [current, ...shuffled] : shuffled;
}

function updateShuffleUi() {
  const btn = $('shuffle');
  if (!btn) return;
  btn.classList.toggle('active', state.shuffle);
  btn.setAttribute('aria-pressed', String(state.shuffle));
  const npShuffle = $('np-shuffle');
  if (npShuffle) {
    npShuffle.classList.toggle('active', state.shuffle);
    npShuffle.setAttribute('aria-pressed', String(state.shuffle));
  }
  if (npOpen()) {
    npRenderQueue();
    npRenderPlayState();
  }
  const hint = $('shuffle-hint');
  if (!hint) return;
  if (!state.shuffle) {
    hint.classList.add('hidden');
    hint.classList.remove('error');
    return;
  }
  hint.classList.remove('hidden');
  hint.classList.toggle('error', Boolean(state.shuffleError));
  if (state.shuffleLoading) {
    hint.textContent = `正在加载${state.shuffleScope}，请稍候…`;
  } else if (state.shuffleError) {
    hint.textContent = '加载失败，随机仅限已加载内容';
  } else if (state.queueShuffled && state.queue.length) {
    const scope = state.queueSource && state.queueSource.keyword ? '全部搜索结果' : '整个收藏夹';
    hint.textContent = `随机范围：${scope} · ${state.queue.length} 首`;
  } else {
    hint.textContent = '随机：点任意一首后补全整个收藏夹';
  }
}

async function loadShuffleQueue(source, key) {
  const gen = ++state.shuffleGen;
  if (state.shuffleAbort) state.shuffleAbort.abort();
  const controller = new AbortController();
  state.shuffleAbort = controller;
  state.shuffleLoading = true;
  state.shuffleError = '';
  state.shuffleScope = source.keyword ? '全部搜索结果' : '整个收藏夹';
  updateShuffleUi();

  try {
    const qs = new URLSearchParams();
    if (source.keyword) qs.set('keyword', source.keyword);
    const suffix = qs.toString() ? `?${qs.toString()}` : '';
    const data = await api(`/api/folder/${source.folderId}/all${suffix}`, {
      signal: controller.signal,
    });
    if (gen !== state.shuffleGen) return null;
    const items = (data.items || []).filter((t) => t && t.bvid);
    if (!items.length) throw new Error('收藏夹里没有可播放的内容');
    const entry = { items, total: Number(data.total) || items.length };
    state.shuffleCache.set(key, entry);
    state.shuffleLoading = false;
    state.shuffleError = '';
    updateShuffleUi();
    return entry;
  } catch (err) {
    if (gen !== state.shuffleGen) return null;
    state.shuffleLoading = false;
    if (err.name === 'AbortError') {
      updateShuffleUi();
      return null;
    }
    state.shuffleError = err.message || '加载失败';
    console.warn('[shuffle] 加载整个收藏夹失败', err);
    updateShuffleUi();
    return null;
  } finally {
    if (state.shuffleAbort === controller) state.shuffleAbort = null;
  }
}

/**
 * 确保某个收藏夹视图的整夹列表已加载。
 * 同一视图的并发调用共享同一个 Promise，避免连点「下一首」时反复重拉。
 */
function ensureShuffleQueue(source) {
  const key = viewKey(source);
  const cached = state.shuffleCache.get(key);
  if (cached) {
    if (state.shuffleLoading) {
      state.shuffleGen += 1;
      if (state.shuffleAbort) state.shuffleAbort.abort();
      state.shuffleAbort = null;
      state.shuffleLoading = false;
      state.shuffleKey = '';
      state.shufflePromise = null;
      updateShuffleUi();
    }
    return Promise.resolve(cached);
  }
  if (state.shuffleLoading && state.shuffleKey === key && state.shufflePromise) {
    return state.shufflePromise;
  }

  state.shuffleKey = key;
  const promise = loadShuffleQueue(source, key).finally(() => {
    if (state.shufflePromise === promise) {
      state.shufflePromise = null;
      state.shuffleKey = '';
    }
  });
  state.shufflePromise = promise;
  return promise;
}

function applyShuffleQueue(source, entry, currentBvid) {
  state.queue = buildShuffleQueue(entry.items, currentBvid);
  state.queuePos = currentBvid ? 0 : -1;
  state.queueShuffled = true;
  state.queueKey = viewKey(source);
  state.queueSource = { ...source };
  state.shuffleError = '';
  updateShuffleUi();
}

/** 队列已经属于同一视图时保留现有随机顺序，只移动当前位置。 */
function applyShuffleQueueForTrack(source, entry, track) {
  const key = viewKey(source);
  if (state.queueShuffled && state.queueKey === key) {
    const pos = state.queue.findIndex((t) => t.bvid === track.bvid);
    if (pos >= 0) {
      state.queuePos = pos;
      state.shuffleError = '';
      updateShuffleUi();
      return;
    }
  }
  applyShuffleQueue(source, entry, track.bvid);
}

function startTrack(track, visibleIndex, source) {
  state.index = visibleIndex;
  state.playSourceKey = viewKey(source);
  state.queueSource = { ...source };
  state.nowSource = npSourceLabel(source);
  const requestId = ++state.playRequest;
  playTrackNow(track);

  if (!state.shuffle) {
    state.queueShuffled = false;
    state.queue = state.tracks.slice();
    state.queuePos = visibleIndex;
    state.queueKey = state.playSourceKey;
    updateShuffleUi();
    return;
  }

  // 整夹还没加载好时，先退回当前列表顺序；加载完成后再替换成整夹随机队列。
  state.queueShuffled = false;
  state.queue = state.tracks.slice();
  state.queuePos = visibleIndex;
  state.queueKey = state.playSourceKey;

  const key = state.playSourceKey;
  ensureShuffleQueue(source).then((entry) => {
    if (!entry || !state.shuffle) return;
    if (requestId !== state.playRequest) return;   // 用户已经点了别的歌
    if (state.playSourceKey !== key) return;
    applyShuffleQueueForTrack(source, entry, track);
  });
  updateShuffleUi();
}

async function toggleShuffle() {
  state.shuffle = !state.shuffle;
  state.shuffleError = '';
  if (!state.shuffle) {
    state.shuffleGen += 1;
    if (state.shuffleAbort) state.shuffleAbort.abort();
    state.shuffleAbort = null;
    state.shuffleKey = '';
    state.shufflePromise = null;
    state.shuffleLoading = false;
    state.queueShuffled = false;
    const idx = state.current
      ? state.tracks.findIndex((t) => t.bvid === state.current.bvid)
      : state.index;
    state.index = idx;
    state.queue = state.tracks.slice();
    state.queuePos = idx;
    updateShuffleUi();
    showAppToast('已切换为顺序播放');
    return;
  }

  updateShuffleUi();
  showAppToast('已开启随机播放');
  // 还没开始播放时不急着拉整夹；用户点任意一首后 startTrack 会自动补全。
  if (!state.current) return;

  const source = state.queueSource || currentView();
  if (!source || source.folderId === null) return;
  const requestId = state.playRequest;
  const entry = await ensureShuffleQueue(source);
  if (!entry || !state.shuffle || requestId !== state.playRequest) return;
  applyShuffleQueueForTrack(source, entry, state.current);
}

/* ------------------------------------------------------------------ 账号 */

function renderAccount() {
  const u = state.user || {};
  const loggedIn = Boolean(u.logged_in);
  const name = loggedIn ? (u.uname || `UID ${u.mid}`) : '未登录';
  const hint = loggedIn
    ? (u.vip ? '大会员 · 可听 Hi-Res' : '已登录')
    : (state.demo
      ? '演示模式，无需登录'
      : (state.desktop ? '扫码 / 密码 / 短信登录' : '扫码登录后读取你的收藏夹'));
  $('account-name').textContent = name;
  $('account-hint').textContent = hint;
  $('login-btn').textContent = loggedIn ? '切换' : '登录';

  const avatar = $('avatar');
  if (u.face) {
    avatar.style.backgroundImage = `url(${u.face})`;
    avatar.textContent = '';
  } else {
    avatar.style.backgroundImage = '';
    avatar.textContent = (u.uname || 'B').slice(0, 1);
  }

  // 设置 → 账号
  const settingsName = $('settings-account-name');
  if (!settingsName) return;
  settingsName.textContent = state.demo && !loggedIn ? '演示模式' : name;
  $('settings-account-hint').textContent = state.demo && !loggedIn
    ? '当前使用本地合成音频，可随时登录 B 站账号'
    : hint;
  const settingsAvatar = $('settings-avatar');
  if (u.face) {
    settingsAvatar.style.backgroundImage = `url(${u.face})`;
    settingsAvatar.textContent = '';
  } else {
    settingsAvatar.style.backgroundImage = '';
    settingsAvatar.textContent = state.demo && !loggedIn ? '♪' : (u.uname || 'B').slice(0, 1);
  }
  const badge = $('settings-account-badge');
  badge.textContent = state.demo && !loggedIn ? '演示' : (loggedIn ? (u.vip ? '大会员' : '已登录') : '未登录');
  badge.classList.toggle('online', loggedIn);
  $('settings-account-login').textContent = loggedIn ? '切换账号' : '登录 B 站账号';
  $('settings-account-logout').classList.toggle('hidden', !loggedIn || state.demo);
  $('settings-desktop-login-tag').textContent = state.desktop ? '桌面版可用' : '仅桌面版';
  $('settings-desktop-login-tag').title = state.desktop
    ? '通过独立官方窗口完成登录'
    : '网页版不支持内嵌官方登录窗口，请使用扫码登录';
}

/* ------------------------------------------------------------------ 收藏夹 */

function hiddenFolderIds() {
  const saved = state.settings && Array.isArray(state.settings.hidden_folders)
    ? state.settings.hidden_folders
    : [];
  return new Set(saved.map(Number).filter(Number.isFinite));
}

function visibleFolders() {
  const hidden = hiddenFolderIds();
  return state.folders.filter((folder) => !hidden.has(Number(folder.id)));
}

function updateFolderCount() {
  const el = $('folder-count');
  if (!el) return;
  const all = state.folders.length;
  const visible = visibleFolders().length;
  el.textContent = all ? (visible === all ? String(all) : `${visible}/${all}`) : '';
}

function clearFolderSelection(message) {
  resetCoverPrefetch();
  state.folderId = null;
  state.tracks = [];
  state.index = -1;
  state.keyword = '';
  state.tracksToken += 1;
  state.tracksTotal = 0;
  state.tracksHasMore = false;
  state.tracksPage = 0;
  state.tracksLoading = false;
  state.tracksError = '';
  $('search').value = '';
  syncSearchClearState();
  swapText($('folder-title'), '选择一个收藏夹');
  $('folder-meta').textContent = message;
  renderTracks();
}

function renderFolders() {
  const box = $('folders');
  if (!box) return;
  box.innerHTML = '';
  updateFolderCount();
  const visible = visibleFolders();
  if (!state.folders.length) {
    const empty = document.createElement('div');
    empty.className = 'muted small';
    empty.style.padding = '8px 12px';
    empty.textContent = '没有收藏夹';
    box.appendChild(empty);
    return;
  }

  if (!visible.length) {
    const empty = document.createElement('div');
    empty.className = 'folders-empty';
    const copy = document.createElement('span');
    copy.textContent = '所有收藏夹都已隐藏。';
    const manage = document.createElement('button');
    manage.className = 'ghost';
    manage.textContent = '管理收藏夹';
    manage.addEventListener('click', () => openSettings('folders'));
    empty.append(copy, manage);
    box.appendChild(empty);
    clearFolderSelection('所有收藏夹已隐藏，可在设置中恢复显示');
    return;
  }

  let folderOrder = 0;
  for (const folder of visible) {
    const btn = document.createElement('button');
    btn.className = 'folder';
    btn.dataset.id = String(folder.id);
    const name = document.createElement('span');
    name.className = 'name';
    name.textContent = folder.title;
    const count = document.createElement('span');
    count.className = 'count';
    count.textContent = folder.count ? String(folder.count) : '';
    btn.append(name, count);
    btn.addEventListener('click', () => selectFolder(folder.id, folder.title));
    if (motionAllowed() && folderOrder < 12) {
      btn.classList.add('is-entering');
      btn.style.setProperty('--folder-i', String(folderOrder));
      btn.addEventListener('animationend', (evt) => {
        if (evt.target === btn && evt.animationName === 'folder-enter') {
          btn.classList.remove('is-entering');
        }
      });
    }
    folderOrder += 1;
    box.appendChild(btn);
  }

  const currentVisible = visible.some((folder) => folder.id === state.folderId);
  if (currentVisible) {
    highlightFolder(state.folderId);
  } else {
    const first = visible[0];
    selectFolder(first.id, first.title);
  }
}

async function loadFolders() {
  const box = $('folders');
  try {
    const data = await api('/api/folders');
    state.folders = data.folders || [];
    renderFolders();
    renderFolderSettings();
  } catch (err) {
    state.folders = [];
    box.innerHTML = '';
    const tip = document.createElement('div');
    tip.className = 'muted small';
    tip.style.padding = '8px 12px';
    tip.textContent = err.message;
    box.appendChild(tip);
    $('folder-count').textContent = '';
    renderFolderSettings();
  }
}

function highlightFolder(id) {
  document.querySelectorAll('.folder').forEach((el) => {
    el.classList.toggle('active', el.dataset.id === String(id));
  });
}

async function selectFolder(id, title) {
  state.folderId = id;
  highlightFolder(id);
  $('search').value = '';
  syncSearchClearState();
  await loadTracks(title);
}

async function fetchTracksPage(fid, pn, keyword) {
  const qs = new URLSearchParams({ pn: String(pn), ps: String(FOLDER_PAGE_SIZE) });
  if (keyword) qs.set('keyword', keyword);
  return api(`/api/folder/${fid}?${qs}`);
}

function folderMetaText() {
  const loaded = state.tracks.length;
  if (state.demo) {
    return `演示模式 · ${state.tracksTotal || loaded} 首（本地生成的音频，不需要登录）`;
  }
  if (state.keyword) {
    return state.tracksHasMore
      ? `搜索“${state.keyword}” · 已加载 ${loaded} 条`
      : `搜索“${state.keyword}” · 共 ${loaded} 条结果`;
  }
  return `${state.tracksTotal || loaded} 个视频 · 点击任意一行开始播放`;
}

function updateFolderMeta() {
  $('folder-meta').textContent = folderMetaText();
}

async function loadTracks(title, keyword = '') {
  const token = ++state.tracksToken;
  resetCoverPrefetch();
  const fid = state.folderId;
  state.keyword = keyword;
  state.tracksTotal = 0;
  state.tracksHasMore = false;
  state.tracksPage = 0;
  state.tracksLoading = false;
  state.tracksError = '';
  swapText($('folder-title'), title || '收藏夹');
  $('folder-meta').textContent = '正在加载…';
  try {
    const data = await fetchTracksPage(fid, 1, keyword);
    if (token !== state.tracksToken) return;   // 用户已经切到别的收藏夹 / 搜索词
    state.tracks = (data.items || []).filter((t) => t && t.bvid);
    state.tracksPage = 1;
    state.tracksHasMore = Boolean(data.has_more);
    state.tracksTotal = keyword ? 0 : (Number(data.total) || state.tracks.length);
    state.index = state.current
      ? state.tracks.findIndex((t) => t.bvid === state.current.bvid)
      : -1;
    swapText($('folder-title'), data.title || title || '收藏夹');
    updateFolderMeta();
    renderTracks();
    $('tracks').scrollTop = 0;
    fillTrackViewport();
    if (npOpen()) {
      npRenderQueue();
      npRenderPlayState();
    }
    scheduleCoverPrefetch();
  } catch (err) {
    if (token !== state.tracksToken) return;
    state.tracks = [];
    state.tracksHasMore = false;
    state.index = -1;
    $('folder-meta').textContent = err.message;
    if (err.status === 401) openLogin();
    renderTracks();
  }
}

/** 窗口很高、一页填不满时继续往后加载，直到出现滚动条或没有下一页。 */
function fillTrackViewport() {
  const box = $('tracks');
  if (!box || !state.tracksHasMore || state.tracksLoading) return;
  if (box.scrollHeight <= box.clientHeight + 8) loadMoreTracks();
}

/**
 * 拉下一页并追加到列表末尾。
 * 接口会过滤失效稿件，所以一整页可能一条不剩；连续空页达到上限就停下，
 * 避免 B 站分页异常时死循环。返回实际追加的条数。
 */
async function loadMoreTracks() {
  if (state.folderId === null || !state.tracksHasMore || state.tracksLoading) return 0;
  const token = state.tracksToken;
  const fid = state.folderId;
  const keyword = state.keyword;
  state.tracksLoading = true;
  state.tracksError = '';
  renderTracksFooter();
  let added = 0;
  let emptyPages = 0;
  try {
    while (state.tracksHasMore && emptyPages < 3) {
      const data = await fetchTracksPage(fid, state.tracksPage + 1, keyword);
      if (token !== state.tracksToken) return 0;
      state.tracksPage += 1;
      state.tracksHasMore = Boolean(data.has_more);
      if (!keyword) state.tracksTotal = Number(data.total) || state.tracksTotal;

      const seen = new Set(state.tracks.map((t) => t.bvid));
      const fresh = [];
      for (const item of data.items || []) {
        if (!item || !item.bvid || seen.has(item.bvid)) continue;
        seen.add(item.bvid);
        fresh.push(item);
      }
      if (fresh.length) {
        appendTracks(fresh);
        added += fresh.length;
        updateFolderMeta();
        break;
      }
      emptyPages += 1;
      if (!state.tracksHasMore) break;
    }
    return added;
  } catch (err) {
    if (token !== state.tracksToken) return 0;
    state.tracksError = err.message;
    if (err.status === 401) openLogin();
    return 0;
  } finally {
    if (token === state.tracksToken) {
      state.tracksLoading = false;
      renderTracksFooter();
      if (added > 0) fillTrackViewport();
    }
  }
}

function createTrackRow(track, i, enterIndex = -1) {
  const row = document.createElement('div');
  row.className = 'track';
  row.tabIndex = 0;
  row.setAttribute('role', 'button');
  row.setAttribute('aria-label', `${track.title || '未知曲目'} · ${track.upper || 'B 站收藏夹'}`);
  row.dataset.index = String(i);
  row.dataset.bvid = track.bvid;
  const isCurrent = Boolean(state.current && state.current.bvid === track.bvid);
  if (isCurrent) {
    row.classList.add('active');
    row.classList.toggle('is-playing', !$('audio').paused);
  }
  if (enterIndex >= 0 && motionAllowed()) {
    row.classList.add('is-entering');
    row.style.setProperty('--enter-i', String(Math.min(enterIndex, 12)));
    row.addEventListener('animationend', (evt) => {
      if (evt.target === row && evt.animationName === 'track-enter') {
        row.classList.remove('is-entering');
      }
    });
  }

  const idx = document.createElement('div');
  idx.className = 'idx';
  const idxNum = document.createElement('span');
  idxNum.className = 'idx-num';
  idxNum.textContent = String(i + 1).padStart(2, '0');
  const idxPlay = document.createElement('span');
  idxPlay.className = 'idx-play';
  idxPlay.setAttribute('aria-hidden', 'true');
  idxPlay.innerHTML =
    '<svg class="t-play" viewBox="0 0 24 24"><path d="M8 5.3v13.4a1 1 0 0 0 1.53.85l10.4-6.7a1 1 0 0 0 0-1.7L9.53 4.45A1 1 0 0 0 8 5.3Z" /></svg>' +
    '<svg class="t-pause" viewBox="0 0 24 24"><rect x="7" y="4.8" width="3.6" height="14.4" rx="1.2" /><rect x="13.4" y="4.8" width="3.6" height="14.4" rx="1.2" /></svg>';
  const idxEq = document.createElement('span');
  idxEq.className = 'idx-eq';
  idxEq.setAttribute('aria-hidden', 'true');
  idxEq.innerHTML = '<i></i><i></i><i></i>';
  idx.append(idxNum, idxPlay, idxEq);

  const cell = document.createElement('div');
  cell.className = 'title-cell';
  const cover = document.createElement('div');
  cover.className = 'cover';
  applyCoverElement(cover, track.cover, COVER_THUMB_SIZE);
  const text = document.createElement('div');
  text.className = 'title-text';
  const line = document.createElement('div');
  line.textContent = track.title;
  const sub = document.createElement('div');
  sub.className = 'sub';
  sub.textContent = track.upper || 'B 站收藏夹';
  text.append(line, sub);
  cell.append(cover, text);

  const dur = document.createElement('div');
  dur.className = 'dur';
  dur.textContent = fmtTime(track.duration);

  const activate = () => {
    if (state.current && state.current.bvid === track.bvid && !state.npError) {
      togglePlay();
      return;
    }
    if (state.nowTrack && state.nowTrack.bvid === track.bvid && !state.npError) return;
    playIndex(i);
  };
  row.append(idx, cell, dur);
  row.addEventListener('click', activate);
  row.addEventListener('keydown', (evt) => {
    if (evt.code !== 'Enter' && evt.code !== 'Space') return;
    evt.preventDefault();
    activate();
  });
  return row;
}

function renderTracks() {
  const box = $('tracks');
  box.innerHTML = '';
  $('empty').classList.toggle('hidden', state.tracks.length > 0);
  if (!state.tracks.length) {
    const allHidden = state.folders.length > 0 && visibleFolders().length === 0;
    $('empty-text').textContent = allHidden
      ? '所有收藏夹已隐藏'
      : (state.folderId === null ? '先在左侧选择一个收藏夹' : '这里还没有内容');
    $('empty-manage').classList.toggle('hidden', !allHidden);
    return;
  }
  const frag = document.createDocumentFragment();
  state.tracks.forEach((track, i) => frag.appendChild(createTrackRow(track, i, i)));
  box.appendChild(frag);
  renderTracksFooter();
}

/** 只追加新行，不重建整张列表：否则每次翻页都会跳回顶部。 */
function appendTracks(items) {
  if (!items.length) return;
  const box = $('tracks');
  const footer = $('tracks-footer');
  const start = state.tracks.length;
  const frag = document.createDocumentFragment();
  items.forEach((track, k) => {
    state.tracks.push(track);
    frag.appendChild(createTrackRow(track, start + k, k));
  });
  if (footer && footer.parentNode === box) box.insertBefore(frag, footer);
  else box.appendChild(frag);
  // 第一页全是被过滤的失效稿件时列表可能先显示空状态，补到内容后要收起来
  $('empty').classList.add('hidden');
  if (npOpen()) npRenderQueue();
  scheduleCoverPrefetch();
}

function renderTracksFooter() {
  const box = $('tracks');
  if (!box) return;
  let footer = $('tracks-footer');
  if (!state.tracks.length) {
    if (footer) footer.remove();
    return;
  }
  if (!footer) {
    footer = document.createElement('div');
    footer.id = 'tracks-footer';
    footer.className = 'tracks-footer';
  }
  if (footer.parentNode !== box) box.appendChild(footer);
  footer.innerHTML = '';
  const noun = state.keyword ? '条结果' : '个视频';

  if (state.tracksLoading) {
    const spinner = document.createElement('span');
    spinner.className = 'tracks-spinner';
    const text = document.createElement('span');
    text.textContent = '正在加载更多…';
    footer.append(spinner, text);
    return;
  }
  if (state.tracksError) {
    const text = document.createElement('span');
    text.textContent = `加载更多失败：${state.tracksError}`;
    const retry = document.createElement('button');
    retry.type = 'button';
    retry.className = 'ghost';
    retry.textContent = '重试';
    retry.addEventListener('click', () => loadMoreTracks());
    footer.append(text, retry);
    return;
  }
  if (state.tracksHasMore) {
    const btn = document.createElement('button');
    btn.type = 'button';
    btn.className = 'ghost';
    btn.textContent = state.keyword
      ? `加载更多搜索结果（已加载 ${state.tracks.length} 条）`
      : `加载更多（已加载 ${state.tracks.length} / ${state.tracksTotal || '?'}）`;
    btn.addEventListener('click', () => loadMoreTracks());
    footer.append(btn);
    return;
  }
  if (state.tracks.length > FOLDER_PAGE_SIZE) {
    footer.textContent = `已加载全部 ${state.tracks.length} ${noun}`;
    return;
  }
  footer.remove();
}


/* ------------------------------------------------------------------ 播放 */

function playIndex(i) {
  if (i < 0 || i >= state.tracks.length) return;
  startTrack(state.tracks[i], i, currentView());
}

async function playTrackNow(track) {
  state.requestedBvid = track.bvid;
  const token = ++state.playToken;

  state.nowTrack = track;
  state.npError = '';
  state.detailStats = null;
  state.detailSpeed = new Array(NP_SPEED_POINTS).fill(0);
  npSyncEntry();
  // 歌词懒加载：切歌只在歌词视图打开时重新请求；关着时一行请求都不发
  lyricsOnTrackChange(track);

  swapText($('now-title'), track.title);
  swapText($('now-sub'), track.upper || '');
  $('quality').textContent = '解析中…';
  // 与详情页共用 560px 封面：同一个 Promise，两处同帧出现
  applyCoverElement($('now-cover'), track.cover, COVER_CURRENT_SIZE);
  if (motionAllowed()) restartClass($('now-cover'), 'is-turning', 560);
  // 详情页关着时先把大封面准备好，打开时飞行动画才有落点
  if (!npOpen()) npApplyCover(track.cover || '');
  $('stats').textContent = '正在探测 CDN 节点…';
  let activated = null;
  const playing = !$('audio').paused;
  document.querySelectorAll('.track').forEach((el) => {
    const active = el.dataset.bvid === track.bvid;
    el.classList.toggle('active', active);
    el.classList.toggle('is-playing', active && playing);
    if (active) activated = el;
  });
  if (activated && motionAllowed()) restartClass(activated, 'just-activated', 700);
  if (npOpen()) {
    npRenderInfo();
    npRenderQueue();
    npRenderEngine();
    npRenderTime();
    npRenderPlayState();
  }

  try {
    const info = await api('/api/track', {
      method: 'POST',
      body: JSON.stringify({ bvid: track.bvid, title: track.title }),
    });
    if (token !== state.playToken) return;   // 用户已经点了别的歌
    state.current = { ...track, ...info };
    $('quality').textContent = info.quality || '—';
    $('quality').title = `${info.mode === 'btr' ? `BTR · ${info.nodes} 节点` : '单连接'} · ${fmtSize(info.size)} · ${info.codecs}`;
    const audio = $('audio');
    audio.src = `/api/stream/${info.id}`;
    audio.currentTime = 0;
    await audio.play().catch((err) => {
      $('stats').textContent = '浏览器阻止了自动播放，请再点一次 ▶';
      console.warn(err);
    });
    startStats();
    updateMediaSession();
    if (npOpen()) {
      npRenderInfo();
      npRenderEngine();
    }
  } catch (err) {
    if (token !== state.playToken) return;
    state.npError = err.message || '音轨解析失败';
    $('stats').textContent = err.message;
    $('quality').textContent = '—';
    if (npOpen()) npRenderInfo();
    if (err.status === 401) openLogin();
  }
}

function togglePlay() {
  const audio = $('audio');
  if (!state.current) {
    playIndex(state.index >= 0 ? state.index : 0);
    return;
  }
  if (audio.paused) audio.play().catch(() => {});
  else audio.pause();
}

/** 底部播放条的大播放键：SVG 图标随播放状态切换，同时同步曲目行均衡器。 */
function syncPlayButton() {
  const btn = $('play');
  const playing = !$('audio').paused;
  if (btn) {
    btn.classList.toggle('is-playing', playing);
    btn.setAttribute('aria-label', playing ? '暂停' : '播放');
    btn.title = playing ? '暂停（Space）' : '播放（Space）';
  }
  document.querySelectorAll('.track').forEach((el) => {
    el.classList.toggle('is-playing', playing && el.classList.contains('active'));
  });
}

function playNext(step = 1) {
  if (state.shuffle && state.queueShuffled && state.queue.length) {
    let pos = state.queuePos;
    if (pos < 0) {
      pos = Math.floor(Math.random() * state.queue.length);
    } else {
      pos += step;
      if (pos >= state.queue.length) {
        // 播到队尾后重新洗牌，随机播放不中断
        const last = state.current ? state.current.bvid : '';
        state.queue = shuffleArray(state.queue);
        pos = 0;
        if (state.queue.length > 1 && state.queue[0].bvid === last) pos = 1;
      } else if (pos < 0) {
        pos = state.queue.length - 1;
      }
    }
    state.queuePos = pos;
    const track = state.queue[pos];
    state.index = state.tracks.findIndex((t) => t.bvid === track.bvid);
    playTrackNow(track);
    updateShuffleUi();
    return;
  }

  if (!state.tracks.length) return;
  const next = state.index + step;
  if (next < 0) return playIndex(state.tracks.length - 1);
  if (next >= state.tracks.length) {
    // 顺序播放到已加载的末尾：先补下一页再接着播，不用手动滚动列表
    if (step > 0 && state.tracksHasMore && !state.tracksLoading) {
      const start = state.tracks.length;
      loadMoreTracks().then((added) => {
        if (added > 0 && state.tracks.length > start) playIndex(start);
      });
    }
    return;
  }
  playIndex(next);
}

function startStats() {
  stopStats();
  state.statsTimer = setInterval(refreshStats, 1000);
  refreshStats();
}

function stopStats() {
  if (state.statsTimer) {
    clearInterval(state.statsTimer);
    state.statsTimer = null;
  }
}

async function refreshStats() {
  if (!state.current) return;
  const sid = state.current.id;
  try {
    const s = await api(`/api/stats/${sid}`);
    // 切歌后旧请求可能才返回：只把属于当前音轨的快照交给详情页
    if (!state.current || state.current.id !== sid) return;
    state.detailStats = s;
    npSampleSpeed(s);
    const nodeLine = (s.nodes || []).slice(0, 2)
      .map((n) => n.host.replace('.bilivideo.com', '').replace('.akamaized.net', ''))
      .join(' · ');
    const live = s.recent_speed || 0;
    const ready = (s.progress || 0) >= 0.995;
    if (s.mode === 'btr') {
      const head = ready ? `已缓冲 ${Math.round((s.progress || 0) * 100)}%` : fmtSpeed(live);
      $('stats').innerHTML =
        `<span class="stat-tag">BTR</span> ${s.concurrency} 并发 · ${head} · ` +
        `${s.chunks_done}/${s.chunks_total} 块<br>` +
        `<span class="stat-faint">${nodeLine || '单节点'}</span>`;
      const hint = $('engine-hint');
      if (hint) hint.textContent =
        `${s.nodes.length} 节点 · ${ready ? '已就绪' : fmtSpeed(live)} · 对冲 ${s.hedges} 次`;
    } else {
      $('stats').innerHTML = `<span class="stat-faint">单连接</span> · ${fmtSpeed(live)}`;
      const hint = $('engine-hint');
      if (hint) hint.textContent = 'BTR 已关闭，单连接直通';
    }
    if (npOpen()) npRenderEngine();
  } catch (_) { /* 忽略瞬时错误 */ }
}

function updateMediaSession() {
  if (!('mediaSession' in navigator) || !state.current) return;
  const t = state.current;
  navigator.mediaSession.metadata = new MediaMetadata({
    title: t.title,
    artist: t.upper || 'B站收藏夹',
    album: 'BiliMuse',
    artwork: t.cover ? [{ src: coverSizeUrl(t.cover, 512), sizes: '512x512' }] : [],
  });
  navigator.mediaSession.setActionHandler('previoustrack', () => playNext(-1));
  navigator.mediaSession.setActionHandler('nexttrack', () => playNext(1));
}

/* ------------------------------------------------------------------ 播放详情 */

/* 桌面版沉浸式 Now Playing。页面只是播放状态的另一个视图：
   标题 / 封面 / 进度 / 队列 / BTR 遥测全部从 state 与 /api/stats 派生，
   不新增任何服务端接口，也不会打断底部播放器。 */

const NP_SPEED_POINTS = 48;
const NP_MAX_NODES = 6;
// 队列可能是整个收藏夹（上千首）：只渲染当前附近的一段，避免一次插入上万节点
const NP_QUEUE_WINDOW = 240;
let npReturnFocus = null;
let npToastTimer = null;

const NP_ICON_PLAY =
  '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M8 5.3v13.4a1 1 0 0 0 1.53.85l10.4-6.7a1 1 0 0 0 0-1.7L9.53 4.45A1 1 0 0 0 8 5.3Z"/></svg>';

function npOpen() {
  return !$('now-playing').classList.contains('hidden');
}

function npTrack() {
  return state.nowTrack || state.current;
}

function npPlaying() {
  return Boolean(state.nowTrack) && !$('audio').paused;
}

function npDuration() {
  const audio = $('audio');
  return audio.duration
    || (state.current && state.current.duration)
    || (state.nowTrack && state.nowTrack.duration)
    || 0;
}

function npEl(tag, className = '', text = '') {
  const node = document.createElement(tag);
  if (className) node.className = className;
  if (text) node.textContent = text;
  return node;
}

function npFolderTitle() {
  const source = state.queueSource;
  if (source && source.folderId !== null && source.folderId !== undefined) {
    const folder = state.folders.find((f) => f.id === source.folderId);
    if (folder && folder.title) return folder.title;
  }
  const title = $('folder-title') ? $('folder-title').textContent : '';
  return title && title !== '选择一个收藏夹' ? title : '';
}

function npSourceLabel(source) {
  const keyword = source && source.keyword ? source.keyword : state.keyword;
  if (keyword) return `搜索「${keyword}」`;
  const folder = source && source.folderId !== null && source.folderId !== undefined
    ? state.folders.find((f) => f.id === source.folderId)
    : null;
  const title = folder ? folder.title : npFolderTitle();
  return title ? `收藏夹「${title}」` : '来自收藏夹';
}

function npSpeedParts(bps) {
  const value = Number(bps) || 0;
  if (value >= 1024 * 1024) return { value: (value / 1024 / 1024).toFixed(1), unit: 'MB/s' };
  return { value: String(Math.max(0, Math.round(value / 1024))), unit: 'KB/s' };
}

/** 本次播放期间有实际吞吐的采样均值，用于缓冲完成后的稳定读数。 */
function npAverageSpeed() {
  let sum = 0;
  let count = 0;
  state.detailSpeed.forEach((value) => {
    if (value > 0) {
      sum += value;
      count += 1;
    }
  });
  return count ? sum / count : 0;
}

function npCodecLabel(codecs) {
  const raw = String(codecs || '');
  const codec = raw.toLowerCase();
  if (!codec) return '';
  if (codec.includes('flac')) return 'FLAC';
  if (codec.includes('ec-3') || codec.includes('eac3')) return 'E-AC-3';
  if (codec.includes('ac-3')) return 'AC-3';
  if (codec.includes('opus')) return 'Opus';
  if (codec.includes('mp4a') || codec.includes('aac')) return 'AAC';
  if (codec.includes('mp3')) return 'MP3';
  if (codec.includes('wav')) return 'WAV';
  return raw.toUpperCase();
}

function npQueueView() {
  if (state.shuffle && state.queueShuffled && state.queue.length) {
    return {
      items: state.queue,
      pos: state.queuePos,
      shuffled: true,
      scope: state.queueSource && state.queueSource.keyword ? '全部搜索结果' : '整个收藏夹',
    };
  }
  return { items: state.tracks, pos: state.index, shuffled: false, scope: '' };
}

/* ---------------------------------------------------------------- 渲染 */

let npCoverToken = 0;
let npCoverUrl = '';
let npCoverLoading = null;
let npPendingTrackSwap = false;
let npPendingQueuePulse = false;
let npLastBvid = '';
let npUnderTimer = null;

/** 详情页封面与底部播放器共用 resolveCover(560)：同一请求、同一时刻换图。 */
function npApplyCover(cover) {
  const art = $('np-art-cover');
  const under = $('np-art-cover-under');
  const swap = npPendingTrackSwap;
  npPendingTrackSwap = false;
  const next = cover || '';
  // 同一张封面：已经上屏就什么都不用做；还在加载 / 正在做交叉溶解就让旧图继续垫着，
  // 不要因为一次重复渲染把底下的旧封面擦掉。
  if (next === npCoverUrl) {
    if (art.style.backgroundImage) return;
    if (npCoverLoading === next) return;
  }

  const token = ++npCoverToken;
  npCoverUrl = next;
  npCoverLoading = next;

  // 旧封面先垫到下一层：新图加载期间不会出现一块空白，
  // 等新图就绪后主层淡入，叠在旧封面上完成交叉溶解。
  // 主层还没图（例如快速来回切歌）时沿用下层已有的封面，避免闪一下底色。
  const previous = art.style.backgroundImage || (under ? under.style.backgroundImage : '');
  if (under) {
    under.style.backgroundImage = previous || '';
  }
  art.style.backgroundImage = '';
  art.classList.toggle('is-empty', !previous);

  if (!cover) {
    npCoverLoading = null;
    art.classList.add('is-empty');
    if (under) under.style.backgroundImage = '';
    return;
  }
  resolveCover(cover, COVER_CURRENT_SIZE).then((src) => {
    if (token !== npCoverToken) return;
    npCoverLoading = null;
    if (!src) {
      art.classList.add('is-empty');
      art.style.backgroundImage = '';
      if (under) under.style.backgroundImage = '';
      return;
    }
    art.classList.remove('is-empty');
    art.style.backgroundImage = `url(${src})`;
    if (swap && !npEntering) npAnimateTrackSwap({ cover: true, text: false });
    clearTimeout(npUnderTimer);
    npUnderTimer = setTimeout(() => {
      npUnderTimer = null;
      if (under) under.style.backgroundImage = '';
    }, 900);
  });
}

/** 切歌：封面轻微交叉、文案按行浮入；只做 opacity / 小位移。 */
function npAnimateTrackSwap({ cover = false, text = true } = {}) {
  if (!npOpen() || !motionAllowed()) return;
  const overlay = $('now-playing');
  if (text) {
    const line = overlay.querySelector('.np-trackline');
    if (line) {
      Array.from(line.children).forEach((el, i) => {
        el.style.setProperty('--line-i', String(i));
      });
      restartClass(line, 'is-swapping', 520);
    }
  }
  if (cover) {
    const art = $('np-art-cover');
    if (art && !art.classList.contains('is-empty')) restartClass(art, 'is-swapping', 420);
  }
}

function npRenderInfo() {
  if (!npOpen()) return;
  const track = npTrack();
  if (!track) {
    npLastBvid = '';
    npPendingTrackSwap = false;
    npPendingQueuePulse = false;
    $('np-title').textContent = '未在播放';
    $('np-artist').textContent = '—';
    $('np-intro').textContent = '';
    $('np-chips').replaceChildren();
    return;
  }

  const nextBvid = track.bvid || '';
  const trackChanged = Boolean(npLastBvid && nextBvid && nextBvid !== npLastBvid);
  npLastBvid = nextBvid;
  if (trackChanged) {
    npPendingTrackSwap = true;
    npPendingQueuePulse = true;
  }

  const resolved = state.current && state.current.bvid === track.bvid ? state.current : null;
  $('np-title').textContent = track.title || '未知曲目';
  $('np-artist').textContent = track.upper || 'B 站收藏夹';
  $('np-intro').textContent = track.intro || '';
  $('np-intro').classList.toggle('hidden', !track.intro);
  $('np-header-sub').textContent = npFolderTitle() || 'B 站收藏夹';
  $('np-source').textContent = state.nowSource || npSourceLabel(state.queueSource);
  if (trackChanged && !npEntering) npAnimateTrackSwap({ cover: false });

  const cover = track.cover || '';
  npApplyCover(cover);

  $('np-copy').classList.toggle('hidden', state.demo || !track.bvid);

  const chips = $('np-chips');
  chips.replaceChildren();
  if (state.npError) {
    const retry = npEl('button', 'np-chip is-error', `解析失败 · 点击重试`);
    retry.type = 'button';
    retry.title = state.npError;
    retry.addEventListener('click', () => playTrackNow(track));
    chips.append(retry);
    return;
  }
  if (!resolved) {
    chips.append(npEl('span', 'np-chip is-loading', '正在解析音轨…'));
    return;
  }

  const quality = npEl('span', 'np-chip is-quality', resolved.quality || '音轨');
  chips.append(quality);

  const codec = npCodecLabel(resolved.codecs);
  const kbps = resolved.bandwidth ? `${Math.round(resolved.bandwidth / 1000)} kbps` : '';
  const meta = [codec, kbps].filter(Boolean).join(' · ');
  if (meta) chips.append(npEl('span', 'np-chip', meta));

  const engine = npEl('span', 'np-chip is-engine');
  engine.insertAdjacentHTML(
    'beforeend',
    '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M13 2.5 4.8 13.2h5.7l-1.2 8.3 8.2-10.7h-5.7l1.2-8.3Z"/></svg>'
  );
  engine.append(document.createTextNode(
    resolved.mode === 'btr' ? `BTR · ${resolved.nodes || 0} 节点` : '单连接'
  ));
  chips.append(engine);
}

function npRenderPlayState() {
  const playing = npPlaying();
  const hasTrack = Boolean(state.nowTrack);
  $('np-play').classList.toggle('is-playing', playing);
  $('np-play').setAttribute('aria-label', playing ? '暂停' : '播放');
  $('np-art').classList.toggle('is-playing', playing);
  $('np-state-dot').classList.toggle('is-paused', !playing);
  $('np-state-text').textContent = hasTrack ? (playing ? '正在播放' : '已暂停') : '待机';
  document.querySelectorAll('.np-q-eq').forEach((eq) => {
    eq.classList.toggle('is-paused', !playing);
  });

  const q = npQueueView();
  const indexText = q.items.length && q.pos >= 0
    ? `${String(q.pos + 1).padStart(2, '0')} / ${String(q.shuffled ? q.items.length : (state.tracksTotal || q.items.length)).padStart(2, '0')}`
    : '—';
  $('np-state-index').textContent = indexText;
  npSyncEntry();
}

function npSyncEntry() {
  const hasTrack = Boolean(state.nowTrack);
  $('now').classList.toggle('is-idle', !hasTrack);
  $('now').classList.toggle('is-live', hasTrack && npPlaying());
  const expand = $('open-now-playing');
  if (expand) expand.disabled = !hasTrack;
  const queue = $('queue-btn');
  if (queue) queue.disabled = !hasTrack;
}

function npRenderQueue() {
  if (!npOpen()) return;
  const view = npQueueView();
  const items = view.items;
  const shuffled = view.shuffled;
  const total = shuffled ? items.length : (state.tracksTotal || items.length);

  $('np-queue-count').textContent = String(total || items.length);
  const mode = $('np-queue-mode');
  if (shuffled) mode.textContent = `随机播放 · ${view.scope}`;
  else if (state.shuffle) mode.textContent = state.shuffleLoading ? '随机播放 · 正在整理收藏夹…' : '随机播放 · 准备中…';
  else mode.textContent = '顺序播放';
  mode.classList.toggle('is-shuffle', Boolean(state.shuffle));

  const pos = view.pos >= 0 ? view.pos + 1 : 0;
  let hint = items.length
    ? `${String(pos).padStart(2, '0')} / ${String(total || items.length).padStart(2, '0')}`
    : '';
  if (!shuffled && state.tracksHasMore) hint = `${hint} · 还有更多未加载`;
  $('np-queue-hint').textContent = hint;

  const box = $('np-queue');
  box.replaceChildren();
  if (!items.length) {
    npPendingQueuePulse = false;
    box.append(npEl('div', 'np-queue-empty', '队列还是空的，从左侧选一首开始播放吧。'));
    return;
  }

  const frag = document.createDocumentFragment();
  let start = 0;
  if (items.length > NP_QUEUE_WINDOW) {
    const anchor = view.pos >= 0 ? view.pos : 0;
    start = Math.max(0, Math.min(items.length - NP_QUEUE_WINDOW, anchor - 20));
  }
  const visible = items.slice(start, start + NP_QUEUE_WINDOW);
  if (start > 0) {
    box.append(npEl('div', 'np-queue-note', `前面还有 ${start} 首`));
  }
  visible.forEach((track, i) => frag.append(npQueueRow(track, start + i, start + i === view.pos)));
  box.append(frag);

  const remaining = items.length - start - visible.length;
  if (remaining > 0) {
    box.append(npEl('div', 'np-queue-foot', `后面还有 ${remaining} 首`));
  } else if (!shuffled && state.tracksHasMore) {
    const more = npEl('button', 'np-queue-more', state.tracksLoading ? '正在加载下一页…' : '加载下一页');
    more.type = 'button';
    more.disabled = Boolean(state.tracksLoading);
    more.addEventListener('click', () => loadMoreTracks());
    box.append(more);
  } else {
    box.append(npEl('div', 'np-queue-foot', `队列结束 · 共 ${items.length} 首`));
  }
  npScrollCurrent();
  if (npPendingQueuePulse) {
    const pulse = !npEntering && motionAllowed();
    npPendingQueuePulse = false;
    if (pulse) {
      const current = box.querySelector('.np-q-row.is-current');
      if (current) restartClass(current, 'is-just-current', 640);
    }
  }
}

function npQueueRow(track, index, current) {
  const row = document.createElement('button');
  row.type = 'button';
  row.className = `np-q-row${current ? ' is-current' : ''}`;
  row.title = current ? `${track.title || ''}（正在播放）` : (track.title || '');
  if (current) row.setAttribute('aria-current', 'true');

  const idx = npEl('span', 'np-q-idx');
  if (current) {
    const eq = npEl('span', `np-q-eq${npPlaying() ? '' : ' is-paused'}`);
    eq.append(npEl('i'), npEl('i'), npEl('i'));
    idx.append(eq);
  } else {
    idx.textContent = String(index + 1).padStart(2, '0');
  }

  const cover = npEl('span', 'np-q-cover');
  applyCoverElement(cover, track.cover, COVER_THUMB_SIZE);
  cover.insertAdjacentHTML('beforeend', NP_ICON_PLAY.replace('<svg', '<svg class="np-q-play"'));

  const text = npEl('span', 'np-q-text');
  text.append(npEl('span', 'np-q-title', track.title || '未知曲目'));
  text.append(npEl('span', 'np-q-sub', track.upper || 'B 站收藏夹'));

  const dur = npEl('span', 'np-q-dur', track.duration ? fmtTime(track.duration) : '');
  row.append(idx, cover, text, dur);
  row.addEventListener('click', () => npPlayQueueItem(index));
  return row;
}

function npScrollCurrent() {
  const box = $('np-queue');
  const current = box.querySelector('.np-q-row.is-current');
  if (!current) return;
  const boxRect = box.getBoundingClientRect();
  const rowRect = current.getBoundingClientRect();
  if (rowRect.top < boxRect.top || rowRect.bottom > boxRect.bottom) {
    box.scrollTop += rowRect.top - boxRect.top - (boxRect.height - rowRect.height) / 2;
  }
}

function npPlayQueueItem(index) {
  const view = npQueueView();
  const track = view.items[index];
  if (!track) return;
  if (view.shuffled) {
    state.queuePos = index;
    state.index = state.tracks.findIndex((t) => t.bvid === track.bvid);
    playTrackNow(track);
    updateShuffleUi();
    return;
  }
  playIndex(index);
}

/* ---------------------------------------------------------------- BTR 看板 */

function npSampleSpeed(snapshot) {
  if (!snapshot) return;
  const value = $('audio').paused ? 0 : (Number(snapshot.recent_speed) || 0);
  state.detailSpeed.push(value);
  if (state.detailSpeed.length > NP_SPEED_POINTS) state.detailSpeed.shift();
  if (npOpen()) npDrawSpark();
}

function npDrawSpark() {
  if (!npOpen()) return;
  const line = $('np-spark-line');
  const area = $('np-spark-area');
  if (!line || !area) return;
  const points = state.detailSpeed;
  if (!points.length) {
    line.setAttribute('d', '');
    area.setAttribute('d', '');
    return;
  }
  const width = 240;
  const height = 64;
  const pad = 4;
  const values = points.length === 1 ? [points[0], points[0]] : points;
  const max = Math.max(...values, 1);
  const step = width / (values.length - 1);
  let d = '';
  values.forEach((value, i) => {
    const x = i * step;
    const y = height - pad - (value / max) * (height - pad * 2);
    d += `${i ? ' L' : 'M'}${x.toFixed(1)} ${y.toFixed(1)}`;
  });
  line.setAttribute('d', d);
  area.setAttribute('d', `${d} L${width} ${height} L0 ${height} Z`);
}

function npRenderEngine() {
  if (!npOpen()) return;
  const snapshot = state.detailStats;
  const paused = !npPlaying();
  const mode = snapshot ? snapshot.mode : (state.settings.btr_enabled ? 'btr' : 'single');

  $('np-dock-tag').textContent = mode === 'btr' ? 'BTR' : '单连接';
  $('np-dock-tag').classList.toggle('is-single', mode !== 'btr');
  $('np-tab-live').classList.toggle('is-live', npPlaying() && Boolean(snapshot));

  if (!snapshot) {
    $('np-speed-value').textContent = '—';
    $('np-speed-unit').textContent = '';
    $('np-engine-live').textContent = '正在探测 CDN 节点…';
    $('np-buf-text').textContent = '—';
    $('np-buf-fill').style.width = '0%';
    $('np-stat-conc').textContent = '—';
    $('np-stat-chunk').textContent = '—';
    $('np-stat-hedge').textContent = '—';
    $('np-stat-served').textContent = '—';
    $('np-node-count').textContent = '探测中';
    $('np-node-list').replaceChildren(npEl('div', 'np-node-empty', '正在测速…'));
    $('np-dock-engine').textContent = '正在探测节点…';
    $('np-engine-note').classList.add('hidden');
    npDrawSpark();
    return;
  }

  const total = Number(snapshot.size) || (state.current && state.current.size) || 0;
  // 同一音轨被重新 Range 请求时，服务端统计会累加；展示层按音轨大小封顶
  const done = Math.min(Number(snapshot.bytes_done) || 0, total || Infinity);
  const ratio = total ? Math.min(1, done / total) : (Number(snapshot.progress) || 0);
  const percent = Math.round(ratio * 100);
  const ready = ratio >= 0.995;

  // 缓冲完成后实时速度会回到 0：改用本次播放的平均速度，避免大数字变成死值
  const average = npAverageSpeed();
  const useAverage = average > 0 && (paused || ready);
  const shown = npSpeedParts(useAverage ? average : (paused ? 0 : snapshot.recent_speed));
  $('np-speed-value').textContent = shown.value;
  $('np-speed-unit').textContent = shown.unit;
  $('np-speed-label').textContent = useAverage ? '平均速度' : '实时缓冲';

  const nodes = Array.isArray(snapshot.nodes) ? snapshot.nodes : [];
  const modeText = snapshot.mode === 'btr'
    ? `BTR · ${snapshot.concurrency} 并发 · ${nodes.length} 节点`
    : '单连接直通';
  $('np-engine-live').textContent = paused
    ? `${modeText} · 已暂停`
    : (ready ? `${modeText} · 已就绪` : modeText);

  $('np-buf-text').textContent = total
    ? `${percent}% · ${fmtSize(done)} / ${fmtSize(total)}`
    : `${percent}%`;
  $('np-buf-fill').style.width = `${ratio * 100}%`;
  $('np-seek-engine').style.width = `${ratio * 100}%`;

  $('np-stat-conc').textContent = snapshot.mode === 'btr' ? `${snapshot.concurrency} 路` : '1 路';
  $('np-stat-chunk').textContent = snapshot.mode === 'btr'
    ? `${Math.min(snapshot.chunks_done || 0, snapshot.chunks_total || 0)} / ${snapshot.chunks_total || 0}`
    : '直通';
  $('np-stat-hedge').textContent = `${snapshot.hedges || 0} / ${snapshot.retries || 0}`;
  $('np-stat-served').textContent = fmtSize(snapshot.bytes_served);

  const maxSpeed = nodes.reduce((max, node) => Math.max(max, Number(node.speed) || 0), 1);
  const list = $('np-node-list');
  list.replaceChildren();
  nodes.slice(0, NP_MAX_NODES).forEach((node) => {
    const row = npEl('div', `np-node${node.errors ? ' has-error' : ''}`);
    row.title = `${node.host} · 首字节 ${Math.round((Number(node.ttfb) || 0) * 1000)} ms`
      + (node.errors ? ` · ${node.errors} 次失败` : '');
    row.append(npEl('span', 'np-node-dot'));
    row.append(npEl('span', 'np-node-host', node.host || '未知节点'));
    const bar = npEl('span', 'np-node-bar');
    const fill = npEl('i');
    fill.style.width = `${Math.round(((Number(node.speed) || 0) / maxSpeed) * 100)}%`;
    bar.append(fill);
    row.append(bar);
    row.append(npEl('span', 'np-node-speed', node.speed ? fmtSpeed(node.speed) : '—'));
    list.append(row);
  });
  if (!nodes.length) list.append(npEl('div', 'np-node-empty', '正在测速…'));
  $('np-node-count').textContent = snapshot.mode === 'btr'
    ? `${nodes.length} 个 · 按实测速度`
    : '单连接';

  $('np-dock-engine').textContent = snapshot.mode === 'btr'
    ? (ready ? `已缓冲 ${percent}% · ${snapshot.concurrency} 并发` : `${snapshot.concurrency} 并发 · ${fmtSpeed(paused ? 0 : snapshot.recent_speed)}`)
    : `${paused ? '已暂停' : fmtSpeed(snapshot.recent_speed)} · 单连接`;

  const btrOff = snapshot.mode === 'single' && state.settings.btr_enabled === false;
  $('np-engine-note').classList.toggle('hidden', snapshot.mode !== 'single');
  $('np-engine-note-btn').classList.toggle('hidden', !btrOff);
  $('np-engine-note-text').textContent = btrOff
    ? 'BTR 已关闭，当前为单连接直通。开启后可多 CDN 并发分段拉流。'
    : '这条音轨当前走单连接直通，BTR 多线程未生效。';
  npDrawSpark();
}

/* ---------------------------------------------------------------- 进度 */

function npRenderTime() {
  if (!npOpen()) return;
  const audio = $('audio');
  const duration = npDuration();
  const current = audio.currentTime || 0;
  const ratio = duration ? Math.min(1, current / duration) : 0;
  $('np-seek-fill').style.width = `${ratio * 100}%`;
  $('np-seek-knob').style.left = `${ratio * 100}%`;
  $('np-cur').textContent = fmtTime(current);
  $('np-dur').textContent = fmtTime(duration);
  $('np-seek').setAttribute('aria-valuenow', String(Math.round(ratio * 100)));
}

function npRenderBuffered() {
  if (!npOpen()) return;
  const audio = $('audio');
  const duration = npDuration();
  if (!duration || !audio.buffered.length) return;
  const end = audio.buffered.end(audio.buffered.length - 1);
  $('np-seek-buf').style.width = `${Math.min(100, (end / duration) * 100)}%`;
}

/* ---------------------------------------------------------------- 打开 / 关闭 */

function npFocusables() {
  return Array.from($('now-playing').querySelectorAll('button, input, [tabindex]:not([tabindex="-1"])'))
    .filter((el) => {
      if (el.disabled || el.tabIndex < 0 || el.offsetParent === null) return false;
      return getComputedStyle(el).visibility !== 'hidden';
    });
}

function trapNpFocus(evt) {
  const items = npFocusables();
  if (!items.length) return;
  const first = items[0];
  const last = items[items.length - 1];
  const active = document.activeElement;
  const inside = $('now-playing').contains(active);
  if (evt.shiftKey && (active === first || !inside)) {
    evt.preventDefault();
    last.focus();
  } else if (!evt.shiftKey && (active === last || !inside)) {
    evt.preventDefault();
    first.focus();
  }
}

/* 播放队列：宽屏是右侧栏，窄屏是右侧滑出的抽屉。 */
let npQueueMotionToken = 0;
let npQueueAnim = null;

function npCancelQueueMotion() {
  npQueueMotionToken += 1;
  if (npQueueAnim) {
    try { npQueueAnim.cancel(); } catch (_) { /* ignore */ }
    npQueueAnim = null;
  }
}

function npQueueIsOverlay() {
  return window.matchMedia('(max-width: 1120px)').matches;
}

function npSetQueue(open, { focus = false } = {}) {
  const overlay = $('now-playing');
  const rail = $('np-queue-rail');
  const next = Boolean(open);
  const toggles = document.querySelectorAll('[data-queue-toggle]');
  const token = ++npQueueMotionToken;
  if (npQueueAnim) {
    try { npQueueAnim.cancel(); } catch (_) { /* ignore */ }
    npQueueAnim = null;
  }
  npArtRect = null;

  if (!next) {
    toggles.forEach((btn) => btn.setAttribute('aria-expanded', 'false'));
    const wasOpen = overlay.classList.contains('np-queue-open');
    if (wasOpen && !npQueueIsOverlay() && !npClosing && !npEntering && rail && motionAllowed()) {
      npQueueAnim = rail.animate(
        [
          { opacity: 1, transform: 'none' },
          { opacity: 0, transform: 'translate3d(12px, 0, 0)' },
        ],
        { duration: 140, easing: MOTION_EASE_IN, fill: 'forwards' },
      );
      npQueueAnim.finished.catch(() => {}).then(() => {
        if (token !== npQueueMotionToken) return;
        if (npQueueAnim) {
          try { npQueueAnim.cancel(); } catch (_) { /* ignore */ }
          npQueueAnim = null;
        }
        overlay.classList.remove('np-queue-open');
        if (focus && toggles.length) toggles[0].focus({ preventScroll: true });
      });
      return;
    }
    overlay.classList.remove('np-queue-open');
    if (focus && toggles.length) toggles[0].focus({ preventScroll: true });
    return;
  }

  overlay.classList.add('np-queue-open');
  toggles.forEach((btn) => btn.setAttribute('aria-expanded', 'true'));
  npRenderQueue();
  requestAnimationFrame(() => npScrollCurrent());
  if (!npEntering) npAnimateQueueIn();
  if (focus) $('np-queue-close').focus({ preventScroll: true });
}

/* BTR 遥测收进底部抽屉：默认不出现，点状态胶囊才展开。 */
let npEngineMotionToken = 0;
let npEngineAnims = [];
let npEngineVisible = false;

function npCancelEngineMotion() {
  npEngineMotionToken += 1;
  npEngineAnims.forEach((anim) => {
    try { anim.cancel(); } catch (_) { /* ignore */ }
  });
  npEngineAnims = [];
  const layer = $('np-engine-layer');
  if (layer) layer.classList.remove('is-animating');
}

function npSetEngine(open, { focus = false } = {}) {
  const layer = $('np-engine-layer');
  const backdrop = $('np-engine-backdrop');
  const sheet = $('np-engine-sheet');
  const pill = $('np-engine-pill');
  if (!layer || !sheet) return;
  const isOpen = Boolean(open);
  const token = ++npEngineMotionToken;
  npEngineAnims.forEach((anim) => {
    try { anim.cancel(); } catch (_) { /* ignore */ }
  });
  npEngineAnims = [];
  npEngineVisible = isOpen;
  if (pill) pill.setAttribute('aria-expanded', String(isOpen));
  sheet.setAttribute('aria-hidden', String(!isOpen));

  if (isOpen) {
    layer.classList.remove('hidden');
    npRenderEngine();
    npDrawSpark();
    if (motionAllowed() && backdrop) {
      layer.classList.add('is-animating');
      const a1 = backdrop.animate([{ opacity: 0 }, { opacity: 1 }], { duration: 160, easing: 'ease-out', fill: 'both' });
      const a2 = sheet.animate(
        [{ opacity: 0, transform: 'translate3d(0, 14px, 0)' }, { opacity: 1, transform: 'none' }],
        { duration: 180, easing: MOTION_EASE_OUT, fill: 'both' },
      );
      npEngineAnims = [a1, a2];
      Promise.all([a1.finished, a2.finished].map((p) => p.catch(() => {}))).then(() => {
        if (token !== npEngineMotionToken) return;
        npEngineAnims.forEach((anim) => {
          try { anim.cancel(); } catch (_) { /* ignore */ }
        });
        npEngineAnims = [];
        layer.classList.remove('is-animating');
      });
    }
    requestAnimationFrame(() => $('np-engine-close').focus({ preventScroll: true }));
    return;
  }

  if (layer.classList.contains('hidden')) {
    if (focus && pill) pill.focus({ preventScroll: true });
    return;
  }
  if (!motionAllowed() || !backdrop) {
    layer.classList.add('hidden');
    layer.classList.remove('is-animating');
    if (focus && pill) pill.focus({ preventScroll: true });
    return;
  }
  layer.classList.add('is-animating');
  const a1 = backdrop.animate([{ opacity: 1 }, { opacity: 0 }], { duration: 130, easing: 'ease-in', fill: 'both' });
  const a2 = sheet.animate(
    [{ opacity: 1, transform: 'none' }, { opacity: 0, transform: 'translate3d(0, 12px, 0)' }],
    { duration: 130, easing: MOTION_EASE_IN, fill: 'both' },
  );
  npEngineAnims = [a1, a2];
  Promise.all([a1.finished, a2.finished].map((p) => p.catch(() => {}))).then(() => {
    if (token !== npEngineMotionToken) return;
    npEngineAnims.forEach((anim) => {
      try { anim.cancel(); } catch (_) { /* ignore */ }
    });
    npEngineAnims = [];
    layer.classList.add('hidden');
    layer.classList.remove('is-animating');
    if (focus && pill) pill.focus({ preventScroll: true });
  });
}

function npEngineOpen() {
  const layer = $('np-engine-layer');
  return Boolean(layer) && npEngineVisible && !layer.classList.contains('hidden');
}

function npRenderAll() {
  npRenderInfo();
  npRenderQueue();
  npRenderEngine();
  npRenderTime();
  npRenderPlayState();
  npDrawSpark();
}

/* ------------------------------------------------------------------ 详情过渡
   打开：整张详情页从底部播放条的位置向上展开——整页轻量上浮 + 淡入，
   封面 / 曲目信息 / 走带再按样式表里的错峰延迟依次浮入。关闭时原路落回并淡出。
   动效全部走 Web Animations API，桌面壳（WebView2）和浏览器表现一致；
   系统启用「减少动态效果」时跳过，直接显示 / 隐藏。 */

const NP_ENTER_MS = 240;
const NP_LEAVE_MS = 160;
const NP_MOTION_EASE = 'cubic-bezier(0.22, 0.9, 0.26, 1)';

let npMotionToken = 0;
let npMotionAnims = [];
let npClosing = false;
let npCloseTimer = null;
let npCoverTimer = null;
let npAfterClose = null;
let npEnterTimer = null;
let npEntering = false;
let npQueueInTimer = null;
let npPointerRaf = 0;
let npPointerDirty = false;
let npTiltX = 0;
let npTiltY = 0;
let npGlareX = 50;
let npGlareY = 50;
let npAmbientX = 0;
let npAmbientY = 0;
let npArtRect = null;

function npMotionAvailable() {
  return motionAllowed();
}

/** 停掉上一轮过渡，清掉飞行封面；返回本轮令牌，过期的异步回调靠它作废。 */
function npStopMotion() {
  npMotionToken += 1;
  npCancelQueueMotion();
  npCancelEngineMotion();
  clearTimeout(npCloseTimer);
  npCloseTimer = null;
  clearTimeout(npCoverTimer);
  npCoverTimer = null;
  clearTimeout(npEnterTimer);
  npEnterTimer = null;
  clearTimeout(npQueueInTimer);
  npQueueInTimer = null;
  clearTimeout(npUnderTimer);
  npUnderTimer = null;
  const under = $('np-art-cover-under');
  if (under) under.style.backgroundImage = '';
  npCoverLoading = null;
  npEntering = false;
  npPendingQueuePulse = false;
  npResetPointer();
  $('np-queue').querySelectorAll('.is-entering-row').forEach((row) => {
    row.classList.remove('is-entering-row');
  });
  npMotionAnims.forEach((anim) => {
    try { anim.cancel(); } catch (_) { /* 已经播完 */ }
  });
  npMotionAnims = [];
  document.querySelectorAll('.np-cover-fly').forEach((node) => node.remove());
  $('now-playing').classList.remove('is-closing');
  $('np-art').style.opacity = '';
  const nowCover = $('now-cover');
  if (nowCover) nowCover.classList.remove('is-turning');
  return npMotionToken;
}

function npTrackMotion(anim) {
  npMotionAnims.push(anim);
  return anim;
}

/* 扁平语言下不再做指针视差 / 封面倾斜；保留空实现供关闭流程调用。 */
function npResetPointer() {}

/** 队列首次铺开：前 12 行按 12ms 步长轻量入场。 */
function npAnimateQueueIn() {
  if (!motionAllowed() || !npOpen()) return;
  const box = $('np-queue');
  if (!box) return;
  const rows = Array.from(box.querySelectorAll('.np-q-row')).slice(0, 12);
  if (!rows.length) return;
  clearTimeout(npQueueInTimer);
  rows.forEach((row, i) => {
    row.style.setProperty('--q-i', String(i));
    row.classList.add('is-entering-row');
  });
  npQueueInTimer = setTimeout(() => {
    npQueueInTimer = null;
    rows.forEach((row) => row.classList.remove('is-entering-row'));
  }, 520);
}

/** 关闭前抓一份当前动效状态：入场没播完就按 Esc 时，从眼前这一帧接着退场。 */
function npMotionSnapshot() {
  const overlay = $('now-playing');
  const read = (el) => {
    if (!el) return null;
    const style = getComputedStyle(el);
    return { opacity: style.opacity, transform: style.transform };
  };
  const fly = document.querySelector('.np-cover-fly');
  const flyStyle = fly ? getComputedStyle(fly) : null;
  return {
    overlay: read(overlay),
    header: read(overlay.querySelector('.np-header')),
    deck: read(overlay.querySelector('.np-console')),
    queue: read(overlay.querySelector('.np-queue-rail')),
    fly: fly ? {
      rect: fly.getBoundingClientRect(),
      image: flyStyle.backgroundImage,
      radius: flyStyle.borderRadius,
      shadow: flyStyle.boxShadow,
    } : null,
  };
}

/**
 * 把小封面的截图从 fromEl 的矩形送到 toEl 的矩形。
 * 位置走 transform，宽高与圆角单独插值，避免整体 scale 时圆角被一起放大。
 * 封面图可能挂在子元素上（详情页的 .np-art-cover），所以允许单独指定 imageEl。
 */
function npCoverFlight(fromEl, toEl, duration, imageEl = fromEl) {
  const fromStyle = getComputedStyle(fromEl);
  const image = getComputedStyle(imageEl).backgroundImage;
  if (!image || image === 'none') return null;
  return npCoverFlightFromRect(
    fromEl.getBoundingClientRect(),
    image,
    fromStyle.borderRadius,
    fromStyle.boxShadow,
    toEl,
    duration,
  );
}

/** 从任意矩形起飞：中途打断入场时，接着飞行副本当前的位置往回飞。 */
function npCoverFlightFromRect(from, image, radius, shadow, toEl, duration) {
  const to = toEl.getBoundingClientRect();
  if (from.width < 8 || to.width < 8) return null;

  const fly = document.createElement('div');
  fly.className = 'np-cover-fly';
  fly.style.left = `${from.left}px`;
  fly.style.top = `${from.top}px`;
  fly.style.width = `${from.width}px`;
  fly.style.height = `${from.height}px`;
  fly.style.borderRadius = radius;
  fly.style.backgroundImage = image;
  fly.style.boxShadow = shadow;
  document.body.append(fly);

  const toStyle = getComputedStyle(toEl);
  const anim = fly.animate([
    {
      transform: 'translate(0, 0)',
      width: `${from.width}px`,
      height: `${from.height}px`,
      borderRadius: radius,
      boxShadow: shadow,
    },
    {
      transform: `translate(${to.left - from.left}px, ${to.top - from.top}px)`,
      width: `${to.width}px`,
      height: `${to.height}px`,
      borderRadius: toStyle.borderRadius,
      boxShadow: toStyle.boxShadow,
    },
  ], { duration, easing: NP_MOTION_EASE, fill: 'both' });
  return { fly, anim, target: toEl };
}

/** 飞行落点后把真封面亮出来，再让副本淡出，边缘不会闪。 */
function npLandCover(flight, token) {
  const land = () => {
    if (token !== npMotionToken) return;
    flight.target.style.opacity = '1';
    const fade = flight.fly.animate([{ opacity: 1 }, { opacity: 0 }], {
      duration: 100,
      easing: 'linear',
      fill: 'forwards',
    });
    fade.finished.catch(() => {}).then(() => {
      if (token === npMotionToken) flight.fly.remove();
    });
  };
  flight.anim.finished.then(land, land);
}

/** 详情页上浮距离：跟随视口高度，封顶后大屏也不显得夸张。 */
function npRiseDistance() {
  return Math.min(Math.round(window.innerHeight * 0.03), 32);
}

function npEnterMotion(token) {
  const overlay = $('now-playing');
  npEntering = true;
  clearTimeout(npEnterTimer);
  npEnterTimer = setTimeout(() => {
    npEntering = false;
    npEnterTimer = null;
  }, NP_ENTER_MS + 80);

  // 从下往上展开：起始帧落在底部播放条附近，上浮同时淡入。
  // fill 用 backwards：播完后回到基础样式，不给 fixed 子孙留一个 transform 容器。
  const rise = npRiseDistance();
  npTrackMotion(overlay.animate(
    [
      { opacity: 0, transform: `translate3d(0, ${rise}px, 0) scale(0.994)` },
      { opacity: 1, transform: 'translate3d(0, 0, 0) scale(1)' },
    ],
    { duration: NP_ENTER_MS, easing: MOTION_EASE_OUT, fill: 'backwards' },
  ));
}

function npLeaveMotion(token, snapshot) {
  const overlay = $('now-playing');
  overlay.classList.add('is-closing');
  // 入场没播完就关闭时，从眼下这一帧接着落回，不跳回起点。
  const current = snapshot && snapshot.overlay;
  const fromOpacity = current ? current.opacity : getComputedStyle(overlay).opacity;
  const fromTransform = current && current.transform && current.transform !== 'none'
    ? current.transform
    : 'translate3d(0, 0, 0) scale(1)';
  const rise = npRiseDistance();
  npTrackMotion(overlay.animate(
    [
      { opacity: fromOpacity, transform: fromTransform },
      { opacity: 0, transform: `translate3d(0, ${rise}px, 0) scale(0.994)` },
    ],
    { duration: NP_LEAVE_MS, easing: MOTION_EASE_IN, fill: 'forwards' },
  ));
  npCloseTimer = setTimeout(() => npFinishClose(token), NP_LEAVE_MS + 40);
}

function npFinishClose(token) {
  if (token !== npMotionToken) return;
  const overlay = $('now-playing');
  npClosing = false;
  npEntering = false;
  npCancelQueueMotion();
  npCancelEngineMotion();
  const engineLayer = $('np-engine-layer');
  if (engineLayer) engineLayer.classList.add('hidden');
  npEngineVisible = false;
  clearTimeout(npCloseTimer);
  npCloseTimer = null;
  clearTimeout(npCoverTimer);
  npCoverTimer = null;
  clearTimeout(npEnterTimer);
  npEnterTimer = null;
  clearTimeout(npQueueInTimer);
  npQueueInTimer = null;
  clearTimeout(npUnderTimer);
  npUnderTimer = null;
  const under = $('np-art-cover-under');
  if (under) under.style.backgroundImage = '';
  npCoverLoading = null;
  npPendingTrackSwap = false;
  npPendingQueuePulse = false;
  npResetPointer();
  overlay.classList.add('hidden');
  overlay.classList.remove('np-queue-open', 'is-closing', 'np-motion');
  $('app').removeAttribute('inert');
  $('player').removeAttribute('inert');
  $('np-art').style.opacity = '';
  // 关闭详情页后回到封面视图：歌词视图状态、滚动与迟到请求全部复位
  lyricsForceClose();
  document.querySelectorAll('.np-cover-fly').forEach((node) => node.remove());
  $('np-queue').querySelectorAll('.is-entering-row').forEach((row) => {
    row.classList.remove('is-entering-row');
  });
  npMotionAnims.forEach((anim) => {
    try { anim.cancel(); } catch (_) { /* 已经播完 */ }
  });
  npMotionAnims = [];
  const target = npReturnFocus;
  npReturnFocus = null;
  if (target && typeof target.focus === 'function' && document.contains(target)) {
    target.focus({ preventScroll: true });
  }
  const after = npAfterClose;
  npAfterClose = null;
  if (after) after();
}

function openNowPlaying() {
  if (npOpen() || npClosing || !state.nowTrack) return;
  const active = document.activeElement;
  npReturnFocus = active && active !== document.body ? active : $('open-now-playing');
  npAfterClose = null;
  const token = npStopMotion();
  const animate = npMotionAvailable();
  // 详情页打开时始终以封面视图进入（关闭过歌词视图也一样）
  lyricsForceClose();
  npEntering = true;
  // 先挂上 np-motion，确保 display 变化时兜底的 np-in 不会和 JS 动效叠加
  if (animate) $('now-playing').classList.add('np-motion');
  $('now-playing').classList.remove('hidden');
  $('app').setAttribute('inert', '');
  $('player').setAttribute('inert', '');
  npSetEngine(false);
  npSetQueue(!npQueueIsOverlay());
  npRenderAll();
  npAnimateQueueIn();
  if (animate) npEnterMotion(token);
  else npEntering = false;
  setTimeout(() => {
    if (npOpen()) $('np-play').focus({ preventScroll: true });
  }, 30);
}

function closeNowPlaying({ after = null } = {}) {
  if (!npOpen() || npClosing) return;
  if (npEngineOpen()) npSetEngine(false);
  const animate = npMotionAvailable();
  const snapshot = animate ? npMotionSnapshot() : null;
  const token = npStopMotion();
  npClosing = true;
  npAfterClose = typeof after === 'function' ? after : null;
  if (!animate) {
    npFinishClose(token);
    return;
  }
  npLeaveMotion(token, snapshot);
}

/* ---------------------------------------------------------------- 整页歌词
   歌词是纯增量功能：没打开歌词视图时不发任何请求，打开后才按 bvid 懒加载。
   所有异步回包都用 bvid + token 双重比对，切歌 / 关视图 / 关闭详情后迟到的
   响应直接丢弃。每首歌只构建一次行 DOM；timeupdate 经 requestAnimationFrame
   合并后只切 .is-active 与居中滚动，不重建列表。 */

const LYRICS_OFFSET_STEP = 0.5;
const LYRICS_OFFSET_MIN = -30;
const LYRICS_OFFSET_MAX = 30;
const LYRICS_MAX_FILE = 256 * 1024;
const LYRICS_SOURCE_LABELS = {
  local: '本地歌词',
  bili: 'B 站字幕',
  lrclib: 'LRCLIB',
  netease: '网易云音乐',
  qq: 'QQ 音乐',
  demo: '演示歌词',
};
const LYRICS_REASON_TIPS = {
  not_found: {
    title: '没有找到这首歌的歌词',
    hint: '可以搜索在线歌词候选，或导入本地 LRC 文件。歌词不会影响播放。',
    actions: ['import', 'search', 'retry'],
  },
  disabled: {
    title: '歌词来源已关闭',
    hint: '到「设置 → 播放与音质 → 歌词」打开在线歌词或 B 站字幕。',
    actions: ['settings', 'import'],
  },
  not_logged_in: {
    title: '登录后才能读取 B 站字幕',
    hint: '登录后可自动使用人工字幕；也可以搜索在线歌词或导入本地 LRC。',
    actions: ['login', 'search', 'import'],
  },
  timeout: {
    title: '歌词查询超时',
    hint: '在线歌词服务暂时没有响应，稍后重试就好，不影响正在播放的音频。',
    actions: ['retry', 'search', 'import'],
  },
  error: {
    title: '歌词加载失败',
    hint: '网络或歌词接口异常；重试不会影响播放。',
    actions: ['retry', 'import'],
  },
};

let lyricsFrame = 0;
let lyricsSwapToken = 0;
let lyricsBuiltResult = null;   // 同一份结果只构建一次行 DOM
let lyricsSearchToken = 0;
let lyricsSourcesToken = 0;
let lyricsOffsetTimer = null;
let lyricsGhostTimer = null;
let lyricsScrollTimer = null;
let lyricsAutoScrolling = false;
const lyricsSearchDebounced = debounce((value) => lyricsRunSearch(value), 320);

/** 当前曲目的 bvid；没有曲目时返回空串。 */
function lyricsBvid() {
  const track = npTrack();
  return track && track.bvid ? String(track.bvid) : '';
}

/** 只认当前 bvid 的结果，避免切歌瞬间把上一首的歌词画出来。 */
function lyricsCurrentResult() {
  const res = state.lyrics;
  if (!res || res.bvid !== lyricsBvid()) return null;
  return res;
}

function lyricsHasLines(res) {
  return Boolean(res && res.status === 'ok' && Array.isArray(res.lines) && res.lines.length);
}

/** GET /api/lyrics/{bvid} 的公共查询串；duration 取播放器实际时长。 */
function lyricsRequestQuery({ refresh = false } = {}) {
  const track = npTrack() || {};
  const params = new URLSearchParams();
  if (track.title) params.set('title', track.title);
  if (track.upper) params.set('upper', track.upper);
  // 优先用列表里的时长；音频元素可能还停在上一首，不能直接信 audio.duration
  const duration = Math.round(Number(track.duration) || npDuration() || 0);
  if (duration > 0) params.set('duration', String(duration));
  if (refresh) params.set('refresh', '1');
  return params.toString();
}

function lyricsClearLines() {
  const list = $('np-lyrics-list');
  if (list) list.replaceChildren();
  lyricsBuiltResult = null;
  state.lyricsActive = -1;
}

/** 切歌：作废旧回包、清空行；歌词打开时才用新 bvid 重新加载。 */
function lyricsOnTrackChange(track) {
  const bvid = track && track.bvid ? String(track.bvid) : '';
  if (state.lyrics && state.lyrics.bvid === bvid) return;
  state.lyricsToken += 1;   // 上一首的迟到回包作废
  state.lyrics = null;
  state.lyricsLoading = false;
  state.lyricsError = '';
  state.lyricsUserScrolled = false;
  state.lyricsPrefs = { offset: 0, pinSource: null, pinId: null };
  lyricsClearLines();
  lyricsCloseSearch();
  lyricsCloseSources();
  lyricsRenderToolbar();
  if (state.lyricsOpen) lyricsLoadCurrent();
}

/** 懒加载入口：只有歌词视图打开时才请求。 */
async function lyricsLoadCurrent({ refresh = false } = {}) {
  if (!state.lyricsOpen) return;
  const bvid = lyricsBvid();
  if (!bvid) {
    state.lyricsLoading = false;
    lyricsRenderEmpty('not_found');
    return;
  }
  const token = ++state.lyricsToken;
  state.lyricsLoading = true;
  state.lyricsError = '';
  lyricsRenderLoading();
  lyricsRenderToolbar();
  try {
    const query = lyricsRequestQuery({ refresh });
    const res = await api(`/api/lyrics/${encodeURIComponent(bvid)}?${query}`);
    if (token !== state.lyricsToken) return;         // 迟到的回包
    if (!state.lyricsOpen || lyricsBvid() !== bvid) return;
    lyricsApplyResult(res, { bvid });
  } catch (err) {
    if (token !== state.lyricsToken) return;
    if (!state.lyricsOpen || lyricsBvid() !== bvid) return;
    state.lyricsLoading = false;
    state.lyrics = null;
    state.lyricsError = err && err.message ? err.message : '歌词加载失败';
    lyricsRenderEmpty('error', state.lyricsError);
    lyricsRenderToolbar();
  }
}

/** 统一结果体落到界面；offset 由服务端返回，客户端只负责相加。 */
function lyricsApplyResult(res, { bvid = lyricsBvid(), announce = '' } = {}) {
  const safeBvid = bvid ? String(bvid) : '';
  const result = res && typeof res === 'object' ? { ...res } : { status: 'none', reason: 'error' };
  result.bvid = safeBvid;
  state.lyrics = result;
  state.lyricsLoading = false;
  state.lyricsError = '';
  const offset = Number(result.offset);
  const previous = state.lyricsPrefs || {};
  const pin = (result.meta && result.meta.pin) || {};
  state.lyricsPrefs = {
    offset: Number.isFinite(offset)
      ? Math.max(LYRICS_OFFSET_MIN, Math.min(LYRICS_OFFSET_MAX, offset))
      : 0,
    pinSource: pin.source !== undefined ? pin.source : (previous.pinSource || null),
    pinId: pin.id !== undefined ? pin.id : (previous.pinId || null),
  };
  state.lyricsUserScrolled = false;
  lyricsRenderToolbar();
  lyricsRenderResult();
  if (announce) showNpToast(announce);
}

/** 按结果状态渲染：同步歌词、静态歌词、空态 / 错误态。 */
function lyricsRenderResult() {
  const res = lyricsCurrentResult();
  if (!lyricsHasLines(res)) {
    lyricsClearLines();
    const reason = res && res.status === 'none' ? (res.reason || 'not_found') : 'not_found';
    lyricsRenderEmpty(reason);
    return;
  }
  $('np-lyrics-empty').classList.add('hidden');
  $('np-lyrics-empty').classList.remove('is-loading');
  const scroll = $('np-lyrics-scroll');
  scroll.classList.remove('hidden');
  scroll.scrollTop = 0;
  // 同一份结果只构建一次行 DOM（重开视图不重建）
  if (lyricsBuiltResult !== res || !$('np-lyrics-list').children.length) {
    lyricsBuildLines(res);
    lyricsBuiltResult = res;
  }
  lyricsUpdateJump();
  requestAnimationFrame(() => {
    if (!state.lyricsOpen) return;
    if (res.synced) lyricsUpdateActive({ force: true });
  });
}

/** 每首歌只构建一次行 DOM；同步歌词带 data-t，静态歌词不跟随。 */
function lyricsBuildLines(res) {
  const list = $('np-lyrics-list');
  list.replaceChildren();
  const synced = Boolean(res.synced);
  list.classList.toggle('is-static', !synced);
  const frag = document.createDocumentFragment();
  res.lines.forEach((line, index) => {
    const item = document.createElement('li');
    item.className = 'np-lyrics-line';
    item.dataset.index = String(index);
    const t = Number(line.t);
    if (Number.isFinite(t)) item.dataset.t = String(t);
    const text = typeof line.text === 'string' ? line.text : String(line.text == null ? '' : line.text);
    item.textContent = text;
    if (!text.trim()) item.classList.add('is-blank');
    if (synced) item.title = '跳到这一句';
    frag.append(item);
  });
  list.append(frag);
}

/** timeupdate 经 rAF 合并：同一帧只算一次当前行。 */
function lyricsScheduleFrame() {
  if (!state.lyricsOpen || state.lyricsLoading) return;
  if (lyricsFrame) return;
  lyricsFrame = requestAnimationFrame(() => {
    lyricsFrame = 0;
    lyricsUpdateActive();
  });
}

/** 计算并切换当前行；只在索引变化时动 DOM。 */
function lyricsUpdateActive({ force = false } = {}) {
  const res = lyricsCurrentResult();
  if (!state.lyricsOpen || !res || !res.synced || !res.lines.length || state.lyricsLoading) return;
  const list = $('np-lyrics-list');
  if (!list || list.children.length !== res.lines.length) return;
  const offset = state.lyricsPrefs.offset || 0;
  const now = $('audio').currentTime || 0;
  let index = -1;
  for (let i = 0; i < res.lines.length; i += 1) {
    const t = Number(res.lines[i].t);
    if (!Number.isFinite(t)) continue;
    if (t + offset <= now + 0.04) index = i;
    else break; // 行按时间升序，后面不可能再命中
  }
  if (!force && index === state.lyricsActive) return;
  const items = list.children;
  if (state.lyricsActive >= 0 && items[state.lyricsActive]) {
    items[state.lyricsActive].classList.remove('is-active');
  }
  state.lyricsActive = index;
  if (index >= 0 && items[index]) items[index].classList.add('is-active');
  if (index >= 0 && !state.lyricsUserScrolled) lyricsCenterActive();
  lyricsUpdateJump();
}

/** 把当前行滚到视口中央；减少动态效果时直接跳。 */
function lyricsCenterActive({ immediate = false } = {}) {
  if (!state.lyricsOpen || state.lyricsUserScrolled) return;
  const box = $('np-lyrics-scroll');
  const list = $('np-lyrics-list');
  if (!box || !list || box.classList.contains('hidden')) return;
  if (state.lyricsActive < 0 || !list.children[state.lyricsActive]) return;
  const item = list.children[state.lyricsActive];
  const top = Math.max(0, item.offsetTop - (box.clientHeight - item.offsetHeight) / 2);
  lyricsAutoScrolling = true;
  clearTimeout(lyricsScrollTimer);
  lyricsScrollTimer = setTimeout(() => { lyricsAutoScrolling = false; }, 700);
  box.scrollTo({
    top,
    behavior: reducedMotionActive() || immediate ? 'auto' : 'smooth',
  });
}

/** 用户手动滚动后暂停跟随，并把「回到当前」亮出来。 */
function lyricsMarkUserScrolled() {
  if (!state.lyricsOpen) return;
  const res = lyricsCurrentResult();
  if (!res || !res.synced) return;
  if (!state.lyricsUserScrolled) {
    state.lyricsUserScrolled = true;
    lyricsUpdateJump();
  }
}

let lyricsJumpToken = 0;
let lyricsJumpAnim = null;

function lyricsUpdateJump() {
  const jump = $('np-lyrics-jump');
  if (!jump) return;
  const res = lyricsCurrentResult();
  const show = Boolean(
    state.lyricsOpen
    && res
    && res.synced
    && state.lyricsUserScrolled
    && state.lyricsActive >= 0
    && !state.lyricsLoading
  );
  const token = ++lyricsJumpToken;
  if (lyricsJumpAnim) {
    try { lyricsJumpAnim.cancel(); } catch (_) { /* ignore */ }
    lyricsJumpAnim = null;
  }
  if (show) {
    jump.classList.remove('hidden');
    return;
  }
  if (jump.classList.contains('hidden')) return;
  if (!motionAllowed()) {
    jump.classList.add('hidden');
    return;
  }
  lyricsJumpAnim = jump.animate(
    [
      { opacity: 1, transform: 'translateX(-50%) scale(1)' },
      { opacity: 0, transform: 'translateX(-50%) translateY(4px)' },
    ],
    { duration: 120, easing: MOTION_EASE_IN, fill: 'forwards' },
  );
  lyricsJumpAnim.finished.catch(() => {}).then(() => {
    if (token !== lyricsJumpToken) return;
    if (lyricsJumpAnim) {
      try { lyricsJumpAnim.cancel(); } catch (_) { /* ignore */ }
      lyricsJumpAnim = null;
    }
    jump.classList.add('hidden');
  });
}

function lyricsJumpToActive() {
  state.lyricsUserScrolled = false;
  lyricsUpdateJump();
  if (state.lyricsActive >= 0) lyricsCenterActive();
  else {
    const box = $('np-lyrics-scroll');
    if (box) box.scrollTo({ top: 0, behavior: reducedMotionActive() ? 'auto' : 'smooth' });
  }
}

function lyricsSeekTo(seconds) {
  const audio = $('audio');
  const duration = npDuration();
  let next = Math.max(0, Number(seconds) || 0);
  if (duration) next = Math.min(duration, next);
  audio.currentTime = next;
  lyricsScheduleFrame();
}

/* ---- 空态 / 加载态 / 工具栏 ---- */

function lyricsRenderLoading() {
  lyricsShowEmpty('正在查找歌词…', '本地文件、B 站字幕与 LRCLIB 依次尝试。', [], { loading: true });
}

function lyricsRenderEmpty(reason, detail = '') {
  const tip = LYRICS_REASON_TIPS[reason] || LYRICS_REASON_TIPS.not_found;
  const hint = detail ? `${tip.hint}（${detail}）` : tip.hint;
  lyricsShowEmpty(tip.title, hint, tip.actions, { loading: false });
}

function lyricsShowEmpty(title, hint, actions, { loading = false } = {}) {
  const box = $('np-lyrics-empty');
  if (!box) return;
  box.classList.remove('hidden');
  box.classList.toggle('is-loading', Boolean(loading));
  const scroll = $('np-lyrics-scroll');
  if (scroll) scroll.classList.add('hidden');
  const text = $('np-lyrics-empty-text');
  if (text) text.textContent = title;
  const hintEl = $('np-lyrics-empty-hint');
  if (hintEl) hintEl.textContent = hint || '';
  ['import', 'search', 'retry', 'login', 'settings'].forEach((key) => {
    const button = $(`np-lyrics-empty-${key}`);
    // 演示模式零网络：不提供在线搜索入口
    const hidden = !actions.includes(key) || (state.demo && key === 'search');
    if (button) button.classList.toggle('hidden', hidden);
  });
  const jump = $('np-lyrics-jump');
  if (jump) jump.classList.add('hidden');
}

function lyricsRenderToolbar() {
  const res = lyricsCurrentResult();
  const has = lyricsHasLines(res);
  const synced = Boolean(has && res.synced);
  const source = $('np-lyrics-source');
  const match = $('np-lyrics-match');
  if (state.lyricsLoading) {
    if (source) { source.textContent = '歌词'; source.className = 'np-lyrics-source'; }
    if (match) match.textContent = '正在匹配…';
  } else if (has) {
    if (source) {
      source.textContent = res.source_label || LYRICS_SOURCE_LABELS[res.source] || '歌词';
      source.className = `np-lyrics-source${res.source === 'demo' ? ' is-demo' : ''}`;
    }
    if (match) {
      const matched = res.meta && res.meta.matched;
      if (matched && (matched.track || matched.artist)) {
        match.textContent = [matched.track, matched.artist].filter(Boolean).join(' · ');
      } else if (res.source === 'local') {
        match.textContent = '来自本地文件';
      } else if (res.source === 'demo') {
        match.textContent = '演示模式 · 零网络请求';
      } else if (res.source === 'bili') {
        const kind = res.meta && res.meta.available ? res.meta.available.bili : '';
        match.textContent = kind === 'ai' ? 'B 站字幕（AI 转写）' : 'B 站字幕（人工）';
      } else {
        match.textContent = '';
      }
    }
  } else {
    if (source) { source.textContent = '歌词'; source.className = 'np-lyrics-source'; }
    if (match) match.textContent = '';
  }

  const offsetBox = $('np-lyrics-offset');
  if (offsetBox) offsetBox.classList.toggle('hidden', !synced);
  const value = state.lyricsPrefs.offset || 0;
  const valueEl = $('np-lyrics-offset-value');
  if (valueEl) valueEl.textContent = `${value >= 0 ? '+' : '−'}${Math.abs(value).toFixed(1)}s`;
  const autoBtn = $('np-lyrics-offset-auto');
  if (autoBtn) {
    const source = synced && res.meta ? res.meta.offset_source : '';
    const show = source === 'auto' || source === 'manual';
    autoBtn.classList.toggle('hidden', !show);
    autoBtn.classList.toggle('is-auto', source === 'auto');
    if (show) {
      autoBtn.textContent = source === 'auto' ? '自动校准' : '手动';
      autoBtn.dataset.mode = source;
      autoBtn.title = source === 'auto'
        ? '已按 B 站字幕自动校准；点击重新匹配'
        : '当前为手动偏移；点击恢复自动校准';
    }
  }
  const tools = $('np-lyrics-tools');
  if (tools) tools.classList.toggle('is-busy', Boolean(state.lyricsLoading));
  const bvid = lyricsBvid();
  ['np-lyrics-rematch', 'np-lyrics-sources-btn', 'np-lyrics-search-btn', 'np-lyrics-import-btn']
    .forEach((id) => {
      const button = $(id);
      if (button) button.disabled = !bvid;
    });
  // 演示模式不发任何网络请求：搜索按钮禁用并在 tooltip 里说明
  const searchBtn = $('np-lyrics-search-btn');
  if (searchBtn) {
    searchBtn.disabled = !bvid || state.demo;
    searchBtn.title = state.demo ? '演示模式不搜索在线歌词' : '搜索在线歌词';
  }
  const down = $('np-lyrics-offset-down');
  const up = $('np-lyrics-offset-up');
  if (down) down.disabled = !synced;
  if (up) up.disabled = !synced;
  lyricsUpdateJump();
}

/* ---- 偏移 / 偏好 ---- */

function lyricsNudgeOffset(delta) {
  const res = lyricsCurrentResult();
  if (!state.lyricsOpen || !res || !res.synced) return;
  lyricsApplyOffset((state.lyricsPrefs.offset || 0) + delta);
}

/** 偏移区徽标：自动校准显示状态并可重新匹配；手动时点击恢复自动校准。 */
async function lyricsOffsetBadgeClick() {
  const res = lyricsCurrentResult();
  if (!state.lyricsOpen || !res || !res.synced) return;
  const mode = res.meta ? res.meta.offset_source : '';
  if (mode === 'auto') {
    lyricsRematch();
    return;
  }
  const bvid = lyricsBvid();
  if (!bvid) return;
  try {
    await api(`/api/lyrics/${encodeURIComponent(bvid)}/prefs`, {
      method: 'POST',
      body: JSON.stringify({ offset_mode: 'auto' }),
    });
  } catch (err) {
    showNpToast(`恢复自动校准失败：${err.message}`, true);
    return;
  }
  state.lyricsPrefs.offset = 0;
  lyricsLoadCurrent({ refresh: true });
}

function lyricsApplyOffset(value) {
  const next = Math.max(
    LYRICS_OFFSET_MIN,
    Math.min(LYRICS_OFFSET_MAX, Math.round(Number(value) * 2) / 2),
  );
  if (!Number.isFinite(next) || next === state.lyricsPrefs.offset) return;
  state.lyricsPrefs.offset = next;
  if (state.lyrics && state.lyrics.meta) {
    // 手动调偏后本地立刻切到 manual；服务端保存时也会写 manual
    state.lyrics.meta.offset_source = next ? 'manual' : '';
  }
  lyricsRenderToolbar();
  lyricsUpdateActive({ force: true });
  if (!state.lyricsUserScrolled) lyricsCenterActive();
  // 防抖合并连点；保存前再核对 bvid，别把偏移写到切歌后的新曲目上
  const saveBvid = lyricsBvid();
  clearTimeout(lyricsOffsetTimer);
  lyricsOffsetTimer = setTimeout(() => {
    lyricsOffsetTimer = null;
    if (!saveBvid || lyricsBvid() !== saveBvid) return;
    lyricsSavePrefs({ offset: state.lyricsPrefs.offset }, { quiet: true });
  }, 260);
}

async function lyricsSavePrefs(patch, { quiet = false } = {}) {
  const bvid = lyricsBvid();
  if (!bvid) return false;
  try {
    await api(`/api/lyrics/${encodeURIComponent(bvid)}/prefs`, {
      method: 'POST',
      body: JSON.stringify(patch),
    });
    return true;
  } catch (err) {
    if (!quiet) showNpToast(`歌词偏好保存失败：${err.message}`, true);
    return false;
  }
}

/* ---- 重新匹配 / 导入 ---- */

function lyricsRematch() {
  const bvid = lyricsBvid();
  if (!bvid || !state.lyricsOpen) return;
  state.lyricsUserScrolled = false;
  lyricsLoadCurrent({ refresh: true });
  showNpToast('正在重新匹配歌词…');
}

function lyricsPickFile() {
  const input = $('np-lyrics-file');
  if (!input) return;
  input.value = '';
  input.click();
}

function lyricsReadFile(file) {
  if (file && typeof file.arrayBuffer === 'function') {
    return file.arrayBuffer().then(lyricsDecodeBuffer);
  }
  return new Promise((resolve, reject) => {
    const reader = new FileReader();
    reader.onload = () => resolve(lyricsDecodeBuffer(reader.result));
    reader.onerror = () => reject(reader.error || new Error('读取失败'));
    reader.readAsArrayBuffer(file);
  });
}

/** 编码回退：UTF-8（严格）→ GBK → UTF-8（替换非法字节），与服务端一致。 */
function lyricsDecodeBuffer(buffer) {
  const bytes = buffer instanceof Uint8Array ? buffer : new Uint8Array(buffer || []);
  try {
    return new TextDecoder('utf-8', { fatal: true }).decode(bytes);
  } catch (_) { /* 不是合法 UTF-8，继续试 GBK */ }
  try {
    return new TextDecoder('gbk').decode(bytes);
  } catch (_) { /* 旧环境没有 GBK 解码器 */ }
  try {
    return new TextDecoder('utf-8').decode(bytes);
  } catch (_) {
    return '';
  }
}

async function lyricsHandleFile(file) {
  if (!file) return;
  if (!state.lyricsOpen) return;
  const bvid = lyricsBvid();
  if (!bvid) {
    showNpToast('先播放一首歌再导入歌词', true);
    return;
  }
  if (file.size > LYRICS_MAX_FILE) {
    showNpToast('歌词文件超过 256 KB', true);
    return;
  }
  let text = '';
  try {
    text = await lyricsReadFile(file);
  } catch (err) {
    showNpToast(`读取歌词失败：${err.message}`, true);
    return;
  }
  if (!state.lyricsOpen || lyricsBvid() !== bvid) return;
  if (!text || !text.trim()) {
    showNpToast('文件里没有歌词内容', true);
    return;
  }
  const token = ++state.lyricsToken;
  state.lyricsLoading = true;
  state.lyricsError = '';
  lyricsRenderLoading();
  lyricsRenderToolbar();
  try {
    const res = await api(`/api/lyrics/${encodeURIComponent(bvid)}`, {
      method: 'POST',
      body: JSON.stringify({ lrc: text }),
    });
    if (token !== state.lyricsToken) return;
    if (!state.lyricsOpen || lyricsBvid() !== bvid) return;
    if (res && res.status === 'ok' && Array.isArray(res.lines)) {
      lyricsApplyResult(res, { bvid, announce: '歌词已导入，仅保存在本机' });
    } else if (res && res.status === 'none') {
      lyricsApplyResult(res, { bvid });
    } else {
      // 兼容只返回 {status:'ok'} 的实现：再拉一次真实结果
      showNpToast('歌词已导入，仅保存在本机');
      lyricsLoadCurrent();
    }
  } catch (err) {
    if (token !== state.lyricsToken) return;
    state.lyricsLoading = false;
    state.lyrics = null;
    state.lyricsError = err.message;
    lyricsRenderEmpty('error', err.message);
    lyricsRenderToolbar();
  }
}

/* ---- 清洗标题，给 LRCLIB 搜索预填「歌名 歌手」 ---- */

const LYRICS_NOISE_WORDS = /(4K|1080P|60帧|高音质|无损音质|无损|官方|MV|PV|纯享|完整版|现场|Live|中文字幕|动态歌词|HD|HQ|首播|臻享|花絮|翻唱|伴奏|纯音乐|合集)/gi;

function lyricsCleanText(raw) {
  let text = String(raw == null ? '' : raw);
  try { text = text.normalize('NFKC'); } catch (_) { /* 旧 WebView 忽略 */ }
  text = text.replace(/[【\[（(《「『][^】\]）)》」』]*[】\]）)》」』]/g, ' ');
  text = text.replace(LYRICS_NOISE_WORDS, ' ');
  return text.replace(/\s+/g, ' ').trim();
}

function lyricsGuessTrack(track) {
  const title = String((track && track.title) || '');
  const upper = String((track && track.upper) || '');
  const cleaned = lyricsCleanText(title);
  let trackName = '';
  let artist = '';

  const book = title.match(/《([^》]+)》/);
  if (book) {
    trackName = lyricsCleanText(book[1]);
    const outside = lyricsCleanText(title.split(book[0]).join(' '));
    artist = outside.replace(/^[-—–－·\s]+|[-—–－·\s]+$/g, '');
    if (artist.length > 30) artist = '';
  }
  if (!trackName) {
    const parts = cleaned.split(/\s*[-—–－]\s*/).map((part) => part.trim()).filter(Boolean);
    if (parts.length >= 2) {
      trackName = parts[0];
      artist = parts.slice(1).join(' ');
    } else {
      trackName = cleaned;
    }
  }
  if (!trackName) trackName = cleaned || title;
  if (!artist) artist = upper;
  return {
    track: trackName,
    artist,
    query: [trackName, artist].filter(Boolean).join(' '),
  };
}

/* ---- 在线搜索（LRCLIB） ---- */

let lyricsSearchUiToken = 0;
let lyricsSearchAnim = null;
let lyricsSourcesUiToken = 0;
let lyricsSourcesAnim = null;

function lyricsSearchHidden() {
  const panel = $('np-lyrics-search');
  return !panel || panel.classList.contains('hidden');
}

function lyricsOpenSearch() {
  if (!state.lyricsOpen || state.demo) return;
  lyricsCloseSources();
  const panel = $('np-lyrics-search');
  const input = $('np-lyrics-search-input');
  if (!panel || !input) return;
  lyricsSearchUiToken += 1;
  if (lyricsSearchAnim) {
    try { lyricsSearchAnim.cancel(); } catch (_) { /* ignore */ }
    lyricsSearchAnim = null;
  }
  if (!panel.classList.contains('hidden')) {
    input.focus();
    input.select();
    return;
  }
  panel.classList.remove('hidden');
  const guess = lyricsGuessTrack(npTrack());
  input.value = guess.query || '';
  setTimeout(() => {
    input.focus();
    input.select();
  }, 20);
  lyricsRunSearch(input.value);
}

function lyricsCloseSearch({ focus = false } = {}) {
  const panel = $('np-lyrics-search');
  if (!panel) return;
  lyricsSearchToken += 1;
  const token = ++lyricsSearchUiToken;
  if (lyricsSearchAnim) {
    try { lyricsSearchAnim.cancel(); } catch (_) { /* ignore */ }
    lyricsSearchAnim = null;
  }
  if (panel.classList.contains('hidden')) {
    if (focus && $('np-lyrics-search-btn')) $('np-lyrics-search-btn').focus({ preventScroll: true });
    return;
  }
  if (!motionAllowed()) {
    panel.classList.add('hidden');
    if (focus && $('np-lyrics-search-btn')) $('np-lyrics-search-btn').focus({ preventScroll: true });
    return;
  }
  lyricsSearchAnim = panel.animate(
    [
      { opacity: 1, transform: 'none' },
      { opacity: 0, transform: 'translate3d(0, 4px, 0)' },
    ],
    { duration: 120, easing: MOTION_EASE_IN, fill: 'forwards' },
  );
  lyricsSearchAnim.finished.catch(() => {}).then(() => {
    if (token !== lyricsSearchUiToken) return;
    if (lyricsSearchAnim) {
      try { lyricsSearchAnim.cancel(); } catch (_) { /* ignore */ }
      lyricsSearchAnim = null;
    }
    panel.classList.add('hidden');
    if (focus && $('np-lyrics-search-btn')) $('np-lyrics-search-btn').focus({ preventScroll: true });
  });
}

async function lyricsRunSearch(query) {
  if (state.demo) return;   // 演示模式不搜索在线歌词
  const q = String(query == null ? '' : query).trim();
  const token = ++lyricsSearchToken;
  const box = $('np-lyrics-search-result');
  if (!box) return;
  if (!q) {
    box.replaceChildren(npEl('p', 'np-lyrics-search-hint', '输入歌名或歌手后搜索在线歌词。'));
    return;
  }
  box.replaceChildren(npEl('p', 'np-lyrics-search-hint', '正在搜索…'));
  try {
    const data = await api(`/api/lyrics/search?q=${encodeURIComponent(q)}`);
    if (token !== lyricsSearchToken) return;
    const items = Array.isArray(data && data.items) ? data.items : [];
    if (!items.length) {
      box.replaceChildren(npEl('p', 'np-lyrics-search-hint', '没有找到候选，试试只用歌名或歌手。'));
      return;
    }
    const groups = new Map();
    items.forEach((item) => {
      const key = item.source || 'lrclib';
      if (!groups.has(key)) groups.set(key, []);
      groups.get(key).push(item);
    });
    box.replaceChildren();
    groups.forEach((group, source) => {
      const heading = npEl('p', 'np-lyrics-search-group', LYRICS_SOURCE_LABELS[source] || source);
      box.append(heading);
      group.forEach((item) => box.append(lyricsSearchRow(item)));
    });
  } catch (err) {
    if (token !== lyricsSearchToken) return;
    box.replaceChildren(npEl('p', 'np-lyrics-search-hint is-error', `搜索失败：${err.message}`));
  }
}

function lyricsSearchRow(item) {
  const row = document.createElement('div');
  row.className = 'np-lyrics-result';
  const copy = document.createElement('div');
  copy.className = 'np-lyrics-result-copy';
  const head = document.createElement('div');
  head.className = 'np-lyrics-result-head';
  head.append(npEl('strong', 'np-lyrics-result-track', item.track || '未知曲目'));
  head.append(npEl('span', 'np-lyrics-result-source',
    LYRICS_SOURCE_LABELS[item.source] || item.source || 'LRCLIB'));
  copy.append(head);
  const meta = [];
  if (item.artist) meta.push(item.artist);
  if (Number(item.duration) > 0) meta.push(fmtTime(Number(item.duration)));
  if (item.synced === true) meta.push('同步歌词');
  copy.append(npEl('span', 'np-lyrics-result-meta', meta.join(' · ')));
  const use = document.createElement('button');
  use.type = 'button';
  use.className = 'ghost np-lyrics-result-use';
  use.textContent = '用这条';
  use.addEventListener('click', () => lyricsUseCandidate(item));
  row.append(copy, use);
  return row;
}

async function lyricsUseCandidate(item) {
  const bvid = lyricsBvid();
  const id = item && item.id != null ? String(item.id) : '';
  if (!bvid || !id) return;
  const source = item.source || 'lrclib';
  const token = ++state.lyricsToken;
  try {
    const res = await api(`/api/lyrics/${encodeURIComponent(bvid)}/use`, {
      method: 'POST',
      body: JSON.stringify({
        source,
        id,
        track: item.track || '',
        artist: item.artist || '',
        duration: Number(item.duration) || 0,
      }),
    });
    if (token !== state.lyricsToken) return;
    if (!state.lyricsOpen || lyricsBvid() !== bvid) return;
    state.lyricsPrefs.pinSource = source;
    state.lyricsPrefs.pinId = id;
    lyricsCloseSearch();
    lyricsCloseSources();
    if (res && Array.isArray(res.lines)) {
      lyricsApplyResult(res, { bvid, announce: '已采用这条歌词' });
    } else if (res && res.status === 'none') {
      lyricsApplyResult(res, { bvid });
    } else {
      showNpToast('已采用这条歌词');
      lyricsLoadCurrent({ refresh: true });
    }
  } catch (err) {
    showNpToast(`采用失败：${err.message}`, true);
  }
}

/* ---- 换源菜单 ---- */

function lyricsCloseSources({ focus = false } = {}) {
  const menu = $('np-lyrics-sources');
  const btn = $('np-lyrics-sources-btn');
  lyricsSourcesToken += 1;
  const token = ++lyricsSourcesUiToken;
  if (lyricsSourcesAnim) {
    try { lyricsSourcesAnim.cancel(); } catch (_) { /* ignore */ }
    lyricsSourcesAnim = null;
  }
  if (btn) btn.setAttribute('aria-expanded', 'false');
  if (!menu || menu.classList.contains('hidden')) {
    if (focus && btn) btn.focus({ preventScroll: true });
    return;
  }
  if (!motionAllowed()) {
    menu.classList.add('hidden');
    if (focus && btn) btn.focus({ preventScroll: true });
    return;
  }
  lyricsSourcesAnim = menu.animate(
    [
      { opacity: 1, transform: 'none' },
      { opacity: 0, transform: 'translate3d(0, -4px, 0)' },
    ],
    { duration: 120, easing: MOTION_EASE_IN, fill: 'forwards' },
  );
  lyricsSourcesAnim.finished.catch(() => {}).then(() => {
    if (token !== lyricsSourcesUiToken) return;
    if (lyricsSourcesAnim) {
      try { lyricsSourcesAnim.cancel(); } catch (_) { /* ignore */ }
      lyricsSourcesAnim = null;
    }
    menu.classList.add('hidden');
    if (focus && btn) btn.focus({ preventScroll: true });
  });
}

function lyricsToggleSources() {
  const menu = $('np-lyrics-sources');
  if (!menu) return;
  if (!menu.classList.contains('hidden')) {
    lyricsCloseSources();
    return;
  }
  lyricsLoadSources();
}

async function lyricsLoadSources() {
  const bvid = lyricsBvid();
  if (!bvid || !state.lyricsOpen) return;
  const menu = $('np-lyrics-sources');
  const btn = $('np-lyrics-sources-btn');
  if (!menu) return;
  lyricsSourcesUiToken += 1;
  if (lyricsSourcesAnim) {
    try { lyricsSourcesAnim.cancel(); } catch (_) { /* ignore */ }
    lyricsSourcesAnim = null;
  }
  const token = ++lyricsSourcesToken;
  menu.classList.remove('hidden');
  menu.replaceChildren(npEl('p', 'np-lyrics-sources-note', '正在读取可用来源…'));
  if (btn) btn.setAttribute('aria-expanded', 'true');
  try {
    const query = lyricsRequestQuery();
    const data = await api(`/api/lyrics/${encodeURIComponent(bvid)}/sources?${query}`);
    if (token !== lyricsSourcesToken || !state.lyricsOpen) return;
    const items = Array.isArray(data && data.items) ? data.items : [];
    menu.replaceChildren();
    menu.append(lyricsSourceRow({ source: null, label: '自动（按来源阶梯）', available: true }, true));
    items.forEach((item) => menu.append(lyricsSourceRow(item, false)));
    if (!items.length) menu.append(npEl('p', 'np-lyrics-sources-note', '暂时读不到来源列表。'));
  } catch (err) {
    if (token !== lyricsSourcesToken) return;
    menu.replaceChildren(npEl('p', 'np-lyrics-sources-note is-error', `读取失败：${err.message}`));
  }
}

function lyricsSourceRow(item, auto) {
  const source = auto ? null : item.source;
  const button = document.createElement('button');
  button.type = 'button';
  button.className = 'np-lyrics-source-item';
  button.setAttribute('role', 'menuitem');
  const current = lyricsCurrentResult();
  const pinned = state.lyricsPrefs.pinSource;
  const active = auto
    ? !pinned
    : (pinned ? pinned === source : Boolean(current && current.source === source));
  button.classList.toggle('is-current', active);
  const label = item.label || LYRICS_SOURCE_LABELS[source] || source || '自动';
  button.append(npEl('span', 'np-lyrics-source-label', label));
  if (item.matched && (item.matched.track || item.matched.artist)) {
    button.append(npEl('span', 'np-lyrics-source-match',
      [item.matched.track, item.matched.artist].filter(Boolean).join(' · ')));
  }
  if (active) button.append(npEl('span', 'np-lyrics-source-current', '当前'));
  if (!auto && !item.available) {
    button.disabled = true;
    button.title = '这个来源当前不可用';
  }
  button.addEventListener('click', () => {
    if (!auto && item.matched && item.matched.id != null) {
      // 任意来源有具体候选时都走 /use，服务端会按 source 拉取并锁定。
      lyricsUseCandidate({
        source,
        id: String(item.matched.id),
        track: item.matched.track,
        artist: item.matched.artist,
        duration: Number(item.matched.duration) || 0,
      });
      return;
    }
    lyricsPinSource(source, label);
  });
  return button;
}

async function lyricsPinSource(source, label) {
  const bvid = lyricsBvid();
  if (!bvid) return;
  lyricsCloseSources();
  const pinned = source || null;
  state.lyricsPrefs.pinSource = pinned;
  if (!pinned) state.lyricsPrefs.pinId = null;
  const ok = await lyricsSavePrefs({ pin_source: pinned }, { quiet: true });
  if (!ok) {
    showNpToast('换源失败，请稍后重试', true);
    return;
  }
  showNpToast(pinned ? `已锁定「${label}」` : '已恢复自动匹配');
  if (state.lyricsOpen) lyricsLoadCurrent({ refresh: true });
}

/* ---- 打开 / 关闭与封面交叉淡入 ---- */

function lyricsCaptureCover() {
  const art = $('np-art');
  const cover = $('np-art-cover');
  if (!art || !cover) return null;
  const rect = art.getBoundingClientRect();
  if (rect.width < 2 || rect.height < 2) return null;
  if (cover.classList.contains('is-empty')) return null;
  const bg = getComputedStyle(cover).backgroundImage;
  if (!bg || bg === 'none') return null;
  return {
    left: rect.left,
    top: rect.top,
    width: rect.width,
    height: rect.height,
    bg,
  };
}

/** 歌词面板铺开的同一帧，用一份 fixed 封面副本淡出，和歌词淡入交叉。 */
function lyricsPlayCoverGhost(snapshot) {
  const overlay = $('now-playing');
  if (!overlay || !snapshot) return;
  overlay.querySelectorAll('.np-lyrics-ghost').forEach((node) => node.remove());
  const ghost = document.createElement('div');
  ghost.className = 'np-lyrics-ghost';
  ghost.style.left = `${snapshot.left}px`;
  ghost.style.top = `${snapshot.top}px`;
  ghost.style.width = `${snapshot.width}px`;
  ghost.style.height = `${snapshot.height}px`;
  ghost.style.backgroundImage = snapshot.bg;
  overlay.append(ghost);
  if (typeof ghost.animate !== 'function') {
    ghost.remove();
    return;
  }
  const anim = ghost.animate(
    [
      { opacity: 1 },
      { opacity: 0 },
    ],
    { duration: 180, easing: 'ease-out', fill: 'both' },
  );
  clearTimeout(lyricsGhostTimer);
  lyricsGhostTimer = setTimeout(() => ghost.remove(), 220);
  anim.finished.catch(() => { /* 被打断 */ }).then(() => {
    if (ghost.isConnected) ghost.remove();
  });
}

function lyricsFinishClose() {
  const overlay = $('now-playing');
  const panel = $('np-lyrics');
  if (overlay) overlay.classList.remove('np-lyrics-open');
  if (panel) panel.classList.add('hidden');
  state.lyricsActive = -1;
  state.lyricsUserScrolled = false;
  lyricsUpdateJump();
  const art = $('np-art');
  const trackline = overlay ? overlay.querySelector('.np-trackline') : null;
  if (motionAllowed()) {
    if (art) {
      art.animate(
        [{ opacity: 0, transform: 'scale(0.985)' }, { opacity: 1, transform: 'none' }],
        { duration: 180, easing: MOTION_EASE_OUT },
      );
    }
    if (trackline) {
      trackline.animate(
        [{ opacity: 0, transform: 'translate3d(0, 6px, 0)' }, { opacity: 1, transform: 'none' }],
        { duration: 180, easing: MOTION_EASE_OUT },
      );
    }
  }
}

/** 关闭详情页 / 重新打开详情页时强制回到封面视图。 */
function lyricsForceClose() {
  lyricsSwapToken += 1;
  state.lyricsToken += 1;
  state.lyricsOpen = false;
  state.lyricsLoading = false;
  state.lyricsUserScrolled = false;
  state.lyricsActive = -1;
  lyricsAutoScrolling = false;
  clearTimeout(lyricsScrollTimer);
  clearTimeout(lyricsGhostTimer);
  clearTimeout(lyricsOffsetTimer);
  lyricsScrollTimer = null;
  lyricsGhostTimer = null;
  lyricsOffsetTimer = null;
  const overlay = $('now-playing');
  if (overlay) {
    overlay.classList.remove('np-lyrics-open');
    overlay.querySelectorAll('.np-lyrics-ghost').forEach((node) => node.remove());
  }
  const panel = $('np-lyrics');
  if (panel) panel.classList.add('hidden');
  const btn = $('np-lyrics-btn');
  if (btn) {
    btn.setAttribute('aria-pressed', 'false');
    btn.classList.remove('active');
  }
  lyricsCloseSearch();
  lyricsCloseSources();
  lyricsUpdateJump();
}

function lyricsToggle(open) {
  const next = Boolean(open);
  if (next === state.lyricsOpen) {
    if (next) {
      state.lyricsUserScrolled = false;
      lyricsUpdateJump();
      lyricsCenterActive();
    }
    return;
  }
  if (next && !npOpen()) return;
  if (next && !npTrack()) {
    showNpToast('先播放一首歌再看歌词');
    return;
  }
  state.lyricsOpen = next;
  const token = ++lyricsSwapToken;
  const overlay = $('now-playing');
  const panel = $('np-lyrics');
  const btn = $('np-lyrics-btn');
  if (btn) {
    btn.setAttribute('aria-pressed', String(next));
    btn.classList.toggle('active', next);
  }
  lyricsCloseSearch();
  lyricsCloseSources();
  if (!overlay || !panel) return;

  const reduce = motionQuery.matches || typeof panel.animate !== 'function';
  if (next) {
    state.lyricsUserScrolled = false;
    const ghost = reduce ? null : lyricsCaptureCover();
    panel.classList.remove('hidden');
    overlay.classList.add('np-lyrics-open');
    if (ghost) lyricsPlayCoverGhost(ghost);
    if (!reduce) {
      panel.animate(
        [
          { opacity: 0, transform: 'scale(.985)' },
          { opacity: 1, transform: 'none' },
        ],
        { duration: 180, easing: 'ease-out' },
      );
    }
    lyricsRenderToolbar();
    if (!state.lyrics || state.lyrics.bvid !== lyricsBvid() || state.lyricsError) {
      lyricsLoadCurrent();
    } else {
      lyricsRenderResult();
    }
    requestAnimationFrame(() => {
      if (token !== lyricsSwapToken || !state.lyricsOpen) return;
      lyricsUpdateActive({ force: true });
    });
  } else {
    state.lyricsToken += 1;   // 关闭后迟到的回包一律丢弃
    state.lyricsLoading = false;
    if (reduce) {
      lyricsFinishClose();
      return;
    }
    const anim = panel.animate(
      [
        { opacity: 1, transform: 'none' },
        { opacity: 0, transform: 'scale(.99)' },
      ],
      { duration: 180, easing: 'ease-in' },
    );
    anim.finished.catch(() => { /* 被打断 */ }).then(() => {
      if (token !== lyricsSwapToken) return;
      lyricsFinishClose();
    });
  }
}

/* ---------------------------------------------------------------- 行为 */

let appToastTimer = null;

function showAppToast(message, isError = false) {
  if (npOpen()) {
    showNpToast(message, isError);
    return;
  }
  const toast = $('app-toast');
  if (!toast) return;
  clearTimeout(appToastTimer);
  toast.textContent = message;
  toast.classList.toggle('is-error', isError);
  toast.classList.add('is-visible');
  appToastTimer = setTimeout(() => toast.classList.remove('is-visible'), 1900);
}

function showNpToast(message, isError = false) {
  const toast = $('np-toast');
  if (!toast) return;
  clearTimeout(npToastTimer);
  toast.textContent = message;
  toast.classList.toggle('is-error', isError);
  toast.classList.add('is-visible');
  npToastTimer = setTimeout(() => toast.classList.remove('is-visible'), 2100);
}

async function copyTrackLink() {
  const track = npTrack();
  if (!track || !track.bvid || state.demo) return;
  const url = `https://www.bilibili.com/video/${encodeURIComponent(track.bvid)}`;
  try {
    await navigator.clipboard.writeText(url);
  } catch (_) {
    const area = document.createElement('textarea');
    area.value = url;
    area.style.position = 'fixed';
    area.style.opacity = '0';
    document.body.append(area);
    area.select();
    let copied = true;
    try {
      copied = document.execCommand('copy');
    } catch (err) {
      copied = false;
    }
    area.remove();
    if (!copied) {
      showNpToast('复制失败，请手动复制', true);
      return;
    }
  }
  showNpToast(`已复制 ${track.bvid} 链接`);
}

/* ------------------------------------------------------------------ 进度条 */

/* 底部播放器与播放详情各有一条进度条，共用同一套指针拖动逻辑。
   详情页额外带一个悬停时间气泡，并在键盘左右键时把事件拦下来，
   避免和全局「快退 / 快进 5 秒」重复执行。 */
function setupSeekBar(seek, apply, tip = null) {
  let dragging = false;

  const ratioFromEvent = (evt) => {
    const rect = seek.getBoundingClientRect();
    return Math.min(1, Math.max(0, (evt.clientX - rect.left) / rect.width));
  };

  const showTip = (ratio) => {
    if (!tip) return;
    const duration = npDuration();
    tip.textContent = fmtTime(ratio * duration);
    tip.style.left = `${ratio * 100}%`;
  };

  // 悬停预览线：和滑块、气泡共用同一个比例，鼠标离开由 CSS :hover 收起
  const showHover = (ratio) => {
    seek.style.setProperty('--seek-hover', `${ratio * 100}%`);
  };

  seek.addEventListener('pointerdown', (evt) => {
    dragging = true;
    seek.classList.add('is-dragging');
    seek.setPointerCapture(evt.pointerId);
    const ratio = ratioFromEvent(evt);
    apply(ratio);
    showTip(ratio);
    showHover(ratio);
  });
  seek.addEventListener('pointermove', (evt) => {
    const ratio = ratioFromEvent(evt);
    showTip(ratio);
    showHover(ratio);
    if (dragging) apply(ratio);
  });
  seek.addEventListener('pointerup', (evt) => {
    dragging = false;
    seek.classList.remove('is-dragging');
    try { seek.releasePointerCapture(evt.pointerId); } catch (_) { /* ignore */ }
  });
  seek.addEventListener('pointercancel', () => {
    dragging = false;
    seek.classList.remove('is-dragging');
  });
  seek.addEventListener('keydown', (evt) => {
    if (evt.code !== 'ArrowLeft' && evt.code !== 'ArrowRight') return;
    evt.preventDefault();
    evt.stopPropagation();
    const audio = $('audio');
    const duration = npDuration();
    if (!duration) return;
    const step = evt.code === 'ArrowRight' ? 5 : -5;
    audio.currentTime = Math.min(duration, Math.max(0, audio.currentTime + step));
    apply(audio.currentTime / duration);
  });
}

function setupSeek() {
  setupSeekBar($('seek'), (ratio) => {
    const audio = $('audio');
    const dur = audio.duration || (state.current && state.current.duration) || 0;
    if (!dur) return;
    audio.currentTime = ratio * dur;
    $('seek-fill').style.width = `${ratio * 100}%`;
    $('seek-knob').style.left = `${ratio * 100}%`;
    $('t-cur').textContent = fmtTime(audio.currentTime);
  }, $('seek-tip'));

  setupSeekBar($('np-seek'), (ratio) => {
    const duration = npDuration();
    if (!duration) return;
    $('audio').currentTime = ratio * duration;
    npRenderTime();
  }, $('np-seek-tip'));
}

/* ------------------------------------------------------------------ 登录 */

function setLoginTab(mode) {
  document.querySelectorAll('.login-tab').forEach((el) => {
    el.classList.toggle('active', el.dataset.mode === mode);
  });
}

let loginMotionToken = 0;
let loginMotionAnims = [];
let loginClosing = false;
let loginCloseTimer = null;
let loginReturnFocus = null;

function stopLoginMotion() {
  loginMotionToken += 1;
  clearTimeout(loginCloseTimer);
  loginCloseTimer = null;
  loginMotionAnims.forEach((anim) => {
    try { anim.cancel(); } catch (_) { /* ignore */ }
  });
  loginMotionAnims = [];
  loginClosing = false;
  const modal = $('login-modal');
  if (modal) modal.classList.remove('is-animating');
  return loginMotionToken;
}

function setLoginPanel(mode) {
  const isQr = mode === 'qr';
  const prev = state.loginMode;
  state.loginMode = mode;
  $('login-qr-panel').classList.toggle('hidden', !isQr);
  $('login-window-panel').classList.toggle('hidden', isQr);
  if (prev && prev !== mode && motionAllowed()) {
    const panel = $(isQr ? 'login-qr-panel' : 'login-window-panel');
    if (panel) restartClass(panel, 'login-panel-swap', 200);
  }
  if (isQr) {
    $('login-title').textContent = '扫码登录';
    $('login-sub').innerHTML = '用 B 站手机客户端扫码，登录态只保存在本机 <code>~/.config/bilimuse/</code>';
  } else {
    $('login-title').textContent = mode === 'password' ? '账号密码登录' : '短信验证码登录';
    $('login-sub').textContent = '在独立窗口里完成 B 站官方登录，登录态只保存在本机';
    state.desktopMode = mode;
  }
}

async function openLogin() {
  const modal = $('login-modal');
  if (!modal) return;
  const token = stopLoginMotion();
  loginReturnFocus = document.activeElement;
  modal.classList.remove('hidden');
  $('login-tabs').classList.toggle('hidden', !state.desktop);
  if (motionAllowed()) {
    const card = modal.querySelector('.modal-card');
    modal.classList.add('is-animating');
    const anims = [
      modal.animate([{ opacity: 0 }, { opacity: 1 }], { duration: 160, easing: 'ease-out', fill: 'both' }),
    ];
    if (card) {
      anims.push(card.animate(
        [{ opacity: 0, transform: 'translate3d(0, 8px, 0)' }, { opacity: 1, transform: 'none' }],
        { duration: 180, easing: MOTION_EASE_OUT, fill: 'both' },
      ));
    }
    loginMotionAnims = anims;
    Promise.all(anims.map((a) => a.finished.catch(() => {}))).then(() => {
      if (token !== loginMotionToken) return;
      anims.forEach((a) => {
        try { a.cancel(); } catch (_) { /* ignore */ }
      });
      loginMotionAnims = [];
      modal.classList.remove('is-animating');
    });
  }
  setTimeout(() => {
    if (!modal.classList.contains('hidden') && $('close-modal')) {
      $('close-modal').focus({ preventScroll: true });
    }
  }, 30);
  await beginQrLogin();
}

async function beginQrLogin() {
  await cancelDesktopLogin();
  setLoginTab('qr');
  setLoginPanel('qr');
  $('qr-mask').classList.add('hidden');
  $('qr-status').textContent = '正在生成二维码…';
  $('qr-img').removeAttribute('src');
  clearInterval(state.pollTimer);
  try {
    const data = await api('/api/login/qr', { method: 'POST' });
    // 生成二维码期间用户可能已经关掉弹窗 / 切到别的登录方式
    if (state.loginMode !== 'qr' || $('login-modal').classList.contains('hidden')) return;
    $('qr-img').src = data.qr;
    $('qr-status').textContent = '请用 B 站 App 扫码';
    pollLogin(data.key);
  } catch (err) {
    $('qr-status').textContent = `二维码生成失败：${err.message}`;
  }
}

/** 清掉上一个账号的收藏夹、随机池与播放状态。 */
function resetLibraryAndPlayer() {
  closeNowPlaying();
  resetCoverPrefetch();
  state.folderId = null;
  state.tracks = [];
  state.index = -1;
  state.current = null;
  state.nowTrack = null;
  state.nowSource = '';
  state.npError = '';
  state.detailStats = null;
  state.detailSpeed = new Array(NP_SPEED_POINTS).fill(0);
  state.playToken += 1;      // 让上一个账号正在解析的音轨作废
  state.keyword = '';
  state.tracksToken += 1;
  state.tracksTotal = 0;
  state.tracksHasMore = false;
  state.tracksPage = 0;
  state.tracksLoading = false;
  state.tracksError = '';
  state.shuffle = false;
  state.shuffleGen += 1;
  if (state.shuffleAbort) state.shuffleAbort.abort();
  state.shuffleAbort = null;
  state.shuffleKey = '';
  state.shufflePromise = null;
  state.shuffleLoading = false;
  state.shuffleError = '';
  state.shuffleCache.clear();
  state.queue = [];
  state.queuePos = -1;
  state.queueShuffled = false;
  state.queueKey = '';
  state.queueSource = null;
  state.playSourceKey = '';
  state.playRequest += 1;
  state.requestedBvid = '';
  const audio = $('audio');
  audio.pause();
  audio.removeAttribute('src');
  audio.load();
  stopStats();
  $('now-title').textContent = '未在播放';
  $('now-sub').textContent = '选择一首开始';
  $('quality').textContent = '—';
  $('stats').textContent = 'BTR 待机';
  applyCoverElement($('now-cover'), '', COVER_CURRENT_SIZE);
  npSyncEntry();
}

/** 登录成功（含切换账号）：清掉上一个账号的收藏夹/播放列表。 */
function afterLogin(user) {
  state.user = user;
  resetLibraryAndPlayer();
  renderAccount();
  renderTracks();
  updateShuffleUi();
  syncSettingsUi();
}

function pollLogin(key) {
  clearInterval(state.pollTimer);
  state.pollTimer = setInterval(async () => {
    try {
      const res = await api(`/api/login/poll?key=${encodeURIComponent(key)}`);
      $('qr-status').textContent = res.message || '等待扫码';
      if (res.status === 'success') {
        clearInterval(state.pollTimer);
        afterLogin(res.user);
        closeLogin();
        await loadFolders();
      } else if (res.status === 'expired') {
        clearInterval(state.pollTimer);
        $('qr-mask').classList.remove('hidden');
      }
    } catch (err) {
      clearInterval(state.pollTimer);
      $('qr-status').textContent = `登录失败：${err.message}`;
    }
  }, 2000);
}

async function beginDesktopLogin(mode) {
  clearInterval(state.pollTimer);
  await cancelDesktopLogin();
  setLoginTab(mode);
  setLoginPanel(mode);
  $('login-window-retry').classList.add('hidden');
  $('login-window-status').textContent = '正在请求打开 B 站官方登录窗口…';
  try {
    const data = await api('/api/desktop/login/request', {
      method: 'POST',
      body: JSON.stringify({ mode }),
    });
    if (state.loginMode !== mode || $('login-modal').classList.contains('hidden')) {
      // 请求期间用户已经关掉弹窗 / 换了登录方式：别留下一个没人管的登录窗口
      try {
        await api('/api/desktop/login/cancel', {
          method: 'POST',
          body: JSON.stringify({ request_id: data.request_id, message: '已关闭登录弹窗' }),
        });
      } catch (_) { /* ignore */ }
      return;
    }
    state.desktopLogin = { id: data.request_id, mode: data.mode };
    $('login-window-status').textContent = data.message || '正在打开登录窗口…';
    pollDesktopLogin();
  } catch (err) {
    $('login-window-status').textContent = `无法打开登录窗口：${err.message}`;
    $('login-window-retry').classList.remove('hidden');
  }
}

function pollDesktopLogin() {
  clearInterval(state.desktopTimer);
  state.desktopTimer = setInterval(async () => {
    const req = state.desktopLogin;
    if (!req) return;
    try {
      const res = await api(
        `/api/desktop/login/status?request_id=${encodeURIComponent(req.id)}`,
      );
      $('login-window-status').textContent = res.message || '等待在官方窗口完成登录…';
      if (res.status === 'success') {
        stopDesktopLogin();
        state.desktopLogin = null;
        afterLogin(res.user);
        closeLogin(false);
        await loadFolders();
      } else if (['failed', 'cancelled', 'expired'].includes(res.status)) {
        stopDesktopLogin();
        state.desktopLogin = null;
        $('login-window-retry').classList.remove('hidden');
      }
    } catch (err) {
      stopDesktopLogin();
      $('login-window-status').textContent = `登录状态查询失败：${err.message}`;
      $('login-window-retry').classList.remove('hidden');
    }
  }, 1000);
}

function stopDesktopLogin() {
  clearInterval(state.desktopTimer);
  state.desktopTimer = null;
}

async function cancelDesktopLogin() {
  const req = state.desktopLogin;
  stopDesktopLogin();
  state.desktopLogin = null;
  if (!req) return;
  try {
    await api('/api/desktop/login/cancel', {
      method: 'POST',
      body: JSON.stringify({ request_id: req.id, message: '已取消登录' }),
    });
  } catch (_) { /* 取消失败不打扰用户 */ }
}

function loginFinishClose(token) {
  if (token !== loginMotionToken) return;
  loginClosing = false;
  clearTimeout(loginCloseTimer);
  loginCloseTimer = null;
  loginMotionAnims.forEach((anim) => {
    try { anim.cancel(); } catch (_) { /* ignore */ }
  });
  loginMotionAnims = [];
  const modal = $('login-modal');
  if (modal) {
    modal.classList.add('hidden');
    modal.classList.remove('is-animating');
  }
  const target = loginReturnFocus;
  loginReturnFocus = null;
  if (target && typeof target.focus === 'function' && document.contains(target)) {
    target.focus({ preventScroll: true });
  }
}

function closeLogin(cancelDesktop = true) {
  if (loginClosing) return;
  clearInterval(state.pollTimer);
  if (cancelDesktop) cancelDesktopLogin();
  else {
    stopDesktopLogin();
    state.desktopLogin = null;
  }
  const modal = $('login-modal');
  if (!modal || modal.classList.contains('hidden')) return;
  const token = stopLoginMotion();
  if (!motionAllowed()) {
    loginFinishClose(token);
    return;
  }
  loginClosing = true;
  modal.classList.add('is-animating');
  const card = modal.querySelector('.modal-card');
  const anims = [
    modal.animate([{ opacity: 1 }, { opacity: 0 }], { duration: 130, easing: 'ease-in', fill: 'both' }),
  ];
  if (card) {
    anims.push(card.animate(
      [{ opacity: 1, transform: 'none' }, { opacity: 0, transform: 'translate3d(0, 6px, 0)' }],
      { duration: 130, easing: MOTION_EASE_IN, fill: 'both' },
    ));
  }
  loginMotionAnims = anims;
  Promise.all(anims.map((a) => a.finished.catch(() => {}))).then(() => loginFinishClose(token));
  loginCloseTimer = setTimeout(() => loginFinishClose(token), 240);
}

function trapContainerFocus(container, evt) {
  if (!container) return;
  const items = Array.from(container.querySelectorAll('button, input, select, [tabindex]:not([tabindex="-1"])'))
    .filter((el) => {
      if (el.disabled || el.tabIndex < 0 || el.offsetParent === null) return false;
      return getComputedStyle(el).visibility !== 'hidden';
    });
  if (!items.length) return;
  const first = items[0];
  const last = items[items.length - 1];
  const active = document.activeElement;
  const inside = container.contains(active);
  if (evt.shiftKey && (active === first || !inside)) {
    evt.preventDefault();
    last.focus();
  } else if (!evt.shiftKey && (active === last || !inside)) {
    evt.preventDefault();
    first.focus();
  }
}

/* ------------------------------------------------------------------ 设置 */

let lastNonZeroVolume = state.preferences.volume > 0
  ? state.preferences.volume
  : DEFAULT_PREFERENCES.volume;

/** 滑杆的自绘轨道：把「已选比例」写进 --range。 */
function paintRange(input) {
  if (!input) return;
  const min = Number(input.min);
  const max = Number(input.max);
  const value = Number(input.value);
  const lo = Number.isFinite(min) ? min : 0;
  const hi = Number.isFinite(max) && max > lo ? max : 1;
  const ratio = Math.min(1, Math.max(0, ((Number.isFinite(value) ? value : lo) - lo) / (hi - lo)));
  const pct = `${ratio * 100}%`;
  input.style.setProperty('--range', pct);
  const wrap = input.closest('.range-wrap');
  if (wrap) wrap.style.setProperty('--range', pct);
}

function paintAllRanges() {
  document.querySelectorAll('input[type="range"]').forEach(paintRange);
}

function toggleMute() {
  const current = Number(state.preferences.volume) || 0;
  if (current > 0) {
    lastNonZeroVolume = current;
    setPreference({ volume: 0 });
    showAppToast('已静音');
  } else {
    const restore = lastNonZeroVolume > 0 ? lastNonZeroVolume : DEFAULT_PREFERENCES.volume;
    setPreference({ volume: restore });
    showAppToast(`音量 ${Math.round(restore * 100)}%`);
  }
}

function applyPreferences() {
  const vol = state.preferences.volume;
  if (vol > 0) lastNonZeroVolume = vol;
  const muted = vol <= 0;
  const audio = $('audio');
  if (audio) audio.volume = vol;
  const playerVolume = $('volume');
  if (playerVolume) playerVolume.value = String(vol);
  const npVolume = $('np-volume');
  if (npVolume) npVolume.value = String(vol);
  const volume = $('settings-volume');
  if (volume) volume.value = String(vol);
  ['vol-btn', 'np-vol-btn'].forEach((id) => {
    const btn = $(id);
    if (!btn) return;
    btn.classList.toggle('is-muted', muted);
    btn.setAttribute('aria-pressed', String(muted));
    btn.title = muted ? '取消静音（M）' : '静音（M）';
    btn.setAttribute('aria-label', muted ? '取消静音' : '静音');
  });
  const percent = Math.round(vol * 100);
  const value = $('settings-volume-value');
  if (value) value.textContent = `${percent}%`;
  const autoplay = $('autoplay-next');
  if (autoplay) autoplay.checked = state.preferences.autoplayNext;
  paintAllRanges();
}

function syncPreferencesFromSettings(s) {
  if (!s) return;
  if (typeof s.volume === 'number' && Number.isFinite(s.volume)) {
    state.preferences.volume = Math.min(1, Math.max(0, s.volume));
  }
  if (typeof s.autoplay_next === 'boolean') {
    state.preferences.autoplayNext = s.autoplay_next;
  }
  persistPreferences();
}

function flushPreferenceSave() {
  if (!preferenceSaveTimer) return;
  clearTimeout(preferenceSaveTimer);
  preferenceSaveTimer = null;
  saveSettings({
    volume: state.preferences.volume,
    autoplay_next: state.preferences.autoplayNext,
  }, { quiet: true });
}

function setPreference(patch) {
  state.preferences = { ...state.preferences, ...patch };
  persistPreferences();
  applyPreferences();
  // 滑动音量时只发最后一次请求；服务端持久化后，换端口重开也能恢复。
  clearTimeout(preferenceSaveTimer);
  preferenceSaveTimer = setTimeout(() => {
    preferenceSaveTimer = null;
    saveSettings({
      volume: state.preferences.volume,
      autoplay_next: state.preferences.autoplayNext,
    }, { quiet: true });
  }, 260);
}

function renderFolderSettings() {
  const box = $('folder-visibility-list');
  if (!box) return;
  const summary = $('folder-visibility-summary');
  const selectAll = $('show-all-folders');
  const selectNone = $('hide-all-folders');
  const hidden = hiddenFolderIds();
  const visible = visibleFolders();
  const total = state.folders.length;
  // 只统计当前账号真实存在的收藏夹：settings 里可能残留已删除收藏夹的 id。
  const hiddenCount = state.folders.filter((folder) => hidden.has(Number(folder.id))).length;

  if (summary) {
    if (total) {
      summary.textContent = `已显示 ${visible.length} / ${total}`;
    } else {
      summary.textContent = state.user && state.user.logged_in ? '没有收藏夹' : '登录后可管理';
    }
  }
  for (const btn of [selectAll, selectNone]) {
    if (btn) btn.classList.toggle('hidden', total === 0);
  }
  if (selectAll) selectAll.disabled = total === 0 || hiddenCount === 0;
  if (selectNone) selectNone.disabled = total === 0 || hiddenCount === total;

  box.innerHTML = '';
  if (!state.folders.length) {
    const empty = document.createElement('div');
    empty.className = 'settings-empty';
    empty.textContent = state.user && state.user.logged_in
      ? '还没有收藏夹。'
      : '登录后可以在这里选择显示哪些收藏夹。';
    box.appendChild(empty);
    return;
  }

  for (const folder of state.folders) {
    const isHidden = hidden.has(Number(folder.id));
    const row = document.createElement('label');
    row.className = 'setting-row folder-visibility-row';

    const copy = document.createElement('span');
    copy.className = 'setting-copy';
    const title = document.createElement('span');
    title.className = 'setting-title';
    title.textContent = folder.title || '未命名收藏夹';
    const desc = document.createElement('span');
    desc.className = 'setting-desc';
    desc.textContent = [
      folder.count ? `${folder.count} 个视频` : '',
      isHidden ? '已隐藏' : '显示在列表',
    ].filter(Boolean).join(' · ');
    copy.append(title, desc);

    const sw = document.createElement('span');
    sw.className = 'switch';
    const input = document.createElement('input');
    input.type = 'checkbox';
    input.checked = !isHidden;
    input.setAttribute('aria-label', `显示收藏夹 ${folder.title || ''}`);
    const knob = document.createElement('span');
    sw.append(input, knob);
    input.addEventListener('change', () => setFolderHidden(folder.id, !input.checked));

    row.append(copy, sw);
    box.appendChild(row);
  }
}

function persistHiddenFolders() {
  const value = state.settings.hidden_folders.slice();
  folderSaveChain = folderSaveChain
    .catch(() => { /* 上一次失败不阻塞下一次 */ })
    .then(async () => {
      const saved = await api('/api/settings', {
        method: 'POST',
        body: JSON.stringify({ hidden_folders: value }),
      });
      // 请求期间用户可能又改了：只在本地没有更新时采用服务端结果。
      if (!folderSaveTimer && JSON.stringify(state.settings.hidden_folders) === JSON.stringify(value)) {
        folderSaveDirty = false;
        state.settings.hidden_folders = saved.hidden_folders || [];
        renderFolders();
        renderFolderSettings();
      }
    })
    .catch((err) => {
      showSettingsToast(`收藏夹设置保存失败：${err.message}`, true);
    });
}

let folderSaveChain = Promise.resolve();
let folderSaveDirty = false;

function scheduleHiddenFoldersSave() {
  clearTimeout(folderSaveTimer);
  folderSaveTimer = setTimeout(() => {
    folderSaveTimer = null;
    persistHiddenFolders();
  }, 260);
}

function flushFolderSave() {
  if (!folderSaveTimer) return;
  clearTimeout(folderSaveTimer);
  folderSaveTimer = null;
  persistHiddenFolders();
}

function setFolderHidden(id, hidden) {
  const ids = hiddenFolderIds();
  const key = Number(id);
  if (!Number.isFinite(key)) return;
  if (hidden) ids.add(key);
  else ids.delete(key);
  state.settings.hidden_folders = [...ids].sort((a, b) => a - b);
  folderSaveDirty = true;
  renderFolders();
  renderFolderSettings();
  scheduleHiddenFoldersSave();
}

function showAllFolders() {
  if (!hiddenFolderIds().size) return;
  state.settings.hidden_folders = [];
  folderSaveDirty = true;
  renderFolders();
  renderFolderSettings();
  clearTimeout(folderSaveTimer);
  folderSaveTimer = null;
  persistHiddenFolders();
  showSettingsToast('已全选：所有收藏夹都会显示');
}

function hideAllFolders() {
  const ids = [...new Set(state.folders
    .map((folder) => Number(folder.id))
    .filter((id) => Number.isFinite(id)))].sort((a, b) => a - b);
  if (!ids.length) return;
  const hidden = hiddenFolderIds();
  if (ids.length === hidden.size && ids.every((id) => hidden.has(id))) return;
  state.settings.hidden_folders = ids;
  folderSaveDirty = true;
  renderFolders();
  renderFolderSettings();
  clearTimeout(folderSaveTimer);
  folderSaveTimer = null;
  persistHiddenFolders();
  showSettingsToast('已全不选：收藏夹已全部隐藏，点「全选」恢复');
}

function updateEngineSummary() {
  const s = state.settings || {};
  const enabled = s.btr_enabled !== false;
  const hint = $('engine-hint');
  if (hint) {
    hint.textContent = enabled
      ? `BTR 已开启 · ${s.concurrency || 8} 并发 · ${Math.round((s.chunk_size || 524288) / 1024)} KB/块`
      : 'BTR 已关闭，当前使用单连接直通';
  }
  const card = $('engine-status-card');
  if (card) card.classList.toggle('off', !enabled);
  const rail = $('settings-rail-status');
  if (rail) rail.textContent = enabled ? '本地引擎已连接' : '单连接模式';
}

function syncSettingsUi() {
  const s = state.settings || {};
  const enabled = s.btr_enabled !== false;
  const lossless = $('prefer-lossless');
  if (lossless) lossless.checked = s.prefer_lossless !== false;
  if ($('force-motion')) $('force-motion').checked = s.force_motion === true;
  if ($('btr-toggle')) $('btr-toggle').checked = enabled;
  // 歌词来源开关：默认都开着，老配置里缺字段也按开启处理
  const onlineLyrics = s.lyrics_online !== false;
  if ($('lyrics-online')) $('lyrics-online').checked = onlineLyrics;
  if ($('lyrics-bili')) $('lyrics-bili').checked = s.lyrics_bili !== false;
  ['lyrics-netease', 'lyrics-qq'].forEach((id) => {
    const input = $(id);
    if (!input) return;
    input.checked = s[id.replace('-', '_')] !== false;
    input.disabled = !onlineLyrics;
    const row = input.closest('.setting-row');
    if (row) row.classList.toggle('is-disabled', !onlineLyrics);
  });

  document.querySelectorAll('#settings-concurrency [data-value]').forEach((btn) => {
    const selected = Number(btn.dataset.value) === Number(s.concurrency);
    btn.classList.toggle('selected', selected);
    btn.setAttribute('aria-pressed', String(selected));
    btn.disabled = !enabled;
  });
  document.querySelectorAll('#settings-chunk-size [data-value]').forEach((btn) => {
    const selected = Number(btn.dataset.value) === Number(s.chunk_size);
    btn.classList.toggle('selected', selected);
    btn.setAttribute('aria-pressed', String(selected));
    btn.disabled = !enabled;
  });
  if ($('btr-options')) $('btr-options').classList.toggle('is-disabled', !enabled);
  if ($('btr-chunk-options')) $('btr-chunk-options').classList.toggle('is-disabled', !enabled);

  const version = state.version || '0.2.6';
  ['settings-version', 'settings-version-inline'].forEach((id) => {
    const el = $(id);
    if (el) el.textContent = version;
  });
  const mode = state.desktop ? '桌面版' : '网页版';
  const runtimeMode = $('settings-runtime-mode');
  if (runtimeMode) runtimeMode.textContent = mode;

  applyPreferences();
  updateEngineSummary();
  renderFolderSettings();
}

let settingsMotionToken = 0;
let settingsMotionAnims = [];
let settingsClosing = false;
let settingsCloseTimer = null;
const SETTINGS_ORDER = Object.keys(SETTINGS_TABS);

/** 停掉设置窗口上正在播的动效；返回本轮的令牌，过期的回调靠它作废。 */
function stopSettingsMotion() {
  settingsMotionToken += 1;
  clearTimeout(settingsCloseTimer);
  settingsCloseTimer = null;
  settingsMotionAnims.forEach((anim) => {
    try { anim.cancel(); } catch (_) { /* 已经播完 */ }
  });
  settingsMotionAnims = [];
  settingsClosing = false;
  const modal = $('settings-modal');
  if (modal) modal.classList.remove('is-animating', 'is-closing');
  return settingsMotionToken;
}

function trackSettingsMotion(anims) {
  anims.forEach((anim) => settingsMotionAnims.push(anim));
  return anims;
}

function setSettingsTab(tab) {
  const next = SETTINGS_TABS[tab] ? tab : 'playback';
  const currentPane = document.querySelector('.settings-pane.active');
  const currentTab = currentPane ? currentPane.dataset.settingsPane : '';
  const dir = currentTab && SETTINGS_ORDER.indexOf(next) < SETTINGS_ORDER.indexOf(currentTab)
    ? 'back'
    : 'forward';
  document.querySelectorAll('[data-settings-tab]').forEach((btn) => {
    btn.classList.toggle('active', btn.dataset.settingsTab === next);
  });
  document.querySelectorAll('[data-settings-pane]').forEach((pane) => {
    const active = pane.dataset.settingsPane === next;
    pane.classList.toggle('active', active);
    if (!active) return;
    pane.dataset.dir = dir;
    Array.from(pane.children).forEach((el, i) => {
      el.style.setProperty('--group-i', String(Math.min(i, 6)));
    });
  });
  swapText($('settings-title'), SETTINGS_TABS[next].title);
  swapText($('settings-subtitle'), SETTINGS_TABS[next].subtitle);
  const scroll = document.querySelector('.settings-scroll');
  if (scroll) scroll.scrollTop = 0;
}

/** 打开：遮罩与窗口只做一次短促淡入，不做弹簧、缩放或分类错峰。 */
function playSettingsOpen(token) {
  const modal = $('settings-modal');
  if (!modal || !motionAllowed()) return;
  const win = modal.querySelector('.settings-window');
  if (!win) return;
  modal.classList.add('is-animating');
  const anims = [
    modal.animate(
      [{ opacity: 0 }, { opacity: 1 }],
      { duration: 160, easing: 'ease-out', fill: 'both' },
    ),
    win.animate(
      [
        { opacity: 0, transform: 'translate3d(0, 4px, 0)' },
        { opacity: 1, transform: 'none' },
      ],
      { duration: 160, easing: 'ease-out', fill: 'both' },
    ),
  ];
  trackSettingsMotion(anims);
  Promise.all(anims.map((anim) => anim.finished.catch(() => {}))).then(() => {
    if (token !== settingsMotionToken) return;
    anims.forEach((anim) => {
      try { anim.cancel(); } catch (_) { /* 已经结束 */ }
    });
    settingsMotionAnims = settingsMotionAnims.filter((anim) => !anims.includes(anim));
    modal.classList.remove('is-animating');
  });
}

function openSettings(tab = 'playback') {
  const modal = $('settings-modal');
  if (!modal) return;
  const token = stopSettingsMotion();
  settingsReturnFocus = document.activeElement;
  syncSettingsUi();
  setSettingsTab(tab);
  modal.classList.remove('hidden');
  document.body.classList.add('settings-open');
  // 设置层永远在最上面：把播放详情也设为 inert，避免焦点跑到背后的页面
  if (npOpen()) $('now-playing').setAttribute('inert', '');
  playSettingsOpen(token);
  setTimeout(() => $('close-settings').focus(), 30);
}

/** 关闭：窗口先轻微下沉并淡出，再真正 hidden；令牌防止连点交错。 */
function closeSettings({ immediate = false } = {}) {
  if (settingsClosing) return;
  flushPreferenceSave();
  flushFolderSave();
  const modal = $('settings-modal');
  if (!modal || modal.classList.contains('hidden')) {
    document.body.classList.remove('settings-open');
    $('now-playing').removeAttribute('inert');
    return;
  }
  const token = stopSettingsMotion();
  if (immediate || !motionAllowed()) {
    settingsFinishClose(token);
    return;
  }
  settingsClosing = true;
  modal.classList.add('is-closing');
  const win = modal.querySelector('.settings-window');
  const anims = [
    modal.animate(
      [{ opacity: 1 }, { opacity: 0 }],
      { duration: 120, easing: 'ease-in', fill: 'both' },
    ),
  ];
  if (win) {
    anims.push(win.animate(
      [
        { opacity: 1, transform: 'none' },
        { opacity: 0, transform: 'translate3d(0, 6px, 0)' },
      ],
      { duration: 130, easing: MOTION_EASE_IN, fill: 'both' },
    ));
  }
  trackSettingsMotion(anims);
  Promise.all(anims.map((anim) => anim.finished.catch(() => {})))
    .then(() => settingsFinishClose(token));
  // 窗口被切到后台时动画可能停住：兜底按时收尾
  settingsCloseTimer = setTimeout(() => settingsFinishClose(token), 260);
}

function settingsFinishClose(token) {
  if (token !== settingsMotionToken) return;
  settingsClosing = false;
  clearTimeout(settingsCloseTimer);
  settingsCloseTimer = null;
  settingsMotionAnims.forEach((anim) => {
    try { anim.cancel(); } catch (_) { /* 已经播完 */ }
  });
  settingsMotionAnims = [];
  const modal = $('settings-modal');
  if (modal) {
    modal.classList.add('hidden');
    modal.classList.remove('is-closing', 'is-animating');
  }
  document.body.classList.remove('settings-open');
  $('now-playing').removeAttribute('inert');
  const target = settingsReturnFocus;
  settingsReturnFocus = null;
  if (target && typeof target.focus === 'function' && document.contains(target)) {
    target.focus({ preventScroll: true });
  }
}

function showSettingsToast(message, isError = false) {
  const toast = $('settings-toast');
  if (!toast) return;
  clearTimeout(settingsToastTimer);
  toast.textContent = message;
  toast.classList.toggle('error', isError);
  toast.classList.add('visible');
  settingsToastTimer = setTimeout(() => toast.classList.remove('visible'), 1900);
}

async function saveSettings(patch, { quiet = false } = {}) {
  const hiddenPending = folderSaveDirty || Boolean(folderSaveTimer);
  const localHidden = state.settings.hidden_folders;
  try {
    const s = await api('/api/settings', { method: 'POST', body: JSON.stringify(patch) });
    state.settings = s;
    applyForceMotion(s.force_motion === true);
    if (!themePersistTimer && THEMES.includes(s.theme) && s.theme !== currentTheme()) {
      applyTheme(s.theme);
    }
    // 收藏夹显示使用独立的串行队列；别让旧响应覆盖用户刚切好的本地状态。
    if (hiddenPending) state.settings.hidden_folders = localHidden;
    syncPreferencesFromSettings(s);
    syncSettingsUi();
    if (!quiet) showSettingsToast('设置已保存');
  } catch (err) {
    applyForceMotion(Boolean(state.settings && state.settings.force_motion));
    syncSettingsUi();
    showSettingsToast(`保存失败：${err.message}`, true);
  }
}

let logoutConfirmTimer = null;

async function handleLogoutClick() {
  const btn = $('settings-account-logout');
  if (!btn) return;
  if (btn.dataset.confirm !== '1') {
    btn.dataset.confirm = '1';
    btn.textContent = '再次点击确认退出';
    clearTimeout(logoutConfirmTimer);
    logoutConfirmTimer = setTimeout(() => {
      btn.dataset.confirm = '';
      btn.textContent = '退出登录';
    }, 3200);
    return;
  }

  clearTimeout(logoutConfirmTimer);
  btn.dataset.confirm = '';
  btn.disabled = true;
  btn.textContent = '正在退出…';
  try {
    await api('/api/logout', { method: 'POST' });
    state.user = {
      logged_in: false,
      mid: 0,
      uname: '',
      face: '',
      vip: false,
    };
    resetLibraryAndPlayer();
    state.folders = [];
    $('folders').innerHTML = '';
    $('folder-count').textContent = '';
    $('search').value = '';
    syncSearchClearState();
    swapText($('folder-title'), '选择一个收藏夹');
    $('folder-meta').textContent = state.desktop
      ? '还没有登录，点「登录」扫码，或使用账号密码 / 短信验证码'
      : '还没有登录，点「登录」扫码';
    renderAccount();
    renderTracks();
    updateShuffleUi();
    syncSettingsUi();
    closeSettings();
  } catch (err) {
    showSettingsToast(`退出失败：${err.message}`, true);
  } finally {
    btn.disabled = false;
    btn.textContent = '退出登录';
  }
}

/* ------------------------------------------------------------------ 启动 */

/* 桌面壳是无边框窗口，顶栏右端的三枚按钮就是系统标题栏。
   详情页顶部也有一组同样的按钮（覆盖整窗后仍然能最小化 / 关闭），
   所以这里按 data-win 统一绑定，而不是写死单个 id。 */
function setupWindowChrome() {
  const controls = Array.from(document.querySelectorAll('.window-controls'));
  if (!controls.length) return;
  const tauri = window.__TAURI__;
  const current = tauri && tauri.window && tauri.window.getCurrentWindow
    ? tauri.window.getCurrentWindow()
    : null;
  if (!current || !document.documentElement.classList.contains('is-windows')) {
    // 普通浏览器（或 macOS/Linux 的原生标题栏窗口）里，别留一排点不动的假按钮
    controls.forEach((el) => el.classList.add('hidden'));
    return;
  }

  const maxButtons = Array.from(document.querySelectorAll('[data-win="max"]'));
  const warn = (action) => (err) => console.warn(`窗口${action}失败`, err);
  const syncMaximized = async () => {
    try {
      const maximized = await current.isMaximized();
      const label = maximized ? '还原' : '最大化';
      maxButtons.forEach((btn) => {
        btn.classList.toggle('is-maximized', maximized);
        btn.title = label;
        btn.setAttribute('aria-label', label);
      });
    } catch (err) {
      warn('状态读取')(err);
    }
  };

  document.querySelectorAll('[data-win]').forEach((btn) => {
    btn.addEventListener('click', () => {
      if (btn.dataset.win === 'min') current.minimize().catch(warn('最小化'));
      else if (btn.dataset.win === 'max') current.toggleMaximize().catch(warn('缩放'));
      else if (btn.dataset.win === 'close') current.close().catch(warn('关闭'));
    });
  });
  // 拖到屏幕边缘吸附、双击标题栏、系统菜单都会走 resize，图标跟着同步
  if (current.onResized) current.onResized(syncMaximized).catch(warn('监听'));
  syncMaximized();
}

/* 列表滚动到底部附近时自动加载下一页；页脚的「加载更多」是手动兜底。 */
function setupTracksScroll() {
  const box = $('tracks');
  if (!box) return;
  box.addEventListener('scroll', () => {
    if (!state.tracksHasMore || state.tracksLoading) return;
    if (box.scrollTop + box.clientHeight >= box.scrollHeight - 260) loadMoreTracks();
  }, { passive: true });
}

async function boot() {
  setupSeek();
  setupTracksScroll();
  syncSearchClearState();
  npSyncEntry();
  try {
    const data = await api('/api/state');
    state.user = data.user;
    state.demo = data.demo;
    state.desktop = Boolean(data.desktop);
    // 桌面壳专属样式（滚动条、顶栏工具条）；网页版保持系统原生与轻量排版
    document.documentElement.classList.toggle('is-desktop', state.desktop);
    state.settings = data.settings;
    state.version = data.version || state.version;
    // 主题：服务端存过就以服务端为准；老配置没有 theme 时，把本机缓存回写一次
    const serverTheme = data.settings && data.settings.theme;
    if (THEMES.includes(serverTheme)) applyTheme(serverTheme);
    else persistTheme(currentTheme());
    // 动效偏好同理：以服务端为准；老配置没有字段时回到「跟随系统」。
    applyForceMotion(Boolean(data.settings && data.settings.force_motion));
    syncPreferencesFromSettings(data.settings);
    $('login-tabs').classList.toggle('hidden', !state.desktop);
    renderAccount();
    updateShuffleUi();
    applyPreferences();
    syncSettingsUi();
    if (!data.user.logged_in && !data.demo) {
      $('folder-meta').textContent = state.desktop
        ? '还没有登录，点「登录」扫码，或使用账号密码 / 短信验证码'
        : '还没有登录，点「登录」扫码';
      state.folderId = null;
      renderTracks();
      return;
    }
    await loadFolders();
  } catch (err) {
    $('folder-meta').textContent = `服务未就绪：${err.message}`;
  }
}

$('play').addEventListener('click', togglePlay);
$('prev').addEventListener('click', () => playNext(-1));
$('next').addEventListener('click', () => playNext(1));
$('shuffle').addEventListener('click', toggleShuffle);

// 播放详情
$('now').addEventListener('click', openNowPlaying);
$('open-now-playing').addEventListener('click', (evt) => {
  evt.stopPropagation();
  openNowPlaying();
});
// 底部播放条右侧的队列键：打开详情页，并直接把播放队列展开
$('queue-btn').addEventListener('click', () => {
  openNowPlaying();
  if (npOpen()) npSetQueue(true);
});
$('np-close').addEventListener('click', closeNowPlaying);
$('np-play').addEventListener('click', togglePlay);
// 点击封面保持原来的播放 / 暂停；歌词用走带的「词」键或 L 打开，
// 不改变用户已经形成的习惯。
$('np-art').addEventListener('click', togglePlay);
$('np-prev').addEventListener('click', () => playNext(-1));
$('np-next').addEventListener('click', () => playNext(1));
$('np-shuffle').addEventListener('click', toggleShuffle);
$('np-copy').addEventListener('click', copyTrackLink);
$('np-settings').addEventListener('click', () => {
  npSetEngine(false);
  openSettings('engine');
});
$('np-engine-settings').addEventListener('click', () => {
  npSetEngine(false);
  openSettings('engine');
});
$('np-engine-note-btn').addEventListener('click', async () => {
  await saveSettings({ btr_enabled: true });
  if (state.settings.btr_enabled) {
    showNpToast('已开启 BTR 多线程 · 下一首生效');
    npRenderEngine();
  } else {
    showNpToast('保存失败，请到设置里重试', true);
  }
});
$('np-volume').addEventListener('input', (evt) => {
  setPreference({ volume: Number(evt.target.value) });
});
$('np-queue-btn').addEventListener('click', () => {
  const open = !$('now-playing').classList.contains('np-queue-open');
  npSetQueue(open, { focus: open && npQueueIsOverlay() });
});
$('np-queue-close').addEventListener('click', () => npSetQueue(false, { focus: true }));
$('np-queue-scrim').addEventListener('click', () => npSetQueue(false, { focus: true }));
$('np-engine-pill').addEventListener('click', () => npSetEngine(!npEngineOpen()));
$('np-engine-close').addEventListener('click', () => npSetEngine(false, { focus: true }));
$('np-engine-backdrop').addEventListener('click', () => npSetEngine(false, { focus: true }));

// 歌词：入口 / 工具栏 / 行跳转 / 手动滚动暂停跟随
$('np-lyrics-btn').addEventListener('click', () => lyricsToggle(!state.lyricsOpen));
$('np-lyrics-offset-down').addEventListener('click', () => lyricsNudgeOffset(-LYRICS_OFFSET_STEP));
$('np-lyrics-offset-up').addEventListener('click', () => lyricsNudgeOffset(LYRICS_OFFSET_STEP));
$('np-lyrics-offset-auto').addEventListener('click', lyricsOffsetBadgeClick);
$('np-lyrics-rematch').addEventListener('click', lyricsRematch);
$('np-lyrics-import-btn').addEventListener('click', lyricsPickFile);
$('np-lyrics-empty-import').addEventListener('click', lyricsPickFile);
$('np-lyrics-file').addEventListener('change', (evt) => {
  const file = evt.target.files && evt.target.files[0];
  lyricsHandleFile(file);
});
$('np-lyrics-search-btn').addEventListener('click', lyricsOpenSearch);
$('np-lyrics-empty-search').addEventListener('click', lyricsOpenSearch);
$('np-lyrics-search-close').addEventListener('click', () => lyricsCloseSearch({ focus: true }));
$('np-lyrics-search-input').addEventListener('input', (evt) => {
  lyricsSearchDebounced(evt.target.value);
});
$('np-lyrics-search-input').addEventListener('keydown', (evt) => {
  if (evt.code !== 'Enter') return;
  evt.preventDefault();
  lyricsRunSearch(evt.target.value);
});
$('np-lyrics-sources-btn').addEventListener('click', lyricsToggleSources);
$('np-lyrics-empty-retry').addEventListener('click', () => lyricsLoadCurrent({ refresh: true }));
$('np-lyrics-empty-login').addEventListener('click', () => {
  lyricsToggle(false);
  openLogin();
});
$('np-lyrics-empty-settings').addEventListener('click', () => {
  lyricsToggle(false);
  openSettings('playback');
});
$('np-lyrics-jump').addEventListener('click', lyricsJumpToActive);
$('np-lyrics-list').addEventListener('click', (evt) => {
  const item = evt.target.closest ? evt.target.closest('.np-lyrics-line') : null;
  if (!item) return;
  const res = lyricsCurrentResult();
  if (!res || !res.synced) return;
  const t = Number(item.dataset.t);
  if (!Number.isFinite(t)) return;
  lyricsSeekTo(t + (state.lyricsPrefs.offset || 0));
});
$('np-lyrics-scroll').addEventListener('wheel', lyricsMarkUserScrolled, { passive: true });
$('np-lyrics-scroll').addEventListener('touchmove', lyricsMarkUserScrolled, { passive: true });
$('np-lyrics-scroll').addEventListener('scroll', () => {
  if (!state.lyricsOpen || lyricsAutoScrolling) return;
  lyricsMarkUserScrolled();
}, { passive: true });
$('np-lyrics-scroll').addEventListener('scrollend', () => { lyricsAutoScrolling = false; });
$('np-lyrics-scroll').addEventListener('pointerdown', (evt) => {
  // 拖动滚动条（目标是滚动容器本身）也算手动滚动
  if (evt.target === $('np-lyrics-scroll')) lyricsMarkUserScrolled();
});
$('now-playing').addEventListener('click', (evt) => {
  if (!state.lyricsOpen) return;
  if (evt.target.closest && evt.target.closest('#np-lyrics-sources, #np-lyrics-sources-btn')) return;
  lyricsCloseSources();
});

document.querySelectorAll('[data-theme-choice]').forEach((btn) => {
  btn.addEventListener('click', () => {
    chooseTheme(btn.dataset.themeChoice, btn);
  });
});

$('login-btn').addEventListener('click', openLogin);
$('close-modal').addEventListener('click', () => closeLogin());
$('login-modal').addEventListener('click', (evt) => {
  if (evt.target === $('login-modal')) closeLogin();
});
$('qr-mask').addEventListener('click', beginQrLogin);
document.querySelectorAll('.login-tab').forEach((btn) => {
  btn.addEventListener('click', () => {
    if (btn.dataset.mode === 'qr') beginQrLogin();
    else beginDesktopLogin(btn.dataset.mode);
  });
});
$('login-window-cancel').addEventListener('click', async () => {
  $('login-window-status').textContent = '正在取消…';
  await cancelDesktopLogin();
  closeLogin(false);
});
$('login-window-retry').addEventListener('click', () => beginDesktopLogin(state.desktopMode));

// 收藏夹显示管理
$('manage-folders').addEventListener('click', () => openSettings('folders'));
$('empty-manage').addEventListener('click', () => openSettings('folders'));
$('show-all-folders').addEventListener('click', showAllFolders);
$('hide-all-folders').addEventListener('click', hideAllFolders);

// 设置窗口
$('settings-btn').addEventListener('click', () => openSettings());
$('close-settings').addEventListener('click', closeSettings);
$('settings-modal').addEventListener('click', (evt) => {
  if (evt.target === $('settings-modal')) closeSettings();
});
document.querySelectorAll('[data-settings-tab]').forEach((btn) => {
  btn.addEventListener('click', () => setSettingsTab(btn.dataset.settingsTab));
});
$('settings-account-login').addEventListener('click', () => {
  closeSettings({ immediate: true });
  openLogin();
});
$('settings-account-logout').addEventListener('click', handleLogoutClick);

$('btr-toggle').addEventListener('change', (evt) => saveSettings({ btr_enabled: evt.target.checked }));
document.querySelectorAll('#settings-concurrency [data-value]').forEach((btn) => {
  btn.addEventListener('click', () => saveSettings({ concurrency: Number(btn.dataset.value) }));
});
document.querySelectorAll('#settings-chunk-size [data-value]').forEach((btn) => {
  btn.addEventListener('click', () => saveSettings({ chunk_size: Number(btn.dataset.value) }));
});
$('prefer-lossless').addEventListener('change', (evt) => {
  saveSettings({ prefer_lossless: evt.target.checked });
});
$('settings-volume').addEventListener('input', (evt) => {
  setPreference({ volume: Number(evt.target.value) });
});
$('autoplay-next').addEventListener('change', (evt) => {
  setPreference({ autoplayNext: evt.target.checked });
});
$('force-motion').addEventListener('change', (evt) => {
  applyForceMotion(evt.target.checked);
  saveSettings({ force_motion: evt.target.checked });
});
$('lyrics-online').addEventListener('change', (evt) => {
  saveSettings({ lyrics_online: evt.target.checked });
});
$('lyrics-bili').addEventListener('change', (evt) => {
  saveSettings({ lyrics_bili: evt.target.checked });
});
$('lyrics-netease').addEventListener('change', (evt) => {
  saveSettings({ lyrics_netease: evt.target.checked });
});
$('lyrics-qq').addEventListener('change', (evt) => {
  saveSettings({ lyrics_qq: evt.target.checked });
});

$('vol-btn').addEventListener('click', toggleMute);
$('np-vol-btn').addEventListener('click', toggleMute);
[$('volume'), $('np-volume')].forEach((input) => {
  if (!input) return;
  const wrap = input.closest('.volume, .np-volume');
  if (!wrap) return;
  wrap.addEventListener('wheel', (evt) => {
    evt.preventDefault();
    const step = evt.deltaY < 0 ? 0.05 : -0.05;
    const next = Math.min(1, Math.max(0, Math.round((state.preferences.volume + step) * 100) / 100));
    setPreference({ volume: next });
  }, { passive: false });
});

$('volume').addEventListener('input', (evt) => {
  setPreference({ volume: Number(evt.target.value) });
});

function syncSearchClearState() {
  const input = $('search');
  const wrap = input ? input.closest('.search') : null;
  if (!input || !wrap) return;
  const has = Boolean(input.value);
  wrap.classList.toggle('has-value', has);
  const clearBtn = $('search-clear');
  if (clearBtn) clearBtn.tabIndex = has ? 0 : -1;
}

const triggerSearchLoad = debounce((value) => {
  if (state.folderId === null) return;
  const title = $('folder-title').textContent;
  loadTracks(title, value.trim());
}, 350);

$('search').addEventListener('input', (evt) => {
  syncSearchClearState();
  triggerSearchLoad(evt.target.value);
});
$('search').addEventListener('keydown', (evt) => {
  if (evt.code !== 'Escape') return;
  evt.preventDefault();
  evt.stopPropagation();
  const input = $('search');
  if (input.value) {
    input.value = '';
    syncSearchClearState();
    if (state.folderId !== null) loadTracks($('folder-title').textContent, '');
  } else {
    input.blur();
  }
});
$('search-clear').addEventListener('click', () => {
  const input = $('search');
  if (!input) return;
  input.value = '';
  syncSearchClearState();
  if (state.folderId !== null) loadTracks($('folder-title').textContent, '');
  input.focus();
});

// 桌面壳：搜索框里的快捷键提示跟随系统习惯（macOS 用 ⌘）
if (/Mac|iPhone|iPad|iPod/.test(navigator.platform || navigator.userAgent)) {
  $('search-kbd').textContent = '⌘ K';
}

$('audio').addEventListener('timeupdate', () => {
  const audio = $('audio');
  const dur = audio.duration || (state.current && state.current.duration) || 0;
  if (!dur) return;
  const ratio = audio.currentTime / dur;
  $('seek-fill').style.width = `${Math.min(100, ratio * 100)}%`;
  $('seek-knob').style.left = `${Math.min(100, ratio * 100)}%`;
  $('t-cur').textContent = fmtTime(audio.currentTime);
  $('t-dur').textContent = fmtTime(dur);
  if (npOpen()) npRenderTime();
  // 歌词跟随经过 rAF 合并，只切当前行；
  lyricsScheduleFrame();
});

$('audio').addEventListener('seeked', () => {
  lyricsScheduleFrame();
  if (npOpen()) npRenderTime();
});

$('audio').addEventListener('progress', () => {
  const audio = $('audio');
  if (!audio.buffered.length || !audio.duration) return;
  const end = audio.buffered.end(audio.buffered.length - 1);
  $('seek-buf').style.width = `${Math.min(100, (end / audio.duration) * 100)}%`;
  if (npOpen()) npRenderBuffered();
});

$('audio').addEventListener('play', () => {
  syncPlayButton();
  startStats();
  if (npOpen()) npRenderPlayState();
  npSyncEntry();
});
$('audio').addEventListener('pause', () => {
  syncPlayButton();
  stopStats();
  if (npOpen()) {
    npRenderPlayState();
    npRenderEngine();
  }
  npSyncEntry();
});
$('audio').addEventListener('ended', () => {
  if (state.preferences.autoplayNext) {
    playNext(1);
    return;
  }
  syncPlayButton();
  if (npOpen()) npRenderPlayState();
  npSyncEntry();
});
$('audio').addEventListener('error', () => {
  if (!state.current) return;
  $('stats').textContent = '音频中断，正在重试…';
  const src = $('audio').src;
  setTimeout(() => {
    if (state.current && $('audio').src === src) $('audio').load();
  }, 800);
});

document.addEventListener('keydown', (evt) => {
  const settingsOpen = !$('settings-modal').classList.contains('hidden');
  const loginOpen = !$('login-modal').classList.contains('hidden');
  if (settingsOpen) {
    if (evt.code === 'Escape') { evt.preventDefault(); closeSettings(); }
    else if (evt.code === 'Tab') trapContainerFocus($('settings-modal'), evt);
    return;
  }
  if (loginOpen) {
    if (evt.code === 'Escape') { evt.preventDefault(); closeLogin(); }
    else if (evt.code === 'Tab') trapContainerFocus($('login-modal'), evt);
    return;
  }

  const detailOpen = npOpen();
  if (detailOpen) {
    const target = evt.target;
    const tag = target && target.tagName ? target.tagName.toLowerCase() : '';
    const inputType = tag === 'input' && target ? String(target.type || '').toLowerCase() : '';
    const typing = tag === 'textarea' || tag === 'select'
      || (tag === 'input' && inputType !== 'range' && inputType !== 'checkbox' && inputType !== 'radio')
      || Boolean(target && target.isContentEditable);
    if (evt.code === 'Escape') {
      evt.preventDefault();
      // 先关最上面的一层：传输详情 → 覆盖式队列 → 歌词搜索 → 歌词视图 → 页面本身
      if (npEngineOpen()) npSetEngine(false, { focus: true });
      else if (npQueueIsOverlay() && $('now-playing').classList.contains('np-queue-open')) npSetQueue(false, { focus: true });
      else if (!lyricsSearchHidden()) lyricsCloseSearch({ focus: true });
      else if (state.lyricsOpen) lyricsToggle(false);
      else closeNowPlaying();
      return;
    }
    if (!typing && evt.code === 'KeyF' && !evt.ctrlKey && !evt.metaKey && !evt.altKey) {
      evt.preventDefault();
      closeNowPlaying();
      return;
    }
    if (!typing && evt.code === 'KeyQ' && !evt.ctrlKey && !evt.metaKey && !evt.altKey) {
      evt.preventDefault();
      const open = !$('now-playing').classList.contains('np-queue-open');
      npSetQueue(open, { focus: open && npQueueIsOverlay() });
      return;
    }
    // 歌词：L 切换视图，[ / ] 调整偏移（输入框里交给控件自己处理）
    if (!typing && evt.code === 'KeyL' && !evt.ctrlKey && !evt.metaKey && !evt.altKey) {
      evt.preventDefault();
      lyricsToggle(!state.lyricsOpen);
      return;
    }
    if (!typing && (evt.code === 'BracketLeft' || evt.code === 'BracketRight')
      && !evt.ctrlKey && !evt.metaKey && !evt.altKey) {
      const res = lyricsCurrentResult();
      if (state.lyricsOpen && res && res.synced) {
        evt.preventDefault();
        lyricsNudgeOffset(evt.code === 'BracketLeft' ? -LYRICS_OFFSET_STEP : LYRICS_OFFSET_STEP);
        return;
      }
    }
    if (evt.code === 'Tab') { trapNpFocus(evt); return; }
    if ((evt.ctrlKey || evt.metaKey) && evt.code === 'KeyK') {
      evt.preventDefault();
      closeNowPlaying({
        after: () => {
          $('search').focus();
          $('search').select();
        },
      });
      return;
    }
  }

  // ⌘/Ctrl + K 聚焦收藏夹搜索（桌面版与网页版统一）
  if ((evt.ctrlKey || evt.metaKey) && evt.code === 'KeyK') {
    evt.preventDefault();
    $('search').focus();
    $('search').select();
    return;
  }

  const tag = (evt.target.tagName || '').toLowerCase();
  if (tag === 'input' || tag === 'select' || tag === 'textarea') return;
  if (!detailOpen && evt.key === '/' && !evt.ctrlKey && !evt.metaKey && !evt.altKey) {
    evt.preventDefault();
    $('search').focus();
    $('search').select();
    return;
  }
  if (!detailOpen && evt.code === 'KeyF' && !evt.ctrlKey && !evt.metaKey && !evt.altKey) {
    evt.preventDefault();
    openNowPlaying();
    return;
  }
  if (evt.code === 'Space') {
    // 焦点在按钮 / 链接 / 曲目行上时交给控件自己的空格行为，避免一次按键触发两次
    const target = evt.target;
    if (target && target.closest && target.closest('button, a, [role="button"]')) return;
    evt.preventDefault();
    togglePlay();
  }
  else if (evt.code === 'ArrowRight') $('audio').currentTime += 5;
  else if (evt.code === 'ArrowLeft') $('audio').currentTime -= 5;
  else if (evt.code === 'ArrowUp' && !evt.ctrlKey && !evt.metaKey && !evt.altKey) {
    evt.preventDefault();
    const next = Math.min(1, Math.round((state.preferences.volume + 0.05) * 100) / 100);
    setPreference({ volume: next });
    showAppToast(`音量 ${Math.round(next * 100)}%`);
  }
  else if (evt.code === 'ArrowDown' && !evt.ctrlKey && !evt.metaKey && !evt.altKey) {
    evt.preventDefault();
    const next = Math.max(0, Math.round((state.preferences.volume - 0.05) * 100) / 100);
    setPreference({ volume: next });
    showAppToast(next > 0 ? `音量 ${Math.round(next * 100)}%` : '已静音');
  }
  else if (evt.code === 'KeyM' && !evt.ctrlKey && !evt.metaKey && !evt.altKey) {
    evt.preventDefault();
    toggleMute();
  }
  else if (evt.code === 'KeyN') playNext(1);
  else if (evt.code === 'KeyP') playNext(-1);
  else if (evt.code === 'KeyS') toggleShuffle();
});

window.addEventListener('beforeunload', () => {
  stopStats();
  flushFolderSave();
  flushPreferenceSave();
});

initTheme();
syncPlayButton();
setupWindowChrome();
boot();
