/* 全局配置常量、运行时状态与基础纯工具函数。 */

export const $ = (id) => document.getElementById(id);

export const MOTION_EASE_OUT = 'cubic-bezier(0.22, 1, 0.36, 1)';
export const MOTION_EASE_SPRING = 'cubic-bezier(0.34, 1.46, 0.64, 1)';
export const MOTION_EASE_IN = 'cubic-bezier(0.4, 0, 1, 1)';
export const MOTION_KEY = 'bilimuse.motion';

// B 站收藏夹列表接口的 ps 上限：超过 40 会返回 -400「请求错误」
export const FOLDER_PAGE_SIZE = 40;
// B 站图片 CDN 支持 @宽_高_裁剪 后缀；列表 38px 没必要下载整张 16:9 原图。
export const COVER_THUMB_SIZE = 96;
// 当前曲目的封面由底部播放器和详情页共用，同尺寸 = 同一个请求、同一时刻出现。
export const COVER_CURRENT_SIZE = 560;
// 收藏夹 ≤ 480 首时一次预取全部剩余封面；更大的收藏夹只提前 3 页，随滚动续取
export const COVER_PREFETCH_ALL_TRACKS = 480;
export const COVER_PREFETCH_AHEAD = 3;

export const PREFS_KEY = 'bilimuse.preferences';
export const DEFAULT_PREFERENCES = { volume: 0.9, autoplayNext: true };

/* 界面风格：墨（黑白深色）/ 纸（黑白浅色）/ 米（暖色）。
   真源是服务端 settings.json（桌面版端口随机，localStorage 会丢），
   这里同时缓存一份到 localStorage，让 <head> 的内联脚本首帧就能上色。 */
export const THEME_KEY = 'bilimuse.theme';
export const THEMES = ['sky', 'ink', 'paper', 'cream'];
export const THEME_COLORS = { sky: '#e6f1fb', ink: '#111216', paper: '#f6f7f9', cream: '#f2ebdf' };

export const SHUFFLE_CACHE_MAX = 12;

export function loadPreferences() {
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

export const state = {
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
  trackAbort: null,
  audioRetryCount: 0,
  audioRetryTimer: null,
  seekDragging: false,
  loginSessionToken: 0,
  foldersToken: 0,
  lyricsLoadAbort: null,
  lyricsSearchAbort: null,
  lyricsSourcesAbort: null,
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
  // 视图模式（收藏夹 / B 站全站搜索）、收藏夹编辑与收藏夹选择器
  viewMode: 'folder',
  editMode: false,
  selectedBvids: new Set(),
  biliSearchQuery: '',
  biliSearchTracks: [],
  biliSearchPage: 0,
  biliSearchTotal: 0,
  biliSearchHasMore: false,
  biliSearchLoading: false,
  biliSearchError: '',
  biliSearchToken: 0,
  favPicker: {
    track: null,
    aid: 0,
    folders: [],
    initialIds: new Set(),
    selectedIds: new Set(),
    loading: false,
    saving: false,
  },
};

export function persistPreferences() {
  try {
    localStorage.setItem(PREFS_KEY, JSON.stringify(state.preferences));
  } catch (_) { /* 无痕或受限 webview 下忽略即可 */ }
}

export function setShuffleCache(key, entry) {
  state.shuffleCache.delete(key);
  state.shuffleCache.set(key, entry);
  while (state.shuffleCache.size > SHUFFLE_CACHE_MAX) {
    const oldest = state.shuffleCache.keys().next().value;
    if (oldest === undefined) break;
    state.shuffleCache.delete(oldest);
  }
}

export function setBarRatio(el, ratio) {
  if (!el) return;
  const r = Math.max(0, Math.min(1, Number(ratio) || 0));
  el.style.transform = `scaleX(${r})`;
}

export async function api(path, options = {}) {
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

export function fmtTime(sec) {
  if (!Number.isFinite(sec) || sec < 0) sec = 0;
  const m = Math.floor(sec / 60);
  const s = Math.floor(sec % 60);
  return `${m}:${String(s).padStart(2, '0')}`;
}

export function fmtSize(bytes) {
  if (!bytes) return '—';
  const mb = bytes / 1024 / 1024;
  return mb >= 1 ? `${mb.toFixed(1)} MB` : `${Math.round(bytes / 1024)} KB`;
}

export function fmtSpeed(bps) {
  if (!bps) return '0 KB/s';
  const mb = bps / 1024 / 1024;
  return mb >= 1 ? `${mb.toFixed(1)} MB/s` : `${Math.round(bps / 1024)} KB/s`;
}

export function debounce(fn, wait) {
  let timer = null;
  const wrapped = (...args) => {
    clearTimeout(timer);
    timer = setTimeout(() => {
      timer = null;
      fn(...args);
    }, wait);
  };
  wrapped.cancel = () => {
    clearTimeout(timer);
    timer = null;
  };
  return wrapped;
}

export function safeImageUrl(raw) {
  if (!raw || typeof raw !== 'string') return '';
  const trimmed = raw.trim();
  if (!trimmed) return '';
  if (/^data:image\/(?:png|jpeg|jpg|webp|gif|svg\+xml);/i.test(trimmed)) return trimmed;
  let parsed;
  try {
    parsed = new URL(trimmed, window.location.origin);
  } catch (_) {
    return '';
  }
  if (parsed.protocol === 'http:' && /(^|\.)(hdslb\.com|biliimg\.com)$/i.test(parsed.hostname)) {
    parsed.protocol = 'https:';
  }
  if (parsed.protocol !== 'https:') return '';
  return parsed.href;
}
